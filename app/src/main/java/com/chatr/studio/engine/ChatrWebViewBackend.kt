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
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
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
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume

data class BridgeReply(val ok: Boolean, val json: String)

interface WebViewBackendListener {
    fun onBridgeReady(token: String)
    fun onJobEvent(token: String, jobId: String, type: String, json: String)
    fun onWebViewStateChanged(isLoading: Boolean, url: String?)
    fun onWebViewError(message: String)
}

/**
 * Owns the hidden WebView that loads the exact Chatr playground URL as backend.
 * - Applies proxy overrides via androidx.webkit ProxyController.
 * - Resets session cookies + storage + rotates dreampal_device_seed_v5 without touching local history.
 * - Reparents the SAME WebView instance into "Open WebView" screen and back with zero reload.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
class ChatrWebViewBackend(
    private val context: Context,
    private val listener: WebViewBackendListener
) {
    companion object {
        const val PLAYGROUND_URL = "https://thechatr.ai/playground?tab=image&mode=txt2img&model=qwen_2.1_nsfw"
        private val BRIDGE_ORIGINS = setOf("https://thechatr.ai", "https://www.thechatr.ai")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bridgeJsSource: String by lazy {
        context.assets.open("chatr_bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
    private val saltMd5: String by lazy {
        val digest = MessageDigest.getInstance("MD5").digest("socialbook".toByteArray(Charsets.UTF_8))
        digest.joinToString("") { "%02x".format(it) }
    }

    @Volatile var instanceToken: String = UUID.randomUUID().toString()
        private set
    @Volatile var currentSeed: String = randomSeed()
        private set
    @Volatile var webView: WebView? = null
        private set
    @Volatile var activeProxy: ProxyNode? = null
    @Volatile var isBridgeReady: Boolean = false
        private set
    @Volatile private var currentSessionShouldClearStorage: Boolean = false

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

    fun randomSeed(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun attachHiddenToActivity(activity: android.app.Activity) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = hiddenContainer
        if (existing != null && existing.parent == root) return

        if (existing != null) (existing.parent as? ViewGroup)?.removeView(existing)

        // Non-intercepting container placed underneath ComposeView (index 0).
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

        // Move existing WebView into new host if present.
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

    fun cookieFor(url: String): String? = try {
        CookieManager.getInstance().getCookie(url)
    } catch (_: Exception) {
        null
    }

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

    suspend fun recreateWebView(clearCookies: Boolean = true, clearStorage: Boolean = true) = withContext(Dispatchers.Main) {
        instanceToken = UUID.randomUUID().toString()
        val newToken = instanceToken
        currentSeed = randomSeed()
        isBridgeReady = false
        bridgeReadyDeferred = CompletableDeferred()

        pendingResults.values.forEach { it.complete(BridgeReply(false, "{\"message\":\"session reset\"}")) }
        pendingResults.clear()

        webView?.let { old ->
            try {
                old.stopLoading()
                (old.parent as? ViewGroup)?.removeView(old)
                old.removeJavascriptInterface("AndroidBridge")
                old.destroy()
            } catch (_: Exception) {}
        }
        webView = null

        if (clearCookies) {
            suspendCancellableCoroutine<Unit> { cont ->
                try {
                    CookieManager.getInstance().removeAllCookies {
                        CookieManager.getInstance().flush()
                        if (cont.isActive) cont.resume(Unit)
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
        if (clearStorage) {
            try { WebStorage.getInstance().deleteAllData() } catch (_: Exception) {}
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val cookieStr = "dreampal_device_seed_v5=$currentSeed; Domain=.thechatr.ai; Path=/; Secure; SameSite=Lax; Max-Age=31536000"
        suspendCancellableCoroutine<Unit> { cont ->
            var remaining = 2
            val onDone = ValueCallback<Boolean> {
                remaining--
                if (remaining <= 0 && cont.isActive) {
                    cm.flush()
                    cont.resume(Unit)
                }
            }
            try {
                cm.setCookie("https://thechatr.ai/playground", cookieStr, onDone)
                cm.setCookie("https://www.thechatr.ai", cookieStr, onDone)
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(Unit)
            }
        }

        val wv = WebView(context)
        currentSessionShouldClearStorage = clearCookies || clearStorage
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
        cm.setAcceptThirdPartyCookies(wv, true)
        WebView.setWebContentsDebuggingEnabled(true)
        wv.addJavascriptInterface(BridgeApi(newToken), "AndroidBridge")

        val bootstrapJs = buildBootstrapScript(newToken)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(wv, bootstrapJs, BRIDGE_ORIGINS)
            } catch (_: Exception) {}
        }

        wv.webViewClient = object : WebViewClient() {

            private val blockedHosts = setOf(
                "www.google-analytics.com", "google-analytics.com", "analytics.google.com",
                "www.googletagmanager.com", "googletagmanager.com",
                "connect.facebook.net", "www.facebook.com",
                "analytics.tiktok.com", "sc-static.net",
                "www.redditstatic.com", "ads.reddit.com",
                "cdn.branch.io", "branch.io", "api.branch.io",
                "cdn.firstpromoter.com", "track.firstpromoter.com",
                "fonts.googleapis.com", "fonts.gstatic.com",
                "accounts.google.com", "us.i.posthog.com"
            )

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                val host = request.url.host?.lowercase() ?: ""

                // Never let a real Service Worker script install fetch handlers for this origin.
                if (host.endsWith("thechatr.ai") && url.contains("service-worker")) {
                    return WebResourceResponse(
                        "application/javascript", "utf-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                if (host in blockedHosts) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", 204, "No Content",
                        emptyMap(), java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                return !(scheme == "http" || scheme == "https")
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url != null && url.startsWith("https://thechatr.ai")) {
                    view.evaluateJavascript("if(!window.__ChatrBridge){\n$bootstrapJs\n}", null)
                }
                listener.onWebViewStateChanged(true, url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url.startsWith("https://thechatr.ai")) {
                    val cfg = configJson(newToken, forDocumentStart = false)
                    view.evaluateJavascript(
                        "if(window.__ChatrBridge){window.__ChatrBridge.configure(${JSONObject.quote(cfg)});}",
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
                        listener.onWebViewError("WebView load: $desc")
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
        wv.loadUrl(PLAYGROUND_URL)
    }

    private fun configJson(token: String, forDocumentStart: Boolean = false): String {
        return JSONObject()
            .put("token", token)
            .put("deviceSeed", currentSeed)
            .put("salt", saltMd5)
            .put("cdnBase", "https://cdn.thechatr.ai")
            .put("clearSessionStorage", if (forDocumentStart) currentSessionShouldClearStorage else false)
            .toString()
    }

    private fun buildBootstrapScript(token: String): String {
        return "window.__CHATR_BOOTSTRAP__=${configJson(token, forDocumentStart = true)};\n$bridgeJsSource\n"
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
                        wv.evaluateJavascript("(window.__ChatrBridge && window.__ChatrBridge.__installed) ? 'yes' : 'no'") { v ->
                            if (cont.isActive) cont.resume(v ?: "no")
                        }
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume("no")
                    }
                }
                if (present.contains("yes")) {
                    val cfg = configJson(instanceToken, forDocumentStart = false)
                    wv.evaluateJavascript(
                        "window.__CHATR_BOOTSTRAP__=$cfg; window.__ChatrBridge.configure(${JSONObject.quote(cfg)});",
                        null
                    )
                    isBridgeReady = true
                    bridgeReadyDeferred?.complete(true)
                    return@withContext true
                }
            }
            delay(350)
        }
        isBridgeReady
    }

    suspend fun callBridgeRaw(method: String, args: List<String>, timeoutMs: Long = 25_000): BridgeReply = withContext(Dispatchers.Main) {
        val callId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<BridgeReply>()
        pendingResults[callId] = deferred

        val argsJson = args.joinToString(",") { JSONObject.quote(it) }
        val fullCallIdArg = JSONObject.quote(callId)
        val argList = if (args.isEmpty()) fullCallIdArg else "$argsJson,$fullCallIdArg"
        // Bridge methods return undefined and deliver results asynchronously via AndroidBridge.onBridgeResult.
        // evaluateJavascript maps undefined to "null", so we only check for a 'missing_bridge' sentinel.
        val script = "(window.__ChatrBridge && typeof window.__ChatrBridge.$method === 'function') ? (window.__ChatrBridge.$method($argList), 'dispatched') : 'missing_bridge'"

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

    suspend fun initSession(timeoutMs: Long = 30_000): BridgeReply =
        callBridgeRaw("initSession", emptyList(), timeoutMs)

    suspend fun refreshQuota(timeoutMs: Long = 25_000): BridgeReply =
        callBridgeRaw("refreshQuota", emptyList(), timeoutMs)

    suspend fun fetchWebViewIp(timeoutMs: Long = 12_000): String? {
        val r = callBridgeRaw("fetchPublicIp", emptyList(), timeoutMs)
        if (!r.ok) return null
        return try { JSONObject(r.json).optString("ip", "").ifBlank { null } } catch (_: Exception) { null }
    }

    suspend fun signImageUrl(url: String): String? {
        val r = callBridgeRaw("signImageUrl", listOf(url), timeoutMs = 15_000)
        if (!r.ok) return null
        return try { JSONObject(r.json).optString("url", url) } catch (_: Exception) { url }
    }

    suspend fun startGeneration(
        jobId: String,
        prompt: String,
        aspectRatio: String,
        resolution: String,
        model: String,
        autoOptimize: Boolean,
        mode: String = "txt2img",
        imageUrls: List<String> = emptyList(),
        referenceSourceIds: List<Long> = emptyList()
    ): BridgeReply {
        val imgArr = org.json.JSONArray()
        imageUrls.forEach { imgArr.put(it) }
        val srcArr = org.json.JSONArray()
        referenceSourceIds.forEach { srcArr.put(it) }
        val argsJson = JSONObject()
            .put("jobId", jobId)
            .put("prompt", prompt)
            .put("aspectRatio", aspectRatio)
            .put("resolution", resolution)
            .put("model", model)
            .put("autoOptimize", autoOptimize)
            .put("mode", mode)
            .put("imageUrls", imgArr)
            .put("referenceSourceIds", srcArr)
            .toString()
        return callBridgeRaw("startGeneration", listOf(argsJson), timeoutMs = 15_000)
    }

    suspend fun prepareUpload(filename: String, mode: String = "image_edit"): BridgeReply {
        val meta = JSONObject()
            .put("contentType", "image/jpeg")
            .put("filename", filename)
            .put("mode", mode)
            .toString()
        return callBridgeRaw("prepareUpload", listOf(meta), timeoutMs = 25_000)
    }

    suspend fun completeUpload(uploadId: Long): BridgeReply {
        return callBridgeRaw("completeUpload", listOf(uploadId.toString()), timeoutMs = 25_000)
    }

    suspend fun cancelJob(jobId: String): BridgeReply =
        callBridgeRaw("cancelJob", listOf(jobId), timeoutMs = 5_000)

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
