package com.guenmaru.monolithagent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.guenmaru.monolithagent.data.LlmModelOption
import com.guenmaru.monolithagent.data.LlmProvider
import com.guenmaru.monolithagent.data.RemoteEndpointPreset
import com.guenmaru.monolithagent.data.LocalRagMode
import com.guenmaru.monolithagent.data.ResourceLimitMode
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.PendingAttachment
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "コピー", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, subject: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "共有"))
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
    val palette = paletteFor(state.themeMode)

    CompositionLocalProvider(LocalMonolithColors provides palette) {
        MonolithScreenContent(
            state = state,
            viewModel = viewModel,
            hasAudioPermission = hasAudioPermission,
            hasAllFilesAccess = hasAllFilesAccess,
            onRequestAudioPermission = onRequestAudioPermission,
            onRequestAllFilesAccess = onRequestAllFilesAccess
        )
    }
}

@Composable
private fun MonolithScreenContent(
    state: MonolithUiState,
    viewModel: MonolithViewModel,
    hasAudioPermission: Boolean,
    hasAllFilesAccess: Boolean,
    onRequestAudioPermission: () -> Unit,
    onRequestAllFilesAccess: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val context = LocalContext.current
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var showContextDialog by remember { mutableStateOf(false) }

    val promptTokens = remember(state.systemPrompt) { ToolCatalog.estimateTextTokens(state.systemPrompt) + 45 }
    val toolsTokens = remember(state.enabledToolIds) { ToolCatalog.estimateToolsTokens(state.enabledToolIds) }
    val safeCompactedCount = state.compactedCount.coerceIn(0, state.messages.size)
    val chatTokens = remember(
        state.messages.size,
        state.isGenerating,
        safeCompactedCount,
        state.compactedSummary,
        state.compactedBlocks
    ) {
        val uncompacted = state.messages.drop(safeCompactedCount)
        val summaryTok = ToolCatalog.estimateTextTokens(state.compactedSummary) +
            state.compactedBlocks.sumOf { ToolCatalog.estimateTextTokens(it) }
        val msgTok = uncompacted.sumOf { m ->
            ToolCatalog.estimateTextTokens(m.text) +
                (if (m.thought.isNotBlank()) ToolCatalog.estimateTextTokens(m.thought) / 2 else 0) +
                (if (m.isImageAttachment) 256 else 0)
        }
        summaryTok + msgTok
    }
    val totalUsedTokens = (promptTokens + toolsTokens + chatTokens).coerceAtMost(state.maxContextTokens)
    val contextUsageRatio = (totalUsedTokens.toFloat() / state.maxContextTokens.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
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
            onSelectThemeMode = { viewModel.setThemeMode(it) },
            onSelectContextTokens = { viewModel.setMaxContextTokens(it) },
            onToggleAutoCompact = { viewModel.setAutoCompactEnabled(it) },
            onSelectLocalRagMode = { viewModel.setLocalRagMode(it) },
            onRebuildRagIndex = { viewModel.syncRagIndex(forceRebuild = true) },
            onSelectTtsEngineMode = { viewModel.setTtsEngineMode(it) },
            onSelectSpeakerId = { viewModel.setTtsSpeakerId(it) },
            onSelectIrodoriVoice = { viewModel.setIrodoriVoice(it) },
            onChangeSpeechRate = { viewModel.setTtsSpeechRate(it) },
            onTestSpeakTts = { viewModel.testSpeakTts() },
            onCaptureIrodoriVoice = { viewModel.captureIrodoriRandomVoice() },
            onSaveSystemPrompt = { viewModel.saveSystemPrompt(it) },
            onSaveMemoryFolderPath = { viewModel.saveMemoryFolderPath(it) },
            onSaveSkillsFolderPath = { viewModel.saveSkillsFolderPath(it) },
            onSaveModelsFolderPath = { viewModel.saveModelsFolderPath(it) },
            onSaveExportFolderPath = { viewModel.saveExportFolderPath(it) },
            onSaveArchiveFolderPath = { viewModel.saveArchiveFolderPath(it) },
            onResetSystemPrompt = { viewModel.resetSystemPromptToDefault() },
            onToggleTool = { id, on -> viewModel.toggleTool(id, on) },
            onSetAllTools = { viewModel.setAllToolsEnabled(it) },
            onAddScheduledTask = { n, p, i -> viewModel.addScheduledTask(n, p, i) },
            onUpdateScheduledTask = { id, n, p, i -> viewModel.updateScheduledTask(id, n, p, i) },
            onToggleScheduledTask = { id, on -> viewModel.toggleScheduledTask(id, on) },
            onDeleteScheduledTask = { viewModel.deleteScheduledTask(it) },
            onRunScheduledTaskNow = { viewModel.runScheduledTaskNow(it) },
            onSaveRemoteConfig = { url, key -> viewModel.saveRemoteConfig(url, key) },
            onSelectRemotePreset = { viewModel.selectRemotePreset(it) },
            onAddRemotePreset = { n, u, k -> viewModel.addRemotePreset(n, u, k) },
            onDeleteRemotePreset = { viewModel.deleteRemotePreset(it) },
            onFetchRemoteModels = { viewModel.fetchRemoteModels() },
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
                generatingSessionId = state.generatingSessionId,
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
        Surface(modifier = Modifier.fillMaxSize(), color = colors.bg) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = "履歴", tint = colors.textPrimary)
                    }
                    Text(
                        text = "MonolithAgent",
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    ContextRingButton(
                        ratio = contextUsageRatio,
                        isCompacting = state.isCompacting,
                        onClick = { showContextDialog = true }
                    )
                    IconButton(onClick = { viewModel.setShowSetupDialog(true) }) {
                        Icon(Icons.Default.Tune, contentDescription = "クイック", tint = colors.textSecondary)
                    }
                }

                HorizontalDivider(color = colors.border, thickness = 1.dp)

                // Status Chips Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val activeModel = viewModel.activeModelOption(state)
                    val llmChipLabel = if (activeModel.provider == LlmProvider.REMOTE) {
                        val shortName = activeModel.modelName.substringAfterLast("/").take(14)
                        "${activeModel.providerLabel}:$shortName(${state.maxContextTokens / 1024}K)"
                    } else {
                        "LLM:${state.llmBackend}(${state.maxContextTokens / 1024}K)"
                    }
                    StatusBadge(
                        label = llmChipLabel,
                        ok = state.llmReady,
                        onClick = { viewModel.setShowSetupDialog(true) }
                    )
                    val perfLabel = buildString {
                        if (state.profiler.tokensPerSec > 0f) {
                            append(String.format(Locale.US, "%.1ft/s", state.profiler.tokensPerSec))
                        } else if (state.profiler.appRamMb >= 1024) {
                            append(String.format(Locale.US, "RAM:%.1fG", state.profiler.appRamMb / 1024f))
                        } else if (state.profiler.appRamMb > 0) {
                            append("RAM:${state.profiler.appRamMb}M")
                        } else {
                            append("PERF")
                        }
                        if (state.profiler.isThrottled) append("·ECO")
                    }
                    StatusBadge(
                        label = perfLabel,
                        ok = !state.profiler.isLowMemory && state.profiler.thermalLabel != "HIGH" && state.profiler.thermalLabel != "CRIT",
                        onClick = { viewModel.setShowProfilerDialog(true) }
                    )
                    StatusBadge(
                        label = if (state.supportsVision) "VISION:ON" else "VISION:OFF",
                        ok = state.supportsVision,
                        onClick = {
                            if (!state.isGenerating && !state.isInitializing) {
                                viewModel.setVisionEnabled(!state.visionEnabled)
                            }
                        }
                    )
                    StatusBadge(
                        label = "RAG:${state.localRagMode.label}",
                        ok = (state.inventory?.isEmbeddingReady == true) && state.localRagMode != LocalRagMode.OFF,
                        onClick = {
                            if (!state.isGenerating && !state.isInitializing) {
                                viewModel.cycleLocalRagMode()
                            }
                        }
                    )
                    StatusBadge("VAD", state.inventory?.isVadReady == true)
                    StatusBadge("STT", state.inventory?.isSttReady == true)
                    val ttsLabel = when (state.ttsEngineMode) {
                        TtsEngineMode.ANDROID -> "TTS:ANDROID"
                        TtsEngineMode.KOKORO -> "TTS:KOKORO(#${state.ttsSpeakerId})"
                        TtsEngineMode.IRODORI -> "TTS:IRODORI"
                    }
                    val ttsOk = when (state.ttsEngineMode) {
                        TtsEngineMode.ANDROID -> state.androidTtsReady
                        TtsEngineMode.KOKORO -> state.inventory?.isTtsReady == true
                        TtsEngineMode.IRODORI -> state.inventory?.isIrodoriReady == true
                    }
                    StatusBadge(
                        label = ttsLabel,
                        ok = ttsOk,
                        onClick = { viewModel.setShowSettingsScreen(true) }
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
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                    }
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
                        visible = state.messages.isEmpty() && state.pendingAttachment == null,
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
                            .background(colors.voiceBarBg)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = colors.accentSecondary, modifier = Modifier.size(18.dp))
                        Text(
                            text = when (state.voiceState) {
                                VoiceState.LISTENING -> "LISTENING"
                                VoiceState.TRANSCRIBING -> "STT..."
                                VoiceState.THINKING -> "THINKING..."
                                VoiceState.SPEAKING -> "SPEAKING (${state.ttsEngineMode.label})"
                                VoiceState.IDLE -> "IDLE"
                            },
                            color = colors.accentSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Dictation Status Bar (Left Mic Voice Input Mode)
                if (state.isDictating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.chipSelectedBg)
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = null, tint = colors.accentPrimary, modifier = Modifier.size(16.dp))
                        Text(
                            text = state.dictationStatus.ifBlank { "録音中..." },
                            color = colors.accentPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Background Generation Jump Bar (when generating in another chat)
                val bgGenId = state.generatingSessionId
                if (state.isGenerating && bgGenId != null && bgGenId != state.activeSessionId) {
                    val bgTitle = state.sessions.firstOrNull { it.id == bgGenId }?.title ?: "実行中"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.chipSelectedBg)
                            .clickable { viewModel.selectSession(bgGenId) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = colors.accentPrimary
                        )
                        Text(
                            text = "RUN: $bgTitle",
                            color = colors.accentPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Queued Inputs Bar (filtered for active session)
                val activeQueued = state.queuedInputs.filter { it.sessionId.isBlank() || it.sessionId == state.activeSessionId }
                if (activeQueued.isNotEmpty()) {
                    QueuedInputsBar(
                        queuedInputs = activeQueued,
                        isGenerating = state.isGenerating,
                        onRemove = { viewModel.removeQueuedInput(it) },
                        onSendNow = { viewModel.sendQueuedInputNow(it) }
                    )
                }

                // Pending Attachment Preview Bar
                state.pendingAttachment?.let { attachment ->
                    AttachmentPreviewBar(
                        attachment = attachment,
                        onRemove = { viewModel.clearPendingAttachment() }
                    )
                }

                HorizontalDivider(color = colors.border, thickness = 1.dp)

                // Bottom Input Bar (isolated composable to prevent full-screen recomposition on typing/IME)
                ChatInputBar(
                    draftTextFlow = viewModel.draftText,
                    onDraftTextChange = { viewModel.updateDraftText(it) },
                    isDictating = state.isDictating,
                    hasPendingAttachment = state.pendingAttachment != null,
                    isGenerating = state.isGenerating,
                    llmReady = state.llmReady,
                    isVoiceModeActive = state.isVoiceModeActive,
                    pendingDictationText = state.pendingDictationText,
                    hasAudioPermission = hasAudioPermission,
                    onConsumeDictationText = { viewModel.consumeDictationText() },
                    onRequestAudioPermission = onRequestAudioPermission,
                    onToggleDictation = { viewModel.toggleDictation(true) },
                    onPickImage = { imagePickerLauncher.launch("image/*") },
                    onPickFile = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onStopGeneration = { viewModel.stopGeneration() },
                    onSendMessage = { text -> viewModel.sendUserMessage(text, InteractionMode.TEXT) },
                    onToggleVoiceMode = { viewModel.toggleVoiceMode(true) }
                )
            }
        }
    }

    // Quick Settings Popup
    if (state.showSetupDialog) {
        QuickSetupDialog(
            availableModels = state.availableModels,
            selectedModelId = state.selectedModelId,
            remotePresets = state.remotePresets,
            presetConnected = state.presetConnected,
            isFetchingRemoteModels = state.isFetchingRemoteModels,
            maxContextTokens = state.maxContextTokens,
            hasAllFilesAccess = hasAllFilesAccess,
            canShare = state.messages.isNotEmpty(),
            onNewSession = {
                viewModel.createNewSession()
                viewModel.setShowSetupDialog(false)
            },
            onShareSession = {
                val (md, savedPath) = viewModel.exportActiveSessionToFile()
                Toast.makeText(context, savedPath, Toast.LENGTH_SHORT).show()
                shareText(context, "MonolithAgent Log: ${state.activeSessionTitle}", md)
                viewModel.setShowSetupDialog(false)
            },
            onSelectModel = { viewModel.selectModel(it) },
            onRefreshRemoteModels = { presetId -> viewModel.fetchRemoteModels(autoSelectPresetId = presetId) },
            onSelectContextTokens = { viewModel.setMaxContextTokens(it) },
            onRequestAllFilesAccess = onRequestAllFilesAccess,
            onRescan = { viewModel.refreshAndInitializeModels() },
            onOpenFullSettings = { viewModel.setShowSettingsScreen(true) },
            onDismiss = { viewModel.setShowSetupDialog(false) }
        )
    }

    // Profiler & Resource Limit Dialog
    if (state.showProfilerDialog) {
        ProfilerDialog(
            profiler = state.profiler,
            resourceLimitMode = state.resourceLimitMode,
            isGenerating = state.isGenerating,
            onRefresh = { viewModel.refreshProfilerMetrics() },
            onSelectLimitMode = { viewModel.setResourceLimitMode(it) },
            onDismiss = { viewModel.setShowProfilerDialog(false) }
        )
    }

    // Context Ring Detail & Compaction Dialog
    if (showContextDialog) {
        ContextDetailDialog(
            promptTokens = promptTokens,
            toolsTokens = toolsTokens,
            chatTokens = chatTokens,
            maxTokens = state.maxContextTokens,
            compactedSummary = state.compactedSummary,
            compactedBlocks = state.compactedBlocks,
            isCompacting = state.isCompacting,
            canCompact = state.llmReady && !state.isGenerating && !state.isCompacting && (state.messages.size - safeCompactedCount) >= 2,
            onCompact = { viewModel.compactContext() },
            onDismiss = { showContextDialog = false }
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
private fun QueuedInputsBar(
    queuedInputs: List<QueuedInput>,
    isGenerating: Boolean,
    onRemove: (String) -> Unit,
    onSendNow: (String) -> Unit
) {
    val colors = LocalMonolithColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        queuedInputs.forEachIndexed { idx, item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Q${idx + 1}",
                    color = colors.accentPrimary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                if (item.mode == InteractionMode.VOICE) {
                    Icon(
                        Icons.Default.Mic,
                        contentDescription = null,
                        tint = colors.accentSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }
                val label = item.text.ifBlank { item.attachment?.displayName ?: "" }
                Text(
                    text = label,
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!isGenerating) {
                    IconButton(onClick = { onSendNow(item.id) }, modifier = Modifier.size(24.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "送信",
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                IconButton(onClick = { onRemove(item.id) }, modifier = Modifier.size(24.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "取消",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AttachmentPreviewBar(
    attachment: PendingAttachment,
    onRemove: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val thumb = remember(attachment.localPath, attachment.isImage) {
        if (attachment.isImage) loadThumbnailBitmap(attachment.localPath, maxPx = 256) else null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card)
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
                    .border(1.dp, colors.accentPrimary.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.chipSelectedBg)
                    .border(1.dp, colors.accentSecondary.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Description, contentDescription = null, tint = colors.accentSecondary, modifier = Modifier.size(22.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = attachment.displayName,
                color = colors.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = buildString {
                append(if (attachment.isImage) "画像" else "ファイル")
                val sizeStr = formatBytes(attachment.sizeBytes)
                if (sizeStr.isNotEmpty()) append(" · $sizeStr")
            }
            Text(
                text = meta,
                color = colors.accentPrimary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.Close, contentDescription = "解除", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SessionDrawerContent(
    sessions: List<ChatSession>,
    activeSessionId: String,
    generatingSessionId: String?,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val dateFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN) }

    ModalDrawerSheet(
        drawerContainerColor = colors.surface,
        drawerContentColor = colors.textPrimary,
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
                color = colors.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onNewSession,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.chipSelectedBg, contentColor = colors.accentPrimary),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("新規", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = colors.border, thickness = 1.dp)
            Spacer(Modifier.height(8.dp))

            val scheduledSessions = remember(sessions) { sessions.filter { it.isScheduledSession } }
            val normalSessions = remember(sessions) { sessions.filterNot { it.isScheduledSession } }
            var scheduledExpanded by remember { mutableStateOf(true) }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (scheduledSessions.isNotEmpty()) {
                    item(key = "__scheduled_header__") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.bg.copy(alpha = 0.65f))
                                .border(1.dp, colors.accentSecondary.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .clickable { scheduledExpanded = !scheduledExpanded }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "定期実行 (${scheduledSessions.size})",
                                color = colors.accentSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (scheduledExpanded) "▼ 格納" else "▶ 展開",
                                color = colors.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    if (scheduledExpanded) {
                        items(scheduledSessions, key = { it.id }) { session ->
                            SessionDrawerRow(
                                session = session,
                                isActive = session.id == activeSessionId,
                                isRunning = session.id == generatingSessionId,
                                isScheduled = true,
                                dateFmt = dateFmt,
                                onSelect = { onSelectSession(session.id) },
                                onDelete = { onDeleteSession(session.id) }
                            )
                        }
                    }
                    item(key = "__scheduled_divider__") {
                        Spacer(Modifier.height(2.dp))
                        HorizontalDivider(color = colors.border, thickness = 1.dp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "CHATS (${normalSessions.size})",
                            color = colors.textSecondary.copy(alpha = 0.8f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }

                items(normalSessions, key = { it.id }) { session ->
                    SessionDrawerRow(
                        session = session,
                        isActive = session.id == activeSessionId,
                        isRunning = session.id == generatingSessionId,
                        isScheduled = false,
                        dateFmt = dateFmt,
                        onSelect = { onSelectSession(session.id) },
                        onDelete = { onDeleteSession(session.id) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = colors.border, thickness = 1.dp)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(17.dp), tint = colors.accentPrimary)
                Spacer(Modifier.width(6.dp))
                Text("設定", color = colors.accentPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SessionDrawerRow(
    session: ChatSession,
    isActive: Boolean,
    isRunning: Boolean,
    isScheduled: Boolean,
    dateFmt: SimpleDateFormat,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val accent = if (isScheduled) colors.accentSecondary else colors.accentPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isActive) colors.chipSelectedBg else Color.Transparent)
            .border(
                1.dp,
                if (isActive) accent.copy(alpha = 0.5f) else Color.Transparent,
                RoundedCornerShape(8.dp)
            )
            .clickable { onSelect() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session.title.removePrefix("[定期] "),
                color = if (isActive) colors.textPrimary else colors.textSecondary,
                fontSize = 13.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${dateFmt.format(Date(session.updatedAtMs))} · ${session.messages.size}",
                    color = colors.textSecondary.copy(alpha = 0.75f),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
                if (isRunning) {
                    Text(
                        text = "RUN",
                        color = accent,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
            Icon(
                Icons.Default.DeleteOutline,
                contentDescription = "削除",
                tint = colors.textSecondary.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun StatusBadge(label: String, ok: Boolean, onClick: (() -> Unit)? = null) {
    val colors = LocalMonolithColors.current
    val borderColor = if (ok) colors.accentSecondary.copy(alpha = 0.5f) else colors.border
    Text(
        text = label,
        color = if (ok) colors.accentSecondary else if (onClick != null) colors.accentWarn else colors.textSecondary,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, if (onClick != null && !ok) colors.accentWarn.copy(alpha = 0.6f) else borderColor, RoundedCornerShape(4.dp))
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
    val colors = LocalMonolithColors.current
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
                    .background(if (isUser) colors.userBubble else colors.surface)
                    .border(1.dp, if (isUser) colors.accentPrimary.copy(alpha = 0.35f) else colors.border, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (isUser) "YOU" else "MONOLITH",
                        color = if (isUser) colors.accentPrimary else colors.accentSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (message.mode == InteractionMode.VOICE) {
                        Text(
                            text = "VOICE",
                            color = colors.accentSecondary,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (message.text.isNotBlank()) {
                        Icon(
                            imageVector = if (copiedRecently) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = "コピー",
                            tint = if (copiedRecently) colors.accentSecondary else colors.textSecondary.copy(alpha = 0.7f),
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
                    if (isUser) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "操作",
                            tint = colors.textSecondary.copy(alpha = 0.75f),
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { showUserMenu = true }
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
                                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.bg)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (message.isImageAttachment) Icons.Default.Image else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (message.isImageAttachment) colors.accentPrimary else colors.accentSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = message.attachmentName,
                            color = colors.textSecondary,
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
                            .background(colors.bg)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        for (log in message.toolLogs) {
                            Text(
                                text = log,
                                color = colors.accentPrimary.copy(alpha = 0.9f),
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
                            text = if (showThought) "▼ Thinking" else "▶ Thinking (${message.thought.length})",
                            color = colors.accentWarn,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.clickable { showThought = !showThought }
                        )
                        if (showThought) {
                            Text(
                                text = "[コピー]",
                                color = colors.textSecondary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.clickable { onCopy("MonolithThinking", message.thought) }
                            )
                        }
                    }
                    if (showThought) {
                        Spacer(Modifier.height(4.dp))
                        SelectionContainer {
                            Text(
                                text = message.thought,
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }

                if (!isUser && message.isStreaming && message.text.isBlank()) {
                    Spacer(Modifier.height(4.dp))
                    val rawStatus = message.statusText.ifBlank { "Loading..." }
                    val isThinkingDuplicate = message.thought.isNotBlank() &&
                        (rawStatus == "Thinking..." || rawStatus == "Processing..." || rawStatus == "Generating..." || rawStatus == "Loading...")
                    if (!isThinkingDuplicate) {
                        StatusLineIndicator(statusText = rawStatus)
                    }
                } else if (message.text.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(
                            text = message.text,
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 21.sp
                        )
                    }
                }
            }

            if (isUser) {
                DropdownMenu(
                    expanded = showUserMenu,
                    onDismissRequest = { showUserMenu = false },
                    modifier = Modifier.background(colors.surface)
                ) {
                    DropdownMenuItem(
                        text = { Text("編集", color = colors.textPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = colors.accentPrimary, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showUserMenu = false
                            onEditUserMessage(message)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("再実行", color = colors.textPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.accentSecondary, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            showUserMenu = false
                            onRerunUserMessage(message)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("コピー", color = colors.textPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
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
    val colors = LocalMonolithColors.current
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        title = { Text("編集", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.accentPrimary,
                    unfocusedBorderColor = colors.border,
                    cursorColor = colors.accentPrimary
                )
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = { onConfirm(text.trim()) }
            ) {
                Text("送信", color = colors.accentPrimary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun QuickSetupDialog(
    availableModels: List<LlmModelOption>,
    selectedModelId: String,
    remotePresets: List<RemoteEndpointPreset>,
    presetConnected: Map<String, Boolean>,
    isFetchingRemoteModels: Boolean,
    maxContextTokens: Int,
    hasAllFilesAccess: Boolean,
    canShare: Boolean,
    onNewSession: () -> Unit,
    onShareSession: () -> Unit,
    onSelectModel: (LlmModelOption) -> Unit,
    onRefreshRemoteModels: (String?) -> Unit,
    onSelectContextTokens: (Int) -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRescan: () -> Unit,
    onOpenFullSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val selectedModel = availableModels.firstOrNull { it.id == selectedModelId } ?: availableModels.firstOrNull()
    val initialProviderKey = if (selectedModel?.provider == LlmProvider.REMOTE && !selectedModel.presetId.isNullOrBlank()) {
        selectedModel.presetId
    } else {
        "LOCAL"
    }
    var selectedProviderKey by remember(selectedModelId) { mutableStateOf(initialProviderKey) }
    val providerModels = remember(availableModels, selectedProviderKey) {
        if (selectedProviderKey == "LOCAL") {
            availableModels.filter { it.provider == LlmProvider.LOCAL }
        } else {
            availableModels.filter { it.provider == LlmProvider.REMOTE && it.presetId == selectedProviderKey }
        }
    }
    val displayedModel = providerModels.firstOrNull { it.id == selectedModelId } ?: providerModels.firstOrNull()
    val isRemote = selectedProviderKey != "LOCAL"
    val selectedPreset = remotePresets.firstOrNull { it.id == selectedProviderKey }
    val contextChoices = if (isRemote) {
        listOf(8192 to "8K", 16384 to "16K", 32768 to "32K", 65536 to "64K")
    } else {
        listOf(4096 to "4K", 8192 to "8K", 16384 to "16K")
    }
    var modelMenuExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("クイック", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Quick Actions: New Chat & Share
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onNewSession,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.chipSelectedBg,
                            contentColor = colors.accentPrimary
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("新規", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        enabled = canShare,
                        onClick = onShareSession,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (canShare) colors.textPrimary else colors.border
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "共有",
                            color = if (canShare) colors.textPrimary else colors.border,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Provider & Model Selector
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.card)
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("モデル", color = colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.bg)
                                .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                                .clickable(enabled = !isFetchingRemoteModels) {
                                    onRefreshRemoteModels(if (isRemote) selectedProviderKey else null)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "再取得",
                                tint = if (isFetchingRemoteModels) colors.accentPrimary else colors.textSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    // Step 1: Provider chips (LOCAL / MobiInfer / 自宅PC / custom)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val localSelected = selectedProviderKey == "LOCAL"
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (localSelected) colors.chipSelectedBg else colors.bg)
                                .border(1.dp, if (localSelected) colors.accentPrimary else colors.border, RoundedCornerShape(6.dp))
                                .clickable {
                                    selectedProviderKey = "LOCAL"
                                    val firstLocal = availableModels.firstOrNull { it.provider == LlmProvider.LOCAL }
                                    if (firstLocal != null) onSelectModel(firstLocal)
                                }
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "LOCAL",
                                color = if (localSelected) colors.accentPrimary else colors.textSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (localSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        }

                        for (preset in remotePresets) {
                            val active = selectedProviderKey == preset.id
                            val online = presetConnected[preset.id] == true
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) colors.chipSelectedBg else colors.bg)
                                    .border(1.dp, if (active) colors.accentSecondary else colors.border, RoundedCornerShape(6.dp))
                                    .clickable {
                                        selectedProviderKey = preset.id
                                        val firstForPreset = availableModels.firstOrNull {
                                            it.provider == LlmProvider.REMOTE && it.presetId == preset.id
                                        }
                                        if (firstForPreset != null) {
                                            onSelectModel(firstForPreset)
                                        }
                                        if (!online) {
                                            onRefreshRemoteModels(preset.id)
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (online) colors.accentPrimary else colors.border)
                                )
                                Text(
                                    text = preset.name,
                                    color = if (active) colors.accentSecondary else colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Step 2: Model dropdown for selected provider
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val tagColor = if (isRemote) colors.accentSecondary else colors.accentPrimary
                        val tagLabel = if (isRemote) (selectedPreset?.name ?: "REMOTE") else "LOCAL"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.bg)
                                .border(1.dp, tagColor.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                .clickable {
                                    if (providerModels.isNotEmpty()) {
                                        modelMenuExpanded = true
                                    } else if (isRemote) {
                                        onRefreshRemoteModels(selectedProviderKey)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = tagLabel,
                                color = tagColor,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(tagColor.copy(alpha = 0.14f))
                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                            Text(
                                text = when {
                                    displayedModel != null -> displayedModel.label
                                    isFetchingRemoteModels -> "取得中..."
                                    isRemote -> "未接続（タップで再取得）"
                                    else -> "Gemma 4"
                                },
                                color = if (displayedModel != null) colors.textPrimary else colors.textSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "選択",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        DropdownMenu(
                            expanded = modelMenuExpanded,
                            onDismissRequest = { modelMenuExpanded = false },
                            modifier = Modifier.background(colors.surface)
                        ) {
                            for (option in providerModels) {
                                val optionRemote = option.provider == LlmProvider.REMOTE
                                val optionSelected = option.id == selectedModelId
                                val optionTagColor = if (optionRemote) colors.accentSecondary else colors.accentPrimary
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = option.providerLabel,
                                                color = optionTagColor,
                                                fontSize = 9.sp,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(optionTagColor.copy(alpha = 0.14f))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                            Text(
                                                text = option.label,
                                                color = if (optionSelected) colors.accentPrimary else colors.textPrimary,
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = if (optionSelected) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    },
                                    trailingIcon = if (optionSelected) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = colors.accentPrimary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        modelMenuExpanded = false
                                        onSelectModel(option)
                                    }
                                )
                            }
                        }
                    }
                }

                // Context Window Selector
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.card)
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("コンテキスト", color = colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((tokens, label) in contextChoices) {
                            val selected = maxContextTokens == tokens
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) colors.chipSelectedBg else colors.bg)
                                    .border(1.dp, if (selected) colors.accentPrimary else colors.border, RoundedCornerShape(6.dp))
                                    .clickable {
                                        onSelectContextTokens(tokens)
                                        onDismiss()
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(label, color = if (selected) colors.accentPrimary else colors.textSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (!hasAllFilesAccess) {
                    Button(
                        onClick = onRequestAllFilesAccess,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentWarn, contentColor = colors.bg),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("ストレージ権限", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Button(
                    onClick = onOpenFullSettings,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.chipSelectedBg, contentColor = colors.accentPrimary),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("設定", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onRescan()
                onDismiss()
            }) {
                Text("再読込", color = colors.accentPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun ContextRingButton(
    ratio: Float,
    isCompacting: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val animRatio by animateFloatAsState(
        targetValue = ratio.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "headerContextRing"
    )
    val pct = (ratio * 100f).toInt().coerceIn(0, 100)
    val arcColor = when {
        pct >= 85 -> colors.accentDanger
        pct >= 70 -> colors.accentWarn
        pct >= 55 -> colors.accentPrimary
        else -> colors.accentSecondary
    }

    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (isCompacting) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.4.dp,
                color = colors.accentPrimary
            )
        } else {
            Canvas(modifier = Modifier.size(26.dp)) {
                val strokePx = 2.6.dp.toPx()
                val inset = strokePx / 2f
                val arcSize = Size(size.width - strokePx, size.height - strokePx)
                drawArc(
                    color = colors.border,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = (animRatio * 360f).coerceAtLeast(if (pct > 0) 6f else 0f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
            Text(
                text = "$pct",
                color = colors.textPrimary,
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ContextDetailDialog(
    promptTokens: Int,
    toolsTokens: Int,
    chatTokens: Int,
    maxTokens: Int,
    compactedSummary: String,
    compactedBlocks: List<String>,
    isCompacting: Boolean,
    canCompact: Boolean,
    onCompact: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val safeMax = maxTokens.coerceAtLeast(1)
    val used = (promptTokens + toolsTokens + chatTokens).coerceAtMost(safeMax)
    val free = (safeMax - used).coerceAtLeast(0)
    val ratio = (used.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)
    val pct = (ratio * 100f).toInt().coerceIn(0, 100)

    val animRatio by animateFloatAsState(
        targetValue = ratio,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "dialogRing"
    )
    val animPrompt by animateFloatAsState(
        targetValue = (promptTokens.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "dialogPrompt"
    )
    val animTools by animateFloatAsState(
        targetValue = (toolsTokens.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "dialogTools"
    )
    val animChat by animateFloatAsState(
        targetValue = (chatTokens.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "dialogChat"
    )

    val ringColor = when {
        pct >= 85 -> colors.accentDanger
        pct >= 70 -> colors.accentWarn
        pct >= 55 -> colors.accentPrimary
        else -> colors.accentSecondary
    }
    var showSummary by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 4.5.dp.toPx()
                        val inset = strokePx / 2f
                        val arcSize = Size(size.width - strokePx, size.height - strokePx)
                        drawArc(
                            color = colors.border,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = ringColor,
                            startAngle = -90f,
                            sweepAngle = animRatio * 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = "$pct%",
                        color = ringColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column {
                    Text("コンテキスト", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "$used / $safeMax",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Horizontal stacked bar
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, colors.border, RoundedCornerShape(999.dp))
                ) {
                    val w = size.width
                    val h = size.height
                    drawRoundRect(
                        color = colors.bg,
                        topLeft = Offset.Zero,
                        size = Size(w, h),
                        cornerRadius = CornerRadius(h / 2f, h / 2f)
                    )
                    val pW = (w * animPrompt).coerceAtMost(w)
                    val tW = (w * animTools).coerceAtMost((w - pW).coerceAtLeast(0f))
                    val cW = (w * animChat).coerceAtMost((w - pW - tW).coerceAtLeast(0f))
                    if (pW > 0f) drawRect(colors.accentPrimary, Offset.Zero, Size(pW, h))
                    if (tW > 0f) drawRect(colors.accentWarn, Offset(pW, 0f), Size(tW, h))
                    if (cW > 0f) drawRect(colors.accentSecondary, Offset(pW + tW, 0f), Size(cW, h))
                }

                // Legend grid
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ContextLegendRow(colors.accentPrimary, "プロンプト", promptTokens)
                    ContextLegendRow(colors.accentWarn, "ツール", toolsTokens)
                    ContextLegendRow(colors.accentSecondary, "会話", chatTokens)
                    ContextLegendRow(colors.border, "空き", free)
                }

                if (compactedSummary.isNotBlank() || compactedBlocks.isNotEmpty()) {
                    val badge = if (compactedBlocks.isNotEmpty()) " (${compactedBlocks.size}/3)" else ""
                    Text(
                        text = (if (showSummary) "▼ 圧縮済" else "▶ 圧縮済") + badge,
                        color = colors.accentSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable { showSummary = !showSummary }
                    )
                    if (showSummary) {
                        val previewText = buildString {
                            if (compactedSummary.isNotBlank()) {
                                appendLine("【重要事実】")
                                appendLine(compactedSummary.trim())
                            }
                            if (compactedBlocks.isNotEmpty()) {
                                if (isNotEmpty()) appendLine()
                                compactedBlocks.forEachIndexed { idx, blk ->
                                    appendLine("[Block ${idx + 1}]")
                                    appendLine(blk.trim())
                                }
                            }
                        }.trim()
                        Text(
                            text = previewText,
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp)
                                .verticalScroll(rememberScrollState())
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.bg)
                                .padding(8.dp)
                        )
                    }
                }

                Button(
                    enabled = canCompact,
                    onClick = onCompact,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.chipSelectedBg,
                        contentColor = colors.accentPrimary
                    ),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    if (isCompacting) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = colors.accentPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("圧縮中...", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("圧縮", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun ContextLegendRow(dotColor: Color, label: String, tokens: Int) {
    val colors = LocalMonolithColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(label, color = colors.textPrimary, fontSize = 12.sp)
        }
        Text(
            text = "$tokens",
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun rememberAnimatedDots(active: Boolean): String {
    var dotCount by remember(active) { mutableIntStateOf(1) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (true) {
            delay(450)
            dotCount = (dotCount % 3) + 1
        }
    }
    return if (active) ".".repeat(dotCount) else ""
}

@Composable
private fun StatusLineIndicator(statusText: String) {
    val colors = LocalMonolithColors.current
    val base = statusText.trimEnd('.', '…')
    val dots = rememberAnimatedDots(active = true)
    Text(
        text = "▶ $base$dots",
        color = colors.accentWarn,
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}

@Composable
private fun ChatInputBar(
    draftTextFlow: StateFlow<String>,
    onDraftTextChange: (String) -> Unit,
    isDictating: Boolean,
    hasPendingAttachment: Boolean,
    isGenerating: Boolean,
    llmReady: Boolean,
    isVoiceModeActive: Boolean,
    pendingDictationText: String?,
    hasAudioPermission: Boolean,
    onConsumeDictationText: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onToggleDictation: () -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onStopGeneration: () -> Unit,
    onSendMessage: (String) -> Unit,
    onToggleVoiceMode: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val draftText by draftTextFlow.collectAsState()
    var showAttachMenu by remember { mutableStateOf(false) }

    LaunchedEffect(pendingDictationText) {
        if (!pendingDictationText.isNullOrBlank()) {
            val next = if (draftText.isBlank()) pendingDictationText else "$draftText $pendingDictationText"
            onDraftTextChange(next)
            onConsumeDictationText()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Left Mic Button: Voice Dictation Mode
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(if (isDictating) colors.accentPrimary else colors.buttonSurface)
                .clickable {
                    if (!hasAudioPermission) {
                        onRequestAudioPermission()
                    } else {
                        onToggleDictation()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isDictating) Icons.Default.Stop else Icons.Default.Mic,
                contentDescription = "音声入力",
                tint = if (isDictating) colors.bg else colors.textPrimary,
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
                        if (hasPendingAttachment) colors.chipSelectedBg else colors.buttonSurface
                    )
                    .border(
                        1.dp,
                        if (hasPendingAttachment) colors.accentPrimary.copy(alpha = 0.6f) else Color.Transparent,
                        CircleShape
                    )
                    .clickable { showAttachMenu = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AttachFile,
                    contentDescription = "添付",
                    tint = if (hasPendingAttachment) colors.accentPrimary else colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            DropdownMenu(
                expanded = showAttachMenu,
                onDismissRequest = { showAttachMenu = false },
                modifier = Modifier.background(colors.surface)
            ) {
                DropdownMenuItem(
                    text = { Text("画像", color = colors.textPrimary, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(Icons.Default.Image, contentDescription = null, tint = colors.accentPrimary, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        showAttachMenu = false
                        onPickImage()
                    }
                )
                DropdownMenuItem(
                    text = { Text("ファイル", color = colors.textPrimary, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(Icons.Default.Description, contentDescription = null, tint = colors.accentSecondary, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        showAttachMenu = false
                        onPickFile()
                    }
                )
            }
        }

        OutlinedTextField(
            value = draftText,
            onValueChange = { onDraftTextChange(it) },
            modifier = Modifier.weight(1f),
            placeholder = { Text("入力...", color = colors.textSecondary, fontSize = 14.sp) },
            singleLine = false,
            maxLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary,
                focusedBorderColor = colors.accentPrimary,
                unfocusedBorderColor = colors.border,
                cursorColor = colors.accentPrimary
            ),
            shape = RoundedCornerShape(12.dp)
        )

        val hasDraftOrAttachment = draftText.isNotBlank() || hasPendingAttachment
        val canSend = llmReady && hasDraftOrAttachment
        if (isGenerating) {
            if (hasDraftOrAttachment) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (canSend) colors.accentPrimary else colors.buttonSurface)
                        .clickable(enabled = canSend) {
                            val toSend = draftText
                            onDraftTextChange("")
                            onSendMessage(toSend)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "キューに追加",
                        tint = if (canSend) colors.bg else colors.textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(colors.accentDanger.copy(alpha = 0.18f))
                    .border(1.dp, colors.accentDanger.copy(alpha = 0.6f), CircleShape)
                    .clickable { onStopGeneration() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Stop, contentDescription = "停止", tint = colors.accentDanger, modifier = Modifier.size(20.dp))
            }
        } else if (hasDraftOrAttachment) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (canSend) colors.accentPrimary else colors.buttonSurface)
                    .clickable(enabled = canSend) {
                        val toSend = draftText
                        onDraftTextChange("")
                        onSendMessage(toSend)
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "送信",
                    tint = if (canSend) colors.bg else colors.textSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (isVoiceModeActive) colors.accentSecondary else colors.buttonSurface)
                    .border(
                        1.dp,
                        if (isVoiceModeActive) colors.accentSecondary else colors.border,
                        CircleShape
                    )
                    .clickable {
                        if (!hasAudioPermission) {
                            onRequestAudioPermission()
                        } else {
                            onToggleVoiceMode()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = "リアルタイム会話",
                    tint = if (isVoiceModeActive) colors.bg else colors.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun ProfilerDialog(
    profiler: ProfilerSnapshot,
    resourceLimitMode: ResourceLimitMode,
    isGenerating: Boolean,
    onRefresh: () -> Unit,
    onSelectLimitMode: (ResourceLimitMode) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalMonolithColors.current
    LaunchedEffect(Unit) {
        while (true) {
            onRefresh()
            kotlinx.coroutines.delay(1500L)
        }
    }

    val usedRamMb = (profiler.totalRamMb - profiler.availRamMb).coerceAtLeast(0)
    val ramRatio = if (profiler.totalRamMb > 0) (usedRamMb.toFloat() / profiler.totalRamMb.toFloat()).coerceIn(0f, 1f) else 0f

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textPrimary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("PROFILER", fontSize = 14.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                if (profiler.isThrottled) {
                    Text(
                        text = "ECO",
                        color = colors.accentPrimary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.chipSelectedBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (isGenerating) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp, color = colors.accentPrimary)
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProfilerMetricCard(
                        label = "TTFT",
                        value = profiler.ttftMs?.let { String.format(Locale.US, "%.2fs", it / 1000f) } ?: "-",
                        modifier = Modifier.weight(1f)
                    )
                    ProfilerMetricCard(
                        label = "SPEED",
                        value = if (profiler.tokensPerSec > 0f) String.format(Locale.US, "%.1f t/s", profiler.tokensPerSec) else "-",
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val appRamStr = if (profiler.appRamMb >= 1024) {
                        String.format(Locale.US, "%.2f GB", profiler.appRamMb / 1024f)
                    } else {
                        "${profiler.appRamMb} MB"
                    }
                    ProfilerMetricCard(
                        label = "APP RAM",
                        value = appRamStr,
                        modifier = Modifier.weight(1f)
                    )
                    ProfilerMetricCard(
                        label = "THERMAL",
                        value = profiler.thermalLabel,
                        modifier = Modifier.weight(1f)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("FREE RAM", color = colors.textSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text(
                            text = String.format(Locale.US, "%.1f / %.1f GB", profiler.availRamMb / 1024f, profiler.totalRamMb / 1024f),
                            color = if (profiler.isLowMemory) colors.accentDanger else colors.textPrimary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    val totalF = profiler.totalRamMb.coerceAtLeast(1).toFloat()
                    val appClampedMb = profiler.appRamMb.coerceIn(0, usedRamMb)
                    val otherUsedMb = (usedRamMb - appClampedMb).coerceAtLeast(0)
                    val appFrac = (appClampedMb / totalF).coerceIn(0f, 1f)
                    val otherFrac = (otherUsedMb / totalF).coerceIn(0f, (1f - appFrac).coerceAtLeast(0f))
                    val freeFrac = (1f - appFrac - otherFrac).coerceAtLeast(0f)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.border)
                    ) {
                        if (appFrac > 0.002f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .weight(appFrac)
                                    .background(if (profiler.isLowMemory) colors.accentDanger else colors.accentPrimary)
                            )
                        }
                        if (otherFrac > 0.002f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .weight(otherFrac)
                                    .background(colors.textSecondary.copy(alpha = 0.45f))
                            )
                        }
                        if (freeFrac > 0.002f) {
                            Spacer(modifier = Modifier.weight(freeFrac))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (profiler.isLowMemory) colors.accentDanger else colors.accentPrimary)
                            )
                            Text(
                                text = String.format(Locale.US, "APP %.1fG", appClampedMb / 1024f),
                                color = colors.accentPrimary,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(colors.textSecondary.copy(alpha = 0.45f))
                            )
                            Text(
                                text = String.format(Locale.US, "OTHER %.1fG", otherUsedMb / 1024f),
                                color = colors.textSecondary,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
                if (profiler.appRssMb > 0 || profiler.appGpuRamMb > 0) {
                    val rssStr = if (profiler.appRssMb >= 1024) String.format(Locale.US, "%.2fG", profiler.appRssMb / 1024f) else "${profiler.appRssMb}M"
                    val gpuStr = if (profiler.appGpuRamMb >= 1024) String.format(Locale.US, "%.2fG", profiler.appGpuRamMb / 1024f) else "${profiler.appGpuRamMb}M"
                    Text(
                        text = "RSS: $rssStr · GPU/GFX: $gpuStr",
                        color = colors.textSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (profiler.lastOutputTokens > 0) {
                    Text(
                        text = "LAST: ${profiler.lastOutputTokens} tok · ${String.format(Locale.US, "%.1fs", profiler.lastDurationMs / 1000f)}",
                        color = colors.textSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                HorizontalDivider(color = colors.border, thickness = 1.dp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("RESOURCE LIMIT", color = colors.textSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ResourceLimitMode.entries.forEach { mode ->
                            val selected = resourceLimitMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.chipSelectedBg else colors.card)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentPrimary else colors.border,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onSelectLimitMode(mode) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) colors.accentPrimary else colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる", color = colors.accentPrimary)
            }
        }
    )
}

@Composable
private fun ProfilerMetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalMonolithColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.card)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, color = colors.textSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
        Text(value, color = colors.textPrimary, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}
