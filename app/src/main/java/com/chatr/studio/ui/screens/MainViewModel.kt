package com.chatr.studio.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chatr.studio.data.AppSettings
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.ChatThread
import com.chatr.studio.data.DraftImageItem
import com.chatr.studio.data.EngineStatus
import com.chatr.studio.data.MessageAttachment
import com.chatr.studio.data.QuotaState
import com.chatr.studio.engine.GenerationEngine
import com.chatr.studio.update.AppUpdater
import com.chatr.studio.update.UpdateInfo
import com.chatr.studio.update.UpdateState
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class AppScreen { CHAT, PROXIES, LIVE_WEBVIEW }

class MainViewModel(private val engine: GenerationEngine, val updater: AppUpdater) : ViewModel() {
    val updateState: StateFlow<UpdateState> = updater.state

    fun checkUpdatesSilently() {
        viewModelScope.launch { updater.checkForUpdate(manual = false) }
    }

    fun checkUpdatesManually() {
        viewModelScope.launch { updater.checkForUpdate(manual = true) }
    }

    fun startUpdateDownload(info: UpdateInfo) {
        viewModelScope.launch { updater.downloadAndVerify(info) }
    }

    fun dismissUpdateBanner() = updater.dismissBanner()
    fun resetUpdateState() = updater.resetToIdle()
    fun launchApkInstall(path: String): Boolean = updater.launchInstall(path)
    fun canInstallDirectly(): Boolean = updater.canInstallDirectly()
    fun unknownSourcesIntent(): android.content.Intent? = updater.unknownSourcesSettingsIntent()
    val threads: StateFlow<List<ChatThread>> = engine.threads
    val activeThreadId: StateFlow<String?> = engine.activeThreadId
    val messages: StateFlow<List<ChatMessage>> = engine.activeThreadMessages
    val allMessages: StateFlow<List<ChatMessage>> = engine.allMessages
    val settings: StateFlow<AppSettings> = engine.settings
    val quota: StateFlow<QuotaState> = engine.quota
    val status: StateFlow<EngineStatus> = engine.status
    val toasts: SharedFlow<String> = engine.toasts
    val testingProxies: StateFlow<Boolean> = engine.testingProxies
    val autoReserveSize: StateFlow<Int> = engine.autoReserveSize
    val draftImages: StateFlow<List<DraftImageItem>> = engine.draftImages
    val draftImageError: StateFlow<String?> = engine.draftImageError
    val preparingImages: StateFlow<Boolean> = engine.preparingImages
    val draftAttachments: StateFlow<List<MessageAttachment>> = engine.draftAttachments
    val attachmentError: StateFlow<String?> = engine.attachmentError
    val preparingAttachments: StateFlow<Boolean> = engine.preparingAttachments

    fun addImagesFromUris(uris: List<android.net.Uri>) = engine.addImagesFromUris(uris)
    fun removeDraftImage(id: String) = engine.removeDraftImage(id)
    fun clearDraftImageError() = engine.clearDraftImageError()
    fun attachLocalImagesAsReference(paths: List<String>) = engine.attachLocalImagesAsReference(paths)
    fun addDuckAttachments(uris: List<android.net.Uri>) = engine.addDuckAttachments(uris)
    fun removeDraftAttachment(id: String) = engine.removeDraftAttachment(id)
    fun clearAttachmentError() = engine.clearAttachmentError()

    fun sendPrompt(text: String) = engine.sendPrompt(text)
    fun retryMessage(id: String, verbatim: Boolean = false) = engine.retryMessage(id, verbatim)
    fun cancelMessage(id: String) = engine.cancelMessage(id)
    fun newChat() = engine.newChat()
    fun selectThread(id: String?) = engine.selectThread(id)
    fun renameThread(id: String, title: String) = engine.renameThread(id, title)
    fun deleteThread(id: String) = engine.deleteThread(id)
    fun updateSettings(transform: (AppSettings) -> AppSettings) = engine.updateSettings(transform)

    fun forceRefreshSession() = engine.forceRefreshSession(manual = true)
    fun rotateProxyManually() = engine.rotateProxyManually()
    fun setActiveProxy(id: String?) = engine.setActiveProxy(id)
    fun addProxiesFromText(text: String, onResult: (Int) -> Unit = {}) = engine.addProxiesFromText(text, onResult)
    fun importProxiesFromUrl(url: String) = engine.importProxiesFromUrl(url)
    fun removeProxy(id: String) = engine.removeProxy(id)
    fun clearProxies() = engine.clearProxies()
    fun testSingleProxy(id: String) = engine.testSingleProxy(id)
    fun testAllProxies() = engine.testAllProxies()

    suspend fun saveImageToGallery(path: String): Boolean = engine.saveImageToGallery(path)
    fun shareImage(path: String) = engine.shareImage(path)
    fun reloadWebView() = engine.reloadBackendWebView()
    suspend fun attachWebViewTo(container: android.view.ViewGroup) = engine.attachWebViewTo(container)
    suspend fun detachWebViewToHidden() = engine.detachWebViewToHidden()
}
