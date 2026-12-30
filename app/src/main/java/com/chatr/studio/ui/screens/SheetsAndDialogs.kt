@file:OptIn(ExperimentalMaterial3Api::class)

package com.chatr.studio.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.chatr.studio.R
import com.chatr.studio.data.AppSettings
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.EnginePhase
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.engine.DuckProtocol
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun QuotaSessionSheet(
    vm: MainViewModel,
    onDismiss: () -> Unit,
    onOpenProxies: () -> Unit,
    onOpenLiveWebView: () -> Unit
) {
    val palette = LocalChatPalette.current
    val quota by vm.quota.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val allMessages by vm.allMessages.collectAsStateWithLifecycle()
    val threads by vm.threads.collectAsStateWithLifecycle()

    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.bg,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            Text("Session & free quota", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text("Anonymous guest mode · Chatr playground + Duck.ai backends · silent auto route recovery", fontSize = 13.sp, color = palette.textSecondary)

            Spacer(Modifier.height(18.dp))

            Surface(
                color = palette.cardBg,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, palette.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            val rem = quota.remaining
                            Text(
                                text = if (rem != null) "$rem" else "—",
                                fontSize = 44.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (rem == 0) palette.danger else ChatGptGreen
                            )
                            Text(
                                text = "of ${quota.windowLimit} free images remaining",
                                fontSize = 13.sp,
                                color = palette.textSecondary
                            )
                        }
                        if (quota.pendingTrials > 0) {
                            Surface(
                                color = ChatGptGreen.copy(alpha = 0.15f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "${quota.pendingTrials} generating",
                                    color = ChatGptGreen,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    val fraction = ((quota.remaining ?: 0).toFloat() / quota.windowLimit.coerceAtLeast(1)).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp)),
                        color = if (fraction <= 0f) palette.danger else ChatGptGreen,
                        trackColor = palette.surface
                    )

                    val resetAt = quota.trialResetAt
                    if (resetAt != null) {
                        val diff = (resetAt - now).coerceAtLeast(0L)
                        val h = diff / 3_600_000
                        val m = (diff % 3_600_000) / 60_000
                        val s = (diff % 60_000) / 1000
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(ChatIcons.Clock, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Daily quota window resets in ${h}h ${m}m ${s}s",
                                fontSize = 12.sp,
                                color = palette.textMuted
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Surface(
                color = palette.cardBg,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, palette.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    InfoRow("Engine status", status.detail)
                    InfoRow("Public exit IP", status.publicIp ?: "Detecting…")
                    InfoRow("WebView route", status.activeProxyLabel)
                    InfoRow("Local memory", "${threads.size} chats · ${allMessages.count { it.role == "user" }} prompts saved on device")
                }
            }

            Spacer(Modifier.height(16.dp))

            val isResetting = status.phase == EnginePhase.RESETTING_SESSION || status.phase == EnginePhase.ROTATING_PROXY
            Button(
                onClick = { vm.forceRefreshSession() },
                enabled = !isResetting,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
            ) {
                if (isResetting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.sendFg)
                    Spacer(Modifier.width(10.dp))
                } else {
                    Icon(ChatIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (isResetting) "Refreshing WebView…" else "Refresh browser session (keep chat)")
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { vm.rotateProxyManually() },
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Text("Rotate proxy", color = palette.textPrimary, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenLiveWebView()
                    },
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Text("Open WebView", color = palette.textPrimary, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onOpenProxies()
                },
                modifier = Modifier.fillMaxWidth().height(44.dp),
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, palette.border)
            ) {
                Text("Manage Proxy Pool (${settings.proxies.size})", color = palette.textPrimary, fontSize = 13.sp)
            }

            Spacer(Modifier.height(14.dp))

            SwitchRow(
                title = "Protect my direct IP (use proxies first)",
                subtitle = "Keeps your own Wi-Fi/mobile IP quota untouched — routes through fresh proxies first",
                checked = settings.preferProxyFirst,
                onChange = { v -> vm.updateSettings { it.copy(preferProxyFirst = v) } }
            )
            SwitchRow(
                title = "Auto-rotate proxy on limit",
                subtitle = "Switch to next working proxy IP when free quota hits zero",
                checked = settings.autoRotateProxy,
                onChange = { v -> vm.updateSettings { it.copy(autoRotateProxy = v) } }
            )
            SwitchRow(
                title = "Auto-refresh session on IP change",
                subtitle = "Adopt external network IP changes automatically when idle",
                checked = settings.autoDetectIp,
                onChange = { v -> vm.updateSettings { it.copy(autoDetectIp = v) } }
            )

            Spacer(Modifier.height(10.dp))
            val autoReserve by vm.autoReserveSize.collectAsStateWithLifecycle()
            Text(
                text = "Auto standby pool: $autoReserve fresh IPs pre-verified with free quota. Limit handling switches routes silently in the background — you never see a pause screen or need to touch Airplane Mode. Your prompts and images stay saved on this phone permanently.",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = palette.textMuted
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val palette = LocalChatPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.width(104.dp))
        Text(value, color = palette.textPrimary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = LocalChatPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.textMuted, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = ChatGptGreen, checkedThumbColor = Color.White)
        )
    }
}

@Composable
fun GenerationOptionsSheet(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onUploadPhotos: (() -> Unit)? = null
) {
    val palette = LocalChatPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bg,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 28.dp)
        ) {
            Text("Generation options", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Spacer(Modifier.height(16.dp))

            if (onUploadPhotos != null) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onUploadPhotos()
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(23.dp),
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Icon(ChatIcons.Plus, contentDescription = null, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Attach photos for image edit (up to 3)", color = palette.textPrimary, fontSize = 14.sp)
                }
                Spacer(Modifier.height(16.dp))
            }

            Text("Aspect ratio", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(10.dp))

            ModelCatalog.aspectRatios.chunked(4).forEach { rowItems ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rowItems.forEach { ratio ->
                        val selected = settings.aspectRatio == ratio
                        Surface(
                            color = if (selected) ChatGptGreen.copy(alpha = 0.14f) else palette.cardBg,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, if (selected) ChatGptGreen else palette.border),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onUpdate { s -> s.copy(aspectRatio = ratio) } }
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp)
                            ) {
                                Box(modifier = Modifier.height(34.dp), contentAlignment = Alignment.Center) {
                                    RatioGlyph(ratio, selected)
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(ratio, fontSize = 12.sp, color = if (selected) palette.textPrimary else palette.textSecondary)
                            }
                        }
                    }
                    repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(10.dp))
            }

            Spacer(Modifier.height(8.dp))
            Text("Model (free trial)", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(10.dp))
            ModelCatalog.chatrOptions.forEach { opt ->
                ModelOptionCard(
                    title = opt.title,
                    subtitle = opt.subtitle,
                    selected = settings.model == opt.key,
                    onClick = { onUpdate { s -> s.copy(model = opt.key) } }
                )
                Spacer(Modifier.height(8.dp))
            }
            Text("Free guest trial uses 1K resolution on ${ModelCatalog.titleFor(settings.model)}. Higher resolutions consume paid coins.", fontSize = 11.sp, color = palette.textMuted)

            Spacer(Modifier.height(16.dp))
            SwitchRow(
                title = "Smart Prompt Memory",
                subtitle = "Follow-ups like 'make it night' merge previous scene context",
                checked = settings.memoryEnabled,
                onChange = { v -> onUpdate { s -> s.copy(memoryEnabled = v) } }
            )
            SwitchRow(
                title = "Auto-optimize prompt",
                subtitle = "Allow Chatr to enrich prompt phrasing before generation",
                checked = settings.autoOptimize,
                onChange = { v -> onUpdate { s -> s.copy(autoOptimize = v) } }
            )

            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(23.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
            ) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun RatioGlyph(ratio: String, selected: Boolean) {
    val palette = LocalChatPalette.current
    val strokeColor = if (selected) ChatGptGreen else palette.textSecondary
    Canvas(modifier = Modifier.size(width = 40.dp, height = 32.dp)) {
        val parts = ratio.split(":")
        val w = parts.getOrNull(0)?.toFloatOrNull() ?: 1f
        val h = parts.getOrNull(1)?.toFloatOrNull() ?: 1f
        val maxW = size.width * 0.85f
        val maxH = size.height * 0.9f
        val scale = minOf(maxW / w, maxH / h)
        val rw = w * scale
        val rh = h * scale
        val left = (size.width - rw) / 2f
        val top = (size.height - rh) / 2f
        drawRoundRect(
            color = strokeColor,
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(rw, rh),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f),
            style = Stroke(width = 3.2f)
        )
    }
}

@Composable
fun ModelPickerSheet(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit
) {
    val palette = LocalChatPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bg,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Choose model", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text("Two hidden-WebView backends — both rotate to fresh verified routes automatically when a limit is reached.", fontSize = 13.sp, color = palette.textSecondary)
            Spacer(Modifier.height(16.dp))

            Text("Duck.ai — private text chat (unlimited with auto route recovery)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(8.dp))
            ModelCatalog.duckOptions.forEach { opt ->
                ModelOptionCard(
                    title = opt.title,
                    subtitle = opt.subtitle,
                    selected = settings.model == opt.key,
                    onClick = {
                        onUpdate { s -> s.copy(model = opt.key) }
                        onDismiss()
                    }
                )
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(8.dp))
            Text("Chatr — image generation (anonymous free trial)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(8.dp))
            ModelCatalog.chatrOptions.forEach { opt ->
                ModelOptionCard(
                    title = opt.title,
                    subtitle = opt.subtitle,
                    selected = settings.model == opt.key,
                    onClick = {
                        onUpdate { s -> s.copy(model = opt.key) }
                        onDismiss()
                    }
                )
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "Duck.ai models reply as text in the same chat threads (history stays on-device). Need paid/coin Chatr models? Open the Live WebView from the top bar, sign into your account there if you choose, and generations will run under that signed-in session.",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = palette.textMuted
            )
        }
    }
}

@Composable
private fun ModelOptionCard(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalChatPalette.current
    Surface(
        color = if (selected) ChatGptGreen.copy(alpha = 0.12f) else palette.cardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (selected) ChatGptGreen else palette.border),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = palette.textSecondary, fontSize = 12.sp)
            }
            if (selected) {
                Icon(ChatIcons.Check, contentDescription = "Selected", tint = ChatGptGreen, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
fun MessageDetailsSheet(
    message: ChatMessage,
    onDismiss: () -> Unit,
    onUsePrompt: (String) -> Unit,
    onRetry: () -> Unit,
    onSaveAllImages: (List<String>) -> Unit
) {
    val palette = LocalChatPalette.current
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bg,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Creation & memory details", fontSize = 19.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Spacer(Modifier.height(14.dp))

            Surface(color = palette.cardBg, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val timeStr = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault()).format(Date(message.createdAt))
                    Text("Time: $timeStr", color = palette.textSecondary, fontSize = 12.sp)
                    Text("Model: ${ModelCatalog.titleFor(message.model)} (${message.model})", color = palette.textSecondary, fontSize = 12.sp)
                    Text("Aspect ratio: ${message.aspectRatio} · Resolution: ${message.resolution} · Auto-optimize: ${message.autoOptimize}", color = palette.textSecondary, fontSize = 12.sp)
                    if (message.attachments.isNotEmpty()) Text("Attachments: ${message.attachments.joinToString(", ") { it.name }}", color = palette.textSecondary, fontSize = 12.sp)
                    if (message.creationId > 0) Text("Creation ID: ${message.creationId}", color = palette.textSecondary, fontSize = 12.sp)
                    if (message.exitIp.isNotBlank()) Text("Generated on IP: ${message.exitIp} (${message.proxyLabel.ifBlank { "Direct" }})", color = palette.textSecondary, fontSize = 12.sp)
                    if (message.remainingAfter >= 0) Text("Quota left after this run: ${message.remainingAfter}", color = ChatGptGreen, fontSize = 12.sp)
                    Text("Saved local images: ${message.localPaths.size} (stored in app files — never expire)", color = palette.textSecondary, fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("You typed", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(6.dp))
            Surface(color = palette.cardBg, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Text(message.text, color = palette.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(12.dp))
            }

            if (message.sentPrompt.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (message.memoryMerged) "Sent prompt (memory context merged)" else "Sent prompt (verbatim)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (message.memoryMerged) ChatGptGreen else palette.textSecondary
                    )
                }
                Spacer(Modifier.height(6.dp))
                Surface(color = palette.cardBg, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(message.sentPrompt, color = palette.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(12.dp))
                }
            }

            if (message.answer.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text("Duck.ai reply", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
                Spacer(Modifier.height(6.dp))
                Surface(color = palette.cardBg, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(message.answer, color = palette.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(12.dp))
                }
            }

            if (message.statusDetail.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text("Status: ${message.statusDetail}", color = palette.textSecondary, fontSize = 12.sp)
            }

            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", message.sentPrompt.ifBlank { message.text }))
                        Toast.makeText(context, "Prompt copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Copy", fontSize = 12.sp, color = palette.textPrimary) }

                OutlinedButton(
                    onClick = {
                        onUsePrompt(message.text)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Use prompt", fontSize = 12.sp, color = palette.textPrimary) }

                OutlinedButton(
                    onClick = {
                        onRetry()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Regenerate", fontSize = 12.sp, color = palette.textPrimary) }
            }

            if (message.localPaths.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        onSaveAllImages(message.localPaths)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(23.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                ) {
                    Text("Save all images to Gallery")
                }
            }
        }
    }
}

@Composable
fun DuckToolsSheet(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit
) {
    val palette = LocalChatPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bg,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Duck.ai tools", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Spacer(Modifier.height(6.dp))
            Text("Same tools as duck.ai — applied to your Duck.ai prompts.", fontSize = 13.sp, color = palette.textSecondary)
            Spacer(Modifier.height(10.dp))

            SwitchRow(
                title = "Web Search",
                subtitle = "Source answers from the web",
                checked = settings.duckWebSearch,
                onChange = { v -> onUpdate { s -> s.copy(duckWebSearch = v) } }
            )
            SwitchRow(
                title = "Create Image",
                subtitle = "Turn text into images (GPT Image)",
                checked = settings.duckCreateImage,
                onChange = { v -> onUpdate { s -> s.copy(duckCreateImage = v) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("Customize responses", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Text("Set tone, length and behavior", fontSize = 12.sp, color = palette.textMuted)
            Spacer(Modifier.height(10.dp))

            Text("Tone", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DuckProtocol.CUSTOM_TONES.forEach { tone ->
                    DuckOptionChip(label = tone, selected = settings.duckCustomTone == tone) {
                        onUpdate { s -> s.copy(duckCustomTone = tone) }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("Length", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DuckProtocol.CUSTOM_LENGTHS.forEach { len ->
                    DuckOptionChip(label = len, selected = settings.duckCustomLength == len) {
                        onUpdate { s -> s.copy(duckCustomLength = len) }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("Additional instructions", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = settings.duckCustomInstructions,
                onValueChange = { v -> onUpdate { s -> s.copy(duckCustomInstructions = v.take(600)) } },
                placeholder = { Text("e.g. Always end with a one-line summary", fontSize = 13.sp) },
                textStyle = TextStyle(fontSize = 14.sp, color = palette.textPrimary),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ChatGptGreen,
                    unfocusedBorderColor = palette.border,
                    cursorColor = ChatGptGreen,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp, max = 140.dp)
            )

            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    onUpdate { s ->
                        s.copy(duckCustomTone = "Default", duckCustomLength = "Default", duckCustomInstructions = "")
                    }
                },
                modifier = Modifier.height(42.dp),
                shape = RoundedCornerShape(21.dp),
                border = BorderStroke(1.dp, palette.border)
            ) {
                Text("Reset customization", color = palette.textPrimary, fontSize = 13.sp)
            }

            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(23.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
            ) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun DuckOptionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalChatPalette.current
    Surface(
        color = if (selected) ChatGptGreen.copy(alpha = 0.14f) else palette.cardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (selected) ChatGptGreen else palette.border),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            color = if (selected) palette.textPrimary else palette.textSecondary,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
fun RenameThreadDialog(initialTitle: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val palette = LocalChatPalette.current
    var text by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.textPrimary,
        textContentColor = palette.textPrimary,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary,
                    focusedBorderColor = ChatGptGreen,
                    unfocusedBorderColor = palette.border,
                    cursorColor = ChatGptGreen
                )
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text); onDismiss() }) { Text("Save", color = ChatGptGreen) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textSecondary) }
        }
    )
}

@Composable
fun ImageViewerDialog(
    images: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onShare: (String) -> Unit
) {
    val pagerState = rememberPagerState(initialPage = initialIndex.coerceIn(0, (images.size - 1).coerceAtLeast(0))) { images.size }
    // Per-page zoom state resets cleanly when swiping to another image (once back at 1x).
    val zoomStates = remember(images.size) { mutableMapOf<Int, ZoomState>() }
    val currentZoomState = zoomStates.getOrPut(pagerState.currentPage) { ZoomState() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = currentZoomState.scale <= 1.02f,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = images.getOrNull(page) ?: return@HorizontalPager
                val model: Any = if (item.startsWith("/")) File(item) else item
                val pageZoom = zoomStates.getOrPut(page) { ZoomState() }
                ZoomableImage(
                    model = model,
                    contentDescription = "Generated image",
                    zoomState = pageZoom,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 64.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .background(Color(0x99000000))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(ChatIcons.Close, contentDescription = "Close", tint = Color.White)
                }
                Spacer(Modifier.weight(1f))
                if (images.size > 1) {
                    Text("${pagerState.currentPage + 1} / ${images.size}", color = Color.White, fontSize = 14.sp)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Pinch to zoom · Double-tap to zoom in/out", color = Color(0xB3FFFFFF), fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xD9222222))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val current = images.getOrNull(pagerState.currentPage) ?: return@Column

                    IconButton(onClick = {
                        currentZoomState.zoomBy(1f / 1.5f)
                    }, modifier = Modifier.size(40.dp)) {
                        Text("−", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "${(currentZoomState.scale * 100).toInt()}%",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable {
                            currentZoomState.reset()
                        }.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = {
                        currentZoomState.zoomBy(1.5f)
                    }, modifier = Modifier.size(40.dp)) {
                        Text("+", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                    }

                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = { if (current.startsWith("/")) onSave(current) }) {
                        Icon(ChatIcons.Download, contentDescription = "Save to Gallery", tint = Color.White)
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { if (current.startsWith("/")) onShare(current) }) {
                        Icon(ChatIcons.Export, contentDescription = "Share", tint = Color.White)
                    }
                }
            }
        }
    }
}
