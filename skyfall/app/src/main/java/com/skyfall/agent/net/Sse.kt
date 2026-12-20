package com.skyfall.agent.net

import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Reads one chat-completion response as a stream of text deltas.
 *
 * Handles both shapes the catalog can return:
 *  - `text/event-stream`  → SSE `data:` lines until `[DONE]`
 *  - `application/json`   → a single non-streamed completion
 */
object Sse {

    @Throws(IOException::class)
    fun read(response: Response, onDelta: (String) -> Unit) {
        val body = response.body ?: throw IOException("empty response body")
        val type = body.contentType()
        val isEventStream = type?.subtype?.contains("event-stream") == true

        if (!isEventStream) {
            // Non-streaming JSON fallback (some proxies ignore stream:true).
            val text = body.string()
            extractFull(text)?.let(onDelta)
            return
        }

        val source = body.source()
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) continue          // SSE event boundary
            if (line.startsWith("event:")) continue
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") {
                if (payload == "[DONE]") break
                continue
            }
            extractDelta(payload)?.let(onDelta)
        }
    }

    /**
     * Pull the assistant text out of one SSE payload. OpenAI / Amazon-Ergo
     * style first (`choices[0].delta.content`), then the looser shapes the
     * stealth endpoints can emit (plain `text`, `content`, a string `delta`,
     * or the same paths nested under `data`).
     */
    private fun extractDelta(payload: String): String? = try {
        val obj = JSONObject(payload)
        fromChoices(obj)
            ?: obj.optString("text").takeIf { it.isNotEmpty() }
            ?: obj.optString("content").takeIf { it.isNotEmpty() }
            ?: (obj.opt("delta") as? String)?.takeIf { it.isNotEmpty() }
            ?: obj.optJSONObject("data")?.let { fromChoices(it) }
            ?: obj.optJSONObject("data")?.optString("text")?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null // keep-alive comments, partial JSON, other event types
    }

    private fun fromChoices(obj: JSONObject): String? {
        val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: return null
        val delta = choice.optJSONObject("delta")
            ?: choice.optJSONObject("message")
            ?: return null
        return textOf(delta) ?: choice.optString("text").takeIf { it.isNotEmpty() }
    }

    /** Pull `choices[0].message.content` out of a whole JSON body. */
    private fun extractFull(text: String): String? = try {
        val obj = JSONObject(text)
        val choice = obj.optJSONArray("choices")?.optJSONObject(0)
        val message = choice?.optJSONObject("message")
        (message?.let { textOf(it) })
            ?: obj.optString("output_text").takeIf { it.isNotBlank() }
            ?: obj.optString("text").takeIf { it.isNotBlank() }
            ?: obj.optJSONObject("data")?.optString("reply")?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /** content may be a string or a list of typed parts. */
    private fun textOf(container: JSONObject): String? {
        container.optString("content").takeIf { it.isNotEmpty() }?.let { return it }
        container.optString("text").takeIf { it.isNotEmpty() }?.let { return it }
        val parts = container.optJSONArray("content") ?: return null
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            when (val part = parts.opt(i)) {
                is String -> sb.append(part)
                is JSONObject -> part.optString("text").takeIf { it.isNotEmpty() }?.let(sb::append)
            }
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }

    /** Some gateways wrap everything: {"data": {...}} — used by extractFull only. */
    @Suppress("unused")
    private fun unwrap(obj: JSONObject): JSONObject =
        if (obj.has("data") && obj.opt("data") is JSONObject) obj.getJSONObject("data") else obj

    @Suppress("unused")
    private fun arrLen(a: JSONArray?): Int = a?.length() ?: 0
}
