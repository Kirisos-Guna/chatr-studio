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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chatr.studio.data.ProxyNode
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import kotlinx.coroutines.launch

@Composable
fun ProxyPoolScreen(vm: MainViewModel, onBack: () -> Unit) {
    val palette = LocalChatPalette.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val settings by vm.settings.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val testing by vm.testingProxies.collectAsStateWithLifecycle()
    val autoReserve by vm.autoReserveSize.collectAsStateWithLifecycle()

    var inputText by remember { mutableStateOf("") }
    var showImportDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.toasts.collect { msg -> snackbar.showSnackbar(msg) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(ChatIcons.ChevronLeft, contentDescription = "Back", tint = palette.textPrimary, modifier = Modifier.size(26.dp))
            }
            Text("Proxy Pool & Rotation", color = palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Surface(
                    color = palette.cardBg,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Current route: ${status.activeProxyLabel}",
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text("Exit IP: ${status.publicIp ?: "Detecting…"}", color = palette.textSecondary, fontSize = 12.sp)
                        Text(
                            text = "Auto standby pool: $autoReserve fresh verified IPs ready right now (no setup needed).",
                            color = ChatGptGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Each install has its own ID and gets its own slice of proxy candidates plus its own quota ledger, so different users rarely use the same proxy IPs.",
                            color = palette.textMuted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Protect my direct IP (proxies first)", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text("Keeps your personal Wi-Fi/mobile IP quota untouched when sharing", color = palette.textMuted, fontSize = 11.sp)
                            }
                            androidx.compose.material3.Switch(
                                checked = settings.preferProxyFirst,
                                onCheckedChange = { v -> vm.updateSettings { it.copy(preferProxyFirst = v) } },
                                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = ChatGptGreen)
                            )
                        }
                        OutlinedButton(
                            onClick = { vm.setActiveProxy(null) },
                            modifier = Modifier.height(36.dp),
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, palette.border)
                        ) {
                            Text("Use direct connection (no proxy)", color = palette.textPrimary, fontSize = 12.sp)
                        }
                    }
                }
            }

            item {
                Surface(
                    color = palette.cardBg,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Add proxies", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            placeholder = {
                                Text(
                                    "host:port\nuser:pass@host:port\nhttp://user:pass@host:port\nsocks5://host:port\nhost:port:user:pass",
                                    fontSize = 12.sp
                                )
                            },
                            textStyle = TextStyle(fontSize = 13.sp, color = palette.textPrimary),
                            minLines = 3,
                            maxLines = 6,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = ChatGptGreen,
                                unfocusedBorderColor = palette.border,
                                cursorColor = ChatGptGreen,
                                focusedTextColor = palette.textPrimary,
                                unfocusedTextColor = palette.textPrimary
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    vm.addProxiesFromText(inputText) { added ->
                                        if (added > 0) inputText = ""
                                        scope.launch { snackbar.showSnackbar(if (added > 0) "Added $added proxies" else "No valid new proxies found") }
                                    }
                                },
                                modifier = Modifier.weight(1f).height(42.dp),
                                shape = RoundedCornerShape(21.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.sendBg, contentColor = palette.sendFg)
                            ) { Text("Add proxies", fontSize = 13.sp) }

                            OutlinedButton(
                                onClick = { showImportDialog = true },
                                modifier = Modifier.weight(1f).height(42.dp),
                                shape = RoundedCornerShape(21.dp),
                                border = BorderStroke(1.dp, palette.border)
                            ) { Text("Import from URL", fontSize = 13.sp, color = palette.textPrimary) }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { vm.testAllProxies() },
                                enabled = settings.proxies.isNotEmpty() && !testing,
                                modifier = Modifier.weight(1f).height(38.dp),
                                shape = RoundedCornerShape(19.dp),
                                border = BorderStroke(1.dp, palette.border)
                            ) {
                                if (testing) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (testing) "Testing…" else "Test all", fontSize = 12.sp, color = palette.textPrimary)
                            }
                            OutlinedButton(
                                onClick = { vm.rotateProxyManually() },
                                enabled = settings.proxies.isNotEmpty(),
                                modifier = Modifier.weight(1f).height(38.dp),
                                shape = RoundedCornerShape(19.dp),
                                border = BorderStroke(1.dp, palette.border)
                            ) { Text("Rotate now", fontSize = 12.sp, color = palette.textPrimary) }
                            if (settings.proxies.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { showClearConfirm = true },
                                    modifier = Modifier.height(38.dp),
                                    shape = RoundedCornerShape(19.dp),
                                    border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.5f))
                                ) { Text("Clear", fontSize = 12.sp, color = palette.danger) }
                            }
                        }
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Saved proxies (${settings.proxies.size})", color = palette.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }

            if (settings.proxies.isEmpty()) {
                item {
                    Text(
                        "No custom proxies saved — you don't need any. The app automatically finds and pre-verifies fresh public IPs in the background and switches to them silently when limits are reached.",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }

            items(items = settings.proxies, key = { it.id }) { p ->
                ProxyItemCard(
                    proxy = p,
                    isActive = p.id == status.activeProxyId,
                    onUse = { vm.setActiveProxy(p.id) },
                    onTest = { vm.testSingleProxy(p.id) },
                    onDelete = { vm.removeProxy(p.id) }
                )
            }
        }
    }

    SnackbarHost(
        hostState = snackbar,
        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
    )
    }

    if (showImportDialog) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            containerColor = palette.surface,
            title = { Text("Import proxy list from URL", color = palette.textPrimary) },
            text = {
                Column {
                    Text("URL should return plain text proxy lines (ip:port, etc.) or a JSON array.", color = palette.textSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        placeholder = { Text("https://example.com/proxies.txt", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = ChatGptGreen
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (url.isNotBlank()) {
                        vm.importProxiesFromUrl(url.trim())
                        showImportDialog = false
                    }
                }) { Text("Import", color = ChatGptGreen) }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("Cancel", color = palette.textSecondary) }
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = palette.surface,
            title = { Text("Clear all proxies?", color = palette.textPrimary) },
            text = { Text("Chat history is not affected. WebView will switch back to direct connection.", color = palette.textSecondary) },
            confirmButton = {
                TextButton(onClick = { vm.clearProxies(); showClearConfirm = false }) { Text("Clear", color = palette.danger) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel", color = palette.textSecondary) }
            }
        )
    }
}

private fun quotaSummary(detail: String): String = detail.take(40)

@Composable
private fun ProxyItemCard(
    proxy: ProxyNode,
    isActive: Boolean,
    onUse: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    val palette = LocalChatPalette.current
    Surface(
        color = if (isActive) ChatGptGreen.copy(alpha = 0.08f) else palette.cardBg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (isActive) ChatGptGreen.copy(alpha = 0.6f) else palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when (proxy.lastOk) {
                                true -> ChatGptGreen
                                false -> palette.danger
                                null -> palette.textMuted
                            }
                        )
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${proxy.type} · ${proxy.displayAddress}",
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isActive) {
                    Text("ACTIVE", color = ChatGptGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(4.dp))
            val sub = buildString {
                if (proxy.hasAuth) append("Auth: ${proxy.username} · ")
                when (proxy.lastOk) {
                    true -> append("Working · ${proxy.latencyMs} ms · Exit IP ${proxy.exitIp}")
                    false -> append("Connection failed in last test")
                    null -> append("Not tested yet")
                }
            }
            Text(sub, color = palette.textMuted, fontSize = 11.sp)

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = if (isActive) palette.surface else palette.sendBg,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.clickable(enabled = !isActive) { onUse() }
                ) {
                    Text(
                        text = if (isActive) "In use" else "Use for WebView",
                        color = if (isActive) palette.textMuted else palette.sendFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Text(
                    text = "Test",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { onTest() }.padding(horizontal = 8.dp, vertical = 6.dp)
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(ChatIcons.Trash, contentDescription = "Delete proxy", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}
