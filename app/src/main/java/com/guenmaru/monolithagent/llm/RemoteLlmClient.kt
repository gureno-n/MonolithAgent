package com.guenmaru.monolithagent.llm

import android.content.Context
import android.util.Base64
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.tools.MonolithToolCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Remote LLM client supporting both Ollama native API (/api/chat, /api/tags)
 * and OpenAI-compatible API (/v1/chat/completions, /v1/models) for llama-server / vLLM.
 * Supports streaming, thinking channel, multimodal Base64 images, and local tool execution loop.
 */
class RemoteLlmClient(
    private val appContext: Context,
    private val onToolLog: (String) -> Unit = {}
) {
    private val activeConn = AtomicReference<HttpURLConnection?>(null)
    private val cancelRequested = AtomicBoolean(false)

    fun cancelActiveRequest() {
        cancelRequested.set(true)
        val conn = activeConn.getAndSet(null) ?: return
        Thread {
            runCatching { conn.disconnect() }
        }.start()
    }

    suspend fun fetchAvailableModels(
        baseUrl: String,
        apiKey: String = ""
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isEmpty()) throw IllegalArgumentException("URLが空です")

            val isOpenAiStyle = cleanBase.endsWith("/v1") || cleanBase.contains("/v1/")
            if (!isOpenAiStyle) {
                // Try Ollama /api/tags first
                val ollamaRes = runCatching { fetchOllamaTags("$cleanBase/api/tags", apiKey) }.getOrNull()
                if (ollamaRes != null) return@runCatching ollamaRes
            }

            // Fallback or explicit OpenAI-compatible /v1/models
            val modelsUrl = if (cleanBase.endsWith("/v1")) "$cleanBase/models" else "$cleanBase/v1/models"
            fetchOpenAiModels(modelsUrl, apiKey)
        }
    }

    private fun fetchOllamaTags(urlStr: String, apiKey: String): List<String> {
        val conn = openConn(urlStr, "GET", apiKey, connectMs = 5000, readMs = 7000)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONObject(body)
            val arr = root.optJSONArray("models") ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("name").orEmpty().trim()
                if (name.isNotEmpty()) out += name
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchOpenAiModels(urlStr: String, apiKey: String): List<String> {
        val conn = openConn(urlStr, "GET", apiKey, connectMs = 5000, readMs = 7000)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONObject(body)
            val arr = root.optJSONArray("data") ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty().trim()
                if (id.isNotEmpty()) out += id
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    suspend fun streamReply(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        memoryFolderPath: String,
        compactedSummary: String,
        history: List<ChatMessage>,
        userText: String,
        mode: InteractionMode,
        maxContextTokens: Int,
        enabledToolIds: Set<String>,
        imageFilePath: String? = null,
        onStatusChanged: (String) -> Unit = {},
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        cancelRequested.set(false)
        runCatching {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isEmpty()) throw IllegalStateException("Remote URLが未設定です")
            val isOpenAi = cleanBase.endsWith("/v1") || cleanBase.contains("/v1/")

            val nowStr = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.JAPAN).format(Date())
            val memFull = if (memoryFolderPath.startsWith("/")) memoryFolderPath else "/storage/emulated/0/$memoryFolderPath"
            val fullSystem = buildString {
                append(systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT })
                append("\n\n現在日時: $nowStr JST（最新情報の検索時はこの年・日付を基準にすること）")
                append("\n共有メモリフォルダ: $memFull（記憶・STATUS.md・進捗の参照や編集はこのフォルダを基準に行うこと）")
                if (compactedSummary.isNotBlank()) {
                    append("\n\n【これまでの会話の圧縮要約】\n")
                    append(compactedSummary.trim())
                }
            }

            val promptText = if (mode == InteractionMode.VOICE) "[VOICE_MODE] $userText" else userText
            val useTools = mode != InteractionMode.VOICE && enabledToolIds.isNotEmpty()
            val toolsJson = if (useTools) buildToolSchemas(enabledToolIds) else null
            val toolCore = MonolithToolCore(appContext, onToolLog)

            if (isOpenAi) {
                runOpenAiLoop(
                    baseUrl = cleanBase,
                    apiKey = apiKey,
                    modelName = modelName,
                    systemPrompt = fullSystem,
                    history = history,
                    userText = promptText,
                    imageFilePath = imageFilePath,
                    toolsJson = toolsJson,
                    toolCore = toolCore,
                    onStatusChanged = onStatusChanged,
                    onThoughtDelta = onThoughtDelta,
                    onTextDelta = onTextDelta
                )
            } else {
                runOllamaLoop(
                    baseUrl = cleanBase,
                    apiKey = apiKey,
                    modelName = modelName,
                    systemPrompt = fullSystem,
                    history = history,
                    userText = promptText,
                    imageFilePath = imageFilePath,
                    maxContextTokens = maxContextTokens,
                    toolsJson = toolsJson,
                    toolCore = toolCore,
                    onStatusChanged = onStatusChanged,
                    onThoughtDelta = onThoughtDelta,
                    onTextDelta = onTextDelta
                )
            }
        }
    }

    private fun runOllamaLoop(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        imageFilePath: String?,
        maxContextTokens: Int,
        toolsJson: JSONArray?,
        toolCore: MonolithToolCore,
        onStatusChanged: (String) -> Unit,
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ) {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        for (m in history.takeLast(18)) {
            if (m.role == MessageRole.SYSTEM || m.text.isBlank()) continue
            messages.put(
                JSONObject()
                    .put("role", if (m.role == MessageRole.USER) "user" else "assistant")
                    .put("content", m.text)
            )
        }

        val userObj = JSONObject().put("role", "user").put("content", userText)
        if (!imageFilePath.isNullOrBlank()) {
            val file = File(imageFilePath)
            if (file.exists()) {
                val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                userObj.put("images", JSONArray().put(b64))
            }
        }
        messages.put(userObj)

        val endpoint = "$baseUrl/api/chat"
        var activeModel = modelName
        var allowTools = toolsJson != null && toolsJson.length() > 0
        var retriedModel = false
        var retriedNoTools = false
        var round = 0
        while (round < 6 && !cancelRequested.get()) {
            round++
            val payload = JSONObject()
                .put("model", activeModel)
                .put("messages", messages)
                .put("stream", true)
                .put("options", JSONObject().put("num_ctx", maxContextTokens))
            if (allowTools && toolsJson != null && toolsJson.length() > 0) {
                payload.put("tools", toolsJson)
            }

            onStatusChanged(if (round == 1) "接続中..." else "応答生成中...")
            val conn = openConn(endpoint, "POST", apiKey, connectMs = 10000, readMs = 120000)
            activeConn.set(conn)
            val assistantText = StringBuilder()
            val pendingToolCalls = mutableListOf<Pair<String, JSONObject>>()
            var retrySameRound = false

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                onStatusChanged(if (round == 1) "モデル読込中..." else "応答待機中...")
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errBody = runCatching {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }
                    }.getOrNull().orEmpty()

                    // Auto-fallback 1: model does not support tools -> retry without tools
                    if (code == 400 && allowTools && !retriedNoTools &&
                        errBody.contains("tool", ignoreCase = true)
                    ) {
                        allowTools = false
                        retriedNoTools = true
                        retrySameRound = true
                        round--
                    } else if (code == 404 && !retriedModel) {
                        // Auto-fallback 2: resolve exact tag/case from /api/tags
                        val tags = runCatching { fetchOllamaTags("$baseUrl/api/tags", apiKey) }.getOrDefault(emptyList())
                        val needle = activeModel.lowercase(Locale.US).substringBefore(":")
                        val matched = tags.firstOrNull { it.equals(activeModel, ignoreCase = true) }
                            ?: tags.firstOrNull { it.lowercase(Locale.US).substringBefore(":") == needle }
                            ?: tags.firstOrNull { it.lowercase(Locale.US).contains(needle) }
                        if (matched != null && matched != activeModel) {
                            activeModel = matched
                            retriedModel = true
                            retrySameRound = true
                            round--
                        } else {
                            throw IllegalStateException("Ollama HTTP $code: ${errBody.take(240)}")
                        }
                    } else {
                        throw IllegalStateException("Ollama HTTP $code: ${errBody.take(240)}")
                    }
                }

                if (!retrySameRound)

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null && !cancelRequested.get()) {
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                            val msg = obj?.optJSONObject("message")
                            if (msg != null) {
                                val think = msg.optString("thinking", "")
                                if (think.isNotEmpty()) onThoughtDelta(think)

                                val content = msg.optString("content", "")
                                if (content.isNotEmpty()) {
                                    assistantText.append(content)
                                    onTextDelta(content)
                                }

                                val tcs = msg.optJSONArray("tool_calls")
                                if (tcs != null) {
                                    for (i in 0 until tcs.length()) {
                                        val fn = tcs.optJSONObject(i)?.optJSONObject("function") ?: continue
                                        val name = fn.optString("name", "")
                                        val argsObj = fn.optJSONObject("arguments") ?: run {
                                            val rawArgs = fn.optString("arguments", "{}")
                                            runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())
                                        }
                                        if (name.isNotBlank()) pendingToolCalls += name to argsObj
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                }
            } finally {
                activeConn.compareAndSet(conn, null)
                conn.disconnect()
            }

            if (retrySameRound) continue
            if (pendingToolCalls.isEmpty() || cancelRequested.get()) break

            // Append assistant tool call turn and execute tools locally on device
            val toolCallsArr = JSONArray()
            for ((name, args) in pendingToolCalls) {
                toolCallsArr.put(
                    JSONObject().put(
                        "function",
                        JSONObject().put("name", name).put("arguments", args)
                    )
                )
            }
            messages.put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", assistantText.toString())
                    .put("tool_calls", toolCallsArr)
            )
            for ((name, args) in pendingToolCalls) {
                onStatusChanged("ツール実行: $name")
                val resMap = executeLocalTool(toolCore, name, args)
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("name", name)
                        .put("content", mapToJsonString(resMap))
                )
            }
        }
    }

    private fun runOpenAiLoop(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userText: String,
        imageFilePath: String?,
        toolsJson: JSONArray?,
        toolCore: MonolithToolCore,
        onStatusChanged: (String) -> Unit,
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ) {
        onStatusChanged("接続中...")
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        for (m in history.takeLast(18)) {
            if (m.role == MessageRole.SYSTEM || m.text.isBlank()) continue
            messages.put(
                JSONObject()
                    .put("role", if (m.role == MessageRole.USER) "user" else "assistant")
                    .put("content", m.text)
            )
        }

        if (!imageFilePath.isNullOrBlank() && File(imageFilePath).exists()) {
            val b64 = Base64.encodeToString(File(imageFilePath).readBytes(), Base64.NO_WRAP)
            val contentArr = JSONArray()
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                .put(JSONObject().put("type", "text").put("text", userText))
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", userText))
        }

        val endpoint = if (baseUrl.endsWith("/v1")) "$baseUrl/chat/completions" else "$baseUrl/v1/chat/completions"
        var round = 0
        while (round < 6 && !cancelRequested.get()) {
            round++
            val payload = JSONObject()
                .put("model", modelName)
                .put("messages", messages)
                .put("stream", true)
            if (toolsJson != null && toolsJson.length() > 0) {
                payload.put("tools", toolsJson)
            }

            val conn = openConn(endpoint, "POST", apiKey, connectMs = 10000, readMs = 120000)
            activeConn.set(conn)
            val assistantText = StringBuilder()
            val callBuilders = linkedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>() // id, name, args

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errBody = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
                    throw IllegalStateException("API HTTP $code: ${errBody.take(240)}")
                }

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null && !cancelRequested.get()) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("data:")) {
                            val data = trimmed.removePrefix("data:").trim()
                            if (data == "[DONE]") break
                            val obj = runCatching { JSONObject(data) }.getOrNull()
                            val delta = obj?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                            if (delta != null) {
                                val reasoning = delta.optString("reasoning_content", "")
                                    .ifEmpty { delta.optString("reasoning", "") }
                                if (reasoning.isNotEmpty()) onThoughtDelta(reasoning)

                                val content = delta.optString("content", "")
                                if (content.isNotEmpty()) {
                                    assistantText.append(content)
                                    onTextDelta(content)
                                }

                                val tcs = delta.optJSONArray("tool_calls")
                                if (tcs != null) {
                                    for (i in 0 until tcs.length()) {
                                        val tc = tcs.optJSONObject(i) ?: continue
                                        val idx = tc.optInt("index", i)
                                        val entry = callBuilders.getOrPut(idx) {
                                            Triple(StringBuilder(), StringBuilder(), StringBuilder())
                                        }
                                        val id = tc.optString("id", "")
                                        if (id.isNotEmpty()) entry.first.append(id)
                                        val fn = tc.optJSONObject("function")
                                        if (fn != null) {
                                            val name = fn.optString("name", "")
                                            if (name.isNotEmpty()) entry.second.append(name)
                                            val args = fn.optString("arguments", "")
                                            if (args.isNotEmpty()) entry.third.append(args)
                                        }
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                }
            } finally {
                activeConn.compareAndSet(conn, null)
                conn.disconnect()
            }

            if (callBuilders.isEmpty() || cancelRequested.get()) break

            val tcArr = JSONArray()
            val executed = mutableListOf<Triple<String, String, JSONObject>>()
            for ((idx, triple) in callBuilders) {
                val id = triple.first.toString().ifBlank { "call_$idx" }
                val name = triple.second.toString()
                val argsRaw = triple.third.toString().ifBlank { "{}" }
                val argsObj = runCatching { JSONObject(argsRaw) }.getOrDefault(JSONObject())
                tcArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("type", "function")
                        .put("function", JSONObject().put("name", name).put("arguments", argsRaw))
                )
                executed += Triple(id, name, argsObj)
            }
            messages.put(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", assistantText.toString())
                    .put("tool_calls", tcArr)
            )
            for ((id, name, argsObj) in executed) {
                val resMap = executeLocalTool(toolCore, name, argsObj)
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", id)
                        .put("content", mapToJsonString(resMap))
                )
            }
        }
    }

    suspend fun summarizeForCompaction(
        baseUrl: String,
        apiKey: String,
        modelName: String,
        messagesToCompact: List<ChatMessage>,
        previousSummary: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val transcript = buildString {
            if (previousSummary.isNotBlank()) {
                appendLine("【既存の要約】")
                appendLine(previousSummary.trim())
                appendLine()
            }
            appendLine("【圧縮する会話】")
            for (m in messagesToCompact) {
                if (m.role == MessageRole.SYSTEM) continue
                val role = if (m.role == MessageRole.USER) "User" else "Assistant"
                appendLine("$role: ${m.text.replace("\n", " ").take(600)}")
            }
        }.take(8000)

        streamReply(
            baseUrl = baseUrl,
            apiKey = apiKey,
            modelName = modelName,
            systemPrompt = "あなたは会話コンテキスト圧縮器です。必ず以下の2セクション形式のみで日本語出力してください（前置き・挨拶不要）。\n[FACTS]\n既存の重要事実と今回の会話を統合し、変わらない前提・決定事項・パス・進行中タスクを3〜5行の箇条書き（250文字以内）で最新化する。\n[BLOCK]\n今回新しく圧縮する会話の要点だけを3〜5行の箇条書き（250文字以内）で要約する。",
            memoryFolderPath = "",
            compactedSummary = "",
            history = emptyList(),
            userText = transcript,
            mode = InteractionMode.TEXT,
            maxContextTokens = 8192,
            enabledToolIds = emptySet(),
            imageFilePath = null,
            onThoughtDelta = {},
            onTextDelta = { sb.append(it) }
        ).map {
            sb.toString().trim().ifBlank { throw IllegalStateException("要約が空でした") }
        }
    }

    private fun openConn(
        urlStr: String,
        method: String,
        apiKey: String,
        connectMs: Int,
        readMs: Int
    ): HttpURLConnection {
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectMs
            readTimeout = readMs
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
    }

    private fun executeLocalTool(core: MonolithToolCore, name: String, args: JSONObject): Map<String, Any> {
        return when (name) {
            "webSearch" -> core.webSearch(args.optString("query"), args.optInt("maxResults", 5))
            "fetchWebPage" -> core.fetchWebPage(args.optString("url"), args.optInt("maxChars", 4000))
            "listFiles" -> core.listFiles(args.optString("path"))
            "createDirectory" -> core.createDirectory(args.optString("path"))
            "moveFileOrFolder" -> core.moveFileOrFolder(args.optString("sourcePath"), args.optString("destinationPath"))
            "moveMultiple" -> core.moveMultiple(args.optString("sourcePathsCsv"), args.optString("destinationDir"))
            "copyFileOrFolder" -> core.copyFileOrFolder(args.optString("sourcePath"), args.optString("destinationPath"))
            "readTextFile" -> core.readTextFile(args.optString("path"), args.optInt("maxChars", 8000))
            "writeTextFile" -> core.writeTextFile(args.optString("path"), args.optString("content"), args.optBoolean("append", false))
            "searchFiles" -> core.searchFiles(args.optString("rootPath").ifBlank { args.optString("directory") }, args.optString("query"))
            "deleteFile" -> core.deleteFile(args.optString("path"))
            "copyToClipboard" -> core.copyToClipboard(args.optString("text"))
            "readClipboard" -> core.readClipboard()
            "openUrl" -> core.openUrl(args.optString("url"))
            "runTermuxCommand" -> core.runTermuxCommand(args.optString("commandPath"), args.optString("argumentsCsv"))
            else -> mapOf("status" to "error", "message" to "Unknown tool: $name")
        }
    }

    private fun buildToolSchemas(enabledIds: Set<String>): JSONArray {
        val arr = JSONArray()
        fun addTool(name: String, desc: String, props: JSONObject, required: List<String>) {
            if (name !in enabledIds) return
            val params = JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required))
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", name)
                            .put("description", desc)
                            .put("parameters", params)
                    )
            )
        }
        fun prop(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)

        addTool("webSearch", "Search web and latest news (Google News RSS + DuckDuckGo).", JSONObject().put("query", prop("string", "Search query")).put("maxResults", prop("integer", "Max results 1..8")), listOf("query"))
        addTool("fetchWebPage", "Fetch readable plain text from an https URL.", JSONObject().put("url", prop("string", "https URL")).put("maxChars", prop("integer", "Max chars")), listOf("url"))
        addTool("listFiles", "List files in Android internal storage (/storage/emulated/0).", JSONObject().put("path", prop("string", "Relative or absolute path")), listOf("path"))
        addTool("readTextFile", "Read a UTF-8 text file from internal storage.", JSONObject().put("path", prop("string", "File path")).put("maxChars", prop("integer", "Max chars")), listOf("path"))
        addTool("writeTextFile", "Write or append UTF-8 text file in internal storage.", JSONObject().put("path", prop("string", "File path")).put("content", prop("string", "Text content")).put("append", prop("boolean", "Append flag")), listOf("path", "content"))
        addTool("createDirectory", "Create directory in internal storage.", JSONObject().put("path", prop("string", "Directory path")), listOf("path"))
        addTool("moveFileOrFolder", "Move or rename a file/folder.", JSONObject().put("sourcePath", prop("string", "Source")).put("destinationPath", prop("string", "Destination")), listOf("sourcePath", "destinationPath"))
        addTool("moveMultiple", "Move multiple files/folders into one directory.", JSONObject().put("sourcePathsCsv", prop("string", "Comma-separated paths")).put("destinationDir", prop("string", "Destination dir")), listOf("sourcePathsCsv", "destinationDir"))
        addTool("copyFileOrFolder", "Copy a file or folder.", JSONObject().put("sourcePath", prop("string", "Source")).put("destinationPath", prop("string", "Destination")), listOf("sourcePath", "destinationPath"))
        addTool("searchFiles", "Search files by name in internal storage.", JSONObject().put("rootPath", prop("string", "Root path")).put("query", prop("string", "Name query")).put("maxResults", prop("integer", "Max results")), listOf("query"))
        addTool("deleteFile", "Delete a file or empty directory.", JSONObject().put("path", prop("string", "File path")), listOf("path"))
        addTool("copyToClipboard", "Copy text to Android clipboard.", JSONObject().put("text", prop("string", "Text to copy")), listOf("text"))
        addTool("readClipboard", "Read text from Android clipboard.", JSONObject(), emptyList())
        addTool("openUrl", "Open https URL in Android browser.", JSONObject().put("url", prop("string", "https URL")), listOf("url"))
        addTool("runTermuxCommand", "Run command in Termux.", JSONObject().put("commandPath", prop("string", "Executable path")).put("argumentsCsv", prop("string", "CSV args")), listOf("commandPath"))
        return arr
    }

    private fun mapToJsonString(map: Map<String, Any>): String {
        return runCatching { JSONObject(map).toString() }.getOrElse { map.toString() }
    }
}
