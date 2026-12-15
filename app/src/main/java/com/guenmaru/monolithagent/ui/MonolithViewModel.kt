package com.guenmaru.monolithagent.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guenmaru.monolithagent.audio.AndroidTtsEngine
import com.guenmaru.monolithagent.audio.SentenceChunker
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine
import com.guenmaru.monolithagent.audio.VoicePipelineController
import com.guenmaru.monolithagent.audio.VoiceState
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.AppThemeMode
import com.guenmaru.monolithagent.data.LlmModelOption
import com.guenmaru.monolithagent.data.LlmProvider
import com.guenmaru.monolithagent.data.SessionRepository
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.data.TtsEngineMode
import com.guenmaru.monolithagent.llm.LiteRtLmEngineManager
import com.guenmaru.monolithagent.llm.RemoteLlmClient
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.ModelInventory
import com.guenmaru.monolithagent.model.ModelPaths
import com.guenmaru.monolithagent.model.PendingAttachment
import com.guenmaru.monolithagent.schedule.ScheduleManager
import com.guenmaru.monolithagent.schedule.ScheduleRepository
import com.guenmaru.monolithagent.schedule.ScheduledTask
import com.guenmaru.monolithagent.service.AgentForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class QueuedInput(
    val id: String = java.util.UUID.randomUUID().toString(),
    val text: String,
    val mode: InteractionMode = InteractionMode.TEXT,
    val attachment: PendingAttachment? = null
)

data class MonolithUiState(
    val inventory: ModelInventory? = null,
    val isInitializing: Boolean = false,
    val llmReady: Boolean = false,
    val llmBackend: String = "NONE",
    val supportsVision: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.TERMINAL_BLACK,
    val selectedModelId: String = AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID,
    val availableModels: List<LlmModelOption> = emptyList(),
    val remoteBaseUrl: String = AppSettingsRepository.DEFAULT_REMOTE_URL,
    val remoteApiKey: String = "",
    val discoveredRemoteModels: List<String> = emptyList(),
    val remoteConnected: Boolean? = null,
    val isFetchingRemoteModels: Boolean = false,
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val ttsSpeechRate: Float = 1.05f,
    val androidTtsReady: Boolean = false,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
    val autoCompactEnabled: Boolean = true,
    val memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH,
    val exportFolderPath: String = AppSettingsRepository.DEFAULT_EXPORT_FOLDER_PATH,
    val archiveFolderPath: String = AppSettingsRepository.DEFAULT_ARCHIVE_FOLDER_PATH,
    val scheduledTasks: List<ScheduledTask> = emptyList(),
    val voiceReady: Boolean = false,
    val statusBanner: String = "モデルをスキャン中...",
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val activeSessionTitle: String = "新しいチャット",
    val messages: List<ChatMessage> = emptyList(),
    val compactedSummary: String = "",
    val compactedBlocks: List<String> = emptyList(),
    val compactedCount: Int = 0,
    val isCompacting: Boolean = false,
    val pendingAttachment: PendingAttachment? = null,
    val queuedInputs: List<QueuedInput> = emptyList(),
    val isGenerating: Boolean = false,
    val voiceState: VoiceState = VoiceState.IDLE,
    val isVoiceModeActive: Boolean = false,
    val isDictating: Boolean = false,
    val dictationStatus: String = "",
    val pendingDictationText: String? = null,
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
            themeMode = initialSettings.themeMode,
            selectedModelId = initialSettings.selectedModelId,
            remoteBaseUrl = initialSettings.remoteBaseUrl,
            remoteApiKey = initialSettings.remoteApiKey,
            discoveredRemoteModels = initialSettings.discoveredRemoteModels,
            maxContextTokens = initialSettings.maxContextTokens,
            ttsEngineMode = initialSettings.ttsEngineMode,
            ttsSpeakerId = initialSettings.ttsSpeakerId,
            ttsSpeechRate = initialSettings.ttsSpeechRate,
            systemPrompt = initialSettings.systemPrompt,
            enabledToolIds = initialSettings.enabledToolIds,
            autoCompactEnabled = initialSettings.autoCompactEnabled,
            memoryFolderPath = initialSettings.memoryFolderPath,
            exportFolderPath = initialSettings.exportFolderPath,
            archiveFolderPath = initialSettings.archiveFolderPath,
            scheduledTasks = scheduleRepo.loadAll()
        )
    )
    val uiState: StateFlow<MonolithUiState> = _uiState.asStateFlow()

    private val _draftText = MutableStateFlow(settingsRepo.loadDraftText())
    val draftText: StateFlow<String> = _draftText.asStateFlow()

    fun updateDraftText(text: String) {
        _draftText.value = text
        settingsRepo.saveDraftText(text)
    }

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


    private val remoteLlmClient = RemoteLlmClient(application) { log ->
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

    private fun buildModelOptions(inv: ModelInventory?, discovered: List<String>): List<LlmModelOption> {
        val localName = inv?.llmModelFile?.nameWithoutExtension?.ifBlank { "Gemma 4" } ?: "Gemma 4"
        val list = mutableListOf(
            LlmModelOption(
                id = AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID,
                label = localName,
                provider = LlmProvider.LOCAL,
                modelName = localName
            )
        )
        val remoteNames = linkedSetOf<String>()
        if (discovered.isNotEmpty()) {
            remoteNames.addAll(discovered)
        } else {
            remoteNames.addAll(AppSettingsRepository.PRESET_REMOTE_MODELS)
        }
        for (name in remoteNames) {
            list += LlmModelOption(
                id = "remote:$name",
                label = name,
                provider = LlmProvider.REMOTE,
                modelName = name
            )
        }
        return list
    }

    fun activeModelOption(state: MonolithUiState = _uiState.value): LlmModelOption {
        return state.availableModels.firstOrNull { it.id == state.selectedModelId }
            ?: state.availableModels.firstOrNull()
            ?: LlmModelOption(
                id = AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID,
                label = "Gemma 4",
                provider = LlmProvider.LOCAL,
                modelName = "Gemma 4"
            )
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
            if (llmManager.isReady) { viewModelScope.launch(Dispatchers.IO) { llmManager.cancelActiveGeneration() } }
            remoteLlmClient.cancelActiveRequest()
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
                messages = initialSession.messages,
                compactedSummary = initialSession.compactedSummary,
                compactedBlocks = initialSession.compactedBlocks,
                compactedCount = initialSession.compactedCount.coerceIn(0, initialSession.messages.size)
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

    // ---- Attachment Handling (Images & Files / Google Drive via SAF) ----

    fun attachFromUri(uri: Uri, forceImage: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val resolver = app.contentResolver
            val result = runCatching {
                var displayName = "attachment"
                var sizeBytes = 0L
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx).ifBlank { "attachment" }
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }

                val mimeType = resolver.getType(uri) ?: "application/octet-stream"
                val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
                val isImage = forceImage ||
                    mimeType.startsWith("image/") ||
                    ext in setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")

                val attachDir = File(app.filesDir, "attachments").apply { mkdirs() }
                val stamp = System.currentTimeMillis()

                if (isImage) {
                    val outFile = File(attachDir, "img_${stamp}.jpg")
                    val savedSize = decodeAndSaveResizedJpeg(resolver, uri, outFile, maxEdgePx = 1024)
                    PendingAttachment(
                        displayName = displayName,
                        localPath = outFile.absolutePath,
                        mimeType = "image/jpeg",
                        isImage = true,
                        textPreview = null,
                        sizeBytes = savedSize
                    )
                } else {
                    val safeName = displayName.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(80)
                    val outFile = File(attachDir, "${stamp}_${safeName}")
                    val maxCopyBytes = 20L * 1024L * 1024L
                    var copied = 0L
                    resolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                if (copied + read > maxCopyBytes) {
                                    throw IllegalStateException("ファイルサイズが20MBを超えています")
                                }
                                output.write(buf, 0, read)
                                copied += read
                            }
                        }
                    } ?: throw IllegalStateException("ファイルを読み込めませんでした")

                    val textContent = extractTextIfReadable(outFile, mimeType, ext, maxChars = 12000)
                    PendingAttachment(
                        displayName = displayName,
                        localPath = outFile.absolutePath,
                        mimeType = mimeType,
                        isImage = false,
                        textPreview = textContent,
                        sizeBytes = if (sizeBytes > 0) sizeBytes else copied
                    )
                }
            }

            result.onSuccess { attachment ->
                val kind = if (attachment.isImage) "画像" else "ファイル"
                _uiState.update {
                    it.copy(
                        pendingAttachment = attachment,
                        statusBanner = "${kind}を添付: ${attachment.displayName}"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBanner = "添付エラー: ${err.message}")
                }
            }
        }
    }

    fun clearPendingAttachment() {
        _uiState.update { it.copy(pendingAttachment = null) }
    }

    private fun decodeAndSaveResizedJpeg(
        resolver: android.content.ContentResolver,
        uri: Uri,
        outFile: File,
        maxEdgePx: Int
    ): Long {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            throw IllegalStateException("画像をデコードできませんでした")
        }

        var sampleSize = 1
        while (srcW / sampleSize > maxEdgePx * 2 || srcH / sampleSize > maxEdgePx * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: throw IllegalStateException("画像の読み込みに失敗しました")

        val finalBitmap = if (decoded.width > maxEdgePx || decoded.height > maxEdgePx) {
            val scale = maxEdgePx.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
            val newW = (decoded.width * scale).toInt().coerceAtLeast(1)
            val newH = (decoded.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, newW, newH, true).also {
                if (it != decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        try {
            FileOutputStream(outFile).use { fos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
        } finally {
            finalBitmap.recycle()
        }
        return outFile.length()
    }

    private fun extractTextIfReadable(
        file: File,
        mimeType: String,
        ext: String,
        maxChars: Int
    ): String? {
        val textExts = setOf(
            "txt", "md", "markdown", "json", "jsonl", "csv", "tsv", "xml", "html", "htm",
            "yaml", "yml", "toml", "ini", "cfg", "conf", "log", "properties",
            "kt", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "hpp",
            "rs", "go", "sh", "bash", "sql", "css", "scss", "gradle", "kts", "tex"
        )
        val looksTextByMeta = mimeType.startsWith("text/") ||
            mimeType.contains("json") ||
            mimeType.contains("xml") ||
            mimeType.contains("javascript") ||
            ext in textExts

        val sampleSize = minOf(file.length(), 4096L).toInt()
        if (sampleSize <= 0) return ""
        val head = ByteArray(sampleSize)
        file.inputStream().use { it.read(head) }
        val hasNullByte = head.any { it == 0.toByte() }
        if (!looksTextByMeta && hasNullByte) return null
        if (hasNullByte) return null

        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return if (raw.length > maxChars) {
            raw.take(maxChars) + "\n...（長文のため先頭${maxChars}文字のみ読み込み）"
        } else {
            raw
        }
    }

    // ---- Settings ----

    fun setThemeMode(mode: AppThemeMode) {
        if (mode == _uiState.value.themeMode) return
        settingsRepo.saveThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun selectModel(option: LlmModelOption) {
        if (option.id == _uiState.value.selectedModelId) return
        settingsRepo.saveSelectedModelId(option.id)
        val isRemote = option.provider == LlmProvider.REMOTE
        _uiState.update { state ->
            val ready = if (isRemote) state.remoteBaseUrl.isNotBlank() else llmManager.isReady
            val backend = if (isRemote) "REMOTE" else llmManager.backendLabel
            val vision = if (isRemote) true else llmManager.supportsVision
            val ttsOk = state.androidTtsReady || voiceEngine.isTtsReady
            val voiceOk = ready && voiceEngine.isVadReady && voiceEngine.isSttReady && ttsOk
            state.copy(
                selectedModelId = option.id,
                llmReady = ready,
                llmBackend = backend,
                supportsVision = vision,
                voiceReady = voiceOk
            )
        }
        if (isRemote) {
            if (llmManager.isReady) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { llmManager.releaseEngine() }
                }
            }
        } else {
            if (_uiState.value.maxContextTokens > 8192) {
                settingsRepo.saveMaxContextTokens(8192)
                _uiState.update { it.copy(maxContextTokens = 8192) }
            }
            if (!llmManager.isReady) {
                refreshAndInitializeModels()
            }
        }
    }

    fun saveRemoteConfig(baseUrl: String, apiKey: String) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanKey = apiKey.trim()
        settingsRepo.saveRemoteConfig(cleanUrl, cleanKey)
        _uiState.update { state ->
            val isRemote = activeModelOption(state).provider == LlmProvider.REMOTE
            state.copy(
                remoteBaseUrl = cleanUrl,
                remoteApiKey = cleanKey,
                llmReady = if (isRemote) cleanUrl.isNotBlank() else state.llmReady
            )
        }
        fetchRemoteModels()
    }

    fun fetchRemoteModels() {
        val url = _uiState.value.remoteBaseUrl
        val key = _uiState.value.remoteApiKey
        if (url.isBlank()) {
            _uiState.update { it.copy(remoteConnected = false) }
            return
        }
        _uiState.update { it.copy(isFetchingRemoteModels = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val res = remoteLlmClient.fetchAvailableModels(url, key)
            res.onSuccess { models ->
                settingsRepo.saveDiscoveredRemoteModels(models)
                _uiState.update { state ->
                    val opts = buildModelOptions(state.inventory, models)
                    var nextSelected = state.selectedModelId
                    if (nextSelected.startsWith("remote:") && opts.none { it.id == nextSelected }) {
                        val rawName = nextSelected.removePrefix("remote:").lowercase(Locale.US).substringBefore(":")
                        val matched = opts.firstOrNull {
                            it.provider == LlmProvider.REMOTE &&
                                (it.modelName.equals(rawName, ignoreCase = true) ||
                                    it.modelName.lowercase(Locale.US).substringBefore(":") == rawName ||
                                    it.modelName.lowercase(Locale.US).contains(rawName))
                        }
                        if (matched != null) {
                            nextSelected = matched.id
                            settingsRepo.saveSelectedModelId(nextSelected)
                        }
                    }
                    state.copy(
                        selectedModelId = nextSelected,
                        discoveredRemoteModels = models,
                        availableModels = opts,
                        remoteConnected = true,
                        isFetchingRemoteModels = false
                    )
                }
            }.onFailure {
                _uiState.update { state ->
                    state.copy(
                        remoteConnected = false,
                        isFetchingRemoteModels = false
                    )
                }
            }
        }
    }

    fun setMaxContextTokens(tokens: Int) {
        if (tokens == _uiState.value.maxContextTokens) return
        settingsRepo.saveMaxContextTokens(tokens)
        _uiState.update { it.copy(maxContextTokens = tokens) }
        if (activeModelOption().provider == LlmProvider.LOCAL) {
            refreshAndInitializeModels()
        }
    }

    fun setTtsEngineMode(mode: TtsEngineMode) {
        settingsRepo.saveTtsEngineMode(mode)
        voiceController.ttsEngineMode = mode
        _uiState.update { it.copy(ttsEngineMode = mode, statusBanner = "TTSエンジン: ${mode.label}") }
        if (mode == TtsEngineMode.KOKORO && !voiceEngine.isTtsReady) {
            val inv = _uiState.value.inventory
            if (inv != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { voiceEngine.ensureTtsLoaded(inv) }
                }
            }
        }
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

    fun setAutoCompactEnabled(enabled: Boolean) {
        settingsRepo.saveAutoCompactEnabled(enabled)
        _uiState.update { it.copy(autoCompactEnabled = enabled) }
    }

    fun saveMemoryFolderPath(path: String) {
        val clean = path.trim().ifBlank { AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH }
        settingsRepo.saveMemoryFolderPath(clean)
        _uiState.update { it.copy(memoryFolderPath = clean, statusBanner = "Memory: $clean") }
        applyConversationSettings()
    }

    fun saveExportFolderPath(path: String) {
        val clean = path.trim().ifBlank { AppSettingsRepository.DEFAULT_EXPORT_FOLDER_PATH }
        settingsRepo.saveExportFolderPath(clean)
        _uiState.update { it.copy(exportFolderPath = clean) }
    }

    fun saveArchiveFolderPath(path: String) {
        val clean = path.trim().ifBlank { AppSettingsRepository.DEFAULT_ARCHIVE_FOLDER_PATH }
        settingsRepo.saveArchiveFolderPath(clean)
        _uiState.update { it.copy(archiveFolderPath = clean) }
    }

    private fun resolveStorageDir(configuredPath: String, fallbackSubdir: String): Pair<File, String> {
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        val clean = configuredPath.trim()
        return if (hasAllFiles && clean.isNotBlank()) {
            val dir = if (clean.startsWith("/")) File(clean) else File(Environment.getExternalStorageDirectory(), clean)
            dir to clean
        } else {
            File(getApplication<Application>().filesDir, fallbackSubdir) to "filesDir/$fallbackSubdir"
        }
    }

    private fun buildCombinedCompactedContext(pinnedFacts: String, blocks: List<String>): String {
        val sb = StringBuilder()
        if (pinnedFacts.isNotBlank()) {
            sb.appendLine("【重要事実】")
            sb.appendLine(pinnedFacts.trim())
        }
        if (blocks.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.appendLine()
            sb.appendLine("【過去の要約ログ】")
            blocks.forEachIndexed { idx, blk ->
                sb.appendLine("[${idx + 1}] ${blk.trim()}")
            }
        }
        return sb.toString().trim()
    }

    private fun parseCompactionResult(raw: String, existingFacts: String): Pair<String, String> {
        val cleaned = raw.trim()
        val factsIdx = cleaned.indexOf("[FACTS]")
        val blockIdx = cleaned.indexOf("[BLOCK]")
        return if (factsIdx >= 0 && blockIdx > factsIdx) {
            val facts = cleaned.substring(factsIdx + "[FACTS]".length, blockIdx).trim().take(1000)
            val block = cleaned.substring(blockIdx + "[BLOCK]".length).trim().take(900)
            facts.ifBlank { existingFacts.take(1000) } to block.ifBlank { cleaned.take(900) }
        } else if (blockIdx >= 0) {
            val block = cleaned.substring(blockIdx + "[BLOCK]".length).trim().take(900)
            existingFacts.take(1000) to block.ifBlank { cleaned.take(900) }
        } else {
            existingFacts.take(1000) to cleaned.take(900)
        }
    }

    private fun archiveDroppedBlock(sessionId: String, sessionTitle: String, block: String) {
        if (block.isBlank()) return
        runCatching {
            val (outDir, _) = resolveStorageDir(_uiState.value.archiveFolderPath, "archive")
            if (!outDir.exists()) outDir.mkdirs()
            val safeTitle = sessionTitle
                .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
                .take(24)
                .ifBlank { "session" }
            val shortId = sessionId.take(8)
            val outFile = File(outDir, "archive_${safeTitle}_${shortId}.md")
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date())
            val entry = buildString {
                if (!outFile.exists()) {
                    appendLine("# MonolithAgent Archived Compaction Blocks")
                    appendLine("- Session: $sessionTitle ($sessionId)")
                    appendLine()
                }
                appendLine("## Archived ($ts)")
                appendLine(block.trim())
                appendLine()
            }
            outFile.appendText(entry, Charsets.UTF_8)
        }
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
        if (!llmManager.isReady || state.isGenerating) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                llmManager.resetConversation(
                history = state.messages.drop(state.compactedCount.coerceIn(0, state.messages.size)),
                systemPrompt = state.systemPrompt,
                enabledToolIds = state.enabledToolIds,
                memoryFolderPath = state.memoryFolderPath,
                compactedSummary = buildCombinedCompactedContext(state.compactedSummary, state.compactedBlocks)
                )
            }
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
            val targetTokens = stateSnap.maxContextTokens.coerceAtMost(16384)
            _uiState.update { it.copy(isInitializing = true, statusBanner = "端末内モデルを確認中...") }
            val inv = ModelPaths.scan(getApplication())
            _uiState.update { it.copy(inventory = inv, availableModels = buildModelOptions(inv, it.discoveredRemoteModels)) }

            var llmOk = false
            var backend = "NONE"
            var visionOk = false
            var banner = ""

            val isRemoteSelected = activeModelOption(_uiState.value).provider == LlmProvider.REMOTE
            if (isRemoteSelected) {
                if (llmManager.isReady) {
                    runCatching { llmManager.releaseEngine() }
                }
                llmOk = stateSnap.remoteBaseUrl.isNotBlank()
                backend = "REMOTE"
                visionOk = true
            } else if (inv.isLlmReady) {
                _uiState.update { it.copy(statusBanner = "LiteRT-LM (${targetTokens / 1024}K) 初期化中...") }
                val res = llmManager.initialize(
                    modelFile = inv.llmModelFile!!,
                    preferGpu = true,
                    maxNumTokens = targetTokens,
                    systemPrompt = stateSnap.systemPrompt,
                    enabledToolIds = stateSnap.enabledToolIds,
                    memoryFolderPath = stateSnap.memoryFolderPath,
                    initialHistory = stateSnap.messages.drop(stateSnap.compactedCount.coerceIn(0, stateSnap.messages.size)),
                    compactedSummary = buildCombinedCompactedContext(stateSnap.compactedSummary, stateSnap.compactedBlocks)
                )
                res.onSuccess { chosen ->
                    llmOk = true
                    backend = chosen
                    visionOk = llmManager.supportsVision
                }.onFailure { err ->
                    banner = "LLM初期化エラー(${targetTokens / 1024}K): ${err.message}"
                }
            } else {
                banner = "Gemma 4 (.litertlm) 未配置"
            }

            // Keep Sherpa-ONNX (VAD/STT/Kokoro ~250-600MB) lazy-loaded until voice input or live mode is used
            val voiceFilesPresent = inv.isVadReady && inv.isSttReady

            val ttsOk = androidTts.isReady || voiceEngine.isTtsReady
            val voiceOk = llmOk && voiceFilesPresent && ttsOk
            if (banner.isEmpty() && !llmOk) {
                banner = "モデルを配置してください"
            }

            _uiState.update { state ->
                val isRemote = activeModelOption(state).provider == LlmProvider.REMOTE
                val finalReady = if (isRemote) state.remoteBaseUrl.isNotBlank() else llmOk
                val finalBackend = if (isRemote) "REMOTE" else backend
                val finalVision = if (isRemote) true else visionOk
                val finalVoiceOk = finalReady && voiceFilesPresent && ttsOk
                state.copy(
                    isInitializing = false,
                    llmReady = finalReady,
                    llmBackend = finalBackend,
                    supportsVision = finalVision,
                    voiceReady = finalVoiceOk,
                    statusBanner = if (isRemote) "" else banner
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
                    compactedSummary = "",
                    compactedBlocks = emptyList(),
                    compactedCount = 0,
                    pendingAttachment = null,
                    queuedInputs = emptyList(),
                    recentToolLog = null
                )
            }
            if (llmManager.isReady && !_uiState.value.isInitializing) {
                runCatching { llmManager.resetConversation(
                    history = emptyList(),
                    systemPrompt = _uiState.value.systemPrompt,
                    enabledToolIds = _uiState.value.enabledToolIds
                ) }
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
                    compactedSummary = target.compactedSummary,
                    compactedBlocks = target.compactedBlocks,
                    compactedCount = target.compactedCount.coerceIn(0, target.messages.size),
                    pendingAttachment = null,
                    queuedInputs = emptyList(),
                    recentToolLog = null
                )
            }
            if (llmManager.isReady) {
                runCatching { llmManager.resetConversation(
                    history = target.messages.drop(target.compactedCount.coerceIn(0, target.messages.size)),
                    systemPrompt = _uiState.value.systemPrompt,
                    enabledToolIds = _uiState.value.enabledToolIds,
                    memoryFolderPath = _uiState.value.memoryFolderPath,
                    compactedSummary = buildCombinedCompactedContext(target.compactedSummary, target.compactedBlocks)
                ) }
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
                        pendingAttachment = null,
                        recentToolLog = null
                    )
                }
                if (llmManager.isReady) {
                    runCatching { llmManager.resetConversation(emptyList(), _uiState.value.systemPrompt, _uiState.value.enabledToolIds) }
                }
            } else if (wasActive) {
                val next = remaining.first()
                _uiState.update {
                    it.copy(
                        sessions = remaining,
                        activeSessionId = next.id,
                        activeSessionTitle = next.title,
                        messages = next.messages,
                        compactedSummary = next.compactedSummary,
                        compactedBlocks = next.compactedBlocks,
                        compactedCount = next.compactedCount.coerceIn(0, next.messages.size),
                        pendingAttachment = null,
                        recentToolLog = null
                    )
                }
                if (llmManager.isReady) {
                    runCatching {
                        llmManager.resetConversation(
                            history = next.messages.drop(next.compactedCount.coerceIn(0, next.messages.size)),
                            systemPrompt = _uiState.value.systemPrompt,
                            enabledToolIds = _uiState.value.enabledToolIds,
                            memoryFolderPath = _uiState.value.memoryFolderPath,
                            compactedSummary = buildCombinedCompactedContext(next.compactedSummary, next.compactedBlocks)
                        )
                    }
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
        if (finalPrompt.isEmpty() && targetMsg.attachmentPath == null) return

        val preceding = state.messages.take(idx)
        val carriedAttachment = if (targetMsg.attachmentPath != null && File(targetMsg.attachmentPath).exists()) {
            PendingAttachment(
                displayName = targetMsg.attachmentName ?: File(targetMsg.attachmentPath).name,
                localPath = targetMsg.attachmentPath,
                mimeType = if (targetMsg.isImageAttachment) "image/jpeg" else "application/octet-stream",
                isImage = targetMsg.isImageAttachment,
                textPreview = if (!targetMsg.isImageAttachment) {
                    extractTextIfReadable(
                        File(targetMsg.attachmentPath),
                        "text/plain",
                        File(targetMsg.attachmentPath).extension.lowercase(Locale.US),
                        12000
                    )
                } else null,
                sizeBytes = File(targetMsg.attachmentPath).length()
            )
        } else null

        viewModelScope.launch {
            stopGeneration()
            val keepCompacted = idx >= _uiState.value.compactedCount
            val nextSummary = if (keepCompacted) _uiState.value.compactedSummary else ""
            val nextBlocks = if (keepCompacted) _uiState.value.compactedBlocks else emptyList()
            val nextCompactedCount = if (keepCompacted) _uiState.value.compactedCount.coerceIn(0, preceding.size) else 0
            _uiState.update {
                it.copy(
                    messages = preceding,
                    compactedSummary = nextSummary,
                    compactedBlocks = nextBlocks,
                    compactedCount = nextCompactedCount,
                    pendingAttachment = carriedAttachment,
                    activeSessionTitle = if (preceding.isEmpty()) finalPrompt.replace("\n", " ").take(28).ifBlank { "新しいチャット" } else it.activeSessionTitle,
                    recentToolLog = null
                )
            }
            if (llmManager.isReady) {
                runCatching {
                    llmManager.resetConversation(
                        history = preceding.drop(nextCompactedCount),
                        systemPrompt = _uiState.value.systemPrompt,
                        enabledToolIds = _uiState.value.enabledToolIds,
                        memoryFolderPath = _uiState.value.memoryFolderPath,
                        compactedSummary = buildCombinedCompactedContext(nextSummary, nextBlocks)
                    )
                }
            }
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
        sb.appendLine("- Backend: ${state.llmBackend} / Vision: ${state.supportsVision} / Context: ${state.maxContextTokens} / TTS: ${state.ttsEngineMode.label}")
        sb.appendLine()
        for (msg in state.messages) {
            val roleLabel = when (msg.role) {
                MessageRole.USER -> "USER"
                MessageRole.ASSISTANT -> "MONOLITH"
                MessageRole.SYSTEM -> "SYSTEM"
            }
            val modeTag = if (msg.mode == InteractionMode.VOICE) " [VOICE]" else ""
            sb.appendLine("## $roleLabel$modeTag (${fmt.format(Date(msg.timestampMs))})")
            if (msg.attachmentName != null) {
                sb.appendLine("- Attachment: `${msg.attachmentName}`")
            }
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

        val (outDir, baseDisplay) = resolveStorageDir(_uiState.value.exportFolderPath, "exports")
        if (!outDir.exists()) outDir.mkdirs()
        val outFile = File(outDir, fileName)
        runCatching { outFile.writeText(markdown, Charsets.UTF_8) }
        val displayPath = "$baseDisplay/$fileName"
        _uiState.update { it.copy(statusBanner = "履歴を出力: $displayPath") }
        return markdown to displayPath
    }

    fun removeQueuedInput(id: String) {
        _uiState.update { state ->
            state.copy(queuedInputs = state.queuedInputs.filterNot { it.id == id })
        }
    }

    fun clearQueuedInputs() {
        _uiState.update { it.copy(queuedInputs = emptyList()) }
    }

    fun sendQueuedInputNow(id: String) {
        val stateNow = _uiState.value
        if (stateNow.isGenerating || !stateNow.llmReady) return
        val target = stateNow.queuedInputs.firstOrNull { it.id == id } ?: return
        _uiState.update { s -> s.copy(queuedInputs = s.queuedInputs.filterNot { it.id == id }) }
        sendUserMessage(
            rawText = target.text,
            mode = target.mode,
            explicitAttachment = target.attachment,
            fromQueue = true
        )
    }

    fun sendUserMessage(
        rawText: String,
        mode: InteractionMode = InteractionMode.TEXT,
        explicitAttachment: PendingAttachment? = null,
        fromQueue: Boolean = false
    ) {
        val stateNow = _uiState.value
        val attachment = if (fromQueue) explicitAttachment else stateNow.pendingAttachment
        val trimmed = rawText.trim()
        if ((trimmed.isEmpty() && attachment == null) || !stateNow.llmReady) return

        // While generating, enqueue input instead of interrupting the ongoing answer.
        if (!fromQueue && stateNow.isGenerating) {
            val queued = QueuedInput(
                text = trimmed,
                mode = mode,
                attachment = attachment
            )
            _uiState.update { state ->
                state.copy(
                    queuedInputs = state.queuedInputs + queued,
                    pendingAttachment = if (attachment != null) null else state.pendingAttachment
                )
            }
            return
        }

        val displayUserText = when {
            trimmed.isNotEmpty() -> trimmed
            attachment?.isImage == true -> "この画像について説明してください。"
            else -> "この添付ファイルの内容を確認してください。"
        }

        val llmPrompt = when {
            attachment == null -> displayUserText
            attachment.isImage -> displayUserText
            attachment.textPreview != null -> {
                "[添付ファイル: ${attachment.displayName}]\n```\n${attachment.textPreview}\n```\n\n$displayUserText"
            }
            else -> {
                "[添付ファイル: ${attachment.displayName} (MIME: ${attachment.mimeType}, 保存パス: ${attachment.localPath})]\n" +
                    "※テキスト以外のバイナリファイルです。必要に応じて説明または案内してください。\n\n$displayUserText"
            }
        }
        val imagePathForLlm = if (attachment?.isImage == true) attachment.localPath else null

        activeGenJob?.cancel()
        remoteLlmClient.cancelActiveRequest()
        if (llmManager.isReady) { viewModelScope.launch(Dispatchers.IO) { llmManager.cancelActiveGeneration() } }
        if (voiceController.isRunning && !fromQueue) {
            voiceController.interruptOutput()
        }

        val userMsg = ChatMessage(
            role = MessageRole.USER,
            text = displayUserText,
            mode = mode,
            attachmentName = attachment?.displayName,
            attachmentPath = attachment?.localPath,
            isImageAttachment = attachment?.isImage == true
        )
        val selectedOptPre = activeModelOption(stateNow)
        val assistantMsg = ChatMessage(
            role = MessageRole.ASSISTANT,
            text = "",
            thought = "",
            toolLogs = emptyList(),
            mode = mode,
            isStreaming = true,
            statusText = if (selectedOptPre.provider == LlmProvider.REMOTE) "Connecting..." else "Processing..."
        )
        activeAssistantMsgId = assistantMsg.id

        _uiState.update { state ->
            val newTitle = if (state.messages.isEmpty()) {
                displayUserText.replace("\n", " ").take(28).ifBlank { "新しいチャット" }
            } else {
                state.activeSessionTitle
            }
            val bannerMsg = if (imagePathForLlm != null && !state.supportsVision) {
                "現在のモデルは画像入力非対応のためテキストのみ送信しました"
            } else {
                ""
            }
            state.copy(
                activeSessionTitle = newTitle,
                messages = state.messages + userMsg + assistantMsg,
                pendingAttachment = null,
                isGenerating = true,
                recentToolLog = null,
                statusBanner = bannerMsg
            )
        }
        persistActiveSession()
        AgentForegroundService.start(getApplication(), "タスク実行中...")

        // Always allocate a voice epoch so toggling voice mode ON/OFF mid-stream works seamlessly
        val voiceEpoch = voiceController.markGenerationStarted()
        val chunker = SentenceChunker()

        val selectedOpt = activeModelOption(stateNow)
        val priorHistory = stateNow.messages.drop(stateNow.compactedCount.coerceIn(0, stateNow.messages.size))

        activeGenJob = viewModelScope.launch(Dispatchers.Default) {
            try {
            val streamLock = Any()
            val pendingThoughtBuf = StringBuilder()
            val pendingTextBuf = StringBuilder()
            var lastFlushMs = 0L

            fun flushStreamBuffers(force: Boolean = false) {
                val now = System.currentTimeMillis()
                val thoughtChunk: String
                val textChunk: String
                synchronized(streamLock) {
                    if (!force && now - lastFlushMs < 45L) return
                    if (pendingThoughtBuf.isEmpty() && pendingTextBuf.isEmpty()) return
                    thoughtChunk = pendingThoughtBuf.toString()
                    textChunk = pendingTextBuf.toString()
                    pendingThoughtBuf.setLength(0)
                    pendingTextBuf.setLength(0)
                    lastFlushMs = now
                }
                updateAssistantMessage(assistantMsg.id) { msg ->
                    val nextThought = if (thoughtChunk.isNotEmpty()) msg.thought + thoughtChunk else msg.thought
                    val nextText = if (textChunk.isNotEmpty()) {
                        (msg.text + textChunk).replace(Regex("^\\[VOICE_MODE\\]\\s*"), "")
                    } else msg.text
                    val nextStatus = when {
                        nextText.isNotBlank() -> ""
                        nextThought.isNotBlank() -> "Thinking..."
                        else -> msg.statusText
                    }
                    msg.copy(thought = nextThought, text = nextText, statusText = nextStatus)
                }
            }

            val onThought: (String) -> Unit = { delta ->
                synchronized(streamLock) { pendingThoughtBuf.append(delta) }
                flushStreamBuffers(force = false)
            }
            val onText: (String) -> Unit = { delta ->
                synchronized(streamLock) { pendingTextBuf.append(delta) }
                flushStreamBuffers(force = false)

                if (voiceController.isRunning) {
                    for (clause in chunker.append(delta)) {
                        voiceController.enqueueSpeechClause(voiceEpoch, clause)
                    }
                }
            }

            val result = if (selectedOpt.provider == LlmProvider.REMOTE) {
                remoteLlmClient.streamReply(
                    baseUrl = stateNow.remoteBaseUrl,
                    apiKey = stateNow.remoteApiKey,
                    modelName = selectedOpt.modelName,
                    systemPrompt = stateNow.systemPrompt,
                    memoryFolderPath = stateNow.memoryFolderPath,
                    compactedSummary = buildCombinedCompactedContext(stateNow.compactedSummary, stateNow.compactedBlocks),
                    history = priorHistory,
                    userText = llmPrompt,
                    mode = mode,
                    maxContextTokens = stateNow.maxContextTokens,
                    enabledToolIds = stateNow.enabledToolIds,
                    imageFilePath = imagePathForLlm,
                    autoCompactEnabled = stateNow.autoCompactEnabled,
                    onStatusChanged = { st ->
                        AgentForegroundService.updateStatus(getApplication(), st)
                        updateAssistantMessage(assistantMsg.id) { msg ->
                            if (msg.text.isBlank()) msg.copy(statusText = st) else msg
                        }
                    },
                    onThoughtDelta = onThought,
                    onTextDelta = onText
                )
            } else {
                llmManager.streamReply(
                    userText = llmPrompt,
                    mode = mode,
                    imageFilePath = imagePathForLlm,
                    autoCompactEnabled = stateNow.autoCompactEnabled,
                    onStatusChanged = { st ->
                        AgentForegroundService.updateStatus(getApplication(), st)
                        updateAssistantMessage(assistantMsg.id) { msg ->
                            if (msg.text.isBlank()) msg.copy(statusText = st) else msg
                        }
                    },
                    onThoughtDelta = onThought,
                    onTextDelta = onText
                )
            }

            flushStreamBuffers(force = true)

            if (voiceController.isRunning) {
                chunker.flush()?.let { tail ->
                    voiceController.enqueueSpeechClause(voiceEpoch, tail)
                }
                voiceController.markGenerationFinished(voiceEpoch)
            }

            result.onFailure { err ->
                val isCancel = err is kotlinx.coroutines.CancellationException ||
                    err.message.orEmpty().contains("cancelled", ignoreCase = true) ||
                    err.message.orEmpty().contains("canceled", ignoreCase = true)
                updateAssistantMessage(assistantMsg.id) { msg ->
                    val errText = when {
                        isCancel -> msg.text
                        msg.text.isBlank() -> "エラー: ${err.message}"
                        else -> msg.text
                    }
                    msg.copy(text = errText, isStreaming = false, statusText = "")
                }
            }.onSuccess {
                updateAssistantMessage(assistantMsg.id) { msg ->
                    msg.copy(
                        text = msg.text.replace(Regex("^\\[VOICE_MODE\\]\\s*"), "").trim(),
                        isStreaming = false,
                        statusText = ""
                    )
                }
            }

            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateAssistantMessage(assistantMsg.id) { msg ->
                    val errText = if (msg.text.isBlank()) "エラー: ${t.message ?: t.javaClass.simpleName}" else msg.text
                    msg.copy(text = errText, isStreaming = false, statusText = "")
                }
            } finally {
                var nextQueued: QueuedInput? = null
                if (activeAssistantMsgId == assistantMsg.id) {
                    AgentForegroundService.stop(getApplication())
                    activeAssistantMsgId = null
                    _uiState.update { state ->
                        val head = state.queuedInputs.firstOrNull()
                        if (head != null) {
                            nextQueued = head
                            state.copy(
                                isGenerating = false,
                                queuedInputs = state.queuedInputs.drop(1)
                            )
                        } else {
                            state.copy(isGenerating = false)
                        }
                    }
                }
                persistActiveSession()
                val dispatchNext = nextQueued
                if (dispatchNext != null) {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        sendUserMessage(
                            rawText = dispatchNext.text,
                            mode = dispatchNext.mode,
                            explicitAttachment = dispatchNext.attachment,
                            fromQueue = true
                        )
                    }
                } else {
                    checkAutoCompaction()
                }
            }
        }
    }

    /**
     * Freely toggles Voice Mode ON/OFF at any time — NEVER cancels ongoing LLM text generation.
     */
    fun consumeDictationText() {
        _uiState.update { it.copy(pendingDictationText = null) }
    }

    fun toggleDictation(hasAudioPermission: Boolean) {
        if (!hasAudioPermission) {
            _uiState.update { it.copy(statusBanner = "マイク権限を許可してください") }
            return
        }
        if (_uiState.value.isDictating || voiceController.isDictating) {
            voiceController.stopDictation(transcribeCaptured = true)
            return
        }
        if (_uiState.value.isVoiceModeActive) {
            voiceController.stopDictation(transcribeCaptured = false)
        voiceController.stop()
            _uiState.update { it.copy(isVoiceModeActive = false, voiceState = VoiceState.IDLE) }
        }
        val inv = _uiState.value.inventory
        if (inv == null || !inv.isVadReady || !inv.isSttReady) {
            _uiState.update {
                it.copy(
                    showSetupDialog = true,
                    statusBanner = "VAD/STTモデルが未配置です"
                )
            }
            return
        }
        val startAction = {
            val started = voiceController.startDictation(
                onStatusChanged = { st ->
                    _uiState.update { it.copy(dictationStatus = st) }
                },
                onResult = { text ->
                    val cur = _draftText.value
                    val next = if (cur.isBlank()) text else "$cur $text"
                    updateDraftText(next)
                },
                onFinished = {
                    _uiState.update { it.copy(isDictating = false, dictationStatus = "") }
                }
            )
            _uiState.update { it.copy(isDictating = started, dictationStatus = if (started) it.dictationStatus else "") }
        }
        if (!voiceEngine.isVadReady || !voiceEngine.isSttReady) {
            _uiState.update { it.copy(isDictating = true, dictationStatus = "音声モデル読込中...") }
            viewModelScope.launch(Dispatchers.IO) {
                val wantKokoro = _uiState.value.ttsEngineMode == TtsEngineMode.KOKORO
                val ok = runCatching { voiceEngine.initialize(inv, loadTts = wantKokoro) }.isSuccess
                if (ok && voiceEngine.isVadReady && voiceEngine.isSttReady) {
                    startAction()
                } else {
                    _uiState.update { it.copy(isDictating = false, dictationStatus = "", statusBanner = "音声エンジン読込失敗") }
                }
            }
        } else {
            startAction()
        }
    }

    fun toggleVoiceMode(hasAudioPermission: Boolean) {
        if (_uiState.value.isDictating || voiceController.isDictating) {
            voiceController.stopDictation(transcribeCaptured = false)
            _uiState.update { it.copy(isDictating = false, dictationStatus = "") }
        }
        if (!hasAudioPermission) {
            _uiState.update { it.copy(statusBanner = "マイク権限を許可してください") }
            return
        }
        if (_uiState.value.isVoiceModeActive) {
            voiceController.stopDictation(transcribeCaptured = false)
        voiceController.stop()
            _uiState.update {
                it.copy(
                    isVoiceModeActive = false,
                    voiceState = VoiceState.IDLE,
                    statusBanner = ""
                )
            }
        } else {
            val inv = _uiState.value.inventory
            if (inv == null || !inv.isVadReady || !inv.isSttReady) {
                _uiState.update {
                    it.copy(
                        showSetupDialog = true,
                        statusBanner = "VAD/STTモデルが未配置です"
                    )
                }
                return
            }
            if (!voiceEngine.isVadReady || !voiceEngine.isSttReady) {
                _uiState.update { it.copy(statusBanner = "音声モデル読込中...") }
                viewModelScope.launch(Dispatchers.IO) {
                    val wantKokoro = _uiState.value.ttsEngineMode == TtsEngineMode.KOKORO
                    val ok = runCatching { voiceEngine.initialize(inv, loadTts = wantKokoro) }.isSuccess
                    if (ok && voiceEngine.isVadReady && voiceEngine.isSttReady) {
                        val started = voiceController.start(currentlyGenerating = _uiState.value.isGenerating)
                        _uiState.update {
                            it.copy(
                                isVoiceModeActive = started,
                                statusBanner = if (started) "" else "音声パイプライン開始失敗"
                            )
                        }
                    } else {
                        _uiState.update { it.copy(statusBanner = "音声エンジン読込失敗") }
                    }
                }
            } else {
                val started = voiceController.start(currentlyGenerating = _uiState.value.isGenerating)
                _uiState.update {
                    it.copy(
                        isVoiceModeActive = started,
                        statusBanner = if (started) "" else "音声パイプライン開始失敗"
                    )
                }
            }
        }
    }

    private fun checkAutoCompaction() {
        val state = _uiState.value
        if (!state.autoCompactEnabled || !state.llmReady || state.isGenerating || state.isCompacting) return
        val safeOffset = state.compactedCount.coerceIn(0, state.messages.size)
        val uncompacted = state.messages.drop(safeOffset)
        if (uncompacted.size < 4) return

        val promptTok = ToolCatalog.estimateTextTokens(state.systemPrompt) + 45
        val toolsTok = ToolCatalog.estimateToolsTokens(state.enabledToolIds)
        val combinedSummary = buildCombinedCompactedContext(state.compactedSummary, state.compactedBlocks)
        val summaryTok = ToolCatalog.estimateTextTokens(combinedSummary)
        val msgTok = uncompacted.sumOf { m ->
            ToolCatalog.estimateTextTokens(m.text) +
                (if (m.thought.isNotBlank()) ToolCatalog.estimateTextTokens(m.thought) / 2 else 0) +
                (if (m.isImageAttachment) 256 else 0)
        }
        val total = promptTok + toolsTok + summaryTok + msgTok
        val ratio = total.toFloat() / state.maxContextTokens.coerceAtLeast(1).toFloat()
        if (ratio >= 0.80f) {
            compactContext(isAuto = true)
        }
    }

    fun compactContext(isAuto: Boolean = false) {
        val state = _uiState.value
        if (!state.llmReady || state.isGenerating || state.isCompacting) return
        val safeOffset = state.compactedCount.coerceIn(0, state.messages.size)
        val uncompacted = state.messages.drop(safeOffset)
        if (uncompacted.size < 2) {
            if (!isAuto) _uiState.update { it.copy(statusBanner = "圧縮対象なし") }
            return
        }

        val keepTail = if (uncompacted.size >= 4) 2 else 0
        val toCompact = if (keepTail > 0) uncompacted.dropLast(keepTail) else uncompacted
        val remainingTail = if (keepTail > 0) state.messages.takeLast(keepTail) else emptyList()
        val newCompactedCount = state.messages.size - remainingTail.size
        val sessionIdSnap = state.activeSessionId
        val sessionTitleSnap = state.activeSessionTitle

        _uiState.update { it.copy(isCompacting = true, statusBanner = if (isAuto) "自動圧縮中..." else "圧縮中...") }
        val selectedOpt = activeModelOption(state)
        viewModelScope.launch(Dispatchers.Default) {
            val res = if (selectedOpt.provider == LlmProvider.REMOTE) {
                remoteLlmClient.summarizeForCompaction(
                    baseUrl = state.remoteBaseUrl,
                    apiKey = state.remoteApiKey,
                    modelName = selectedOpt.modelName,
                    messagesToCompact = toCompact,
                    previousSummary = state.compactedSummary
                )
            } else {
                llmManager.summarizeForCompaction(toCompact, state.compactedSummary)
            }
            res.onSuccess { rawOut ->
                val (newFacts, newBlock) = parseCompactionResult(rawOut, state.compactedSummary)
                val nextBlocks = state.compactedBlocks.toMutableList()
                if (newBlock.isNotBlank()) {
                    nextBlocks.add(newBlock)
                }
                while (nextBlocks.size > MAX_COMPACTED_BLOCKS) {
                    val dropped = nextBlocks.removeAt(0)
                    archiveDroppedBlock(sessionIdSnap, sessionTitleSnap, dropped)
                }
                val combined = buildCombinedCompactedContext(newFacts, nextBlocks)
                if (llmManager.isReady) {
                    runCatching {
                        llmManager.resetConversation(
                            history = remainingTail,
                            systemPrompt = _uiState.value.systemPrompt,
                            enabledToolIds = _uiState.value.enabledToolIds,
                            memoryFolderPath = _uiState.value.memoryFolderPath,
                            compactedSummary = combined
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        compactedSummary = newFacts,
                        compactedBlocks = nextBlocks,
                        compactedCount = newCompactedCount,
                        isCompacting = false,
                        statusBanner = if (isAuto) "自動圧縮完了" else "圧縮完了"
                    )
                }
                persistActiveSession()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCompacting = false,
                        statusBanner = "圧縮失敗: ${err.message}"
                    )
                }
            }
        }
    }

    companion object {
        private const val MAX_COMPACTED_BLOCKS = 3
    }

    fun stopGeneration() {
        AgentForegroundService.stop(getApplication())
        if (llmManager.isReady) { viewModelScope.launch(Dispatchers.IO) { llmManager.cancelActiveGeneration() } }
        remoteLlmClient.cancelActiveRequest()
        voiceController.interruptOutput()
        activeGenJob?.cancel()
        activeAssistantMsgId = null
        _uiState.update { state ->
            state.copy(
                isGenerating = false,
                messages = state.messages.map { if (it.isStreaming) it.copy(isStreaming = false, statusText = "") else it }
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
            messages = state.messages.map { it.copy(isStreaming = false) },
            compactedSummary = state.compactedSummary,
            compactedBlocks = state.compactedBlocks,
            compactedCount = state.compactedCount.coerceIn(0, state.messages.size)
        )
        _uiState.update { s ->
            val others = s.sessions.filterNot { it.id == updated.id }
            s.copy(sessions = listOf(updated) + others)
        }
        viewModelScope.launch(Dispatchers.IO) {
            sessionRepo.save(updated)
        }
    }

    fun releaseVoiceEngineIfIdle() {
        val state = _uiState.value
        if (!state.isVoiceModeActive && !state.isDictating && !voiceController.isRunning && !voiceController.isDictating) {
            if (voiceEngine.isVadReady || voiceEngine.isSttReady || voiceEngine.isTtsReady) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { voiceEngine.release() }
                }
            }
        }
    }

    override fun onCleared() {
        AgentForegroundService.stop(getApplication())
        voiceController.stopDictation(transcribeCaptured = false)
        voiceController.stop()
        androidTts.release()
        voiceEngine.release()
        viewModelScope.launch { llmManager.close() }
        super.onCleared()
    }
}
