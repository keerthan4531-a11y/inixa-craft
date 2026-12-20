package com.skyfall.agent.net

import android.text.Html
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One chat message: text plus zero or more JPEG frames (base64, no prefix). */
data class Msg(
    val role: String, // "system" | "user" | "assistant"
    val text: String,
    val images: List<String> = emptyList(),
)

class LlmException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Talks to one [Endpoint] directly from the phone. Body shape, headers and
 * response parsing follow the endpoint's [BodyStyle] — the four stealth
 * providers are exact ports of `direct-gateway.ts`.
 */
class LlmClient {

    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Streams assistant text for [messages] into [onDelta].
     * Blocking — call from a background thread.
     */
    @Throws(LlmException::class)
    fun stream(
        endpoint: Endpoint,
        model: String,
        apiKey: String,
        messages: List<Msg>,
        baseUrlOverride: String = "",
        onDelta: (String) -> Unit,
    ) {
        val url = baseUrlOverride.ifBlank { endpoint.url }
        val wireModel = endpoint.modelMap[model] ?: model

        if (endpoint.bodyStyle == BodyStyle.MINIMAX) {
            streamMinimax(endpoint, messages, url, onDelta)
            return
        }

        val body = when (endpoint.bodyStyle) {
            BodyStyle.CHATGAI ->
                ChatgaiSigner.buildBody(wireModel, messages).toJsonBody()

            BodyStyle.ERGO ->
                JSONObject()
                    .put("think", true)
                    .put("messages", msgArray(messages, withImages = false))
                    .toJsonBody()

            BodyStyle.TOOLXZ ->
                JSONObject()
                    .put("messages", msgArray(messages, withImages = false))
                    .put("modelId", wireModel)
                    .put("thinking", false)
                    .put("search", false)
                    .put("stream", true)
                    .toJsonBody()

            else ->
                JSONObject()
                    .put("model", wireModel)
                    .put("messages", msgArray(messages, withImages = true))
                    .put("stream", true)
                    .toJsonBody()
        }

        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Accept", "text/event-stream, application/json")

        // Encrypted app APIs carry no Bearer key.
        if (apiKey.isNotBlank() && endpoint.bodyStyle != BodyStyle.CHATGAI) {
            request.header("Authorization", "Bearer $apiKey")
        }
        endpoint.headers.forEach { (k, v) -> request.header(k, v) }

        if (endpoint.bodyStyle == BodyStyle.CHATGAI) {
            // Per-request device identity + IP spoofing (direct-gateway.ts).
            request.header("x-device-id", DEVICE_ID)
            val ip = randomIp()
            request.header("X-Forwarded-For", ip)
            request.header("X-Real-IP", ip)
            request.header("Client-IP", ip)
        }

        executeAndStream(request.build(), onDelta)
    }

    /** Non-streaming one-liner, used by the Settings "Test connection" button. */
    @Throws(LlmException::class)
    fun ping(endpoint: Endpoint, model: String, apiKey: String, baseUrlOverride: String = ""): String {
        val sb = StringBuilder()
        stream(endpoint, model, apiKey, listOf(Msg("user", "Reply with exactly: OK")), baseUrlOverride) {
            sb.append(it)
        }
        return sb.toString().ifBlank { "(no text)" }
    }

    // ------------------------------------------------------------- MiniMax

    /**
     * `action=minimax_chat&nonce=<nonce>&message=<prompt>` as a form post;
     * single JSON reply (`data.formatted || data.reply || data.message`),
     * HTML stripped.
     */
    private fun streamMinimax(
        endpoint: Endpoint,
        messages: List<Msg>,
        url: String,
        onDelta: (String) -> Unit,
    ) {
        val nonce = fetchMinimaxNonce(endpoint.nonceUrl ?: "https://minimax-ai.chat/")
        val form = FormBody.Builder()
            .add("action", "minimax_chat")
            .add("nonce", nonce)
            .add("message", flatten(messages))
            .build()

        val request = Request.Builder()
            .url(url)
            .post(form)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        endpoint.headers.forEach { (k, v) -> request.header(k, v) }

        val response = try {
            http.newCall(request.build()).execute()
        } catch (e: IOException) {
            throw LlmException("network: ${e.message}", e)
        }

        response.use { resp ->
            if (!resp.isSuccessful) throw LlmException("HTTP ${resp.code}")
            val raw = resp.body?.string() ?: throw LlmException("empty body")
            onDelta(parseMinimax(raw))
        }
    }

    private fun fetchMinimaxNonce(pageUrl: String): String {
        val html = try {
            http.newCall(Request.Builder().url(pageUrl).get().build())
                .execute().use { it.body?.string() ?: "" }
        } catch (_: Exception) {
            ""
        }
        // Exact pattern from direct-gateway.ts + its fallback.
        return Regex("\"nonce\":\"([a-f0-9]+)\"").find(html)?.groupValues?.get(1)
            ?: "03ea09a146"
    }

    private fun parseMinimax(raw: String): String {
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw LlmException("bad JSON: ${raw.take(200)}")
        }
        if (obj.has("success") && !obj.optBoolean("success")) {
            val msg = obj.optString("msg").ifBlank { obj.optString("message") }
            throw LlmException(msg.ifBlank { "minimax error" })
        }
        val data = obj.optJSONObject("data")
        var out = data?.optString("formatted").orEmpty()
        if (out.isEmpty()) out = data?.optString("reply").orEmpty()
        if (out.isEmpty()) out = data?.optString("message").orEmpty()
        if (out.isEmpty()) out = obj.optString("reply").orEmpty()
        if (out.isEmpty()) throw LlmException("no reply: ${raw.take(200)}")

        out = out.replace("]<]minimax[>[", "")
        out = Html.fromHtml(out, Html.FROM_HTML_MODE_LEGACY).toString()
        return out.trim()
    }

    private fun flatten(messages: List<Msg>): String =
        messages.joinToString("\n\n") { m ->
            when (m.role) {
                "system" -> "System: ${m.text}"
                "assistant" -> "Assistant: ${m.text}"
                else -> m.text
            }
        }

    // -------------------------------------------------------------- shared

    private fun executeAndStream(request: Request, onDelta: (String) -> Unit) {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw LlmException("network: ${e.message}", e)
        }

        response.use { resp ->
            if (!resp.isSuccessful) {
                val detail = try {
                    resp.body?.string()?.take(400)
                } catch (_: Exception) {
                    null
                }
                throw LlmException("HTTP ${resp.code}${detail?.let { ": $it" } ?: ""}")
            }
            try {
                Sse.read(resp, onDelta)
            } catch (e: IOException) {
                throw LlmException("stream: ${e.message}", e)
            }
        }
    }

    private fun msgArray(messages: List<Msg>, withImages: Boolean): JSONArray {
        val arr = JSONArray()
        for (m in messages) {
            val entry = JSONObject().put("role", m.role)
            if (!withImages || m.images.isEmpty()) {
                entry.put("content", m.text)
            } else {
                val content = JSONArray()
                content.put(JSONObject().put("type", "text").put("text", m.text))
                for (b64 in m.images) {
                    content.put(
                        JSONObject()
                            .put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                    )
                }
                entry.put("content", content)
            }
            arr.put(entry)
        }
        return arr
    }

    companion object {
        /** 16 hex chars, stable for the process (x-device-id). */
        private val DEVICE_ID: String =
            (1..16).joinToString("") { "0123456789abcdef".random().toString() }

        private fun randomIp(): String {
            val r = java.util.Random()
            var first = 1 + r.nextInt(223)
            if (first == 127) first = 126
            return "$first.${r.nextInt(256)}.${r.nextInt(256)}.${1 + r.nextInt(253)}"
        }
    }
}

private fun JSONObject.toJsonBody(): okhttp3.RequestBody =
    okhttp3.RequestBody.create(
        "application/json; charset=utf-8".toMediaType(),
        toString(),
    )

private fun String.toMediaType(): okhttp3.MediaType =
    okhttp3.MediaType.get(this)
