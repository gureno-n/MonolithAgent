package com.guenmaru.monolithagent.ui

import android.app.Application
import android.os.Build
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guenmaru.monolithagent.audio.AndroidTtsEngine
import com.guenmaru.monolithagent.audio.SentenceChunker
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine
import com.guenmaru.monolithagent.audio.VoicePipelineController
import com.guenmaru.monolithagent.audio.VoiceState
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.SessionRepository
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.llm.LiteRtLmEngineManager
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.ModelInventory
import com.guenmaru.monolithagent.model.ModelPaths
import com.guenmaru.monolithagent.schedule.ScheduleManager
import com.guenmaru.monolithagent.schedule.ScheduleRepository
import com.guenmaru.monolithagent.schedule.ScheduledTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MonolithUiState(
    val inventory: ModelInventory? = null,
    val isInitializing: Boolean = false,
    val llmReady: Boolean = false,
    val llmBackend: String = "NONE",
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val ttsSpeechRate: Float = 1.05f,
    val androidTtsReady: Boolean = false,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
    val scheduledTasks: List<ScheduledTask> = emptyList(),
    val voiceReady: Boolean = false,
    val statusBanner: String = "モデルをスキャン中...",
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val activeSessionTitle: String = "新しいチャット",
    val messages: List<ChatMessage> = emptyList(),
    val isGenerating: Boolean = false,
    val voiceState: VoiceState = VoiceState.IDLE,
    val isVoiceModeActive: Boolean = false,
    val showSetupDialog: Boolean = false,
    val showSettingsScreen: Boolean = false,
    val recentToolLog: String? = null
)

class MonolithViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = AppSettingsRepository(application)
    private val sessionRepo = SessionRepository(application)
    private val scheduleRepo = ScheduleRepository(application)
    private val initialSettings = settingsRepo.load()

    private val _uiState = MutableStateFlow(
        MonolithUiState(
            maxContextTokens = initialSettings.maxContextTokens,
            ttsEngineMode = initialSettings.ttsEngineMode,
            ttsSpeakerId = initialSettings.ttsSpeakerId,
            ttsSpeechRate = initialSettings.ttsSpeechRate,
            systemPrompt = initialSettings.systemPrompt,
            enabledToolIds = initialSettings.enabledToolIds,
            scheduledTasks = scheduleRepo.loadAll()
        )
    )
    val uiState: StateFlow<MonolithUiState> = _uiState.asStateFlow()

    @Volatile
    private var activeAssistantMsgId: String? = null

    private val llmManager = LiteRtLmEngineManager(application) { log ->
        val msgId = activeAssistantMsgId
        _uiState.update { state ->
            val updatedMsgs = if (msgId != null) {
                state.messages.map { m ->
                    if (m.id == msgId) m.copy(toolLogs = m.toolLogs + log) else m
                }
            } else {
                state.messages
            }
            state.copy(recentToolLog = log, messages = updatedMsgs)
        }
    }

    private val voiceEngine = SherpaVoiceEngine()
    private val androidTts = AndroidTtsEngine(application)
    private val voiceController = VoicePipelineController(
        voiceEngine = voiceEngine,
        androidTts = androidTts,
        scope = viewModelScope,
        onStateChanged = { state ->
            _uiState.update { it.copy(voiceState = state) }
        },
        onBargeIn = {
            llmManager.cancelActiveGeneration()
            activeGenJob?.cancel()
            activeAssistantMsgId = null
            _uiState.update { it.copy(isGenerating = false, statusBanner = "割り込みを検知（Barge-in）") }
            persistActiveSession()
        },
        onUtteranceTranscribed = { transcript ->
            sendUserMessage(transcript, InteractionMode.VOICE)
        }
    ).apply {
        ttsEngineMode = initialSettings.ttsEngineMode
        ttsSpeakerId = initialSettings.ttsSpeakerId
        ttsSpeed = initialSettings.ttsSpeechRate
    }

    private var activeGenJob: Job? = null

    init {
        androidTts.initialize { ready ->
            _uiState.update { state ->
                val ttsOk = ready || voiceEngine.isTtsReady
                val voiceOk = state.llmReady && voiceEngine.isVadReady && voiceEngine.isSttReady && ttsOk
                state.copy(androidTtsReady = ready, voiceReady = voiceOk)
            }
        }
        loadSavedSessionsAndBoot()
    }

    private fun loadSavedSessionsAndBoot() {
        val loaded = sessionRepo.loadAll()
        val initialSession = loaded.firstOrNull() ?: ChatSession()
        val sessionList = if (loaded.isEmpty()) listOf(initialSession) else loaded
        _uiState.update {
            it.copy(
                sessions = sessionList,
                activeSessionId = initialSession.id,
                activeSessionTitle = initialSession.title,
                messages = initialSession.messages
            )
        }
        refreshAndInitializeModels()
    }

    fun refreshSchedulesAndSessions() {
        val loadedSessions = sessionRepo.loadAll()
        val loadedTasks = scheduleRepo.loadAll()
        _uiState.update { state ->
            val merged = if (loadedSessions.isEmpty()) state.sessions else loadedSessions
            state.copy(sessions = merged, scheduledTasks = loadedTasks)
        }
    }

    fun setMaxContextTokens(tokens: Int) {
        if (tokens == _uiState.value.maxContextTokens) return
        settingsRepo.saveMaxContextTokens(tokens)
        _uiState.update { it.copy(maxContextTokens = tokens) }
        refreshAndInitializeModels()
    }

    fun setTtsEngineMode(mode: TtsEngineMode) {
        settingsRepo.saveTtsEngineMode(mode)
        voiceController.ttsEngineMode = mode
        _uiState.update { it.copy(ttsEngineMode = mode, statusBanner = "TTSエンジン: ${mode.label}") }
    }

    fun setTtsSpeakerId(speakerId: Int) {
        settingsRepo.saveTtsSpeakerId(speakerId)
        voiceController.ttsSpeakerId = speakerId
        _uiState.update { it.copy(ttsSpeakerId = speakerId, statusBanner = "Kokoro話者: #$speakerId") }
    }

    fun setTtsSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.6f, 1.8f)
        settingsRepo.saveTtsSpeechRate(clamped)
        voiceController.ttsSpeed = clamped
        _uiState.update { it.copy(ttsSpeechRate = clamped) }
    }

    fun testSpeakTts() {
        val state = _uiState.value
        val sample = "モノリスエージェントの音声テストです。聞こえていますか？"
        viewModelScope.launch(Dispatchers.IO) {
            if (state.ttsEngineMode == TtsEngineMode.ANDROID) {
                val ok = androidTts.speakImmediate(sample, state.ttsSpeechRate)
                _uiState.update {
                    it.copy(statusBanner = if (ok) "Android標準TTSでテスト再生中" else "Android標準TTSが利用できません")
                }
            } else {
                val generated = runCatching {
                    voiceEngine.synthesize(sample, state.ttsSpeakerId, state.ttsSpeechRate)
                }.getOrNull()
                if (generated != null && generated.samples.isNotEmpty()) {
                    _uiState.update { it.copy(statusBanner = "Kokoro (#${state.ttsSpeakerId}) 合成成功 (${generated.samples.size} samples)") }
                    // Play directly via temporary AudioTrack
                    playOneShotSamples(generated.samples, voiceEngine.ttsSampleRate)
                } else {
                    _uiState.update { it.copy(statusBanner = "Kokoro合成失敗 → Android標準TTSを推奨") }
                }
            }
        }
    }

    private fun playOneShotSamples(samples: FloatArray, sampleRate: Int) {
        runCatching {
            val minBuf = android.media.AudioTrack.getMinBufferSize(
                sampleRate,
                android.media.AudioFormat.CHANNEL_OUT_MONO,
                android.media.AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(sampleRate / 5 * 4)
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    android.media.AudioFormat.Builder()
                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                .build()
            track.setVolume(android.media.AudioTrack.getMaxVolume())
            track.play()
            track.write(samples, 0, samples.size, android.media.AudioTrack.WRITE_BLOCKING)
            track.stop()
            track.release()
        }
    }

    fun saveSystemPrompt(newPrompt: String) {
        val clean = newPrompt.trim().ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
        settingsRepo.saveSystemPrompt(clean)
        _uiState.update { it.copy(systemPrompt = clean, statusBanner = "システムプロンプトを保存しました") }
        applyConversationSettings()
    }

    fun resetSystemPromptToDefault() {
        saveSystemPrompt(AppSettingsRepository.DEFAULT_SYSTEM_PROMPT)
    }

    fun toggleTool(toolId: String, enabled: Boolean) {
        val updated = if (enabled) {
            _uiState.value.enabledToolIds + toolId
        } else {
            _uiState.value.enabledToolIds - toolId
        }
        settingsRepo.saveEnabledTools(updated)
        _uiState.update { it.copy(enabledToolIds = updated) }
        applyConversationSettings()
    }

    fun setAllToolsEnabled(enabled: Boolean) {
        val updated = if (enabled) ToolCatalog.allIds else emptySet()
        settingsRepo.saveEnabledTools(updated)
        _uiState.update { it.copy(enabledToolIds = updated) }
        applyConversationSettings()
    }

    private fun applyConversationSettings() {
        val state = _uiState.value
        if (!state.llmReady || state.isGenerating) return
        viewModelScope.launch {
            llmManager.resetConversation(
                history = state.messages,
                systemPrompt = state.systemPrompt,
                enabledToolIds = state.enabledToolIds
            )
        }
    }

    // ---- Scheduled Tasks ----
    fun addScheduledTask(name: String, prompt: String, intervalMinutes: Long) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return
        val task = ScheduledTask(
            name = name.trim().ifBlank { cleanPrompt.take(18) },
            prompt = cleanPrompt,
            intervalMinutes = intervalMinutes.coerceAtLeast(15L),
            enabled = true
        )
        val updated = listOf(task) + _uiState.value.scheduledTasks
        scheduleRepo.saveAll(updated)
        ScheduleManager.syncTask(getApplication(), task)
        _uiState.update { it.copy(scheduledTasks = updated, statusBanner = "定期タスクを追加しました") }
    }

    fun toggleScheduledTask(taskId: String, enabled: Boolean) {
        val updated = _uiState.value.scheduledTasks.map { t ->
            if (t.id == taskId) t.copy(enabled = enabled) else t
        }
        scheduleRepo.saveAll(updated)
        updated.firstOrNull { it.id == taskId }?.let { ScheduleManager.syncTask(getApplication(), it) }
        _uiState.update { it.copy(scheduledTasks = updated) }
    }

    fun deleteScheduledTask(taskId: String) {
        ScheduleManager.cancelTask(getApplication(), taskId)
        val updated = _uiState.value.scheduledTasks.filterNot { it.id == taskId }
        scheduleRepo.saveAll(updated)
        _uiState.update { it.copy(scheduledTasks = updated) }
    }

    fun runScheduledTaskNow(taskId: String) {
        ScheduleManager.runNow(getApplication(), taskId)
        _uiState.update { it.copy(statusBanner = "定期タスクをバックグラウンドで実行開始しました") }
    }

    fun refreshAndInitializeModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val stateSnap = _uiState.value
            val targetTokens = stateSnap.maxContextTokens
            _uiState.update { it.copy(isInitializing = true, statusBanner = "端末内モデルを確認中...") }
            val inv = ModelPaths.scan(getApplication())
            _uiState.update { it.copy(inventory = inv) }

            var llmOk = false
            var backend = "NONE"
            var banner = ""

            if (inv.isLlmReady) {
                _uiState.update { it.copy(statusBanner = "LiteRT-LM (${targetTokens / 1024}K) 初期化中...") }
                val res = llmManager.initialize(
                    modelFile = inv.llmModelFile!!,
                    preferGpu = true,
                    maxNumTokens = targetTokens,
                    systemPrompt = stateSnap.systemPrompt,
                    enabledToolIds = stateSnap.enabledToolIds,
                    initialHistory = stateSnap.messages
                )
                res.onSuccess { chosen ->
                    llmOk = true
                    backend = chosen
                }.onFailure { err ->
                    banner = "LLM初期化エラー(${targetTokens / 1024}K): ${err.message}"
                }
            } else {
                banner = "Gemma 4 (.litertlm) 未配置"
            }

            runCatching {
                voiceEngine.initialize(inv)
            }.onFailure { err ->
                if (banner.isEmpty()) banner = "音声エンジン初期化エラー: ${err.message}"
            }

            val ttsOk = androidTts.isReady || voiceEngine.isTtsReady
            val voiceOk = llmOk && voiceEngine.isVadReady && voiceEngine.isSttReady && ttsOk
            if (banner.isEmpty() && !llmOk) {
                banner = "モデルを配置してください"
            }

            _uiState.update {
                it.copy(
                    isInitializing = false,
                    llmReady = llmOk,
                    llmBackend = backend,
                    voiceReady = voiceOk,
                    statusBanner = banner
                )
            }
        }
    }

    fun createNewSession() {
        viewModelScope.launch {
            stopGeneration()
            val fresh = ChatSession()
            _uiState.update { state ->
                val updatedList = listOf(fresh) + state.sessions.filter { it.messages.isNotEmpty() }
                state.copy(
                    sessions = updatedList,
                    activeSessionId = fresh.id,
                    activeSessionTitle = fresh.title,
                    messages = emptyList(),
                    recentToolLog = null
                )
            }
            if (_uiState.value.llmReady) {
                llmManager.resetConversation(
                    history = emptyList(),
                    systemPrompt = _uiState.value.systemPrompt,
                    enabledToolIds = _uiState.value.enabledToolIds
                )
            }
        }
    }

    fun selectSession(sessionId: String) {
        val current = _uiState.value
        if (current.activeSessionId == sessionId) return
        val target = current.sessions.firstOrNull { it.id == sessionId } ?: return
        viewModelScope.launch {
            stopGeneration()
            _uiState.update {
                it.copy(
                    activeSessionId = target.id,
                    activeSessionTitle = target.title,
                    messages = target.messages,
                    recentToolLog = null
                )
            }
            if (_uiState.value.llmReady) {
                llmManager.resetConversation(
                    history = target.messages,
                    systemPrompt = _uiState.value.systemPrompt,
                    enabledToolIds = _uiState.value.enabledToolIds
                )
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeSessionId == sessionId
            if (wasActive) stopGeneration()
            sessionRepo.delete(sessionId)
            val remaining = _uiState.value.sessions.filterNot { it.id == sessionId }
            if (remaining.isEmpty()) {
                val fresh = ChatSession()
                _uiState.update {
                    it.copy(
                        sessions = listOf(fresh),
                        activeSessionId = fresh.id,
                        activeSessionTitle = fresh.title,
                        messages = emptyList(),
                        recentToolLog = null
                    )
                }
                if (_uiState.value.llmReady) {
                    llmManager.resetConversation(emptyList(), _uiState.value.systemPrompt, _uiState.value.enabledToolIds)
                }
            } else if (wasActive) {
                val next = remaining.first()
                _uiState.update {
                    it.copy(
                        sessions = remaining,
                        activeSessionId = next.id,
                        activeSessionTitle = next.title,
                        messages = next.messages,
                        recentToolLog = null
                    )
                }
                if (_uiState.value.llmReady) {
                    llmManager.resetConversation(next.messages, _uiState.value.systemPrompt, _uiState.value.enabledToolIds)
                }
            } else {
                _uiState.update { it.copy(sessions = remaining) }
            }
        }
    }

    /**
     * Edit or re-run from a specific user message: truncates subsequent turns, resets LLM context, and resends.
     */
    fun rerunFromUserMessage(messageId: String, editedText: String? = null) {
        val state = _uiState.value
        if (!state.llmReady) return
        val idx = state.messages.indexOfFirst { it.id == messageId && it.role == MessageRole.USER }
        if (idx < 0) return

        val targetMsg = state.messages[idx]
        val finalPrompt = (editedText ?: targetMsg.text).trim()
        if (finalPrompt.isEmpty()) return

        val preceding = state.messages.take(idx)
        viewModelScope.launch {
            stopGeneration()
            _uiState.update {
                it.copy(
                    messages = preceding,
                    activeSessionTitle = if (preceding.isEmpty()) finalPrompt.replace("\n", " ").take(28) else it.activeSessionTitle,
                    recentToolLog = null
                )
            }
            llmManager.resetConversation(
                history = preceding,
                systemPrompt = _uiState.value.systemPrompt,
                enabledToolIds = _uiState.value.enabledToolIds
            )
            sendUserMessage(finalPrompt, InteractionMode.TEXT)
        }
    }

    fun buildSessionExportMarkdown(): String {
        val state = _uiState.value
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN)
        val sb = StringBuilder()
        sb.appendLine("# MonolithAgent Session Log")
        sb.appendLine("- Title: ${state.activeSessionTitle}")
        sb.appendLine("- Session ID: ${state.activeSessionId}")
        sb.appendLine("- Exported: ${fmt.format(Date())}")
        sb.appendLine("- Backend: ${state.llmBackend} / Context: ${state.maxContextTokens} / TTS: ${state.ttsEngineMode.label} (#${state.ttsSpeakerId})")
        sb.appendLine()
        for (msg in state.messages) {
            val roleLabel = when (msg.role) {
                MessageRole.USER -> "USER"
                MessageRole.ASSISTANT -> "MONOLITH"
                MessageRole.SYSTEM -> "SYSTEM"
            }
            val modeTag = if (msg.mode == InteractionMode.VOICE) " [VOICE]" else ""
            sb.appendLine("## $roleLabel$modeTag (${fmt.format(Date(msg.timestampMs))})")
            if (msg.toolLogs.isNotEmpty()) {
                sb.appendLine("### Tool Calls")
                for (log in msg.toolLogs) sb.appendLine("- `$log`")
                sb.appendLine()
            }
            if (msg.thought.isNotBlank()) {
                sb.appendLine("### Thinking")
                sb.appendLine(msg.thought.trim())
                sb.appendLine()
            }
            sb.appendLine(msg.text.trim())
            sb.appendLine()
        }
        return sb.toString()
    }

    fun exportActiveSessionToFile(): Pair<String, String> {
        val markdown = buildSessionExportMarkdown()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeTitle = _uiState.value.activeSessionTitle
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
            .take(24)
            .ifBlank { "session" }
        val fileName = "monolith_${stamp}_${safeTitle}.md"

        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        val outDir = if (hasAllFiles) {
            File(Environment.getExternalStorageDirectory(), "Documents/MonolithLogs")
        } else {
            File(getApplication<Application>().filesDir, "exports")
        }
        if (!outDir.exists()) outDir.mkdirs()
        val outFile = File(outDir, fileName)
        runCatching { outFile.writeText(markdown, Charsets.UTF_8) }
        val displayPath = if (hasAllFiles) "Documents/MonolithLogs/$fileName" else "filesDir/exports/$fileName"
        _uiState.update { it.copy(statusBanner = "履歴を出力: $displayPath") }
        return markdown to displayPath
    }

    fun sendUserMessage(rawText: String, mode: InteractionMode = InteractionMode.TEXT) {
        val text = rawText.trim()
        if (text.isEmpty() || !_uiState.value.llmReady) return

        activeGenJob?.cancel()
        llmManager.cancelActiveGeneration()
        if (voiceController.isRunning) {
            voiceController.interruptOutput()
        }

        val userMsg = ChatMessage(role = MessageRole.USER, text = text, mode = mode)
        val assistantMsg = ChatMessage(
            role = MessageRole.ASSISTANT,
            text = "",
            thought = "",
            toolLogs = emptyList(),
            mode = mode,
            isStreaming = true
        )
        activeAssistantMsgId = assistantMsg.id

        _uiState.update { state ->
            val newTitle = if (state.messages.isEmpty()) {
                text.replace("\n", " ").take(28).ifBlank { "新しいチャット" }
            } else {
                state.activeSessionTitle
            }
            state.copy(
                activeSessionTitle = newTitle,
                messages = state.messages + userMsg + assistantMsg,
                isGenerating = true,
                recentToolLog = null
            )
        }
        persistActiveSession()

        // Always allocate a voice epoch so toggling voice mode ON/OFF mid-stream works seamlessly
        val voiceEpoch = voiceController.markGenerationStarted()
        val chunker = SentenceChunker()

        activeGenJob = viewModelScope.launch(Dispatchers.Default) {
            val result = llmManager.streamReply(
                userText = text,
                mode = mode,
                onThoughtDelta = { delta ->
                    updateAssistantMessage(assistantMsg.id) { msg ->
                        msg.copy(thought = msg.thought + delta)
                    }
                },
                onTextDelta = { delta ->
                    updateAssistantMessage(assistantMsg.id) { msg ->
                        val combined = (msg.text + delta).replace(Regex("^\\[VOICE_MODE\\]\\s*"), "")
                        msg.copy(text = combined)
                    }
                    if (voiceController.isRunning) {
                        for (clause in chunker.append(delta)) {
                            voiceController.enqueueSpeechClause(voiceEpoch, clause)
                        }
                    }
                }
            )

            if (voiceController.isRunning) {
                chunker.flush()?.let { tail ->
                    voiceController.enqueueSpeechClause(voiceEpoch, tail)
                }
                voiceController.markGenerationFinished(voiceEpoch)
            }

            result.onFailure { err ->
                updateAssistantMessage(assistantMsg.id) { msg ->
                    val errText = if (msg.text.isBlank()) "エラー: ${err.message}" else msg.text
                    msg.copy(text = errText, isStreaming = false)
                }
            }.onSuccess {
                updateAssistantMessage(assistantMsg.id) { msg ->
                    msg.copy(
                        text = msg.text.replace(Regex("^\\[VOICE_MODE\\]\\s*"), "").trim(),
                        isStreaming = false
                    )
                }
            }

            activeAssistantMsgId = null
            _uiState.update { it.copy(isGenerating = false) }
            persistActiveSession()
        }
    }

    /**
     * Freely toggles Voice Mode ON/OFF at any time — NEVER cancels ongoing LLM text generation.
     */
    fun toggleVoiceMode(hasAudioPermission: Boolean) {
        if (!hasAudioPermission) {
            _uiState.update { it.copy(statusBanner = "マイク権限を許可してください") }
            return
        }
        if (_uiState.value.isVoiceModeActive) {
            voiceController.stop()
            _uiState.update {
                it.copy(
                    isVoiceModeActive = false,
                    voiceState = VoiceState.IDLE,
                    statusBanner = ""
                )
            }
        } else {
            if (!voiceEngine.isVadReady || !voiceEngine.isSttReady) {
                _uiState.update {
                    it.copy(
                        showSetupDialog = true,
                        statusBanner = "VAD/STTモデルが未配置です"
                    )
                }
                return
            }
            val started = voiceController.start(currentlyGenerating = _uiState.value.isGenerating)
            _uiState.update {
                it.copy(
                    isVoiceModeActive = started,
                    statusBanner = if (started) "" else "音声パイプライン開始失敗"
                )
            }
        }
    }

    fun stopGeneration() {
        llmManager.cancelActiveGeneration()
        voiceController.interruptOutput()
        activeGenJob?.cancel()
        activeAssistantMsgId = null
        _uiState.update { state ->
            state.copy(
                isGenerating = false,
                messages = state.messages.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
            )
        }
        persistActiveSession()
    }

    fun setShowSetupDialog(show: Boolean) {
        _uiState.update { it.copy(showSetupDialog = show) }
    }

    fun setShowSettingsScreen(show: Boolean) {
        if (show) refreshSchedulesAndSessions()
        _uiState.update { it.copy(showSettingsScreen = show, showSetupDialog = false) }
    }

    private fun updateAssistantMessage(id: String, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { if (it.id == id) transform(it) else it }
            )
        }
    }

    private fun persistActiveSession() {
        val state = _uiState.value
        if (state.activeSessionId.isBlank() || state.messages.isEmpty()) return
        val existing = state.sessions.firstOrNull { it.id == state.activeSessionId }
        val updated = ChatSession(
            id = state.activeSessionId,
            title = state.activeSessionTitle,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            messages = state.messages.map { it.copy(isStreaming = false) }
        )
        _uiState.update { s ->
            val others = s.sessions.filterNot { it.id == updated.id }
            s.copy(sessions = listOf(updated) + others)
        }
        viewModelScope.launch(Dispatchers.IO) {
            sessionRepo.save(updated)
        }
    }

    override fun onCleared() {
        voiceController.stop()
        androidTts.release()
        voiceEngine.release()
        viewModelScope.launch { llmManager.close() }
        super.onCleared()
    }
}
