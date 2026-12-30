package com.chatr.studio

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckRuntime
import com.chatr.studio.engine.GenerationEngine
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live stress driver (not an assertion test): pushes real coding-project prompts through the
 * Duck.ai hidden-WebView backend on the emulator, one at a time, and logs what the engine does —
 * including any 429 ERR_USER_LIMIT / 418 ERR_CHALLENGE route rotations — until the list is done.
 *
 * Watch with:  adb logcat -s DuckStress:V ChatrEngine:V
 * Needs: emulator internet + available anonymous Duck.ai quota (or working public-proxy reserve).
 */
@RunWith(AndroidJUnit4::class)
class DuckLiveCodingStressInstrumentedTest {

    private companion object {
        const val TAG = "DuckStress"
    }

    private val app: ChatrApp get() = ApplicationProvider.getApplicationContext()

    private fun awaitCondition(timeoutMs: Long, stepMs: Long = 300, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(stepMs)
        }
        return cond()
    }

    @Test
    fun codingProjectsThroughLiveDuckAi() {
        val engine: GenerationEngine = app.engine
        val prevModel = engine.settings.value.model
        try {
            DuckRuntime.baseUrlOverride = null
            engine.updateSettings { it.copy(model = "gpt-6-luna", preferProxyFirst = false, memoryEnabled = false) }
            engine.clearProxies()
            engine.setActiveProxy(null)
            val ready = awaitCondition(60_000) {
                engine.status.value.webViewReady && engine.status.value.activeProxyLabel == "Direct connection"
            }
            Log.i(TAG, "setup ready=$ready status=${engine.status.value.detail} route=${engine.status.value.activeProxyLabel}")
            engine.newChat()

            val prompts = listOf(
                "Build a Python todo CLI app with JSON storage",
                "Write a Kotlin Android notes app with Room",
                "Create a Node.js URL shortener with Express and SQLite",
                "Write a Flask REST API for a bookstore",
                "Create an HTML CSS JS countdown timer",
                "Write a Rust CLI calculator with expression parsing",
                "Create a Go HTTP JSON server with two routes",
                "Write a Java binary search tree with insert and search",
                "Design SQL tables for a small blog",
                "Write a Python script to organize files by extension",
                "Create a TypeScript task queue class",
                "Write a C++ linked list implementation",
                "Create a bash backup script with tar",
                "Write a React stopwatch component in TypeScript",
                "Create a Python web scraper with requests and BeautifulSoup",
                "Write a Node.js WebSocket chat server",
                "Create a Python FastAPI todo service",
                "Write a Python password generator CLI",
                "Create a JavaScript expense tracker with localStorage",
                "Write a Go file hash checker CLI",
                "Create a Python pytest test for a calculator class",
                "Write a Dockerfile for a Node.js app",
                "Create a GitHub Actions workflow for Python tests",
                "Write a Python async HTTP client with httpx"
            )

            var completed = 0
            var failed = 0
            for ((idx, prompt) in prompts.withIndex()) {
                val label = "CodingStress[${idx + 1}/${prompts.size}]"
                val genBefore = engine.duckSessionGeneration()
                val t0 = System.currentTimeMillis()
                Log.i(TAG, "$label SEND: $prompt")
                engine.sendPrompt(prompt)

                val terminal = awaitCondition(240_000) {
                    engine.allMessages.value.any {
                        it.role == "assistant" && it.text == prompt &&
                            (it.status == MsgStatus.COMPLETED || it.status == MsgStatus.FAILED)
                    }
                }
                var msg = engine.allMessages.value.lastOrNull { it.role == "assistant" && it.text == prompt }
                if (!terminal && msg != null) {
                    Log.i(TAG, "$label TIMEOUT after ${System.currentTimeMillis() - t0}ms status=${msg.status} — cancelling")
                    engine.cancelMessage(msg.id)
                    failed++
                    continue
                }
                val dt = System.currentTimeMillis() - t0
                if (msg != null && msg.status == MsgStatus.COMPLETED) {
                    completed++
                    Log.i(
                        TAG,
                        "$label COMPLETED in ${dt}ms route=${msg.proxyLabel} answerChars=${msg.answer.length} " +
                            "rotated=${engine.duckSessionGeneration() - genBefore} sessionGen=${engine.duckSessionGeneration()} " +
                            "preview=${msg.answer.take(60).replace("\n", " ")}"
                    )
                } else {
                    failed++
                    Log.i(TAG, "$label FAILED in ${dt}ms detail=${msg?.statusDetail} route=${msg?.proxyLabel}")
                }
            }
            Log.i(TAG, "CodingStress DONE completed=$completed failed=$failed sessionGen=${engine.duckSessionGeneration()}")
        } finally {
            engine.updateSettings { it.copy(model = prevModel) }
        }
    }
}
