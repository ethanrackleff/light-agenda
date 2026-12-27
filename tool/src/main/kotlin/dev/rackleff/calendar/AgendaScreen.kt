package dev.rackleff.calendar

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.*
import com.thelightphone.sdk.ui.LightBarButton.LightIcon as IconButton
import com.thelightphone.sdk.ui.LightTextVariant.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val monthLabel = DateTimeFormatter.ofPattern("MMMM uuuu", Locale.US)
private val dateLabel = DateTimeFormatter.ofPattern("EEE, MMM d, uuuu", Locale.US)
private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

@InitialScreen
class AgendaScreen(activity: SealedLightActivity) : LightScreen<Unit, AgendaViewModel>(activity) {
    override val viewModelClass = AgendaViewModel::class.java
    override fun createViewModel() = AgendaViewModel(lightContext)

    private var selectedMonth by mutableStateOf<YearMonth?>(null)

    private fun open(day: LocalDate) {
        selectedMonth = YearMonth.from(day)
        navigateTo(screenFactory = { activity ->
            DayScreen(activity, viewModel, day) { selectedMonth = YearMonth.from(it) }
        })
    }

    @Composable override fun Content() {
        val state = viewModel.state
        val month = selectedMonth ?: YearMonth.from(state.today)
        LaunchedEffect(month, state.connected) {
            if (state.connected) viewModel.show(month.atDay(1))
        }
        CalendarPage {
            CalendarHeader(
                state = state,
                settings = { navigateTo(screenFactory = { ConnectionScreen(it, viewModel) }) },
            )
            MonthGrid(month, state, ::open)
            DateBar(month.atDay(1), monthly = true) { selectedMonth = YearMonth.from(it) }
        }
    }
}

@Composable
private fun CalendarPage(content: @Composable ColumnScope.() -> Unit) {
    val colors by LightThemeController.colors.collectAsState()
    LightTheme(colors = colors) {
        Column(Modifier.fillMaxSize().background(colors.background), content = content)
    }
}

@Composable
private fun CalendarHeader(state: AgendaState, settings: () -> Unit, backToMonth: (() -> Unit)? = null) {
    val status = when {
        state.busy -> LightTopBarCenter.Text("Syncing…")
        !state.connected -> LightTopBarCenter.Text("Connect", onClick = settings)
        state.error != null -> LightTopBarCenter.Text("Sync issue", onClick = settings)
        else -> null
    }
    LightTopBar(
        leftButton = when {
            backToMonth != null -> IconButton(LightIcons.BACK, backToMonth, "Month")
            status?.onClick != null -> LightBarButton.Text(status.text, onClick = settings)
            else -> null
        },
        center = if (backToMonth == null) LightTopBarCenter.Text("Agenda") else status,
        rightButton = IconButton(LightIcons.SETTINGS, settings, "Calendar settings"),
    )
}

@Composable
private fun ColumnScope.MonthGrid(month: YearMonth, state: AgendaState, open: (LocalDate) -> Unit) {
    val offset = month.atDay(1).dayOfWeek.value % 7
    val markedDays = remember(month, state.months[month]) {
        (1..month.lengthOfMonth()).filterTo(mutableSetOf()) { state.hasEventsDot(month.atDay(it)) }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth()
            .padding(horizontal = 0.9f.gridUnitsAsDp(), vertical = 0.5f.gridUnitsAsDp()),
    ) {
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            for (letter in "SMTWTFS") {
                LightText(letter.toString(), Fine, Modifier.weight(1f), align = TextAlign.Center, lighten = true)
            }
        }
        // Keep the touch targets fixed even when a month needs a sixth row.
        repeat(6) { week ->
            Row(Modifier.fillMaxWidth().weight(1f)) {
                repeat(7) { column ->
                    val number = week * 7 + column + 1 - offset
                    val cell = Modifier.weight(1f).fillMaxHeight()
                    if (number in 1..month.lengthOfMonth()) {
                        val day = month.atDay(number)
                        DateCell(day, day == state.today, number in markedDays, cell, open)
                    } else {
                        Spacer(cell)
                    }
                }
            }
        }
    }
}

@Composable
private fun DateCell(
    day: LocalDate, today: Boolean, marked: Boolean, modifier: Modifier, open: (LocalDate) -> Unit,
) {
    val label = day.format(dateLabel) + (if (today) ", today" else "") + (if (marked) ", on Events calendar" else "")
    val colors = LightThemeTokens.colors
    Column(
        modifier.lightClickable(role = Role.Button) { open(day) }
            .clearAndSetSemantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Reserve the same space on every date so the event dots stay aligned.
        val number = Modifier.size(2.45f.gridUnitsAsDp())
        Box(
            modifier = if (today) number.background(colors.content, CircleShape) else number,
            contentAlignment = Alignment.Center,
        ) {
            LightText(
                day.dayOfMonth.toString(), Fine, monospace = true,
                color = if (today) colors.background else colors.content,
            )
        }
        Spacer(Modifier.height(0.19f.gridUnitsAsDp()))
        val dot = Modifier.size(0.34f.gridUnitsAsDp())
        Spacer(if (marked) dot.background(colors.content, CircleShape) else dot)
    }
}

private class DayScreen(
    activity: SealedLightActivity,
    private val model: AgendaViewModel,
    initialDay: LocalDate,
    private val updateMonth: (LocalDate) -> Unit,
) : SimpleLightScreen<Unit>(activity) {
    private var day by mutableStateOf(initialDay)
    private var scroll = ScrollState(0)

    private fun settings() = navigateTo(screenFactory = { ConnectionScreen(it, model) })

    override fun willShow() {
        if (model.state.connected) model.show(day)
    }

    @Composable override fun Content() {
        val state = model.state
        LaunchedEffect(day, state.connected) {
            if (state.connected) model.show(day)
        }
        CalendarPage {
            CalendarHeader(state, ::settings, backToMonth = { goBack() })
            val events = state.eventsOn(day)
            when {
                !state.connected -> DayMessage("Connect Notion Calendar", ::settings)
                !state.contains(day) && state.busy -> DayMessage("Loading…")
                !state.contains(day) -> DayMessage("Sync this day", model::refresh)
                events.isEmpty() -> DayMessage("No events")
                else -> key(day) {
                    LightScrollView(
                        Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp(), top = 1f.gridUnitsAsDp()),
                        scrollState = scroll,
                    ) {
                        for (event in events) {
                            EventRow(event, day) {
                                navigateTo(screenFactory = { EventScreen(it, model, day, event.id) })
                            }
                        }
                    }
                }
            }
            DateBar(day, monthly = false) {
                day = it
                scroll = ScrollState(0)
                updateMonth(it)
            }
        }
    }
}

@Composable
private fun ColumnScope.DayMessage(message: String, action: (() -> Unit)? = null) {
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        val button = if (action == null) Modifier else Modifier.lightClickable(role = Role.Button, onClick = action)
        LightText(message, Copy, button.padding(1f.gridUnitsAsDp()), align = TextAlign.Center, underline = action != null)
    }
}

@Composable
private fun EventRow(event: CalendarEvent, day: LocalDate, open: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().lightClickable(role = Role.Button, onClick = open)
            .padding(vertical = 0.7f.gridUnitsAsDp()),
    ) {
        LightText(event.title, Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LightText("${event.timeOn(day)}  ·  ${event.source}", Detail, lighten = true,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun CalendarEvent.timeOn(day: LocalDate): String = when {
    allDay -> "All day"
    start.isEqual(end) -> start.format(clock)
    start.toLocalDate() < day && end.toLocalDate() > day -> "All day"
    start.toLocalDate() < day -> "Until ${end.format(clock)}"
    end.toLocalDate() > day -> "From ${start.format(clock)}"
    else -> "${start.format(clock)} – ${end.format(clock)}"
}

private class EventScreen(
    activity: SealedLightActivity,
    private val model: AgendaViewModel,
    private val day: LocalDate,
    private val id: String,
) : SimpleLightScreen<Unit>(activity) {
    override fun willShow() { model.show(day) }

    @Composable override fun Content() {
        val event = model.state.eventsOn(day).firstOrNull { it.id == id }
        CalendarPage {
            LightTopBar(
                leftButton = IconButton(LightIcons.BACK, { goBack() }, "Day"),
                center = LightTopBarCenter.Text("Event"),
            )
            if (event == null) {
                DayMessage("Event no longer available")
                return@CalendarPage
            }
            LightScrollView(
                Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp(), top = 1f.gridUnitsAsDp()),
            ) {
                LightText(event.title, Heading)
                Spacer(Modifier.height(1f.gridUnitsAsDp()))
                val first = event.start.toLocalDate()
                val last = if (event.allDay) event.end.toLocalDate().minusDays(1) else event.end.toLocalDate()
                if (last <= first || event.allDay) {
                    LightText(first.format(dateLabel) + if (last > first) " – ${last.format(dateLabel)}" else "", Copy)
                    LightText(event.timeOn(first), Copy)
                } else {
                    LightText("${first.format(dateLabel)} · ${event.start.format(clock)}", Paragraph)
                    LightText("to ${last.format(dateLabel)} · ${event.end.format(clock)}", Paragraph)
                }
                if (event.location.isNotBlank()) {
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                    LightText(event.location, Copy)
                }
                Spacer(Modifier.height(1f.gridUnitsAsDp()))
                LightText(event.source, Detail, lighten = true)
            }
        }
    }
}

@Composable
private fun DateBar(date: LocalDate, monthly: Boolean, move: (LocalDate) -> Unit) {
    val unit = if (monthly) "month" else "day"
    val previous = if (monthly) date.minusMonths(1) else date.minusDays(1)
    val next = if (monthly) date.plusMonths(1) else date.plusDays(1)
    // Light's centered Fine label fits the long dates inside a four-unit footer.
    LightTopBar(
        leftButton = if (previous.year < 1) null else IconButton(LightIcons.BACK, { move(previous) }, "Previous $unit"),
        center = LightTopBarCenter.Text(date.format(if (monthly) monthLabel else dateLabel)),
        rightButton = if (next.year > 9999) null else IconButton(LightIcons.ARROW_RIGHT, { move(next) }, "Next $unit"),
        modifier = Modifier.padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.5f.gridUnitsAsDp()),
    )
}
