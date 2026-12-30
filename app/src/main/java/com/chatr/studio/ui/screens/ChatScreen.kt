@file:OptIn(ExperimentalMaterial3Api::class)

package com.chatr.studio.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.chatr.studio.R
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.ChatThread
import com.chatr.studio.data.EnginePhase
import com.chatr.studio.data.MessageAttachment
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.UploadSpec
import com.chatr.studio.engine.DuckProtocol
import com.chatr.studio.data.PromptMemory
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar

private sealed class DrawerItem {
    data class Header(val title: String) : DrawerItem()
    data class Thread(val thread: ChatThread) : DrawerItem()
}

@Composable
fun ChatScreen(
    vm: MainViewModel,
    onOpenProxies: () -> Unit,
    onOpenLiveWebView: () -> Unit
) {
    val palette = LocalChatPalette.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }

    val threads by vm.threads.collectAsStateWithLifecycle()
    val activeThreadId by vm.activeThreadId.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val allMessages by vm.allMessages.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val quota by vm.quota.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()

    var composerText by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var searchVisible by remember { mutableStateOf(false) }

    var showQuotaSheet by remember { mutableStateOf(false) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showDuckToolsSheet by remember { mutableStateOf(false) }
    var detailsMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var renameThread by remember { mutableStateOf<ChatThread?>(null) }
    var viewerState by remember { mutableStateOf<Triple<List<String>, Int, Boolean>?>(null) }

    val draftImages by vm.draftImages.collectAsStateWithLifecycle()
    val draftImageError by vm.draftImageError.collectAsStateWithLifecycle()
    val preparingImages by vm.preparingImages.collectAsStateWithLifecycle()
    val draftAttachments by vm.draftAttachments.collectAsStateWithLifecycle()
    val attachmentError by vm.attachmentError.collectAsStateWithLifecycle()
    val preparingAttachments by vm.preparingAttachments.collectAsStateWithLifecycle()

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(UploadSpec.MAX_REFERENCES)
    ) { uris ->
        if (uris.isNotEmpty()) vm.addImagesFromUris(uris)
    }

    // Duck.ai attachments: SAF picker for PDF documents + images (the media types the Free tier accepts).
    val duckFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) vm.addDuckAttachments(uris)
    }

    LaunchedEffect(Unit) {
        vm.toasts.collect { msg ->
            scope.launch {
                snackbarHostState.showSnackbar(message = msg, withDismissAction = false, duration = SnackbarDuration.Short)
            }
        }
    }

    var showUpdateSheet by remember { mutableStateOf(false) }
    val updateState by vm.updateState.collectAsStateWithLifecycle()
    val contextForUpdater = androidx.compose.ui.platform.LocalContext.current
    val duckSelected = ModelCatalog.isDuck(settings.model)

    LaunchedEffect(Unit) {
        vm.checkUpdatesSilently()
    }

    val activeAssistantForStop = messages.lastOrNull { it.role == "assistant" && it.isActive }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = palette.sidebarBg,
                drawerContentColor = palette.textPrimary,
                modifier = Modifier.width(304.dp)
            ) {
                DrawerContent(
                    vm = vm,
                    threads = threads,
                    allMessages = allMessages,
                    activeThreadId = activeThreadId,
                    searchVisible = searchVisible,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    onToggleSearch = { searchVisible = !searchVisible; if (!searchVisible) searchQuery = "" },
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    onRenameThread = { renameThread = it },
                    onOpenQuotaSheet = {
                        scope.launch { drawerState.close() }
                        showQuotaSheet = true
                    },
                    onOpenProxies = {
                        scope.launch { drawerState.close() }
                        onOpenProxies()
                    },
                    onOpenLiveWebView = {
                        scope.launch { drawerState.close() }
                        onOpenLiveWebView()
                    },
                    onOpenUpdateSheet = {
                        scope.launch { drawerState.close() }
                        vm.checkUpdatesManually()
                        showUpdateSheet = true
                    }
                )
            }
        }
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = palette.bg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.bg)
                        .statusBarsPadding()
                        .height(58.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(ChatIcons.Sidebar, contentDescription = "Open sidebar", tint = palette.textPrimary, modifier = Modifier.size(23.dp))
                    }

                    Spacer(Modifier.width(2.dp))

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showModelSheet = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = shortModelLabel(settings.model),
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(ChatIcons.ChevronDown, contentDescription = "Choose model", tint = palette.textSecondary, modifier = Modifier.size(16.dp))
                    }

                    // Quota pill
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.composerBg)
                            .clickable { showQuotaSheet = true }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(ChatGptGreen)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (duckSelected) "Duck live" else when (val r = quota.remaining) {
                                null -> "Ready"
                                0 -> "Auto"
                                else -> "$r left"
                            },
                            fontSize = 12.sp,
                            color = palette.textPrimary,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(Modifier.width(2.dp))

                    IconButton(onClick = onOpenLiveWebView) {
                        Icon(ChatIcons.Globe, contentDescription = "Open WebView", tint = palette.textPrimary, modifier = Modifier.size(21.dp))
                    }
                    IconButton(onClick = { vm.newChat() }) {
                        Icon(ChatIcons.ComposeSquare, contentDescription = "New chat", tint = palette.textPrimary, modifier = Modifier.size(21.dp))
                    }
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.bg)
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 12.dp)
                        .padding(top = 4.dp, bottom = 6.dp)
                ) {
                    // Non-intrusive update banner (only when a newer release is found or downloading).
                    if (updateState is com.chatr.studio.update.UpdateState.Available ||
                        updateState is com.chatr.studio.update.UpdateState.Downloading ||
                        updateState is com.chatr.studio.update.UpdateState.ReadyToInstall
                    ) {
                        UpdateBanner(
                            state = updateState,
                            onOpenDialog = { showUpdateSheet = true },
                            onDismiss = { vm.dismissUpdateBanner() }
                        )
                    }

                    // Background session/limit handling is invisible — composer stays clean and still.
                    Surface(
                        color = palette.composerBg,
                        shape = RoundedCornerShape(26.dp),
                        border = BorderStroke(1.dp, palette.border),
                        shadowElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                            // Attached reference image previews (instant local thumbnails before sending)
                            if (draftImages.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.padding(bottom = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    draftImages.forEach { item ->
                                        Box(
                                            modifier = Modifier
                                                .size(78.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                        ) {
                                            AsyncImage(
                                                model = File(item.localPath),
                                                contentDescription = "Attached reference",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(3.dp)
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xCC000000))
                                                    .clickable { vm.removeDraftImage(item.id) },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(ChatIcons.Close, contentDescription = "Remove attached image", tint = Color.White, modifier = Modifier.size(13.dp))
                                            }
                                        }
                                    }
                                }
                            }

                            if (duckSelected && draftAttachments.isNotEmpty()) {
                                DuckAttachmentPreviewRow(
                                    attachments = draftAttachments,
                                    onRemove = { id -> vm.removeDraftAttachment(id) }
                                )
                            }

                            if (preparingImages) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Preparing image…", color = palette.textSecondary, fontSize = 11.5.sp)
                                }
                            }

                            if (duckSelected && preparingAttachments) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Preparing attachment…", color = palette.textSecondary, fontSize = 11.5.sp)
                                }
                            }

                            if (!draftImageError.isNullOrBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp)
                                ) {
                                    Text(
                                        text = draftImageError ?: "",
                                        color = palette.danger,
                                        fontSize = 11.5.sp,
                                        lineHeight = 15.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        ChatIcons.Close,
                                        contentDescription = "Dismiss image message",
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(15.dp).clickable { vm.clearDraftImageError() }
                                    )
                                }
                            }

                            if (duckSelected && !attachmentError.isNullOrBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp)
                                ) {
                                    Text(
                                        text = attachmentError ?: "",
                                        color = palette.danger,
                                        fontSize = 11.5.sp,
                                        lineHeight = 15.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        ChatIcons.Close,
                                        contentDescription = "Dismiss attachment message",
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(15.dp).clickable { vm.clearAttachmentError() }
                                    )
                                }
                            }

                            // Chip row
                            Row(
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(bottom = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (duckSelected) {
                                    ComposerChip(
                                        label = shortModelLabel(settings.model),
                                        active = false,
                                        onClick = { showModelSheet = true }
                                    )
                                    ComposerChip(
                                        label = if (draftAttachments.isEmpty()) "Add files" else "Files (${draftAttachments.size})",
                                        active = draftAttachments.isNotEmpty(),
                                        icon = true,
                                        onClick = {
                                            duckFilePicker.launch(arrayOf("application/pdf", "image/*"))
                                        }
                                    )
                                    ComposerChip(
                                        label = if (settings.duckReasoning) "Reasoning" else "Fast",
                                        active = settings.duckReasoning,
                                        icon = true,
                                        onClick = {
                                            if (DuckProtocol.supportsReasoningToggle(settings.model)) {
                                                vm.updateSettings { it.copy(duckReasoning = !it.duckReasoning) }
                                            } else {
                                                scope.launch {
                                                    snackbarHostState.showSnackbar("${ModelCatalog.titleFor(settings.model)} has no Reasoning mode — always fast")
                                                }
                                            }
                                        }
                                    )
                                    val duckCustomActive = settings.duckCustomTone != "Default" ||
                                        settings.duckCustomLength != "Default" ||
                                        settings.duckCustomInstructions.isNotBlank()
                                    val duckToolsActive = (if (settings.duckWebSearch) 1 else 0) +
                                        (if (settings.duckCreateImage) 1 else 0) +
                                        (if (duckCustomActive) 1 else 0)
                                    ComposerChip(
                                        label = if (duckToolsActive > 0) "Tools ($duckToolsActive)" else "Tools",
                                        active = duckToolsActive > 0,
                                        icon = true,
                                        onClick = { showDuckToolsSheet = true }
                                    )
                                    ComposerChip(
                                        label = "Auto limit recovery",
                                        active = true,
                                        icon = true,
                                        onClick = {
                                            scope.launch {
                                                snackbarHostState.showSnackbar("Duck.ai limit reached → fresh route switches silently, reply resumes")
                                            }
                                        }
                                    )
                                } else {
                                    if (draftImages.isNotEmpty()) {
                                        ComposerChip(
                                            label = "Edit image (${draftImages.size})",
                                            active = true,
                                            onClick = { showOptionsSheet = true }
                                        )
                                    } else {
                                        val lastCompletedImg = messages.lastOrNull {
                                            it.role == "assistant" && it.status == com.chatr.studio.data.MsgStatus.COMPLETED && it.localPaths.isNotEmpty()
                                        }?.localPaths?.firstOrNull()
                                        val autoEditArmed = settings.memoryEnabled &&
                                            lastCompletedImg != null &&
                                            PromptMemory.isFollowUpEdit(composerText)
                                        if (autoEditArmed) {
                                            ComposerChip(
                                                label = "Edit last image",
                                                active = true,
                                                icon = true,
                                                onClick = {
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("Will edit your latest image for consistency (turn Memory off for a new scene)")
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    ComposerChip(
                                        label = settings.aspectRatio,
                                        active = false,
                                        onClick = { showOptionsSheet = true }
                                    )
                                    ComposerChip(
                                        label = shortModelLabel(settings.model),
                                        active = false,
                                        onClick = { showModelSheet = true }
                                    )
                                    ComposerChip(
                                        label = if (settings.memoryEnabled) "Memory on" else "Memory off",
                                        icon = true,
                                        active = settings.memoryEnabled,
                                        onClick = { vm.updateSettings { it.copy(memoryEnabled = !it.memoryEnabled) } }
                                    )
                                    ComposerChip(
                                        label = if (settings.autoOptimize) "Enhance" else "Raw prompt",
                                        active = settings.autoOptimize,
                                        onClick = { vm.updateSettings { it.copy(autoOptimize = !it.autoOptimize) } }
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.Bottom) {
                                IconButton(
                                    onClick = {
                                        if (duckSelected) {
                                            duckFilePicker.launch(arrayOf("application/pdf", "image/*"))
                                        } else {
                                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                        }
                                    },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        ChatIcons.Plus,
                                        contentDescription = if (duckSelected) "Attach PDF document or image" else "Upload reference images",
                                        tint = palette.textPrimary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(Modifier.width(4.dp))

                                TextField(
                                    value = composerText,
                                    onValueChange = { composerText = it },
                                    placeholder = {
                                        Text(if (duckSelected) "Message Duck.ai…" else "Describe an image…", fontSize = 15.sp)
                                    },
                                    maxLines = 6,
                                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, color = palette.textPrimary),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = Color.Transparent,
                                        unfocusedContainerColor = Color.Transparent,
                                        disabledContainerColor = Color.Transparent,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        cursorColor = ChatGptGreen,
                                        focusedPlaceholderColor = palette.textMuted,
                                        unfocusedPlaceholderColor = palette.textMuted
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp)
                                )

                                Spacer(Modifier.width(6.dp))

                                if (composerText.isNotBlank() || (duckSelected && draftAttachments.isNotEmpty())) {
                                    Box(
                                        modifier = Modifier
                                            .padding(bottom = 4.dp)
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(palette.sendBg)
                                            .clickable {
                                                val text = composerText.trim()
                                                composerText = ""
                                                vm.sendPrompt(text)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(ChatIcons.ArrowUp, contentDescription = "Send", tint = palette.sendFg, modifier = Modifier.size(20.dp))
                                    }
                                } else if (activeAssistantForStop != null) {
                                    Box(
                                        modifier = Modifier
                                            .padding(bottom = 4.dp)
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(palette.sendBg)
                                            .clickable { vm.cancelMessage(activeAssistantForStop.id) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(ChatIcons.Stop, contentDescription = "Stop generating", tint = palette.sendFg, modifier = Modifier.size(15.dp))
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .padding(bottom = 4.dp)
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(palette.composerBg)
                                            .background(palette.textMuted.copy(alpha = 0.28f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(ChatIcons.ArrowUp, contentDescription = "Send disabled", tint = palette.textSecondary, modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = if (duckSelected) "Duck.ai private chat · automatic limit recovery · context kept"
                        else "Seamless generation · Smart Memory ${if (settings.memoryEnabled) "on" else "off"}",
                        color = palette.textMuted,
                        fontSize = 10.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showQuotaSheet = true }
                            .padding(top = 5.dp)
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (messages.isEmpty()) {
                    EmptyChatState(
                        duck = duckSelected,
                        onPickPrompt = { composerText = it }
                    )
                } else {
                    val listState = rememberLazyListState()
                    LaunchedEffect(messages.size, messages.lastOrNull()?.status) {
                        if (messages.isNotEmpty()) {
                            listState.animateScrollToItem(messages.lastIndex)
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        items(items = messages, key = { it.id }) { msg ->
                            if (msg.role == "user") {
                                UserBubble(
                                    message = msg,
                                    onOpenViewer = { imgs, idx -> viewerState = Triple(imgs, idx, true) }
                                )
                            } else {
                                AssistantMessage(
                                    message = msg,
                                    onCancel = { vm.cancelMessage(msg.id) },
                                    onRetry = { verbatim -> vm.retryMessage(msg.id, verbatim) },
                                    onUsePrompt = { p -> composerText = p },
                                    onSaveImage = { path ->
                                        scope.launch {
                                            val ok = vm.saveImageToGallery(path)
                                            snackbarHostState.showSnackbar(if (ok) "Saved to Pictures/ChatrStudio" else "Could not save image")
                                        }
                                    },
                                    onShareImage = { path -> vm.shareImage(path) },
                                    onOpenViewer = { imgs, idx -> viewerState = Triple(imgs, idx, true) },
                                    onOpenDetails = { detailsMessage = it },
                                    onAttachAsReference = { paths ->
                                        vm.attachLocalImagesAsReference(paths)
                                        scope.launch {
                                            snackbarHostState.showSnackbar("Reference attached — describe your edit")
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQuotaSheet) {
        QuotaSessionSheet(
            vm = vm,
            onDismiss = { showQuotaSheet = false },
            onOpenProxies = onOpenProxies,
            onOpenLiveWebView = onOpenLiveWebView
        )
    }

    if (showOptionsSheet) {
        GenerationOptionsSheet(
            settings = settings,
            onDismiss = { showOptionsSheet = false },
            onUpdate = { transform -> vm.updateSettings(transform) },
            onUploadPhotos = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        )
    }

    if (showModelSheet) {
        ModelPickerSheet(
            settings = settings,
            onDismiss = { showModelSheet = false },
            onUpdate = { transform -> vm.updateSettings(transform) }
        )
    }

    if (showDuckToolsSheet) {
        DuckToolsSheet(
            settings = settings,
            onDismiss = { showDuckToolsSheet = false },
            onUpdate = { transform -> vm.updateSettings(transform) }
        )
    }

    detailsMessage?.let { m ->
        MessageDetailsSheet(
            message = m,
            onDismiss = { detailsMessage = null },
            onUsePrompt = { composerText = it },
            onRetry = { vm.retryMessage(m.id, verbatim = false) },
            onSaveAllImages = { paths ->
                scope.launch {
                    var saved = 0
                    paths.forEach { p -> if (vm.saveImageToGallery(p)) saved++ }
                    snackbarHostState.showSnackbar("Saved $saved image(s) to Gallery")
                }
            }
        )
    }

    renameThread?.let { t ->
        RenameThreadDialog(
            initialTitle = t.title,
            onDismiss = { renameThread = null },
            onConfirm = { newTitle -> vm.renameThread(t.id, newTitle) }
        )
    }

    if (showUpdateSheet) {
        UpdateSheet(
            state = updateState,
            currentVersion = com.chatr.studio.BuildConfig.VERSION_NAME,
            canInstallDirectly = { vm.canInstallDirectly() },
            onDismiss = {
                showUpdateSheet = false
                vm.dismissUpdateBanner()
            },
            onCheckAgain = { vm.checkUpdatesManually() },
            onDownload = { info -> vm.startUpdateDownload(info) },
            onInstall = { path -> vm.launchApkInstall(path) },
            onOpenPermissionSettings = {
                vm.unknownSourcesIntent()?.let { intent ->
                    try { contextForUpdater.startActivity(intent) } catch (_: Exception) {}
                }
            }
        )
    }

    viewerState?.let { v ->
        ImageViewerDialog(
            images = v.first,
            initialIndex = v.second,
            onDismiss = { viewerState = null },
            onSave = { path ->
                scope.launch {
                    val ok = vm.saveImageToGallery(path)
                    snackbarHostState.showSnackbar(if (ok) "Saved to Gallery" else "Could not save image")
                }
            },
            onShare = { path -> vm.shareImage(path) }
        )
    }
}

@Composable
private fun DuckAttachmentPreviewRow(attachments: List<MessageAttachment>, onRemove: (String) -> Unit) {
    val palette = LocalChatPalette.current
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        attachments.forEach { att ->
            if (att.isImage) {
                Box(
                    modifier = Modifier
                        .size(78.dp)
                        .clip(RoundedCornerShape(12.dp))
                ) {
                    AsyncImage(
                        model = File(att.localPath),
                        contentDescription = "Attached image ${att.name}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC000000))
                            .clickable { onRemove(att.id) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(ChatIcons.Close, contentDescription = "Remove attached image", tint = Color.White, modifier = Modifier.size(13.dp))
                    }
                }
            } else {
                Surface(
                    color = palette.composerBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .height(78.dp)
                            .padding(horizontal = 10.dp)
                    ) {
                        Icon(ChatIcons.Doc, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.width(136.dp)) {
                            Text(
                                text = att.name,
                                color = palette.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "${formatAttachmentSize(att.sizeBytes)} · PDF",
                                color = palette.textMuted,
                                fontSize = 10.5.sp
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(palette.surface)
                                .clickable { onRemove(att.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(ChatIcons.Close, contentDescription = "Remove attached document", tint = palette.textSecondary, modifier = Modifier.size(13.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun formatAttachmentSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun ComposerChip(label: String, active: Boolean, onClick: () -> Unit, icon: Boolean = false) {
    val palette = LocalChatPalette.current
    Surface(
        color = if (active) ChatGptGreen.copy(alpha = 0.13f) else Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (active) ChatGptGreen.copy(alpha = 0.5f) else palette.border),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
        ) {
            if (icon) {
                Icon(ChatIcons.Sparkles, contentDescription = null, tint = if (active) ChatGptGreen else palette.textSecondary, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(label, fontSize = 11.5.sp, color = if (active) palette.textPrimary else palette.textSecondary)
        }
    }
}

@Composable
private fun EmptyChatState(duck: Boolean, onPickPrompt: (String) -> Unit) {
    val palette = LocalChatPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(
            painter = painterResource(R.drawable.ic_chat_logo),
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = Color.Unspecified
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = if (duck) "What's on your mind?" else "What should we create?",
            color = palette.textPrimary,
            fontSize = 25.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (duck) "Duck.ai private chat · GPT-6, Claude, Mistral · limits rotate silently"
            else "ChatGPT-style interface · Qwen Uncensored backend on Chatr · Automatic quota refresh",
            color = palette.textMuted,
            fontSize = 12.5.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        Spacer(Modifier.height(28.dp))

        val suggestions = if (duck) listOf(
            Triple("Explain", "Why is the sky blue?", "Explain in simple terms why the sky is blue."),
            Triple("Write code", "Kotlin Flow example", "Write a short Kotlin example of a Flow that emits a value every second."),
            Triple("Brainstorm", "Coffee shop names", "Brainstorm 10 creative names for a small coffee shop."),
            Triple("Summary", "How HTTPS works", "Explain how HTTPS works in one short paragraph.")
        ) else listOf(
            Triple("Cinematic portrait", "Neon-lit Tokyo alley at night, 35mm film", "Cinematic portrait of a mysterious traveler in a neon-lit Tokyo alley at night, rain reflections, 35mm film photography, shallow depth of field"),
            Triple("Fantasy world", "Floating islands above clouds at golden hour", "Epic fantasy landscape of floating islands with waterfalls above a sea of clouds at golden hour, ultra detailed matte painting"),
            Triple("Anime illustration", "Cozy rainy evening cafe in Kyoto", "Beautiful anime illustration of a cozy Kyoto street cafe in light rain at dusk, warm lantern glow, detailed background art"),
            Triple("Product shot", "Matte black headphones, studio rim light", "Minimal luxury product photography of matte black wireless headphones on a stone pedestal, soft studio rim lighting, ultra sharp")
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            suggestions.chunked(2).forEach { pairRow ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    pairRow.forEach { (title, subtitle, fullPrompt) ->
                        Surface(
                            color = palette.bg,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier
                                .weight(1f)
                                .height(92.dp)
                                .clickable { onPickPrompt(fullPrompt) }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Text(subtitle, color = palette.textSecondary, fontSize = 11.5.sp, maxLines = 3, lineHeight = 15.sp)
                            }
                        }
                    }
                    repeat(2 - pairRow.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (duck) "Suggestions load into the prompt box — Duck.ai quota is managed automatically."
            else "Suggestions load into the prompt box — a free credit is only used when you press ↑.",
            color = palette.textMuted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun DrawerContent(
    vm: MainViewModel,
    threads: List<ChatThread>,
    allMessages: List<ChatMessage>,
    activeThreadId: String?,
    searchVisible: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onCloseDrawer: () -> Unit,
    onRenameThread: (ChatThread) -> Unit,
    onOpenQuotaSheet: () -> Unit,
    onOpenProxies: () -> Unit,
    onOpenLiveWebView: () -> Unit,
    onOpenUpdateSheet: () -> Unit
) {
    val palette = LocalChatPalette.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val quota by vm.quota.collectAsStateWithLifecycle()
    var menuThreadId by remember { mutableStateOf<String?>(null) }

    val filtered = remember(threads, searchQuery, allMessages) {
        if (searchQuery.isBlank()) threads
        else threads.filter { t ->
            t.title.contains(searchQuery, ignoreCase = true) ||
                allMessages.any { m -> m.threadId == t.id && m.text.contains(searchQuery, ignoreCase = true) }
        }
    }

    val drawerItems = remember(filtered) { buildDrawerItems(filtered) }

    Column(modifier = Modifier.fillMaxHeight().statusBarsPadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)
        ) {
            Icon(painter = painterResource(R.drawable.ic_chat_logo), contentDescription = null, modifier = Modifier.size(24.dp), tint = Color.Unspecified)
            Spacer(Modifier.width(10.dp))
            Text("Chatr Studio", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
        }

        // Menu rows
        DrawerMenuRow(icon = { Icon(ChatIcons.ComposeSquare, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp)) }, label = "New chat") {
            onCloseDrawer()
            vm.newChat()
        }
        DrawerMenuRow(icon = { Icon(if (searchVisible) ChatIcons.Close else ChatIcons.Search, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp)) }, label = if (searchVisible) "Close search" else "Search chats") {
            onToggleSearch()
        }

        if (searchVisible) {
            OutlinedSearchBox(searchQuery, onSearchQueryChange)
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp, modifier = Modifier.padding(vertical = 6.dp))

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            if (drawerItems.isEmpty()) {
                item {
                    Text("No saved chats yet", color = palette.textMuted, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }
            items(items = drawerItems, key = { it::class.simpleName + "_" + (if (it is DrawerItem.Header) it.title else (it as DrawerItem.Thread).thread.id) }) { item ->
                when (item) {
                    is DrawerItem.Header -> Text(
                        text = item.title,
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp)
                    )
                    is DrawerItem.Thread -> {
                        val t = item.thread
                        val selected = t.id == activeThreadId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) palette.surface else Color.Transparent)
                                .clickable {
                                    vm.selectThread(t.id)
                                    onCloseDrawer()
                                }
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = t.title,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(vertical = 6.dp)
                            )
                            Box {
                                IconButton(onClick = { menuThreadId = t.id }, modifier = Modifier.size(30.dp)) {
                                    Icon(ChatIcons.MoreVertical, contentDescription = "Chat options", tint = palette.textSecondary, modifier = Modifier.size(16.dp))
                                }
                                DropdownMenu(
                                    expanded = menuThreadId == t.id,
                                    onDismissRequest = { menuThreadId = null },
                                    containerColor = palette.surface
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Rename", color = palette.textPrimary) },
                                        onClick = {
                                            menuThreadId = null
                                            onRenameThread(t)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = palette.danger) },
                                        onClick = {
                                            menuThreadId = null
                                            vm.deleteThread(t.id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        DrawerMenuRow(
            icon = { Icon(ChatIcons.Globe, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp)) },
            label = "Proxy Pool & Rotation",
            trailing = {
                Text(
                    text = if (settings.proxies.isEmpty()) "Empty" else "${settings.proxies.size}",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        ) {
            onOpenProxies()
        }

        DrawerMenuRow(
            icon = { Icon(ChatIcons.Layers, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp)) },
            label = "Open Live WebView (site view)"
        ) {
            onOpenLiveWebView()
        }

        DrawerMenuRow(
            icon = { Icon(ChatIcons.Refresh, null, tint = palette.textPrimary, modifier = Modifier.size(20.dp)) },
            label = "Check for updates",
            trailing = {
                Text(
                    text = "v${com.chatr.studio.BuildConfig.VERSION_NAME}",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        ) {
            onOpenUpdateSheet()
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Smart Prompt Memory", fontSize = 13.5.sp, color = palette.textPrimary)
            }
            Switch(
                checked = settings.memoryEnabled,
                onCheckedChange = { v -> vm.updateSettings { it.copy(memoryEnabled = v) } },
                modifier = Modifier.padding(0.dp),
                colors = SwitchDefaults.colors(checkedTrackColor = ChatGptGreen)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Auto-refresh on IP change", fontSize = 13.5.sp, color = palette.textPrimary)
            }
            Switch(
                checked = settings.autoDetectIp,
                onCheckedChange = { v -> vm.updateSettings { it.copy(autoDetectIp = v) } },
                colors = SwitchDefaults.colors(checkedTrackColor = ChatGptGreen)
            )
        }

        // Theme selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.bg)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            listOf("dark" to "Black", "light" to "Light", "system" to "Auto").forEach { (key, label) ->
                val sel = settings.themeMode == key
                Text(
                    text = label,
                    color = if (sel) palette.textPrimary else palette.textMuted,
                    fontSize = 12.sp,
                    fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) palette.surface else Color.Transparent)
                        .clickable { vm.updateSettings { it.copy(themeMode = key) } }
                        .padding(vertical = 7.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenQuotaSheet() }
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (status.webViewReady) ChatGptGreen else palette.warning)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (status.webViewReady) "Backend live · Seamless auto-refresh" else "Backend connecting…",
                fontSize = 12.sp,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
private fun OutlinedSearchBox(query: String, onQueryChange: (String) -> Unit) {
    val palette = LocalChatPalette.current
    Surface(
        color = palette.bg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        TextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("Search chats…", fontSize = 13.sp) },
            singleLine = true,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedTextColor = palette.textPrimary,
                unfocusedTextColor = palette.textPrimary,
                cursorColor = ChatGptGreen
            ),
            modifier = Modifier.fillMaxWidth().height(46.dp)
        )
    }
}

@Composable
private fun DrawerMenuRow(
    icon: @Composable () -> Unit,
    label: String,
    trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val palette = LocalChatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Text(label, color = palette.textPrimary, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
        if (trailing != null) trailing()
    }
}

private fun buildDrawerItems(threads: List<ChatThread>): List<DrawerItem> {
    val out = mutableListOf<DrawerItem>()
    val cal = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val todayStart = cal.timeInMillis
    val yesterdayStart = todayStart - 86_400_000L
    val weekStart = todayStart - 7 * 86_400_000L

    var lastGroup = ""
    for (t in threads) {
        val group = when {
            t.updatedAt >= todayStart -> "Today"
            t.updatedAt >= yesterdayStart -> "Yesterday"
            t.updatedAt >= weekStart -> "Previous 7 days"
            else -> "Older"
        }
        if (group != lastGroup) {
            out.add(DrawerItem.Header(group))
            lastGroup = group
        }
        out.add(DrawerItem.Thread(t))
    }
    return out
}

private fun shortModelLabel(model: String): String = when (model) {
    "qwen_2.1_nsfw" -> "Qwen Uncensored"
    "chatrxl" -> "ChatrXL Uncensored"
    else -> ModelCatalog.titleFor(model)
}
