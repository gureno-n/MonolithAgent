package com.guenmaru.monolithagent.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.schedule.ScheduledTask
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BgDark = Color(0xFF0B0E14)
private val PanelDark = Color(0xFF141A24)
private val CardDark = Color(0xFF101928)
private val HairBorder = Color(0xFF283244)
private val TxtPrimary = Color(0xFFF1F5F9)
private val TxtSecondary = Color(0xFF94A3B8)
private val SkyAccent = Color(0xFF38BDF8)
private val TealAccent = Color(0xFF2DD4BF)
private val WarnAccent = Color(0xFFFBBF24)

@Composable
fun SettingsScreen(
    state: MonolithUiState,
    hasAllFilesAccess: Boolean,
    onBack: () -> Unit,
    onSelectContextTokens: (Int) -> Unit,
    onSelectTtsEngineMode: (TtsEngineMode) -> Unit,
    onSelectSpeakerId: (Int) -> Unit,
    onChangeSpeechRate: (Float) -> Unit,
    onTestSpeakTts: () -> Unit,
    onSaveSystemPrompt: (String) -> Unit,
    onResetSystemPrompt: () -> Unit,
    onToggleTool: (String, Boolean) -> Unit,
    onSetAllTools: (Boolean) -> Unit,
    onAddScheduledTask: (name: String, prompt: String, intervalMin: Long) -> Unit,
    onToggleScheduledTask: (String, Boolean) -> Unit,
    onDeleteScheduledTask: (String) -> Unit,
    onRunScheduledTaskNow: (String) -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onRescanModels: () -> Unit
) {
    var promptDraft by remember(state.systemPrompt) { mutableStateOf(state.systemPrompt) }
    var showAddScheduleDialog by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    Surface(modifier = Modifier.fillMaxSize(), color = BgDark) {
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
                    .background(PanelDark)
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る", tint = TxtPrimary)
                }
                Text(
                    text = "設定",
                    color = TxtPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            HorizontalDivider(color = HairBorder, thickness = 1.dp)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. LLM & Context
                SettingsSectionCard(title = "LLM・コンテキスト設定") {
                    val contextChoices = listOf(4096 to "4K", 8192 to "8K", 16384 to "16K")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for ((tokens, label) in contextChoices) {
                            val selected = state.maxContextTokens == tokens
                            ChoiceChipBox(
                                label = label,
                                selected = selected,
                                accent = SkyAccent,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectContextTokens(tokens) }
                            )
                        }
                    }
                    Text(
                        text = "現在のバックエンド: ${state.llmBackend} / 変更するとLLMを再初期化します。",
                        color = TxtSecondary,
                        fontSize = 11.sp
                    )
                    OutlinedButton(
                        onClick = onRescanModels,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = SkyAccent)
                        Spacer(Modifier.width(6.dp))
                        Text("モデルを再スキャン・再初期化", color = SkyAccent, fontSize = 12.sp)
                    }
                }

                // 2. Voice / TTS Settings
                SettingsSectionCard(title = "音声・TTS設定") {
                    Text("TTS エンジン", color = TxtPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (mode in TtsEngineMode.entries) {
                            ChoiceChipBox(
                                label = mode.label,
                                selected = state.ttsEngineMode == mode,
                                accent = TealAccent,
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectTtsEngineMode(mode) }
                            )
                        }
                    }
                    Text(
                        text = if (state.ttsEngineMode == TtsEngineMode.ANDROID)
                            "Android標準TTS (${if (state.androidTtsReady) "準備完了" else "初期化中"}) — 日本語読み上げが安定して動作します。"
                        else
                            "Kokoro ONNX (ローカルモデル)。合成できない場合は自動でAndroid標準TTSへフォールバックします。",
                        color = TxtSecondary,
                        fontSize = 11.sp
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("読み上げ速度", color = TxtPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = String.format(Locale.US, "%.2fx", state.ttsSpeechRate),
                            color = TealAccent,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Slider(
                        value = state.ttsSpeechRate,
                        onValueChange = onChangeSpeechRate,
                        valueRange = 0.7f..1.6f,
                        colors = SliderDefaults.colors(thumbColor = TealAccent, activeTrackColor = TealAccent)
                    )

                    if (state.ttsEngineMode == TtsEngineMode.KOKORO) {
                        val jpSpeakers = listOf(
                            37 to "alpha(女)",
                            38 to "gon(女)",
                            39 to "nezumi(女)",
                            40 to "tebu(女)",
                            41 to "kumo(男)"
                        )
                        Text("Kokoro 日本語話者 (sid)", color = TxtPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
                                    accent = TealAccent,
                                    onClick = { onSelectSpeakerId(sid) }
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onTestSpeakTts,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F242A), contentColor = TealAccent),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Icon(Icons.Default.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("TTS テスト再生", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // 3. System Prompt Editor
                SettingsSectionCard(title = "システムプロンプト") {
                    OutlinedTextField(
                        value = promptDraft,
                        onValueChange = { promptDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = TxtPrimary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SkyAccent,
                            unfocusedBorderColor = HairBorder,
                            cursorColor = SkyAccent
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
                            Text("デフォルトに戻す", color = TxtSecondary, fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onSaveSystemPrompt(promptDraft) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = SkyAccent, contentColor = BgDark),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("保存して反映", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // 4. Individual Tool ON/OFF (Context Saving)
                SettingsSectionCard(
                    title = "ツール個別 ON/OFF（${state.enabledToolIds.size} / ${ToolCatalog.all.size} 有効）"
                ) {
                    Text(
                        text = "不要なツールを OFF にすると、LiteRT-LM のプロンプトからツール定義が除外されコンテキストを節約できます。",
                        color = TxtSecondary,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onSetAllTools(true) }) {
                            Text("すべてON", color = SkyAccent, fontSize = 11.sp)
                        }
                        TextButton(onClick = { onSetAllTools(false) }) {
                            Text("すべてOFF", color = WarnAccent, fontSize = 11.sp)
                        }
                    }
                    HorizontalDivider(color = HairBorder, thickness = 1.dp)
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
                                    text = "${tool.displayName} (${tool.id})",
                                    color = if (enabled) TxtPrimary else TxtSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${tool.category} · ${tool.description}",
                                    color = TxtSecondary.copy(alpha = 0.8f),
                                    fontSize = 10.sp
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { onToggleTool(tool.id, it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = BgDark,
                                    checkedTrackColor = TealAccent
                                )
                            )
                        }
                    }
                }

                // 5. Periodic Execution Tasks
                SettingsSectionCard(title = "定期実行タスク (${state.scheduledTasks.size}件)") {
                    Text(
                        text = "指定間隔ごとにバックグラウンドで Gemma 4 を自動実行し、結果をチャット履歴と通知へ保存します。",
                        color = TxtSecondary,
                        fontSize = 11.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showAddScheduleDialog = true },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A2940), contentColor = SkyAccent),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("定期タスクを追加", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            OutlinedButton(
                                onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("通知許可", color = TxtSecondary, fontSize = 11.sp)
                            }
                        }
                    }

                    if (state.scheduledTasks.isEmpty()) {
                        Text(
                            text = "登録済みの定期タスクはありません。",
                            color = TxtSecondary.copy(alpha = 0.7f),
                            fontSize = 11.sp
                        )
                    } else {
                        val fmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.JAPAN) }
                        for (task in state.scheduledTasks) {
                            ScheduleTaskRow(
                                task = task,
                                fmt = fmt,
                                onToggle = { onToggleScheduledTask(task.id, it) },
                                onRunNow = { onRunScheduledTaskNow(task.id) },
                                onDelete = { onDeleteScheduledTask(task.id) }
                            )
                        }
                    }
                }

                // 6. Permissions & Model Status
                SettingsSectionCard(title = "権限・モデル状態") {
                    val inv = state.inventory
                    Text(
                        text = "LLM: ${if (inv?.isLlmReady == true) "配置済み" else "未配置"} / VAD: ${if (inv?.isVadReady == true) "OK" else "未"} / STT: ${if (inv?.isSttReady == true) "OK" else "未"} / Kokoro: ${if (inv?.isTtsReady == true) "OK" else "未"}",
                        color = TxtSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (!hasAllFilesAccess) {
                        Button(
                            onClick = onRequestAllFilesAccess,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = WarnAccent, contentColor = BgDark),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("全ファイルアクセス権限を許可", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text("内部ストレージ権限: 許可済み (/storage/emulated/0)", color = TealAccent, fontSize = 11.sp)
                    }
                    inv?.llmModelFile?.parentFile?.absolutePath?.let { path ->
                        Text(
                            text = "モデルディレクトリ: $path",
                            color = TxtSecondary.copy(alpha = 0.65f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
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
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelDark)
            .border(1.dp, HairBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            color = TxtPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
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
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Color(0xFF1A2940) else BgDark)
            .border(1.dp, if (selected) accent else HairBorder, RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) accent else TxtSecondary,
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
    onRunNow: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(CardDark)
            .border(1.dp, HairBorder, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(task.name, color = TxtPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "間隔: ${formatInterval(task.intervalMinutes)} · ${task.lastStatus}" +
                        if (task.lastRunAtMs > 0L) " (${fmt.format(Date(task.lastRunAtMs))})" else "",
                    color = TxtSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            IconButton(onClick = onRunNow, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.PlayArrow, contentDescription = "今すぐ実行", tint = TealAccent, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "削除", tint = TxtSecondary, modifier = Modifier.size(17.dp))
            }
            Switch(
                checked = task.enabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(checkedThumbColor = BgDark, checkedTrackColor = TealAccent)
            )
        }
        Text(task.prompt, color = TxtSecondary, fontSize = 11.sp, maxLines = 2)
        if (task.lastOutputPreview.isNotBlank()) {
            Text(
                text = "前回結果: ${task.lastOutputPreview}",
                color = SkyAccent.copy(alpha = 0.85f),
                fontSize = 10.sp,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun AddScheduleDialog(
    onConfirm: (name: String, prompt: String, intervalMin: Long) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    val intervals = listOf(15L to "15分", 30L to "30分", 60L to "1時間", 180L to "3時間", 360L to "6時間", 720L to "12時間", 1440L to "24時間")
    var selectedInterval by remember { mutableStateOf(60L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        titleContentColor = TxtPrimary,
        title = { Text("定期実行タスクを追加", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("タスク名", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TxtPrimary,
                        unfocusedTextColor = TxtPrimary,
                        focusedBorderColor = SkyAccent,
                        unfocusedBorderColor = HairBorder
                    )
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("実行するプロンプト", fontSize = 12.sp) },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TxtPrimary,
                        unfocusedTextColor = TxtPrimary,
                        focusedBorderColor = SkyAccent,
                        unfocusedBorderColor = HairBorder
                    )
                )
                Text("実行間隔", color = TxtPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
                            accent = TealAccent,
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
                Text("追加", color = SkyAccent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル", color = TxtSecondary)
            }
        }
    )
}

private fun formatInterval(minutes: Long): String {
    return if (minutes >= 60L && minutes % 60L == 0L) "${minutes / 60L}時間ごと" else "${minutes}分ごと"
}
