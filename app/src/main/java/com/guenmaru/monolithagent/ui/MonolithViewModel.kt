package com.guenmaru.monolithagent.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guenmaru.monolithagent.audio.AndroidTtsEngine
import com.guenmaru.monolithagent.audio.IrodoriTtsEngine
import com.guenmaru.monolithagent.audio.SentenceChunker
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine
import com.guenmaru.monolithagent.audio.VoicePipelineController
import com.guenmaru.monolithagent.audio.VoiceState
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.AppThemeMode
import com.guenmaru.monolithagent.data.LlmModelOption
import com.guenmaru.monolithagent.data.LlmProvider
import com.guenmaru.monolithagent.data.LocalRagMode
import com.guenmaru.monolithagent.data.RemoteEndpointPreset
import com.guenmaru.monolithagent.data.ResourceLimitMode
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
import com.guenmaru.monolithagent.rag.LocalRagManager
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class QueuedInput(
    val id: String = java.util.UUID.randomUUID().toString(),
    val sessionId: String = "",
    val text: String,
    val mode: InteractionMode = InteractionMode.TEXT,
    val attachment: PendingAttachment? = null
)

data class ProfilerSnapshot(
    val ttftMs: Long? = null,
    val tokensPerSec: Float = 0f,
    val lastOutputTokens: Int = 0,
    val lastDurationMs: Long = 0L,
    val appRamMb: Int = 0,
    val appGpuRamMb: Int = 0,
    val appRssMb: Int = 0,
    val availRamMb: Int = 0,
    val totalRamMb: Int = 0,
    val isLowMemory: Boolean = false,
    val thermalLabel: String = "OK",
    val isThrottled: Boolean = false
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
    val remotePresets: List<RemoteEndpointPreset> = emptyList(),
    val activeRemotePresetId: String = "",
    val discoveredRemoteModels: List<String> = emptyList(),
    val discoveredModelsByPreset: Map<String, List<String>> = emptyMap(),
    val presetConnected: Map<String, Boolean> = emptyMap(),
    val remoteConnected: Boolean? = null,
    val isFetchingRemoteModels: Boolean = false,
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val irodoriVoice: String = "a",
    val irodoriVoiceOptions: List<Pair<String, String>> = IrodoriTtsEngine.VOICE_OPTIONS,
    val isCapturingIrodoriVoice: Boolean = false,
    val ttsSpeechRate: Float = 1.05f,
    val androidTtsReady: Boolean = false,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
    val autoCompactEnabled: Boolean = true,
    val resourceLimitMode: ResourceLimitMode = ResourceLimitMode.AUTO,
    val visionEnabled: Boolean = false,
    val localRagMode: LocalRagMode = LocalRagMode.AUTO,
    val ragFileCount: Int = 0,
    val ragChunkCount: Int = 0,
    val isRagIndexing: Boolean = false,
    val isAppInBackground: Boolean = false,
    val profiler: ProfilerSnapshot = ProfilerSnapshot(),
    val showProfilerDialog: Boolean = false,
    val memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH,
    val skillsFolderPath: String = AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH,
    val modelsFolderPath: String = AppSettingsRepository.DEFAULT_MODELS_FOLDER_PATH,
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
    val generatingSessionId: String? = null,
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
            remotePresets = initialSettings.remotePresets,
            activeRemotePresetId = initialSettings.activeRemotePresetId,
            discoveredRemoteModels = initialSettings.discoveredRemoteModels,
            discoveredModelsByPreset = initialSettings.discoveredModelsByPreset,
            maxContextTokens = initialSettings.maxContextTokens,
            ttsEngineMode = initialSettings.ttsEngineMode,
            ttsSpeakerId = initialSettings.ttsSpeakerId,
            irodoriVoice = initialSettings.irodoriVoice,
            ttsSpeechRate = initialSettings.ttsSpeechRate,
            systemPrompt = initialSettings.systemPrompt,
            enabledToolIds = initialSettings.enabledToolIds,
            autoCompactEnabled = initialSettings.autoCompactEnabled,
            resourceLimitMode = initialSettings.resourceLimitMode,
            visionEnabled = initialSettings.visionEnabled,
            localRagMode = initialSettings.localRagMode,
            memoryFolderPath = initialSettings.memoryFolderPath,
            skillsFolderPath = initialSettings.skillsFolderPath,
            modelsFolderPath = initialSettings.modelsFolderPath,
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

    @Volatile
    private var activeGenSessionId: String? = null

    private fun appendToolLog(log: String) {
        val msgId = activeAssistantMsgId
        val genSid = activeGenSessionId
        _uiState.update { state ->
            val updatedMsgs = if (msgId != null && (genSid == null || state.activeSessionId == genSid)) {
                state.messages.map { m ->
                    if (m.id == msgId) m.copy(toolLogs = m.toolLogs + log) else m
                }
            } else {
                state.messages
            }
            val updatedSessions = if (msgId != null && genSid != null) {
                state.sessions.map { sess ->
                    if (sess.id == genSid) {
                        sess.copy(messages = sess.messages.map { m ->
                            if (m.id == msgId) m.copy(toolLogs = m.toolLogs + log) else m
                        })
                    } else sess
                }
            } else {
                state.sessions
            }
            state.copy(recentToolLog = log, messages = updatedMsgs, sessions = updatedSessions)
        }
    }

    private val llmManager = LiteRtLmEngineManager(application) { log -> appendToolLog(log) }

    private val remoteLlmClient = RemoteLlmClient(application) { log -> appendToolLog(log) }

    private val ragManager = LocalRagManager.getShared(application)

    private fun effectiveToolIds(state: MonolithUiState): Set<String> {
        val ragToolActive = state.localRagMode == LocalRagMode.AUTO && state.inventory?.isEmbeddingReady == true
        return if (ragToolActive) state.enabledToolIds + "searchMemory" else state.enabledToolIds - "searchMemory"
    }

    private fun buildModelOptions(
        inv: ModelInventory?,
        presets: List<RemoteEndpointPreset>,
        discoveredByPreset: Map<String, List<String>>
    ): List<LlmModelOption> {
        val list = mutableListOf<LlmModelOption>()
        val localFiles = inv?.llmModelFiles.orEmpty()
        if (localFiles.isNotEmpty()) {
            for (file in localFiles) {
                val label = file.nameWithoutExtension.ifBlank { file.name }
                list += LlmModelOption(
                    id = "local:${file.name}",
                    label = label,
                    provider = LlmProvider.LOCAL,
                    modelName = file.absolutePath,
                    presetId = null,
                    providerLabel = "LOCAL"
                )
            }
        } else {
            list += LlmModelOption(
                id = AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID,
                label = "Gemma 4",
                provider = LlmProvider.LOCAL,
                modelName = "Gemma 4",
                presetId = null,
                providerLabel = "LOCAL"
            )
        }
        for (preset in presets) {
            val names = linkedSetOf<String>()
            names.addAll(discoveredByPreset[preset.id].orEmpty())
            if (names.isEmpty()) {
                when (preset.id) {
                    "preset_home_pc" -> names.addAll(AppSettingsRepository.PRESET_REMOTE_MODELS)
                    "preset_mobiinfer" -> names.add("Qwen4-35B-A3B")
                    else -> names.add("default")
                }
            }
            for (name in names) {
                list += LlmModelOption(
                    id = "remote:${preset.id}:$name",
                    label = name,
                    provider = LlmProvider.REMOTE,
                    modelName = name,
                    presetId = preset.id,
                    providerLabel = preset.name.ifBlank { "REMOTE" },
                    baseUrl = preset.baseUrl,
                    apiKey = preset.apiKey
                )
            }
        }
        return list
    }

    private fun resolveRemoteEndpoint(state: MonolithUiState, opt: LlmModelOption): Pair<String, String> {
        val preset = opt.presetId?.let { pid -> state.remotePresets.firstOrNull { it.id == pid } }
        val url = opt.baseUrl.ifBlank { preset?.baseUrl ?: state.remoteBaseUrl }
        val key = opt.apiKey.ifBlank { preset?.apiKey ?: state.remoteApiKey }
        return url to key
    }

    private fun resolveLocalModelFile(inv: ModelInventory?, option: LlmModelOption): File? {
        val files = inv?.llmModelFiles.orEmpty()
        if (files.isEmpty()) return inv?.llmModelFile
        return files.firstOrNull { it.absolutePath == option.modelName || "local:${it.name}" == option.id }
            ?: files.firstOrNull()
    }

    fun activeModelOption(state: MonolithUiState = _uiState.value): LlmModelOption {
        val exact = state.availableModels.firstOrNull { it.id == state.selectedModelId }
        if (exact != null) return exact
        if (state.selectedModelId.startsWith("remote:")) {
            val rest = state.selectedModelId.removePrefix("remote:")
            val matchedPreset = state.remotePresets.firstOrNull { rest.startsWith("${it.id}:") }
            if (matchedPreset != null) {
                val modelName = rest.removePrefix("${matchedPreset.id}:").ifBlank { "default" }
                return state.availableModels.firstOrNull {
                    it.provider == LlmProvider.REMOTE && it.presetId == matchedPreset.id && it.modelName == modelName
                } ?: state.availableModels.firstOrNull {
                    it.provider == LlmProvider.REMOTE && it.presetId == matchedPreset.id
                } ?: LlmModelOption(
                    id = state.selectedModelId,
                    label = modelName,
                    provider = LlmProvider.REMOTE,
                    modelName = modelName,
                    presetId = matchedPreset.id,
                    providerLabel = matchedPreset.name.ifBlank { "REMOTE" },
                    baseUrl = matchedPreset.baseUrl,
                    apiKey = matchedPreset.apiKey
                )
            }
            val legacyName = rest
            return state.availableModels.firstOrNull {
                it.provider == LlmProvider.REMOTE && it.presetId == state.activeRemotePresetId && it.modelName == legacyName
            } ?: state.availableModels.firstOrNull {
                it.provider == LlmProvider.REMOTE && it.modelName == legacyName
            } ?: state.availableModels.firstOrNull {
                it.provider == LlmProvider.REMOTE && it.presetId == state.activeRemotePresetId
            } ?: LlmModelOption(
                id = state.selectedModelId,
                label = legacyName.ifBlank { "default" },
                provider = LlmProvider.REMOTE,
                modelName = legacyName.ifBlank { "default" },
                presetId = state.activeRemotePresetId.ifBlank { null },
                providerLabel = state.remotePresets.firstOrNull { it.id == state.activeRemotePresetId }?.name ?: "REMOTE",
                baseUrl = state.remoteBaseUrl,
                apiKey = state.remoteApiKey
            )
        }
        return (if (state.selectedModelId == AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID) {
            state.availableModels.firstOrNull { it.provider == LlmProvider.LOCAL }
        } else null)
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
    private val irodoriTts = IrodoriTtsEngine(application)
    private val voiceController = VoicePipelineController(
        voiceEngine = voiceEngine,
        androidTts = androidTts,
        irodoriTts = irodoriTts,
        irodoriModelFileProvider = { _uiState.value.inventory?.irodoriModelFile ?: ModelPaths.scan(application).irodoriModelFile },
        ensureKokoroReady = {
            val inv = _uiState.value.inventory ?: ModelPaths.scan(application)
            if (inv.isTtsReady) {
                runCatching { voiceEngine.ensureTtsLoaded(inv) }
            }
            voiceEngine.isTtsReady
        },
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
        irodoriVoice = initialSettings.irodoriVoice
        ttsSpeed = initialSettings.ttsSpeechRate
    }

    private var activeGenJob: Job? = null
    private var voiceIdleReleaseJob: Job? = null
    private var lastRandomIrodoriAudio: Triple<FloatArray, Int, Int>? = null
    private var nextRandomIrodoriSeed: Int = 1

    init {
        androidTts.initialize { ready ->
            _uiState.update { state ->
                val ttsOk = ready || voiceEngine.isTtsReady
                val voiceOk = state.llmReady && voiceEngine.isVadReady && voiceEngine.isSttReady && ttsOk
                state.copy(androidTtsReady = ready, voiceReady = voiceOk)
            }
        }
        _uiState.update { it.copy(irodoriVoiceOptions = irodoriTts.listVoiceOptions()) }
        loadSavedSessionsAndBoot()
        refreshProfilerMetrics()
        viewModelScope.launch(Dispatchers.IO) {
            ScheduleManager.rescheduleAll(getApplication())
            val ragStats = ragManager.getStats()
            _uiState.update {
                it.copy(
                    scheduledTasks = scheduleRepo.loadAll(),
                    ragFileCount = ragStats.fileCount,
                    ragChunkCount = ragStats.chunkCount
                )
            }
        }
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
        val loadedTasks = scheduleRepo.loadAll()
        val loadedSessionsRaw = sessionRepo.loadAll()
        val existingIds = loadedSessionsRaw.map { it.id }.toSet()
        val createdForTasks = mutableListOf<ChatSession>()
        val nowMs = System.currentTimeMillis()
        for (t in loadedTasks) {
            val sid = ScheduleManager.sessionIdForTask(t.id)
            if (sid !in existingIds) {
                val s = ChatSession(
                    id = sid,
                    title = t.name.take(32),
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                    messages = emptyList(),
                    scheduledTaskId = t.id
                )
                sessionRepo.save(s)
                createdForTasks += s
            }
        }
        val loadedSessions = (createdForTasks + loadedSessionsRaw).sortedByDescending { it.updatedAtMs }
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
        val matchedPreset = if (isRemote && option.presetId != null) {
            _uiState.value.remotePresets.firstOrNull { it.id == option.presetId }
        } else null
        if (matchedPreset != null) {
            settingsRepo.saveRemotePresets(_uiState.value.remotePresets, matchedPreset.id)
            settingsRepo.saveRemoteConfig(matchedPreset.baseUrl, matchedPreset.apiKey)
        }
        _uiState.update { state ->
            val (effUrl, effKey) = if (isRemote) resolveRemoteEndpoint(state, option) else (state.remoteBaseUrl to state.remoteApiKey)
            val ready = if (isRemote) effUrl.isNotBlank() else llmManager.isReady
            val backend = if (isRemote) option.providerLabel else llmManager.backendLabel
            val vision = if (isRemote) true else llmManager.supportsVision
            val ttsOk = state.androidTtsReady || voiceEngine.isTtsReady
            val voiceOk = ready && voiceEngine.isVadReady && voiceEngine.isSttReady && ttsOk
            state.copy(
                selectedModelId = option.id,
                activeRemotePresetId = matchedPreset?.id ?: state.activeRemotePresetId,
                remoteBaseUrl = if (matchedPreset != null) effUrl else state.remoteBaseUrl,
                remoteApiKey = if (matchedPreset != null) effKey else state.remoteApiKey,
                remoteConnected = if (matchedPreset != null) state.presetConnected[matchedPreset.id] else state.remoteConnected,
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
                    refreshProfilerMetrics()
                }
            }
        } else {
            if (_uiState.value.maxContextTokens > 8192) {
                settingsRepo.saveMaxContextTokens(8192)
                _uiState.update { it.copy(maxContextTokens = 8192) }
            }
            // Reload local engine when switching between different .litertlm files or if not yet loaded
            refreshAndInitializeModels()
        }
    }

    fun saveRemoteConfig(baseUrl: String, apiKey: String) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        val cleanKey = apiKey.trim()
        settingsRepo.saveRemoteConfig(cleanUrl, cleanKey)
        val curState = _uiState.value
        val activeId = curState.activeRemotePresetId
        val updatedPresets = curState.remotePresets.map { p ->
            if (p.id == activeId) p.copy(baseUrl = cleanUrl, apiKey = cleanKey) else p
        }
        if (updatedPresets.isNotEmpty()) {
            settingsRepo.saveRemotePresets(updatedPresets, activeId)
        }
        _uiState.update { state ->
            val isRemote = activeModelOption(state).provider == LlmProvider.REMOTE
            state.copy(
                remoteBaseUrl = cleanUrl,
                remoteApiKey = cleanKey,
                remotePresets = updatedPresets,
                llmReady = if (isRemote) cleanUrl.isNotBlank() else state.llmReady
            )
        }
        fetchRemoteModels()
    }

    fun selectRemotePreset(presetId: String) {
        val cur = _uiState.value
        val target = cur.remotePresets.firstOrNull { it.id == presetId } ?: return
        val cleanUrl = target.baseUrl.trim().trimEnd('/')
        val cleanKey = target.apiKey.trim()
        settingsRepo.saveRemoteConfig(cleanUrl, cleanKey)
        settingsRepo.saveRemotePresets(cur.remotePresets, target.id)
        _uiState.update { state ->
            val isRemote = activeModelOption(state).provider == LlmProvider.REMOTE
            state.copy(
                activeRemotePresetId = target.id,
                remoteBaseUrl = cleanUrl,
                remoteApiKey = cleanKey,
                remoteConnected = null,
                llmReady = if (isRemote) cleanUrl.isNotBlank() else state.llmReady,
                statusBanner = "Remote: ${target.name}"
            )
        }
        fetchRemoteModels()
    }

    fun addRemotePreset(name: String, baseUrl: String, apiKey: String) {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank()) return
        val cleanName = name.trim().ifBlank { cleanUrl.removePrefix("http://").removePrefix("https://").take(14) }
        val cleanKey = apiKey.trim()
        val preset = RemoteEndpointPreset(name = cleanName, baseUrl = cleanUrl, apiKey = cleanKey)
        val updated = _uiState.value.remotePresets + preset
        settingsRepo.saveRemoteConfig(cleanUrl, cleanKey)
        settingsRepo.saveRemotePresets(updated, preset.id)
        _uiState.update { state ->
            val isRemote = activeModelOption(state).provider == LlmProvider.REMOTE
            state.copy(
                remotePresets = updated,
                activeRemotePresetId = preset.id,
                remoteBaseUrl = cleanUrl,
                remoteApiKey = cleanKey,
                remoteConnected = null,
                llmReady = if (isRemote) true else state.llmReady,
                statusBanner = "プリセット追加: $cleanName"
            )
        }
        fetchRemoteModels()
    }

    fun deleteRemotePreset(presetId: String) {
        val cur = _uiState.value
        if (cur.remotePresets.size <= 1) return
        val updated = cur.remotePresets.filterNot { it.id == presetId }
        val nextActive = if (cur.activeRemotePresetId == presetId) updated.first() else (updated.firstOrNull { it.id == cur.activeRemotePresetId } ?: updated.first())
        settingsRepo.saveRemotePresets(updated, nextActive.id)
        settingsRepo.saveRemoteConfig(nextActive.baseUrl, nextActive.apiKey)
        _uiState.update { state ->
            state.copy(
                remotePresets = updated,
                activeRemotePresetId = nextActive.id,
                remoteBaseUrl = nextActive.baseUrl,
                remoteApiKey = nextActive.apiKey,
                remoteConnected = null
            )
        }
        fetchRemoteModels()
    }

    @Volatile
    private var lastAutoRemoteFetchMs: Long = 0L

    fun fetchRemoteModels(autoSelectPresetId: String? = null, force: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastAutoRemoteFetchMs) < 3000L) return
        if (!force && _uiState.value.isFetchingRemoteModels) return
        lastAutoRemoteFetchMs = now
        val presetsSnap = _uiState.value.remotePresets.filter { it.baseUrl.isNotBlank() }
        if (presetsSnap.isEmpty()) {
            _uiState.update { it.copy(remoteConnected = false, presetConnected = emptyMap()) }
            return
        }
        _uiState.update { it.copy(isFetchingRemoteModels = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val results = coroutineScope {
                presetsSnap.map { preset ->
                    async { preset to remoteLlmClient.fetchAvailableModels(preset.baseUrl, preset.apiKey) }
                }.awaitAll()
            }
            val nextByPreset = _uiState.value.discoveredModelsByPreset.toMutableMap()
            val nextConnected = _uiState.value.presetConnected.toMutableMap()
            for ((preset, res) in results) {
                res.onSuccess { models ->
                    nextByPreset[preset.id] = models
                    nextConnected[preset.id] = true
                }.onFailure {
                    nextConnected[preset.id] = false
                }
            }
            val activeId = _uiState.value.activeRemotePresetId
            val activeModels = nextByPreset[activeId].orEmpty()
            settingsRepo.saveDiscoveredModelsByPreset(nextByPreset)
            settingsRepo.saveDiscoveredRemoteModels(activeModels)
            _uiState.update { state ->
                val opts = buildModelOptions(state.inventory, state.remotePresets, nextByPreset)
                var nextSelected = state.selectedModelId
                if (autoSelectPresetId != null) {
                    val targetFirst = opts.firstOrNull { it.provider == LlmProvider.REMOTE && it.presetId == autoSelectPresetId }
                    if (targetFirst != null) {
                        nextSelected = targetFirst.id
                        settingsRepo.saveSelectedModelId(nextSelected)
                    }
                } else if (nextSelected.startsWith("remote:") && opts.none { it.id == nextSelected }) {
                    val rest = nextSelected.removePrefix("remote:")
                    val targetPresetId = state.remotePresets.firstOrNull { rest.startsWith("${it.id}:") }?.id
                        ?: state.activeRemotePresetId
                    val rawName = rest.removePrefix("$targetPresetId:").lowercase(Locale.US)
                    val matched = opts.firstOrNull {
                        it.provider == LlmProvider.REMOTE &&
                            it.presetId == targetPresetId &&
                            (it.modelName.equals(rawName, ignoreCase = true) ||
                                it.modelName.lowercase(Locale.US).contains(rawName))
                    } ?: opts.firstOrNull { it.provider == LlmProvider.REMOTE && it.presetId == targetPresetId }
                    if (matched != null) {
                        nextSelected = matched.id
                        settingsRepo.saveSelectedModelId(nextSelected)
                    }
                }
                val activeOpt = opts.firstOrNull { it.id == nextSelected }
                val isRemote = activeOpt?.provider == LlmProvider.REMOTE
                val syncedPreset = if (autoSelectPresetId != null && activeOpt?.presetId == autoSelectPresetId) {
                    state.remotePresets.firstOrNull { it.id == autoSelectPresetId }
                } else null
                if (syncedPreset != null) {
                    settingsRepo.saveRemotePresets(state.remotePresets, syncedPreset.id)
                    settingsRepo.saveRemoteConfig(syncedPreset.baseUrl, syncedPreset.apiKey)
                }
                val effActiveId = syncedPreset?.id ?: state.activeRemotePresetId
                val ready = if (isRemote) resolveRemoteEndpoint(state, activeOpt).first.isNotBlank() else state.llmReady
                state.copy(
                    selectedModelId = nextSelected,
                    activeRemotePresetId = effActiveId,
                    remoteBaseUrl = syncedPreset?.baseUrl ?: state.remoteBaseUrl,
                    remoteApiKey = syncedPreset?.apiKey ?: state.remoteApiKey,
                    discoveredRemoteModels = nextByPreset[effActiveId].orEmpty(),
                    discoveredModelsByPreset = nextByPreset,
                    presetConnected = nextConnected,
                    availableModels = opts,
                    remoteConnected = nextConnected[effActiveId] ?: false,
                    llmReady = ready,
                    llmBackend = if (isRemote) activeOpt.providerLabel else state.llmBackend,
                    isFetchingRemoteModels = false
                )
            }
            if (autoSelectPresetId != null && llmManager.isReady && _uiState.value.selectedModelId.startsWith("remote:")) {
                runCatching { llmManager.releaseEngine() }
                refreshProfilerMetrics()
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
        if (mode != TtsEngineMode.IRODORI && irodoriTts.isRunning) {
            viewModelScope.launch(Dispatchers.IO) { irodoriTts.release() }
        }
        if (mode == TtsEngineMode.IRODORI) {
            val freshInv = ModelPaths.scan(getApplication())
            val freshVoices = irodoriTts.listVoiceOptions()
            _uiState.update {
                it.copy(
                    inventory = freshInv,
                    irodoriVoiceOptions = freshVoices,
                    ttsEngineMode = mode,
                    statusBanner = if (freshInv.isIrodoriReady) {
                        "TTS: Irodori (${freshInv.irodoriModelFile?.name})"
                    } else {
                        "Irodori GGUF未配置 (MonolithModelsへ配置)"
                    }
                )
            }
        } else {
            _uiState.update { it.copy(ttsEngineMode = mode, statusBanner = "TTSエンジン: ${mode.label}") }
        }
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

    fun setIrodoriVoice(voice: String) {
        settingsRepo.saveIrodoriVoice(voice)
        voiceController.irodoriVoice = voice
        if (voice == "none") {
            nextRandomIrodoriSeed = 1
        }
        val label = _uiState.value.irodoriVoiceOptions.firstOrNull { it.first == voice }?.second ?: voice
        _uiState.update { it.copy(irodoriVoice = voice, statusBanner = "Irodori: $label") }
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
            when (state.ttsEngineMode) {
                TtsEngineMode.ANDROID -> {
                    val ok = androidTts.speakImmediate(sample, state.ttsSpeechRate)
                    _uiState.update {
                        it.copy(statusBanner = if (ok) "Android標準TTSでテスト再生中" else "Android標準TTSが利用できません")
                    }
                }
                TtsEngineMode.IRODORI -> {
                    val freshInv = ModelPaths.scan(getApplication())
                    val modelFile = freshInv.irodoriModelFile
                    if (modelFile == null || !modelFile.exists()) {
                        _uiState.update {
                            it.copy(
                                inventory = freshInv,
                                statusBanner = "Irodori GGUF未配置 (Downloadへ配置)"
                            )
                        }
                        return@launch
                    }
                    _uiState.update { it.copy(inventory = freshInv, statusBanner = "Irodori 合成中...") }
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val useSeed = if (state.irodoriVoice == "none") {
                        val s = nextRandomIrodoriSeed
                        nextRandomIrodoriSeed = if (s >= 99) 1 else s + 1
                        s
                    } else {
                        1
                    }
                    val result = irodoriTts.synthesize(modelFile, sample, state.irodoriVoice, state.ttsSpeechRate, seed = useSeed)
                    if (result != null && result.first.isNotEmpty()) {
                        if (state.irodoriVoice == "none") {
                            lastRandomIrodoriAudio = Triple(result.first, result.second, useSeed)
                        }
                        val genSec = (android.os.SystemClock.elapsedRealtime() - t0) / 1000.0
                        val durSec = result.first.size.toDouble() / result.second.toDouble()
                        val voiceLabel = _uiState.value.irodoriVoiceOptions.firstOrNull { it.first == state.irodoriVoice }?.second ?: state.irodoriVoice
                        val seedNote = if (state.irodoriVoice == "none") "#$useSeed" else ""
                        _uiState.update {
                            it.copy(
                                statusBanner = String.format(
                                    java.util.Locale.US,
                                    "Irodori(%s%s) %.2fs / %.2fs",
                                    voiceLabel,
                                    seedNote,
                                    genSec,
                                    durSec
                                )
                            )
                        }
                        playOneShotSamples(result.first, result.second)
                        scheduleVoiceEngineAutoRelease(20_000L)
                    } else {
                        val detail = irodoriTts.lastError?.let { ": $it" } ?: ""
                        _uiState.update { it.copy(statusBanner = "Irodori 合成失敗$detail") }
                    }
                }
                TtsEngineMode.KOKORO -> {
                    val freshInv = _uiState.value.inventory?.takeIf { it.isTtsReady } ?: ModelPaths.scan(getApplication())
                    if (!freshInv.isTtsReady) {
                        _uiState.update { it.copy(inventory = freshInv, statusBanner = "Kokoroモデル未配置 (MonolithModels/tts/kokoro)") }
                        return@launch
                    }
                    if (!voiceEngine.isTtsReady) {
                        _uiState.update { it.copy(inventory = freshInv, statusBanner = "Kokoro 読込中...") }
                        runCatching { voiceEngine.ensureTtsLoaded(freshInv) }
                    }
                    val generated = runCatching {
                        voiceEngine.synthesize(sample, state.ttsSpeakerId, state.ttsSpeechRate)
                    }.getOrNull()
                    if (generated != null && generated.samples.isNotEmpty()) {
                        _uiState.update { it.copy(statusBanner = "Kokoro (#${state.ttsSpeakerId}) 再生中") }
                        playOneShotSamples(generated.samples, voiceEngine.ttsSampleRate)
                        scheduleVoiceEngineAutoRelease(20_000L)
                    } else {
                        _uiState.update { it.copy(statusBanner = "Kokoro合成失敗") }
                    }
                }
            }
        }
    }

    fun captureIrodoriRandomVoice() {
        if (_uiState.value.isCapturingIrodoriVoice) return
        viewModelScope.launch(Dispatchers.IO) {
            val freshInv = ModelPaths.scan(getApplication())
            val modelFile = freshInv.irodoriModelFile
            if (modelFile == null || !modelFile.exists()) {
                _uiState.update { it.copy(inventory = freshInv, statusBanner = "Irodori GGUF未配置") }
                return@launch
            }
            _uiState.update { it.copy(isCapturingIrodoriVoice = true, statusBanner = "声を固定中...") }
            try {
                val cached = lastRandomIrodoriAudio
                val (samples, sr, seedUsed) = if (cached != null && cached.first.isNotEmpty()) {
                    cached
                } else {
                    val sample = "モノリスエージェントの音声テストです。聞こえていますか？"
                    val res = irodoriTts.synthesize(modelFile, sample, "none", 1.0f, seed = 1)
                    if (res == null || res.first.isEmpty()) {
                        val detail = irodoriTts.lastError?.let { ": $it" } ?: ""
                        _uiState.update { it.copy(isCapturingIrodoriVoice = false, statusBanner = "音声生成失敗$detail") }
                        return@launch
                    }
                    Triple(res.first, res.second, 1)
                }
                val created = irodoriTts.createVoiceFromPcm(
                    modelFile = modelFile,
                    samples = samples,
                    sampleRateHz = sr,
                    voiceName = "voice_seed$seedUsed"
                )
                if (created != null) {
                    val (newKey, newLabel) = created
                    val updatedList = irodoriTts.listVoiceOptions()
                    settingsRepo.saveIrodoriVoice(newKey)
                    voiceController.irodoriVoice = newKey
                    _uiState.update {
                        it.copy(
                            isCapturingIrodoriVoice = false,
                            irodoriVoiceOptions = updatedList,
                            irodoriVoice = newKey,
                            statusBanner = "固定: $newLabel"
                        )
                    }
                } else {
                    val detail = irodoriTts.lastError?.let { ": $it" } ?: ""
                    _uiState.update { it.copy(isCapturingIrodoriVoice = false, statusBanner = "固定失敗$detail") }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isCapturingIrodoriVoice = false, statusBanner = "固定失敗: ${e.message}") }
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

    fun saveSkillsFolderPath(path: String) {
        val clean = path.trim().ifBlank { AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH }
        settingsRepo.saveSkillsFolderPath(clean)
        _uiState.update { it.copy(skillsFolderPath = clean, statusBanner = "Skills: $clean") }
        applyConversationSettings()
    }

    fun saveModelsFolderPath(path: String) {
        val clean = path.trim().ifBlank { AppSettingsRepository.DEFAULT_MODELS_FOLDER_PATH }
        settingsRepo.saveModelsFolderPath(clean)
        _uiState.update { it.copy(modelsFolderPath = clean, statusBanner = "Models: $clean") }
        refreshAndInitializeModels()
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
                enabledToolIds = effectiveToolIds(state),
                memoryFolderPath = state.memoryFolderPath,
                skillsFolderPath = state.skillsFolderPath,
                compactedSummary = buildCombinedCompactedContext(state.compactedSummary, state.compactedBlocks)
                )
            }
        }
    }

    // ---- Local RAG (EmbeddingGemma 2) ----
    fun setLocalRagMode(mode: LocalRagMode) {
        val prev = _uiState.value.localRagMode
        if (prev == mode) return
        settingsRepo.saveLocalRagMode(mode)
        _uiState.update {
            it.copy(
                localRagMode = mode,
                statusBanner = "ローカルRAG: ${mode.label}"
            )
        }
        if (mode == LocalRagMode.OFF) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { ragManager.releaseEngine() }
            }
        } else {
            syncRagIndex(forceRebuild = false)
        }
        if (prev == LocalRagMode.AUTO || mode == LocalRagMode.AUTO) {
            applyConversationSettings()
        }
    }

    fun cycleLocalRagMode() {
        val next = when (_uiState.value.localRagMode) {
            LocalRagMode.AUTO -> LocalRagMode.ON
            LocalRagMode.ON -> LocalRagMode.OFF
            LocalRagMode.OFF -> LocalRagMode.AUTO
        }
        setLocalRagMode(next)
    }

    fun syncRagIndex(forceRebuild: Boolean = false) {
        val state = _uiState.value
        val embFile = state.inventory?.embeddingModelFile
        if (embFile == null || !embFile.exists()) {
            if (forceRebuild) {
                _uiState.update { it.copy(statusBanner = "EmbeddingGemma 2モデルが未配置です") }
            }
            return
        }
        if (state.isRagIndexing) return
        _uiState.update { it.copy(isRagIndexing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val res = ragManager.syncIndex(
                modelFile = embFile,
                folderPaths = listOf(state.memoryFolderPath, state.archiveFolderPath),
                forceRebuild = forceRebuild
            )
            res.onSuccess { stats ->
                _uiState.update {
                    it.copy(
                        isRagIndexing = false,
                        ragFileCount = stats.fileCount,
                        ragChunkCount = stats.chunkCount,
                        statusBanner = if (forceRebuild) "RAGインデックス更新: ${stats.fileCount}ファイル / ${stats.chunkCount}チャンク" else it.statusBanner
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isRagIndexing = false,
                        statusBanner = if (forceRebuild) "RAGエラー: ${err.message}" else it.statusBanner
                    )
                }
            }
            if (_uiState.value.isAppInBackground) {
                runCatching { ragManager.releaseEngine() }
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
        val nowMs = System.currentTimeMillis()
        val schedSession = ChatSession(
            id = ScheduleManager.sessionIdForTask(task.id),
            title = task.name.take(32),
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            messages = emptyList(),
            scheduledTaskId = task.id
        )
        sessionRepo.save(schedSession)
        _uiState.update { state ->
            val mergedSessions = listOf(schedSession) + state.sessions.filterNot { it.id == schedSession.id }
            state.copy(
                scheduledTasks = scheduleRepo.loadAll(),
                sessions = mergedSessions,
                statusBanner = "定期タスクと専用チャットを追加しました"
            )
        }
    }

    fun updateScheduledTask(taskId: String, name: String, prompt: String, intervalMinutes: Long) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return
        val cleanName = name.trim().ifBlank { cleanPrompt.take(18) }
        val cleanInterval = intervalMinutes.coerceAtLeast(15L)
        val updated = _uiState.value.scheduledTasks.map { t ->
            if (t.id == taskId) {
                t.copy(name = cleanName, prompt = cleanPrompt, intervalMinutes = cleanInterval)
            } else t
        }
        scheduleRepo.saveAll(updated)
        updated.firstOrNull { it.id == taskId }?.let { ScheduleManager.syncTask(getApplication(), it) }
        val dedicatedId = ScheduleManager.sessionIdForTask(taskId)
        val updatedSessions = _uiState.value.sessions.map { s ->
            if (s.id == dedicatedId) {
                val renamed = s.copy(title = cleanName.take(32))
                sessionRepo.save(renamed)
                renamed
            } else s
        }
        _uiState.update { state ->
            state.copy(
                scheduledTasks = scheduleRepo.loadAll(),
                sessions = updatedSessions,
                activeSessionTitle = if (state.activeSessionId == dedicatedId) cleanName.take(32) else state.activeSessionTitle,
                statusBanner = "定期タスクを更新しました"
            )
        }
    }

    fun toggleScheduledTask(taskId: String, enabled: Boolean) {
        val updated = _uiState.value.scheduledTasks.map { t ->
            if (t.id == taskId) t.copy(enabled = enabled) else t
        }
        scheduleRepo.saveAll(updated)
        updated.firstOrNull { it.id == taskId }?.let { ScheduleManager.syncTask(getApplication(), it) }
        _uiState.update { it.copy(scheduledTasks = scheduleRepo.loadAll()) }
    }

    fun deleteScheduledTask(taskId: String) {
        ScheduleManager.cancelTask(getApplication(), taskId)
        val updated = _uiState.value.scheduledTasks.filterNot { it.id == taskId }
        scheduleRepo.saveAll(updated)
        _uiState.update { it.copy(scheduledTasks = updated) }
    }

    fun runScheduledTaskNow(taskId: String) {
        ScheduleManager.onTaskUpdated = { refreshSchedulesAndSessions() }
        val notifGranted = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                getApplication(),
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        ScheduleManager.runNow(getApplication(), taskId)
        val msg = if (notifGranted) {
            "定期タスクを実行中..."
        } else {
            "通知権限がオフです。「通知」ボタンで許可してください（タスクは実行中）"
        }
        _uiState.update { it.copy(statusBanner = msg) }
    }

    fun refreshAndInitializeModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val stateSnap = _uiState.value
            val targetTokens = stateSnap.maxContextTokens.coerceAtMost(16384)
            _uiState.update { it.copy(isInitializing = true, statusBanner = "端末内モデルを確認中...") }
            val inv = ModelPaths.scan(getApplication())
            val ragStats = ragManager.getStats()
            _uiState.update { it.copy(inventory = inv, availableModels = buildModelOptions(inv, it.remotePresets, it.discoveredModelsByPreset), ragFileCount = ragStats.fileCount, ragChunkCount = ragStats.chunkCount) }
            if (stateSnap.localRagMode != LocalRagMode.OFF && inv.isEmbeddingReady) {
                syncRagIndex(forceRebuild = false)
            }

            var llmOk = false
            var backend = "NONE"
            var visionOk = false
            var banner = ""

            val chosenOpt = activeModelOption(_uiState.value)
            if (chosenOpt.provider == LlmProvider.LOCAL && _uiState.value.selectedModelId == AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID && chosenOpt.id != AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID) {
                settingsRepo.saveSelectedModelId(chosenOpt.id)
                _uiState.update { it.copy(selectedModelId = chosenOpt.id) }
            }
            val isRemoteSelected = chosenOpt.provider == LlmProvider.REMOTE
            val chosenLocalFile = resolveLocalModelFile(inv, chosenOpt)
            if (isRemoteSelected) {
                if (llmManager.isReady) {
                    runCatching { llmManager.releaseEngine() }
                }
                llmOk = resolveRemoteEndpoint(stateSnap, chosenOpt).first.isNotBlank()
                backend = chosenOpt.providerLabel
                visionOk = true
            } else if (chosenLocalFile != null && chosenLocalFile.exists()) {
                _uiState.update { it.copy(statusBanner = "${chosenLocalFile.nameWithoutExtension} (${targetTokens / 1024}K) 初期化中...") }
                val res = llmManager.initialize(
                    modelFile = chosenLocalFile,
                    preferGpu = true,
                    enableVision = stateSnap.visionEnabled,
                    maxNumTokens = targetTokens,
                    systemPrompt = stateSnap.systemPrompt,
                    enabledToolIds = effectiveToolIds(_uiState.value),
                    memoryFolderPath = stateSnap.memoryFolderPath,
                    skillsFolderPath = stateSnap.skillsFolderPath,
                    initialHistory = stateSnap.messages.drop(stateSnap.compactedCount.coerceIn(0, stateSnap.messages.size)),
                    compactedSummary = buildCombinedCompactedContext(stateSnap.compactedSummary, stateSnap.compactedBlocks)
                )
                res.onSuccess { chosen ->
                    llmOk = true
                    backend = chosen
                    visionOk = llmManager.supportsVision
                    llmManager.loadedSessionId = stateSnap.activeSessionId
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
                val activeOpt = activeModelOption(state)
                val isRemote = activeOpt.provider == LlmProvider.REMOTE
                val finalReady = if (isRemote) resolveRemoteEndpoint(state, activeOpt).first.isNotBlank() else llmOk
                val finalBackend = if (isRemote) activeOpt.providerLabel else backend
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
            // Preserve any ongoing generation in the previous session!
            persistActiveSession()
            val fresh = ChatSession()
            _uiState.update { state ->
                val updatedList = listOf(fresh) + state.sessions.filter {
                    it.messages.isNotEmpty() || it.id == state.generatingSessionId
                }
                state.copy(
                    sessions = updatedList,
                    activeSessionId = fresh.id,
                    activeSessionTitle = fresh.title,
                    messages = emptyList(),
                    compactedSummary = "",
                    compactedBlocks = emptyList(),
                    compactedCount = 0,
                    pendingAttachment = null,
                    recentToolLog = null
                )
            }
            if (activeGenSessionId == null && llmManager.isReady && !_uiState.value.isInitializing) {
                runCatching {
                    llmManager.resetConversation(
                        history = emptyList(),
                        systemPrompt = _uiState.value.systemPrompt,
                        enabledToolIds = effectiveToolIds(_uiState.value)
                    )
                    llmManager.loadedSessionId = fresh.id
                }
            }
        }
    }

    fun selectSession(sessionId: String) {
        val current = _uiState.value
        if (current.activeSessionId == sessionId) return
        viewModelScope.launch {
            // Preserve any ongoing generation in the current session!
            persistActiveSession()
            val latestTarget = _uiState.value.sessions.firstOrNull { it.id == sessionId } ?: return@launch
            _uiState.update {
                it.copy(
                    activeSessionId = latestTarget.id,
                    activeSessionTitle = latestTarget.title,
                    messages = latestTarget.messages,
                    compactedSummary = latestTarget.compactedSummary,
                    compactedBlocks = latestTarget.compactedBlocks,
                    compactedCount = latestTarget.compactedCount.coerceIn(0, latestTarget.messages.size),
                    pendingAttachment = null,
                    recentToolLog = null
                )
            }
            if (activeGenSessionId == null && llmManager.isReady && llmManager.loadedSessionId != latestTarget.id) {
                runCatching {
                    llmManager.resetConversation(
                        history = latestTarget.messages.drop(latestTarget.compactedCount.coerceIn(0, latestTarget.messages.size)),
                        systemPrompt = _uiState.value.systemPrompt,
                        enabledToolIds = effectiveToolIds(_uiState.value),
                        memoryFolderPath = _uiState.value.memoryFolderPath,
                        skillsFolderPath = _uiState.value.skillsFolderPath,
                        compactedSummary = buildCombinedCompactedContext(latestTarget.compactedSummary, latestTarget.compactedBlocks)
                    )
                    llmManager.loadedSessionId = latestTarget.id
                }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val wasActive = _uiState.value.activeSessionId == sessionId
            if (activeGenSessionId == sessionId) stopGeneration()
            _uiState.update { s -> s.copy(queuedInputs = s.queuedInputs.filterNot { it.sessionId == sessionId }) }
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
                    runCatching { llmManager.resetConversation(emptyList(), _uiState.value.systemPrompt, effectiveToolIds(_uiState.value)) }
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
                            enabledToolIds = effectiveToolIds(_uiState.value),
                            memoryFolderPath = _uiState.value.memoryFolderPath,
                        skillsFolderPath = _uiState.value.skillsFolderPath,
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
                        enabledToolIds = effectiveToolIds(_uiState.value),
                        memoryFolderPath = _uiState.value.memoryFolderPath,
                        skillsFolderPath = _uiState.value.skillsFolderPath,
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
            fromQueue = true,
            explicitSessionId = target.sessionId.ifBlank { stateNow.activeSessionId }
        )
    }

    fun sendUserMessage(
        rawText: String,
        mode: InteractionMode = InteractionMode.TEXT,
        explicitAttachment: PendingAttachment? = null,
        fromQueue: Boolean = false,
        explicitSessionId: String? = null
    ) {
        val stateNow = _uiState.value
        val targetSessionId = explicitSessionId?.ifBlank { null } ?: stateNow.activeSessionId
        val attachment = if (fromQueue) explicitAttachment else stateNow.pendingAttachment
        val trimmed = rawText.trim()
        if ((trimmed.isEmpty() && attachment == null) || !stateNow.llmReady) return

        // While generating, enqueue input instead of interrupting the ongoing answer.
        if (!fromQueue && stateNow.isGenerating) {
            val queued = QueuedInput(
                sessionId = targetSessionId,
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

        val displayUserText = trimmed

        val llmPrompt = when {
            attachment == null -> displayUserText
            attachment.isImage -> displayUserText.ifBlank { "[添付画像: ${attachment.displayName}]" }
            attachment.textPreview != null -> buildString {
                append("[添付ファイル: ${attachment.displayName}]\n```\n${attachment.textPreview}\n```")
                if (displayUserText.isNotEmpty()) append("\n\n$displayUserText")
            }
            else -> buildString {
                append("[添付ファイル: ${attachment.displayName} (MIME: ${attachment.mimeType}, 保存パス: ${attachment.localPath})]")
                if (displayUserText.isNotEmpty()) append("\n\n$displayUserText")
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
        activeGenSessionId = targetSessionId

        val targetSessionSnap = stateNow.sessions.firstOrNull { it.id == targetSessionId }
        val targetPriorMessages = if (stateNow.activeSessionId == targetSessionId) {
            stateNow.messages
        } else {
            targetSessionSnap?.messages ?: emptyList()
        }
        val targetCompactedCount = if (stateNow.activeSessionId == targetSessionId) {
            stateNow.compactedCount
        } else {
            targetSessionSnap?.compactedCount ?: 0
        }
        val targetCompactedSummary = if (stateNow.activeSessionId == targetSessionId) {
            stateNow.compactedSummary
        } else {
            targetSessionSnap?.compactedSummary ?: ""
        }
        val targetCompactedBlocks = if (stateNow.activeSessionId == targetSessionId) {
            stateNow.compactedBlocks
        } else {
            targetSessionSnap?.compactedBlocks ?: emptyList()
        }

        _uiState.update { state ->
            val isViewingTarget = state.activeSessionId == targetSessionId
            val baseMsgs = if (isViewingTarget) state.messages else (state.sessions.firstOrNull { it.id == targetSessionId }?.messages ?: emptyList())
            val nextMsgs = baseMsgs + userMsg + assistantMsg
            val curTitle = if (isViewingTarget) state.activeSessionTitle else (state.sessions.firstOrNull { it.id == targetSessionId }?.title ?: "新しいチャット")
            val newTitle = if (baseMsgs.isEmpty()) {
                displayUserText.replace("\n", " ").ifBlank { attachment?.displayName.orEmpty() }.take(28).ifBlank { "新しいチャット" }
            } else {
                curTitle
            }
            val bannerMsg = if (imagePathForLlm != null && !state.supportsVision) {
                "現在のモデルは画像入力非対応のためテキストのみ送信しました"
            } else {
                ""
            }
            val nowMs = System.currentTimeMillis()
            val existingSess = state.sessions.firstOrNull { it.id == targetSessionId }
            val updatedSess = (existingSess ?: ChatSession(id = targetSessionId, title = newTitle, createdAtMs = nowMs)).copy(
                title = newTitle,
                updatedAtMs = nowMs,
                messages = nextMsgs
            )
            val updatedSessions = listOf(updatedSess) + state.sessions.filterNot { it.id == targetSessionId }
            state.copy(
                activeSessionTitle = if (isViewingTarget) newTitle else state.activeSessionTitle,
                messages = if (isViewingTarget) nextMsgs else state.messages,
                sessions = updatedSessions,
                pendingAttachment = if (!fromQueue) null else state.pendingAttachment,
                isGenerating = true,
                generatingSessionId = targetSessionId,
                recentToolLog = null,
                statusBanner = bannerMsg
            )
        }
        persistSessionById(targetSessionId)
        AgentForegroundService.start(getApplication(), "タスク実行中...")
        refreshProfilerMetrics()

        // Always allocate a voice epoch so toggling voice mode ON/OFF mid-stream works seamlessly
        val voiceEpoch = voiceController.markGenerationStarted()
        val chunker = SentenceChunker(
            minClauseChars = if (stateNow.ttsEngineMode == TtsEngineMode.IRODORI) 24 else 6
        )

        val selectedOpt = activeModelOption(stateNow)
        val priorHistory = targetPriorMessages.drop(targetCompactedCount.coerceIn(0, targetPriorMessages.size))
        val combinedCompacted = buildCombinedCompactedContext(targetCompactedSummary, targetCompactedBlocks)

        activeGenJob = viewModelScope.launch(Dispatchers.Default) {
            val genStartMs = System.currentTimeMillis()
            var firstTokenMs = 0L
            val allOutputBuf = StringBuilder()
            var lastProfUpdateMs = 0L

            fun updateLiveProfiler(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastProfUpdateMs < 400L) return
                lastProfUpdateMs = now
                val ttft = if (firstTokenMs > 0L) (firstTokenMs - genStartMs).coerceAtLeast(1L) else null
                val outTokens = ToolCatalog.estimateTextTokens(allOutputBuf.toString())
                val elapsedGenMs = if (firstTokenMs > 0L) (now - firstTokenMs).coerceAtLeast(100L) else (now - genStartMs).coerceAtLeast(100L)
                val tps = if (outTokens > 0) (outTokens * 1000f) / elapsedGenMs.toFloat() else 0f
                _uiState.update { st ->
                    st.copy(
                        profiler = st.profiler.copy(
                            ttftMs = ttft,
                            tokensPerSec = tps,
                            lastOutputTokens = outTokens,
                            lastDurationMs = (now - genStartMs).coerceAtLeast(1L)
                        )
                    )
                }
            }

            try {
            val streamLock = Any()
            val pendingThoughtBuf = StringBuilder()
            val pendingTextBuf = StringBuilder()
            val rawAssistantBuf = StringBuilder()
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
                if (textChunk.isNotEmpty()) {
                    rawAssistantBuf.append(textChunk)
                }
                val sanitizedFullText = if (textChunk.isNotEmpty()) {
                    sanitizeAssistantDisplayText(rawAssistantBuf.toString())
                } else null
                updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                    val nextThought = if (thoughtChunk.isNotEmpty()) msg.thought + thoughtChunk else msg.thought
                    val nextText = sanitizedFullText ?: msg.text
                    val nextStatus = when {
                        nextText.isNotBlank() -> ""
                        nextThought.isNotBlank() -> "Thinking..."
                        else -> msg.statusText
                    }
                    msg.copy(thought = nextThought, text = nextText, statusText = nextStatus)
                }
                updateLiveProfiler(force = force)
            }

            val onThought: (String) -> Unit = { delta ->
                synchronized(streamLock) {
                    if (firstTokenMs == 0L && delta.isNotEmpty()) firstTokenMs = System.currentTimeMillis()
                    allOutputBuf.append(delta)
                    pendingThoughtBuf.append(delta)
                }
                flushStreamBuffers(force = false)
            }
            val onText: (String) -> Unit = { delta ->
                synchronized(streamLock) {
                    if (firstTokenMs == 0L && delta.isNotEmpty()) firstTokenMs = System.currentTimeMillis()
                    allOutputBuf.append(delta)
                    pendingTextBuf.append(delta)
                }
                flushStreamBuffers(force = false)

                if (voiceController.isRunning) {
                    for (clause in chunker.append(delta)) {
                        voiceController.enqueueSpeechClause(voiceEpoch, clause)
                    }
                }
            }

            val effectivePrompt = if (stateNow.localRagMode == LocalRagMode.ON && displayUserText.length >= 2) {
                val embFile = stateNow.inventory?.embeddingModelFile
                if (embFile != null && embFile.exists()) {
                    val ragRes = runCatching {
                        ragManager.retrieveContext(
                            modelFile = embFile,
                            query = displayUserText,
                            folderPaths = listOf(stateNow.memoryFolderPath, stateNow.archiveFolderPath),
                            topK = if (selectedOpt.provider == LlmProvider.REMOTE) 4 else 3,
                            minScore = 0.36f,
                            maxTotalChars = if (selectedOpt.provider == LlmProvider.REMOTE) 2200 else 1400
                        )
                    }.getOrNull()
                    if (ragRes != null && ragRes.hitCount > 0 && ragRes.contextBlock.isNotBlank()) {
                        appendToolLog("RAG: ${ragRes.hitCount}件 (${ragRes.topFiles.joinToString(", ")})")
                        "${ragRes.contextBlock}\n\n【ユーザー入力】\n$llmPrompt"
                    } else {
                        llmPrompt
                    }
                } else {
                    llmPrompt
                }
            } else {
                llmPrompt
            }

            val result = if (selectedOpt.provider == LlmProvider.REMOTE) {
                val (effUrl, effKey) = resolveRemoteEndpoint(stateNow, selectedOpt)
                val statusUpdater: (String) -> Unit = { st ->
                    AgentForegroundService.updateStatus(getApplication(), st)
                    updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                        if (msg.text.isBlank()) msg.copy(statusText = st) else msg
                    }
                }
                val firstResult = remoteLlmClient.streamReply(
                    baseUrl = effUrl,
                    apiKey = effKey,
                    modelName = selectedOpt.modelName,
                    systemPrompt = stateNow.systemPrompt,
                    memoryFolderPath = stateNow.memoryFolderPath,
                    skillsFolderPath = stateNow.skillsFolderPath,
                    compactedSummary = combinedCompacted,
                    history = priorHistory,
                    userText = effectivePrompt,
                    mode = if (voiceController.isRunning) InteractionMode.VOICE else mode,
                    maxContextTokens = stateNow.maxContextTokens,
                    enabledToolIds = effectiveToolIds(stateNow),
                    imageFilePath = imagePathForLlm,
                    autoCompactEnabled = stateNow.autoCompactEnabled,
                    onStatusChanged = statusUpdater,
                    onThoughtDelta = onThought,
                    onTextDelta = onText
                )
                val firstErr = firstResult.exceptionOrNull()
                if (firstErr != null && isLocalMobiInferEndpoint(effUrl) && isMobiInferRecoverableDisconnect(firstErr)) {
                    val recoveredModel = tryAutoRecoverMobiInferPlus(
                        baseUrl = effUrl,
                        apiKey = effKey,
                        preferredModel = selectedOpt.modelName,
                        onStatus = statusUpdater
                    )
                    if (recoveredModel != null) {
                        statusUpdater("MobiInfer+ 復旧完了・再送信中...")
                        synchronized(streamLock) {
                            rawAssistantBuf.clear()
                            pendingTextBuf.clear()
                            pendingThoughtBuf.clear()
                        }
                        updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                            msg.copy(text = "", thought = "", statusText = "MobiInfer+ 復旧完了・再送信中...")
                        }
                        remoteLlmClient.streamReply(
                            baseUrl = effUrl,
                            apiKey = effKey,
                            modelName = recoveredModel,
                            systemPrompt = stateNow.systemPrompt,
                            memoryFolderPath = stateNow.memoryFolderPath,
                            skillsFolderPath = stateNow.skillsFolderPath,
                            compactedSummary = combinedCompacted,
                            history = priorHistory,
                            userText = effectivePrompt,
                            mode = if (voiceController.isRunning) InteractionMode.VOICE else mode,
                            maxContextTokens = stateNow.maxContextTokens,
                            enabledToolIds = effectiveToolIds(stateNow),
                            imageFilePath = imagePathForLlm,
                            autoCompactEnabled = stateNow.autoCompactEnabled,
                            onStatusChanged = statusUpdater,
                            onThoughtDelta = onThought,
                            onTextDelta = onText
                        )
                    } else {
                        firstResult
                    }
                } else {
                    firstResult
                }
            } else {
                if (llmManager.loadedSessionId != targetSessionId) {
                    llmManager.resetConversation(
                        history = priorHistory,
                        systemPrompt = stateNow.systemPrompt,
                        enabledToolIds = effectiveToolIds(stateNow),
                        memoryFolderPath = stateNow.memoryFolderPath,
                    skillsFolderPath = stateNow.skillsFolderPath,
                        compactedSummary = combinedCompacted,
                        enableThinking = (mode != InteractionMode.VOICE && !voiceController.isRunning)
                    )
                    llmManager.loadedSessionId = targetSessionId
                }
                llmManager.streamReply(
                    userText = effectivePrompt,
                    mode = if (voiceController.isRunning) InteractionMode.VOICE else mode,
                    imageFilePath = imagePathForLlm,
                    autoCompactEnabled = stateNow.autoCompactEnabled,
                    historyForModeSwitch = priorHistory,
                    onStatusChanged = { st ->
                        AgentForegroundService.updateStatus(getApplication(), st)
                        updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                            if (msg.text.isBlank()) msg.copy(statusText = st) else msg
                        }
                    },
                    onThoughtDelta = onThought,
                    onTextDelta = onText
                )
            }

            flushStreamBuffers(force = true)
            updateLiveProfiler(force = true)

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
                updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                    val errText = when {
                        isCancel -> msg.text
                        msg.text.isBlank() -> "エラー: ${err.message}"
                        else -> msg.text
                    }
                    msg.copy(text = errText, isStreaming = false, statusText = "")
                }
            }.onSuccess {
                updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                    val finalRaw = if (rawAssistantBuf.isNotEmpty()) rawAssistantBuf.toString() else msg.text
                    msg.copy(
                        text = sanitizeAssistantDisplayText(finalRaw).trim(),
                        isStreaming = false,
                        statusText = ""
                    )
                }
            }

            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateAssistantMessage(targetSessionId, assistantMsg.id) { msg ->
                    val errText = if (msg.text.isBlank()) "エラー: ${t.message ?: t.javaClass.simpleName}" else msg.text
                    msg.copy(text = errText, isStreaming = false, statusText = "")
                }
            } finally {
                var nextQueued: QueuedInput? = null
                if (activeAssistantMsgId == assistantMsg.id) {
                    AgentForegroundService.stop(getApplication())
                    activeAssistantMsgId = null
                    activeGenSessionId = null
                    _uiState.update { state ->
                        val head = state.queuedInputs.firstOrNull()
                        if (head != null) {
                            nextQueued = head
                            state.copy(
                                isGenerating = false,
                                generatingSessionId = null,
                                queuedInputs = state.queuedInputs.drop(1)
                            )
                        } else {
                            state.copy(isGenerating = false, generatingSessionId = null)
                        }
                    }
                }
                persistSessionById(targetSessionId)
                refreshProfilerMetrics()
                val dispatchNext = nextQueued
                if (dispatchNext != null) {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        sendUserMessage(
                            rawText = dispatchNext.text,
                            mode = dispatchNext.mode,
                            explicitAttachment = dispatchNext.attachment,
                            fromQueue = true,
                            explicitSessionId = dispatchNext.sessionId.ifBlank { targetSessionId }
                        )
                    }
                } else if (_uiState.value.activeSessionId == targetSessionId && !_uiState.value.profiler.isLowMemory) {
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
        voiceIdleReleaseJob?.cancel()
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
                    scheduleVoiceEngineAutoRelease(20_000L)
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
            scheduleVoiceEngineAutoRelease(20_000L)
        } else {
            voiceIdleReleaseJob?.cancel()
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
                if (_uiState.value.ttsEngineMode == TtsEngineMode.KOKORO && !voiceEngine.isTtsReady && inv.isTtsReady) {
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { voiceEngine.ensureTtsLoaded(inv) }
                    }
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
                val (effUrl, effKey) = resolveRemoteEndpoint(state, selectedOpt)
                remoteLlmClient.summarizeForCompaction(
                    baseUrl = effUrl,
                    apiKey = effKey,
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
                            enabledToolIds = effectiveToolIds(_uiState.value),
                            memoryFolderPath = _uiState.value.memoryFolderPath,
                        skillsFolderPath = _uiState.value.skillsFolderPath,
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

    fun setShowProfilerDialog(show: Boolean) {
        if (show) refreshProfilerMetrics()
        _uiState.update { it.copy(showProfilerDialog = show) }
    }

    fun setResourceLimitMode(mode: ResourceLimitMode) {
        settingsRepo.saveResourceLimitMode(mode)
        _uiState.update { it.copy(resourceLimitMode = mode) }
        refreshProfilerMetrics()
    }

    fun setVisionEnabled(enabled: Boolean) {
        if (_uiState.value.visionEnabled == enabled) return
        settingsRepo.saveVisionEnabled(enabled)
        _uiState.update { it.copy(visionEnabled = enabled) }
        val isRemote = activeModelOption(_uiState.value).provider == LlmProvider.REMOTE
        if (!isRemote && !_uiState.value.isGenerating && !_uiState.value.isInitializing) {
            refreshAndInitializeModels()
        }
    }

    private fun scheduleVoiceEngineAutoRelease(delayMs: Long = 20_000L) {
        voiceIdleReleaseJob?.cancel()
        voiceIdleReleaseJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(delayMs)
            releaseVoiceEngineIfIdle()
            refreshProfilerMetrics()
        }
    }

    fun setAppInBackground(inBackground: Boolean) {
        _uiState.update { it.copy(isAppInBackground = inBackground) }
        if (inBackground) {
            releaseVoiceEngineIfIdle()
        } else {
            fetchRemoteModels(force = false)
        }
        refreshProfilerMetrics()
    }

    fun refreshProfilerMetrics() {
        val app = getApplication<Application>()
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalMb = (memInfo.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(1)
        val availMb = (memInfo.availMem / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val (appRamMb, appGpuRamMb, appRssMb) = runCatching {
            // In-process Debug.getMemoryInfo is NOT throttled like ActivityManager.getProcessMemoryInfo
            val dbgInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(dbgInfo)
            val totalPssKb = dbgInfo.totalPss.coerceAtLeast(0)
            val swapKb = dbgInfo.getMemoryStat("summary.total-swap")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val gfxKb = dbgInfo.getMemoryStat("summary.graphics")?.toIntOrNull()?.coerceAtLeast(0) ?: 0

            // Read /proc/self/status for VmRSS & VmSwap (includes mmap'd .litertlm / .onnx model weights)
            var vmRssKb = 0
            var vmSwapKb = 0
            runCatching {
                File("/proc/self/status").forEachLine { line ->
                    when {
                        line.startsWith("VmRSS:") -> {
                            vmRssKb = line.substringAfter("VmRSS:").trim().substringBefore(" ").toIntOrNull() ?: 0
                        }
                        line.startsWith("VmSwap:") -> {
                            vmSwapKb = line.substringAfter("VmSwap:").trim().substringBefore(" ").toIntOrNull() ?: 0
                        }
                    }
                }
            }

            // Optional Qualcomm Adreno KGSL GPU memory if readable
            val kgslKb = runCatching {
                val f = File("/sys/class/kgsl/kgsl-3d0/proc/${Process.myPid()}/gpumem_mapped")
                if (f.canRead()) (f.readText().trim().toLongOrNull() ?: 0L).div(1024L).toInt().coerceAtLeast(0) else 0
            }.getOrDefault(0)

            val gpuBestKb = maxOf(gfxKb, kgslKb)
            val pssWithSwapKb = totalPssKb + swapKb
            val rssWithGpuKb = vmRssKb + vmSwapKb + gpuBestKb
            val totalKb = maxOf(pssWithSwapKb, rssWithGpuKb)

            val finalTotalMb = if (totalKb > 0) {
                totalKb / 1024
            } else {
                ((Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).toInt()
            }
            Triple(finalTotalMb, gpuBestKb / 1024, (vmRssKb + vmSwapKb) / 1024)
        }.getOrDefault(Triple(0, 0, 0))

        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
            when (pm?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "OK"
                PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
                PowerManager.THERMAL_STATUS_MODERATE -> "MOD"
                PowerManager.THERMAL_STATUS_SEVERE -> "HIGH"
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "CRIT"
                else -> "OK"
            }
        } else {
            "OK"
        }

        val stateNow = _uiState.value
        val tightRam = memInfo.lowMemory || (availMb * 100 / totalMb < 15)
        val throttled = when (stateNow.resourceLimitMode) {
            ResourceLimitMode.OFF -> false
            ResourceLimitMode.ECO -> true
            ResourceLimitMode.AUTO -> stateNow.isAppInBackground || tightRam || thermal == "HIGH" || thermal == "CRIT"
        }
        llmManager.resourceLimitActive = throttled

        _uiState.update { st ->
            st.copy(
                profiler = st.profiler.copy(
                    appRamMb = appRamMb,
                    appGpuRamMb = appGpuRamMb,
                    appRssMb = appRssMb,
                    availRamMb = availMb,
                    totalRamMb = totalMb,
                    isLowMemory = memInfo.lowMemory,
                    thermalLabel = thermal,
                    isThrottled = throttled
                )
            )
        }
    }

    fun stopGeneration() {
        val prevGenSid = activeGenSessionId
        AgentForegroundService.stop(getApplication())
        if (llmManager.isReady) { viewModelScope.launch(Dispatchers.IO) { llmManager.cancelActiveGeneration() } }
        remoteLlmClient.cancelActiveRequest()
        voiceController.interruptOutput()
        activeGenJob?.cancel()
        activeAssistantMsgId = null
        activeGenSessionId = null
        _uiState.update { state ->
            state.copy(
                isGenerating = false,
                generatingSessionId = null,
                messages = state.messages.map { if (it.isStreaming) it.copy(isStreaming = false, statusText = "") else it },
                sessions = if (prevGenSid != null) {
                    state.sessions.map { sess ->
                        if (sess.id == prevGenSid) {
                            sess.copy(messages = sess.messages.map { if (it.isStreaming) it.copy(isStreaming = false, statusText = "") else it })
                        } else sess
                    }
                } else state.sessions
            )
        }
        if (prevGenSid != null) persistSessionById(prevGenSid) else persistActiveSession()
    }

    fun setShowSetupDialog(show: Boolean) {
        _uiState.update { it.copy(showSetupDialog = show) }
        if (show) {
            fetchRemoteModels(force = false)
            viewModelScope.launch(Dispatchers.IO) {
                val inv = ModelPaths.scan(getApplication())
                _uiState.update { state ->
                    state.copy(
                        inventory = inv,
                        availableModels = buildModelOptions(inv, state.remotePresets, state.discoveredModelsByPreset)
                    )
                }
            }
        }
    }

    fun setShowSettingsScreen(show: Boolean) {
        if (show) {
            refreshSchedulesAndSessions()
            fetchRemoteModels(force = false)
            _uiState.update { it.copy(irodoriVoiceOptions = irodoriTts.listVoiceOptions()) }
        }
        _uiState.update { it.copy(showSettingsScreen = show, showSetupDialog = false) }
    }

    private fun sanitizeAssistantDisplayText(raw: String): String {
        var s = raw
        // Strip leaked [VOICE_MODE] tags anywhere in text
        s = s.replace(Regex("\\[VOICE_MODE\\]\\s*"), "")
        // Strip <tool_call>...</tool_call> and <function=...>...</function> blocks (complete or in-progress)
        s = s.replace(Regex("<tool_call>[\\s\\S]*?(?:</tool_call>|$)"), "")
        s = s.replace(Regex("<function=[A-Za-z0-9_]+>[\\s\\S]*?(?:</function>|$)"), "")
        s = s.replace(Regex("<invoke\\s+name=\"[A-Za-z0-9_]+\"[\\s\\S]*?(?:</invoke>|$)"), "")
        // Strip MiniCPM5 / MobiInfer stripped-token inline tool markup:
        // e.g. ` name="webSearch"> name="maxResults">8 name="query">...` (including <![CDATA[...]]>)
        val toolAlt = ToolCatalog.all.joinToString("|") { Regex.escape(it.id) }
        s = s.replace(
            Regex("[ \\t]*name=\"(?:$toolAlt)\"\\s*>[\\s\\S]*?(?=\\n\\s*\\n|$)"),
            ""
        )
        // Also strip any stray parameter lines (e.g. `name="commandPath">...` or `="path">...`)
        s = s.replace(
            Regex("(?:^|\\n)[ \\t]*(?:name)?=\"[A-Za-z0-9_]+\"\\s*>[\\s\\S]*?(?=\\n\\s*\\n|$)"),
            ""
        )
        // Collapse excessive blank lines left after stripping
        s = s.replace(Regex("\\n{3,}"), "\n\n")
        return s.trimStart('\n', '\r')
    }

    private fun updateAssistantMessage(sessionId: String, id: String, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { state ->
            val updatedActive = if (state.activeSessionId == sessionId) {
                state.messages.map { if (it.id == id) transform(it) else it }
            } else {
                state.messages
            }
            val updatedSessions = state.sessions.map { sess ->
                if (sess.id == sessionId) {
                    sess.copy(messages = sess.messages.map { if (it.id == id) transform(it) else it })
                } else sess
            }
            state.copy(messages = updatedActive, sessions = updatedSessions)
        }
    }

    private fun persistActiveSession() {
        val sid = _uiState.value.activeSessionId
        if (sid.isNotBlank()) persistSessionById(sid)
    }

    private fun persistSessionById(sessionId: String) {
        val state = _uiState.value
        if (sessionId.isBlank()) return
        val existing = state.sessions.firstOrNull { it.id == sessionId }
        val isActive = state.activeSessionId == sessionId
        val msgs = if (isActive) state.messages else (existing?.messages ?: emptyList())
        if (msgs.isEmpty()) return
        val title = if (isActive) state.activeSessionTitle else (existing?.title ?: "新しいチャット")
        val compSum = if (isActive) state.compactedSummary else (existing?.compactedSummary ?: "")
        val compBlk = if (isActive) state.compactedBlocks else (existing?.compactedBlocks ?: emptyList())
        val compCnt = if (isActive) state.compactedCount else (existing?.compactedCount ?: 0)
        val isStillGen = activeGenSessionId == sessionId

        val updatedForMemory = ChatSession(
            id = sessionId,
            title = title,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            messages = if (isStillGen) msgs else msgs.map { it.copy(isStreaming = false) },
            compactedSummary = compSum,
            compactedBlocks = compBlk,
            compactedCount = compCnt.coerceIn(0, msgs.size)
        )
        val updatedForDisk = updatedForMemory.copy(messages = msgs.map { it.copy(isStreaming = false) })
        _uiState.update { s ->
            val others = s.sessions.filterNot { it.id == updatedForMemory.id }
            s.copy(sessions = listOf(updatedForMemory) + others)
        }
        viewModelScope.launch(Dispatchers.IO) {
            sessionRepo.save(updatedForDisk)
        }
    }

    fun releaseVoiceEngineIfIdle() {
        val state = _uiState.value
        if (!state.isVoiceModeActive && !state.isDictating && !voiceController.isRunning && !voiceController.isDictating) {
            if (voiceEngine.isVadReady || voiceEngine.isSttReady || voiceEngine.isTtsReady || irodoriTts.isRunning || ragManager.isEngineLoaded) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { voiceEngine.release() }
                    runCatching { irodoriTts.release() }
                    if (!_uiState.value.isRagIndexing) runCatching { ragManager.releaseEngine() }
                }
            }
        }
    }

    override fun onCleared() {
        AgentForegroundService.stop(getApplication())
        voiceController.stopDictation(transcribeCaptured = false)
        voiceController.stop()
        androidTts.release()
        irodoriTts.release()
        voiceEngine.release()
        viewModelScope.launch { llmManager.close() }
        viewModelScope.launch { ragManager.close() }
        super.onCleared()
    }

    private fun isLocalMobiInferEndpoint(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.contains("://127.0.0.1") || lower.contains("://localhost")
    }

    private fun isMobiInferRecoverableDisconnect(err: Throwable): Boolean {
        if (err is kotlinx.coroutines.CancellationException) return false
        val msg = err.message.orEmpty().lowercase()
        if (msg.contains("cancelled") || msg.contains("canceled")) return false
        return err is java.net.ConnectException ||
            err is java.net.SocketException ||
            err is java.io.EOFException ||
            msg.contains("failed to connect") ||
            msg.contains("connection refused") ||
            msg.contains("connection reset") ||
            msg.contains("unexpected end of stream") ||
            msg.contains("econnrefused") ||
            msg.contains("broken pipe")
    }

    private fun parseEndpointPort(url: String): Int {
        val m = Regex(":(\\d{2,5})(?:/|$)").find(url)
        val p = m?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (p != null && p in 1024..65535) p else 8081
    }

    private suspend fun tryAutoRecoverMobiInferPlus(
        baseUrl: String,
        apiKey: String,
        preferredModel: String,
        onStatus: (String) -> Unit
    ): String? {
        val ctx = getApplication<Application>()
        val targetPkg = "com.mobiinfer.monolith"
        val installed = runCatching {
            ctx.packageManager.getPackageInfo(targetPkg, 0)
            true
        }.getOrDefault(false)
        if (!installed) {
            appendToolLog("MobiInfer+ 未インストールのため自動起動をスキップ")
            return null
        }
        val port = parseEndpointPort(baseUrl)
        onStatus("MobiInfer+ をバックグラウンド自動起動中...")
        appendToolLog("MobiInfer+ へ AUTO_START_LOCAL_API を送信 (port=$port)")
        val intent = android.content.Intent("com.mobiinfer.monolith.action.AUTO_START_LOCAL_API").apply {
            setClassName(targetPkg, "com.mobiinfer.demo.LocalApiForegroundService")
            putExtra("port", port)
        }
        val started = runCatching {
            androidx.core.content.ContextCompat.startForegroundService(ctx, intent)
            true
        }.onFailure { e ->
            appendToolLog("MobiInfer+ 自動起動失敗: ${e.message}")
        }.getOrDefault(false)
        if (!started) return null

        // Poll /v1/models up to ~35 seconds for NPU model reload & server bind
        for (attempt in 1..28) {
            kotlinx.coroutines.delay(1250L)
            onStatus("MobiInfer+ 起動待機中... (${attempt * 1250 / 1000}秒)")
            val models = runCatching {
                remoteLlmClient.fetchAvailableModels(baseUrl, apiKey).getOrNull()
            }.getOrNull()
            if (models != null && models.isNotEmpty()) {
                appendToolLog("MobiInfer+ 自動復旧成功: ${models.joinToString(", ")}")
                val matched = models.firstOrNull { it == preferredModel } ?: models.first()
                fetchRemoteModels(force = true)
                return matched
            }
        }
        appendToolLog("MobiInfer+ 自動起動がタイムアウトしました")
        return null
    }

}
