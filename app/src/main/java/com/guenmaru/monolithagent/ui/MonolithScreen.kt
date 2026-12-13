package com.guenmaru.monolithagent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guenmaru.monolithagent.R
import com.guenmaru.monolithagent.audio.VoiceState
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.PendingAttachment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ObsidianBg = Color(0xFF0B0E14)
private val SurfacePanel = Color(0xFF141A24)
private val BorderHair = Color(0xFF283244)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextSecondary = Color(0xFF94A3B8)
private val AccentSky = Color(0xFF38BDF8)
private val AccentTeal = Color(0xFF2DD4BF)
private val AccentWarn = Color(0xFFFBBF24)
private val AccentDanger = Color(0xFFF87171)

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "コピーしました", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, subject: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "チャット履歴を出力・共有"))
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes <= 0L -> ""
        bytes < 1024L -> "${bytes}B"
        bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
        else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
    }
}

private fun loadThumbnailBitmap(path: String, maxPx: Int = 512): ImageBitmap? {
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
    }.getOrNull()
}

@Composable
fun MonolithScreen(
    viewModel: MonolithViewModel,
    hasAudioPermission: Boolean,
    hasAllFilesAccess: Boolean,
    onRequestAudioPermission: () -> Unit,
    onRequestAllFilesAccess: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var draftText by remember { mutableStateOf("") }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var showAttachMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.attachFromUri(uri, forceImage = true)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.attachFromUri(uri, forceImage = false)
        }
    }

    if (state.showSettingsScreen) {
        SettingsScreen(
            state = state,
            hasAllFilesAccess = hasAllFilesAccess,
            onBack = { viewModel.setShowSettingsScreen(false) },
            onSelectContextTokens = { viewModel.setMaxContextTokens(it) },
            onSelectTtsEngineMode = { viewModel.setTtsEngineMode(it) },
            onSelectSpeakerId = { viewModel.setTtsSpeakerId(it) },
            onChangeSpeechRate = { viewModel.setTtsSpeechRate(it) },
            onTestSpeakTts = { viewModel.testSpeakTts() },
            onSaveSystemPrompt = { viewModel.saveSystemPrompt(it) },
            onResetSystemPrompt = { viewModel.resetSystemPromptToDefault() },
            onToggleTool = { id, on -> viewModel.toggleTool(id, on) },
            onSetAllTools = { viewModel.setAllToolsEnabled(it) },
            onAddScheduledTask = { n, p, i -> viewModel.addScheduledTask(n, p, i) },
            onToggleScheduledTask = { id, on -> viewModel.toggleScheduledTask(id, on) },
            onDeleteScheduledTask = { viewModel.deleteScheduledTask(it) },
            onRunScheduledTaskNow = { viewModel.runScheduledTaskNow(it) },
            onRequestAllFilesAccess = onRequestAllFilesAccess,
            onRescanModels = { viewModel.refreshAndInitializeModels() }
        )
        return
    }

    LaunchedEffect(state.messages.size, state.activeSessionId) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SessionDrawerContent(
                sessions = state.sessions,
                activeSessionId = state.activeSessionId,
                onNewSession = {
                    viewModel.createNewSession()
                    scope.launch { drawerState.close() }
                },
                onSelectSession = { id ->
                    viewModel.selectSession(id)
                    scope.launch { drawerState.close() }
                },
                onDeleteSession = { id -> viewModel.deleteSession(id) },
                onOpenSettings = {
                    scope.launch { drawerState.close() }
                    viewModel.setShowSettingsScreen(true)
                }
            )
        }
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = ObsidianBg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                // Header (clean: Menu, Title, Share, New Chat, Quick Settings — no gear icon)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SurfacePanel)
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = "セッション履歴", tint = TextPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MONOLITH AGENT",
                            color = TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (state.statusBanner.isNotBlank()) {
                            Text(
                                text = state.statusBanner,
                                color = if (state.llmReady) AccentTeal else AccentWarn,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        enabled = state.messages.isNotEmpty(),
                        onClick = {
                            val (md, savedPath) = viewModel.exportActiveSessionToFile()
                            Toast.makeText(context, "保存しました: $savedPath", Toast.LENGTH_SHORT).show()
                            shareText(context, "MonolithAgent Log: ${state.activeSessionTitle}", md)
                        }
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "履歴を出力・共有",
                            tint = if (state.messages.isNotEmpty()) TextSecondary else BorderHair
                        )
                    }
                    IconButton(onClick = { viewModel.createNewSession() }) {
                        Icon(Icons.Default.Add, contentDescription = "新規チャット", tint = TextSecondary)
                    }
                    IconButton(onClick = { viewModel.setShowSetupDialog(true) }) {
                        Icon(Icons.Default.Tune, contentDescription = "クイック設定", tint = TextSecondary)
                    }
                }

                HorizontalDivider(color = BorderHair, thickness = 1.dp)

                // Status Chips Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusBadge(
                        label = "LLM:${state.llmBackend}(${state.maxContextTokens / 1024}K)",
                        ok = state.llmReady,
                        onClick = { viewModel.setShowSetupDialog(true) }
                    )
                    if (state.supportsVision) {
                        StatusBadge("VISION", true)
                    }
                    StatusBadge("VAD", state.inventory?.isVadReady == true)
                    StatusBadge("STT", state.inventory?.isSttReady == true)
                    val ttsLabel = if (state.ttsEngineMode == TtsEngineMode.ANDROID) {
                        "TTS:ANDROID"
                    } else {
                        "TTS:KOKORO(#${state.ttsSpeakerId})"
                    }
                    val ttsOk = if (state.ttsEngineMode == TtsEngineMode.ANDROID) {
                        state.androidTtsReady
                    } else {
                        state.inventory?.isTtsReady == true
                    }
                    StatusBadge(
                        label = ttsLabel,
                        ok = ttsOk,
                        onClick = { viewModel.setShowSetupDialog(true) }
                    )
                    StatusBadge(
                        label = "TOOLS:${state.enabledToolIds.size}",
                        ok = state.enabledToolIds.isNotEmpty(),
                        onClick = { viewModel.setShowSettingsScreen(true) }
                    )
                    StatusBadge(
                        label = if (hasAllFilesAccess) "STORAGE:OK" else "STORAGE:OFF",
                        ok = hasAllFilesAccess,
                        onClick = if (!hasAllFilesAccess) onRequestAllFilesAccess else null
                    )
                    if (state.isInitializing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentSky)
                    }
                }

                if (state.recentToolLog != null) {
                    Text(
                        text = state.recentToolLog!!,
                        color = AccentSky,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF101928))
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                // Chat Timeline + New Chat Full-Width Logo
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(state.messages, key = { it.id }) { msg ->
                            ChatBubble(
                                message = msg,
                                onCopy = { label, content -> copyTextToClipboard(context, label, content) },
                                onEditUserMessage = { m -> editingMessage = m },
                                onRerunUserMessage = { m -> viewModel.rerunFromUserMessage(m.id) }
                            )
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.messages.isEmpty() && draftText.isEmpty() && state.pendingAttachment == null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.monolith_logo),
                            contentDescription = "MonolithAgent Logo",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Voice State Bar
                if (state.isVoiceModeActive) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0F242A))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(18.dp))
                        Text(
                            text = when (state.voiceState) {
                                VoiceState.LISTENING -> "音声待機中 — 話しかけてください"
                                VoiceState.TRANSCRIBING -> "音声認識中 (SenseVoice)..."
                                VoiceState.THINKING -> "応答生成中..."
                                VoiceState.SPEAKING -> "読み上げ中 (${state.ttsEngineMode.label}) — 話しかけると割り込み停止"
                                VoiceState.IDLE -> "待機中"
                            },
                            color = AccentTeal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Pending Attachment Preview Bar
                state.pendingAttachment?.let { attachment ->
                    AttachmentPreviewBar(
                        attachment = attachment,
                        onRemove = { viewModel.clearPendingAttachment() }
                    )
                }

                HorizontalDivider(color = BorderHair, thickness = 1.dp)

                // Bottom Input Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SurfacePanel)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (state.isVoiceModeActive) AccentTeal else Color(0xFF1E293B))
                            .clickable {
                                if (!hasAudioPermission) {
                                    onRequestAudioPermission()
                                } else {
                                    viewModel.toggleVoiceMode(true)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (state.isVoiceModeActive) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = "音声モード切替",
                            tint = if (state.isVoiceModeActive) ObsidianBg else TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Image & File Attachment Button
                    Box {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.pendingAttachment != null) Color(0xFF1A2940) else Color(0xFF1E293B)
                                )
                                .border(
                                    1.dp,
                                    if (state.pendingAttachment != null) AccentSky.copy(alpha = 0.6f) else Color.Transparent,
                                    CircleShape
                                )
                                .clickable { showAttachMenu = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.AttachFile,
                                contentDescription = "画像・ファイルを添付",
                                tint = if (state.pendingAttachment != null) AccentSky else TextPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                            modifier = Modifier.background(SurfacePanel)
                        ) {
                            DropdownMenuItem(
                                text = { Text("画像を選択", color = TextPrimary, fontSize = 13.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Image, contentDescription = null, tint = AccentSky, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    showAttachMenu = false
                                    imagePickerLauncher.launch("image/*")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("ファイルを選択（Drive対応）", color = TextPrimary, fontSize = 13.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Description, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    showAttachMenu = false
                                    filePickerLauncher.launch(arrayOf("*/*"))
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("メッセージを入力...", color = TextSecondary, fontSize = 14.sp) },
                        singleLine = false,
                        maxLines = 4,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = AccentSky,
                            unfocusedBorderColor = BorderHair,
                            cursorColor = AccentSky
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )

                    val canSend = state.llmReady && (draftText.isNotBlank() || state.pendingAttachment != null)
                    if (state.isGenerating) {
                        IconButton(onClick = { viewModel.stopGeneration() }) {
                            Icon(Icons.Default.Stop, contentDescription = "停止", tint = AccentDanger)
                        }
                    } else {
                        IconButton(
                            enabled = canSend,
                            onClick = {
                                val toSend = draftText
                                draftText = ""
                                viewModel.sendUserMessage(toSend, InteractionMode.TEXT)
                            }
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = "送信",
                                tint = if (canSend) AccentSky else TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    // Quick Settings Popup (NO model directory path!)
    if (state.showSetupDialog) {
        QuickSetupDialog(
            maxContextTokens = state.maxContextTokens,
            ttsEngineMode = state.ttsEngineMode,
            ttsSpeakerId = state.ttsSpeakerId,
            hasAllFilesAccess = hasAllFilesAccess,
            onSelectContextTokens = { viewModel.setMaxContextTokens(it) },
            onSelectTtsEngineMode = { viewModel.setTtsEngineMode(it) },
            onSelectSpeakerId = { viewModel.setTtsSpeakerId(it) },
            onTestSpeakTts = { viewModel.testSpeakTts() },
            onRequestAllFilesAccess = onRequestAllFilesAccess,
            onRescan = { viewModel.refreshAndInitializeModels() },
            onOpenFullSettings = { viewModel.setShowSettingsScreen(true) },
            onDismiss = { viewModel.setShowSetupDialog(false) }
        )
    }

    // Edit User Message Dialog
    editingMessage?.let { target ->
        EditUserMessageDialog(
            initialText = target.text,
            onConfirm = { newText ->
                editingMessage = null
                viewModel.rerunFromUserMessage(target.id, newText)
            },
            onDismiss = { editingMessage = null }
        )
    }
}

@Composable
private fun AttachmentPreviewBar(
    attachment: PendingAttachment,
    onRemove: () -> Unit
) {
    val thumb = remember(attachment.localPath, attachment.isImage) {
        if (attachment.isImage) loadThumbnailBitmap(attachment.localPath, maxPx = 256) else null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF101928))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = attachment.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, AccentSky.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1A2940))
                    .border(1.dp, AccentTeal.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Description, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(22.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = attachment.displayName,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = buildString {
                append(if (attachment.isImage) "画像" else if (attachment.textPreview != null) "テキスト読込済" else "ファイル")
                val sizeStr = formatBytes(attachment.sizeBytes)
                if (sizeStr.isNotEmpty()) append(" · $sizeStr")
            }
            Text(
                text = meta,
                color = AccentSky,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.Close, contentDescription = "添付を解除", tint = TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SessionDrawerContent(
    sessions: List<ChatSession>,
    activeSessionId: String,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN) }

    ModalDrawerSheet(
        drawerContainerColor = SurfacePanel,
        drawerContentColor = TextPrimary,
        modifier = Modifier.width(300.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            Text(
                text = "SESSIONS",
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onNewSession,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A2940), contentColor = AccentSky),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("新しいチャット", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = BorderHair, thickness = 1.dp)
            Spacer(Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    val isActive = session.id == activeSessionId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isActive) Color(0xFF1D2D44) else Color.Transparent)
                            .border(
                                1.dp,
                                if (isActive) AccentSky.copy(alpha = 0.45f) else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectSession(session.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = session.title,
                                color = if (isActive) TextPrimary else TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${dateFmt.format(Date(session.updatedAtMs))} · ${session.messages.size}件",
                                color = TextSecondary.copy(alpha = 0.75f),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        IconButton(onClick = { onDeleteSession(session.id) }, modifier = Modifier.size(30.dp)) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "削除",
                                tint = TextSecondary.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = BorderHair, thickness = 1.dp)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(17.dp), tint = AccentSky)
                Spacer(Modifier.width(6.dp))
                Text("設定（プロンプト・ツール・定期実行）", color = AccentSky, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun StatusBadge(label: String, ok: Boolean, onClick: (() -> Unit)? = null) {
    val borderColor = if (ok) AccentTeal.copy(alpha = 0.5f) else BorderHair
    Text(
        text = label,
        color = if (ok) AccentTeal else if (onClick != null) AccentWarn else TextSecondary,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, if (onClick != null && !ok) AccentWarn.copy(alpha = 0.6f) else borderColor, RoundedCornerShape(4.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    onCopy: (label: String, content: String) -> Unit,
    onEditUserMessage: (ChatMessage) -> Unit,
    onRerunUserMessage: (ChatMessage) -> Unit
) {
    val isUser = message.role == MessageRole.USER
    var showThought by remember { mutableStateOf(false) }
    var copiedRecently by remember { mutableStateOf(false) }
    var showUserMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val attachedImageBitmap = remember(message.attachmentPath, message.isImageAttachment) {
        if (message.isImageAttachment && !message.attachmentPath.isNullOrBlank()) {
            loadThumbnailBitmap(message.attachmentPath, maxPx = 640)
        } else {
            null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Box {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isUser) Color(0xFF1A2940) else SurfacePanel)
                    .border(1.dp, if (isUser) AccentSky.copy(alpha = 0.35f) else BorderHair, RoundedCornerShape(12.dp))
                    .then(if (isUser) Modifier.clickable { showUserMenu = true } else Modifier)
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isUser) "YOU" else "MONOLITH",
                        color = if (isUser) AccentSky else AccentTeal,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (message.mode == InteractionMode.VOICE) {
                        Text(
                            text = "VOICE",
                            color = AccentTeal,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (message.text.isNotBlank() && !isUser) {
                        Icon(
                            imageVector = if (copiedRecently) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = "メッセージをコピー",
                            tint = if (copiedRecently) AccentTeal else TextSecondary.copy(alpha = 0.7f),
                            modifier = Modifier
                                .size(15.dp)
                                .clickable {
                                    onCopy("MonolithMessage", message.text)
                                    copiedRecently = true
                                    scope.launch {
                                        delay(1500)
                                        copiedRecently = false
                                    }
                                }
                        )
                    }
                }

                // Attachment display inside chat bubble
                if (message.attachmentName != null) {
                    Spacer(Modifier.height(6.dp))
                    if (attachedImageBitmap != null) {
                        Image(
                            bitmap = attachedImageBitmap,
                            contentDescription = message.attachmentName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, BorderHair, RoundedCornerShape(8.dp))
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF0E1726))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (message.isImageAttachment) Icons.Default.Image else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (message.isImageAttachment) AccentSky else AccentTeal,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = message.attachmentName,
                            color = TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (message.toolLogs.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF0E1726))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        for (log in message.toolLogs) {
                            Text(
                                text = log,
                                color = AccentSky.copy(alpha = 0.9f),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (message.thought.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (showThought) "▼ Thinking" else "▶ Thinking (${message.thought.length} chars)",
                            color = AccentWarn,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.clickable { showThought = !showThought }
                        )
                        if (showThought) {
                            Text(
                                text = "[コピー]",
                                color = TextSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.clickable { onCopy("MonolithThinking", message.thought) }
                            )
                        }
                    }
                    if (showThought) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = message.thought,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = message.text.ifBlank { if (message.isStreaming) "..." else "" },
                    color = TextPrimary,
                    fontSize = 14.sp,
                    lineHeight = 21.sp
                )
            }

            if (isUser) {
                DropdownMenu(
                    expanded = showUserMenu,
                    onDismissRequest = { showUserMenu = false },
                    modifier = Modifier.background(SurfacePanel)
                ) {
                    DropdownMenuItem(
                        text = { Text("編集", color = TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = AccentSky, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showUserMenu = false
                            onEditUserMessage(message)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("再実行", color = TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showUserMenu = false
                            onRerunUserMessage(message)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("コピー", color = TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showUserMenu = false
                            onCopy("MonolithUserMessage", message.text)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun EditUserMessageDialog(
    initialText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfacePanel,
        titleContentColor = TextPrimary,
        title = { Text("メッセージを編集して再実行", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = AccentSky,
                    unfocusedBorderColor = BorderHair,
                    cursorColor = AccentSky
                )
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onConfirm(text.trim()) }
            ) {
                Text("送信", color = AccentSky, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = TextSecondary)
            }
        }
    )
}

@Composable
private fun QuickSetupDialog(
    maxContextTokens: Int,
    ttsEngineMode: TtsEngineMode,
    ttsSpeakerId: Int,
    hasAllFilesAccess: Boolean,
    onSelectContextTokens: (Int) -> Unit,
    onSelectTtsEngineMode: (TtsEngineMode) -> Unit,
    onSelectSpeakerId: (Int) -> Unit,
    onTestSpeakTts: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRescan: () -> Unit,
    onOpenFullSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val contextChoices = listOf(4096 to "4K", 8192 to "8K", 16384 to "16K")
    val jpSpeakers = listOf(
        37 to "alpha(女)",
        38 to "gon(女)",
        39 to "nezumi(女)",
        40 to "tebu(女)",
        41 to "kumo(男)"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfacePanel,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = { Text("クイック設定", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Context Window Selector
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF101928))
                        .border(1.dp, BorderHair, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("コンテキスト上限", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((tokens, label) in contextChoices) {
                            val selected = maxContextTokens == tokens
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) Color(0xFF1A2940) else ObsidianBg)
                                    .border(1.dp, if (selected) AccentSky else BorderHair, RoundedCornerShape(6.dp))
                                    .clickable {
                                        onSelectContextTokens(tokens)
                                        onDismiss()
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(label, color = if (selected) AccentSky else TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // TTS Engine & Speaker Selector
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF101928))
                        .border(1.dp, BorderHair, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("TTS エンジン", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (mode in TtsEngineMode.entries) {
                            val selected = ttsEngineMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) Color(0xFF0F242A) else ObsidianBg)
                                    .border(1.dp, if (selected) AccentTeal else BorderHair, RoundedCornerShape(6.dp))
                                    .clickable { onSelectTtsEngineMode(mode) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(mode.label, color = if (selected) AccentTeal else TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    if (ttsEngineMode == TtsEngineMode.KOKORO) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for ((sid, label) in jpSpeakers) {
                                val selected = ttsSpeakerId == sid
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (selected) Color(0xFF0F242A) else ObsidianBg)
                                        .border(1.dp, if (selected) AccentTeal else BorderHair, RoundedCornerShape(6.dp))
                                        .clickable { onSelectSpeakerId(sid) }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text("$sid:$label", color = if (selected) AccentTeal else TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                    TextButton(onClick = onTestSpeakTts, contentPadding = PaddingValues(0.dp)) {
                        Text("TTS テスト再生", color = AccentTeal, fontSize = 11.sp)
                    }
                }

                if (!hasAllFilesAccess) {
                    Button(
                        onClick = onRequestAllFilesAccess,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentWarn, contentColor = ObsidianBg),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("全ファイルアクセス権限を許可", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Button(
                    onClick = onOpenFullSettings,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A2940), contentColor = AccentSky),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("詳細設定画面を開く", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onRescan()
                onDismiss()
            }) {
                Text("再スキャン", color = AccentSky)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = TextSecondary)
            }
        }
    )
}
