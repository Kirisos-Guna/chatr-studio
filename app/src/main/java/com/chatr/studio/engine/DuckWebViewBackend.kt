package com.chatr.studio.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.chatr.studio.data.ProxyNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Owns the hidden WebView that loads https://duck.ai/ as the Duck.ai chat backend.
 *
 * Mirrors [ChatrWebViewBackend] for the second provider:
 *  - injects assets/duck_bridge.js at document start so the bridge runs in the real duck.ai origin
 *    (cookies + JSA challenge DOM signals are genuine),
 *  - applies proxy overrides through androidx.webkit ProxyController (same global route as Chatr),
 *  - clears only duck.ai cookies when rotating identity (Chatr's session cookies stay intact),
 *  - streams SSE deltas to the engine via onJobEvent(jobId, "delta"|"completed"|"error", json).
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
class DuckWebViewBackend(
    private val context: Context,
    private val listener: WebViewBackendListener
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bridgeJsSource: String by lazy {
        context.assets.open("duck_bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    @Volatile var instanceToken: String = UUID.randomUUID().toString()
        private set
    @Volatile var webView: WebView? = null
        private set
    @Volatile var activeProxy: ProxyNode? = null
    @Volatile var isBridgeReady: Boolean = false
        private set

    /** Incremented on every WebView recreation (cookie clear + page reload). Used by tests/telemetry. */
    val sessionGeneration = AtomicInteger(0)

    private var hiddenContainer: FrameLayout? = null
    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<BridgeReply>>()
    @Volatile private var bridgeReadyDeferred: CompletableDeferred<Boolean>? = null

    private inner class BridgeApi(private val tokenAtCreation: String) {
        @JavascriptInterface
        fun onBridgeReady(token: String) {
            if (token != tokenAtCreation) return
            mainHandler.post {
                if (token != instanceToken) return@post
                isBridgeReady = true
                bridgeReadyDeferred?.complete(true)
                listener.onBridgeReady(token)
            }
        }

        @JavascriptInterface
        fun onBridgeResult(callId: String, ok: Boolean, json: String) {
            pendingResults.remove(callId)?.complete(BridgeReply(ok, json))
        }

        @JavascriptInterface
        fun onJobEvent(token: String, jobId: String, type: String, json: String) {
            if (token != tokenAtCreation || token != instanceToken) return
            listener.onJobEvent(token, jobId, type, json)
        }
    }

    fun attachHiddenToActivity(activity: android.app.Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = hiddenContainer
        if (existing != null && existing.parent == root) return

        if (existing != null) (existing.parent as? ViewGroup)?.removeView(existing)

        // Non-intercepting transparent container underneath ComposeView (same trick as Chatr backend).
        val container = object : FrameLayout(activity) {
            override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
            override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false
        }
        container.alpha = 0f
        container.visibility = View.VISIBLE
        container.isClickable = false
        container.isFocusable = false
        container.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        root.addView(
            container,
            0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        hiddenContainer = container

        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            container.addView(wv, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
    }

    fun currentUserAgent(): String =
        webView?.settings?.userAgentString ?: WebSettings.getDefaultUserAgent(context)

    suspend fun setProxyOverride(proxy: ProxyNode?): Boolean = withContext(Dispatchers.Main) {
        activeProxy = proxy
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            return@withContext (proxy == null)
        }
        val deferred = CompletableDeferred<Boolean>()
        val mainExecutor = Executor { r -> mainHandler.post(r) }
        try {
            val controller = ProxyController.getInstance()
            if (proxy == null) {
                controller.clearProxyOverride(mainExecutor) { deferred.complete(true) }
            } else {
                val config = ProxyConfig.Builder().addProxyRule(proxy.proxyRule).build()
                controller.setProxyOverride(config, mainExecutor) { deferred.complete(true) }
            }
        } catch (_: Exception) {
            deferred.complete(false)
        }
        withTimeoutOrNull(12_000) { deferred.await() } ?: false
    }

    /**
     * Destroys the current WebView and loads a fresh duck.ai page.
     * [clearCookies] expires ONLY duck.ai cookies (never Chatr's session cookies).
     * [clearStorage] is accepted for interface parity but intentionally does not call the global
     * WebStorage.deleteAllData() — that would wipe Chatr's localStorage device seed as well.
     */
    suspend fun recreateWebView(clearCookies: Boolean = true, @Suppress("UNUSED_PARAMETER") clearStorage: Boolean = false) =
        withContext(Dispatchers.Main) {
            instanceToken = UUID.randomUUID().toString()
            val newToken = instanceToken
            isBridgeReady = false
            bridgeReadyDeferred = CompletableDeferred()

            pendingResults.values.forEach { it.complete(BridgeReply(false, "{\"message\":\"session reset\"}")) }
            pendingResults.clear()

            webView?.let { old ->
                try {
                    old.stopLoading()
                    (old.parent as? ViewGroup)?.removeView(old)
                    old.removeJavascriptInterface("DuckBridge")
                    old.destroy()
                } catch (_: Exception) {}
            }
            webView = null

            if (clearCookies) clearDuckCookies()

            val wv = WebView(context)
            wv.setBackgroundColor(android.graphics.Color.BLACK)
            wv.alpha = 1f
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = false
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(wv, true)
            WebView.setWebContentsDebuggingEnabled(true)
            wv.addJavascriptInterface(BridgeApi(newToken), "DuckBridge")

            val bootstrapJs = buildBootstrapScript(newToken)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                try {
                    WebViewCompat.addDocumentStartJavaScript(wv, bootstrapJs, setOf(DuckRuntime.originRule()))
                } catch (_: Exception) {}
            }

            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme?.lowercase()
                    return !(scheme == "http" || scheme == "https")
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null && isBridgeUrl(url)) {
                        view.evaluateJavascript("if(!window.__DuckBridge){\n$bootstrapJs\n}", null)
                    }
                    listener.onWebViewStateChanged(true, url)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    if (url != null && isBridgeUrl(url)) {
                        val cfg = JSONObject().put("token", newToken).toString()
                        view.evaluateJavascript(
                            "if(window.__DuckBridge){window.__DuckBridge.configure(${JSONObject.quote(cfg)});}",
                            null
                        )
                    }
                    listener.onWebViewStateChanged(false, url)
                }

                override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                    val p = activeProxy
                    if (p != null && p.hasAuth && p.host.equals(host, ignoreCase = true)) {
                        handler.proceed(p.username, p.password)
                    } else {
                        handler.cancel()
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    super.onReceivedError(view, request, error)
                    if (request.isForMainFrame) {
                        val desc: String = try { error.description?.toString() ?: "load error" } catch (_: Exception) { "load error" }
                        if (!desc.contains("ERR_ABORTED", ignoreCase = true)) {
                            listener.onWebViewError("Duck WebView load: $desc")
                        }
                    }
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError?) {
                    handler.cancel()
                }
            }

            wv.webChromeClient = WebChromeClient()

            val host = hiddenContainer
            if (host != null) {
                host.addView(wv, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ))
            }
            wv.visibility = View.VISIBLE
            wv.onResume()
            try { wv.resumeTimers() } catch (_: Exception) {}

            webView = wv
            sessionGeneration.incrementAndGet()
            wv.loadUrl(DuckRuntime.baseUrl())
        }

    private fun isBridgeUrl(url: String): Boolean = url.startsWith(DuckRuntime.originRule())

    /** Expire only the cookies visible on the Duck.ai origin so Chatr's session is not disturbed. */
    private suspend fun clearDuckCookies() {
        val cm = CookieManager.getInstance()
        val urls = buildList {
            add(DuckRuntime.baseUrl())
            if (DuckRuntime.baseUrlOverride.isNullOrBlank()) {
                add("https://duck.ai/")
                add("https://duckduckgo.com/")
            }
        }.distinct()

        val targets = ArrayList<Pair<String, String>>()
        for (u in urls) {
            val cookie = try { cm.getCookie(u) } catch (_: Exception) { null } ?: continue
            cookie.split(';').forEach { part ->
                val name = part.trim().substringBefore('=').trim()
                if (name.isNotEmpty()) targets.add(u to name)
            }
        }
        if (targets.isEmpty()) return

        suspendCancellableCoroutine<Unit> { cont ->
            var pending = targets.size
            val done = ValueCallback<Boolean> {
                pending--
                if (pending <= 0 && cont.isActive) {
                    try { cm.flush() } catch (_: Exception) {}
                    cont.resume(Unit)
                }
            }
            for ((u, name) in targets) {
                try {
                    cm.setCookie(u, "$name=; Max-Age=0; path=/", done)
                } catch (_: Exception) {
                    pending--
                }
            }
            if (pending <= 0 && cont.isActive) cont.resume(Unit)
        }
    }

    private fun buildBootstrapScript(token: String): String {
        val cfg = JSONObject().put("token", token).toString()
        return "window.__DUCK_BOOTSTRAP__=$cfg;\n$bridgeJsSource\n"
    }

    suspend fun awaitBridgeReady(timeoutMs: Long = 30_000): Boolean = withContext(Dispatchers.Main) {
        if (isBridgeReady) return@withContext true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isBridgeReady) return@withContext true
            val wv = webView
            if (wv != null) {
                val present = suspendCancellableCoroutine<String> { cont ->
                    try {
                        wv.evaluateJavascript("(window.__DuckBridge && window.__DuckBridge.__installed) ? 'yes' : 'no'") { v ->
                            if (cont.isActive) cont.resume(v ?: "no")
                        }
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume("no")
                    }
                }
                if (present.contains("yes")) {
                    val cfg = JSONObject().put("token", instanceToken).toString()
                    wv.evaluateJavascript(
                        "window.__DUCK_BOOTSTRAP__=$cfg; window.__DuckBridge.configure(${JSONObject.quote(cfg)});",
                        null
                    )
                    isBridgeReady = true
                    bridgeReadyDeferred?.complete(true)
                    return@withContext true
                }
            }
            delay(300)
        }
        isBridgeReady
    }

    suspend fun callBridgeRaw(method: String, args: List<String>, timeoutMs: Long = 25_000): BridgeReply =
        withContext(Dispatchers.Main) {
            val callId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<BridgeReply>()
            pendingResults[callId] = deferred

            val argsJson = args.joinToString(",") { JSONObject.quote(it) }
            val fullCallIdArg = JSONObject.quote(callId)
            val argList = if (args.isEmpty()) fullCallIdArg else "$argsJson,$fullCallIdArg"
            val script = "(window.__DuckBridge && typeof window.__DuckBridge.$method === 'function') ? (window.__DuckBridge.$method($argList), 'dispatched') : 'missing_bridge'"

            val wv = webView
            if (wv == null) {
                pendingResults.remove(callId)
                return@withContext BridgeReply(false, "{\"message\":\"WebView is null\"}")
            }
            try {
                wv.evaluateJavascript(script) { result ->
                    if (result != null && result.contains("missing_bridge")) {
                        pendingResults.remove(callId)?.complete(BridgeReply(false, "{\"message\":\"Bridge method unavailable\"}"))
                    }
                }
            } catch (e: Exception) {
                pendingResults.remove(callId)
                return@withContext BridgeReply(false, "{\"message\":${JSONObject.quote(e.message ?: "eval error")}}")
            }

            try {
                withTimeoutOrNull(timeoutMs) { deferred.await() }
                    ?: BridgeReply(false, "{\"message\":\"Bridge call timed out\"}")
            } finally {
                pendingResults.remove(callId)
            }
        }

    /** GET /duckchat/v1/status inside the page → { httpStatus, body } (classified by DuckProtocol). */
    suspend fun initSession(timeoutMs: Long = 25_000): BridgeReply =
        callBridgeRaw("initSession", emptyList(), timeoutMs)

    /** Same status probe again (route availability re-check before rotating). */
    suspend fun refreshStatus(timeoutMs: Long = 12_000): BridgeReply =
        callBridgeRaw("refreshStatus", emptyList(), timeoutMs)

    suspend fun fetchWebViewIp(timeoutMs: Long = 10_000): String? {
        val r = callBridgeRaw("fetchPublicIp", emptyList(), timeoutMs)
        if (!r.ok) return null
        return try { JSONObject(r.json).optString("ip", "").ifBlank { null } } catch (_: Exception) { null }
    }

    /**
     * Options carried into the bridge request body:
     *  reasoningEffort (String), canUseWebSearch (Bool), createImage (Bool), customization (JSONObject flat).
     */
    suspend fun startChat(
        jobId: String,
        model: String,
        messagesJson: String,
        options: JSONObject = JSONObject(),
        timeoutMs: Long = 15_000
    ): BridgeReply {
        val args = JSONObject()
            .put("jobId", jobId)
            .put("model", model)
            .put("messages", JSONArray(messagesJson))
        val keys = options.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            args.put(k, options.get(k))
        }
        return callBridgeRaw("startChat", listOf(args.toString()), timeoutMs)
    }

    suspend fun cancelJob(jobId: String): BridgeReply =
        callBridgeRaw("cancelJob", listOf(jobId), 5_000)

    suspend fun attachToContainer(container: ViewGroup) = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext
        val currentParent = wv.parent as? ViewGroup
        if (currentParent !== container) {
            currentParent?.removeView(wv)
            container.addView(
                wv,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
        wv.alpha = 1f
        wv.visibility = View.VISIBLE
        wv.onResume()
        try { wv.resumeTimers() } catch (_: Exception) {}
    }

    suspend fun detachToHidden() = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext
        val host = hiddenContainer ?: return@withContext
        val currentParent = wv.parent as? ViewGroup
        if (currentParent !== host) {
            currentParent?.removeView(wv)
            host.addView(wv, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        wv.alpha = 0f
        wv.visibility = View.VISIBLE
        wv.onResume()
        try { wv.resumeTimers() } catch (_: Exception) {}
    }

    fun destroyNow() {
        mainHandler.post {
            try {
                webView?.let { wv ->
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            } catch (_: Exception) {}
            webView = null
        }
    }
}
