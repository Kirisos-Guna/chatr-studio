package com.chatr.studio.engine

import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.MessageAttachment
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.MsgStatus
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.time.Instant

/**
 * Pure-JVM Duck.ai protocol layer (no Android imports — fully unit-testable).
 *
 * Live flow verified against https://duck.ai (Dec 2026):
 *  1. GET  /duckchat/v1/status   (header x-vqd-accept: 1)
 *       → response header x-vqd-hash-1 = base64(obfuscated JSA challenge JS)
 *       → JSON body { status, statusV2, fixedCostWindowUsage?, grant, ... }
 *  2. The injected page bridge (assets/duck_bridge.js) evaluates the challenge in the
 *     real page, SHA-256s the client_hashes and base64s the proof.
 *  3. POST /duckchat/v1/chat     (X-Vqd-Hash-1: proof, x-fe-version, x-fe-signals)
 *       → SSE `data: {...}` frames; role:"assistant" + message fields are incremental deltas
 *       → response header x-vqd-hash-1 = challenge for the next turn
 *  4. Quota/limit failures arrive as HTTP 429/418 JSON
 *     { action:"error", status, type:"ERR_USER_LIMIT" | "ERR_CHALLENGE" | ... }
 *     or as an in-stream `{"action":"error", ...}` data frame.
 */
object DuckProtocol {
    const val PAGE_URL = "https://duck.ai/"
    const val STATUS_PATH = "/duckchat/v1/status"
    const val CHAT_PATH = "/duckchat/v1/chat"

    // statusV2 bitmask from the live duck.ai bundle: Chat=1, Images=2, Voice=4 (set bit = mode unavailable).
    const val STATUS_V2_CHAT = 1

    /** Error types that mean "this exit IP / identity is capped" → silently rotate to a fresh route. */
    private val LIMIT_TYPES = setOf(
        "ERR_USER_LIMIT",
        "ERR_ACCOUNT_LIMIT",
        "ERR_CONVERSATION_LIMIT",
        "ERR_RATE_LIMIT",
        "ERR_SERVICE_LIMIT",
        "ERR_IMAGE_GENERATION_LIMIT",
        "ERR_VOICE_LIMIT",
        // Anti-bot gates: the exit IP is throttled — same recovery as a reached quota limit.
        "ERR_CHALLENGE",
        "ERR_BN_LIMIT"
    )

    private val TRANSIENT_TYPES = setOf(
        "ERR_SERVICE_UNAVAILABLE",
        "ERR_STREAM_NETWORK",
        "ERR_STREAM_NOT_SAVED",
        "ERR_STREAM_EXPIRED"
    )

    // ───────────────────────────── Reasoning / Tools (live bundle model config) ─────────────────────────────

    /**
     * supportedReasoningEffort per Duck.ai Free model, read from the live model catalog.
     * modelType "general" (Mistral) has no reasoning mode → empty list (effort omitted).
     */
    private val MODEL_EFFORTS: Map<String, List<String>> = mapOf(
        "gpt-6-luna" to listOf("none", "low"),
        "gpt-5.4-mini" to listOf("none", "low", "medium"),
        "claude-haiku-5-5" to listOf("none", "low"),
        "mistral-small-2603" to emptyList(),
        "tinfoil/gpt-oss-120b" to listOf("low"),
        "tinfoil/gemma4-31b" to listOf("none", "low")
    )

    // effort → reasoning mode, exactly as the site's module 10766 maps them.
    private val EFFORT_TO_MODE: Map<String, String> = mapOf(
        "none" to "fast",
        "minimal" to "fast",
        "low" to "reasoning",
        "medium" to "extended_reasoning"
    )

    /** True when the model offers a Fast/Reasoning choice (reasoning model with >1 effort incl. "low"). */
    fun supportsReasoningToggle(model: String): Boolean {
        val efforts = MODEL_EFFORTS[model] ?: return false
        return efforts.size > 1 && efforts.contains("low")
    }

    /**
     * Mirrors the site's (0, q.Jl)(modelConfig, reasoningMode) effort picker:
     *  - Fast → "none", Reasoning → "low" (the first supported effort mapped to that mode)
     *  - single-effort reasoning models (gpt-oss-120b: ["low"]) always use their only effort
     *  - non-reasoning models (Mistral) → null → reasoningEffort omitted from the request
     */
    fun reasoningEffortFor(model: String, reasoningOn: Boolean): String? {
        val efforts = MODEL_EFFORTS[model] ?: return null
        if (efforts.isEmpty()) return null
        if (efforts.size <= 1) return efforts[0]
        val wanted = if (reasoningOn) "reasoning" else "fast"
        val direct = efforts.firstOrNull { EFFORT_TO_MODE[it] == wanted }
        if (direct != null) return direct
        val order = listOf("extended_reasoning", "reasoning", "fast")
        val idx = order.indexOf(wanted)
        if (idx >= 0) {
            for (i in idx + 1 until order.size) {
                val hit = efforts.firstOrNull { EFFORT_TO_MODE[it] == order[i] }
                if (hit != null) return hit
            }
        }
        return efforts[0]
    }

    val CUSTOM_TONES = listOf("Default", "Casual", "Professional", "Friendly", "Playful", "Empathetic", "Ducky")
    val CUSTOM_LENGTHS = listOf("Default", "Short", "Shortest")

    /**
     * Builds the flat `metadata.customization` object the live site sends ("Customize responses"):
     * { "tone": "...", "length": "...", "additionalInstructions": "..." } — only non-default keys.
     * Verified live: {tone:"Ducky"} → answers include "Quack!"; additionalInstructions are obeyed.
     */
    fun buildCustomization(tone: String, length: String, additionalInstructions: String): JSONObject? {
        val data = JSONObject()
        if (tone.isNotBlank() && tone != "Default" && tone in CUSTOM_TONES) data.put("tone", tone)
        if (length.isNotBlank() && length != "Default" && length in CUSTOM_LENGTHS) data.put("length", length)
        val extra = additionalInstructions.trim()
        if (extra.isNotEmpty()) data.put("additionalInstructions", extra)
        return if (data.length() > 0) data else null
    }

    data class StatusInfo(
        val httpStatus: Int,
        val available: Boolean,
        val status: String? = null,
        val statusV2: Int? = null,
        val limitType: String? = null,
        val resetAtMs: Long? = null
    )

    data class ChatError(
        val status: Int,
        val type: String?,
        val message: String,
        val limitHit: Boolean,
        val retryable: Boolean
    )

    /**
     * Parses a `/duckchat/v1/status` response the same way the duck.ai bundle does:
     *  - `status == "2"` → ERR_SERVICE_LIMIT
     *  - `statusV2` missing → ERR_SERVICE_UNAVAILABLE
     *  - `(statusV2 & Chat) != 0` → chat is blocked on this identity → ERR_USER_LIMIT
     *  - any `fixedCostWindowUsage.windows[].isBlocked == true` → ERR_USER_LIMIT (with resetAt)
     */
    fun parseStatus(httpStatus: Int, body: String?): StatusInfo {
        val raw = body?.trim().orEmpty()
        val json = runCatching { JSONObject(raw) }.getOrNull()
        val type = json?.optString("type", "")?.takeIf { it.isNotBlank() }
        val windows = blockedWindowInfo(json)

        if (httpStatus != 200) {
            val limit = httpStatus == 429 || httpStatus == 418 || (type != null && type in LIMIT_TYPES)
            return StatusInfo(
                httpStatus = httpStatus,
                available = false,
                status = json?.opt("status")?.toString(),
                statusV2 = null,
                limitType = when {
                    type != null -> type
                    limit -> "HTTP_$httpStatus"
                    else -> null
                },
                resetAtMs = if (limit) windows.second else null
            )
        }
        if (json == null) {
            return StatusInfo(httpStatus = httpStatus, available = false, limitType = "ERR_SERVICE_UNAVAILABLE")
        }

        val statusStr = json.opt("status")?.toString()
        val statusV2 = if (json.has("statusV2") && !json.isNull("statusV2")) json.optInt("statusV2", -1) else null
        val serviceLimit = statusStr == "2"
        val chatBitBlocked = statusV2 == null || (statusV2 and STATUS_V2_CHAT) != 0
        val blockedWindow = windows.first
        val available = !serviceLimit && !chatBitBlocked && !blockedWindow

        return StatusInfo(
            httpStatus = httpStatus,
            available = available,
            status = statusStr,
            statusV2 = statusV2,
            limitType = when {
                serviceLimit -> "ERR_SERVICE_LIMIT"
                blockedWindow || (statusV2 != null && chatBitBlocked) -> "ERR_USER_LIMIT"
                statusV2 == null -> "ERR_SERVICE_UNAVAILABLE"
                else -> null
            },
            resetAtMs = if (available) null else windows.second
        )
    }

    /**
     * Classifies a failed `/duckchat/v1/chat` call (HTTP error body OR in-stream action:"error" frame).
     */
    fun classifyChatError(httpStatus: Int, body: String?, network: Boolean = false): ChatError {
        val raw = body?.trim().orEmpty()
        val json = runCatching { JSONObject(raw) }.getOrNull()
        val type = json?.optString("type", "")?.takeIf { it.isNotBlank() }
            ?: json?.optString("errorType", "")?.takeIf { it.isNotBlank() }
        val status = if (httpStatus > 0) httpStatus else (json?.optInt("status", 0) ?: 0)
        val windows = blockedWindowInfo(json)

        val limitHit = !network && (
            status == 429 || status == 418 ||
                (type != null && type in LIMIT_TYPES) ||
                windows.first
            )
        val retriableFlag = json?.optBoolean("retriable", false) == true
        val retryable = network || status == 0 || status >= 500 || retriableFlag ||
            (type != null && type in TRANSIENT_TYPES)

        val message = json?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: type
            ?: if (status > 0) "Duck.ai request failed (HTTP $status)" else "Duck.ai network error"

        return ChatError(
            status = status,
            type = type,
            message = message,
            limitHit = limitHit,
            retryable = retryable
        )
    }

    /** Returns (anyWindowBlocked, earliestResetAtMs) from fixedCostWindowUsage.windows[]. */
    private fun blockedWindowInfo(json: JSONObject?): Pair<Boolean, Long?> {
        val usage = json?.optJSONObject("fixedCostWindowUsage") ?: return false to null
        val arr = usage.optJSONArray("windows") ?: return false to null
        var blocked = false
        var earliest: Long? = null
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            if (w.optBoolean("isBlocked", false)) {
                blocked = true
                val t = parseIsoMs(w.optString("resetAt", ""))
                if (t != null && (earliest == null || t < earliest)) earliest = t
            }
        }
        return blocked to earliest
    }

    fun parseIsoMs(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching {
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.parse(s)?.time
            }.getOrNull()
            ?: runCatching {
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).parse(s)?.time
            }.getOrNull()
    }

    /**
     * Builds the stateless `/duckchat/v1/chat` messages array for the assistant reply being generated.
     *  - Only Duck.ai turns of this thread are included (Chatr image turns are skipped).
     *  - assistant turns use the exact schema the live site sends:
     *      { "role":"assistant", "content":"", "parts":[{"type":"text","text": "..."}] }
     *  - user turns: { "role":"user", "content":[{"type":"text","text":"..."}, <attachment parts>] }
     *    where [encodeAttachment] turns each PDF/image attachment into its live part:
     *      file : { "type":"file",  "content":<base64>, "encoding":"base64", "mimeType":"application/pdf", "filename":"..." }
     *      image: { "type":"image", "mimeType":"image/png", "image":"data:image/png;base64,..." }
     *    (returns null to skip an attachment — e.g. missing file or over the request budget).
     */
    fun buildHistory(
        messages: List<ChatMessage>,
        current: ChatMessage,
        maxMessages: Int = 24,
        encodeAttachment: ((MessageAttachment) -> JSONObject?)? = null
    ): JSONArray {
        val ordered = messages
            .filter { it.threadId == current.threadId && it.createdAt < current.createdAt }
            .filter { ModelCatalog.isDuck(it.model) }
            .sortedBy { it.createdAt }
        // The current turn's own user message sits right before the assistant node being generated —
        // it is dropped from the prior list (the current prompt is appended once below) but its
        // attachments belong to the current turn.
        val currentTurnUser = ordered.lastOrNull()?.takeIf { it.role == "user" }
        val prior = ordered
            .dropLastWhile { it.role == "user" }
            .takeLast(maxMessages)
            .dropWhile { it.role == "assistant" }

        val arr = JSONArray()
        for (msg in prior) {
            when (msg.role) {
                "user" -> {
                    val text = msg.sentPrompt.ifBlank { msg.text }.trim()
                    val parts = attachmentParts(msg.attachments, encodeAttachment)
                    if (text.isEmpty() && parts.isEmpty()) continue
                    arr.put(userMessage(text, parts))
                }
                "assistant" -> {
                    if (msg.status != MsgStatus.COMPLETED) continue
                    val answer = msg.answer.trim()
                    if (answer.isEmpty()) continue
                    arr.put(assistantMessage(answer))
                }
            }
        }
        val currentAttachments = currentTurnUser?.attachments?.takeIf { it.isNotEmpty() } ?: current.attachments
        arr.put(
            userMessage(
                current.sentPrompt.ifBlank { current.text }.trim(),
                attachmentParts(currentAttachments, encodeAttachment)
            )
        )
        return arr
    }

    /** Encodes one locally stored attachment into the exact part the live duck.ai site sends. */
    fun encodeAttachmentPart(att: MessageAttachment): JSONObject? {
        val file = java.io.File(att.localPath)
        if (!file.exists() || file.length() == 0L) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
        return if (att.isImage) {
            val mime = att.mimeType.ifBlank { "image/png" }
            JSONObject()
                .put("type", "image")
                .put("mimeType", mime)
                .put("image", "data:$mime;base64,$b64")
        } else {
            JSONObject()
                .put("type", "file")
                .put("content", b64)
                .put("encoding", "base64")
                .put("mimeType", att.mimeType.ifBlank { "application/pdf" })
                .put("filename", att.name.ifBlank { "document.pdf" })
        }
    }

    private fun attachmentParts(
        attachments: List<MessageAttachment>,
        encode: ((MessageAttachment) -> JSONObject?)?
    ): List<JSONObject> {
        if (encode == null || attachments.isEmpty()) return emptyList()
        val out = ArrayList<JSONObject>(attachments.size)
        for (att in attachments) {
            val part = runCatching { encode(att) }.getOrNull() ?: continue
            out.add(part)
        }
        return out
    }

    private fun userMessage(text: String, attachmentParts: List<JSONObject> = emptyList()): JSONObject {
        val content = JSONArray()
        // Live schema always carries the text part first ({type:"text", text:""} for attachments-only turns).
        content.put(JSONObject().put("type", "text").put("text", text))
        attachmentParts.forEach { content.put(it) }
        return JSONObject().put("role", "user").put("content", content)
    }

    private fun assistantMessage(text: String): JSONObject =
        JSONObject()
            .put("role", "assistant")
            .put("content", "")
            .put("parts", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
}

/**
 * Runtime endpoint for the Duck.ai backend. Production always uses https://duck.ai/.
 * Instrumented tests point [baseUrlOverride] at the local mock origin so the full
 * hidden-WebView + bridge + engine recovery loop runs deterministically off-device.
 */
object DuckRuntime {
    @Volatile
    var baseUrlOverride: String? = null

    fun baseUrl(): String =
        baseUrlOverride?.trim()?.takeIf { it.isNotEmpty() } ?: DuckProtocol.PAGE_URL

    fun originRule(): String {
        return try {
            val u = URI(baseUrl())
            val scheme = u.scheme ?: "https"
            val host = u.host ?: "duck.ai"
            if (u.port > 0) "$scheme://$host:${u.port}" else "$scheme://$host"
        } catch (_: Exception) {
            "https://duck.ai"
        }
    }

    fun statusUrl(): String = baseUrl().trimEnd('/') + DuckProtocol.STATUS_PATH
}
