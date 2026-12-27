package dev.rackleff.calendar

import java.io.IOException
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal class LocalData(val auth: Credentials?, val cache: CalendarCache = CalendarCache())

internal interface CalendarStore {
    fun read(): LocalData?
    fun write(data: LocalData)
    fun clear()
}

private const val RECONNECT = "Notion access expired. Connect again to resume syncing."
private const val STORAGE = "Couldn’t open or save the calendar. Check phone storage."

// One instance for the worker and all screens. Protect rotated credentials, cache
// commits and disconnect with the same lock, including across a slow response.
internal class CalendarRepository(
    private val store: CalendarStore,
    private val remote: NotionCalendar = NotionCalendar(),
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val lock = Mutex()
    private val changes = MutableStateFlow(AgendaState(busy = true))
    val state = changes.asStateFlow()
    private var loaded = false
    private var data: LocalData? = null
    @Volatile var visible: YearMonth? = null

    private fun publish() {
        val saved = data
        changes.value = if (saved == null) AgendaState(today = clock().atZone(zone()).toLocalDate())
        else saved.cache.state(zone(), clock()).let {
            if (saved.auth == null) it.copy(reconnect = true, error = RECONNECT) else it
        }
    }

    private fun save(value: LocalData) {
        data = value
        try { store.write(value) } catch (e: Exception) { throw StorageFailure(e) }
    }

    private class StorageFailure(cause: Exception) : Exception(cause)

    private suspend fun runLocked(action: () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                if (!loaded) {
                    data = try { store.read() } catch (e: Exception) { throw StorageFailure(e) }
                    loaded = true
                    publish()
                }
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is BadCode -> "Use a fresh QR code from Agenda on your Mac."
                    is Reauthorize -> {
                        data?.let { previous ->
                            // Keep the offline calendar. Never retry a rejected refresh token.
                            runCatching { save(LocalData(null, previous.cache)) }
                        }
                        RECONNECT
                    }
                    is StorageFailure -> STORAGE
                    is IOException -> "Couldn’t reach Notion. Check your connection and try again."
                    is HttpFailure -> when (e.status) {
                        429 -> "Notion is busy. Try again later."
                        401, 403 -> "Check your Notion Calendar access."
                        else -> "Notion didn’t respond as expected. Try again."
                    }
                    is IncompleteCalendar -> "Some calendars didn’t load. Check your accounts in Notion Calendar."
                    else -> "Couldn’t read Notion Calendar. Try syncing again."
                }
                if (loaded) publish()
                changes.value = changes.value.copy(error = message, busy = false)
            } finally {
                if (changes.value.busy) changes.value = changes.value.copy(busy = false)
            }
        }
    }

    suspend fun open() = runLocked {
        if (state.value.today != clock().atZone(zone()).toLocalDate()) publish()
    }

    suspend fun pair(qr: String) = runLocked {
        changes.value = changes.value.copy(busy = true, error = null)
        val credentials = remote.connect(qr, clock())
        // Never show a previous account's events after pairing a different one.
        save(LocalData(credentials))
        publish()
        update(visible ?: current(), true)
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                store.clear()
                data = null
                loaded = true
                publish()
            } catch (_: Exception) {
                changes.value = changes.value.copy(error = "Couldn’t clear the connection. Try again.")
            }
        }
    }

    private fun current() = YearMonth.from(clock().atZone(zone()))

    suspend fun sync(requested: YearMonth? = null, force: Boolean = false) = runLocked {
        // Rapidly paging across months should not queue a network call for every stop.
        if (requested != null && requested != visible && !force) return@runLocked
        val month = requested ?: visible ?: current()
        update(month, force)
    }

    suspend fun periodic() = runLocked {
        val month = current()
        val other = visible?.takeIf { it != month }
        // WorkManager may run immediately on registration. Avoid fetching a just-paired month twice.
        for (target in listOfNotNull(month, other)) {
            val last = data?.cache?.months?.find { it.month == target.toString() }
            val recent = last != null && last.zone == zone().id && clock().epochSecond - last.savedAt in 0L..59L
            if (!recent) update(target, true)
        }
    }

    private fun update(month: YearMonth, force: Boolean) {
        val saved = data ?: return
        val credentials = saved.auth ?: return
        val now = clock()
        val local = zone()
        if (!force && saved.cache.fresh(month, now, local)) {
            if (state.value.today != now.atZone(local).toLocalDate()) publish()
            return
        }
        changes.value = changes.value.copy(busy = true, error = null)
        val (slice, sources) = remote.month(credentials, month, local, now) { rotated ->
            // Persist rotation immediately, even if the following calendar read fails.
            save(LocalData(rotated, saved.cache))
        }
        save(LocalData(requireNotNull(data?.auth), saved.cache.replace(slice, sources, current())))
        publish()
    }
}
