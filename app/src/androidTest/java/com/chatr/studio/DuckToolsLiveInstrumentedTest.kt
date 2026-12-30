package com.chatr.studio

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckRuntime
import com.chatr.studio.engine.GenerationEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live proof of the Duck.ai Reasoning mode + Tools menu against the real duck.ai backend:
 *  - Reasoning toggle → request reasoningEffort "low" → role:"reasoning" stream stored on the message
 *  - Customize responses → metadata.customization flat object (Ducky tone → "Quack", instructions obeyed)
 *  - Web Search → canUseWebSearch:true → web-sourced answer completes
 *  - Create Image → metadata.toolChoice {GenerateImage:true} → generated JPEG saved to localPaths
 *
 * Needs: emulator internet + available anonymous Duck.ai quota (routes rotate automatically on 418/429).
 */
@RunWith(AndroidJUnit4::class)
class DuckToolsLiveInstrumentedTest {

    private val app: ChatrApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: GenerationEngine
    private var prevModel: String = "qwen_2.1_nsfw"

    private fun awaitCondition(timeoutMs: Long, stepMs: Long = 300, cond: () -> Boolean): Boolean {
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
        engine.updateSettings {
            it.copy(
                model = "gpt-6-luna", preferProxyFirst = false, memoryEnabled = false,
                duckReasoning = false, duckWebSearch = false, duckCreateImage = false,
                duckCustomTone = "Default", duckCustomLength = "Default", duckCustomInstructions = ""
            )
        }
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
        engine.updateSettings {
            it.copy(
                model = prevModel,
                duckReasoning = false, duckWebSearch = false, duckCreateImage = false,
                duckCustomTone = "Default", duckCustomLength = "Default", duckCustomInstructions = ""
            )
        }
        engine.clearProxies()
    }

    private fun awaitReply(threadId: String, prompt: String, timeoutMs: Long = 300_000): ChatMessage? {
        awaitCondition(timeoutMs) {
            engine.allMessages.value.any {
                it.threadId == threadId && it.role == "assistant" && it.text == prompt &&
                    (it.status == MsgStatus.COMPLETED || it.status == MsgStatus.FAILED)
            }
        }
        return engine.allMessages.value.lastOrNull { it.threadId == threadId && it.role == "assistant" && it.text == prompt }
    }

    @Test
    fun reasoningModeStreamsReasoningAndAnswers() {
        engine.updateSettings { it.copy(duckReasoning = true) }
        val prompt = "A bat and a ball cost 1.10 dollars total. The bat costs 1.00 dollar more than the ball. What does the ball cost? Show your reasoning."
        engine.sendPrompt(prompt)
        val threadId = engine.activeThreadId.value ?: ""
        val msg = awaitReply(threadId, prompt)
        assertNotNull("reasoning prompt should produce a message", msg)
        assertEquals("reasoning reply must complete: ${msg!!.statusDetail}", MsgStatus.COMPLETED, msg.status)
        assertTrue(
            "answer should be the classic 0.05 / 5 cents result, got: '${msg.answer.take(200)}'",
            msg.answer.contains("0.05") || msg.answer.contains("5 cent", ignoreCase = true)
        )
        assertTrue(
            "Reasoning mode must stream reasoning text onto the message (len=${msg.reasoning.length})",
            msg.reasoning.isNotBlank()
        )
    }

    @Test
    fun customizationToneAndInstructionsAreApplied() {
        engine.updateSettings { it.copy(duckCustomTone = "Ducky") }
        val duckyPrompt = "Say hello in one short sentence."
        engine.sendPrompt(duckyPrompt)
        val threadId = engine.activeThreadId.value ?: ""
        val ducky = awaitReply(threadId, duckyPrompt)
        assertNotNull("ducky prompt should produce a message", ducky)
        assertEquals("status=${ducky!!.statusDetail}", MsgStatus.COMPLETED, ducky.status)
        assertTrue(
            "Ducky tone customization must be applied (expect Quack), got: '${ducky.answer.take(200)}'",
            ducky.answer.contains("quack", ignoreCase = true)
        )

        engine.updateSettings { it.copy(duckCustomTone = "Default", duckCustomInstructions = "Always end every reply with the word ZEBRA-FOX.") }
        val instrPrompt = "What is the capital of France?"
        engine.sendPrompt(instrPrompt)
        val instr = awaitReply(threadId, instrPrompt)
        assertNotNull("instructions prompt should produce a message", instr)
        assertEquals("status=${instr!!.statusDetail}", MsgStatus.COMPLETED, instr.status)
        assertTrue(
            "additionalInstructions must be obeyed (expect ZEBRA-FOX), got: '${instr.answer.take(200)}'",
            instr.answer.contains("ZEBRA-FOX")
        )
    }

    @Test
    fun webSearchToolCompletesWithSourcedAnswer() {
        engine.updateSettings { it.copy(duckWebSearch = true) }
        val prompt = "Search the web: what is the top technology news today?"
        engine.sendPrompt(prompt)
        val threadId = engine.activeThreadId.value ?: ""
        val msg = awaitReply(threadId, prompt)
        assertNotNull("web search prompt should produce a message", msg)
        assertEquals("web search reply must complete: ${msg!!.statusDetail}", MsgStatus.COMPLETED, msg.status)
        assertTrue(
            "web search answer should be a substantive answer, got: '${msg.answer.take(160)}'",
            msg.answer.trim().length >= 40
        )
    }

    @Test
    fun createImageToolSavesGeneratedImageLocally() {
        engine.updateSettings { it.copy(duckCreateImage = true) }
        val prompt = "Draw a red apple on a wooden table."
        engine.sendPrompt(prompt)
        val threadId = engine.activeThreadId.value ?: ""
        val msg = awaitReply(threadId, prompt)
        assertNotNull("create-image prompt should produce a message", msg)
        assertEquals("create-image reply must complete: ${msg!!.statusDetail}", MsgStatus.COMPLETED, msg.status)
        assertTrue("generated image must be saved locally", msg.localPaths.isNotEmpty())
        val file = File(msg.localPaths.first())
        assertTrue("generated image file must exist and be a real image (${file.absolutePath})", file.exists() && file.length() > 5_000)
    }
}
