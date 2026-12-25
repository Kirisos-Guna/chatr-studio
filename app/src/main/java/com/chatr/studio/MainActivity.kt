package com.chatr.studio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chatr.studio.ui.screens.AppScreen
import com.chatr.studio.ui.screens.ChatScreen
import com.chatr.studio.ui.screens.LiveWebViewScreen
import com.chatr.studio.ui.screens.MainViewModel
import com.chatr.studio.ui.screens.ProxyPoolScreen
import com.chatr.studio.ui.theme.ChatrTheme

class MainActivity : ComponentActivity() {

    private var appScreenState = mutableStateOf(AppScreen.CHAT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = applicationContext as ChatrApp
        handleDebugIntent(intent)
        app.engine.attachToActivity(this)
        val engine = app.engine

        setContent {
            val vm = remember { MainViewModel(engine, app.updater) }
            val settings by vm.settings.collectAsStateWithLifecycle()
            var screen by appScreenState

            BackHandler(enabled = screen != AppScreen.CHAT) {
                screen = AppScreen.CHAT
            }

            LaunchedEffect(screen) {
                if (screen != AppScreen.LIVE_WEBVIEW) {
                    vm.detachWebViewToHidden()
                }
            }

            ChatrTheme(themeMode = settings.themeMode) {
                when (screen) {
                    AppScreen.CHAT -> ChatScreen(
                        vm = vm,
                        onOpenProxies = { screen = AppScreen.PROXIES },
                        onOpenLiveWebView = { screen = AppScreen.LIVE_WEBVIEW }
                    )
                    AppScreen.PROXIES -> ProxyPoolScreen(
                        vm = vm,
                        onBack = { screen = AppScreen.CHAT }
                    )
                    AppScreen.LIVE_WEBVIEW -> LiveWebViewScreen(
                        vm = vm,
                        onBack = { screen = AppScreen.CHAT }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleDebugIntent(intent)
    }

    private fun handleDebugIntent(intent: android.content.Intent?) {
        if (intent == null || !com.chatr.studio.BuildConfig.DEBUG) return
        if (intent.hasExtra("update_api_override")) {
            val app = applicationContext as ChatrApp
            app.updater.debugOverrideUrl = intent.getStringExtra("update_api_override")?.takeIf { it.isNotBlank() }
            app.updater.resetToIdle()
        }
    }
}
