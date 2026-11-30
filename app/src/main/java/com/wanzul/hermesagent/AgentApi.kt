package com.wanzul.hermesagent

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thin client for the Hermes gateway api_server surface.
 *
 * Every call goes to http://127.0.0.1:<tunnel port>, which only exists while the
 * SSH session is up — the API is never reachable from the network directly.
 */
class AgentApi(private val baseUrl: String, private val key: String) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // SSE turns can run for minutes
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile
    private var streamCall: Call? = null

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun builder(path: String): Request.Builder =
        Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")

    private fun getJson(path: String): JSONObject {
        val resp = client.newCall(builder(path).get().build()).execute()
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}: ${text.take(500)}")
            return JSONObject(text)
        }
    }

    private fun postJson(path: String, body: JSONObject): JSONObject {
        val resp = client
            .newCall(builder(path).post(body.toString().toRequestBody(jsonType)).build())
            .execute()
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}: ${text.take(500)}")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    fun health(): JSONObject = getJson("/health")

    fun models(): List<String> {
        val arr = getJson("/v1/models").optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id") }
    }

    fun sessions(limit: Int = 50): List<SessionInfo> {
        val root = getJson("/api/sessions?limit=$limit")
        val arr = root.optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            val title = o.optString("title").trim().ifBlank { "Untitled session" }
            val msgs = o.optInt("message_count", 0)
            val model = o.optString("model").ifBlank { o.optString("source", "hermes") }
            SessionInfo(id, title, "$model · $msgs msgs", o.optDouble("last_active", 0.0))
        }
    }

    fun createSession(title: String? = null): SessionInfo {
        val body = JSONObject()
        if (!title.isNullOrBlank()) body.put("title", title)
        val o = postJson("/api/sessions", body).optJSONObject("session")
            ?: throw IOException("Unexpected create-session response")
        val id = o.optString("id")
        if (id.isBlank()) throw IOException("Session created without an id")
        return SessionInfo(id, o.optString("title").ifBlank { "New session" }, "0 msgs", 0.0)
    }

    fun history(sessionId: String): List<UiMsg> {
        val root = getJson("/api/sessions/$sessionId/messages?order=oldest&limit=200")
        val arr = root.optJSONArray("data") ?: JSONArray()
        var key = 1L
        val out = ArrayList<UiMsg>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val role = o.optString("role")
            val content = o.opt("content")
            val text = when (content) {
                null, JSONObject.NULL -> ""
                is String -> content
                is JSONArray -> (0 until content.length())
                    .mapNotNull { content.optJSONObject(it)?.optString("text") }
                    .joinToString("\n")
                else -> content.toString()
            }
            val toolName = o.optString("tool_name")
            when {
                role == "user" && text.isNotBlank() ->
                    out.add(UiMsg(key++, MsgKind.USER, text = text))
                role == "assistant" && text.isNotBlank() ->
                    out.add(UiMsg(key++, MsgKind.AGENT, text = text))
                role == "tool" && toolName.isNotBlank() ->
                    out.add(UiMsg(key++, MsgKind.TOOL, tool = toolName, preview = text.take(160), state = 1))
            }
        }
        return out
    }

    fun cancelStream() {
        try {
            streamCall?.cancel()
        } catch (ignored: Throwable) {
        }
        streamCall = null
    }

    /**
     * One agent turn over SSE. Blocking — call from an IO dispatcher.
     * [onEvent] receives the event name and its JSON payload.
     */
    fun streamChat(sessionId: String, message: String, onEvent: (String, JSONObject) -> Unit) {
        val body = JSONObject().put("message", message).put("stream", true)
        val req = builder("/api/sessions/$sessionId/chat/stream")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(jsonType))
            .build()
        val call = client.newCall(req)
        streamCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val text = resp.body?.string().orEmpty()
                    throw IOException("HTTP ${resp.code}: ${text.take(500)}")
                }
                val source = resp.body?.source() ?: throw IOException("Empty stream body")
                var event = "message"
                val data = StringBuilder()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) {
                                val payload = data.toString()
                                data.setLength(0)
                                runCatching { JSONObject(payload) }.onSuccess { onEvent(event, it) }
                                event = "message"
                            }
                        }
                        line.startsWith(":") -> Unit                       // keepalive
                        line.startsWith("event:") -> event = line.substring(6).trim()
                        line.startsWith("data:") -> data.append(line.substring(5).trim())
                    }
                }
            }
        } finally {
            streamCall = null
        }
    }

    fun approve(runId: String, choice: String, requestId: String?) {
        val body = JSONObject().put("choice", choice)
        if (!requestId.isNullOrBlank()) body.put("request_id", requestId)
        postJson("/v1/runs/$runId/approval", body)
    }
}
