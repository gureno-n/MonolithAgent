package com.guenmaru.monolithagent.ui

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guenmaru.monolithagent.audio.SentenceChunker
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine
import com.guenmaru.monolithagent.audio.VoicePipelineController
import com.guenmaru.monolithagent.audio.VoiceState
import com.guenmaru.monolithagent.data.SessionRepository
import com.guenmaru.monolithagent.llm.LiteRtLmEngineManager
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.ModelInventory
import com.guenmaru.monolithagent.model.ModelPaths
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
    val maxContextTokens: Int = 4096,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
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
    val recentToolLog: String? = null
)

class MonolithViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("monolith_prefs", Context.MODE_PRIVATE)
    private val sessionRepo = SessionRepository(application)
    private val initialSpeakerId = prefs.getInt(KEY_TTS_SPEAKER_ID, SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID)
    private val _uiState = MutableStateFlow(
        MonolithUiState(
            maxContextTokens = prefs.getInt(KEY_MAX_TOKENS, 4096),
            ttsSpeakerId = initialSpeakerId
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
    private val voiceController = VoicePipelineController(
        voiceEngine = voiceEngine,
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
        ttsSpeakerId = initialSpeakerId
    }

    private var activeGenJob: Job? = null

    init {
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

    fun setMaxContextTokens(tokens: Int) {
        if (tokens == _uiState.value.maxContextTokens) return
        prefs.edit().putInt(KEY_MAX_TOKENS, tokens).apply()
        _uiState.update { it.copy(maxContextTokens = tokens) }
        refreshAndInitializeModels()
    }

    fun setTtsSpeakerId(speakerId: Int) {
        prefs.edit().putInt(KEY_TTS_SPEAKER_ID, speakerId).apply()
        voiceController.ttsSpeakerId = speakerId
        _uiState.update { it.copy(ttsSpeakerId = speakerId, statusBanner = "TTS話者を切替 (sid=$speakerId)") }
    }

    fun refreshAndInitializeModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val targetTokens = _uiState.value.maxContextTokens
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
                    initialHistory = _uiState.value.messages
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

            val voiceOk = llmOk && voiceEngine.isVadReady && voiceEngine.isSttReady && voiceEngine.isTtsReady
            if (banner.isEmpty()) {
                banner = when {
                    voiceOk -> ""
                    llmOk -> ""
                    else -> "モデルを配置してください"
                }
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
                llmManager.resetConversation(emptyList())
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
                llmManager.resetConversation(target.messages)
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeSessionId == sessionId
            if (wasActive) {
                stopGeneration()
            }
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
                    llmManager.resetConversation(emptyList())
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
                    llmManager.resetConversation(next.messages)
                }
            } else {
                _uiState.update { it.copy(sessions = remaining) }
            }
        }
    }

    fun buildSessionExportMarkdown(): String {
        val state = _uiState.value
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN)
        val sb = StringBuilder()
        sb.appendLine("# Monolith Agent Session Log")
        sb.appendLine("- Title: ${state.activeSessionTitle}")
        sb.appendLine("- Session ID: ${state.activeSessionId}")
        sb.appendLine("- Exported: ${fmt.format(Date())}")
        sb.appendLine("- Backend: ${state.llmBackend} / Context: ${state.maxContextTokens} tokens / TTS sid: ${state.ttsSpeakerId}")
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
                for (log in msg.toolLogs) {
                    sb.appendLine("- `$log`")
                }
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
        val displayPath = if (hasAllFiles) {
            "Documents/MonolithLogs/$fileName"
        } else {
            "filesDir/exports/$fileName"
        }
        _uiState.update { it.copy(statusBanner = "履歴を出力: $displayPath") }
        return markdown to displayPath
    }

    fun sendUserMessage(rawText: String, mode: InteractionMode = InteractionMode.TEXT) {
        val text = rawText.trim()
        if (text.isEmpty() || !_uiState.value.llmReady) return

        activeGenJob?.cancel()
        llmManager.cancelActiveGeneration()
        if (mode == InteractionMode.VOICE) {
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

        val voiceEpoch = if (mode == InteractionMode.VOICE && _uiState.value.isVoiceModeActive) {
            voiceController.markGenerationStarted()
        } else {
            -1
        }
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
                    if (voiceEpoch >= 0) {
                        for (clause in chunker.append(delta)) {
                            voiceController.enqueueSpeechClause(voiceEpoch, clause)
                        }
                    }
                }
            )

            if (voiceEpoch >= 0) {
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

    fun toggleVoiceMode(hasAudioPermission: Boolean) {
        if (!hasAudioPermission) {
            _uiState.update { it.copy(statusBanner = "マイク権限を許可してください") }
            return
        }
        if (_uiState.value.isVoiceModeActive) {
            voiceController.stop()
            llmManager.cancelActiveGeneration()
            _uiState.update {
                it.copy(
                    isVoiceModeActive = false,
                    voiceState = VoiceState.IDLE,
                    statusBanner = "音声モードを停止しました"
                )
            }
        } else {
            if (!_uiState.value.voiceReady) {
                _uiState.update {
                    it.copy(
                        showSetupDialog = true,
                        statusBanner = "音声モデルが未配置です"
                    )
                }
                return
            }
            val started = voiceController.start()
            _uiState.update {
                it.copy(
                    isVoiceModeActive = started,
                    statusBanner = if (started) "音声モード稼働中（Barge-in有効）" else "音声パイプライン開始失敗"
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
        voiceEngine.release()
        viewModelScope.launch { llmManager.close() }
        super.onCleared()
    }

    companion object {
        private const val KEY_MAX_TOKENS = "max_context_tokens"
        private const val KEY_TTS_SPEAKER_ID = "tts_speaker_id"
    }
}
