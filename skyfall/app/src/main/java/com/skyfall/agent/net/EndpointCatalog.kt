package com.skyfall.agent.net

/** How an endpoint wants its request body shaped. */
enum class BodyStyle { OPENAI, CHATGAI, MINIMAX, ERGO, TOOLXZ }

/**
 * Every endpoint the app can talk to, called directly from the phone.
 * No Skyfall server sits in between: the phone is the client and the brain.
 *
 * The four stealth providers (ChatGAI, MiniMax, Amazon Ergo, Toolxz) are
 * exact ports of `direct-gateway.ts`; everything else speaks plain
 * OpenAI-style JSON + SSE.
 */
data class Endpoint(
    val id: String,
    val label: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val needsKey: Boolean = false,
    val bodyStyle: BodyStyle = BodyStyle.OPENAI,
    val nonceUrl: String? = null,
    val modelMap: Map<String, String> = emptyMap(),
    val note: String? = null,
    val models: List<String>,
) {
    val experimental: Boolean get() = note != null
    fun labelWithFlag(): String = if (experimental) "$label (exp)" else label
}

object EndpointCatalog {

    /** Desktop-Chrome UA the stealth endpoints expect. */
    const val CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36"

    val all: List<Endpoint> = listOf(

        // ---- Plain OpenAI-style JSON + SSE --------------------------------
        Endpoint(
            id = "chatgpt-proxy",
            label = "ChatGPT Proxy",
            url = "https://chatgpt-proxy-chi-five.vercel.app/v1/chat/completions",
            // The proxy answers 401 "set CHATGPT_ACCESS_TOKEN" without a
            // Bearer token — the CLI supplied it from env, the phone must
            // paste it into Settings → API key.
            needsKey = true,
            models = listOf("gpt-6", "gpt-6-mini", "gpt-5-6", "gpt-5-6-mini"),
        ),
        Endpoint(
            id = "begamob",
            label = "Begamob",
            url = "https://chat-ai.begamob.com/api/v3/chat/stream",
            headers = mapOf(
                "Origin" to "https://chat-ai.begamob.com",
                "Referer" to "https://chat-ai.begamob.com/",
            ),
            models = listOf("gpt-5", "gpt-5-mini", "gemini-2.5-flash", "gpt-4o-mini-search"),
        ),
        Endpoint(
            id = "ovh",
            label = "OVHcloud AI",
            url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
            needsKey = true,
            models = listOf("ovh/deepseek-v4.1-flash", "ovh/qwen3-vl-30b-a3b", "ovh/gpt-oss-120b"),
        ),
        Endpoint(
            id = "pollinations",
            label = "Pollinations",
            url = "https://text.pollinations.ai/openai",
            models = listOf("gpt-oss-20b", "openai-fast", "mimo-v2.5"),
        ),
        Endpoint(
            id = "vireonix",
            label = "Vireonix",
            url = "https://vireonix.ai/v1/chat/completions",
            models = listOf("vireonix/auto"),
        ),
        Endpoint(
            id = "scoutcode",
            label = "ScoutCode",
            url = "https://scoutcode.dev/v1/chat/completions",
            headers = mapOf(
                "User-Agent" to "scoutcode-desktop/0.1",
                "x-scoutcode-desktop-guest" to "1",
                "x-scout-desktop-version" to "0.3.6",
            ),
            models = listOf(
                "scout/nemotron-3-ultra",
                "scout/nemotron-3.5-super-vl",
                "scout/agnes-3.0-flash",
                "scout/inkling-2-small",
            ),
        ),

        // ---- ChatGAI stealth: exact port (AES-CBC + salted SHA-1) ---------
        Endpoint(
            id = "chatgai",
            label = "ChatGAI Stealth",
            url = "https://api.chatgai.fun/common/sse/chat",
            bodyStyle = BodyStyle.CHATGAI,
            modelMap = ChatgaiSigner.MODEL_MAP,
            headers = mapOf(
                "UserType" to "app_user",
                "content-language" to "zh_CN",
                "x-bundle-id" to ChatgaiSigner.BUNDLE,
                "x-app-version" to ChatgaiSigner.APP_VERSION,
                "x-language" to "en",
                "x-device-type" to "android",
                "x-sys-type" to "android",
                "x-sys-version" to "13",
                "x-country" to "US",
                "Connection" to "close",
            ),
            models = listOf(
                "gpt-6-luna", "gpt-6-luna-b", "gpt-5.6-luna", "gpt-5.6-luna-b",
                "claude-haiku-5-5", "claude-haiku-5-5-b", "claude-haiku-4-5-20251001-b",
                "gemini-3.5-flash-lite", "gemini-3.5-flash-lite-b",
                "gemini-3.1-flash-lite-b", "gemini-3-flash-b", "gemini-2.0-flash-b",
                "deepseek-v4-flash", "deepseek-3", "deepseek-3-0324",
                "deepseek-3-1-250821", "deepseek-3.2-no-thinking",
                "doubao-1-5-pro-32k", "gemma-4-31b", "mistral-nemo",
                "step-3.5-flash", "step-3.5-flash-free",
            ),
        ),

        // ---- MiniMax: WordPress ajax + nonce (exact port) ------------------
        Endpoint(
            id = "minimax",
            label = "MiniMax",
            url = "https://minimax-ai.chat/wp-admin/admin-ajax.php",
            bodyStyle = BodyStyle.MINIMAX,
            nonceUrl = "https://minimax-ai.chat/",
            headers = mapOf(
                "Origin" to "https://minimax-ai.chat",
                "Referer" to "https://minimax-ai.chat/",
                "X-Requested-With" to "XMLHttpRequest",
                "User-Agent" to CHROME_UA,
            ),
            models = listOf("minimax", "minimax-m2"),
        ),

        // ---- Amazon Ergo: {think, messages} → OpenAI-style SSE -------------
        Endpoint(
            id = "amazon-ergo",
            label = "Amazon Ergo",
            url = "https://amazonergo.org/api/chat",
            bodyStyle = BodyStyle.ERGO,
            headers = mapOf(
                "Origin" to "https://amazonergo.org",
                "Referer" to "https://amazonergo.org/chat",
                "User-Agent" to CHROME_UA,
            ),
            models = listOf("amazon-ergo-1.0"),
        ),

        // ---- Toolxz: {messages, modelId, …} → SSE --------------------------
        Endpoint(
            id = "toolxz",
            label = "Toolxz",
            url = "https://www.toolxz.com/api/chat",
            bodyStyle = BodyStyle.TOOLXZ,
            headers = mapOf(
                "Origin" to "https://www.toolxz.com",
                "Referer" to "https://www.toolxz.com/chat",
                "User-Agent" to CHROME_UA,
            ),
            models = listOf("kimi-k3", "glm-5.2"),
        ),

        // ---- Still experimental -------------------------------------------
        Endpoint(
            id = "veoaifree",
            label = "VeoAI Proxy",
            url = "https://veoaifree.com/wp-content/themes/really-simple-child/veo-proxy.php",
            headers = mapOf(
                "Origin" to "https://veoaifree.com",
                "Referer" to "https://veoaifree.com/",
            ),
            note = "custom body shape needs the TS port",
            models = listOf(
                "claude-sonnet-5-thinking", "gpt-5.6-terra-reasoning",
                "kimi-k3-thinking", "grok-4.5", "grok-4.5-medium",
            ),
        ),
    )

    fun byId(id: String): Endpoint? = all.firstOrNull { it.id == id }

    /** Fallback: first endpoint that can serve [modelId]. */
    fun forModel(modelId: String): Endpoint? = all.firstOrNull { modelId in it.models }
}
