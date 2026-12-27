package dev.rackleff.calendar

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightJob
import com.thelightphone.sdk.LightJobHandler
import com.thelightphone.sdk.LightJobResult
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.LightWork
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.SimpleLightScreen
import java.time.LocalDate
import java.time.YearMonth
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SYNC = "calendar-sync"

private object Agenda {
    // Keep only the private directory, never an Activity or its UI context.
    private var shared: CalendarRepository? = null
    @Synchronized fun repository(context: SealedLightContext): CalendarRepository =
        shared ?: CalendarRepository(EncryptedStore(context.filesDir)).also { shared = it }
}

@LightJob("calendar-sync")
val syncCalendar: LightJobHandler = { context, _ ->
    val repository = Agenda.repository(context)
    repository.periodic()
    val state = repository.state.value
    if (state.error == null) LightJobResult.Success(outputFilePath = null, message = null)
    else LightJobResult.Error(state.error) // Next scheduled run retries. Never spin while offline.
}

class AgendaViewModel(private val context: SealedLightContext) : LightViewModel<Unit>() {
    private val calendar = Agenda.repository(context)
    internal var state by mutableStateOf(calendar.state.value)
        private set
    private var navigation: Job? = null

    init {
        viewModelScope.launch {
            calendar.state.collect { state = it }
        }
        viewModelScope.launch {
            calendar.open()
            schedule()
            calendar.sync()
        }
        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                if (state.today != LocalDate.now()) {
                    calendar.open()
                    calendar.sync()
                }
            }
        }
    }

    private fun schedule() {
        val current = calendar.state.value
        if (current.connected && !current.reconnect) {
            check(LightWork.enqueuePeriodic(context, SYNC, SYNC_MINUTES.minutes))
        } else if (current.error == null || current.reconnect) {
            LightWork.cancel(context, SYNC)
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        if (state.today != LocalDate.now()) viewModelScope.launch { calendar.open() }
        calendar.visible?.let { if (state.connected && !state.busy) show(it.atDay(1)) }
    }

    fun show(day: LocalDate) {
        val month = YearMonth.from(day)
        calendar.visible = month
        navigation?.cancel()
        navigation = viewModelScope.launch {
            delay(150L)
            calendar.sync(month)
        }
    }

    fun refresh() {
        if (!state.busy) viewModelScope.launch { calendar.sync(force = true) }
    }

    fun pair(qr: String) {
        if (!state.busy) viewModelScope.launch {
            withContext(NonCancellable) {
                calendar.pair(qr)
                schedule()
            }
        }
    }

    fun disconnect() {
        navigation?.cancel()
        viewModelScope.launch {
            withContext(NonCancellable) {
                calendar.disconnect()
                schedule()
            }
        }
    }

    override fun onCleared() {
        calendar.visible = null
        super.onCleared()
    }
}
