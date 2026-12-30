package com.chatr.studio.ui.screens

import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import kotlinx.coroutines.launch

/**
 * Shows the exact backend WebView instance (reparented, never reloaded).
 * Pressing Back returns to the ChatGPT UI and parks the same WebView back in its hidden host.
 */
@Composable
fun LiveWebViewScreen(vm: MainViewModel, onBack: () -> Unit) {
    val palette = LocalChatPalette.current
    val scope = rememberCoroutineScope()
    val status by vm.status.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val duckMode = com.chatr.studio.data.ModelCatalog.isDuck(settings.model)

    var hostFrame by remember { mutableStateOf<FrameLayout?>(null) }

    LaunchedEffect(hostFrame, status.webViewReady, settings.model) {
        hostFrame?.let { frame -> vm.attachWebViewTo(frame) }
    }

    DisposableEffect(Unit) {
        onDispose {
            scope.launch { vm.detachWebViewToHidden() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.bg)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(ChatIcons.ChevronLeft, contentDescription = "Back to chat", tint = palette.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Live WebView Backend", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                Text(
                    text = if (duckMode) "duck.ai · private chat · hidden WebView backend"
                    else "thechatr.ai/playground · tab=image · model=qwen_2.1_nsfw",
                    fontSize = 11.sp,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { vm.reloadWebView() }) {
                Icon(ChatIcons.Refresh, contentDescription = "Reload page", tint = palette.textPrimary)
            }
            IconButton(onClick = onBack) {
                Icon(ChatIcons.Check, contentDescription = "Done — return to chat", tint = ChatGptGreen)
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.composerBg)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = "Same WebView & session used by Chat. Changes or logins here apply to the backend. Your ChatGPT chat history is saved locally regardless.",
                fontSize = 11.sp,
                color = palette.textSecondary,
                lineHeight = 15.sp
            )
        }

        AndroidView(
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    hostFrame = this
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f),
            update = { frame -> hostFrame = frame }
        )
    }
}
