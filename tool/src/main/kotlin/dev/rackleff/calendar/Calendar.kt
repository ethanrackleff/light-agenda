package dev.rackleff.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal data class CalendarEvent(
    val id: String,
    val title: String,
    val source: String,
    val location: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime,
    val allDay: Boolean,
) {
    // Calendar end dates are exclusive. A time without a duration is a point on its start day.
    fun occursOn(day: LocalDate): Boolean =
        start.toLocalDate() == day || (start.toLocalDate() < day && end > day.atStartOfDay(start.zone))
}

internal data class AgendaState(
    val today: LocalDate = LocalDate.now(),
    val connected: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val lastSync: Instant? = null,
    val sources: List<String> = emptyList(),
    val months: Map<YearMonth, List<CalendarEvent>> = emptyMap(),
    val reconnect: Boolean = false,
) {
    val events by lazy { months.values.flatten().distinctBy { it.id } }
    fun contains(day: LocalDate) = YearMonth.from(day) in months
    fun eventsOn(day: LocalDate) = months[YearMonth.from(day)].orEmpty().filter { it.occursOn(day) }
    fun hasEventsDot(day: LocalDate) = months[YearMonth.from(day)].orEmpty().any {
        it.source.trim() == "Events" && it.occursOn(day)
    }
}

// The offline copy has no invitees, web links, notes or conference credentials.
// Timed entries use instants. All-day dates stay on the same day when travelling.
@Serializable
internal data class Entry(
    val id: String, val calendar: String, val title: String, val location: String,
    val start: String, val end: String, val allDay: Boolean,
) {
    fun display(source: String, zone: ZoneId): CalendarEvent {
        fun local(value: String) = if (allDay) LocalDate.parse(value).atStartOfDay(zone)
            else Instant.parse(value).atZone(zone)
        return CalendarEvent(id, title, source, location, local(start), local(end), allDay)
    }
}

@Serializable
internal data class MonthData(
    val month: String, val zone: String, val savedAt: Long, val entries: List<Entry>,
)

@Serializable
internal data class CalendarCache(
    val sources: Map<String, String> = emptyMap(),
    val months: List<MonthData> = emptyList(),
) {
    fun replace(data: MonthData, visible: Map<String, String>, current: YearMonth): CalendarCache {
        // Dropping a source on desktop immediately removes it from every saved month.
        // A newly enabled calendar makes older slices incomplete, so refresh those on use.
        val remaining = months.filter { it.month != data.month }.map {
            it.copy(
                savedAt = if (sources.keys.containsAll(visible.keys)) it.savedAt else 0,
                entries = it.entries.filter { event -> event.calendar in visible },
            )
        }.sortedByDescending { it.month == current.toString() }
        return CalendarCache(visible, listOf(data) + remaining.take(3))
    }

    fun fresh(month: YearMonth, now: Instant, zone: ZoneId): Boolean {
        val slice = months.firstOrNull { it.month == month.toString() } ?: return false
        return slice.zone == zone.id && slice.savedAt > 0 &&
            now.epochSecond - slice.savedAt in 0L until SYNC_MINUTES * 60L
    }

    fun state(zone: ZoneId, now: Instant): AgendaState {
        val display = months.associate { slice ->
            YearMonth.parse(slice.month) to slice.entries.mapNotNull { event ->
                sources[event.calendar]?.let { event.display(it, zone) }
            }.sortedWith(compareByDescending<CalendarEvent> { it.allDay }.thenBy { it.start }.thenBy { it.title })
        }
        return AgendaState(
            today = now.atZone(zone).toLocalDate(),
            connected = true,
            lastSync = months.firstOrNull()?.let { Instant.ofEpochSecond(it.savedAt) },
            sources = sources.values.toList(),
            months = display,
        )
    }
}

internal const val SYNC_MINUTES = 30
internal fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

internal class IncompleteCalendar : Exception()

internal fun parseMonth(payload: JsonObject, month: YearMonth, zone: ZoneId, now: Instant):
    Pair<MonthData, Map<String, String>> {
    if (payload["errors"]?.jsonArray?.isNotEmpty() == true || payload["hasMore"]?.jsonPrimitive?.booleanOrNull == true)
        throw IncompleteCalendar()
    val calendars = linkedMapOf<String, String>()
    val events = linkedMapOf<String, Entry>()
    val accounts = payload.getValue("accounts").jsonArray
    if (accounts.isEmpty()) throw IncompleteCalendar()
    for (value in accounts) {
        val account = value.jsonObject
        val accountId = requireNotNull(account.string("accountId"))
        for (item in account.getValue("calendars").jsonArray) {
            val calendar = item.jsonObject
            if (calendar["isHidden"]?.jsonPrimitive?.booleanOrNull == true ||
                calendar["isSelected"]?.jsonPrimitive?.booleanOrNull == false) continue
            val id = accountId + "/" + requireNotNull(calendar.string("calendarId"))
            calendars[id] = calendar.string("name")?.ifBlank { null } ?: "Calendar"
            for (row in calendar.getValue("events").jsonArray) {
                val event = row.jsonObject
                if (event.string("eventStatus").equals("cancelled", true) ||
                    event.string("responseStatus").equals("declined", true)) continue
                val period = event.getValue("period").jsonObject
                val start = period.getValue("start").jsonObject
                val end = (period["end"] as? JsonObject) ?: start
                val allDay = period.string("type") == "DATE"
                val from: String
                val until: String
                if (allDay) {
                    val first = LocalDate.parse(start.string("date"))
                    val last = LocalDate.parse(end.string("date"))
                    require(last >= first)
                    from = first.toString()
                    until = (if (last == first) first.plusDays(1) else last).toString()
                } else {
                    val first = start.instant(zone)
                    val last = end.instant(zone)
                    require(!last.isBefore(first))
                    from = first.toString()
                    until = last.toString()
                }
                val key = id + "/" + requireNotNull(event.string("eventId")) + "/" + from
                events[key] = Entry(
                    key, id, event.string("summary")?.trim()?.ifBlank { null } ?: "Untitled",
                    event.string("location").orEmpty(), from, until, allDay,
                )
            }
        }
    }
    return MonthData(month.toString(), zone.id, now.epochSecond, events.values.toList()) to calendars
}

private fun JsonObject.instant(zone: ZoneId): Instant {
    val value = requireNotNull(string("dateTime"))
    return runCatching { Instant.from(DateTimeFormatter.ISO_DATE_TIME.parse(value)) }.getOrElse {
        LocalDateTime.parse(value).atZone(string("timeZone")?.let(ZoneId::of) ?: zone).toInstant()
    }
}
