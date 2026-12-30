package com.chatr.studio.data

import org.json.JSONArray

enum class MsgStatus {
    QUEUED,       // Waiting for engine readiness or session recovery
    SUBMITTING,   // create_v3 POST in flight
    GENERATING,   // Server accepted generation (202), polling for completion
    RESETTING,    // Free limit hit — rotating proxy / refreshing WebView session
    WAITING_IP,   // Limit hit, no proxy available — waiting for IP change or quota window reset
    COMPLETED,    // Images generated and downloaded locally
    FAILED,       // Terminal failure
    CANCELLED     // Stopped by operator
}

data class ChatThread(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long
)

/** A file/document/image attached to a Duck.ai chat turn (PDF or downscaled image, stored locally). */
data class MessageAttachment(
    val id: String = "",
    val localPath: String = "",       // copy inside filesDir/duck_attachments
    val name: String = "",            // display filename sent to duck.ai
    val mimeType: String = "",        // application/pdf | image/png | image/jpeg | image/webp | image/gif
    val sizeBytes: Long = 0L,
    val isImage: Boolean = false
)

data class ChatMessage(
    val id: String,
    val threadId: String,
    val role: String,                 // "user" or "assistant"
    val text: String,                 // Original prompt typed by operator (user) or info text (assistant)
    val sentPrompt: String = "",      // Exact prompt sent to model (may merge prior context)
    val model: String = "qwen_2.1_nsfw",
    val aspectRatio: String = "1:1",
    val resolution: String = "1k",
    val autoOptimize: Boolean = true,
    val status: MsgStatus = MsgStatus.QUEUED,
    val statusDetail: String = "",
    val memoryMerged: Boolean = false,
    val creationId: Long = 0L,
    val serverProjectId: Long = 0L,
    val requestToken: String = "",    // 21-char create_v3 request_id
    val remoteUrls: List<String> = emptyList(),
    val localPaths: List<String> = emptyList(),
    val remainingAfter: Int = -1,
    val exitIp: String = "",
    val proxyLabel: String = "",
    val genMode: String = "txt2img",
    val refImages: List<String> = emptyList(),
    val answer: String = "",          // Duck.ai assistant reply text (streamed + final)
    val reasoning: String = "",       // Duck.ai Reasoning-mode scratchpad (streamed role:"reasoning" text)
    val attachments: List<MessageAttachment> = emptyList(), // Duck.ai PDF / image attachments for this turn
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val isActive: Boolean
        get() = status == MsgStatus.QUEUED ||
            status == MsgStatus.SUBMITTING ||
            status == MsgStatus.GENERATING ||
            status == MsgStatus.RESETTING ||
            status == MsgStatus.WAITING_IP
}

enum class ProxyType { HTTP, SOCKS5 }

data class ProxyNode(
    val id: String,
    val host: String,
    val port: Int,
    val type: ProxyType = ProxyType.HTTP,
    val username: String = "",
    val password: String = "",
    val label: String = "",
    val lastOk: Boolean? = null,
    val latencyMs: Long = 0L,
    val exitIp: String = ""
) {
    val displayAddress: String get() = "$host:$port"
    val displayTitle: String
        get() = if (label.isNotBlank()) "$label ($host:$port)" else "$type · $host:$port"
    val hasAuth: Boolean get() = username.isNotEmpty()
    val proxyRule: String get() = "${type.name.lowercase()}://$host:$port"
}

data class DraftImageItem(
    val id: String,
    val localPath: String,
    val width: Int,
    val height: Int
)

data class QuotaState(
    val remaining: Int? = null,
    val windowLimit: Int = 3,
    val pendingTrials: Int = 0,
    val trialResetAt: Long? = null,
    val updatedAt: Long = 0L
)

enum class EnginePhase {
    STARTING,
    READY,
    GENERATING,
    RESETTING_SESSION,
    ROTATING_PROXY,
    WAITING_FOR_QUOTA,
    ERROR
}

data class EngineStatus(
    val phase: EnginePhase = EnginePhase.STARTING,
    val detail: String = "Starting backend WebView…",
    val webViewReady: Boolean = false,
    val projectId: Long = 0L,
    val publicIp: String? = null,
    val activeProxyId: String? = null,
    val activeProxyLabel: String = "Direct connection"
)

data class AppSettings(
    val themeMode: String = "dark",       // dark | light | system
    val memoryEnabled: Boolean = true,
    val autoOptimize: Boolean = true,
    val aspectRatio: String = "1:1",
    val model: String = "qwen_2.1_nsfw",
    val autoRotateProxy: Boolean = true,
    val autoDetectIp: Boolean = true,
    val preferProxyFirst: Boolean = false,
    val proxies: List<ProxyNode> = emptyList(),
    // Duck.ai composer options (mirror the duck.ai Fast/Reasoning picker + Tools menu)
    val duckReasoning: Boolean = false,          // false = Fast (reasoningEffort none), true = Reasoning
    val duckWebSearch: Boolean = false,          // Tools → Web Search
    val duckCreateImage: Boolean = false,        // Tools → Create Image (toolChoice GenerateImage)
    val duckCustomTone: String = "Default",      // Customize responses → tone
    val duckCustomLength: String = "Default",    // Customize responses → length
    val duckCustomInstructions: String = ""      // Customize responses → additional instructions
)

object ModelCatalog {
    const val PROVIDER_CHATR = "chatr"
    const val PROVIDER_DUCK = "duck"

    data class Option(
        val key: String,
        val title: String,
        val subtitle: String,
        val freeTrial: Boolean,
        val provider: String = PROVIDER_CHATR
    )

    // Verified from bundle_305 MODELS: qwen_2.1_nsfw and chatrxl have freeTrial = true for guests.
    val chatrOptions = listOf(
        Option("qwen_2.1_nsfw", "Qwen Uncensored Omini", "qwen_2.1_nsfw · Free trial model", true, PROVIDER_CHATR),
        Option("chatrxl", "ChatrXL Uncensored", "chatrxl · Free trial model", true, PROVIDER_CHATR)
    )

    // Duck.ai anonymous (Free tier) text-chat models — read live from the duck.ai model catalog
    // (entry.duckai.*.js, availableTo includes Free) and verified against /duckchat/v1/chat.
    val duckOptions = listOf(
        Option("gpt-6-luna", "GPT-6 Luna", "OpenAI · Duck.ai free chat", false, PROVIDER_DUCK),
        Option("gpt-5.4-mini", "GPT-5.4 mini", "OpenAI · Duck.ai free chat", false, PROVIDER_DUCK),
        Option("claude-haiku-5-5", "Claude Haiku 5.5", "Anthropic · Duck.ai free chat", false, PROVIDER_DUCK),
        Option("mistral-small-2603", "Mistral Small 4", "Mistral AI · Duck.ai free chat", false, PROVIDER_DUCK),
        Option("tinfoil/gpt-oss-120b", "gpt-oss 120B", "OpenAI open-weight · Duck.ai free chat", false, PROVIDER_DUCK),
        Option("tinfoil/gemma4-31b", "Gemma 4 31B", "Google · Duck.ai free chat", false, PROVIDER_DUCK)
    )

    val options = chatrOptions + duckOptions

    val aspectRatios = listOf("1:1", "3:2", "2:3", "4:3", "3:4", "16:9", "9:16")

    fun titleFor(key: String): String = options.firstOrNull { it.key == key }?.title ?: key

    fun providerFor(key: String): String = options.firstOrNull { it.key == key }?.provider ?: PROVIDER_CHATR

    fun isDuck(key: String): Boolean = providerFor(key) == PROVIDER_DUCK

    fun isKnown(key: String): Boolean = options.any { it.key == key }
}

internal fun List<String>.toJsonArrayString(): String {
    val arr = JSONArray()
    forEach { arr.put(it) }
    return arr.toString()
}

internal fun String.parseStringList(): List<String> {
    if (this.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(this)
        buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) add(s)
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

internal fun List<MessageAttachment>.toAttachmentsJsonString(): String {
    val arr = JSONArray()
    forEach { a ->
        arr.put(
            org.json.JSONObject()
                .put("id", a.id)
                .put("localPath", a.localPath)
                .put("name", a.name)
                .put("mimeType", a.mimeType)
                .put("sizeBytes", a.sizeBytes)
                .put("isImage", a.isImage)
        )
    }
    return arr.toString()
}

internal fun String.parseAttachments(): List<MessageAttachment> {
    if (this.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(this)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val path = o.optString("localPath", "")
                if (path.isBlank()) continue
                add(
                    MessageAttachment(
                        id = o.optString("id", ""),
                        localPath = path,
                        name = o.optString("name", "file"),
                        mimeType = o.optString("mimeType", ""),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        isImage = o.optBoolean("isImage", false)
                    )
                )
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}
