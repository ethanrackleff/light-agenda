package dev.rackleff.calendar

import java.io.IOException
import java.net.URLDecoder
import java.time.Instant
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Request
import okio.Buffer

private const val QR = """{"v":1,"client":"example","code":"abc+def","verifier":"abcdefghijklmnopqrstuvwxyz0123456789-_.~ABC","port":54321}"""
private val token = obj("""{"access_token":"access","refresh_token":"refresh","expires_in":3600}""")
private val payload = feed(event("example","2026-03-12","2026-03-13"))
private val valid = Credentials("example", "access", "refresh", now.epochSecond + 3600)
private fun reply(data: JsonObject = payload) = buildJsonObject {
    put("id", 1)
    putJsonObject("result") {
        putJsonArray("content") { addJsonObject { put("type", "text"); put("text", data.toString()) } }
    }
}

private fun Request.contents() = Buffer().also { body!!.writeTo(it) }.readUtf8()

private class MemoryStore(var snapshot: LocalData? = LocalData(valid)) : CalendarStore {
    override fun read() = snapshot
    override fun write(data: LocalData) {
        snapshot = Json.decodeFromString<LocalData>(Json.encodeToString(data))
    }
    override fun clear() { snapshot = null }
}

class SyncTest {
    @Test fun todayMovesAtLocalMidnightWithoutASync() = runBlocking {
        var time = Instant.parse("2027-01-01T04:59:59Z")
        val api = NotionCalendar { fail("Reading the local date should not require Notion") }
        val repo = CalendarRepository(MemoryStore(), api, { time }, { eastern })
        repo.open()
        assertEquals("2026-12-31", repo.state.value.today.toString())
        time = time.plusSeconds(1)
        repo.open()
        assertEquals("2027-01-01", repo.state.value.today.toString())
        assertNull(repo.state.value.lastSync)
    }

    @Test fun exchangesCodeOnceWithFixedIssuerAndNoRedirectOverride() {
        var calls = 0
        val api = NotionCalendar { request ->
            calls++
            assertEquals("https://mcp.notion.com/token", request.url.toString())
            assertTrue(request.body!!.isOneShot())
            val decoded = URLDecoder.decode(request.contents(), "UTF-8")
            assertTrue(decoded.contains("code=abc+def"))
            assertTrue(decoded.contains("redirect_uri=http://127.0.0.1:54321/callback"))
            assertTrue(decoded.contains("resource=https://mcp.notion.com/mcp"))
            assertTrue(decoded.contains("grant_type=authorization_code"))
            token
        }
        assertEquals(valid.expires, api.connect(QR, now).expires)
        for (bad in listOf(QR.replace("54321", "443"), QR.replace("ABC","~#"), "invalid", "{}"))
            assertFailsWith<BadCode> { api.connect(bad, now) }
        assertEquals(1, calls)
    }

    @Test fun onlyRequestsCalendarReadsAndUsesLocalMonthBoundariesAcrossDst() {
        val api = NotionCalendar { request ->
            assertEquals("POST", request.method)
            assertEquals("https://mcp.notion.com/mcp", request.url.toString())
            assertEquals("Bearer access", request.header("Authorization"))
            assertEquals("notion-calendar-list-events", request.header("Mcp-Name"))
            val body = obj(request.contents())
            val params = body.getValue("params").jsonObject
            assertEquals(request.header("Mcp-Method"), body.string("method"))
            assertEquals(request.header("Mcp-Name"), params.string("name"))
            assertEquals(request.header("MCP-Protocol-Version"),
                params.getValue("_meta").jsonObject.string("io.modelcontextprotocol/protocolVersion"))
            val args = params.getValue("arguments").jsonObject
            assertEquals("2026-03-01T05:00:00Z", args.string("timeMin"))
            assertEquals("2026-04-01T04:00:00Z", args.string("timeMax"))
            assertEquals("America/New_York", args.string("timeZone"))
            assertEquals("false", args.string("includeDeclinedInvites"))
            reply()
        }
        assertEquals(1, api.month(valid, march, eastern, now) { fail("Unexpected refresh") }.first.entries.size)
    }

    @Test fun handlesEventStreamAndJson() {
        val expected = reply()
        val stream = ": keepalive\r\n\r\ndata: {\"method\":\"progress\"}\n\nevent: message\ndata: $expected\n\n"
        assertEquals(expected, readMessage(Buffer().writeUtf8(stream), true))
        assertEquals(expected, readMessage(Buffer().writeUtf8(expected.toString()), false))
        assertFailsWith<ProtocolFailure> { readMessage(Buffer().writeUtf8(": no reply\n\n"), true) }
    }

    @Test fun rotatesOnceBeforeParallelSyncAndPersistsThroughOfflineFailure() = runBlocking {
        val store = MemoryStore(LocalData(Credentials("example", "old", "oldRefresh", now.epochSecond)))
        val refreshes = AtomicInteger()
        val reads = AtomicInteger()
        val api = NotionCalendar { request ->
            if (request.url.encodedPath == "/token") {
                assertTrue("refresh_token=oldRefresh" in request.contents())
                refreshes.incrementAndGet()
                token
            } else {
                assertEquals("refresh", store.snapshot!!.auth!!.refresh)
                assertEquals("Bearer access", request.header("Authorization"))
                if (reads.incrementAndGet() == 1) throw IOException()
                reply()
            }
        }
        val repo = CalendarRepository(store, api, { now }, { eastern })
        repo.sync()
        assertNotNull(repo.state.value.error)
        coroutineScope { repeat(5) { launch { repo.sync() } } }
        assertEquals(1, refreshes.get())
        assertEquals(2, reads.get())
        assertEquals("example", repo.state.value.events.single().title)
        assertNull(repo.state.value.error)
    }

    @Test fun connectPeriodicRetryRemovalAndDisconnect() = runBlocking {
        var time = now
        val store = MemoryStore(null)
        val calls = mutableListOf<String>()
        val api = NotionCalendar { request ->
            calls.add(request.url.encodedPath)
            when (calls.size) {
                1 -> token
                2 -> reply()
                3 -> throw IOException()
                4 -> reply(feed())
                else -> fail("Unexpected call")
            }
        }
        val repo = CalendarRepository(store, api, { time }, { eastern })
        repo.open()
        assertFalse(repo.state.value.connected)
        repo.pair(QR)
        assertEquals(listOf("Personal"), repo.state.value.sources)
        repo.periodic()
        time = time.plusSeconds(1799)
        repo.sync()
        assertEquals(2, calls.size)
        time = time.plusSeconds(1)
        repo.periodic()
        assertNotNull(repo.state.value.error)
        assertEquals(now, repo.state.value.lastSync)
        assertEquals(1, repo.state.value.events.size)
        val reopened = CalendarRepository(store, api, { time }, { eastern })
        reopened.open()
        assertEquals(1, reopened.state.value.events.size)
        reopened.sync(force = true)
        assertTrue(reopened.state.value.events.isEmpty())
        assertNotNull(reopened.state.value.lastSync)
        reopened.disconnect()
        reopened.periodic()
        assertFalse(reopened.state.value.connected)
        assertNull(store.snapshot)
        assertEquals(4, calls.size)
    }

    @Test fun invalidGrantStopsRetriesAndKeepsOfflineCopy() = runBlocking {
        val store = MemoryStore()
        var calls = 0
        val api = NotionCalendar {
            when (++calls) {
                1 -> reply()
                2 -> throw HttpFailure(401)
                3 -> throw HttpFailure(400)
                else -> fail("Invalid grant must not be retried")
            }
        }
        val repo = CalendarRepository(store, api, { now }, { eastern })
        repo.sync()
        repo.sync(force = true)
        repo.periodic()
        repo.sync(force = true)
        assertTrue(repo.state.value.reconnect)
        assertNull(store.snapshot!!.auth)
        assertEquals("example", repo.state.value.events.single().title)
        assertEquals(3, calls)
    }
}
