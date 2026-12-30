package com.chatr.studio

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckRuntime
import com.chatr.studio.engine.GenerationEngine
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/**
 * End-to-end proof that the Duck.ai hidden-WebView backend recovers automatically when the
 * anonymous chat limit is reached — same contract as the Chatr invisible limit bypass.
 *
 * Host harness (run on the emulator host before this test):
 *     node test_harness/duck_mock_server.mjs
 *   :8791 = mock duck.ai origin ("direct" identity): issues the x-vqd-hash-1 JSA challenge,
 *           verifies the bridge's solved proof, and answers the first /chat with
 *           HTTP 429 {"type":"ERR_USER_LIMIT"}.
 *   :8792 = mock HTTP proxy ("fresh" identity): /status available, /chat streams a normal SSE answer.
 *
 * What runs for real on the emulator: the hidden WebView loads the mock origin, duck_bridge.js is
 * injected at document start, evaluates the JSA challenge in a sandboxed iframe, SHA-256s the
 * client_hashes, POSTs /chat, classifies 429 → the engine silently switches the ProxyController route,
 * rebuilds the WebView with duck cookies cleared, re-checks /status, and re-dispatches the SAME prompt.
 */
@RunWith(AndroidJUnit4::class)
class DuckLimitRecoveryInstrumentedTest {

    private val app: ChatrApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: GenerationEngine
    private var prevModel: String = "qwen_2.1_nsfw"

    private companion object {
        const val DIRECT_BASE = "http://10.0.2.2:8791"
        const val PROXY_HOST = "10.0.2.2"
        const val PROXY_PORT = 8792
        const val PROXY_LABEL = "10.0.2.2:8792"
    }

    private fun hostGet(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.requestMethod = "GET"
        conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        null
    }

    private fun awaitCondition(timeoutMs: Long, stepMs: Long = 200, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(stepMs)
        }
        return cond()
    }

    private fun countersOf(base: String): JSONObject {
        val body = hostGet("$base/__stats") ?: throw AssertionError("Mock harness not reachable at $base")
        return JSONObject(body).getJSONObject("counters")
    }

    @Before
    fun setUp() {
        engine = app.engine
        prevModel = engine.settings.value.model

        assertNotNull(
            "Host mock origin 10.0.2.2:8791 unreachable — start: node test_harness/duck_mock_server.mjs",
            hostGet("$DIRECT_BASE/__stats")
        )
        assertNotNull(
            "Host mock proxy 10.0.2.2:8792 unreachable — start: node test_harness/duck_mock_server.mjs",
            hostGet("http://10.0.2.2:$PROXY_PORT/__stats")
        )
        hostGet("$DIRECT_BASE/__reset")
        hostGet("http://10.0.2.2:$PROXY_PORT/__reset")

        DuckRuntime.baseUrlOverride = "$DIRECT_BASE/"
        engine.updateSettings { it.copy(model = "gpt-6-luna", preferProxyFirst = false, memoryEnabled = false) }
        engine.clearProxies()
        engine.addProxiesFromText("$PROXY_HOST:$PROXY_PORT") {}
        // Every run starts on the direct (soon-to-be-limited) route.
        engine.setActiveProxy(null)
        assertTrue(
            "Duck backend should be ready on the direct mock route (status=${engine.status.value})",
            awaitCondition(45_000) {
                engine.status.value.webViewReady &&
                    engine.status.value.activeProxyLabel == "Direct connection"
            }
        )
        engine.newChat()
    }

    @After
    fun tearDown() {
        engine.updateSettings { it.copy(model = prevModel) }
        engine.clearProxies()
        DuckRuntime.baseUrlOverride = null
    }

    /** Unique per run so persisted history from earlier runs can never satisfy the wait condition. */
    private fun uniquePrompt(label: String): String = "$label #${System.nanoTime()}"

    @Test
    fun limitReachedRecoversSilentlyOnFreshRouteAndCompletesSamePrompt() {
        val genBefore = engine.duckSessionGeneration()
        val prompt = uniquePrompt("Reply with pong")
        engine.sendPrompt(prompt)

        assertTrue(
            "Duck reply should reach a terminal state within 2 minutes",
            awaitCondition(120_000) {
                engine.allMessages.value.any {
                    it.role == "assistant" && it.text == prompt &&
                        (it.status == MsgStatus.COMPLETED || it.status == MsgStatus.FAILED)
                }
            }
        )
        val msg = engine.allMessages.value.last { it.role == "assistant" && it.text == prompt }

        // The 429 ERR_USER_LIMIT must never reach the UI — the prompt just completes.
        assertEquals(
            "Limit must be recovered silently (FAILED means it surfaced): ${msg.statusDetail}",
            MsgStatus.COMPLETED, msg.status
        )
        assertTrue(
            "Answer must come from the fresh-identity stream, was: '${msg.answer}'",
            msg.answer.contains("Recovered after limit.")
        )
        assertEquals("Reply must complete on the rotated proxy route", PROXY_LABEL, msg.proxyLabel)
        assertTrue(
            "Duck WebView must have been rebuilt for the fresh route (generation ${engine.duckSessionGeneration()} vs $genBefore)",
            engine.duckSessionGeneration() > genBefore
        )

        // Host-side evidence: the limit really fired on the direct route and the proxy identity served the reply.
        val direct = countersOf(DIRECT_BASE)
        val proxy = countersOf("http://10.0.2.2:$PROXY_PORT")
        assertTrue("direct route must have loaded the hidden page (pageLoads=${direct.optInt("pageLoads")})", direct.optInt("pageLoads") >= 1)
        assertTrue("direct route must have returned 429 ERR_USER_LIMIT (chat429=${direct.optInt("chat429")})", direct.optInt("chat429") >= 1)
        assertEquals("the bridge must have sent the live chat body (model)", "gpt-6-luna", direct.optString("lastModel"))
        assertTrue("bridge must send x-fe-version", direct.optBoolean("lastRequestHasFeVersion"))
        assertTrue("bridge must send x-fe-signals", direct.optBoolean("lastRequestHasSignals"))
        assertTrue("fresh identity must have completed the streamed reply (chat200=${proxy.optInt("chat200")})", proxy.optInt("chat200") >= 1)
        assertTrue("fresh route must have been loaded through the proxy (pageLoads=${proxy.optInt("pageLoads")})", proxy.optInt("pageLoads") >= 1)
    }

    @Test
    fun followUpTurnAfterRecoveryStaysOnFreshRouteAndSendsRealHistory() {
        val firstPrompt = uniquePrompt("First prompt")
        val secondPrompt = uniquePrompt("Second prompt")
        engine.sendPrompt(firstPrompt)
        assertTrue(
            "first prompt should complete after recovery",
            awaitCondition(120_000) {
                engine.allMessages.value.any { it.role == "assistant" && it.text == firstPrompt && it.status == MsgStatus.COMPLETED }
            }
        )
        val first = engine.allMessages.value.last { it.role == "assistant" && it.text == firstPrompt }

        // Second turn in the same thread — no new limit, route stays, full history is sent statelessly.
        engine.sendPrompt(secondPrompt)
        assertTrue(
            "second prompt should complete on the recovered route",
            awaitCondition(120_000) {
                engine.allMessages.value.any { it.role == "assistant" && it.text == secondPrompt && it.status == MsgStatus.COMPLETED }
            }
        )
        val second = engine.allMessages.value.last { it.role == "assistant" && it.text == secondPrompt }
        assertEquals(PROXY_LABEL, first.proxyLabel)
        assertEquals(PROXY_LABEL, second.proxyLabel)
        assertTrue(second.answer.contains("Recovered after limit."))

        val direct = countersOf(DIRECT_BASE)
        val proxy = countersOf("http://10.0.2.2:$PROXY_PORT")
        assertEquals("limit must fire exactly once (direct chat429=${direct.optInt("chat429")})", 1, direct.optInt("chat429"))
        assertTrue("both turns must be served by the fresh identity (chat200=${proxy.optInt("chat200")})", proxy.optInt("chat200") >= 2)
        // The second /chat must carry: user "First prompt", assistant parts(reply), user "Second prompt" = 3 messages.
        assertEquals("follow-up must send the real thread history", 3, proxy.optInt("lastMessageCount"))
        assertEquals("assistant history must use the live parts schema", "Recovered after limit.", proxy.optString("lastAssistantPartsText"))
    }
}
