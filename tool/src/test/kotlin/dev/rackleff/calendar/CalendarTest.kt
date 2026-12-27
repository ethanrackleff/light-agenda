package dev.rackleff.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

internal val eastern = ZoneId.of("America/New_York")
internal val march = YearMonth.of(2026, 3)
internal val now = Instant.parse("2026-03-12T04:00:00Z")
internal fun obj(value: String) = Json.parseToJsonElement(value).jsonObject

internal fun event(id: String, from: String, to: String, extras: String = ""): String {
    val allDay = from.length == 10
    val type = if (allDay) "DATE" else "DATE_TIME"
    val field = if (allDay) "date" else "dateTime"
    return """{"eventId":"$id","summary":"$id","period":{"type":"$type","start":{"$field":"$from"},"end":{"$field":"$to"}}$extras}"""
}

internal fun feed(rows: String = "", selected: Boolean = true, hidden: Boolean = false) =
    obj("""{"errors":[],"accounts":[{"accountId":"a","calendars":[{"calendarId":"b","name":"Personal","isSelected":$selected,"isHidden":$hidden,"events":[$rows]}]}]}""")

class CalendarTest {
    private fun state(vararg rows: String): AgendaState {
        val (slice, sources) = parseMonth(feed(rows.joinToString(",")), march, eastern, now)
        return CalendarCache().replace(slice, sources, march).state(eastern, now)
    }

    @Test fun monthDotsAreOnlyForTheEventsCalendarButDayViewIncludesEverySource() {
        val personal = event("Events", "2026-03-10", "2026-03-13")
        val work = event("Meeting", "2026-03-10", "2026-03-11")
        val trip = event("Trip", "2026-03-11", "2026-03-13")
        val payload = obj("""{"accounts":[{"accountId":"a","calendars":[
            {"calendarId":"p","name":"Personal","events":[$personal]},
            {"calendarId":"w","name":"Work Events","events":[$work]},
            {"calendarId":"e","name":"Events","events":[$trip]}
        ]}]}""")
        val (slice, sources) = parseMonth(payload, march, eastern, now)
        val cache = CalendarCache().replace(slice, sources, march)
        val state = cache.state(eastern, now)
        assertEquals(listOf(11, 12), (1..31).filter { state.hasEventsDot(march.atDay(it)) })
        assertEquals(listOf("Events", "Meeting"), state.eventsOn(march.atDay(10)).map { it.title })
        assertEquals(listOf("Events", "Trip"), state.eventsOn(march.atDay(11)).map { it.title })
        assertFalse(state.hasEventsDot(march.plusMonths(1).atDay(11)))
        val renamed = cache.copy(sources = sources + ("a/e" to "Travel")).state(eastern, now)
        assertFalse(renamed.hasEventsDot(march.atDay(11)))
        assertEquals(2, renamed.eventsOn(march.atDay(11)).size)
    }

    @Test fun eventsDotsRespectLocalMidnightAndCancelledEntries() {
        val overnight = event("Late", "2026-03-14T23:45:00-04:00", "2026-03-15T01:30:00-04:00")
        val midnight = event("Show", "2026-03-15T21:00:00-04:00", "2026-03-16T00:00:00-04:00")
        val cancelled = event("Cancelled", "2026-03-16", "2026-03-17", ""","eventStatus":"cancelled"""")
        val (slice, _) = parseMonth(feed("$overnight,$midnight,$cancelled"), march, eastern, now)
        val state = CalendarCache().replace(slice, mapOf("a/b" to "Events"), march).state(eastern, now)
        assertEquals(listOf(14, 15), (1..31).filter { state.hasEventsDot(march.atDay(it)) })
    }

    @Test fun exclusiveEndsAndDst() {
        val state = state(
            event("overnight","2026-03-07T23:45:00-05:00","2026-03-08T03:30:00-04:00"),
            event("midnight","2026-03-08T18:00:00-04:00","2026-03-09T00:00:00-04:00"),
            event("all day","2026-03-07","2026-03-09"),
            event("point","2026-03-09T00:00:00-04:00","2026-03-09T00:00:00-04:00"),
        )
        assertEquals(listOf("all day","overnight","midnight"), state.eventsOn(march.atDay(8)).map { it.title })
        assertEquals(listOf("point"), state.eventsOn(march.atDay(9)).map { it.title })
        assertEquals(0, state.eventsOn(march.atDay(10)).size)
        assertFalse(state.contains(march.plusMonths(1).atDay(1)))
        assertTrue(state.contains(march.atDay(10)))
    }

    @Test fun floatingDatesStayLocalAndTimedEventsMoveWhenTraveling() {
        val (slice, sources) = parseMonth(feed(listOf(
            event("flight", "2026-03-12T05:00:00Z", "2026-03-12T05:30:00Z"),
            event("date", "2026-03-12", "2026-03-13")
        ).joinToString(",")), march, eastern, now)
        val cache = CalendarCache().replace(slice, sources, march)
        val pacific = ZoneId.of("America/Los_Angeles")
        assertEquals(2, cache.state(eastern, now).eventsOn(march.atDay(12)).size)
        assertEquals("date", cache.state(pacific, now).eventsOn(march.atDay(12)).single().title)
        assertEquals("flight", cache.state(pacific, now).eventsOn(march.atDay(11)).single().title)
        assertFalse(cache.fresh(march, now, pacific))
    }

    @Test fun repeatedEventsAndCancelledInvites() {
        val first = event("recurring", "2026-03-02", "2026-03-03")
        val second = event("recurring", "2026-03-09", "2026-03-10")
        val dropped = event("cancelled", "2026-03-09", "2026-03-10", ""","eventStatus":"cancelled"""")
        val declined = event("declined", "2026-03-09", "2026-03-10", ""","responseStatus":"declined"""")
        assertEquals(2, state(first, first, second, dropped, declined).events.size)
    }

    @Test fun removingSourceAlsoPurgesOlderMonths() {
        val row = event("meeting", "2026-03-10", "2026-03-11")
        val (slice, sources) = parseMonth(feed(row), march, eastern, now)
        val previous = CalendarCache().replace(slice, sources, march)
        for (payload in listOf(feed(row, false), feed(row, hidden = true))) {
            val (next, selected) = parseMonth(payload, march.plusMonths(1), eastern, now)
            assertTrue(next.entries.isEmpty() && selected.isEmpty())
            assertTrue(previous.replace(next, selected, march).state(eastern, now).events.isEmpty())
        }
    }

    @Test fun partialResponseNeverBecomesEmptyMonth() {
        for (text in listOf("""{"accounts":[],"errors":[{}]}""", """{"accounts":[]}""",
            """{"accounts":[{"accountId":"a","calendars":[]}],"hasMore":true}""")) {
            assertFailsWith<IncompleteCalendar> { parseMonth(obj(text), march, eastern, now) }
        }
        assertFails { parseMonth(feed("""{"eventId":"bad"}"""), march, eastern, now) }
    }

    @Test fun boundedCacheKeepsCurrentMonthAndExpiresAfterHalfHour() {
        val (first, visible) = parseMonth(feed(), march, eastern, now)
        var cache = CalendarCache().replace(first, visible, march)
        for (n in 1..8) cache = cache.replace(first.copy(month = march.plusMonths(n.toLong()).toString()), visible, march)
        assertEquals(4, cache.months.size)
        assertTrue(cache.fresh(march, now.plusSeconds(1799), eastern))
        assertFalse(cache.fresh(march, now.plusSeconds(1800), eastern))
        assertFalse(cache.fresh(march, now.minusSeconds(1), eastern))
    }
}
