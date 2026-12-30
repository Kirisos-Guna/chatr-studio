package com.chatr.studio

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckRuntime
import com.chatr.studio.engine.GenerationEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

/**
 * Live proof of the Duck.ai composer attachment feature (PDF documents + images):
 *  - addDuckAttachments imports a PDF and a downscaled PNG exactly like the `+` picker does,
 *  - the hidden-WebView bridge sends them as the live content parts
 *    ({type:"file",content,encoding:"base64",mimeType:"application/pdf",filename})
 *    and ({type:"image",mimeType,image:"data:image/png;base64,..."}),
 *  - the model answers from the PDF ("SECRET-4242") and from the image ("red"),
 *  - the follow-up turn re-sends the previous turn's attachment through the stateless history.
 *
 * Needs: emulator internet + available anonymous Duck.ai quota.
 */
@RunWith(AndroidJUnit4::class)
class DuckAttachmentLiveInstrumentedTest {

    private val app: ChatrApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: GenerationEngine
    private var prevModel: String = "qwen_2.1_nsfw"

    /** 586-byte valid single-page PDF with the text "SECRET-4242" (generated with correct xref offsets). */
    private val pdfBase64 =
        "JVBERi0xLjQKMSAwIG9iago8PCAvVHlwZSAvQ2F0YWxvZyAvUGFnZXMgMiAwIFIgPj4KZW5kb2JqCjIgMCBvYmoK" +
            "PDwgL1R5cGUgL1BhZ2VzIC9LaWRzIFszIDAgUl0gL0NvdW50IDEgPj4KZW5kb2JqCjMgMCBvYmoKPDwgL1R5cGUg" +
            "L1BhZ2UgL1BhcmVudCAyIDAgUiAvTWVkaWFCb3ggWzAgMCAyMDAgMjAwXSAvQ29udGVudHMgNCAwIFIgL1Jlc291" +
            "cmNlcyA8PCAvRm9udCA8PCAvRjEgNSAwIFIgPj4gPj4gPj4KZW5kb2JqCjQgMCBvYmoKPDwgL0xlbmd0aCA0MiA+" +
            "PgpzdHJlYW0KQlQgL0YxIDEyIFRmIDIwIDEwMCBUZCAoU0VDUkVULTQyNDIpIFRqIEVUCmVuZHN0cmVhbQplbmRv" +
            "YmoKNSAwIG9iago8PCAvVHlwZSAvRm9udCAvU3VidHlwZSAvVHlwZTEgL0Jhc2VGb250IC9IZWx2ZXRpY2EgPj4K" +
            "ZW5kb2JqCnhyZWYKMCA2CjAwMDAwMDAwMDAgNjU1MzUgZiAKMDAwMDAwMDAwOSAwMDAwMCBuIAowMDAwMDAwMDU4" +
            "IDAwMDAwIG4gCjAwMDAwMDAxMTUgMDAwMDAgbiAKMDAwMDAwMDI0MSAwMDAwMCBuIAowMDAwMDAwMzMzIDAwMDAw" +
            "IG4gCnRyYWlsZXIKPDwgL1NpemUgNiAvUm9vdCAxIDAgUiA+PgpzdGFydHhyZWYKNDAzCiUlRU9GCg=="

    private fun awaitCondition(timeoutMs: Long, stepMs: Long = 250, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(stepMs)
        }
        return cond()
    }

    @Before
    fun setUp() {
        engine = app.engine
        prevModel = engine.settings.value.model
        DuckRuntime.baseUrlOverride = null
        engine.updateSettings { it.copy(model = "gpt-6-luna", preferProxyFirst = false, memoryEnabled = false) }
        engine.clearProxies()
        engine.setActiveProxy(null)
        assertTrue(
            "Duck backend should reach live duck.ai (status=${engine.status.value})",
            awaitCondition(60_000) {
                engine.status.value.webViewReady && engine.status.value.activeProxyLabel == "Direct connection"
            }
        )
        engine.newChat()
    }

    @After
    fun tearDown() {
        engine.updateSettings { it.copy(model = prevModel) }
        engine.clearProxies()
    }

    private fun writeTestFiles(): Pair<File, File> {
        val dir = File(app.filesDir, "test_attach").apply { mkdirs() }
        val pdf = File(dir, "secret.pdf")
        pdf.writeBytes(Base64.getDecoder().decode(pdfBase64))

        val png = File(dir, "red.png")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        png.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bmp.recycle()
        return pdf to png
    }

    private fun awaitReply(threadId: String, prompt: String, timeoutMs: Long = 240_000): com.chatr.studio.data.ChatMessage? {
        awaitCondition(timeoutMs) {
            engine.allMessages.value.any {
                it.threadId == threadId && it.role == "assistant" && it.text == prompt &&
                    (it.status == MsgStatus.COMPLETED || it.status == MsgStatus.FAILED)
            }
        }
        return engine.allMessages.value.lastOrNull { it.threadId == threadId && it.role == "assistant" && it.text == prompt }
    }

    @Test
    fun pdfAndImageAttachmentsReachLiveDuckAi() {
        val (pdfFile, pngFile) = writeTestFiles()

        // ── 1) PDF attachment ──
        val pdfPrompt = "What is the secret code inside the attached PDF? Reply with only the code."
        engine.addDuckAttachments(listOf(Uri.fromFile(pdfFile)))
        assertTrue("PDF should be imported into the draft attachments",
            awaitCondition(15_000) { engine.draftAttachments.value.size == 1 })
        val pdfDraft = engine.draftAttachments.value.first()
        assertFalse("PDF attachment must not be flagged as image", pdfDraft.isImage)
        assertEquals("application/pdf", pdfDraft.mimeType)
        assertTrue("PDF name should end with .pdf: ${pdfDraft.name}", pdfDraft.name.lowercase().endsWith(".pdf"))

        engine.sendPrompt(pdfPrompt)
        assertTrue("draft attachments must be cleared into the queued turn",
            awaitCondition(5_000) { engine.draftAttachments.value.isEmpty() })
        val threadId = engine.activeThreadId.value ?: ""
        val pdfReply = awaitReply(threadId, pdfPrompt)
        assertNotNull("PDF prompt should produce an assistant message", pdfReply)
        assertEquals("PDF reply must complete: ${pdfReply!!.statusDetail}", MsgStatus.COMPLETED, pdfReply.status)
        assertTrue(
            "Model must read the PDF content ('SECRET-4242'), got: '${pdfReply.answer.take(200)}'",
            pdfReply.answer.contains("SECRET-4242")
        )
        assertEquals("PDF attachment must be stored on the turn", 1, pdfReply.attachments.size)

        // ── 2) Image attachment on the follow-up turn (previous PDF is re-sent through history) ──
        val imgPrompt = "What is the dominant color of this image? Answer in one word."
        engine.addDuckAttachments(listOf(Uri.fromFile(pngFile)))
        assertTrue("PNG should be imported and downscaled for the draft",
            awaitCondition(15_000) {
                engine.draftAttachments.value.size == 1 && engine.draftAttachments.value.first().isImage
            })
        val imgDraft = engine.draftAttachments.value.first()
        assertEquals("image/png", imgDraft.mimeType)

        engine.sendPrompt(imgPrompt)
        val imgReply = awaitReply(threadId, imgPrompt)
        assertNotNull("Image prompt should produce an assistant message", imgReply)
        assertEquals("Image reply must complete: ${imgReply!!.statusDetail}", MsgStatus.COMPLETED, imgReply.status)
        assertTrue(
            "Model must see the red image, got: '${imgReply.answer.take(200)}'",
            imgReply.answer.contains("red", ignoreCase = true)
        )
        assertEquals("image attachment must be stored on the turn", 1, imgReply.attachments.size)
    }
}
