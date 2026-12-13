package com.guenmaru.monolithagent.data

import android.content.Context
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine

enum class TtsEngineMode(val label: String) {
    ANDROID("Android"),
    KOKORO("Kokoro")
}

enum class AppThemeMode(val label: String) {
    TERMINAL_BLACK("Terminal"),
    OBSIDIAN_NAVY("Obsidian")
}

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
        ToolDescriptor("createDirectory", "作成", "ファイル", "フォルダ作成", 85),
        ToolDescriptor("moveFileOrFolder", "移動", "ファイル", "単一移動・改名", 115),
        ToolDescriptor("moveMultiple", "一括移動", "ファイル", "複数アイテム移動", 115),
        ToolDescriptor("copyFileOrFolder", "コピー", "ファイル", "コピー", 105, defaultEnabled = false),
        ToolDescriptor("searchFiles", "検索", "ファイル", "ファイル名検索", 105),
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
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val ttsSpeechRate: Float = 1.05f,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
    val memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH
)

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
        val tools = savedTools?.toSet() ?: ToolCatalog.defaultEnabledIds

        val savedPrompt = prefs.getString(KEY_SYSTEM_PROMPT, null)
        val prompt = if (savedPrompt.isNullOrBlank()) DEFAULT_SYSTEM_PROMPT else savedPrompt

        val savedMemoryPath = prefs.getString(KEY_MEMORY_FOLDER_PATH, DEFAULT_MEMORY_FOLDER_PATH)
            ?.trim().orEmpty().ifBlank { DEFAULT_MEMORY_FOLDER_PATH }

        return AppSettingsData(
            themeMode = theme,
            maxContextTokens = prefs.getInt(KEY_MAX_TOKENS, 8192),
            ttsEngineMode = mode,
            ttsSpeakerId = prefs.getInt(KEY_TTS_SPEAKER_ID, SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID),
            ttsSpeechRate = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.05f).coerceIn(0.6f, 1.8f),
            systemPrompt = prompt,
            enabledToolIds = tools,
            memoryFolderPath = savedMemoryPath
        )
    }

    fun saveThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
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

    fun saveMemoryFolderPath(path: String) {
        val clean = path.trim().trimStart('/').ifBlank { DEFAULT_MEMORY_FOLDER_PATH }
        prefs.edit().putString(KEY_MEMORY_FOLDER_PATH, clean).apply()
    }

    companion object {
        private const val PREFS_NAME = "monolith_prefs"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_MAX_TOKENS = "max_context_tokens"
        private const val KEY_TTS_ENGINE_MODE = "tts_engine_mode"
        private const val KEY_TTS_SPEAKER_ID = "tts_speaker_id"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_ENABLED_TOOLS = "enabled_tool_ids"
        private const val KEY_MEMORY_FOLDER_PATH = "memory_folder_path"
        const val DEFAULT_MEMORY_FOLDER_PATH = "Documents/MonolithMemory"

        val DEFAULT_SYSTEM_PROMPT: String = """
            あなたは Galaxy 端末上で完全ローカル動作するパーソナルAI「MonolithAgent」です。
            - ユーザーには日本語で簡潔かつ的確に返答してください。
            - [VOICE_MODE] が先頭に付いた発話には、読み上げに適した自然な日本語の口語で 1〜3 文以内に短く答えてください。返答に [VOICE_MODE] というタグや記号・箇条書きは絶対に含めないでください。
            - ファイル・フォルダ操作には Termux ではなく有効化された内部ストレージツールを使ってください。
            - 2つ以上のファイルやフォルダを移動するときは、moveMultiple が有効なら1回にまとめて移動してください。
        """.trimIndent()
    }
}
