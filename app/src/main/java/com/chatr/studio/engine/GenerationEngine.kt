package com.chatr.studio.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import com.chatr.studio.data.AppSettings
import com.chatr.studio.data.AttachmentStore
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.ChatRepository
import com.chatr.studio.data.ChatThread
import com.chatr.studio.data.EnginePhase
import com.chatr.studio.data.EngineStatus
import com.chatr.studio.data.DraftImageItem
import com.chatr.studio.data.ImagePreparer
import com.chatr.studio.data.ImageStore
import com.chatr.studio.data.MessageAttachment
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.data.PromptMemory
import com.chatr.studio.data.ProxyNode
import com.chatr.studio.data.QuotaState
import com.chatr.studio.data.SettingsStore
import com.chatr.studio.data.UploadSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class GenerationEngine(private val appContext: Context) : WebViewBackendListener {

    companion object {
        private const val TAG = "ChatrEngine"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val repo = ChatRepository(appContext)
    private val settingsStore = SettingsStore(appContext)
    private val imageStore = ImageStore(appContext)
    private val baseHttp = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val proxyLedger = ProxyLedger({ settingsStore.loadProxyLedgerRaw() }) { raw ->
        settingsStore.saveProxyLedgerRaw(raw)
    }
    private val provisioner = ProxyProvisioner(
        baseHttp = baseHttp,
        ledger = proxyLedger,
        installIdProvider = { settingsStore.getOrCreateInstallId() }
    )

    // Duck.ai backend (second provider): own ledger + provisioner because its quota oracle is
    // duck.ai /duckchat/v1/status, not Chatr's signed creations endpoint.
    private val duckProxyLedger = ProxyLedger({ settingsStore.loadDuckProxyLedgerRaw() }) { raw ->
        settingsStore.saveDuckProxyLedgerRaw(raw)
    }
    private val duckProvisioner = ProxyProvisioner(
        baseHttp = baseHttp,
        ledger = duckProxyLedger,
        installIdProvider = { settingsStore.getOrCreateInstallId() },
        quotaProbe = { c, p, t -> ProxyManager.probeDuckQuota(c, p, t) }
    )
    private val duckJobDeferreds = ConcurrentHashMap<String, CompletableDeferred<DuckOutcome>>()
    private val duckStreamAnswer = ConcurrentHashMap<String, String>()

    private val sessionMutex = Mutex()
    private val internalResetInProgress = AtomicBoolean(false)

    private val workChannel = Channel<Unit>(Channel.CONFLATED)
    private val networkChangedChannel = Channel<Unit>(Channel.CONFLATED)
    private val activeJobDeferreds = ConcurrentHashMap<String, CompletableDeferred<JobOutcome>>()

    @Volatile private var lastKnownExitIp: String? = null
    @Volatile private var activeRouteNode: ProxyNode? = null

    // Flows
    val threads: StateFlow<List<ChatThread>> = repo.threads
    val allMessages: StateFlow<List<ChatMessage>> = repo.allMessages

    private val _activeThreadId = MutableStateFlow<String?>(repo.threads.value.firstOrNull()?.id)
    val activeThreadId: StateFlow<String?> = _activeThreadId.asStateFlow()

    val activeThreadMessages: StateFlow<List<ChatMessage>> =
        combine(allMessages, _activeThreadId) { all, tid ->
            if (tid == null) emptyList() else all.filter { it.threadId == tid }.sortedBy { it.createdAt }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _quota = MutableStateFlow(QuotaState())
    val quota: StateFlow<QuotaState> = _quota.asStateFlow()

    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private val _testingProxies = MutableStateFlow(false)
    val testingProxies: StateFlow<Boolean> = _testingProxies.asStateFlow()

    private val _reserveCount = MutableStateFlow(0)
    val autoReserveSize: StateFlow<Int> = _reserveCount.asStateFlow()

    private val _draftImages = MutableStateFlow<List<DraftImageItem>>(emptyList())
    val draftImages: StateFlow<List<DraftImageItem>> = _draftImages.asStateFlow()

    private val _draftImageError = MutableStateFlow<String?>(null)
    val draftImageError: StateFlow<String?> = _draftImageError.asStateFlow()

    private val _preparingImages = MutableStateFlow(false)
    val preparingImages: StateFlow<Boolean> = _preparingImages.asStateFlow()

    // Duck.ai attachments (PDF documents + downscaled images) waiting in the composer.
    private val _draftAttachments = MutableStateFlow<List<MessageAttachment>>(emptyList())
    val draftAttachments: StateFlow<List<MessageAttachment>> = _draftAttachments.asStateFlow()

    private val _attachmentError = MutableStateFlow<String?>(null)
    val attachmentError: StateFlow<String?> = _attachmentError.asStateFlow()

    private val _preparingAttachments = MutableStateFlow(false)
    val preparingAttachments: StateFlow<Boolean> = _preparingAttachments.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val toasts = _toasts.asSharedFlow()

    private val backend = ChatrWebViewBackend(appContext, this)

    private val duckListener = object : WebViewBackendListener {
        override fun onBridgeReady(token: String) {}
        override fun onJobEvent(token: String, jobId: String, type: String, json: String) {
            scope.launch { handleDuckJobEvent(jobId, type, json) }
        }
        override fun onWebViewStateChanged(isLoading: Boolean, url: String?) {}
        override fun onWebViewError(message: String) {
            android.util.Log.w(TAG, "DuckWebViewClient: $message")
        }
    }
    private val duckBackend = DuckWebViewBackend(appContext, duckListener)

    private sealed class JobOutcome {
        data class Success(val urls: List<String>, val creationId: Long, val remaining: Int?) : JobOutcome()
        data class Failure(
            val code: String,
            val message: String,
            val limitHit: Boolean,
            val status: Int,
            val remaining: Int? = null,
            val trialResetAt: Long? = null,
            val retryable: Boolean = false
        ) : JobOutcome()
    }

    private sealed class DuckOutcome {
        data class Success(
            val text: String,
            val title: String,
            val reasoning: String = "",
            val imageB64: String? = null,
            val imageFormat: String = "jpeg",
            val imageWidth: Int = 0,
            val imageHeight: Int = 0
        ) : DuckOutcome()
        data class Failure(val error: DuckProtocol.ChatError) : DuckOutcome()
    }

    init {
        // Seamless migration from older versions: never leave prompts paused on a limit card.
        // Any previously interrupted or limit-paused message is automatically queued and resumed.
        scope.launch {
            val now = System.currentTimeMillis()
            repo.allMessages.value.forEach { m ->
                if (m.role == "assistant" && m.isActive) {
                    repo.upsertMessage(m.copy(
                        status = MsgStatus.QUEUED,
                        statusDetail = "",
                        updatedAt = now
                    ))
                }
            }
            repo.flushWrites()
        }

        registerConnectivityCallback()
        startWorkersAndMonitor()
        startProxyProvisionerLoop()

        scope.launch {
            initializeBackend(resetCookiesOnBoot = false)
            workChannel.trySend(Unit)
        }
    }

    private fun registerConnectivityCallback() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder().build()
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    networkChangedChannel.trySend(Unit)
                }
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: android.net.NetworkCapabilities) {
                    networkChangedChannel.trySend(Unit)
                }
            })
        } catch (_: Exception) {}
    }

    /** Background automatic proxy sourcing + provider-quota pre-verification. Keeps hot reserves ready. */
    private fun startProxyProvisionerLoop() {
        scope.launch {
            while (isActive) {
                try {
                    val p = activeProvisioner()
                    val target = ProxyProvisioner.TARGET_RESERVE
                    if (p.reserveCount() < target - 2) {
                        withContext(Dispatchers.IO) {
                            runCatching { p.provisionBatch(targetCount = target, maxCandidatesPerPass = 1000) }
                        }
                    }
                    _reserveCount.value = p.reserveCount()
                } catch (_: Exception) {}
                delay(15_000)
                _reserveCount.value = activeProvisioner().reserveCount()
            }
        }
    }

    /** Chatr ↔ Duck.ai: the provisioner matching the currently selected model's provider. */
    private fun activeProvisioner(): ProxyProvisioner =
        if (ModelCatalog.isDuck(_settings.value.model)) duckProvisioner else provisioner

    private fun startWorkersAndMonitor() {
        scope.launch {
            for (signal in workChannel) {
                drainQueue()
            }
        }

        scope.launch {
            while (isActive) {
                withTimeoutOrNull(25_000) { networkChangedChannel.receive() }
                delay(1500)
                runIpMonitorTick()
            }
        }
    }

    private suspend fun runIpMonitorTick() {
        if (internalResetInProgress.get()) return
        val activeProxy = currentActiveProxy()
        val netClient = ProxyManager.clientFor(baseHttp, activeProxy, timeoutMs = 6000)
        val netIp = ProxyManager.fetchExitIp(netClient, timeoutMs = 5000)

        if (netIp != null && lastKnownExitIp != null && netIp != lastKnownExitIp) {
            lastKnownExitIp = netIp
            _status.value = _status.value.copy(publicIp = netIp)
            // In direct mode with no active jobs, silently refresh session to adopt the new IP.
            val busy = allMessages.value.any { it.role == "assistant" && it.isActive }
            if (activeRouteNode == null && !busy && _settings.value.autoDetectIp) {
                sessionMutex.withLock {
                    if (!internalResetInProgress.get() && !allMessages.value.any { it.role == "assistant" && it.isActive }) {
                        internalResetInProgress.set(true)
                        try {
                            if (ModelCatalog.isDuck(_settings.value.model)) {
                                duckBackend.recreateWebView(clearCookies = true)
                                if (duckBackend.awaitBridgeReady(25_000)) duckInitSession()
                            } else {
                                backend.recreateWebView(clearCookies = true, clearStorage = true)
                                if (backend.awaitBridgeReady(25_000)) refreshQuotaAndSession()
                            }
                        } finally {
                            internalResetInProgress.set(false)
                        }
                    }
                }
            }
        } else if (netIp != null && lastKnownExitIp == null) {
            lastKnownExitIp = netIp
            _status.value = _status.value.copy(publicIp = netIp)
        }
    }

    suspend fun initializeBackend(resetCookiesOnBoot: Boolean) {
        internalResetInProgress.set(true)
        try {
            _status.value = _status.value.copy(phase = EnginePhase.STARTING, detail = "Starting Chatr WebView backend…")
            backend.recreateWebView(clearCookies = resetCookiesOnBoot, clearStorage = resetCookiesOnBoot)
            val ok = backend.awaitBridgeReady(timeoutMs = 35_000)
            if (!ok) {
                _status.value = _status.value.copy(
                    phase = EnginePhase.ERROR,
                    webViewReady = false,
                    detail = "Backend connection unavailable — retrying automatically"
                )
                return
            }
            backend.activeProxy = currentActiveProxy()
            refreshQuotaAndSession()
        } finally {
            internalResetInProgress.set(false)
        }
    }

    private suspend fun ensureBackendReady(): Boolean {
        if (backend.webView == null) {
            initializeBackend(resetCookiesOnBoot = false)
            return backend.isBridgeReady
        }
        if (!backend.isBridgeReady) {
            val ok = backend.awaitBridgeReady(timeoutMs = 25_000)
            if (!ok) {
                internalResetInProgress.set(true)
                try {
                    backend.recreateWebView(clearCookies = false, clearStorage = false)
                    if (!backend.awaitBridgeReady(timeoutMs = 25_000)) return false
                } finally {
                    internalResetInProgress.set(false)
                }
            }
        }
        return backend.isBridgeReady
    }

    private suspend fun refreshQuotaAndSession(): Boolean {
        val r = backend.initSession(timeoutMs = 25_000)
        if (!r.ok) {
            _status.value = _status.value.copy(phase = EnginePhase.ERROR, webViewReady = true, detail = "Backend session initializing…")
            return false
        }
        val j = runCatching { JSONObject(r.json) }.getOrNull()
        val projectId = j?.optLong("projectId", 0L) ?: 0L
        val remaining = j?.let { if (it.isNull("remaining")) null else it.optInt("remaining") }
        val pending = j?.optInt("pendingTrials", 0) ?: 0
        val resetAt = j?.optLong("trialResetAt", 0L)?.takeIf { it > 0 }

        applyQuotaValues(remaining, pending, resetAt)
        _status.value = _status.value.copy(
            phase = EnginePhase.READY,
            detail = "Backend ready",
            webViewReady = true,
            projectId = projectId,
            activeProxyId = currentActiveProxy()?.id,
            activeProxyLabel = currentActiveProxy()?.displayAddress ?: "Direct connection"
        )
        updateExitIpAsync()
        android.util.Log.i(TAG, "Session init OK: projectId=$projectId, remaining=$remaining, resetAt=$resetAt, route=${activeRouteNode?.displayAddress ?: "Direct"}")
        return true
    }

    private fun updateExitIpAsync(duck: Boolean = false) {
        scope.launch {
            val ip = if (duck) duckBackend.fetchWebViewIp(timeoutMs = 8000) else backend.fetchWebViewIp(timeoutMs = 8000)
            if (ip != null) {
                lastKnownExitIp = ip
                _status.value = _status.value.copy(publicIp = ip)
            }
        }
    }

    private fun applyQuotaValues(remaining: Int?, pendingTrials: Int, trialResetAt: Long?) {
        val old = _quota.value
        val sameWindow = trialResetAt != null && trialResetAt == old.trialResetAt
        val highSeen = if (sameWindow) maxOf(old.windowLimit, remaining ?: 0) else (remaining ?: old.windowLimit)
        val windowLimit = if (highSeen <= 3) 3 else highSeen
        _quota.value = QuotaState(
            remaining = remaining ?: old.remaining,
            windowLimit = windowLimit,
            pendingTrials = pendingTrials,
            trialResetAt = trialResetAt ?: old.trialResetAt,
            updatedAt = System.currentTimeMillis()
        )
    }

    // ───────────────────────────── Queue processing ─────────────────────────────

    private suspend fun drainQueue() {
        while (true) {
            val next = allMessages.value
                .filter { it.role == "assistant" && it.status == MsgStatus.QUEUED }
                .minByOrNull { it.createdAt } ?: break
            processMessage(next.id)
        }
        if (!internalResetInProgress.get() && _status.value.phase == EnginePhase.GENERATING) {
            _status.value = _status.value.copy(phase = EnginePhase.READY, detail = "Ready")
        }
    }

    private fun currentCancelled(messageId: String): Boolean {
        val m = allMessages.value.firstOrNull { it.id == messageId } ?: return true
        return m.status == MsgStatus.CANCELLED
    }

    private fun isLimitFailure(outcome: JobOutcome.Failure): Boolean {
        if (outcome.limitHit || outcome.remaining == 0) return true
        if (outcome.status == 429 || outcome.code == "REGISTRATION_REQUIRED" || outcome.code == "INSUFFICIENT_CREDIT" ||
            outcome.code == "TRIAL_LIMIT_EXCEEDED" || outcome.code == "LIMIT_EXCEEDED" ||
            outcome.code == "DAILY_LIMIT_EXCEEDED" || outcome.code == "DAILY_FREE_LIMIT"
        ) return true
        if (outcome.status in listOf(400, 402, 403) && outcome.message.contains("limit", ignoreCase = true)) return true
        return false
    }

    private suspend fun processMessage(messageId: String) {
        val first = allMessages.value.firstOrNull { it.id == messageId } ?: return
        if (ModelCatalog.isDuck(first.model)) {
            processDuckMessage(messageId)
            return
        }
        var attempt = 0
        while (true) {
            if (currentCancelled(messageId)) return
            var m = allMessages.value.firstOrNull { it.id == messageId } ?: return
            if (!m.isActive) return

            if (m.sentPrompt.isBlank()) {
                if (m.refImages.isNotEmpty()) {
                    // For image editing, the attached image IS the visual context — send edit instruction directly.
                    m = m.copy(sentPrompt = m.text, memoryMerged = false, updatedAt = System.currentTimeMillis())
                } else {
                    val allPrior = repo.getMessagesForThreadSync(m.threadId).filter { it.createdAt < m.createdAt }
                    val (sent, merged) = PromptMemory.buildSentPrompt(m.text, allPrior, _settings.value.memoryEnabled)
                    m = m.copy(sentPrompt = sent, memoryMerged = merged, updatedAt = System.currentTimeMillis())
                }
                repo.upsertMessage(m)
            }

            // Optional per-device protection: route via proxy pool BEFORE using direct IP quota.
            if (_settings.value.preferProxyFirst && activeRouteNode == null) {
                acquireProtectedProxyRouteSilently { currentCancelled(messageId) }
                if (currentCancelled(messageId)) return
                m = allMessages.value.firstOrNull { it.id == messageId } ?: return
            }

            // If current route quota is already known exhausted (e.g. previous prompt used last credit),
            // switch to a fresh pre-verified IP immediately without wasting a rejected POST.
            if (_quota.value.remaining == 0) {
                acquireFreshQuotaSilently(messageId)
                if (currentCancelled(messageId)) return
                m = allMessages.value.firstOrNull { it.id == messageId } ?: return
            }

            val ready = ensureBackendReady()
            if (!ready) {
                attempt++
                internalResetInProgress.set(true)
                try {
                    backend.recreateWebView(clearCookies = false, clearStorage = false)
                    backend.awaitBridgeReady(20_000)
                    refreshQuotaAndSession()
                } finally {
                    internalResetInProgress.set(false)
                }
                delay(1500)
                continue
            }

            repo.upsertMessage(m.copy(
                status = MsgStatus.SUBMITTING,
                statusDetail = "",
                exitIp = _status.value.publicIp ?: "",
                proxyLabel = currentActiveProxy()?.displayAddress ?: "Direct",
                updatedAt = System.currentTimeMillis()
            ))
            _status.value = _status.value.copy(phase = EnginePhase.GENERATING, detail = "Generating image…")

            // Upload reference images on the CURRENT active WebView session right before generation
            // so upload IDs belong to this exact session (survives any proxy rotation on retries).
            var sessionRefs: List<SessionRef> = emptyList()
            val effMode = if (m.refImages.isNotEmpty()) "image_edit" else "txt2img"
            if (m.refImages.isNotEmpty()) {
                when (val ur = uploadReferencesOnCurrentSession(m.refImages)) {
                    is RefUploadResult.NeedFreshRoute -> {
                        android.util.Log.w(TAG, "Reference upload needs fresh route for job $messageId: ${ur.reason}")
                        forceFreshProxyRouteSilently()
                        if (currentCancelled(messageId)) return
                        continue
                    }
                    is RefUploadResult.Rejected -> {
                        markFailed(m, ur.message)
                        return
                    }
                    is RefUploadResult.Ok -> sessionRefs = ur.refs
                }
                if (currentCancelled(messageId)) return
            }

            val jobDeferred = CompletableDeferred<JobOutcome>()
            activeJobDeferreds[messageId] = jobDeferred
            try {
                val startReply = backend.startGeneration(
                    jobId = messageId,
                    prompt = m.sentPrompt,
                    aspectRatio = if (effMode == "image_edit") "auto" else m.aspectRatio,
                    resolution = m.resolution,
                    model = m.model,
                    autoOptimize = if (effMode == "image_edit") false else m.autoOptimize,
                    mode = effMode,
                    imageUrls = sessionRefs.map { it.url },
                    referenceSourceIds = sessionRefs.map { it.sourceId }
                )
                if (!startReply.ok) {
                    throw IllegalStateException(parseMessage(startReply.json) ?: "Could not dispatch prompt to WebView")
                }

                val outcome = withTimeoutOrNull(10 * 60 * 1000L) { jobDeferred.await() }
                if (currentCancelled(messageId)) return

                when (outcome) {
                    is JobOutcome.Success -> {
                        handleSuccess(m.copy(creationId = outcome.creationId), outcome)
                        return
                    }
                    is JobOutcome.Failure -> {
                        val limit = isLimitFailure(outcome)
                        val isRefAuthIssue = outcome.message.contains("Choose image references", ignoreCase = true)
                        val hardValidation = outcome.status == 400 && !limit && !isRefAuthIssue && !outcome.message.contains("signature", true)
                        if (!hardValidation || attempt < 1) {
                            android.util.Log.w(TAG, "Job $messageId silent recovery triggered (code=${outcome.code}, status=${outcome.status}, limit=$limit, msg=${outcome.message.take(240)})")
                            acquireFreshQuotaSilently(messageId)
                            if (currentCancelled(messageId)) return
                            attempt++
                            continue
                        }
                        markFailed(m, outcome.message)
                        return
                    }
                    null -> {
                        backend.cancelJob(messageId)
                        if (attempt < 3) {
                            attempt++
                            acquireFreshQuotaSilently(messageId)
                            if (currentCancelled(messageId)) return
                            continue
                        }
                        markFailed(m, "Generation is taking unusually long — tap retry.")
                        return
                    }
                }
            } catch (e: Exception) {
                if (currentCancelled(messageId)) return
                attempt++
                internalResetInProgress.set(true)
                try {
                    backend.recreateWebView(clearCookies = false, clearStorage = false)
                    if (backend.awaitBridgeReady(20_000)) refreshQuotaAndSession()
                } finally {
                    internalResetInProgress.set(false)
                }
                delay(minOf(1200L * attempt, 6000L))
                continue
            } finally {
                activeJobDeferreds.remove(messageId)
            }
        }
    }

    private suspend fun handleSuccess(m: ChatMessage, outcome: JobOutcome.Success) {
        val creationId = outcome.creationId
        val urls = outcome.urls
        if (urls.isEmpty()) {
            markFailed(m, "Server returned no image URL — tap retry.")
            return
        }
        repo.upsertMessage(m.copy(
            status = MsgStatus.GENERATING,
            creationId = creationId,
            remoteUrls = urls,
            remainingAfter = outcome.remaining ?: -1,
            statusDetail = "",
            updatedAt = System.currentTimeMillis()
        ))
        applyQuotaValues(outcome.remaining, _quota.value.pendingTrials, _quota.value.trialResetAt)

        val proxy = currentActiveProxy()
        val dlClient = ProxyManager.clientFor(baseHttp, proxy, timeoutMs = 30_000)
        var localPaths = withTimeoutOrNull(60_000) {
            imageStore.downloadImages(
                creationId = creationId,
                urls = urls,
                baseClient = dlClient,
                cookieProvider = { url -> backend.cookieFor(url) },
                userAgent = backend.currentUserAgent(),
                signUrlFallback = { u -> backend.signImageUrl(u) }
            )
        } ?: emptyList()

        // If download failed through current proxy (proxy died after generation), retry direct — CDN cookies also available directly.
        if (localPaths.isEmpty() && proxy != null) {
            localPaths = withTimeoutOrNull(45_000) {
                imageStore.downloadImages(
                    creationId = creationId,
                    urls = urls,
                    baseClient = ProxyManager.clientFor(baseHttp, null, timeoutMs = 20_000),
                    cookieProvider = { url -> backend.cookieFor(url) },
                    userAgent = backend.currentUserAgent(),
                    signUrlFallback = { null }
                )
            } ?: emptyList()
        }

        if (currentCancelled(m.id)) return

        repo.upsertMessage(m.copy(
            status = MsgStatus.COMPLETED,
            creationId = creationId,
            remoteUrls = urls,
            localPaths = localPaths,
            remainingAfter = outcome.remaining ?: _quota.value.remaining ?: -1,
            statusDetail = "",
            exitIp = _status.value.publicIp ?: m.exitIp,
            proxyLabel = currentActiveProxy()?.displayAddress ?: "Direct",
            updatedAt = System.currentTimeMillis()
        ))
        repo.touchThread(m.threadId, System.currentTimeMillis())
        proxy?.let { activeP ->
            val remAfter = outcome.remaining ?: _quota.value.remaining
            if (remAfter != null) {
                proxyLedger.record(activeP.displayAddress, remAfter, _quota.value.trialResetAt)
                provisioner.reportRemaining(activeP, remAfter, _quota.value.trialResetAt)
            }
        }
        android.util.Log.i(TAG, "Job ${m.id} COMPLETED: creationId=$creationId, localSaved=${localPaths.size}, route=${proxy?.displayAddress ?: "Direct"}")
        refreshQuotaInBackground()
    }

    private fun refreshQuotaInBackground() {
        scope.launch {
            if (backend.isBridgeReady && !internalResetInProgress.get()) {
                val r = backend.refreshQuota(timeoutMs = 12_000)
                if (r.ok) {
                    val j = runCatching { JSONObject(r.json) }.getOrNull()
                    val rem = j?.let { if (it.isNull("remaining")) null else it.optInt("remaining") }
                    applyQuotaValues(rem, j?.optInt("pendingTrials") ?: 0, j?.optLong("trialResetAt")?.takeIf { it > 0 })
                }
            }
        }
    }

    private suspend fun markFailed(m: ChatMessage, reason: String) {
        repo.upsertMessage(m.copy(status = MsgStatus.FAILED, statusDetail = reason, updatedAt = System.currentTimeMillis()))
        if (_status.value.phase == EnginePhase.GENERATING) {
            _status.value = _status.value.copy(phase = EnginePhase.READY, detail = "Ready")
        }
    }

    // ───────────────────────────── Duck.ai backend (second provider) ─────────────────────────────

    /** WebView recreation counter of the Duck.ai backend (initial session + every silent route rotation). */
    fun duckSessionGeneration(): Int = duckBackend.sessionGeneration.get()

    private suspend fun initializeDuckBackend() {
        _status.value = _status.value.copy(phase = EnginePhase.STARTING, detail = "Starting Duck.ai WebView backend…")
        duckBackend.setProxyOverride(activeRouteNode)
        duckBackend.recreateWebView(clearCookies = false)
        val ok = duckBackend.awaitBridgeReady(timeoutMs = 35_000)
        if (!ok) {
            _status.value = _status.value.copy(
                phase = EnginePhase.ERROR,
                webViewReady = false,
                detail = "Duck.ai backend unavailable — retrying automatically"
            )
            return
        }
        duckInitSession()
    }

    private suspend fun ensureDuckBackendReady(): Boolean {
        if (duckBackend.webView == null) {
            internalResetInProgress.set(true)
            try { initializeDuckBackend() } finally { internalResetInProgress.set(false) }
            return duckBackend.isBridgeReady
        }
        if (!duckBackend.isBridgeReady) {
            val ok = duckBackend.awaitBridgeReady(timeoutMs = 25_000)
            if (!ok) {
                internalResetInProgress.set(true)
                try {
                    duckBackend.recreateWebView(clearCookies = false)
                    if (!duckBackend.awaitBridgeReady(timeoutMs = 25_000)) return false
                } finally {
                    internalResetInProgress.set(false)
                }
            }
        }
        return duckBackend.isBridgeReady
    }

    /** GET /duckchat/v1/status through the live Duck WebView → classified availability of this route. */
    private suspend fun duckInitSession(): DuckProtocol.StatusInfo? {
        val r = duckBackend.initSession(timeoutMs = 25_000)
        if (!r.ok) {
            _status.value = _status.value.copy(phase = EnginePhase.ERROR, webViewReady = duckBackend.isBridgeReady, detail = "Duck.ai session initializing…")
            return null
        }
        val j = runCatching { JSONObject(r.json) }.getOrNull() ?: return null
        val info = DuckProtocol.parseStatus(j.optInt("httpStatus", 0), j.optString("body", ""))
        _status.value = _status.value.copy(
            phase = if (info.available) EnginePhase.READY else EnginePhase.ERROR,
            detail = if (info.available) "Duck.ai ready" else "Duck.ai session refresh needed",
            webViewReady = duckBackend.isBridgeReady,
            activeProxyId = currentActiveProxy()?.id,
            activeProxyLabel = currentActiveProxy()?.displayAddress ?: "Direct connection"
        )
        updateExitIpAsync(duck = true)
        android.util.Log.i(TAG, "Duck session: http=${info.httpStatus}, available=${info.available}, statusV2=${info.statusV2}, limit=${info.limitType}, route=${activeRouteNode?.displayAddress ?: "Direct"}")
        return info
    }

    private suspend fun handleDuckJobEvent(jobId: String, type: String, json: String) {
        val j = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
        val m = allMessages.value.firstOrNull { it.id == jobId } ?: return
        if (m.status == MsgStatus.CANCELLED) return
        when (type) {
            "accepted" -> {
                if (m.isActive) repo.upsertMessage(m.copy(status = MsgStatus.GENERATING, updatedAt = System.currentTimeMillis()))
            }
            "delta" -> {
                val text = j.optString("text", "")
                val reasoning = j.optString("reasoning", "")
                duckStreamAnswer[jobId] = text
                val cur = allMessages.value.firstOrNull { it.id == jobId } ?: return
                if (cur.isActive) {
                    repo.upsertMessage(cur.copy(
                        status = MsgStatus.GENERATING,
                        answer = text,
                        reasoning = reasoning,
                        updatedAt = System.currentTimeMillis()
                    ))
                }
            }
            "completed" -> {
                val text = j.optString("text", duckStreamAnswer[jobId] ?: "")
                val reasoning = j.optString("reasoning", "")
                val img = j.optJSONObject("image")
                val b64 = img?.optString("b64", "")?.takeIf { it.isNotBlank() }
                duckJobDeferreds[jobId]?.complete(
                    DuckOutcome.Success(
                        text = text,
                        title = j.optString("title", ""),
                        reasoning = reasoning,
                        imageB64 = b64,
                        imageFormat = img?.optString("format", "jpeg") ?: "jpeg",
                        imageWidth = img?.optInt("width", 0) ?: 0,
                        imageHeight = img?.optInt("height", 0) ?: 0
                    )
                )
            }
            "error" -> {
                val status = j.optInt("status", 0)
                val body = j.optString("body", "")
                val network = j.optBoolean("network", false)
                val err = DuckProtocol.classifyChatError(status, body, network)
                duckJobDeferreds[jobId]?.complete(DuckOutcome.Failure(err))
            }
            else -> {}
        }
    }

    private suspend fun handleDuckSuccess(m: ChatMessage, outcome: DuckOutcome.Success) {
        val text = outcome.text.trim()
        val imagePath = outcome.imageB64?.let { saveDuckImage(m.id, it, outcome.imageFormat) }
        if (text.isEmpty() && imagePath == null) {
            markFailed(m, "Duck.ai returned an empty answer — tap retry.")
            return
        }
        val aspect = if (outcome.imageWidth > 0 && outcome.imageHeight > 0) {
            "${outcome.imageWidth}:${outcome.imageHeight}"
        } else m.aspectRatio
        repo.upsertMessage(m.copy(
            status = MsgStatus.COMPLETED,
            answer = outcome.text,
            reasoning = outcome.reasoning,
            localPaths = if (imagePath != null) listOf(imagePath) else m.localPaths,
            aspectRatio = aspect,
            statusDetail = "",
            exitIp = _status.value.publicIp ?: m.exitIp,
            proxyLabel = currentActiveProxy()?.displayAddress ?: "Direct",
            updatedAt = System.currentTimeMillis()
        ))
        repo.touchThread(m.threadId, System.currentTimeMillis())
        _status.value = _status.value.copy(phase = EnginePhase.READY, detail = "Duck.ai ready")
        android.util.Log.i(TAG, "Duck job ${m.id} COMPLETED: ${outcome.text.length} chars, reasoning=${outcome.reasoning.length}, image=${imagePath != null}, route=${activeRouteNode?.displayAddress ?: "Direct"}")
        // A completed chat proves this route still has quota — keep it warm for the next turn.
        activeRouteNode?.let { node -> duckProvisioner.reportRemaining(node, 1, null) }
    }

    /** Saves a Create Image tool result (raw base64 from the generate-image ui-component frame) to local storage. */
    private suspend fun saveDuckImage(messageId: String, b64: String, format: String): String? = withContext(Dispatchers.IO) {
        try {
            val ext = when (format.lowercase()) {
                "png" -> "png"
                "webp" -> "webp"
                "gif" -> "gif"
                else -> "jpg"
            }
            val dir = File(appContext.filesDir, "images").apply { mkdirs() }
            val dest = File(dir, "duck_${messageId}.$ext")
            val bytes = java.util.Base64.getDecoder().decode(b64)
            dest.writeBytes(bytes)
            if (dest.length() == 0L) { dest.delete(); null } else dest.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    /** Builds the bridge request options for the current Duck.ai composer toggles (Reasoning / Tools / Customize). */
    private fun duckRequestOptions(): JSONObject {
        val s = _settings.value
        val options = JSONObject()
        val effort = DuckProtocol.reasoningEffortFor(s.model, s.duckReasoning && DuckProtocol.supportsReasoningToggle(s.model))
        if (!effort.isNullOrBlank()) options.put("reasoningEffort", effort)
        if (s.duckWebSearch) options.put("canUseWebSearch", true)
        if (s.duckCreateImage) options.put("createImage", true)
        DuckProtocol.buildCustomization(s.duckCustomTone, s.duckCustomLength, s.duckCustomInstructions)?.let { cust ->
            options.put("customization", cust)
        }
        return options
    }

    /**
     * Duck.ai job loop — same invisible recovery contract as Chatr:
     * a 429/418 limit or anti-bot gate NEVER reaches the UI; the engine silently rotates to a
     * fresh verified route (fresh exit IP + cleared duck.ai cookies + rebuilt WebView), re-checks
     * /duckchat/v1/status and re-dispatches the SAME prompt.
     */
    private suspend fun processDuckMessage(messageId: String) {
        var attempt = 0
        while (true) {
            if (currentCancelled(messageId)) return
            var m = allMessages.value.firstOrNull { it.id == messageId } ?: return
            if (!m.isActive) return

            if (m.sentPrompt.isBlank()) {
                // Duck.ai gets the real thread history as context — no prompt-memory merging.
                m = m.copy(sentPrompt = m.text, memoryMerged = false, updatedAt = System.currentTimeMillis())
                repo.upsertMessage(m)
            }

            if (_settings.value.preferProxyFirst && activeRouteNode == null) {
                acquireProtectedDuckRouteSilently { currentCancelled(messageId) }
                if (currentCancelled(messageId)) return
                m = allMessages.value.firstOrNull { it.id == messageId } ?: return
            }

            val ready = ensureDuckBackendReady()
            if (!ready) {
                attempt++
                internalResetInProgress.set(true)
                try {
                    duckBackend.recreateWebView(clearCookies = false)
                    duckBackend.awaitBridgeReady(20_000)
                    duckInitSession()
                } finally {
                    internalResetInProgress.set(false)
                }
                delay(1500)
                continue
            }

            repo.upsertMessage(m.copy(
                status = MsgStatus.SUBMITTING,
                statusDetail = "",
                answer = "",
                reasoning = "",
                localPaths = emptyList(),
                exitIp = _status.value.publicIp ?: "",
                proxyLabel = currentActiveProxy()?.displayAddress ?: "Direct",
                updatedAt = System.currentTimeMillis()
            ))
            _status.value = _status.value.copy(phase = EnginePhase.GENERATING, detail = "Chatting with Duck.ai…")

            val threadMessages = repo.getMessagesForThreadSync(m.threadId)
            val allowedAttachments = duckAllowedAttachmentIds(threadMessages, m)
            val historyJson = DuckProtocol.buildHistory(
                threadMessages,
                m,
                encodeAttachment = { att ->
                    if (att.id in allowedAttachments) DuckProtocol.encodeAttachmentPart(att) else null
                }
            ).toString()
            val deferred = CompletableDeferred<DuckOutcome>()
            duckJobDeferreds[messageId] = deferred
            duckStreamAnswer[messageId] = ""
            try {
                val startReply = duckBackend.startChat(
                    jobId = messageId,
                    model = m.model,
                    messagesJson = historyJson,
                    options = duckRequestOptions()
                )
                if (!startReply.ok) {
                    throw IllegalStateException(parseMessage(startReply.json) ?: "Could not dispatch prompt to Duck.ai")
                }

                val outcome = withTimeoutOrNull(10 * 60 * 1000L) { deferred.await() }
                if (currentCancelled(messageId)) return

                when (outcome) {
                    is DuckOutcome.Success -> {
                        handleDuckSuccess(m, outcome)
                        return
                    }
                    is DuckOutcome.Failure -> {
                        val err = outcome.error
                        android.util.Log.w(TAG, "Duck job $messageId failure (status=${err.status}, type=${err.type}, limit=${err.limitHit}, retryable=${err.retryable}, attempt=$attempt): ${err.message.take(200)}")
                        val recoverable = err.limitHit || err.retryable || attempt < 1
                        if (recoverable && attempt < 6) {
                            acquireFreshDuckQuotaSilently(messageId, forceSwitch = err.limitHit)
                            if (currentCancelled(messageId)) return
                            attempt++
                            continue
                        }
                        markFailed(m, err.message)
                        return
                    }
                    null -> {
                        duckBackend.cancelJob(messageId)
                        if (attempt < 3) {
                            attempt++
                            acquireFreshDuckQuotaSilently(messageId, forceSwitch = true)
                            if (currentCancelled(messageId)) return
                            continue
                        }
                        markFailed(m, "Duck.ai is taking unusually long — tap retry.")
                        return
                    }
                }
            } catch (e: Exception) {
                if (currentCancelled(messageId)) return
                attempt++
                internalResetInProgress.set(true)
                try {
                    duckBackend.recreateWebView(clearCookies = false)
                    if (duckBackend.awaitBridgeReady(20_000)) duckInitSession()
                } finally {
                    internalResetInProgress.set(false)
                }
                delay(minOf(1200L * attempt, 6000L))
                continue
            } finally {
                duckJobDeferreds.remove(messageId)
                duckStreamAnswer.remove(messageId)
            }
        }
    }

    /**
     * Invisible Duck.ai limit recovery: loops until a route with chat quota is live (or the prompt
     * is cancelled). When [forceSwitch] is true the current route is known capped (429/418) and its
     * own status endpoint is not trusted — the engine goes straight to fresh verified routes.
     */
    private suspend fun acquireFreshDuckQuotaSilently(messageId: String, forceSwitch: Boolean) {
        val triedAddresses = mutableSetOf<String>().apply { activeRouteNode?.let { add(it.displayAddress) } }
        var round = 0

        while (scope.isActive) {
            if (currentCancelled(messageId)) return
            round++
            if (round % 8 == 0) triedAddresses.clear()

            val cur = allMessages.value.firstOrNull { it.id == messageId }
            if (cur != null && cur.status != MsgStatus.GENERATING) {
                repo.upsertMessage(cur.copy(status = MsgStatus.GENERATING, statusDetail = "", updatedAt = System.currentTimeMillis()))
            }

            val acquired = sessionMutex.withLock {
                if (currentCancelled(messageId)) return@withLock false

                // 0) Non-limit failure (network blip): current route may still be fine — re-check status.
                if (!forceSwitch && round == 1 && duckBackend.isBridgeReady) {
                    val info = duckInitSession()
                    if (info?.available == true) return@withLock true
                }

                // 1) Operator's manual proxies, verified against duck.ai's status oracle.
                val manualList = _settings.value.proxies.filter { it.displayAddress !in triedAddresses }
                if (manualList.isNotEmpty()) {
                    val sample = manualList.take(12)
                    val probed = withContext(Dispatchers.IO) {
                        sample.map { p -> async { ProxyManager.probeDuckQuota(baseHttp, p, timeoutMs = 4500) to p } }.awaitAll()
                    }
                        .filter { it.first.ok && (it.first.remaining ?: 0) > 0 }
                        .sortedBy { it.first.latencyMs }
                    for ((probe, node) in probed) {
                        if (currentCancelled(messageId)) return@withLock false
                        triedAddresses.add(node.displayAddress)
                        if (switchDuckRouteTo(node)) {
                            updateProxyNode(node.copy(lastOk = true, latencyMs = probe.latencyMs, exitIp = ""))
                            return@withLock true
                        }
                    }
                }

                // 2) Hot standby reserve of pre-verified Duck routes. Re-probe right before switching:
                // public proxy reserves can die between verification and checkout, and a dead proxy
                // must cost one 4.5s HTTP probe — not a torn-down WebView.
                for (i in 0 until 8) {
                    if (currentCancelled(messageId)) return@withLock false
                    val picked = duckProvisioner.checkoutReserve(emptySet(), triedAddresses.toSet()) ?: break
                    val node = picked.node
                    triedAddresses.add(node.displayAddress)
                    val probe = withContext(Dispatchers.IO) { ProxyManager.probeDuckQuota(baseHttp, node, timeoutMs = 4500) }
                    if (!(probe.ok && (probe.remaining ?: 0) > 0)) {
                        duckProvisioner.reportProxyOutcome(node, false)
                        continue
                    }
                    android.util.Log.i(TAG, "Duck: trying reserve ${node.displayAddress} (expected rem=${picked.remaining}, probeMs=${probe.latencyMs})")
                    if (switchDuckRouteTo(node)) return@withLock true
                    duckProvisioner.reportProxyOutcome(node, false)
                }

                // 3) Reserve running low → synchronously provision fresh Duck-verified proxies.
                withContext(Dispatchers.IO) {
                    runCatching { duckProvisioner.provisionBatch(targetCount = 8, maxCandidatesPerPass = 420) }
                }
                _reserveCount.value = duckProvisioner.reserveCount()
                false
            }

            if (acquired) return
            if (currentCancelled(messageId)) return
            delay(1200)
        }
    }

    /** Applies proxy route, rebuilds a fresh Duck.ai WebView session (duck.ai cookies cleared), verifies chat available. */
    private suspend fun switchDuckRouteTo(candidate: ProxyNode?): Boolean {
        internalResetInProgress.set(true)
        try {
            val prevPhase = _status.value.phase
            duckBackend.setProxyOverride(candidate)
            activeRouteNode = candidate
            duckBackend.recreateWebView(clearCookies = true)
            if (!duckBackend.awaitBridgeReady(timeoutMs = 12_000)) return false

            val info = duckInitSession()
            val available = info?.available == true
            candidate?.let { node ->
                duckLedgerRecord(node, available, info?.resetAtMs)
            }
            val busy = prevPhase == EnginePhase.GENERATING ||
                allMessages.value.any { it.role == "assistant" && it.isActive }
            _status.value = _status.value.copy(
                phase = if (busy) EnginePhase.GENERATING else if (available) EnginePhase.READY else EnginePhase.RESETTING_SESSION,
                detail = if (available) (if (busy) "Chatting with Duck.ai…" else "Duck.ai ready") else "Refreshing Duck.ai route…",
                webViewReady = duckBackend.isBridgeReady,
                activeProxyId = candidate?.id,
                activeProxyLabel = candidate?.displayAddress ?: "Direct connection"
            )
            updateExitIpAsync(duck = true)
            if (available) {
                candidate?.let { node -> duckProvisioner.reportRemaining(node, 1, info?.resetAtMs) }
                android.util.Log.i(TAG, "Duck route active: ${candidate?.displayAddress ?: "Direct"}, statusV2=${info?.statusV2}")
                return true
            }
            return false
        } catch (_: Exception) {
            return false
        } finally {
            internalResetInProgress.set(false)
        }
    }

    private fun duckLedgerRecord(node: ProxyNode, available: Boolean, resetAtMs: Long?) {
        duckProxyLedger.record(node.displayAddress, if (available) 1 else 0, resetAtMs)
    }

    private suspend fun acquireProtectedDuckRouteSilently(isCancelled: () -> Boolean) {
        val tried = mutableSetOf<String>()
        while (scope.isActive && !isCancelled()) {
            val done = sessionMutex.withLock {
                if (isCancelled()) return@withLock false
                for (i in 0 until 8) {
                    val picked = duckProvisioner.checkoutReserve(emptySet(), tried) ?: break
                    val node = picked.node
                    tried.add(node.displayAddress)
                    val probe = withContext(Dispatchers.IO) { ProxyManager.probeDuckQuota(baseHttp, node, timeoutMs = 4500) }
                    if (!(probe.ok && (probe.remaining ?: 0) > 0)) {
                        duckProvisioner.reportProxyOutcome(node, false)
                        continue
                    }
                    if (switchDuckRouteTo(node)) return@withLock true
                    duckProvisioner.reportProxyOutcome(node, false)
                }
                withContext(Dispatchers.IO) {
                    runCatching { duckProvisioner.provisionBatch(targetCount = 10, maxCandidatesPerPass = 500) }
                }
                _reserveCount.value = duckProvisioner.reserveCount()
                false
            }
            if (done) return
            delay(1200)
        }
    }

    private suspend fun acquireFreshDuckQuotaForManualRefresh() {
        for (i in 0 until 5) {
            val picked = duckProvisioner.checkoutReserve(emptySet(), emptySet()) ?: break
            val probe = withContext(Dispatchers.IO) { ProxyManager.probeDuckQuota(baseHttp, picked.node, timeoutMs = 4500) }
            if (probe.ok && (probe.remaining ?: 0) > 0 && switchDuckRouteTo(picked.node)) return
            duckProvisioner.reportProxyOutcome(picked.node, false)
        }
    }

    // ─────────────────── Invisible limit bypass (never shown in UI) ───────────────────

    /**
     * Loops silently until a route with remaining > 0 is active on the WebView (or prompt is cancelled).
     * Never changes the bubble to an error/pause state, never emits limit toasts, never asks the user to do anything.
     */
    private suspend fun acquireFreshQuotaSilently(messageId: String) {
        val triedAddresses = mutableSetOf<String>().apply {
            activeRouteNode?.let { add(it.displayAddress) }
        }
        var round = 0

        while (scope.isActive) {
            if (currentCancelled(messageId)) return
            round++
            if (round % 8 == 0) triedAddresses.clear() // allow re-testing old addresses periodically

            // Keep message in calm GENERATING status so UI shows smooth generating animation only.
            val cur = allMessages.value.firstOrNull { it.id == messageId }
            if (cur != null && cur.status != MsgStatus.GENERATING) {
                repo.upsertMessage(cur.copy(status = MsgStatus.GENERATING, statusDetail = "", updatedAt = System.currentTimeMillis()))
            }

            val acquired = sessionMutex.withLock {
                if (currentCancelled(messageId)) return@withLock false

                // 0) Does current route already have quota (window reset / route already swapped)?
                if (backend.isBridgeReady) {
                    val q = backend.refreshQuota(timeoutMs = 10_000)
                    if (q.ok) {
                        val j = runCatching { JSONObject(q.json) }.getOrNull()
                        val rem = j?.let { if (it.isNull("remaining")) null else it.optInt("remaining") }
                        applyQuotaValues(rem, j?.optInt("pendingTrials") ?: 0, j?.optLong("trialResetAt")?.takeIf { it > 0 })
                        if (rem != null && rem > 0) return@withLock true
                    }
                }

                // 1) User's manual proxies (if any configured) verified via quota probe before switching.
                val manualList = _settings.value.proxies.filter { it.displayAddress !in triedAddresses }
                if (manualList.isNotEmpty()) {
                    val sample = manualList.take(12)
                    val probed = withContext(Dispatchers.IO) {
                        sample.map { p ->
                            async { Triple(ProxyManager.probeChatrQuota(baseHttp, p, timeoutMs = 4500), p, Unit) }
                        }.awaitAll()
                    }.map { it.first to it.second }
                        .filter { it.first.ok && (it.first.remaining ?: 0) > 0 }
                        .sortedBy { it.first.latencyMs }

                    for ((probe, node) in probed) {
                        if (currentCancelled(messageId)) return@withLock false
                        triedAddresses.add(node.displayAddress)
                        if (switchRouteTo(node)) {
                            updateProxyNode(node.copy(lastOk = true, latencyMs = probe.latencyMs, exitIp = ""))
                            return@withLock true
                        }
                    }
                }

                // 2) Hot standby reserve of pre-verified auto-sourced proxies (zero config needed).
                for (i in 0 until 8) {
                    if (currentCancelled(messageId)) return@withLock false
                    val picked = provisioner.checkoutReserve(emptySet(), triedAddresses.toSet()) ?: break
                    val node = picked.node
                    triedAddresses.add(node.displayAddress)
                    android.util.Log.i(TAG, "Trying pre-verified reserve ${node.displayAddress} (expected rem=${picked.remaining})")
                    if (switchRouteTo(node)) {
                        return@withLock true
                    }
                    provisioner.reportProxyOutcome(node, false)
                }

                // 3) Reserve running low -> synchronously find fresh verified proxies right now (UI stays calm).
                withContext(Dispatchers.IO) {
                    runCatching { provisioner.provisionBatch(targetCount = 8, maxCandidatesPerPass = 420) }
                }
                _reserveCount.value = provisioner.reserveCount()
                false
            }

            if (acquired) return
            if (currentCancelled(messageId)) return
            delay(1200)
        }
    }

    /** Applies proxy route to WebView, rebuilds fresh guest session, and verifies remaining > 0. */
    private suspend fun switchRouteTo(candidate: ProxyNode): Boolean {
        internalResetInProgress.set(true)
        try {
            val prevPhase = _status.value.phase
            backend.setProxyOverride(candidate)
            activeRouteNode = candidate

            backend.recreateWebView(clearCookies = true, clearStorage = true)
            if (!backend.awaitBridgeReady(timeoutMs = 20_000)) return false

            val initRes = backend.initSession(timeoutMs = 22_000)
            val j = if (initRes.ok) runCatching { JSONObject(initRes.json) }.getOrNull() else null
            val rem = j?.let { if (it.isNull("remaining")) null else it.optInt("remaining") }
            val pending = j?.optInt("pendingTrials", 0) ?: 0
            val resetAt = j?.optLong("trialResetAt", 0L)?.takeIf { it > 0 }

            applyQuotaValues(rem, pending, resetAt)
            proxyLedger.record(candidate.displayAddress, rem, resetAt)
            _status.value = _status.value.copy(
                phase = if (prevPhase == EnginePhase.GENERATING || allMessages.value.any { it.role == "assistant" && it.isActive }) EnginePhase.GENERATING else EnginePhase.READY,
                detail = "Generating image…",
                webViewReady = true,
                projectId = j?.optLong("projectId", 0L) ?: _status.value.projectId,
                activeProxyId = candidate.id,
                activeProxyLabel = candidate.displayAddress
            )
            updateExitIpAsync()

            if (rem != null && rem > 0) {
                // Keep remaining-1 capacity back in reserve so we reuse partially unused good IPs too.
                provisioner.reportRemaining(candidate, rem - 1, resetAt)
                android.util.Log.i(TAG, "Silent route active: ${candidate.displayAddress}, remaining=$rem")
                return true
            }
            return false
        } catch (e: Exception) {
            return false
        } finally {
            internalResetInProgress.set(false)
        }
    }

    // ───────────────────────────── Public API for UI ─────────────────────────────

    fun sendPrompt(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        val pendingDuckAttachments = if (ModelCatalog.isDuck(_settings.value.model)) _draftAttachments.value else emptyList()
        // Duck.ai allows sending attachments with no text body; Chatr still requires a prompt.
        if (prompt.isEmpty() && pendingDuckAttachments.isEmpty()) return
        val titleSource = prompt.ifBlank { "Files: " + pendingDuckAttachments.joinToString(", ") { it.name } }
        val now = System.currentTimeMillis()
        var tid = _activeThreadId.value
        val existingThread = threads.value.firstOrNull { it.id == tid }

        if (tid == null || existingThread == null) {
            tid = UUID.randomUUID().toString()
            _activeThreadId.value = tid
            repo.upsertThread(ChatThread(id = tid, title = makeTitle(titleSource), createdAt = now, updatedAt = now))
        } else {
            val userCount = allMessages.value.count { it.threadId == tid && it.role == "user" }
            val newTitle = if (userCount == 0) makeTitle(titleSource) else existingThread.title
            repo.touchThread(tid, now, titleIfDefault = newTitle)
        }

        val s = _settings.value
        val duckSel = ModelCatalog.isDuck(s.model)
        val explicitRefs = if (duckSel) emptyList() else _draftImages.value.map { it.localPath }
        val duckAttachments = if (duckSel) _draftAttachments.value else emptyList()
        val priorMsgs = repo.getMessagesForThreadSync(tid)
        val lastCompletedImg = priorMsgs
            .filter { it.role == "assistant" && it.status == MsgStatus.COMPLETED && it.localPaths.isNotEmpty() }
            .maxByOrNull { it.createdAt }
            ?.localPaths?.firstOrNull()

        // Edit consistency: after an edit/generation, follow-up change prompts automatically chain to
        // the latest image in this thread (image_edit on last result) instead of starting a new txt2img scene.
        // Duck.ai models are text-only — no image attachments, no edit chain.
        val chainLastImage = !duckSel &&
            explicitRefs.isEmpty() &&
            s.memoryEnabled &&
            lastCompletedImg != null &&
            PromptMemory.isFollowUpEdit(prompt)

        val refPaths = when {
            duckSel -> emptyList()
            explicitRefs.isNotEmpty() -> explicitRefs
            chainLastImage && lastCompletedImg != null -> listOf(lastCompletedImg)
            else -> emptyList()
        }
        val genMode = when {
            duckSel -> "chat"
            refPaths.isNotEmpty() -> "image_edit"
            else -> "txt2img"
        }
        val effAutoOptimize = if (duckSel || genMode == "image_edit") false else s.autoOptimize

        if (!duckSel) {
            _draftImages.value = emptyList()
            _draftImageError.value = null
        } else {
            _draftAttachments.value = emptyList()
            _attachmentError.value = null
        }

        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            threadId = tid,
            role = "user",
            text = prompt,
            sentPrompt = prompt,
            model = s.model,
            aspectRatio = s.aspectRatio,
            resolution = "1k",
            autoOptimize = effAutoOptimize,
            status = MsgStatus.COMPLETED,
            genMode = genMode,
            refImages = refPaths,
            attachments = duckAttachments,
            createdAt = now,
            updatedAt = now
        )
        val assistantMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            threadId = tid,
            role = "assistant",
            text = prompt,
            sentPrompt = "",
            model = s.model,
            aspectRatio = s.aspectRatio,
            resolution = "1k",
            autoOptimize = effAutoOptimize,
            status = MsgStatus.QUEUED,
            statusDetail = "",
            genMode = genMode,
            refImages = refPaths,
            attachments = duckAttachments,
            createdAt = now + 1,
            updatedAt = now + 1
        )
        repo.upsertMessage(userMsg)
        repo.upsertMessage(assistantMsg)
        workChannel.trySend(Unit)
    }

    // ───────────────────────── Reference image uploads ─────────────────────────

    private data class SessionRef(val url: String, val sourceId: Long)

    private sealed class RefUploadResult {
        data class Ok(val refs: List<SessionRef>) : RefUploadResult()
        data class NeedFreshRoute(val reason: String) : RefUploadResult()
        data class Rejected(val message: String) : RefUploadResult()
    }

    fun addImagesFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val room = (UploadSpec.MAX_REFERENCES - _draftImages.value.size).coerceAtLeast(0)
            if (room <= 0) {
                _draftImageError.value = "Up to ${UploadSpec.MAX_REFERENCES} reference images per edit."
                return@launch
            }
            _preparingImages.value = true
            try {
                for (uri in uris.take(room)) {
                    try {
                        val prepared = ImagePreparer.prepareFromUri(appContext, uri)
                        if (_draftImages.value.size < UploadSpec.MAX_REFERENCES) {
                            _draftImages.value = _draftImages.value + DraftImageItem(
                                id = UUID.randomUUID().toString(),
                                localPath = prepared.filePath,
                                width = prepared.width,
                                height = prepared.height
                            )
                            _draftImageError.value = null
                        }
                    } catch (e: IllegalArgumentException) {
                        _draftImageError.value = e.message ?: "Could not use this image."
                    } catch (_: Exception) {
                        _draftImageError.value = "Could not read this image. Choose a JPEG, PNG, or WebP."
                    }
                }
            } finally {
                _preparingImages.value = false
            }
        }
    }

    fun attachLocalImagesAsReference(paths: List<String>) {
        val files = paths.filter { File(it).exists() }
        if (files.isEmpty()) return
        scope.launch {
            val room = (UploadSpec.MAX_REFERENCES - _draftImages.value.size).coerceAtLeast(0)
            if (room <= 0) {
                _draftImageError.value = "Up to ${UploadSpec.MAX_REFERENCES} reference images per edit."
                return@launch
            }
            _preparingImages.value = true
            try {
                for (p in files.take(room)) {
                    try {
                        val prepared = ImagePreparer.prepareFromFile(appContext, p)
                        if (_draftImages.value.size < UploadSpec.MAX_REFERENCES) {
                            _draftImages.value = _draftImages.value + DraftImageItem(
                                id = UUID.randomUUID().toString(),
                                localPath = prepared.filePath,
                                width = prepared.width,
                                height = prepared.height
                            )
                            _draftImageError.value = null
                        }
                    } catch (_: Exception) {}
                }
            } finally {
                _preparingImages.value = false
            }
        }
    }

    fun removeDraftImage(id: String) {
        _draftImages.value = _draftImages.value.filterNot { it.id == id }
    }

    fun clearDraftImageError() {
        _draftImageError.value = null
    }

    // ───────────────────────── Duck.ai attachments (PDF docs + images) ─────────────────────────

    /**
     * Imports files picked for a Duck.ai chat turn. Accepts PDF documents and images (the two
     * media types the live duck.ai Free tier supports) and enforces its limits:
     * PDF ≤ 5 MB each, ≤ 3 PDFs, ≤ 5 MB combined; images ≤ 3, resized to 512 px.
     */
    fun addDuckAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            _preparingAttachments.value = true
            try {
                for (uri in uris) {
                    val current = _draftAttachments.value
                    val mime = (appContext.contentResolver.getType(uri) ?: "").lowercase()
                    val rawName = AttachmentStore.displayName(appContext, uri)
                    val lowerName = rawName.lowercase()
                    val isPdf = mime == "application/pdf" || lowerName.endsWith(".pdf")
                    val isImage = mime.startsWith("image/") ||
                        lowerName.endsWith(".png") || lowerName.endsWith(".jpg") ||
                        lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp") ||
                        lowerName.endsWith(".gif")

                    when {
                        isPdf -> {
                            if (current.count { !it.isImage } >= AttachmentStore.MAX_PDF_FILES) {
                                _attachmentError.value = "Up to ${AttachmentStore.MAX_PDF_FILES} PDFs per message (Duck.ai free limit)."
                                continue
                            }
                            val result = AttachmentStore.importPdf(appContext, uri)
                            val att = result.attachment
                            if (att == null) {
                                _attachmentError.value = result.error ?: "Could not attach that PDF."
                                continue
                            }
                            val combined = current.filter { !it.isImage }.sumOf { it.sizeBytes } + att.sizeBytes
                            if (combined > AttachmentStore.MAX_PDF_BYTES) {
                                AttachmentStore.deleteLocal(att)
                                _attachmentError.value = "PDFs exceed the 5 MB combined Duck.ai free limit."
                                continue
                            }
                            _draftAttachments.value = _draftAttachments.value + att
                            _attachmentError.value = null
                        }
                        isImage -> {
                            if (current.count { it.isImage } >= AttachmentStore.MAX_IMAGES) {
                                _attachmentError.value = "Up to ${AttachmentStore.MAX_IMAGES} images per message (Duck.ai free limit)."
                                continue
                            }
                            val result = AttachmentStore.importImage(appContext, uri)
                            val att = result.attachment
                            if (att == null) {
                                _attachmentError.value = result.error ?: "Could not attach that image."
                                continue
                            }
                            _draftAttachments.value = _draftAttachments.value + att
                            _attachmentError.value = null
                        }
                        else -> {
                            _attachmentError.value = "Duck.ai free chats accept PDF documents and images only."
                        }
                    }
                }
            } finally {
                _preparingAttachments.value = false
            }
        }
    }

    fun removeDraftAttachment(id: String) {
        val att = _draftAttachments.value.firstOrNull { it.id == id }
        _draftAttachments.value = _draftAttachments.value.filterNot { it.id == id }
        att?.let { AttachmentStore.deleteLocal(it) }
    }

    fun clearAttachmentError() {
        _attachmentError.value = null
    }

    /**
     * Attachments are re-sent on every stateless Duck.ai turn (full history), so older turns are
     * included only while the request stays under ~7.5 MB of raw file bytes; newest turns win.
     */
    private fun duckAllowedAttachmentIds(history: List<ChatMessage>, current: ChatMessage): Set<String> {
        val candidates = history
            .filter { it.threadId == current.threadId && it.createdAt < current.createdAt }
            .filter { ModelCatalog.isDuck(it.model) && it.role == "user" && it.attachments.isNotEmpty() }
            .sortedBy { it.createdAt }
        var budget = 7_500_000L
        val allowed = mutableSetOf<String>()
        for (msg in candidates.asReversed()) {
            for (att in msg.attachments) {
                val size = runCatching { java.io.File(att.localPath).length() }.getOrDefault(0L)
                    .let { if (it > 0) it else att.sizeBytes }
                if (size <= budget) {
                    allowed.add(att.id)
                    budget -= size
                }
            }
        }
        return allowed
    }

    private suspend fun putJpegToPresignedUrl(uploadUrl: String, file: File): Boolean = withContext(Dispatchers.IO) {
        val routes = listOf(currentActiveProxy(), null) // try same proxy as session first, then direct S3 PUT
        for (route in routes) {
            try {
                val client = ProxyManager.clientFor(baseHttp, route, timeoutMs = 45_000)
                val body = file.asRequestBody("image/jpeg".toMediaType())
                val req = Request.Builder().url(uploadUrl).header("Content-Type", "image/jpeg").put(body).build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) return@withContext true
                }
            } catch (_: Exception) {}
        }
        false
    }

    private suspend fun uploadReferencesOnCurrentSession(localPaths: List<String>): RefUploadResult {
        val uploaded = mutableListOf<SessionRef>()
        for (path in localPaths) {
            val file = File(path)
            if (!file.exists()) return RefUploadResult.Rejected("Reference image file is missing on this device.")
            var one: SessionRef? = null
            for (attempt in 0 until 4) {
                val prepRes = backend.prepareUpload(file.name, "image_edit")
                val prepJ = runCatching { JSONObject(prepRes.json) }.getOrNull()
                if (!prepRes.ok || prepJ == null) {
                    delay(1200)
                    continue
                }
                if (!prepJ.optBoolean("ok")) {
                    val st = prepJ.optInt("status", 0)
                    val rem = if (prepJ.isNull("remaining")) null else prepJ.optInt("remaining")
                    val limit = prepJ.optBoolean("limitHit") || st == 429 || rem == 0
                    if (limit) {
                        return RefUploadResult.NeedFreshRoute(prepJ.optString("message", "free quota"))
                    }
                    if (st == 0 || st >= 500) {
                        delay(1200)
                        continue
                    }
                    return RefUploadResult.Rejected(prepJ.optString("message", "Could not upload image."))
                }

                val uploadUrl = prepJ.optString("uploadUrl")
                val uploadId = prepJ.optLong("uploadId", 0L)
                if (uploadUrl.isBlank() || uploadId <= 0L) {
                    delay(1000)
                    continue
                }

                if (!putJpegToPresignedUrl(uploadUrl, file)) {
                    delay(1200)
                    continue
                }

                val compRes = backend.completeUpload(uploadId)
                val compJ = runCatching { JSONObject(compRes.json) }.getOrNull()
                if (compJ != null && compJ.optBoolean("ok") && compJ.has("asset")) {
                    val asset = compJ.getJSONObject("asset")
                    val url = asset.optString("url", "")
                    val sid = asset.optLong("source_id", 0L)
                    if (url.isNotBlank() && sid > 0L) {
                        one = SessionRef(url = url, sourceId = sid)
                        break
                    }
                } else if (compJ != null) {
                    val code = compJ.optString("code", "")
                    val st = compJ.optInt("status", 0)
                    if (code in listOf(
                            "ADULT_IMAGE_REQUIRED", "INVALID_REFERENCE_IMAGE",
                            "DOCUMENT_IMAGE_NOT_ALLOWED", "REFERENCE_IMAGE_ASPECT_RATIO"
                        )
                    ) {
                        return RefUploadResult.Rejected(compJ.optString("message", "Image could not be used as reference."))
                    }
                    if (st in listOf(401, 403)) return RefUploadResult.NeedFreshRoute("session rejected")
                    delay(1200)
                }
            }
            if (one == null) return RefUploadResult.NeedFreshRoute("upload attempts exhausted (proxy/network timeout)")
            uploaded.add(one)
        }
        return RefUploadResult.Ok(uploaded)
    }

    fun protectDirectIpNow() {
        scope.launch {
            if (ModelCatalog.isDuck(_settings.value.model)) acquireProtectedDuckRouteSilently { false }
            else acquireProtectedProxyRouteSilently { false }
        }
    }

    private suspend fun acquireProtectedProxyRouteSilently(isCancelled: () -> Boolean) {
        val tried = mutableSetOf<String>()
        while (scope.isActive && !isCancelled()) {
            val done = sessionMutex.withLock {
                if (isCancelled()) return@withLock false
                for (i in 0 until 8) {
                    val picked = provisioner.checkoutReserve(emptySet(), tried) ?: break
                    tried.add(picked.node.displayAddress)
                    if (switchRouteTo(picked.node)) return@withLock true
                    provisioner.reportProxyOutcome(picked.node, false)
                }
                withContext(Dispatchers.IO) {
                    runCatching { provisioner.provisionBatch(targetCount = 10, maxCandidatesPerPass = 500) }
                }
                _reserveCount.value = provisioner.reserveCount()
                false
            }
            if (done) return
            delay(1200)
        }
    }

    private suspend fun forceFreshProxyRouteSilently() {
        sessionMutex.withLock {
            val tried = mutableSetOf<String>()
            activeRouteNode?.let { tried.add(it.displayAddress) }
            for (i in 0 until 8) {
                val picked = provisioner.checkoutReserve(emptySet(), tried) ?: break
                tried.add(picked.node.displayAddress)
                if (switchRouteTo(picked.node)) {
                    _reserveCount.value = provisioner.reserveCount()
                    return
                }
                provisioner.reportProxyOutcome(picked.node, false)
            }
            withContext(Dispatchers.IO) {
                runCatching { provisioner.provisionBatch(targetCount = 8, maxCandidatesPerPass = 420) }
            }
            _reserveCount.value = provisioner.reserveCount()
        }
    }

    fun retryMessage(assistantMessageId: String, verbatim: Boolean = false) {
        val m = allMessages.value.firstOrNull { it.id == assistantMessageId && it.role == "assistant" } ?: return
        val isDuck = ModelCatalog.isDuck(m.model)
        repo.upsertMessage(m.copy(
            status = MsgStatus.QUEUED,
            statusDetail = "",
            sentPrompt = if (verbatim || isDuck) m.text else m.sentPrompt,
            memoryMerged = if (verbatim) false else m.memoryMerged,
            answer = if (isDuck) "" else m.answer,
            reasoning = if (isDuck) "" else m.reasoning,
            localPaths = if (isDuck) emptyList() else m.localPaths,
            updatedAt = System.currentTimeMillis()
        ))
        workChannel.trySend(Unit)
    }

    fun cancelMessage(assistantMessageId: String) {
        val m = allMessages.value.firstOrNull { it.id == assistantMessageId } ?: return
        if (!m.isActive) return
        repo.upsertMessage(m.copy(status = MsgStatus.CANCELLED, statusDetail = "", updatedAt = System.currentTimeMillis()))
        activeJobDeferreds[assistantMessageId]?.complete(
            JobOutcome.Failure("CANCELLED", "Cancelled", limitHit = false, status = 0)
        )
        duckJobDeferreds[assistantMessageId]?.complete(
            DuckOutcome.Failure(DuckProtocol.ChatError(0, "CANCELLED", "Cancelled", limitHit = false, retryable = false))
        )
        scope.launch {
            if (ModelCatalog.isDuck(m.model)) duckBackend.cancelJob(assistantMessageId)
            else backend.cancelJob(assistantMessageId)
        }
    }

    /** Manual session refresh from diagnostics sheet; also silently upgrades to fresh proxy if current IP has 0 left. */
    fun forceRefreshSession(manual: Boolean = true) {
        scope.launch {
            sessionMutex.withLock {
                internalResetInProgress.set(true)
                try {
                    _status.value = _status.value.copy(phase = EnginePhase.RESETTING_SESSION, detail = "Refreshing session…")
                    if (ModelCatalog.isDuck(_settings.value.model)) {
                        duckBackend.recreateWebView(clearCookies = true)
                        duckBackend.awaitBridgeReady(timeoutMs = 25_000)
                        val info = duckInitSession()
                        if (info?.available != true) {
                            // Current exit IP is capped for Duck.ai — silently move to a fresh verified route.
                            internalResetInProgress.set(false)
                            acquireFreshDuckQuotaForManualRefresh()
                        }
                        if (manual) _toasts.tryEmit("Duck.ai session refreshed · Chat preserved.")
                    } else {
                        backend.recreateWebView(clearCookies = true, clearStorage = true)
                        backend.awaitBridgeReady(timeoutMs = 25_000)
                        val ok = refreshQuotaAndSession()
                        val rem = _quota.value.remaining
                        if (ok && (rem == null || rem == 0) && activeRouteNode == null) {
                            // Direct IP is capped — silently move to a pre-verified fresh IP right now.
                            internalResetInProgress.set(false)
                            acquireFreshQuotaForManualRefresh()
                        }
                        if (manual) {
                            _toasts.tryEmit("Session refreshed · ${_quota.value.remaining ?: "?"} free left · All chat preserved.")
                        }
                    }
                } finally {
                    internalResetInProgress.set(false)
                }
            }
        }
    }

    private suspend fun acquireFreshQuotaForManualRefresh() {
        for (i in 0 until 5) {
            val picked = provisioner.checkoutReserve(emptySet(), emptySet()) ?: break
            if (switchRouteTo(picked.node)) return
            provisioner.reportProxyOutcome(picked.node, false)
        }
    }

    fun rotateProxyManually() {
        scope.launch {
            sessionMutex.withLock {
                val pool = _settings.value.proxies
                internalResetInProgress.set(true)
                try {
                    if (ModelCatalog.isDuck(_settings.value.model)) {
                        var switched = false
                        for (candidate in pool.shuffled().take(6)) {
                            val probe = withContext(Dispatchers.IO) { ProxyManager.probeDuckQuota(baseHttp, candidate, timeoutMs = 4500) }
                            if (probe.ok && (probe.remaining ?: 0) > 0 && switchDuckRouteTo(candidate)) {
                                switched = true
                                break
                            }
                        }
                        if (!switched) {
                            internalResetInProgress.set(false)
                            acquireFreshDuckQuotaForManualRefresh()
                        }
                        _toasts.tryEmit("Duck.ai route refreshed · Context kept.")
                    } else {
                        var switched = false
                        for (candidate in pool.shuffled().take(6)) {
                            backend.setProxyOverride(candidate)
                            activeRouteNode = candidate
                            backend.recreateWebView(clearCookies = true, clearStorage = true)
                            if (backend.awaitBridgeReady(20_000) && refreshQuotaAndSession() && (_quota.value.remaining ?: 0) > 0) {
                                switched = true
                                break
                            }
                        }
                        if (!switched) {
                            acquireFreshQuotaForManualRefresh()
                        }
                        _toasts.tryEmit("Route refreshed · ${_quota.value.remaining ?: "?"} free left · Context kept.")
                    }
                } finally {
                    internalResetInProgress.set(false)
                }
            }
        }
    }

    fun setActiveProxy(proxyId: String?) {
        scope.launch {
            sessionMutex.withLock {
                val target = if (proxyId == null) null else _settings.value.proxies.firstOrNull { it.id == proxyId }
                internalResetInProgress.set(true)
                try {
                    if (ModelCatalog.isDuck(_settings.value.model)) {
                        internalResetInProgress.set(false)
                        val ok = switchDuckRouteTo(target)
                        if (target != null && ok) updateProxyNode(target.copy(lastOk = true))
                        _toasts.tryEmit(
                            if (target == null) "Duck.ai using direct connection now."
                            else "Duck.ai active proxy: ${target.displayAddress}"
                        )
                    } else {
                        activeRouteNode = target
                        backend.setProxyOverride(target)
                        backend.recreateWebView(clearCookies = true, clearStorage = true)
                        backend.awaitBridgeReady(timeoutMs = 25_000)
                        refreshQuotaAndSession()
                        _toasts.tryEmit(
                            if (target == null) "Using direct connection now."
                            else "Active proxy: ${target.displayAddress}"
                        )
                    }
                } finally {
                    internalResetInProgress.set(false)
                }
            }
        }
    }

    fun addProxiesFromText(text: String, onResult: (Int) -> Unit = {}) {
        val parsed = ProxyManager.parseBulk(text)
        if (parsed.isEmpty()) {
            onResult(0)
            return
        }
        val current = _settings.value.proxies.toMutableList()
        val existingKeys = current.map { "${it.type}:${it.host}:${it.port}:${it.username}" }.toMutableSet()
        var added = 0
        for (p in parsed) {
            val k = "${p.type}:${p.host}:${p.port}:${p.username}"
            if (existingKeys.add(k)) {
                current.add(p)
                added++
            }
        }
        updateSettings { it.copy(proxies = current) }
        onResult(added)
    }

    fun importProxiesFromUrl(url: String) {
        scope.launch {
            try {
                val text = ProxyManager.downloadProxyList(baseHttp, url)
                val parsed = ProxyManager.parseBulk(text)
                val current = _settings.value.proxies.toMutableList()
                val keys = current.map { "${it.type}:${it.host}:${it.port}:${it.username}" }.toMutableSet()
                var added = 0
                parsed.forEach { p ->
                    if (keys.add("${p.type}:${p.host}:${p.port}:${p.username}")) {
                        current.add(p)
                        added++
                    }
                }
                updateSettings { it.copy(proxies = current) }
                _toasts.tryEmit("Imported $added proxies (${parsed.size} found).")
            } catch (e: Exception) {
                _toasts.tryEmit("Proxy import failed: ${e.message ?: "network error"}")
            }
        }
    }

    fun removeProxy(id: String) {
        val next = _settings.value.proxies.filterNot { it.id == id }
        updateSettings { it.copy(proxies = next) }
        if (activeRouteNode?.id == id) setActiveProxy(null)
    }

    fun clearProxies() {
        updateSettings { it.copy(proxies = emptyList()) }
        if (activeRouteNode != null && _settings.value.proxies.isEmpty()) {
            setActiveProxy(null)
        }
    }

    fun testSingleProxy(id: String) {
        val target = _settings.value.proxies.firstOrNull { it.id == id } ?: return
        scope.launch {
            val tested = withContext(Dispatchers.IO) { ProxyManager.testProxy(baseHttp, target, timeoutMs = 7000) }
            updateProxyNode(tested)
            _toasts.tryEmit(
                if (tested.lastOk == true) "Proxy ${tested.displayAddress} OK · ${tested.latencyMs} ms"
                else "Proxy ${tested.displayAddress} unreachable."
            )
        }
    }

    fun testAllProxies() {
        if (_testingProxies.value) return
        scope.launch {
            _testingProxies.value = true
            try {
                val list = _settings.value.proxies
                val tested = ProxyManager.testAllProxies(baseHttp, list)
                val map = tested.associateBy { it.id }
                val updated = _settings.value.proxies.map { map[it.id] ?: it }
                updateSettings { it.copy(proxies = updated) }
                val okCount = tested.count { it.lastOk == true }
                _toasts.tryEmit("Proxy test: $okCount / ${tested.size} working.")
            } finally {
                _testingProxies.value = false
            }
        }
    }

    private fun updateProxyNode(updated: ProxyNode) {
        val next = _settings.value.proxies.map { if (it.id == updated.id) updated else it }
        updateSettings { it.copy(proxies = next) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val prev = _settings.value
        val next = transform(prev)
        _settings.value = next
        settingsStore.save(next)
        if (!prev.preferProxyFirst && next.preferProxyFirst && activeRouteNode == null) {
            protectDirectIpNow()
        }
        // Switching to a Duck.ai model: warm the hidden Duck WebView in the background so the
        // first prompt (and Open WebView) is instant.
        if (!ModelCatalog.isDuck(prev.model) && ModelCatalog.isDuck(next.model)) {
            scope.launch {
                sessionMutex.withLock {
                    if (duckSelected() && !duckBackend.isBridgeReady && duckBackend.webView == null) {
                        internalResetInProgress.set(true)
                        try { initializeDuckBackend() } finally { internalResetInProgress.set(false) }
                    }
                }
            }
        }
    }

    fun selectThread(threadId: String?) {
        _activeThreadId.value = threadId
    }

    fun newChat() {
        _activeThreadId.value = null
    }

    fun renameThread(threadId: String, title: String) {
        val t = title.trim()
        if (t.isNotEmpty()) repo.updateThreadTitle(threadId, t.take(80))
    }

    fun deleteThread(threadId: String) {
        allMessages.value.filter { it.threadId == threadId && it.isActive }.forEach { cancelMessage(it.id) }
        repo.deleteThread(threadId)
        if (_activeThreadId.value == threadId) _activeThreadId.value = null
    }

    fun getThreadMessages(threadId: String): List<ChatMessage> = repo.getMessagesForThreadSync(threadId)

    suspend fun saveImageToGallery(path: String): Boolean = withContext(Dispatchers.IO) {
        imageStore.saveToGallery(path)
    }

    fun shareImage(path: String) = imageStore.shareImage(path)

    fun attachToActivity(activity: android.app.Activity) {
        backend.attachHiddenToActivity(activity)
        duckBackend.attachHiddenToActivity(activity)
    }

    private fun duckSelected(): Boolean = ModelCatalog.isDuck(_settings.value.model)

    fun reloadBackendWebView() {
        mainHandler.post {
            if (duckSelected()) duckBackend.webView?.reload() else backend.webView?.reload()
        }
    }

    /** "Open Live WebView" shows the hidden WebView of the currently selected provider (Chatr or Duck.ai). */
    suspend fun attachWebViewTo(container: android.view.ViewGroup) {
        if (duckSelected()) duckBackend.attachToContainer(container) else backend.attachToContainer(container)
    }

    suspend fun detachWebViewToHidden() {
        backend.detachToHidden()
        duckBackend.detachToHidden()
    }

    // ───────────────────────────── WebView callbacks ─────────────────────────────

    override fun onBridgeReady(token: String) {}

    override fun onJobEvent(token: String, jobId: String, type: String, json: String) {
        scope.launch {
            val j = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
            if (jobId == "__session__") {
                if (type == "quota") {
                    val rem = if (j.isNull("remaining")) null else j.optInt("remaining")
                    applyQuotaValues(rem, j.optInt("pendingTrials", 0), j.optLong("trialResetAt", 0L).takeIf { it > 0 })
                }
                return@launch
            }

            val m = allMessages.value.firstOrNull { it.id == jobId } ?: return@launch
            if (m.status == MsgStatus.CANCELLED) return@launch

            when (type) {
                "submitting" -> {
                    if (m.isActive) {
                        repo.upsertMessage(m.copy(status = MsgStatus.SUBMITTING, updatedAt = System.currentTimeMillis()))
                    }
                }
                "accepted" -> {
                    val cid = j.optLong("creationId", 0L)
                    val rem = if (j.isNull("remaining")) null else j.optInt("remaining")
                    applyQuotaValues(rem, j.optInt("pendingTrials", 0), j.optLong("trialResetAt", 0L).takeIf { it > 0 })
                    repo.upsertMessage(m.copy(
                        status = MsgStatus.GENERATING,
                        creationId = cid,
                        serverProjectId = j.optLong("projectId", 0L),
                        requestToken = j.optString("requestId", ""),
                        remainingAfter = rem ?: -1,
                        statusDetail = "",
                        updatedAt = System.currentTimeMillis()
                    ))
                }
                "progress" -> {
                    if (m.isActive) {
                        repo.upsertMessage(m.copy(status = MsgStatus.GENERATING, statusDetail = "", updatedAt = System.currentTimeMillis()))
                    }
                }
                "completed" -> {
                    val urlsArr = j.optJSONArray("urls")
                    val urls = mutableListOf<String>()
                    if (urlsArr != null) {
                        for (i in 0 until urlsArr.length()) {
                            val u = urlsArr.optString(i, "")
                            if (u.isNotBlank()) urls.add(u)
                        }
                    }
                    val rem = if (j.isNull("remaining")) null else j.optInt("remaining")
                    activeJobDeferreds[jobId]?.complete(JobOutcome.Success(urls, j.optLong("creationId", m.creationId), rem))
                }
                "error" -> {
                    val code = if (j.isNull("code")) "ERROR" else j.optString("code", "ERROR")
                    val msg = j.optString("message", "Generation request failed")
                    val rem = if (j.isNull("remaining")) null else j.optInt("remaining")
                    val resetAt = j.optLong("trialResetAt", 0L).takeIf { it > 0 }
                    activeJobDeferreds[jobId]?.complete(
                        JobOutcome.Failure(
                            code = code,
                            message = msg,
                            limitHit = j.optBoolean("limitHit", false),
                            status = j.optInt("status", 0),
                            remaining = rem,
                            trialResetAt = resetAt,
                            retryable = j.optBoolean("retryable", false) || code == "NETWORK_ERROR"
                        )
                    )
                }
                "failed" -> {
                    val code = j.optString("code", "GENERATION_FAILED")
                    val msg = j.optString("message", "Image generation failed on server")
                    activeJobDeferreds[jobId]?.complete(
                        JobOutcome.Failure(code = code, message = msg, limitHit = false, status = 200, retryable = code == "POLL_TIMEOUT")
                    )
                }
            }
        }
    }

    override fun onWebViewStateChanged(isLoading: Boolean, url: String?) {}

    override fun onWebViewError(message: String) {
        android.util.Log.w(TAG, "WebViewClient: $message")
    }

    private fun currentActiveProxy(): ProxyNode? = activeRouteNode

    private fun parseMessage(json: String): String? =
        runCatching { JSONObject(json).optString("message", "").ifBlank { null } }.getOrNull()

    private fun makeTitle(prompt: String): String {
        val clean = prompt.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 34) clean else clean.take(34).trimEnd() + "…"
    }

    fun backendWebView(): android.webkit.WebView? = backend.webView
}
