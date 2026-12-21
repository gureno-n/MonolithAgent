package com.guenmaru.monolithagent.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine
import java.util.UUID

enum class TtsEngineMode(val label: String) {
    ANDROID("Android"),
    KOKORO("Kokoro"),
    IRODORI("Irodori")
}

enum class AppThemeMode(val label: String) {
    TERMINAL_BLACK("Terminal"),
    OBSIDIAN_NAVY("Obsidian")
}

enum class ResourceLimitMode(val label: String) {
    OFF("OFF"),
    AUTO("AUTO"),
    ECO("ECO")
}

enum class LocalRagMode(val label: String) {
    AUTO("AUTO"),
    ON("ON"),
    OFF("OFF")
}

enum class LlmProvider {
    LOCAL,
    REMOTE
}

data class LlmModelOption(
    val id: String,
    val label: String,
    val provider: LlmProvider,
    val modelName: String,
    val presetId: String? = null,
    val providerLabel: String = if (provider == LlmProvider.LOCAL) "LOCAL" else "REMOTE",
    val baseUrl: String = "",
    val apiKey: String = ""
)

data class RemoteEndpointPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = ""
)

data class ToolDescriptor(
    val id: String,
    val displayName: String,
    val category: String,
    val description: String,
    val estimatedTokens: Int,
    val defaultEnabled: Boolean = true
)

object ToolCatalog {
    const val BASE_TOOLS_OVERHEAD_TOKENS = 45

    val all: List<ToolDescriptor> = listOf(
        ToolDescriptor("webSearch", "Web検索", "ネット", "最新ニュース・Web検索", 110),
        ToolDescriptor("fetchWebPage", "Web読込", "ネット", "URLの本文を取得", 90),
        ToolDescriptor("listFiles", "一覧", "ファイル", "ディレクトリ一覧", 85),
        ToolDescriptor("readTextFile", "読込", "ファイル", "テキスト読込", 105),
        ToolDescriptor("writeTextFile", "書込", "ファイル", "テキスト書込", 125),
        ToolDescriptor("runShell", "シェル", "システム", "内部ストレージでsh実行", 110, defaultEnabled = true),
        ToolDescriptor("createDirectory", "作成", "ファイル", "フォルダ作成", 85, defaultEnabled = false),
        ToolDescriptor("moveFileOrFolder", "移動", "ファイル", "単一移動・改名", 115, defaultEnabled = false),
        ToolDescriptor("moveMultiple", "一括移動", "ファイル", "複数アイテム移動", 115, defaultEnabled = false),
        ToolDescriptor("copyFileOrFolder", "コピー", "ファイル", "コピー", 105, defaultEnabled = false),
        ToolDescriptor("searchFiles", "検索", "ファイル", "ファイル名検索", 105, defaultEnabled = false),
        ToolDescriptor("deleteFile", "削除", "ファイル", "ファイル削除", 85, defaultEnabled = false),
        ToolDescriptor("copyToClipboard", "クリップ書込", "システム", "クリップボード書込", 80, defaultEnabled = false),
        ToolDescriptor("readClipboard", "クリップ読込", "システム", "クリップボード読込", 75, defaultEnabled = false),
        ToolDescriptor("openUrl", "URL", "システム", "ブラウザ起動", 80, defaultEnabled = false),
        ToolDescriptor("runTermuxCommand", "Termux", "システム", "コマンド実行", 100, defaultEnabled = false)
    )

    val defaultEnabledIds: Set<String> = all.filter { it.defaultEnabled }.map { it.id }.toSet()
    val allIds: Set<String> = all.map { it.id }.toSet()

    fun estimateToolsTokens(enabledIds: Set<String>): Int {
        if (enabledIds.isEmpty()) return 0
        val sum = all.filter { it.id in enabledIds }.sumOf { it.estimatedTokens }
        return BASE_TOOLS_OVERHEAD_TOKENS + sum
    }

    fun estimateTextTokens(text: String): Int {
        if (text.isBlank()) return 0
        var ascii = 0
        var nonAscii = 0
        for (ch in text) {
            if (ch.code < 128) ascii++ else nonAscii++
        }
        return ((ascii / 3.8) + (nonAscii * 0.85)).toInt().coerceAtLeast(1)
    }
}

data class AppSettingsData(
    val themeMode: AppThemeMode = AppThemeMode.TERMINAL_BLACK,
    val selectedModelId: String = AppSettingsRepository.LOCAL_DEFAULT_MODEL_ID,
    val remoteBaseUrl: String = AppSettingsRepository.DEFAULT_REMOTE_URL,
    val remoteApiKey: String = "",
    val remotePresets: List<RemoteEndpointPreset> = emptyList(),
    val activeRemotePresetId: String = "",
    val discoveredRemoteModels: List<String> = emptyList(),
    val discoveredModelsByPreset: Map<String, List<String>> = emptyMap(),
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val irodoriVoice: String = "a",
    val ttsSpeechRate: Float = 1.05f,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
    val autoCompactEnabled: Boolean = true,
    val resourceLimitMode: ResourceLimitMode = ResourceLimitMode.AUTO,
    val visionEnabled: Boolean = false,
    val localRagMode: LocalRagMode = LocalRagMode.AUTO,
    val memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH,
    val skillsFolderPath: String = AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH,
    val modelsFolderPath: String = AppSettingsRepository.DEFAULT_MODELS_FOLDER_PATH,
    val exportFolderPath: String = AppSettingsRepository.DEFAULT_EXPORT_FOLDER_PATH,
    val archiveFolderPath: String = AppSettingsRepository.DEFAULT_ARCHIVE_FOLDER_PATH
) {
    val localRagEnabled: Boolean get() = localRagMode != LocalRagMode.OFF

    fun resolveRemoteEndpoint(modelId: String = selectedModelId): Triple<String, String, String>? {
        if (!modelId.startsWith("remote:")) return null
        val rest = modelId.removePrefix("remote:")
        val matchedPreset = remotePresets.firstOrNull { rest.startsWith("${it.id}:") }
        if (matchedPreset != null) {
            val modelName = rest.removePrefix("${matchedPreset.id}:").trim()
            if (matchedPreset.baseUrl.isBlank()) return null
            val effectiveModel = modelName.ifBlank {
                discoveredModelsByPreset[matchedPreset.id]?.firstOrNull()
                    ?: discoveredRemoteModels.firstOrNull()
                    ?: AppSettingsRepository.PRESET_REMOTE_MODELS.first()
            }
            return Triple(matchedPreset.baseUrl, matchedPreset.apiKey, effectiveModel)
        }
        if (remoteBaseUrl.isBlank()) return null
        val effectiveModel = rest.trim().ifBlank {
            discoveredRemoteModels.firstOrNull()
                ?: AppSettingsRepository.PRESET_REMOTE_MODELS.first()
        }
        return Triple(remoteBaseUrl, remoteApiKey, effectiveModel)
    }
}

class AppSettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppSettingsData {
        val themeName = prefs.getString(KEY_THEME_MODE, AppThemeMode.TERMINAL_BLACK.name)
        val theme = runCatching { AppThemeMode.valueOf(themeName ?: AppThemeMode.TERMINAL_BLACK.name) }
            .getOrDefault(AppThemeMode.TERMINAL_BLACK)

        val modeName = prefs.getString(KEY_TTS_ENGINE_MODE, TtsEngineMode.ANDROID.name)
        val mode = runCatching { TtsEngineMode.valueOf(modeName ?: TtsEngineMode.ANDROID.name) }
            .getOrDefault(TtsEngineMode.ANDROID)

        val savedTools = prefs.getStringSet(KEY_ENABLED_TOOLS, null)
        val migratedShell = prefs.getBoolean(KEY_TOOL_DEFAULTS_V2, false)
        val tools = if (!migratedShell) {
            val base = savedTools?.toMutableSet() ?: ToolCatalog.defaultEnabledIds.toMutableSet()
            base.add("runShell")
            base.removeAll(setOf("createDirectory", "moveFileOrFolder", "moveMultiple", "searchFiles"))
            prefs.edit()
                .putStringSet(KEY_ENABLED_TOOLS, HashSet(base))
                .putBoolean(KEY_TOOL_DEFAULTS_V2, true)
                .apply()
            base.toSet()
        } else {
            savedTools?.toSet() ?: ToolCatalog.defaultEnabledIds
        }

        val savedPrompt = prefs.getString(KEY_SYSTEM_PROMPT, null)
        val prompt = if (savedPrompt.isNullOrBlank()) DEFAULT_SYSTEM_PROMPT else savedPrompt

        val savedMemoryPath = prefs.getString(KEY_MEMORY_FOLDER_PATH, DEFAULT_MEMORY_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_MEMORY_FOLDER_PATH }
        val savedSkillsPath = prefs.getString(KEY_SKILLS_FOLDER_PATH, DEFAULT_SKILLS_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_SKILLS_FOLDER_PATH }
        val savedModelsPath = prefs.getString(KEY_MODELS_FOLDER_PATH, DEFAULT_MODELS_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_MODELS_FOLDER_PATH }
        val savedExportPath = prefs.getString(KEY_EXPORT_FOLDER_PATH, DEFAULT_EXPORT_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_EXPORT_FOLDER_PATH }
        val savedArchivePath = prefs.getString(KEY_ARCHIVE_FOLDER_PATH, DEFAULT_ARCHIVE_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_ARCHIVE_FOLDER_PATH }

        val selectedModelId = prefs.getString(KEY_SELECTED_MODEL_ID, LOCAL_DEFAULT_MODEL_ID)
            ?.trim().orEmpty().ifBlank { LOCAL_DEFAULT_MODEL_ID }

        val remoteUrl = prefs.getString(KEY_REMOTE_BASE_URL, DEFAULT_REMOTE_URL)
            ?.trim().orEmpty().ifBlank { DEFAULT_REMOTE_URL }

        val remoteApiKey = prefs.getString(KEY_REMOTE_API_KEY, "")?.trim().orEmpty()

        val presets = loadRemotePresetsInternal(remoteUrl, remoteApiKey)
        val savedActiveId = prefs.getString(KEY_ACTIVE_REMOTE_PRESET_ID, "")?.trim().orEmpty()
        val activePreset = presets.firstOrNull { it.id == savedActiveId }
            ?: presets.firstOrNull { it.baseUrl.equals(remoteUrl, ignoreCase = true) }
            ?: presets.first()

        val discovered = prefs.getString(KEY_DISCOVERED_REMOTE_MODELS, "")
            .orEmpty()
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val discoveredByPreset = loadDiscoveredModelsByPresetInternal(activePreset.id, discovered)

        val resLimitName = prefs.getString(KEY_RESOURCE_LIMIT_MODE, ResourceLimitMode.AUTO.name)
        val resLimit = runCatching { ResourceLimitMode.valueOf(resLimitName ?: ResourceLimitMode.AUTO.name) }
            .getOrDefault(ResourceLimitMode.AUTO)

        val ragModeName = prefs.getString(KEY_LOCAL_RAG_MODE, null)
        val ragMode = if (ragModeName != null) {
            runCatching { LocalRagMode.valueOf(ragModeName) }.getOrDefault(LocalRagMode.AUTO)
        } else {
            if (prefs.getBoolean(KEY_LOCAL_RAG_ENABLED, true)) LocalRagMode.AUTO else LocalRagMode.OFF
        }

        return AppSettingsData(
            themeMode = theme,
            selectedModelId = selectedModelId,
            remoteBaseUrl = remoteUrl,
            remoteApiKey = remoteApiKey,
            remotePresets = presets,
            activeRemotePresetId = activePreset.id,
            discoveredRemoteModels = discovered,
            discoveredModelsByPreset = discoveredByPreset,
            maxContextTokens = prefs.getInt(KEY_MAX_TOKENS, 8192),
            ttsEngineMode = mode,
            ttsSpeakerId = prefs.getInt(KEY_TTS_SPEAKER_ID, SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID),
            irodoriVoice = prefs.getString(KEY_IRODORI_VOICE, "a")?.ifBlank { "a" } ?: "a",
            ttsSpeechRate = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.05f).coerceIn(0.6f, 1.8f),
            systemPrompt = prompt,
            enabledToolIds = tools,
            autoCompactEnabled = prefs.getBoolean(KEY_AUTO_COMPACT_ENABLED, true),
            resourceLimitMode = resLimit,
            visionEnabled = prefs.getBoolean(KEY_VISION_ENABLED, false),
            localRagMode = ragMode,
            memoryFolderPath = savedMemoryPath,
            skillsFolderPath = savedSkillsPath,
            modelsFolderPath = savedModelsPath,
            exportFolderPath = savedExportPath,
            archiveFolderPath = savedArchivePath
        )
    }

    fun saveThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun saveResourceLimitMode(mode: ResourceLimitMode) {
        prefs.edit().putString(KEY_RESOURCE_LIMIT_MODE, mode.name).apply()
    }

    fun saveVisionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VISION_ENABLED, enabled).apply()
    }

    fun saveLocalRagMode(mode: LocalRagMode) {
        prefs.edit()
            .putString(KEY_LOCAL_RAG_MODE, mode.name)
            .putBoolean(KEY_LOCAL_RAG_ENABLED, mode != LocalRagMode.OFF)
            .apply()
    }

    fun saveSelectedModelId(modelId: String) {
        prefs.edit().putString(KEY_SELECTED_MODEL_ID, modelId).apply()
    }

    private fun loadRemotePresetsInternal(fallbackUrl: String, fallbackKey: String): List<RemoteEndpointPreset> {
        val raw = prefs.getString(KEY_REMOTE_PRESETS, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val type = object : TypeToken<List<RemoteEndpointPreset>>() {}.type
                Gson().fromJson<List<RemoteEndpointPreset>>(raw, type)
            }.getOrNull().orEmpty().filter { it.name.isNotBlank() && it.baseUrl.isNotBlank() }
            if (parsed.isNotEmpty()) return parsed
        }
        val defaults = listOf(
            RemoteEndpointPreset(
                id = "preset_home_pc",
                name = "自宅PC",
                baseUrl = fallbackUrl.ifBlank { DEFAULT_REMOTE_URL },
                apiKey = fallbackKey
            ),
            RemoteEndpointPreset(
                id = "preset_mobiinfer",
                name = "MobiInfer",
                baseUrl = DEFAULT_MOBIINFER_URL,
                apiKey = ""
            )
        )
        saveRemotePresets(defaults, defaults.first().id)
        return defaults
    }

    fun saveRemotePresets(presets: List<RemoteEndpointPreset>, activePresetId: String) {
        prefs.edit()
            .putString(KEY_REMOTE_PRESETS, Gson().toJson(presets))
            .putString(KEY_ACTIVE_REMOTE_PRESET_ID, activePresetId)
            .apply()
    }

    fun saveRemoteConfig(baseUrl: String, apiKey: String) {
        prefs.edit()
            .putString(KEY_REMOTE_BASE_URL, baseUrl.trim().trimEnd('/'))
            .putString(KEY_REMOTE_API_KEY, apiKey.trim())
            .apply()
    }

    fun saveDiscoveredRemoteModels(models: List<String>) {
        prefs.edit().putString(KEY_DISCOVERED_REMOTE_MODELS, models.distinct().joinToString("\n")).apply()
    }

    private fun loadDiscoveredModelsByPresetInternal(
        activePresetId: String,
        legacyDiscovered: List<String>
    ): Map<String, List<String>> {
        val raw = prefs.getString(KEY_DISCOVERED_MODELS_BY_PRESET, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching {
                val type = object : TypeToken<Map<String, List<String>>>() {}.type
                Gson().fromJson<Map<String, List<String>>>(raw, type)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return if (legacyDiscovered.isNotEmpty() && activePresetId.isNotBlank()) {
            mapOf(activePresetId to legacyDiscovered)
        } else {
            emptyMap()
        }
    }

    fun saveDiscoveredModelsByPreset(modelsByPreset: Map<String, List<String>>) {
        val clean = modelsByPreset.mapValues { (_, list) -> list.distinct() }
        prefs.edit().putString(KEY_DISCOVERED_MODELS_BY_PRESET, Gson().toJson(clean)).apply()
    }

    fun saveMaxContextTokens(tokens: Int) {
        prefs.edit().putInt(KEY_MAX_TOKENS, tokens).apply()
    }

    fun saveTtsEngineMode(mode: TtsEngineMode) {
        prefs.edit().putString(KEY_TTS_ENGINE_MODE, mode.name).apply()
    }

    fun saveTtsSpeakerId(sid: Int) {
        prefs.edit().putInt(KEY_TTS_SPEAKER_ID, sid).apply()
    }

    fun saveIrodoriVoice(voice: String) {
        prefs.edit().putString(KEY_IRODORI_VOICE, voice).apply()
    }

    fun saveTtsSpeechRate(rate: Float) {
        prefs.edit().putFloat(KEY_TTS_SPEECH_RATE, rate.coerceIn(0.6f, 1.8f)).apply()
    }

    fun saveSystemPrompt(prompt: String) {
        val clean = prompt.trim().ifBlank { DEFAULT_SYSTEM_PROMPT }
        prefs.edit().putString(KEY_SYSTEM_PROMPT, clean).apply()
    }

    fun saveEnabledTools(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_ENABLED_TOOLS, HashSet(ids)).apply()
    }

    fun saveAutoCompactEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_COMPACT_ENABLED, enabled).apply()
    }

    fun saveMemoryFolderPath(path: String) {
        val clean = path.trim().ifBlank { DEFAULT_MEMORY_FOLDER_PATH }
        prefs.edit().putString(KEY_MEMORY_FOLDER_PATH, clean).apply()
    }

    fun saveSkillsFolderPath(path: String) {
        val clean = path.trim().ifBlank { DEFAULT_SKILLS_FOLDER_PATH }
        prefs.edit().putString(KEY_SKILLS_FOLDER_PATH, clean).apply()
    }

    fun loadModelsFolderPath(): String =
        prefs.getString(KEY_MODELS_FOLDER_PATH, DEFAULT_MODELS_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_MODELS_FOLDER_PATH }

    fun saveModelsFolderPath(path: String) {
        val clean = path.trim().ifBlank { DEFAULT_MODELS_FOLDER_PATH }
        prefs.edit().putString(KEY_MODELS_FOLDER_PATH, clean).apply()
    }

    fun saveExportFolderPath(path: String) {
        val clean = path.trim().ifBlank { DEFAULT_EXPORT_FOLDER_PATH }
        prefs.edit().putString(KEY_EXPORT_FOLDER_PATH, clean).apply()
    }

    fun saveArchiveFolderPath(path: String) {
        val clean = path.trim().ifBlank { DEFAULT_ARCHIVE_FOLDER_PATH }
        prefs.edit().putString(KEY_ARCHIVE_FOLDER_PATH, clean).apply()
    }

    fun loadDraftText(): String = prefs.getString(KEY_DRAFT_TEXT, "") ?: ""

    fun saveDraftText(text: String) {
        prefs.edit().putString(KEY_DRAFT_TEXT, text).apply()
    }

    companion object {
        private const val PREFS_NAME = "monolith_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_SELECTED_MODEL_ID = "selected_model_id"
        private const val KEY_REMOTE_BASE_URL = "remote_base_url"
        private const val KEY_REMOTE_API_KEY = "remote_api_key"
        private const val KEY_REMOTE_PRESETS = "remote_presets_json"
        private const val KEY_ACTIVE_REMOTE_PRESET_ID = "active_remote_preset_id"
        private const val KEY_DISCOVERED_REMOTE_MODELS = "discovered_remote_models"
        private const val KEY_DISCOVERED_MODELS_BY_PRESET = "discovered_models_by_preset_json"
        private const val KEY_MAX_TOKENS = "max_context_tokens"
        private const val KEY_TTS_ENGINE_MODE = "tts_engine_mode"
        private const val KEY_TTS_SPEAKER_ID = "tts_speaker_id"
        private const val KEY_IRODORI_VOICE = "irodori_voice"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_ENABLED_TOOLS = "enabled_tool_ids"
        private const val KEY_AUTO_COMPACT_ENABLED = "auto_compact_enabled"
        private const val KEY_RESOURCE_LIMIT_MODE = "resource_limit_mode"
        private const val KEY_VISION_ENABLED = "vision_enabled"
        private const val KEY_LOCAL_RAG_ENABLED = "local_rag_enabled"
        private const val KEY_LOCAL_RAG_MODE = "local_rag_mode"
        private const val KEY_MEMORY_FOLDER_PATH = "memory_folder_path"
        private const val KEY_SKILLS_FOLDER_PATH = "skills_folder_path"
        private const val KEY_MODELS_FOLDER_PATH = "models_folder_path"
        private const val KEY_EXPORT_FOLDER_PATH = "export_folder_path"
        private const val KEY_ARCHIVE_FOLDER_PATH = "archive_folder_path"
        private const val KEY_DRAFT_TEXT = "draft_text"
        private const val KEY_TOOL_DEFAULTS_V2 = "tool_defaults_v2"

        const val LOCAL_DEFAULT_MODEL_ID = "local:default"
        const val DEFAULT_REMOTE_URL = "http://192.168.1.10:11434"
        const val DEFAULT_MOBIINFER_URL = "http://127.0.0.1:8080/v1"
        const val DEFAULT_MEMORY_FOLDER_PATH = "Documents/MonolithMemory"
        const val DEFAULT_SKILLS_FOLDER_PATH = "Documents/Context/assets/skills"
        const val DEFAULT_MODELS_FOLDER_PATH = "Documents/MonolithModels"
        const val DEFAULT_EXPORT_FOLDER_PATH = "Documents/MonolithLogs"
        const val DEFAULT_ARCHIVE_FOLDER_PATH = "Documents/MonolithArchive"

        val PRESET_REMOTE_MODELS: List<String> = listOf(
            "qwen4-enpitsu-64k",
            "Qwen4-35B-A3B-Enpitsu-JA-v2",
            "home-lfm3-1.7B"
        )

        val DEFAULT_SYSTEM_PROMPT: String = """
            あなたは Galaxy 端末上で動作するパーソナルAI「MonolithAgent」です。
            - ユーザーには日本語で簡潔かつ的確に返答してください。
            - ファイル・フォルダの移動・コピー・一括操作・検索・削除・フォルダ作成には runShell（作業ディレクトリ /storage/emulated/0）を優先して使い、テキストの読み書きには readTextFile / writeTextFile を使ってください。
        """.trimIndent()
    }
}
