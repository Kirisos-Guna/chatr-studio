package com.chatr.studio

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckRuntime
import com.chatr.studio.engine.GenerationEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live smoke test: the hidden WebView loads the REAL https://duck.ai/, the injected duck_bridge.js
 * solves the live x-vqd-hash-1 JSA challenge in a sandboxed iframe, streams an SSE reply, and the
 * assistant bubble completes with real answer text.
 *
 * Needs: emulator internet + available anonymous Duck.ai quota on the direct IP.
 * (The deterministic limit-recovery proof is DuckLimitRecoveryInstrumentedTest with the host mock.)
 */
@RunWith(AndroidJUnit4::class)
class DuckLiveSmokeInstrumentedTest {

    private val app: ChatrApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: GenerationEngine
    private var prevModel: String = "qwen_2.1_nsfw"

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
        DuckRuntime.baseUrlOverride = null // production https://duck.ai/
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

    @Test
    fun hiddenWebViewBridgeAnswersFromLiveDuckAi() {
        val prompt = "Reply with the single word: pong (ref ${System.nanoTime()})"
        engine.sendPrompt(prompt)

        assertTrue(
            "Live Duck.ai reply should reach a terminal state",
            awaitCondition(180_000) {
                engine.allMessages.value.any {
                    it.role == "assistant" && it.text == prompt &&
                        (it.status == MsgStatus.COMPLETED || it.status == MsgStatus.FAILED)
                }
            }
        )
        val msg = engine.allMessages.value.last { it.role == "assistant" && it.text == prompt }
        assertEquals("Live reply must complete: ${msg.statusDetail}", MsgStatus.COMPLETED, msg.status)
        assertTrue(
            "Live answer should contain 'pong', was: '${msg.answer.take(200)}'",
            msg.answer.contains("pong", ignoreCase = true)
        )
    }
}
