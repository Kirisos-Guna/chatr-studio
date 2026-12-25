package com.chatr.studio

import android.app.Application
import com.chatr.studio.engine.GenerationEngine
import com.chatr.studio.update.AppUpdater
import java.io.File

class ChatrApp : Application() {

    val engine: GenerationEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        GenerationEngine(this)
    }

    val updater: AppUpdater by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppUpdater(this)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Runs before any WebView/Chromium profile is opened in this process:
        // purges persisted Service Workers (prevents Workbox from serving cached API/project data
        // across proxy switches) and stale cross-WebView sessionStorage entries.
        runCatching {
            val base = File(applicationInfo.dataDir, "app_webview/Default")
            File(base, "Service Worker").deleteRecursively()
            File(base, "Session Storage").deleteRecursively()
        }
    }

    companion object {
        lateinit var instance: ChatrApp
            private set
    }
}
