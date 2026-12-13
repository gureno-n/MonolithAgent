package com.guenmaru.monolithagent.data

import android.content.Context
import com.guenmaru.monolithagent.audio.SherpaVoiceEngine

enum class TtsEngineMode(val label: String) {
    ANDROID("Android標準"),
    KOKORO("Kokoro")
}

data class ToolDescriptor(
    val id: String,
    val displayName: String,
    val category: String,
    val description: String,
    val defaultEnabled: Boolean = true
)

object ToolCatalog {
    val all: List<ToolDescriptor> = listOf(
        ToolDescriptor("webSearch", "Web検索", "ネットワーク", "DuckDuckGo / Wikipedia で最新情報を検索"),
        ToolDescriptor("listFiles", "ファイル一覧", "ストレージ", "フォルダ内のファイル・ディレクトリ一覧を取得"),
        ToolDescriptor("readTextFile", "テキスト読込", "ストレージ", "UTF-8テキストファイルの内容を読み取る"),
        ToolDescriptor("writeTextFile", "テキスト書込", "ストレージ", "テキストファイルの作成・上書き・追記"),
        ToolDescriptor("createDirectory", "フォルダ作成", "ストレージ", "新しいフォルダを作成"),
        ToolDescriptor("moveFileOrFolder", "単一移動", "ストレージ", "ファイル・フォルダを1件移動または改名"),
        ToolDescriptor("moveMultiple", "一括移動", "ストレージ", "複数アイテムを1回でまとめて移動"),
        ToolDescriptor("copyFileOrFolder", "コピー", "ストレージ", "ファイル・フォルダをコピー", defaultEnabled = false),
        ToolDescriptor("searchFiles", "ファイル検索", "ストレージ", "ファイル名で内部ストレージを検索"),
        ToolDescriptor("deleteFile", "ファイル削除", "ストレージ", "ファイルまたは空フォルダを削除", defaultEnabled = false),
        ToolDescriptor("copyToClipboard", "クリップボード書込", "システム", "テキストをクリップボードへコピー", defaultEnabled = false),
        ToolDescriptor("readClipboard", "クリップボード読込", "システム", "クリップボードのテキストを取得", defaultEnabled = false),
        ToolDescriptor("openUrl", "URLを開く", "システム", "ブラウザでURLを開く", defaultEnabled = false),
        ToolDescriptor("runTermuxCommand", "Termux実行", "システム", "Termuxコマンドを実行", defaultEnabled = false)
    )

    val defaultEnabledIds: Set<String> = all.filter { it.defaultEnabled }.map { it.id }.toSet()
    val allIds: Set<String> = all.map { it.id }.toSet()
}

data class AppSettingsData(
    val maxContextTokens: Int = 8192,
    val ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID,
    val ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID,
    val ttsSpeechRate: Float = 1.05f,
    val systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
    val enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds
)

class AppSettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppSettingsData {
        val modeName = prefs.getString(KEY_TTS_ENGINE_MODE, TtsEngineMode.ANDROID.name)
        val mode = runCatching { TtsEngineMode.valueOf(modeName ?: TtsEngineMode.ANDROID.name) }
            .getOrDefault(TtsEngineMode.ANDROID)

        val savedTools = prefs.getStringSet(KEY_ENABLED_TOOLS, null)
        val tools = savedTools?.toSet() ?: ToolCatalog.defaultEnabledIds

        val savedPrompt = prefs.getString(KEY_SYSTEM_PROMPT, null)
        val prompt = if (savedPrompt.isNullOrBlank()) DEFAULT_SYSTEM_PROMPT else savedPrompt

        return AppSettingsData(
            maxContextTokens = prefs.getInt(KEY_MAX_TOKENS, 8192),
            ttsEngineMode = mode,
            ttsSpeakerId = prefs.getInt(KEY_TTS_SPEAKER_ID, SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID),
            ttsSpeechRate = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.05f).coerceIn(0.6f, 1.8f),
            systemPrompt = prompt,
            enabledToolIds = tools
        )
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

    companion object {
        private const val PREFS_NAME = "monolith_prefs"
        private const val KEY_MAX_TOKENS = "max_context_tokens"
        private const val KEY_TTS_ENGINE_MODE = "tts_engine_mode"
        private const val KEY_TTS_SPEAKER_ID = "tts_speaker_id"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_ENABLED_TOOLS = "enabled_tool_ids"

        val DEFAULT_SYSTEM_PROMPT: String = """
            あなたは Galaxy 端末上で完全ローカル動作するパーソナルAI「MonolithAgent」です。
            - ユーザーには日本語で簡潔かつ的確に返答してください。
            - [VOICE_MODE] が先頭に付いた発話には、読み上げに適した自然な日本語の口語で 1〜3 文以内に短く答えてください。返答に [VOICE_MODE] というタグや記号・箇条書きは絶対に含めないでください。
            - ファイル・フォルダ操作には Termux ではなく有効化された内部ストレージツールを使ってください。
            - 2つ以上のファイルやフォルダを移動するときは、moveMultiple が有効なら1回にまとめて移動してください。
        """.trimIndent()
    }
}
