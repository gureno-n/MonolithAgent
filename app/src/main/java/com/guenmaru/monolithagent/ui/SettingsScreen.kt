package com.guenmaru.monolithagent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.os.Environment
import java.io.File
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guenmaru.monolithagent.data.AppThemeMode
import com.guenmaru.monolithagent.data.LlmProvider
import com.guenmaru.monolithagent.data.LocalRagMode
import com.guenmaru.monolithagent.data.RemoteEndpointPreset
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.audio.IrodoriTtsEngine
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.schedule.ScheduleManager
import com.guenmaru.monolithagent.schedule.ScheduledTask
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    state: MonolithUiState,
    hasAllFilesAccess: Boolean,
    onBack: () -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectContextTokens: (Int) -> Unit,
    onToggleAutoCompact: (Boolean) -> Unit,
    onSelectLocalRagMode: (LocalRagMode) -> Unit,
    onRebuildRagIndex: () -> Unit,
    onSelectTtsEngineMode: (TtsEngineMode) -> Unit,
    onSelectSpeakerId: (Int) -> Unit,
    onSelectIrodoriVoice: (String) -> Unit,
    onChangeSpeechRate: (Float) -> Unit,
    onTestSpeakTts: () -> Unit,
    onCaptureIrodoriVoice: () -> Unit,
    onSaveSystemPrompt: (String) -> Unit,
    onSaveMemoryFolderPath: (String) -> Unit,
    onSaveSkillsFolderPath: (String) -> Unit,
    onSaveModelsFolderPath: (String) -> Unit,
    onSaveExportFolderPath: (String) -> Unit,
    onSaveArchiveFolderPath: (String) -> Unit,
    onResetSystemPrompt: () -> Unit,
    onToggleTool: (String, Boolean) -> Unit,
    onSetAllTools: (Boolean) -> Unit,
    onAddScheduledTask: (name: String, prompt: String, intervalMin: Long) -> Unit,
    onUpdateScheduledTask: (taskId: String, name: String, prompt: String, intervalMin: Long) -> Unit,
    onToggleScheduledTask: (String, Boolean) -> Unit,
    onDeleteScheduledTask: (String) -> Unit,
    onRunScheduledTaskNow: (String) -> Unit,
    onSaveRemoteConfig: (String, String) -> Unit,
    onSelectRemotePreset: (String) -> Unit,
    onAddRemotePreset: (String, String, String) -> Unit,
    onDeleteRemotePreset: (String) -> Unit,
    onFetchRemoteModels: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRescanModels: () -> Unit
) {
    val colors = LocalMonolithColors.current
    var promptDraft by remember(state.systemPrompt) { mutableStateOf(state.systemPrompt) }
    var memoryPathDraft by remember(state.memoryFolderPath) { mutableStateOf(state.memoryFolderPath) }
    var skillsPathDraft by remember(state.skillsFolderPath) { mutableStateOf(state.skillsFolderPath) }
    var modelsPathDraft by remember(state.modelsFolderPath) { mutableStateOf(state.modelsFolderPath) }
    var exportPathDraft by remember(state.exportFolderPath) { mutableStateOf(state.exportFolderPath) }
    var archivePathDraft by remember(state.archiveFolderPath) { mutableStateOf(state.archiveFolderPath) }
    var remoteUrlDraft by remember(state.remoteBaseUrl, state.activeRemotePresetId) { mutableStateOf(state.remoteBaseUrl) }
    var remoteApiKeyDraft by remember(state.remoteApiKey, state.activeRemotePresetId) { mutableStateOf(state.remoteApiKey) }
    val isRemoteModel = state.availableModels.firstOrNull { it.id == state.selectedModelId }?.provider == LlmProvider.REMOTE
    var showAddPresetDialog by remember { mutableStateOf(false) }
    var showAddScheduleDialog by remember { mutableStateOf(false) }
    var editingScheduleTask by remember { mutableStateOf<ScheduledTask?>(null) }

    val promptTokens = remember(promptDraft) { ToolCatalog.estimateTextTokens(promptDraft) }
    val toolsTokens = remember(state.enabledToolIds) { ToolCatalog.estimateToolsTokens(state.enabledToolIds) }

    val context = LocalContext.current
    var hasTermuxPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, "com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED
        )
    }
    val termuxPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasTermuxPermission = granted }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    Surface(modifier = Modifier.fillMaxSize(), color = colors.bg) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る", tint = colors.textPrimary)
                }
                Text(
                    text = "設定",
                    color = colors.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            HorizontalDivider(color = colors.border, thickness = 1.dp)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Theme Selector
                SettingsSectionCard(title = "テーマ") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (mode in AppThemeMode.entries) {
                            val selected = state.themeMode == mode
                            val preview = paletteFor(mode)
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.chipSelectedBg else colors.bg)
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) colors.accentPrimary else colors.border,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onSelectThemeMode(mode) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                // Swatch dots
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(preview.bg)
                                        .border(1.dp, preview.textSecondary, CircleShape)
                                )
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(preview.accentPrimary)
                                )
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(preview.accentSecondary)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = mode.label,
                                    color = if (selected) colors.textPrimary else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // 2. Context & Usage Graph
                SettingsSectionCard(title = "コンテキスト") {
                    val contextChoices = if (isRemoteModel) {
                        listOf(8192 to "8K", 16384 to "16K", 32768 to "32K", 65536 to "64K")
                    } else {
                        listOf(4096 to "4K", 8192 to "8K", 16384 to "16K")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for ((tokens, label) in contextChoices) {
                            ChoiceChipBox(
                                label = label,
                                selected = state.maxContextTokens == tokens,
                                accent = colors.accentPrimary,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectContextTokens(tokens) }
                            )
                        }
                    }

                    ContextUsageBar(
                        promptTokens = promptTokens,
                        toolsTokens = toolsTokens,
                        maxTokens = state.maxContextTokens
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "自動圧縮 (80%)",
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Switch(
                            checked = state.autoCompactEnabled,
                            onCheckedChange = onToggleAutoCompact,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = colors.bg,
                                checkedTrackColor = colors.accentSecondary
                            )
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = state.llmBackend,
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        OutlinedButton(
                            onClick = onRescanModels,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp), tint = colors.accentPrimary)
                            Spacer(Modifier.width(5.dp))
                            Text("再読込", color = colors.accentPrimary, fontSize = 12.sp)
                        }
                    }
                }

                // Remote LLM (Ollama / OpenAI-compatible)
                SettingsSectionCard(title = "Remote") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.remotePresets.forEach { preset ->
                            val selected = preset.id == state.activeRemotePresetId
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.accentPrimary.copy(alpha = 0.22f) else colors.bg)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentPrimary else colors.border,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onSelectRemotePreset(preset.id) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = preset.name,
                                    color = if (selected) colors.accentPrimary else colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                                if (selected && state.remotePresets.size > 1) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "削除",
                                        tint = colors.textSecondary,
                                        modifier = Modifier
                                            .size(13.dp)
                                            .clickable { onDeleteRemotePreset(preset.id) }
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.bg)
                                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                                .clickable { showAddPresetDialog = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+",
                                color = colors.accentSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    val connColor = when (state.remoteConnected) {
                        true -> colors.accentSecondary
                        false -> colors.accentDanger
                        null -> colors.border
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(connColor)
                        )
                        OutlinedTextField(
                            value = remoteUrlDraft,
                            onValueChange = { remoteUrlDraft = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    "http://192.168.1.10:11434",
                                    color = colors.textSecondary.copy(alpha = 0.5f),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            },
                            modifier = Modifier.weight(1f),
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = colors.textPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accentPrimary,
                                unfocusedBorderColor = colors.border,
                                cursorColor = colors.accentPrimary
                            ),
                            shape = RoundedCornerShape(8.dp)
                        )
                    }
                    OutlinedTextField(
                        value = remoteApiKeyDraft,
                        onValueChange = { remoteApiKeyDraft = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = {
                            Text(
                                "API Key",
                                color = colors.textSecondary.copy(alpha = 0.5f),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentPrimary,
                            unfocusedBorderColor = colors.border,
                            cursorColor = colors.accentPrimary
                        ),
                        shape = RoundedCornerShape(8.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { onSaveRemoteConfig(remoteUrlDraft, remoteApiKeyDraft) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accentPrimary,
                                contentColor = colors.bg
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("保存", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            enabled = !state.isFetchingRemoteModels,
                            onClick = {
                                onSaveRemoteConfig(remoteUrlDraft, remoteApiKeyDraft)
                                onFetchRemoteModels()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (state.isFetchingRemoteModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accentSecondary
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = colors.accentSecondary
                                )
                                Spacer(Modifier.width(5.dp))
                                val countSuffix = if (state.discoveredRemoteModels.isNotEmpty()) " (${state.discoveredRemoteModels.size})" else ""
                                Text("取得$countSuffix", color = colors.accentSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Storage Paths (Memory / Share Export / Compaction Archive)
                SettingsSectionCard(title = "保存先") {
                    FolderPathSettingRow(
                        label = "Memory",
                        value = memoryPathDraft,
                        onValueChange = { memoryPathDraft = it },
                        onSave = { onSaveMemoryFolderPath(memoryPathDraft) }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f), thickness = 1.dp)
                    FolderPathSettingRow(
                        label = "Skills",
                        value = skillsPathDraft,
                        onValueChange = { skillsPathDraft = it },
                        onSave = { onSaveSkillsFolderPath(skillsPathDraft) }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f), thickness = 1.dp)
                    FolderPathSettingRow(
                        label = "Models",
                        value = modelsPathDraft,
                        onValueChange = { modelsPathDraft = it },
                        onSave = { onSaveModelsFolderPath(modelsPathDraft) }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f), thickness = 1.dp)
                    FolderPathSettingRow(
                        label = "共有ログ",
                        value = exportPathDraft,
                        onValueChange = { exportPathDraft = it },
                        onSave = { onSaveExportFolderPath(exportPathDraft) }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.6f), thickness = 1.dp)
                    FolderPathSettingRow(
                        label = "圧縮アーカイブ",
                        value = archivePathDraft,
                        onValueChange = { archivePathDraft = it },
                        onSave = { onSaveArchiveFolderPath(archivePathDraft) }
                    )
                }

                // 3. TTS
                SettingsSectionCard(title = "TTS") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (mode in TtsEngineMode.entries) {
                            ChoiceChipBox(
                                label = mode.label,
                                selected = state.ttsEngineMode == mode,
                                accent = colors.accentSecondary,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectTtsEngineMode(mode) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("速度", color = colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = String.format(Locale.US, "%.2fx", state.ttsSpeechRate),
                            color = colors.accentSecondary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Slider(
                        value = state.ttsSpeechRate,
                        onValueChange = onChangeSpeechRate,
                        valueRange = 0.7f..1.6f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accentSecondary,
                            activeTrackColor = colors.accentSecondary
                        )
                    )

                    if (state.ttsEngineMode == TtsEngineMode.KOKORO) {
                        val jpSpeakers = listOf(
                            37 to "alpha",
                            38 to "gon",
                            39 to "nezumi",
                            40 to "tebu",
                            41 to "kumo"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for ((sid, label) in jpSpeakers) {
                                ChoiceChipBox(
                                    label = "$sid:$label",
                                    selected = state.ttsSpeakerId == sid,
                                    accent = colors.accentSecondary,
                                    onClick = { onSelectSpeakerId(sid) }
                                )
                            }
                        }
                    } else if (state.ttsEngineMode == TtsEngineMode.IRODORI) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for ((voiceKey, label) in state.irodoriVoiceOptions) {
                                ChoiceChipBox(
                                    label = label,
                                    selected = state.irodoriVoice == voiceKey,
                                    accent = colors.accentSecondary,
                                    onClick = { onSelectIrodoriVoice(voiceKey) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onTestSpeakTts,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.voiceBarBg,
                                contentColor = colors.accentSecondary
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("テスト", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (state.ttsEngineMode == TtsEngineMode.IRODORI && state.irodoriVoice == "none") {
                            OutlinedButton(
                                enabled = !state.isCapturingIrodoriVoice,
                                onClick = onCaptureIrodoriVoice,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                if (state.isCapturingIrodoriVoice) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accentSecondary
                                    )
                                } else {
                                    Text("固定", color = colors.accentSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    if (state.statusBanner.isNotBlank()) {
                        Text(
                            text = state.statusBanner,
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2
                        )
                    }
                }

                // 4. System Prompt
                SettingsSectionCard(title = "プロンプト") {
                    OutlinedTextField(
                        value = promptDraft,
                        onValueChange = { promptDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentPrimary,
                            unfocusedBorderColor = colors.border,
                            cursorColor = colors.accentPrimary
                        ),
                        shape = RoundedCornerShape(8.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onResetSystemPrompt() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("初期化", color = colors.textSecondary, fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onSaveSystemPrompt(promptDraft) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accentPrimary,
                                contentColor = colors.bg
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("保存", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // 5. Tools ON/OFF + Live Mini Context Graph
                SettingsSectionCard(
                    title = "ツール (${state.enabledToolIds.size}/${ToolCatalog.all.size})"
                ) {
                    ContextUsageBar(
                        promptTokens = promptTokens,
                        toolsTokens = toolsTokens,
                        maxTokens = state.maxContextTokens,
                        compact = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onSetAllTools(true) }) {
                            Text("全ON", color = colors.accentPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                        TextButton(onClick = { onSetAllTools(false) }) {
                            Text("全OFF", color = colors.accentWarn, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    HorizontalDivider(color = colors.border, thickness = 1.dp)
                    for (tool in ToolCatalog.all) {
                        val enabled = tool.id in state.enabledToolIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tool.displayName,
                                    color = if (enabled) colors.textPrimary else colors.textSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${tool.id} · ~${tool.estimatedTokens}t",
                                    color = colors.textSecondary.copy(alpha = 0.75f),
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { onToggleTool(tool.id, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.bg,
                                    checkedTrackColor = colors.accentSecondary
                                )
                            )
                        }
                    }
                }

                // 5.5 Local RAG (EmbeddingGemma 2)
                SettingsSectionCard(title = "ローカルRAG") {
                    val embReady = state.inventory?.isEmbeddingReady == true
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (embReady) "EmbeddingGemma 2: OK" else "未配置",
                                color = if (embReady) colors.accentSecondary else colors.textSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${state.ragFileCount}ファイル · ${state.ragChunkCount}チャンク",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1
                            )
                        }
                        IconButton(
                            onClick = onRebuildRagIndex,
                            enabled = embReady && !state.isRagIndexing,
                            modifier = Modifier.size(34.dp)
                        ) {
                            if (state.isRagIndexing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accentPrimary
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "再構築",
                                    modifier = Modifier.size(18.dp),
                                    tint = if (embReady) colors.accentPrimary else colors.textSecondary
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LocalRagMode.entries.forEach { mode ->
                            val selected = state.localRagMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) colors.accentPrimary.copy(alpha = 0.22f) else colors.bg)
                                    .border(
                                        1.dp,
                                        if (selected) colors.accentPrimary else colors.border,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onSelectLocalRagMode(mode) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) colors.accentPrimary else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                // 6. Periodic Tasks
                SettingsSectionCard(title = "定期実行 (${state.scheduledTasks.size})") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showAddScheduleDialog = true },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.chipSelectedBg,
                                contentColor = colors.accentPrimary
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("追加", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            OutlinedButton(
                                onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("通知", color = colors.textSecondary, fontSize = 11.sp)
                            }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !ScheduleManager.canScheduleExactAlarms(context)) {
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    runCatching { context.startActivity(intent) }
                                },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("アラーム", color = colors.accentWarn, fontSize = 11.sp)
                            }
                        }
                    }

                    if (state.scheduledTasks.isNotEmpty()) {
                        val fmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN) }
                        for (task in state.scheduledTasks) {
                            ScheduleTaskRow(
                                task = task,
                                fmt = fmt,
                                onToggle = { onToggleScheduledTask(task.id, it) },
                                onEdit = { editingScheduleTask = task },
                                onRunNow = { onRunScheduledTaskNow(task.id) },
                                onDelete = { onDeleteScheduledTask(task.id) }
                            )
                        }
                    }
                }

                // 7. System / Permissions
                SettingsSectionCard(title = "システム") {
                    val inv = state.inventory
                    Text(
                        text = "LLM:${if (inv?.isLlmReady == true) "OK" else "-"}  RAG:${if (inv?.isEmbeddingReady == true) "OK" else "-"}  VAD:${if (inv?.isVadReady == true) "OK" else "-"}  STT:${if (inv?.isSttReady == true) "OK" else "-"}  TTS:${if (state.androidTtsReady) "OK" else "-"}",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (!hasAllFilesAccess) {
                        Button(
                            onClick = onRequestAllFilesAccess,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accentWarn,
                                contentColor = colors.bg
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("ストレージ権限", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text(
                            text = "STORAGE: OK   TERMUX: ${if (hasTermuxPermission) "OK" else "OFF"}",
                            color = if (hasTermuxPermission) colors.accentSecondary else colors.accentWarn,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (!hasTermuxPermission) {
                        OutlinedButton(
                            onClick = { termuxPermLauncher.launch("com.termux.permission.RUN_COMMAND") },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Termux権限", color = colors.accentPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    if (showAddPresetDialog) {
        var newName by remember { mutableStateOf("") }
        var newUrl by remember { mutableStateOf("http://127.0.0.1:8080/v1") }
        var newKey by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddPresetDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            title = { Text("Remoteプリセット", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        placeholder = { Text("名前 (例: MobiInfer / Colab)", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        singleLine = true,
                        placeholder = { Text("http://127.0.0.1:8080/v1", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newKey,
                        onValueChange = { newKey = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("API Key", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAddRemotePreset(newName, newUrl, newKey)
                        showAddPresetDialog = false
                    },
                    enabled = newUrl.isNotBlank()
                ) {
                    Text("追加", color = colors.accentPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPresetDialog = false }) {
                    Text("キャンセル", color = colors.textSecondary)
                }
            }
        )
    }

    if (showAddScheduleDialog) {
        AddScheduleDialog(
            onConfirm = { name, prompt, interval ->
                onAddScheduledTask(name, prompt, interval)
                showAddScheduleDialog = false
            },
            onDismiss = { showAddScheduleDialog = false }
        )
    }
    editingScheduleTask?.let { target ->
        AddScheduleDialog(
            initialTask = target,
            onConfirm = { name, prompt, interval ->
                onUpdateScheduledTask(target.id, name, prompt, interval)
                editingScheduleTask = null
            },
            onDismiss = { editingScheduleTask = null }
        )
    }
}

@Composable
private fun ContextUsageBar(
    promptTokens: Int,
    toolsTokens: Int,
    maxTokens: Int,
    compact: Boolean = false
) {
    val colors = LocalMonolithColors.current
    val safeMax = maxTokens.coerceAtLeast(1)
    val usedTotal = (promptTokens + toolsTokens).coerceAtMost(safeMax)
    val freeTokens = (safeMax - usedTotal).coerceAtLeast(0)
    val usedPercent = ((usedTotal.toFloat() / safeMax.toFloat()) * 100f).toInt().coerceIn(0, 100)

    val targetPromptRatio = (promptTokens.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)
    val targetToolsRatio = (toolsTokens.toFloat() / safeMax.toFloat()).coerceIn(0f, (1f - targetPromptRatio).coerceAtLeast(0f))

    val animPromptRatio by animateFloatAsState(
        targetValue = targetPromptRatio,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "promptRatio"
    )
    val animToolsRatio by animateFloatAsState(
        targetValue = targetToolsRatio,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "toolsRatio"
    )

    val pctColor = when {
        usedPercent >= 75 -> colors.accentDanger
        usedPercent >= 50 -> colors.accentWarn
        else -> colors.accentSecondary
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
        // Horizontal stacked bar
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 10.dp else 14.dp)
                .clip(RoundedCornerShape(999.dp))
                .border(1.dp, colors.border, RoundedCornerShape(999.dp))
        ) {
            val w = size.width
            val h = size.height
            val r = CornerRadius(h / 2f, h / 2f)

            // Free track background
            drawRoundRect(
                color = colors.bg,
                topLeft = Offset.Zero,
                size = Size(w, h),
                cornerRadius = r
            )

            // Prompt segment
            val promptW = (w * animPromptRatio).coerceAtLeast(if (promptTokens > 0) 4f else 0f)
            if (promptW > 0f) {
                drawRect(
                    color = colors.accentPrimary,
                    topLeft = Offset.Zero,
                    size = Size(promptW.coerceAtMost(w), h)
                )
            }

            // Tools segment
            val toolsW = (w * animToolsRatio).coerceAtLeast(if (toolsTokens > 0) 4f else 0f)
            if (toolsW > 0f && promptW < w) {
                drawRect(
                    color = colors.accentWarn,
                    topLeft = Offset(promptW, 0f),
                    size = Size(toolsW.coerceAtMost(w - promptW), h)
                )
            }
        }

        // Compact color legend
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LegendDot(color = colors.accentPrimary, label = "プロンプト $promptTokens")
                LegendDot(color = colors.accentWarn, label = "ツール $toolsTokens")
                if (!compact) {
                    LegendDot(color = colors.border, label = "空き $freeTokens")
                }
            }
            Text(
                text = "${usedPercent}%",
                color = pctColor,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    val colors = LocalMonolithColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val colors = LocalMonolithColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        content()
    }
}

@Composable
private fun ChoiceChipBox(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalMonolithColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) colors.chipSelectedBg else colors.bg)
            .border(1.dp, if (selected) accent else colors.border, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) accent else colors.textSecondary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ScheduleTaskRow(
    task: ScheduledTask,
    fmt: SimpleDateFormat,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRunNow: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalMonolithColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.card)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            .clickable { onEdit() }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(task.name, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                val nextStr = if (task.enabled && task.nextRunAtMs > 0L) " · 次:${fmt.format(Date(task.nextRunAtMs))}" else ""
                Text(
                    text = "${formatInterval(task.intervalMinutes)} · ${task.lastStatus}" +
                        (if (task.lastRunAtMs > 0L) " (${fmt.format(Date(task.lastRunAtMs))})" else "") +
                        nextStr,
                    color = colors.textSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Edit, contentDescription = "編集", tint = colors.accentPrimary, modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onRunNow, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.PlayArrow, contentDescription = "実行", tint = colors.accentSecondary, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "削除", tint = colors.textSecondary, modifier = Modifier.size(17.dp))
            }
            Switch(
                checked = task.enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(checkedThumbColor = colors.bg, checkedTrackColor = colors.accentSecondary)
            )
        }
        Text(task.prompt, color = colors.textSecondary, fontSize = 11.sp, maxLines = 2)
        if (task.lastOutputPreview.isNotBlank()) {
            Text(
                text = task.lastOutputPreview,
                color = colors.accentPrimary.copy(alpha = 0.85f),
                fontSize = 10.sp,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun AddScheduleDialog(
    initialTask: ScheduledTask? = null,
    onConfirm: (name: String, prompt: String, intervalMin: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalMonolithColors.current
    var name by remember(initialTask?.id) { mutableStateOf(initialTask?.name ?: "") }
    var prompt by remember(initialTask?.id) { mutableStateOf(initialTask?.prompt ?: "") }
    val intervals = listOf(15L to "15m", 30L to "30m", 60L to "1h", 180L to "3h", 360L to "6h", 720L to "12h", 1440L to "24h")
    var selectedInterval by remember(initialTask?.id) { mutableStateOf(initialTask?.intervalMinutes ?: 60L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        title = { Text(if (initialTask != null) "定期実行を編集" else "定期実行", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名前", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedBorderColor = colors.accentPrimary,
                        unfocusedBorderColor = colors.border
                    )
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("プロンプト", fontSize = 12.sp) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedBorderColor = colors.accentPrimary,
                        unfocusedBorderColor = colors.border
                    )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for ((mins, label) in intervals) {
                        ChoiceChipBox(
                            label = label,
                            selected = selectedInterval == mins,
                            accent = colors.accentSecondary,
                            onClick = { selectedInterval = mins }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = prompt.isNotBlank(),
                onClick = { onConfirm(name, prompt, selectedInterval) }
            ) {
                Text(if (initialTask != null) "保存" else "追加", color = colors.accentPrimary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = colors.textSecondary)
            }
        }
    )
}

private fun formatInterval(minutes: Long): String {
    return if (minutes >= 60L && minutes % 60L == 0L) "${minutes / 60L}h" else "${minutes}m"
}

@Composable
private fun FolderPathSettingRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSave: () -> Unit
) {
    val colors = LocalMonolithColors.current
    val resolvedDir = remember(value) {
        val trimmed = value.trim()
        if (trimmed.startsWith("/")) File(trimmed)
        else File(Environment.getExternalStorageDirectory(), trimmed)
    }
    val exists = resolvedDir.exists() && resolvedDir.isDirectory

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (exists) colors.accentSecondary else colors.accentWarn)
            )
            Text(
                text = label,
                color = colors.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                modifier = Modifier.weight(1f),
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentPrimary,
                    unfocusedBorderColor = colors.border,
                    cursorColor = colors.accentPrimary
                ),
                shape = RoundedCornerShape(8.dp)
            )
            Button(
                onClick = onSave,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.bg
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("保存", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
