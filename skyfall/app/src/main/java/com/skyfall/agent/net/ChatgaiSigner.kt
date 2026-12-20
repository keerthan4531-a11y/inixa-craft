package com.skyfall.agent.net

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Exact port of the ChatGAI request signing from
 * `inixa-code-desktop/packages/opencode/src/inixa/direct-gateway.ts`:
 *
 *  payload + {bundle, nonce(32 alnum), version, timestamp}
 *  → signStr = sorted keys (minus SIGN_EXCLUDE) joined `key=dartValue(val)`
 *  → signature = sha1Hex(signStr + SALT)
 *  → security  = AES-CBC(key, iv, PKCS7) hex of the JSON payload
 *  → body { bundle, security, bundleId }
 *
 * dartValue mirrors Dart string interpolation: strings/numbers raw,
 * bools true/false, null "null", arrays "[a, b]", objects "{k: v}".
 * Nested rendering iterates the SAME JSONObject key order that the JSON
 * serializer emits, so our signStr matches the server's re-computation
 * over the decrypted payload.
 */
object ChatgaiSigner {

    const val AES_KEY = "Ka7Ya98107EdGXQa"          // UTF-8, 16 bytes, AES-CBC
    const val AES_IV = "yc0q2icx1oq4lijm"           // UTF-8, 16 bytes, PKCS7
    const val SALT = "t6KeG6aKR5pm65oWn5aqS6LWE57O757ufS2V2aW4uWWFuZw"
    const val BUNDLE = "com.aichatmaster.chat.gp"
    const val APP_VERSION = "2.6.8"

    val SIGN_EXCLUDE = setOf(
        "language", "type", "voice", "needVoice", "imageUrls",
        "botPrompt", "userId", "needSearch", "tonePrompt",
    )

    /** Friendly model id → wire id (CHATGAI_MODEL_MAP, 22 entries). */
    val MODEL_MAP: Map<String, String> = mapOf(
        "gpt-5.6-luna" to "GPT:gpt-5.6-luna",
        "gpt-5.6-luna-b" to "BOLATU:gpt-5.6-luna",
        "gpt-6-luna" to "GPT:gpt-6-luna",
        "gpt-6-luna-b" to "BOLATU:gpt-6-luna",
        "claude-haiku-4-5-20251001-b" to "BOLATU:claude-haiku-4-5-20251001",
        "claude-haiku-5-5" to "OPEN_ROUTER:anthropic/claude-haiku-5.5",
        "claude-haiku-5-5-b" to "BOLATU:claude-haiku-5-5",
        "gemini-2.0-flash-b" to "BOLATU:gemini-2.0-flash",
        "gemini-3-flash-b" to "BOLATU:gemini-3-flash-preview",
        "gemini-3.1-flash-lite-b" to "BOLATU:gemini-3.1-flash-lite-preview",
        "gemini-3.5-flash-lite" to "GEMINI:gemini-3.5-flash-lite",
        "gemini-3.5-flash-lite-b" to "BOLATU:gemini-3.5-flash-lite",
        "deepseek-3" to "DEEPSEEK:v3",
        "deepseek-3-0324" to "DEEPSEEK:v3-0324",
        "deepseek-3-1-250821" to "DEEPSEEK:v3-1-250821",
        "deepseek-3.2-no-thinking" to "DEEPSEEK:v3.2-no-thinking",
        "deepseek-v4-flash" to "DEEPSEEK_OFFICIAL:deepseek-v4-flash",
        "doubao-1-5-pro-32k" to "DOUBAO:doubao-1-5-pro-32k",
        "gemma-4-31b" to "OPEN_ROUTER:google/gemma-4-31b-it",
        "mistral-nemo" to "OPEN_ROUTER:mistralai/mistral-nemo",
        "step-3.5-flash" to "OPEN_ROUTER:step-3.5-flash",
        "step-3.5-flash-free" to "OPEN_ROUTER:step-3.5-flash-free",
    )

    fun wireModel(friendly: String): String = MODEL_MAP[friendly] ?: friendly

    /**
     * Build the encrypted `{bundle, security, bundleId}` body from the chat
     * payload (model + messages [+ imageUrls]).
     */
    fun buildBody(model: String, messages: List<Msg>): JSONObject {
        val payload = JSONObject()
        payload.put("model", model)
        val arr = JSONArray()
        for (m in messages) {
            arr.put(JSONObject().put("role", m.role).put("content", m.text))
        }
        payload.put("messages", arr)

        // imageUrls never enters the signature (SIGN_EXCLUDE) — vision only.
        val imageUrls = messages.flatMap { it.images }
        if (imageUrls.isNotEmpty()) {
            payload.put("imageUrls", JSONArray(imageUrls))
        }

        payload.put("bundle", BUNDLE)
        payload.put("nonce", randomNonce())
        payload.put("version", APP_VERSION)
        payload.put("timestamp", System.currentTimeMillis() / 1000)

        // 2-3. Sorted keys minus SIGN_EXCLUDE → signStr → sha1(signStr + SALT)
        val signKeys = payload.keys().asSequence()
            .filterNot { it in SIGN_EXCLUDE }
            .sorted()
            .toList()
        val signStr = signKeys.joinToString("&") { k -> "$k=${dartValue(payload.opt(k))}" }
        val signature = sha1Hex(signStr + SALT)

        // Signature rides inside the encrypted payload (sign → embed → encrypt);
        // it is added after signStr so it never signs itself.
        payload.put("signature", signature)

        // 4-5. AES-CBC hex → outer body
        val security = aesCbcHex(payload.toString())
        return JSONObject()
            .put("bundle", BUNDLE)
            .put("security", security)
            .put("bundleId", BUNDLE)
    }

    // ------------------------------------------------------------ primitives

    /** Dart-interpolation-style value rendering used by the sign string. */
    fun dartValue(v: Any?): String = when {
        v == null || v === JSONObject.NULL -> "null"
        v is Boolean -> v.toString()
        v is JSONArray -> (0 until v.length()).joinToString(", ") { dartValue(v.opt(it)) }
            .let { "[$it]" }
        v is JSONObject -> v.keys().asSequence().joinToString(", ") { k ->
            "$k: ${dartValue(v.opt(k))}"
        }.let { "{$it}" }
        else -> v.toString() // strings raw, numbers as-is
    }

    private fun randomNonce(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return (1..32).map { chars.random() }.joinToString("")
    }

    private fun sha1Hex(input: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { ((it.toInt()) and 0xff).toString(16).padStart(2, '0') }

    /** AES/CBC/PKCS7 (PKCS5Padding is the same for 16-byte blocks) → lowercase hex. */
    private fun aesCbcHex(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val key = SecretKeySpec(AES_KEY.toByteArray(Charsets.UTF_8), "AES")
        val iv = IvParameterSpec(AES_IV.toByteArray(Charsets.UTF_8))
        cipher.init(Cipher.ENCRYPT_MODE, key, iv)
        val out = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return out.joinToString("") { ((it.toInt()) and 0xff).toString(16).padStart(2, '0') }
    }
}
