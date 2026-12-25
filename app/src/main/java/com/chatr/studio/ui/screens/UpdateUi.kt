@file:OptIn(ExperimentalMaterial3Api::class)

package com.chatr.studio.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import com.chatr.studio.update.UpdateInfo
import com.chatr.studio.update.UpdateState

@Composable
fun UpdateBanner(
    state: UpdateState,
    onOpenDialog: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalChatPalette.current
    Surface(
        color = ChatGptGreen.copy(alpha = 0.10f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ChatGptGreen.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clickable { onOpenDialog() }
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(ChatIcons.Bolt, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    val title = when (state) {
                        is UpdateState.Available -> "Update available · v${state.info.latestVersion}"
                        is UpdateState.Downloading -> "Downloading update · ${(state.progress * 100).toInt()}%"
                        is UpdateState.ReadyToInstall -> "Update ready to install"
                        else -> ""
                    }
                    Text(title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = when (state) {
                            is UpdateState.Available -> "Tap to view notes and download"
                            is UpdateState.Downloading -> "Keep using the app — downloading in background"
                            is UpdateState.ReadyToInstall -> "Tap to install"
                            else -> ""
                        },
                        color = palette.textSecondary,
                        fontSize = 11.sp
                    )
                }
                if (state is UpdateState.Available) {
                    Icon(
                        ChatIcons.Close,
                        contentDescription = "Dismiss update banner",
                        tint = palette.textMuted,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable { onDismiss() }
                    )
                } else if (state is UpdateState.Downloading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                }
            }
            if (state is UpdateState.Downloading) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp)),
                    color = ChatGptGreen,
                    trackColor = palette.surface
                )
            }
        }
    }
}

@Composable
fun UpdateSheet(
    state: UpdateState,
    currentVersion: String,
    canInstallDirectly: () -> Boolean,
    onDismiss: () -> Unit,
    onCheckAgain: () -> Unit,
    onDownload: (UpdateInfo) -> Unit,
    onInstall: (String) -> Unit,
    onOpenPermissionSettings: () -> Unit
) {
    val palette = LocalChatPalette.current

    // Auto-launch Android installer once a download finishes if permission is already granted.
    var autoLaunchedPath by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state) {
        if (state is UpdateState.ReadyToInstall && autoLaunchedPath != state.filePath && canInstallDirectly()) {
            autoLaunchedPath = state.filePath
            onInstall(state.filePath)
        }
    }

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
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(ChatIcons.Bolt, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("App update", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            }
            Spacer(Modifier.height(6.dp))
            Text("Current version: v$currentVersion", color = palette.textMuted, fontSize = 13.sp)
            Spacer(Modifier.height(18.dp))

            when (state) {
                is UpdateState.Checking -> {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 20.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = ChatGptGreen)
                        Spacer(Modifier.width(12.dp))
                        Text("Checking for latest release…", color = palette.textSecondary, fontSize = 14.sp)
                    }
                }

                is UpdateState.UpToDate -> {
                    Surface(
                        color = palette.cardBg,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(ChatIcons.Check, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("You're on the latest version", color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            }
                            Spacer(Modifier.height(6.dp))
                            Text("v${state.currentVersion} is the newest release available.", color = palette.textSecondary, fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = onCheckAgain,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, palette.border)
                    ) { Text("Check again", color = palette.textPrimary) }
                }

                is UpdateState.Available -> {
                    UpdateInfoContent(info = state.info)
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = { onDownload(state.info) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                    ) { Text("Download & install v${state.info.latestVersion}") }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, palette.border)
                    ) { Text("Later", color = palette.textSecondary) }
                }

                is UpdateState.Downloading -> {
                    Text("Downloading v${state.info.latestVersion}", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)),
                        color = ChatGptGreen,
                        trackColor = palette.surface
                    )
                    Spacer(Modifier.height(8.dp))
                    val mbDone = state.downloadedBytes / (1024.0 * 1024.0)
                    val mbTotal = if (state.totalBytes > 0) state.totalBytes / (1024.0 * 1024.0) else 0.0
                    Text(
                        text = "${"%.1f".format(mbDone)} MB" + (if (mbTotal > 0) " / ${"%.1f".format(mbTotal)} MB (${(state.progress * 100).toInt()}%)" else ""),
                        color = palette.textSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("Verified with SHA-256 checksum and package signature before installing. You can close this sheet — download continues in background.", color = palette.textMuted, fontSize = 12.sp)
                }

                is UpdateState.ReadyToInstall -> {
                    Surface(
                        color = palette.cardBg,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("v${state.info.latestVersion} downloaded & verified", color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(6.dp))
                            Text("SHA-256 and package identity verified. Tap install to update without losing chats or images.", color = palette.textSecondary, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (canInstallDirectly()) {
                        Button(
                            onClick = { onInstall(state.filePath) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                        ) { Text("Install update now") }
                    } else {
                        Text("Allow 'Install unknown apps' permission for Chatr Studio in Android settings, then tap Install.", color = palette.textSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onOpenPermissionSettings,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(1.dp, palette.border)
                        ) { Text("Open install permission settings", color = palette.textPrimary) }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { onInstall(state.filePath) },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                        ) { Text("Install now") }
                    }
                }

                is UpdateState.Error -> {
                    Surface(
                        color = palette.cardBg,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(state.message, color = palette.danger, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            if (state.info != null) onDownload(state.info) else onCheckAgain()
                        },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(23.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                    ) { Text("Retry") }
                }

                is UpdateState.Idle -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                        Spacer(Modifier.width(10.dp))
                        Text("Preparing…", color = palette.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateInfoContent(info: UpdateInfo) {
    val palette = LocalChatPalette.current
    Surface(
        color = palette.cardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("v${info.latestVersion}", color = ChatGptGreen, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                if (info.sizeBytes > 0) {
                    Text("${"%.1f".format(info.sizeBytes / (1024.0 * 1024.0))} MB", color = palette.textMuted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(info.notes, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp, maxLines = 12)
        }
    }
}
