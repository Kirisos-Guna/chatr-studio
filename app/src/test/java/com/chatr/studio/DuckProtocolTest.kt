package com.chatr.studio

import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.MessageAttachment
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DuckProtocolTest {

    // ───────────────────────────── status parsing ─────────────────────────────

    @Test
    fun `status 200 with chat bit clear is available`() {
        val info = DuckProtocol.parseStatus(200, """{"status":"0","secondaryStatus":"0","statusV2":0,"grant":null}""")
        assertTrue(info.available)
        assertEquals(0, info.statusV2)
        assertEquals("0", info.status)
        assertNull(info.limitType)
        assertNull(info.resetAtMs)
    }

    @Test
    fun `status with statusV2 chat bit set is a user limit`() {
        val info = DuckProtocol.parseStatus(200, """{"status":"0","statusV2":1,"grant":null}""")
        assertFalse(info.available)
        assertEquals("ERR_USER_LIMIT", info.limitType)
    }

    @Test
    fun `status 2 means service limit`() {
        val info = DuckProtocol.parseStatus(200, """{"status":"2","statusV2":0}""")
        assertFalse(info.available)
        assertEquals("ERR_SERVICE_LIMIT", info.limitType)
    }

    @Test
    fun `status with blocked fixed-cost window is a user limit with reset time`() {
        val body = """{"status":"0","statusV2":0,"fixedCostWindowUsage":{"windows":[
            {"id":"six_hours","percentUsed":40,"resetAt":"2026-12-31T06:00:00.000Z","isBlocked":false},
            {"id":"day","percentUsed":100,"resetAt":"2026-12-31T00:00:00.000Z","isBlocked":true}
        ]}}"""
        val info = DuckProtocol.parseStatus(200, body)
        assertFalse(info.available)
        assertEquals("ERR_USER_LIMIT", info.limitType)
        assertEquals(Instant.parse("2026-12-31T00:00:00.000Z").toEpochMilli(), info.resetAtMs)
    }

    @Test
    fun `status without statusV2 is service unavailable`() {
        val info = DuckProtocol.parseStatus(200, """{"status":"0"}""")
        assertFalse(info.available)
        assertEquals("ERR_SERVICE_UNAVAILABLE", info.limitType)
    }

    @Test
    fun `status http 429 error payload is a limit`() {
        val body = """{"action":"error","status":429,"type":"ERR_USER_LIMIT"}"""
        val info = DuckProtocol.parseStatus(429, body)
        assertFalse(info.available)
        assertEquals("ERR_USER_LIMIT", info.limitType)
    }

    @Test
    fun `status http 418 challenge is a limit-class gate`() {
        val info = DuckProtocol.parseStatus(418, """{"action":"error","status":418,"type":"ERR_CHALLENGE","overrideCode":"edb3"}""")
        assertFalse(info.available)
        assertEquals("ERR_CHALLENGE", info.limitType)
    }

    @Test
    fun `status non-200 without type is not available and not classified as quota`() {
        val info = DuckProtocol.parseStatus(503, "gateway down")
        assertFalse(info.available)
        assertNull(info.limitType)
    }

    // ───────────────────────────── chat error classification ─────────────────────────────

    @Test
    fun `http 429 ERR_USER_LIMIT triggers limit recovery`() {
        val e = DuckProtocol.classifyChatError(429, """{"action":"error","status":429,"type":"ERR_USER_LIMIT"}""")
        assertTrue(e.limitHit)
        assertEquals("ERR_USER_LIMIT", e.type)
        assertEquals(429, e.status)
    }

    @Test
    fun `http 429 ERR_CONVERSATION_LIMIT triggers limit recovery`() {
        val e = DuckProtocol.classifyChatError(429, """{"action":"error","status":429,"type":"ERR_CONVERSATION_LIMIT"}""")
        assertTrue(e.limitHit)
    }

    @Test
    fun `in-stream error frame triggers limit recovery`() {
        val frame = """{"action":"error","status":429,"type":"ERR_ACCOUNT_LIMIT","fixedCostWindowUsage":{"windows":[]}}"""
        val e = DuckProtocol.classifyChatError(200, frame)
        assertTrue(e.limitHit)
        assertEquals("ERR_ACCOUNT_LIMIT", e.type)
    }

    @Test
    fun `http 418 ERR_CHALLENGE and ERR_BN_LIMIT rotate the route`() {
        assertTrue(DuckProtocol.classifyChatError(418, """{"action":"error","status":418,"type":"ERR_CHALLENGE","overrideCode":"edb3"}""").limitHit)
        assertTrue(DuckProtocol.classifyChatError(418, """{"action":"error","status":418,"type":"ERR_BN_LIMIT"}""").limitHit)
    }

    @Test
    fun `blocked fixed-cost window in error body triggers limit recovery`() {
        val body = """{"action":"error","status":200,"type":"ERR_SOMETHING","fixedCostWindowUsage":{"windows":[
            {"id":"month","percentUsed":100,"resetAt":"2027-01-01T00:00:00.000Z","isBlocked":true}
        ]}}"""
        val e = DuckProtocol.classifyChatError(200, body)
        assertTrue(e.limitHit)
    }

    @Test
    fun `bad request and network errors are not limit hits`() {
        val bad = DuckProtocol.classifyChatError(400, """{"action":"error","status":400,"type":"ERR_BAD_REQUEST"}""")
        assertFalse(bad.limitHit)
        assertFalse(bad.retryable)

        val net = DuckProtocol.classifyChatError(0, """{"type":"ERR_STREAM_NETWORK","message":"offline"}""", network = true)
        assertFalse(net.limitHit)
        assertTrue(net.retryable)
    }

    @Test
    fun `stream network type is retryable`() {
        val e = DuckProtocol.classifyChatError(0, """{"type":"ERR_STREAM_NETWORK","message":"Stream closed before [DONE]"}""")
        assertFalse(e.limitHit)
        assertTrue(e.retryable)
    }

    // ───────────────────────────── history builder ─────────────────────────────

    private fun msg(
        id: String,
        role: String,
        text: String,
        model: String = "gpt-6-luna",
        status: MsgStatus = MsgStatus.COMPLETED,
        answer: String = "",
        createdAt: Long,
        thread: String = "t1",
        sentPrompt: String = text
    ) = ChatMessage(
        id = id,
        threadId = thread,
        role = role,
        text = text,
        sentPrompt = sentPrompt,
        model = model,
        status = status,
        answer = answer,
        createdAt = createdAt
    )

    @Test
    fun `history maps duck turns into the live chat schema and appends current prompt`() {
        val prior = listOf(
            msg("u1", "user", "Hi", createdAt = 1),
            msg("a1", "assistant", "Hi", answer = "Hello there!", createdAt = 2),
            msg("u2", "user", "Remember MANGO", createdAt = 3),
            msg("a2", "assistant", "Remember MANGO", answer = "Got it, MANGO.", createdAt = 4),
            msg("cur", "user", "What word?", createdAt = 5, status = MsgStatus.QUEUED)
        )
        val arr = DuckProtocol.buildHistory(prior, prior.last())
        assertEquals(5, arr.length())

        val u1 = arr.getJSONObject(0)
        assertEquals("user", u1.getString("role"))
        assertEquals("text", u1.getJSONArray("content").getJSONObject(0).getString("type"))
        assertEquals("Hi", u1.getJSONArray("content").getJSONObject(0).getString("text"))

        val a1 = arr.getJSONObject(1)
        assertEquals("assistant", a1.getString("role"))
        assertEquals("", a1.getString("content"))
        assertEquals("Hello there!", a1.getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("text", a1.getJSONArray("parts").getJSONObject(0).getString("type"))

        val last = arr.getJSONObject(4)
        assertEquals("user", last.getString("role"))
        assertEquals("What word?", last.getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `history skips chatr image turns and non-completed assistant turns`() {
        val prior = listOf(
            msg("u1", "user", "draw a cat", model = "qwen_2.1_nsfw", createdAt = 1),
            msg("a1", "assistant", "draw a cat", model = "qwen_2.1_nsfw", createdAt = 2, status = MsgStatus.COMPLETED, answer = ""),
            msg("u2", "user", "hello", createdAt = 3),
            msg("a2", "assistant", "hello", createdAt = 4, status = MsgStatus.FAILED, answer = "partial"),
            msg("u3", "user", "hello again", createdAt = 5),
            msg("a3", "assistant", "hello again", createdAt = 6, answer = "Hi again"),
            msg("cur", "user", "next", createdAt = 7, status = MsgStatus.QUEUED)
        )
        val arr = DuckProtocol.buildHistory(prior, prior.last())
        // u2, u3, a3, cur → a2 failed excluded, chatr turn excluded
        assertEquals(4, arr.length())
        assertEquals("hello", arr.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals("hello again", arr.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals("Hi again", arr.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("next", arr.getJSONObject(3).getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `history drops a leading orphan assistant message after trimming`() {
        val prior = listOf(
            msg("u1", "user", "one", createdAt = 1),
            msg("a1", "assistant", "one", answer = "ans one", createdAt = 2),
            msg("u2", "user", "two", createdAt = 3),
            msg("b1", "assistant", "two", answer = "ans two", createdAt = 4),
            msg("cur", "user", "three", createdAt = 5, status = MsgStatus.QUEUED)
        )
        val arr = DuckProtocol.buildHistory(prior, prior.last(), maxMessages = 1)
        // takeLast(1) = [assistant "ans two"] → leading orphan assistant dropped → only current user prompt remains
        assertEquals(1, arr.length())
        assertEquals("user", arr.getJSONObject(0).getString("role"))
        assertEquals("three", arr.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `history does not duplicate the current turn's user message`() {
        // Real engine shape: the queued assistant node is created 1ms after its user message.
        val u1 = msg("u1", "user", "First", createdAt = 1)
        val a1 = msg("a1", "assistant", "First", answer = "One", createdAt = 2)
        val u2 = msg("u2", "user", "Second", createdAt = 3)
        val curA = msg("cur", "assistant", "Second", status = MsgStatus.QUEUED, answer = "", createdAt = 4)
        val arr = DuckProtocol.buildHistory(listOf(u1, a1, u2, curA), curA)
        assertEquals(3, arr.length())
        assertEquals("First", arr.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals("One", arr.getJSONObject(1).getJSONArray("parts").getJSONObject(0).getString("text"))
        val last = arr.getJSONObject(2)
        assertEquals("user", last.getString("role"))
        assertEquals("Second", last.getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test
    fun `history ignores messages from other threads`() {
        val prior = listOf(
            msg("u1", "user", "other thread", thread = "t2", createdAt = 1),
            msg("cur", "user", "mine", thread = "t1", createdAt = 2, status = MsgStatus.QUEUED)
        )
        val arr = DuckProtocol.buildHistory(prior, prior.last())
        assertEquals(1, arr.length())
        assertEquals("mine", arr.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text"))
    }

    // ───────────────────────────── attachments (PDF / images) ─────────────────────────────

    private fun tempAttachment(name: String, bytes: ByteArray, mime: String, isImage: Boolean): MessageAttachment {
        val f = File.createTempFile("ducktest-", "-${name.replace("/", "_")}")
        f.writeBytes(bytes)
        f.deleteOnExit()
        return MessageAttachment(
            id = "att-" + name,
            localPath = f.absolutePath,
            name = name,
            mimeType = mime,
            sizeBytes = bytes.size.toLong(),
            isImage = isImage
        )
    }

    @Test
    fun `history emits live file and image parts for attached user turns`() {
        val pdfBytes = "%PDF-1.4 mini test".toByteArray()
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val pdf = tempAttachment("secret.pdf", pdfBytes, "application/pdf", false)
        val png = tempAttachment("red.png", pngBytes, "image/png", true)

        val u1 = msg("u1", "user", "What is in these?", createdAt = 1).copy(attachments = listOf(pdf, png))
        val a1 = msg("a1", "assistant", "What is in these?", answer = "It says hi.", createdAt = 2)
        val u2 = msg("u2", "user", "And now?", createdAt = 3)
        val cur = msg("cur", "assistant", "And now?", status = MsgStatus.QUEUED, createdAt = 4)

        val arr = DuckProtocol.buildHistory(listOf(u1, a1, u2, cur), cur) { DuckProtocol.encodeAttachmentPart(it) }
        assertEquals(3, arr.length())

        val content = arr.getJSONObject(0).getJSONArray("content")
        assertEquals(3, content.length())

        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("What is in these?", content.getJSONObject(0).getString("text"))

        val filePart = content.getJSONObject(1)
        assertEquals("file", filePart.getString("type"))
        assertEquals("application/pdf", filePart.getString("mimeType"))
        assertEquals("secret.pdf", filePart.getString("filename"))
        assertEquals("base64", filePart.getString("encoding"))
        assertEquals(Base64.getEncoder().encodeToString(pdfBytes), filePart.getString("content"))

        val imagePart = content.getJSONObject(2)
        assertEquals("image", imagePart.getString("type"))
        assertEquals("image/png", imagePart.getString("mimeType"))
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes), imagePart.getString("image"))

        // The current turn had no attachments → text-only content.
        assertEquals(1, arr.getJSONObject(2).getJSONArray("content").length())
    }

    @Test
    fun `current turn attachments come from its own user message`() {
        val png = tempAttachment("shot.png", byteArrayOf(1, 2, 3), "image/png", true)
        val u1 = msg("u1", "user", "First", createdAt = 1)
        val a1 = msg("a1", "assistant", "First", answer = "ok", createdAt = 2)
        val u2 = msg("u2", "user", "Look at this", createdAt = 3).copy(attachments = listOf(png))
        val cur = msg("cur", "assistant", "Look at this", status = MsgStatus.QUEUED, createdAt = 4).copy(attachments = listOf(png))

        val arr = DuckProtocol.buildHistory(listOf(u1, a1, u2, cur), cur) { DuckProtocol.encodeAttachmentPart(it) }
        assertEquals(3, arr.length())
        // Prior turn untouched; current user message carries its attachment part.
        assertEquals(1, arr.getJSONObject(0).getJSONArray("content").length())
        val curContent = arr.getJSONObject(2).getJSONArray("content")
        assertEquals(2, curContent.length())
        assertEquals("image", curContent.getJSONObject(1).getString("type"))
        assertTrue(curContent.getJSONObject(1).getString("image").startsWith("data:image/png;base64,"))
    }

    @Test
    fun `encoder returning null skips attachment parts and missing files encode to null`() {
        val pdf = tempAttachment("gone.pdf", "%PDF-1.4 x".toByteArray(), "application/pdf", false)
        val u1 = msg("u1", "user", "Read", createdAt = 1).copy(attachments = listOf(pdf))
        val cur = msg("cur", "assistant", "Read", status = MsgStatus.QUEUED, createdAt = 2)

        val arr = DuckProtocol.buildHistory(listOf(u1, cur), cur) { null }
        assertEquals(1, arr.length())
        assertEquals(1, arr.getJSONObject(0).getJSONArray("content").length())

        // Missing local file → encodeAttachmentPart returns null.
        val missing = pdf.copy(localPath = pdf.localPath + ".nope")
        assertTrue(DuckProtocol.encodeAttachmentPart(missing) == null)
    }

    @Test
    fun `attachments-only turn still yields a leading empty text part`() {
        val pdf = tempAttachment("doc.pdf", "%PDF-1.4 doc".toByteArray(), "application/pdf", false)
        val u1 = msg("u1", "user", "", createdAt = 1).copy(attachments = listOf(pdf))
        val cur = msg("cur", "assistant", "", status = MsgStatus.QUEUED, createdAt = 2)

        val arr = DuckProtocol.buildHistory(listOf(u1, cur), cur) { DuckProtocol.encodeAttachmentPart(it) }
        assertEquals(1, arr.length())
        val content = arr.getJSONObject(0).getJSONArray("content")
        assertEquals(2, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("", content.getJSONObject(0).getString("text"))
        assertEquals("file", content.getJSONObject(1).getString("type"))
    }

    // ───────────────────────────── reasoning mode + customization ─────────────────────────────

    @Test
    fun `reasoning effort maps fast to none and reasoning to low per live model catalog`() {
        // gpt-6-luna: supportedReasoningEffort ["none","low"]
        assertEquals("none", DuckProtocol.reasoningEffortFor("gpt-6-luna", reasoningOn = false))
        assertEquals("low", DuckProtocol.reasoningEffortFor("gpt-6-luna", reasoningOn = true))
        // gpt-5.4-mini: ["none","low","medium"] — Reasoning maps to low (mode "reasoning"), not medium
        assertEquals("none", DuckProtocol.reasoningEffortFor("gpt-5.4-mini", reasoningOn = false))
        assertEquals("low", DuckProtocol.reasoningEffortFor("gpt-5.4-mini", reasoningOn = true))
        // claude-haiku-5-5 / gemma: ["none","low"]
        assertEquals("low", DuckProtocol.reasoningEffortFor("claude-haiku-5-5", reasoningOn = true))
        assertEquals("low", DuckProtocol.reasoningEffortFor("tinfoil/gemma4-31b", reasoningOn = true))
        // gpt-oss-120b: single effort ["low"] → always low (site's yO returns the only option)
        assertEquals("low", DuckProtocol.reasoningEffortFor("tinfoil/gpt-oss-120b", reasoningOn = false))
        assertEquals("low", DuckProtocol.reasoningEffortFor("tinfoil/gpt-oss-120b", reasoningOn = true))
        // mistral-small-2603: general model → effort omitted
        assertNull(DuckProtocol.reasoningEffortFor("mistral-small-2603", reasoningOn = true))
        assertNull(DuckProtocol.reasoningEffortFor("unknown-model", reasoningOn = true))
    }

    @Test
    fun `reasoning toggle availability matches model capability`() {
        assertTrue(DuckProtocol.supportsReasoningToggle("gpt-6-luna"))
        assertTrue(DuckProtocol.supportsReasoningToggle("gpt-5.4-mini"))
        assertTrue(DuckProtocol.supportsReasoningToggle("claude-haiku-5-5"))
        assertTrue(DuckProtocol.supportsReasoningToggle("tinfoil/gemma4-31b"))
        assertFalse(DuckProtocol.supportsReasoningToggle("tinfoil/gpt-oss-120b")) // only one effort
        assertFalse(DuckProtocol.supportsReasoningToggle("mistral-small-2603"))   // general model
        assertFalse(DuckProtocol.supportsReasoningToggle("qwen_2.1_nsfw"))
    }

    @Test
    fun `customization builder emits a flat metadata object with only non-default keys`() {
        assertNull(DuckProtocol.buildCustomization("Default", "Default", "   "))
        assertEquals(null, DuckProtocol.buildCustomization("BogusTone", "Default", ""))

        val ducky = DuckProtocol.buildCustomization("Ducky", "Default", "")!!
        assertEquals("Ducky", ducky.getString("tone"))
        assertFalse(ducky.has("length"))
        assertFalse(ducky.has("additionalInstructions"))

        val full = DuckProtocol.buildCustomization("Professional", "Shortest", " Always end with ZEBRA-FOX. ")!!
        assertEquals("Professional", full.getString("tone"))
        assertEquals("Shortest", full.getString("length"))
        assertEquals("Always end with ZEBRA-FOX.", full.getString("additionalInstructions"))
        assertEquals(3, full.length())
    }

    // ───────────────────────────── misc ─────────────────────────────

    @Test
    fun `duck models route to the duck provider and chatr models do not`() {
        for (opt in ModelCatalog.duckOptions) {
            assertTrue("expected duck provider for ${opt.key}", ModelCatalog.isDuck(opt.key))
            assertEquals(ModelCatalog.PROVIDER_DUCK, ModelCatalog.providerFor(opt.key))
        }
        for (opt in ModelCatalog.chatrOptions) {
            assertFalse(ModelCatalog.isDuck(opt.key))
            assertEquals(ModelCatalog.PROVIDER_CHATR, ModelCatalog.providerFor(opt.key))
        }
        assertFalse(ModelCatalog.isDuck("unknown-model"))
        assertTrue(ModelCatalog.titleFor("gpt-6-luna").isNotBlank())
    }

    @Test
    fun `iso reset timestamps parse with and without millis`() {
        assertEquals(Instant.parse("2026-12-31T00:00:00.000Z").toEpochMilli(), DuckProtocol.parseIsoMs("2026-12-31T00:00:00.000Z"))
        assertEquals(Instant.parse("2026-12-31T00:00:00Z").toEpochMilli(), DuckProtocol.parseIsoMs("2026-12-31T00:00:00Z"))
        assertNull(DuckProtocol.parseIsoMs(""))
        assertNull(DuckProtocol.parseIsoMs("not-a-date"))
    }

    @Test
    fun `status body with grant and extra fields still parses`() {
        val body = """{"status":"0","secondaryStatus":"0","statusV2":0,"grant":{"multiplier":2,"expiresAt":1799999999999},"features":{"x":true}}"""
        val info = DuckProtocol.parseStatus(200, body)
        assertTrue(info.available)
        // Ensure JSONArray/JSONObject helpers are exercised deterministically
        val arr = JSONArray().put(JSONObject().put("k", "v"))
        assertEquals("v", arr.getJSONObject(0).getString("k"))
    }
}
