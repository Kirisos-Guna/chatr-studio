package com.chatr.studio.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.chatr.studio.R
import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.ModelCatalog
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.ui.icons.ChatIcons
import com.chatr.studio.ui.theme.ChatGptGreen
import com.chatr.studio.ui.theme.LocalChatPalette
import java.io.File

@Composable
fun UserBubble(
    message: ChatMessage,
    onOpenViewer: (List<String>, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val palette = LocalChatPalette.current
    val context = LocalContext.current

    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(horizontalAlignment = Alignment.End) {
            if (message.attachments.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 6.dp)
                ) {
                    message.attachments.forEach { att ->
                        if (att.isImage) {
                            Surface(
                                color = palette.cardBg,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, palette.border)
                            ) {
                                AsyncImage(
                                    model = File(att.localPath),
                                    contentDescription = "Attached image ${att.name}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(88.dp)
                                )
                            }
                        } else {
                            Surface(
                                color = palette.cardBg,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, palette.border)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Icon(ChatIcons.Doc, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = att.name,
                                        color = palette.textPrimary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 170.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (message.refImages.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 6.dp)
                ) {
                    message.refImages.forEachIndexed { idx, path ->
                        Surface(
                            color = palette.cardBg,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.clickable { onOpenViewer(message.refImages, idx) }
                        ) {
                            AsyncImage(
                                model = File(path),
                                contentDescription = "Attached reference ${idx + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(88.dp)
                            )
                        }
                    }
                }
            }
            Surface(
                color = palette.userBubble,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.widthIn(max = 300.dp)
            ) {
                Text(
                    text = message.text,
                    color = palette.textPrimary,
                    style = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp)
                )
            }
            Row(
                modifier = Modifier.padding(top = 3.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val meta = if (ModelCatalog.isDuck(message.model)) ModelCatalog.titleFor(message.model)
                else "${message.aspectRatio} · ${ModelCatalog.titleFor(message.model)}"
                Text(text = meta, color = palette.textMuted, fontSize = 10.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Copy",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", message.text))
                        Toast.makeText(context, "Prompt copied", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

@Composable
fun AssistantMessage(
    message: ChatMessage,
    onCancel: () -> Unit,
    onRetry: (Boolean) -> Unit,
    onUsePrompt: (String) -> Unit,
    onSaveImage: (String) -> Unit,
    onShareImage: (String) -> Unit,
    onOpenViewer: (List<String>, Int) -> Unit,
    onOpenDetails: (ChatMessage) -> Unit,
    onAttachAsReference: (List<String>) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = LocalChatPalette.current
    val context = LocalContext.current
    val isDuck = ModelCatalog.isDuck(message.model)

    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        // ChatGPT-style small avatar mark
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(palette.surface)
                .then(
                    if (message.status in listOf(MsgStatus.COMPLETED, MsgStatus.GENERATING, MsgStatus.SUBMITTING))
                        Modifier.background(palette.bg)
                    else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_chat_logo),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = Color.Unspecified
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            when (message.status) {
                MsgStatus.COMPLETED -> {
                    if (isDuck) {
                        // Create Image tool result (generated image saved locally) renders like generated art.
                        if (message.localPaths.isNotEmpty() || message.remoteUrls.isNotEmpty()) {
                            CompletedImagesBlock(
                                message = message,
                                onOpenViewer = onOpenViewer,
                                onSaveImage = onSaveImage,
                                onShareImage = onShareImage
                            )
                            if (message.answer.isNotBlank()) Spacer(Modifier.height(6.dp))
                        }
                        if (message.answer.isNotBlank() || message.localPaths.isEmpty()) {
                            DuckAnswerBlock(message)
                        }
                        Spacer(Modifier.height(4.dp))
                        DuckActionRow(
                            message = message,
                            onCopyAnswer = {
                                val replyText = message.answer.ifBlank { message.sentPrompt.ifBlank { message.text } }
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("reply", replyText))
                                Toast.makeText(context, "Reply copied", Toast.LENGTH_SHORT).show()
                            },
                            onUsePrompt = { onUsePrompt(message.text) },
                            onRetry = { onRetry(false) },
                            onOpenDetails = { onOpenDetails(message) }
                        )
                    } else {
                        CompletedImagesBlock(
                            message = message,
                            onOpenViewer = onOpenViewer,
                            onSaveImage = onSaveImage,
                            onShareImage = onShareImage
                        )
                        Spacer(Modifier.height(6.dp))
                        ActionRow(
                            message = message,
                            onAttachAsReference = {
                                val sources = message.localPaths.ifEmpty { message.refImages }
                                if (sources.isNotEmpty()) onAttachAsReference(sources)
                            },
                            onCopyPrompt = {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", message.sentPrompt.ifBlank { message.text }))
                                Toast.makeText(context, "Prompt copied", Toast.LENGTH_SHORT).show()
                            },
                            onUsePrompt = { onUsePrompt(message.text) },
                            onRetry = { onRetry(false) },
                            onOpenDetails = { onOpenDetails(message) }
                        )
                    }
                }

                MsgStatus.FAILED -> {
                    StatusCard(
                        accentColor = palette.danger,
                        title = if (isDuck) "Couldn't finish the reply" else "Couldn't generate image",
                        body = message.statusDetail.ifBlank { "Unknown error" },
                        onClick = null
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Retry", onClick = { onRetry(false) }, primary = true)
                        if (!isDuck) PillButton(text = "Retry raw prompt", onClick = { onRetry(true) }, primary = false)
                    }
                }

                MsgStatus.CANCELLED -> {
                    StatusCard(
                        accentColor = palette.textMuted,
                        title = "Stopped",
                        body = message.statusDetail.ifBlank { if (isDuck) "Reply cancelled." else "Generation cancelled." },
                        onClick = null
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(text = "Retry", onClick = { onRetry(false) }, primary = false)
                    }
                }

                // Every active stage — including background limit recovery — renders one smooth
                // ChatGPT-style generating block. Limit/proxy/session events are NEVER surfaced.
                MsgStatus.SUBMITTING, MsgStatus.QUEUED, MsgStatus.GENERATING,
                MsgStatus.RESETTING, MsgStatus.WAITING_IP -> {
                    if (isDuck) DuckStreamingContent(message = message, onCancel = onCancel)
                    else CalmGeneratingContent(message = message, onCancel = onCancel)
                }
            }
        }
    }
}

private val generatingPhrases = listOf(
    "Imagining your scene…",
    "Sketching the composition…",
    "Painting light and detail…",
    "Rendering your image…"
)

@Composable
private fun CalmGeneratingContent(message: ChatMessage, onCancel: () -> Unit) {
    val palette = LocalChatPalette.current
    var phraseIndex by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(3200)
            phraseIndex = (phraseIndex + 1) % generatingPhrases.size
        }
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = ChatGptGreen
            )
            Spacer(Modifier.width(10.dp))
            androidx.compose.animation.Crossfade(
                targetState = phraseIndex,
                label = "generatingPhrase"
            ) { idx ->
                Text(
                    text = generatingPhrases[idx],
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${ModelCatalog.titleFor(message.model)} · ${message.aspectRatio}",
            color = palette.textMuted,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            color = palette.cardBg,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, palette.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatioFloat(message.aspectRatio))
                        .background(palette.surface),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(34.dp),
                        strokeWidth = 2.5.dp,
                        color = ChatGptGreen
                    )
                }
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = ChatGptGreen.copy(alpha = 0.75f),
                    trackColor = palette.surface
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Stop",
            color = palette.textSecondary,
            fontSize = 12.5.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onCancel() }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

private val duckThinkingPhrases = listOf(
    "Thinking…",
    "Reading the question…",
    "Writing…"
)

@Composable
private fun DuckStreamingContent(message: ChatMessage, onCancel: () -> Unit) {
    val palette = LocalChatPalette.current
    var phraseIndex by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2600)
            phraseIndex = (phraseIndex + 1) % duckThinkingPhrases.size
        }
    }
    val answer = message.answer
    Column {
        if (answer.isBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                Spacer(Modifier.width(10.dp))
                androidx.compose.animation.Crossfade(
                    targetState = phraseIndex,
                    label = "duckThinkingPhrase"
                ) { idx ->
                    Text(
                        text = duckThinkingPhrases[idx],
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = ModelCatalog.titleFor(message.model),
                color = palette.textMuted,
                fontSize = 12.sp
            )
            // Reasoning mode: live reasoning scratchpad (role:"reasoning" stream) until the answer starts.
            if (message.reasoning.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = message.reasoning.trim().takeLast(1200),
                    color = palette.textMuted,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Text(
                text = answer,
                color = palette.textPrimary,
                style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = ChatGptGreen)
                Spacer(Modifier.width(8.dp))
                Text("Duck.ai is typing…", color = palette.textMuted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Stop",
            color = palette.textSecondary,
            fontSize = 12.5.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onCancel() }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun DuckAnswerBlock(message: ChatMessage) {
    val palette = LocalChatPalette.current
    val text = message.answer.trim()
    var reasoningOpen by remember(message.id) { mutableStateOf(false) }
    Column {
        // Reasoning mode: collapsible scratchpad the model produced before the answer.
        if (message.reasoning.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { reasoningOpen = !reasoningOpen }
                    .padding(vertical = 3.dp, horizontal = 2.dp)
            ) {
                Icon(ChatIcons.Sparkles, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (reasoningOpen) "Hide reasoning" else "Show reasoning (${message.reasoning.trim().length} chars)",
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.width(3.dp))
                Icon(
                    if (reasoningOpen) ChatIcons.ChevronDown else ChatIcons.ChevronRight,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier.size(13.dp)
                )
            }
            if (reasoningOpen) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = message.reasoning.trim(),
                    color = palette.textSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.cardBg)
                        .padding(10.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        if (text.isEmpty()) {
            if (message.localPaths.isEmpty()) Text("(empty reply)", color = palette.textMuted, fontSize = 14.sp)
        } else {
            SelectionContainer {
                Text(
                    text = text,
                    color = palette.textPrimary,
                    style = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(text = ModelCatalog.titleFor(message.model), color = palette.textMuted, fontSize = 10.sp)
    }
}

@Composable
private fun DuckActionRow(
    message: ChatMessage,
    onCopyAnswer: () -> Unit,
    onUsePrompt: () -> Unit,
    onRetry: () -> Unit,
    onOpenDetails: () -> Unit
) {
    val palette = LocalChatPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onCopyAnswer, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Copy, contentDescription = "Copy reply", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onUsePrompt, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Edit, contentDescription = "Use prompt", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onRetry, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Refresh, contentDescription = "Regenerate", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onOpenDetails, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Info, contentDescription = "Details", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun CompletedImagesBlock(
    message: ChatMessage,
    onOpenViewer: (List<String>, Int) -> Unit,
    onSaveImage: (String) -> Unit,
    onShareImage: (String) -> Unit
) {
    val palette = LocalChatPalette.current
    val models: List<Any> = if (message.localPaths.isNotEmpty()) {
        message.localPaths.map { File(it) }
    } else {
        message.remoteUrls
    }

    Column {
        models.forEachIndexed { index, data ->
            Surface(
                color = palette.cardBg,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, palette.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box {
                    AsyncImage(
                        model = data,
                        contentDescription = message.sentPrompt.ifBlank { message.text },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspectRatioFloat(message.aspectRatio))
                            .background(Color(0xFF161616))
                            .clickable { onOpenViewer(models.map { toModelString(it) }, index) }
                    )
                    if (data is File) {
                        // Save / share overlay pill at top-right for quick access.
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xAA000000))
                        ) {
                            IconButton(
                                onClick = { onSaveImage(data.absolutePath) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(ChatIcons.Download, contentDescription = "Save to gallery", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { onShareImage(data.absolutePath) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(ChatIcons.Export, contentDescription = "Share image", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            if (index < models.lastIndex) Spacer(Modifier.height(10.dp))
        }
    }
}

private fun toModelString(m: Any): String = if (m is File) m.absolutePath else m.toString()

@Composable
private fun ActionRow(
    message: ChatMessage,
    onAttachAsReference: () -> Unit,
    onCopyPrompt: () -> Unit,
    onUsePrompt: () -> Unit,
    onRetry: () -> Unit,
    onOpenDetails: () -> Unit
) {
    val palette = LocalChatPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (message.localPaths.isNotEmpty()) {
            Surface(
                color = ChatGptGreen.copy(alpha = 0.12f),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, ChatGptGreen.copy(alpha = 0.35f)),
                modifier = Modifier.clickable { onAttachAsReference() }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(ChatIcons.Layers, contentDescription = "Edit this image", tint = ChatGptGreen, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Edit", color = ChatGptGreen, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.width(4.dp))
        }
        IconButton(onClick = onCopyPrompt, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Copy, contentDescription = "Copy prompt", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onUsePrompt, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Edit, contentDescription = "Use prompt", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onRetry, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Refresh, contentDescription = "Regenerate", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        IconButton(onClick = onOpenDetails, modifier = Modifier.size(34.dp)) {
            Icon(ChatIcons.Info, contentDescription = "Prompt details and parameters", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
        if (message.memoryMerged) {
            Spacer(Modifier.width(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(ChatGptGreen.copy(alpha = 0.14f))
                    .clickable { onOpenDetails() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Icon(ChatIcons.Sparkles, contentDescription = null, tint = ChatGptGreen, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text("Memory used", color = ChatGptGreen, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun StatusCard(
    accentColor: Color,
    title: String,
    body: String,
    onClick: (() -> Unit)?
) {
    val palette = LocalChatPalette.current
    Surface(
        color = palette.cardBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Spacer(Modifier.width(8.dp))
                Text(text = title, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            if (body.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(text = body, color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit, primary: Boolean) {
    val palette = LocalChatPalette.current
    Surface(
        color = if (primary) palette.textPrimary else palette.surface,
        contentColor = if (primary) palette.bg else palette.textPrimary,
        shape = RoundedCornerShape(20.dp),
        border = if (primary) null else BorderStroke(1.dp, palette.border),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

fun aspectRatioFloat(ratio: String): Float {
    val parts = ratio.split(":")
    val w = parts.getOrNull(0)?.toFloatOrNull() ?: 1f
    val h = parts.getOrNull(1)?.toFloatOrNull() ?: 1f
    if (w <= 0f || h <= 0f) return 1f
    return (w / h).coerceIn(0.45f, 2.2f)
}
