package com.skyfall.agent.net

import java.io.IOException

/** One chat message: text plus zero or more JPEG frames (base64, no prefix). */
data class Msg(
    val role: String, // "system" | "user" | "assistant"
    val text: String,
    val images: List<String> = emptyList(),
)

class LlmException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Talks to one [Endpoint] directly from the phone: builds the OpenAI-style
 * JSON body, adds the provider's headers (Origin/UA/nonce), streams SSE.
 */
class LlmClient {

    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var nonceCache: Pair<String, Long>? = null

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
        val body = buildBody(model, messages)

        // Nonce providers expect it inside the JSON body — add before serialising.
        if (endpoint.nonceUrl != null) {
            val nonce = fetchNonce(endpoint.nonceUrl) ?: throw LlmException("nonce fetch failed")
            body.put("nonce", nonce)
        }

        val request = okhttp3.Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream, application/json")

        if (apiKey.isNotBlank()) request.header("Authorization", "Bearer $apiKey")
        endpoint.headers.forEach { (k, v) -> request.header(k, v) }

        val response = try {
            http.newCall(request.build()).execute()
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

    /** Non-streaming one-liner, used by the Settings "Test connection" button. */
    @Throws(LlmException::class)
    fun ping(endpoint: Endpoint, model: String, apiKey: String, baseUrlOverride: String = ""): String {
        val sb = StringBuilder()
        stream(endpoint, model, apiKey, listOf(Msg("user", "Reply with exactly: OK")), baseUrlOverride) {
            sb.append(it)
        }
        return sb.toString().ifBlank { "(no text)" }
    }

    private fun buildBody(model: String, messages: List<Msg>): org.json.JSONObject {
        val arr = org.json.JSONArray()
        for (m in messages) {
            val entry = org.json.JSONObject().put("role", m.role)
            if (m.images.isEmpty()) {
                entry.put("content", m.text)
            } else {
                val content = org.json.JSONArray()
                content.put(
                    org.json.JSONObject().put("type", "text").put("text", m.text)
                )
                for (b64 in m.images) {
                    content.put(
                        org.json.JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                org.json.JSONObject().put("url", "data:image/jpeg;base64,$b64"),
                            )
                    )
                }
                entry.put("content", content)
            }
            arr.put(entry)
        }
        return org.json.JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("stream", true)
    }

    /** GET the provider page and pull a WordPress-style nonce out of it. */
    private fun fetchNonce(pageUrl: String): String? {
        nonceCache?.let { (nonce, at) ->
            if (System.currentTimeMillis() - at < 10 * 60_000) return nonce
        }
        val request = okhttp3.Request.Builder().url(pageUrl).get().build()
        val html = try {
            http.newCall(request).execute().use { it.body?.string() ?: return null }
        } catch (_: Exception) {
            return null
        }
        val patterns = listOf(
            Regex("['\"]nonce['\"]\\s*:\\s*['\"]([a-fA-F0-9]{8,})['\"]"),
            Regex("name=[\"']ajax_nonce[\"']\\s+value=[\"']([a-fA-F0-9]{8,})[\"']"),
            Regex("nonce=([a-fA-F0-9]{8,})"),
        )
        for (p in patterns) {
            val m = p.find(html) ?: continue
            val nonce = m.groupValues[1]
            nonceCache = nonce to System.currentTimeMillis()
            return nonce
        }
        return null
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

private fun String.toMediaType(): okhttp3.MediaType =
    okhttp3.MediaType.get(this)

private fun org.json.JSONObject.toRequestBody(mediaType: okhttp3.MediaType): okhttp3.RequestBody =
    okhttp3.RequestBody.create(mediaType, toString())
