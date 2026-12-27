package dev.rackleff.calendar

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.BufferedSource

private const val SERVER = "https://mcp.notion.com"
private const val RESOURCE = "$SERVER/mcp"
private const val TOOL = "notion-calendar-list-events"
private const val PROTOCOL = "2026-07-28"
private const val MAX_BYTES = 4L * 1024 * 1024

@Serializable
internal class Credentials(val client: String, val access: String, val refresh: String, val expires: Long)

internal class BadCode : Exception()
internal class Reauthorize : Exception()
internal class HttpFailure(val status: Int) : Exception()
internal class ProtocolFailure : Exception()

private val client by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(45, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).build()
}

private fun executeHttp(request: Request): JsonObject = client.newCall(request).execute().use { res ->
    if (!res.isSuccessful) throw HttpFailure(res.code)
    val body = res.body
    if (body.contentLength() > MAX_BYTES) throw ProtocolFailure()
    val stream = body.contentType()?.subtype == "event-stream"
    readMessage(body.source(), stream)
}

// Streamable HTTP can reply with a JSON object or an event stream containing
// keepalives and progress notifications before the response to request 1.
internal fun readMessage(source: BufferedSource, stream: Boolean): JsonObject {
    if (!stream) {
        if (source.request(MAX_BYTES + 1)) throw ProtocolFailure()
        return Json.parseToJsonElement(source.readUtf8()).jsonObject
    }
    val data = StringBuilder()
    var remaining = MAX_BYTES
    while (remaining > 0) {
        val line = if (source.exhausted()) null else source.readUtf8LineStrict(remaining)
        if (line.isNullOrEmpty()) {
            if (data.isNotEmpty()) {
                val response = Json.parseToJsonElement(data.toString()).jsonObject
                if (response.string("id") == "1") return response
                data.clear()
            }
            if (line == null) break
        } else if (line.startsWith("data:")) {
            data.appendLine(line.substring(5).removePrefix(" "))
        }
        remaining -= line.length + 1
    }
    throw ProtocolFailure()
}

internal class NotionCalendar(private val send: (Request) -> JsonObject = ::executeHttp) {
    fun connect(qr: String, now: Instant): Credentials {
        val data = try {
            require(qr.length <= 3000)
            Json.parseToJsonElement(qr).jsonObject
        } catch (_: IllegalArgumentException) { throw BadCode() }
        val clientId = data.string("client") ?: throw BadCode()
        val code = data.string("code") ?: throw BadCode()
        val verifier = data.string("verifier") ?: throw BadCode()
        val port = data.string("port")?.toIntOrNull() ?: throw BadCode()
        if (data.string("v") != "1" || port !in 1024..65535 ||
            !verifier.matches(Regex("[A-Za-z0-9._~-]{43,128}")) ||
            !listOf(clientId, code).all { s -> s.isNotEmpty() && s.all { it in '!'..'~' } }) throw BadCode()
        val form = FormBody.Builder().add("grant_type", "authorization_code")
            .add("redirect_uri", "http://127.0.0.1:$port/callback")
            .add("code_verifier", verifier).add("code", code)
        return try {
            token(clientId, form, now)
        } catch (_: Reauthorize) { throw BadCode() }
    }

    private fun token(id: String, form: FormBody.Builder, now: Instant): Credentials {
        val encoded = form.add("resource", RESOURCE).add("client_id", id).build()
        // Both kinds of grants are single use. HTTP retries could invalidate a rotated token.
        val body = object : RequestBody() {
            override fun contentType() = encoded.contentType()
            override fun contentLength() = encoded.contentLength()
            override fun writeTo(sink: BufferedSink) = encoded.writeTo(sink)
            override fun isOneShot() = true
        }
        val json = try {
            send(Request.Builder().url("$SERVER/token").header("Accept", "application/json")
                .header("User-Agent", "Agenda-LightPhone/0.1.2").post(body).build())
        } catch (ex: HttpFailure) {
            if (ex.status in 400..403) throw Reauthorize()
            throw ex
        }
        val access = json.string("access_token")?.takeIf { it.isNotBlank() } ?: throw Reauthorize()
        val refresh = json.string("refresh_token")?.takeIf { it.isNotBlank() } ?: throw Reauthorize()
        val seconds = json.string("expires_in")?.toLongOrNull() ?: 3600L
        return Credentials(id, access, refresh, now.epochSecond + seconds)
    }

    fun month(auth: Credentials, month: YearMonth, zone: ZoneId, now: Instant, store: (Credentials) -> Unit):
        Pair<MonthData, Map<String, String>> {
        fun renew(): Credentials {
            val form = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", auth.refresh)
            return token(auth.client, form, now).also(store)
        }
        var active = if (auth.expires <= now.epochSecond + 90) renew() else auth
        val payload = try {
            listEvents(active.access, month, zone)
        } catch (ex: HttpFailure) {
            if (ex.status != 401) throw ex
            if (active !== auth) throw Reauthorize()
            active = renew()
            listEvents(active.access, month, zone)
        }
        return parseMonth(payload, month, zone, now)
    }

    // No tool name, host, or request method comes from the QR code or event content.
    private fun listEvents(access: String, month: YearMonth, zone: ZoneId): JsonObject {
        fun boundary(m: YearMonth) = m.atDay(1).atStartOfDay(zone).toInstant().toString()
        val rpc = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            putJsonObject("params") {
                put("name", TOOL)
                putJsonObject("arguments") {
                    put("timeMin", boundary(month))
                    put("timeMax", boundary(month.plusMonths(1)))
                    put("timeZone", zone.id)
                    put("includeDeclinedInvites", false)
                }
                putJsonObject("_meta") {
                    put("io.modelcontextprotocol/protocolVersion", PROTOCOL)
                    putJsonObject("io.modelcontextprotocol/clientCapabilities") {}
                    putJsonObject("io.modelcontextprotocol/clientInfo") {
                        put("name", "agenda-lightphone")
                        put("version", "0.1.2")
                    }
                }
            }
        }
        val request = Request.Builder().url(RESOURCE)
            .header("Authorization", "Bearer $access")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", PROTOCOL)
            .header("Mcp-Method", "tools/call").header("Mcp-Name", TOOL)
            .post(rpc.toString().toRequestBody("application/json".toMediaType())).build()
        val response = send(request)
        if (response.string("id") != "1" || response["error"] != null) throw ProtocolFailure()
        val result = response["result"] as? JsonObject ?: throw ProtocolFailure()
        if (result["isError"]?.jsonPrimitive?.booleanOrNull == true) throw ProtocolFailure()
        (result["structuredContent"] as? JsonObject)?.let { if ("accounts" in it) return it }
        val text = result["content"]?.jsonArray?.singleOrNull()?.jsonObject?.string("text")
            ?: throw ProtocolFailure()
        return Json.parseToJsonElement(text).jsonObject
    }
}
