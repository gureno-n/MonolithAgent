package com.guenmaru.monolithagent.llm

import android.content.Context
import android.util.Base64
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.SkillIndexScanner
import com.guenmaru.monolithagent.data.ToolCatalog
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

    private fun JSONObject.optNonNullString(key: String, fallback: String = ""): String {
        return if (isNull(key)) fallback else optString(key, fallback)
    }

    /**
     * Splits inline <think>...</think> blocks out of streamed content chunks
     * so reasoning is routed to the collapsible Thinking drawer instead of the chat bubble.
     */
    private class ThinkStreamSplitter(
        private val disableThinking: Boolean,
        private val onThought: (String) -> Unit,
        private val onText: (String) -> Unit
    ) {
        private var inThink = false
        private var trimLeadingAfterThink = false
        private val buf = StringBuilder()

        fun feed(chunk: String) {
            if (chunk.isEmpty()) return
            buf.append(chunk)
            drain(finalFlush = false)
        }

        fun flush() {
            drain(finalFlush = true)
        }

        private fun drain(finalFlush: Boolean) {
            while (buf.isNotEmpty()) {
                if (inThink) {
                    val closeIdx = buf.indexOf(CLOSE_TAG)
                    if (closeIdx >= 0) {
                        if (closeIdx > 0 && !disableThinking) {
                            onThought(buf.substring(0, closeIdx))
                        }
                        buf.delete(0, closeIdx + CLOSE_TAG.length)
                        inThink = false
                        trimLeadingAfterThink = true
                        continue
                    }
                    if (finalFlush) {
                        if (!disableThinking) onThought(buf.toString())
                        buf.clear()
                        return
                    }
                    val keep = partialSuffixLen(buf, CLOSE_TAG)
                    val emitLen = buf.length - keep
                    if (emitLen > 0) {
                        if (!disableThinking) onThought(buf.substring(0, emitLen))
                        buf.delete(0, emitLen)
                    }
                    return
                } else {
                    if (trimLeadingAfterThink) {
                        var drop = 0
                        while (drop < buf.length && (buf[drop] == '\n' || buf[drop] == '\r' || buf[drop] == ' ')) {
                            drop++
                        }
                        if (drop > 0) buf.delete(0, drop)
                        if (buf.isEmpty()) return
                        trimLeadingAfterThink = false
                    }
                    val openIdx = buf.indexOf(OPEN_TAG)
                    if (openIdx >= 0) {
                        if (openIdx > 0) {
                            onText(buf.substring(0, openIdx))
                        }
                        buf.delete(0, openIdx + OPEN_TAG.length)
                        inThink = true
                        continue
                    }
                    val strayCloseIdx = buf.indexOf(CLOSE_TAG)
                    if (strayCloseIdx >= 0) {
                        if (strayCloseIdx > 0 && !disableThinking) {
                            onThought(buf.substring(0, strayCloseIdx))
                        }
                        buf.delete(0, strayCloseIdx + CLOSE_TAG.length)
                        trimLeadingAfterThink = true
                        continue
                    }
                    if (finalFlush) {
                        onText(buf.toString())
                        buf.clear()
                        return
                    }
                    val keep = maxOf(partialSuffixLen(buf, OPEN_TAG), partialSuffixLen(buf, CLOSE_TAG))
                    val emitLen = buf.length - keep
                    if (emitLen > 0) {
                        onText(buf.substring(0, emitLen))
                        buf.delete(0, emitLen)
                    }
                    return
                }
            }
        }

        private fun partialSuffixLen(sb: StringBuilder, tag: String): Int {
            val maxCheck = minOf(sb.length, tag.length - 1)
            for (len in maxCheck downTo 1) {
                var match = true
                val start = sb.length - len
                for (i in 0 until len) {
                    if (sb[start + i] != tag[i]) {
                        match = false
                        break
                    }
                }
                if (match) return len
            }
            return 0
        }

        companion object {
            private const val OPEN_TAG = "<think>"
            private const val CLOSE_TAG = "</think>"
        }
    }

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
                val name = arr.optJSONObject(i)?.optNonNullString("name").orEmpty().trim()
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
            val arr = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optNonNullString("id").ifBlank { obj.optNonNullString("name") }.trim()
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
        skillsFolderPath: String = AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH,
        compactedSummary: String,
        history: List<ChatMessage>,
        userText: String,
        mode: InteractionMode,
        maxContextTokens: Int,
        enabledToolIds: Set<String>,
        imageFilePath: String? = null,
        autoCompactEnabled: Boolean = true,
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
            val rawSystem = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            val cleanedSystem = if (mode != InteractionMode.VOICE) {
                rawSystem.lines().filterNot { it.contains("[VOICE_MODE]") }.joinToString("\n")
            } else {
                rawSystem
            }
            val fullSystem = buildString {
                append(cleanedSystem)
                append("\n\n現在日時: $nowStr JST（最新情報の検索時はこの年・日付を基準にすること）")
                append("\n共有メモリフォルダ: $memFull（記憶・STATUS.md・進捗の参照や編集はこのフォルダを基準に行うこと）")
                if (mode != InteractionMode.VOICE) {
                    val skillsBlock = SkillIndexScanner.buildPromptSection(skillsFolderPath, memoryFolderPath)
                    if (skillsBlock.isNotEmpty()) append(skillsBlock)
                }
                if (compactedSummary.isNotBlank()) {
                    append("\n\n【これまでの会話の圧縮要約】\n")
                    append(compactedSummary.trim())
                }
            }

            val disableThinking = mode == InteractionMode.VOICE
            val promptText = if (disableThinking) "[VOICE_MODE] $userText" else userText
            val useTools = !disableThinking && enabledToolIds.isNotEmpty()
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
                    maxContextTokens = maxContextTokens,
                    autoCompactEnabled = autoCompactEnabled,
                    disableThinking = disableThinking,
                    toolsJson = toolsJson,
                    enabledToolIds = if (useTools) enabledToolIds else emptySet(),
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
                    autoCompactEnabled = autoCompactEnabled,
                    disableThinking = disableThinking,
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
        autoCompactEnabled: Boolean,
        disableThinking: Boolean,
        toolsJson: JSONArray?,
        toolCore: MonolithToolCore,
        onStatusChanged: (String) -> Unit,
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ) {
        var messages = JSONArray()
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
        var retriedNoThink = false
        var midCompactionCount = 0
        var round = 0
        while (round < 8 && !cancelRequested.get()) {
            round++
            var lastPromptTokens = 0
            val payload = JSONObject()
                .put("model", activeModel)
                .put("messages", messages)
                .put("stream", true)
                .put("options", JSONObject().put("num_ctx", maxContextTokens))
            if (disableThinking && !retriedNoThink) {
                payload.put("think", false)
            }
            if (allowTools && toolsJson != null && toolsJson.length() > 0) {
                payload.put("tools", toolsJson)
            }

            onStatusChanged(if (round == 1) "Connecting..." else "Generating...")
            val conn = openConn(endpoint, "POST", apiKey, connectMs = 10000, readMs = 120000)
            activeConn.set(conn)
            val assistantText = StringBuilder()
            val thinkSplitter = ThinkStreamSplitter(
                disableThinking = disableThinking,
                onThought = onThoughtDelta,
                onText = { clean ->
                    assistantText.append(clean)
                    onTextDelta(clean)
                }
            )
            val pendingToolCalls = mutableListOf<Pair<String, JSONObject>>()
            var retrySameRound = false

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                onStatusChanged(if (round == 1) "Loading..." else "Generating...")
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errBody = runCatching {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }
                    }.getOrNull().orEmpty()

                    // Auto-fallback 0: model/server does not support think parameter -> retry without it
                    if (code == 400 && disableThinking && !retriedNoThink &&
                        errBody.contains("think", ignoreCase = true)
                    ) {
                        retriedNoThink = true
                        retrySameRound = true
                        round--
                    } else if (code == 400 && allowTools && !retriedNoTools &&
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
                            val promptEval = obj?.optInt("prompt_eval_count", 0) ?: 0
                            if (promptEval > 0) lastPromptTokens = promptEval
                            val msg = obj?.optJSONObject("message")
                            if (msg != null) {
                                val think = msg.optNonNullString("thinking", "")
                                if (!disableThinking && think.isNotEmpty()) onThoughtDelta(think)

                                val content = msg.optNonNullString("content", "")
                                if (content.isNotEmpty()) {
                                    thinkSplitter.feed(content)
                                }

                                val tcs = msg.optJSONArray("tool_calls")
                                if (tcs != null) {
                                    for (i in 0 until tcs.length()) {
                                        val fn = tcs.optJSONObject(i)?.optJSONObject("function") ?: continue
                                        val name = fn.optNonNullString("name", "")
                                        val argsObj = fn.optJSONObject("arguments") ?: run {
                                            val rawArgs = fn.optNonNullString("arguments", "{}")
                                            runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())
                                        }
                                        if (name.isNotBlank()) pendingToolCalls += name to argsObj
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                    thinkSplitter.flush()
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
            var addedTokens = ToolCatalog.estimateTextTokens(assistantText.toString()) +
                ToolCatalog.estimateTextTokens(toolCallsArr.toString()) + 12
            for ((name, args) in pendingToolCalls) {
                onStatusChanged("Tool: $name")
                val resMap = executeLocalTool(toolCore, name, args)
                val resJson = mapToJsonString(resMap)
                addedTokens += ToolCatalog.estimateTextTokens(resJson) + 12
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("name", name)
                        .put("content", resJson)
                )
            }
            val (nextMsgs, nextMidCount) = maybeCompactMidLoop(
                messages = messages,
                toolsJson = if (allowTools) toolsJson else null,
                maxContextTokens = maxContextTokens,
                autoCompactEnabled = autoCompactEnabled,
                lastRoundToolCount = pendingToolCalls.size,
                lastPromptTokens = lastPromptTokens,
                addedTokensSinceLastCall = addedTokens,
                midCompactionCount = midCompactionCount,
                isOpenAi = false,
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = activeModel,
                baseSystemPrompt = systemPrompt,
                onStatusChanged = onStatusChanged
            )
            messages = nextMsgs
            midCompactionCount = nextMidCount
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
        maxContextTokens: Int,
        autoCompactEnabled: Boolean,
        disableThinking: Boolean,
        toolsJson: JSONArray?,
        enabledToolIds: Set<String>,
        toolCore: MonolithToolCore,
        onStatusChanged: (String) -> Unit,
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ) {
        onStatusChanged("Connecting...")
        var messages = JSONArray()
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
        var retriedNoThink = false
        var midCompactionCount = 0
        var round = 0
        while (round < 8 && !cancelRequested.get()) {
            round++
            var lastPromptTokens = 0
            val payload = JSONObject()
                .put("model", modelName)
                .put("messages", messages)
                .put("stream", true)
            if (disableThinking && !retriedNoThink) {
                payload.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
            }
            if (toolsJson != null && toolsJson.length() > 0) {
                payload.put("tools", toolsJson)
            }

            val conn = openConn(endpoint, "POST", apiKey, connectMs = 10000, readMs = 120000)
            activeConn.set(conn)
            val assistantText = StringBuilder()
            val thinkSplitter = ThinkStreamSplitter(
                disableThinking = disableThinking,
                onThought = onThoughtDelta,
                onText = { clean ->
                    assistantText.append(clean)
                    onTextDelta(clean)
                }
            )
            val callBuilders = linkedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>() // id, name, args

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errBody = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
                    if (code == 400 && disableThinking && !retriedNoThink) {
                        retriedNoThink = true
                        round--
                        continue
                    }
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
                            val usagePrompt = obj?.optJSONObject("usage")?.optInt("prompt_tokens", 0) ?: 0
                            if (usagePrompt > 0) lastPromptTokens = usagePrompt
                            val delta = obj?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                            if (delta != null) {
                                val reasoning = delta.optNonNullString("reasoning_content", "")
                                    .ifEmpty { delta.optNonNullString("reasoning", "") }
                                if (!disableThinking && reasoning.isNotEmpty()) onThoughtDelta(reasoning)

                                val content = delta.optNonNullString("content", "")
                                if (content.isNotEmpty()) {
                                    thinkSplitter.feed(content)
                                }

                                val tcs = delta.optJSONArray("tool_calls")
                                if (tcs != null) {
                                    for (i in 0 until tcs.length()) {
                                        val tc = tcs.optJSONObject(i) ?: continue
                                        val idx = tc.optInt("index", i)
                                        val entry = callBuilders.getOrPut(idx) {
                                            Triple(StringBuilder(), StringBuilder(), StringBuilder())
                                        }
                                        val id = tc.optNonNullString("id", "")
                                        if (id.isNotEmpty() && entry.first.toString() != id) entry.first.append(id)
                                        val fn = tc.optJSONObject("function")
                                        if (fn != null) {
                                            val name = fn.optNonNullString("name", "")
                                            if (name.isNotEmpty() && entry.second.toString() != name) entry.second.append(name)
                                            val args = fn.optNonNullString("arguments", "")
                                            if (args.isNotEmpty()) entry.third.append(args)
                                        }
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                    thinkSplitter.flush()
                }
            } finally {
                activeConn.compareAndSet(conn, null)
                conn.disconnect()
            }

            if (cancelRequested.get()) break
            val fallbackCalls = if (callBuilders.isEmpty() && enabledToolIds.isNotEmpty()) {
                extractInlineToolCalls(assistantText.toString(), enabledToolIds)
            } else {
                emptyList()
            }
            if (callBuilders.isEmpty() && fallbackCalls.isEmpty()) break

            val tcArr = JSONArray()
            val executed = mutableListOf<Triple<String, String, JSONObject>>()
            if (callBuilders.isNotEmpty()) {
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
            } else {
                fallbackCalls.forEachIndexed { idx, (name, argsObj) ->
                    val id = "call_fb_${round}_$idx"
                    val argsRaw = argsObj.toString()
                    tcArr.put(
                        JSONObject()
                            .put("id", id)
                            .put("type", "function")
                            .put("function", JSONObject().put("name", name).put("arguments", argsRaw))
                    )
                    executed += Triple(id, name, argsObj)
                }
                if (assistantText.isNotEmpty()) {
                    onTextDelta("\n\n")
                }
            }
            val usedFallback = callBuilders.isEmpty() && fallbackCalls.isNotEmpty()
            var addedTokens = ToolCatalog.estimateTextTokens(assistantText.toString()) + 12
            if (usedFallback) {
                // Models/servers that emit inline tool calls (e.g. MiniCPM5 on MobiInfer) often
                // do not handle OpenAI role="tool" templates properly and emit immediate EOS.
                // Feed tool outputs back as a plain user turn so every chat template answers cleanly.
                messages.put(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", assistantText.toString())
                )
                val sb = StringBuilder("【ツール実行結果】\n")
                for ((_, name, argsObj) in executed) {
                    onStatusChanged("Tool: $name")
                    val resMap = executeLocalTool(toolCore, name, argsObj)
                    val resJson = mapToJsonString(resMap)
                    sb.append("[$name]\n").append(resJson).append("\n\n")
                }
                sb.append("上記の結果をもとに、ユーザーの依頼へ分かりやすく回答してください。追加のツール実行が不要ならそのまま最終回答を書いてください。")
                val userToolMsg = sb.toString()
                addedTokens += ToolCatalog.estimateTextTokens(userToolMsg) + 12
                messages.put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", userToolMsg)
                )
            } else {
                messages.put(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", assistantText.toString())
                        .put("tool_calls", tcArr)
                )
                addedTokens += ToolCatalog.estimateTextTokens(tcArr.toString())
                for ((id, name, argsObj) in executed) {
                    onStatusChanged("Tool: $name")
                    val resMap = executeLocalTool(toolCore, name, argsObj)
                    val resJson = mapToJsonString(resMap)
                    addedTokens += ToolCatalog.estimateTextTokens(resJson) + 12
                    messages.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", id)
                            .put("name", name)
                            .put("content", resJson)
                    )
                }
            }
            val (nextMsgs, nextMidCount) = maybeCompactMidLoop(
                messages = messages,
                toolsJson = toolsJson,
                maxContextTokens = maxContextTokens,
                autoCompactEnabled = autoCompactEnabled,
                lastRoundToolCount = executed.size,
                lastPromptTokens = lastPromptTokens,
                addedTokensSinceLastCall = addedTokens,
                midCompactionCount = midCompactionCount,
                isOpenAi = true,
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = modelName,
                baseSystemPrompt = systemPrompt,
                onStatusChanged = onStatusChanged
            )
            messages = nextMsgs
            midCompactionCount = nextMidCount
        }
    }

    private fun estimateMessagesTokens(messages: JSONArray, toolsJson: JSONArray?): Int {
        var total = 0
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            total += 12
            val contentObj = m.opt("content")
            when (contentObj) {
                is String -> total += ToolCatalog.estimateTextTokens(contentObj)
                is JSONArray -> {
                    for (j in 0 until contentObj.length()) {
                        val part = contentObj.optJSONObject(j) ?: continue
                        val type = part.optNonNullString("type", "")
                        if (type == "image_url") {
                            total += 256
                        } else {
                            total += ToolCatalog.estimateTextTokens(part.optNonNullString("text", ""))
                        }
                    }
                }
            }
            val imgs = m.optJSONArray("images")
            if (imgs != null) total += 256 * imgs.length()
            val tcs = m.optJSONArray("tool_calls")
            if (tcs != null) total += ToolCatalog.estimateTextTokens(tcs.toString())
        }
        if (toolsJson != null && toolsJson.length() > 0) {
            total += ToolCatalog.estimateTextTokens(toolsJson.toString())
        }
        return total
    }

    private fun maybeCompactMidLoop(
        messages: JSONArray,
        toolsJson: JSONArray?,
        maxContextTokens: Int,
        autoCompactEnabled: Boolean,
        lastRoundToolCount: Int,
        lastPromptTokens: Int,
        addedTokensSinceLastCall: Int,
        midCompactionCount: Int,
        isOpenAi: Boolean,
        baseUrl: String,
        apiKey: String,
        modelName: String,
        baseSystemPrompt: String,
        onStatusChanged: (String) -> Unit
    ): Pair<JSONArray, Int> {
        if (!autoCompactEnabled || maxContextTokens <= 0 || cancelRequested.get()) {
            return messages to midCompactionCount
        }
        val threshold = (maxContextTokens * 0.80f).toInt()
        val estNow = estimateMessagesTokens(messages, toolsJson)
        val effectiveNow = if (lastPromptTokens > 0) {
            maxOf(estNow, lastPromptTokens + addedTokensSinceLastCall)
        } else {
            estNow
        }
        if (effectiveNow < threshold) {
            return messages to midCompactionCount
        }

        // Stage 1: Prune older tool outputs while protecting the latest round's tool outputs
        val protectFrom = (messages.length() - lastRoundToolCount).coerceAtLeast(1)
        var prunedCount = 0
        for (i in 1 until protectFrom) {
            val m = messages.optJSONObject(i) ?: continue
            if (m.optNonNullString("role") == "tool") {
                val content = m.optNonNullString("content", "")
                if (content.length > 240) {
                    val tName = m.optNonNullString("name", "tool").ifBlank { "tool" }
                    m.put("content", "[省略済: ${tName}の結果（元${content.length}文字）]")
                    prunedCount++
                }
            }
        }
        if (prunedCount > 0) {
            onToolLog("✂ ツール出力刈り込み: 過去${prunedCount}件を省略")
            val afterPrune = estimateMessagesTokens(messages, toolsJson)
            if (afterPrune < threshold) {
                return messages to midCompactionCount
            }
        }

        // Stage 2: Mid-loop compaction — summarize older turns/tool traces and rebuild messages
        var working = messages
        var nextMidCount = midCompactionCount
        val tailStart = (messages.length() - lastRoundToolCount - 1).coerceAtLeast(1)

        if (nextMidCount < 2 && tailStart > 1) {
            onStatusChanged("Compacting...")
            val transcript = buildString {
                for (i in 1 until tailStart) {
                    val m = messages.optJSONObject(i) ?: continue
                    val role = m.optNonNullString("role", "")
                    val content = when (val c = m.opt("content")) {
                        is String -> c
                        is JSONArray -> (0 until c.length()).mapNotNull { idx ->
                            c.optJSONObject(idx)?.optNonNullString("text", "")?.takeIf { it.isNotBlank() }
                        }.joinToString(" ")
                        else -> ""
                    }.replace("\n", " ").take(700)
                    if (content.isNotBlank()) {
                        val label = when (role) {
                            "user" -> "User"
                            "assistant" -> "Assistant"
                            "tool" -> "Tool(${m.optNonNullString("name", "tool")})"
                            else -> role
                        }
                        appendLine("$label: $content")
                    }
                }
            }.take(7000)

            val summary = if (transcript.isNotBlank()) {
                requestMidLoopSummary(
                    isOpenAi = isOpenAi,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    modelName = modelName,
                    maxContextTokens = maxContextTokens,
                    transcript = transcript
                )
            } else {
                null
            }

            if (!summary.isNullOrBlank()) {
                val rebuilt = JSONArray()
                val updatedSystem = buildString {
                    append(baseSystemPrompt.trim())
                    append("\n\n【タスク実行中の途中圧縮要約】\n")
                    append(summary.trim())
                }
                rebuilt.put(JSONObject().put("role", "system").put("content", updatedSystem))

                // Preserve the latest user request so the agent stays anchored to the goal
                var lastUserMsg: JSONObject? = null
                for (i in (tailStart - 1) downTo 1) {
                    val m = messages.optJSONObject(i) ?: continue
                    if (m.optNonNullString("role") == "user") {
                        lastUserMsg = JSONObject(m.toString())
                        break
                    }
                }
                if (lastUserMsg != null) {
                    val uc = lastUserMsg.opt("content")
                    if (uc is String && uc.length > 1600) {
                        lastUserMsg.put("content", uc.take(1400) + "\n...（途中圧縮により依頼文の末尾を省略）")
                    }
                    rebuilt.put(lastUserMsg)
                }

                // Append the current round's assistant tool_calls + latest tool outputs
                for (i in tailStart until messages.length()) {
                    val m = messages.optJSONObject(i) ?: continue
                    rebuilt.put(JSONObject(m.toString()))
                }
                working = rebuilt
                nextMidCount++
            }
        }

        // Safety valve: if the latest tool outputs alone still exceed 80%, trim oversized latest tool payloads
        if (estimateMessagesTokens(working, toolsJson) >= threshold) {
            val latestStart = (working.length() - lastRoundToolCount).coerceAtLeast(1)
            val perToolCharCap = ((maxContextTokens * 0.45f) / lastRoundToolCount.coerceAtLeast(1)).toInt()
                .coerceIn(1200, 12000)
            for (i in latestStart until working.length()) {
                val m = working.optJSONObject(i) ?: continue
                if (m.optNonNullString("role") == "tool") {
                    val content = m.optNonNullString("content", "")
                    if (content.length > perToolCharCap) {
                        val headLen = (perToolCharCap * 0.70f).toInt()
                        val tailLen = (perToolCharCap * 0.25f).toInt()
                        val trimmed = content.take(headLen) +
                            "\n...（コンテキスト保護のため中略: 元${content.length}文字）...\n" +
                            content.takeLast(tailLen)
                        m.put("content", trimmed)
                    }
                }
            }
        }

        val afterTok = estimateMessagesTokens(working, toolsJson)
        onToolLog("⚡ 途中圧縮: ${effectiveNow}→${afterTok} tok")
        return working to nextMidCount
    }

    private fun requestMidLoopSummary(
        isOpenAi: Boolean,
        baseUrl: String,
        apiKey: String,
        modelName: String,
        maxContextTokens: Int,
        transcript: String
    ): String? {
        if (cancelRequested.get()) return null
        return runCatching {
            val sysPrompt = "あなたはエージェントのタスク実行中コンテキスト圧縮器です。これまでの会話とツール実行結果を、タスク継続に必要な事実・判明した内容・ファイルパス・未完了ステップに絞って日本語の箇条書き（400文字以内）で簡潔に要約してください。前置き不要。"
            val msgArr = JSONArray()
                .put(JSONObject().put("role", "system").put("content", sysPrompt))
                .put(JSONObject().put("role", "user").put("content", transcript))

            val endpoint = if (isOpenAi) {
                if (baseUrl.endsWith("/v1")) "$baseUrl/chat/completions" else "$baseUrl/v1/chat/completions"
            } else {
                "$baseUrl/api/chat"
            }
            val payload = JSONObject()
                .put("model", modelName)
                .put("messages", msgArr)
                .put("stream", false)
            if (!isOpenAi) {
                payload.put("options", JSONObject().put("num_ctx", minOf(maxContextTokens, 8192)))
            }

            val conn = openConn(endpoint, "POST", apiKey, connectMs = 8000, readMs = 45000)
            activeConn.set(conn)
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                if (code !in 200..299) return@runCatching null
                val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                val root = JSONObject(body)
                val text = if (isOpenAi) {
                    root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optNonNullString("content", "")
                } else {
                    root.optJSONObject("message")?.optNonNullString("content", "")
                }
                text?.trim()?.take(1200)?.ifBlank { null }
            } finally {
                activeConn.compareAndSet(conn, null)
                conn.disconnect()
            }
        }.getOrNull()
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
            autoCompactEnabled = false,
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

    private fun coerceJsonScalar(raw: String): Any {
        var v = raw.trim()
        if (v.startsWith("<![CDATA[")) {
            v = v.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        }
        if (v.equals("true", ignoreCase = true)) return true
        if (v.equals("false", ignoreCase = true)) return false
        v.toLongOrNull()?.let { num ->
            return if (num in Int.MIN_VALUE..Int.MAX_VALUE) num.toInt() else num
        }
        return v
    }

    /**
     * Fallback parser for models/servers (e.g., MiniCPM5 on MobiInfer) that emit inline
     * tool calls in content instead of structured OpenAI delta.tool_calls.
     * Supports:
     * 1) <tool_call>{"name":"...","arguments":{...}}</tool_call>
     * 2) <function=NAME><parameter=KEY>VAL</parameter></function>
     * 3) MiniCPM5 / stripped-token XML: (?:<invoke )?name="TOOL"> (?:<parameter )?name="K">V ...
     */
    private fun extractInlineToolCalls(text: String, allowedTools: Set<String>): List<Pair<String, JSONObject>> {
        if (text.isBlank() || allowedTools.isEmpty()) return emptyList()
        val results = mutableListOf<Pair<String, JSONObject>>()

        // Format 1: <tool_call>{...}</tool_call>
        val jsonTagRegex = Regex("<tool_call>\\s*(\\{[\\s\\S]*?\\})\\s*</tool_call>")
        for (m in jsonTagRegex.findAll(text)) {
            val obj = runCatching { JSONObject(m.groupValues[1]) }.getOrNull() ?: continue
            val name = obj.optNonNullString("name", "").trim()
            if (name !in allowedTools) continue
            val argsObj = obj.optJSONObject("arguments") ?: run {
                val raw = obj.optNonNullString("arguments", "{}")
                runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
            }
            results += name to argsObj
        }
        if (results.isNotEmpty()) return results

        // Format 2: <function=NAME><parameter=KEY>VAL</parameter></function>
        val fnXmlRegex = Regex("<function=([A-Za-z0-9_]+)>([\\s\\S]*?)</function>")
        val paramEqRegex = Regex("<parameter=([A-Za-z0-9_]+)>([\\s\\S]*?)</parameter>")
        for (m in fnXmlRegex.findAll(text)) {
            val name = m.groupValues[1].trim()
            if (name !in allowedTools) continue
            val body = m.groupValues[2]
            val argsObj = JSONObject()
            for (pm in paramEqRegex.findAll(body)) {
                argsObj.put(pm.groupValues[1].trim(), coerceJsonScalar(pm.groupValues[2]))
            }
            results += name to argsObj
        }
        if (results.isNotEmpty()) return results

        // Format 3: MiniCPM5 / stripped-token XML: name="webSearch"> name="maxResults">8 name="query">...
        val nameAttrRegex = Regex("(?:<(?:invoke|parameter)\\s+)?name=\"([A-Za-z0-9_]+)\"\\s*>")
        val allMatches = nameAttrRegex.findAll(text).toList()
        val toolMatches = allMatches.filter { it.groupValues[1] in allowedTools }
        if (toolMatches.isEmpty()) return emptyList()

        for (tIdx in toolMatches.indices) {
            val tm = toolMatches[tIdx]
            val toolName = tm.groupValues[1]
            val sliceStart = tm.range.last + 1
            val nextToolStart = if (tIdx + 1 < toolMatches.size) toolMatches[tIdx + 1].range.first else text.length
            var sliceEnd = nextToolStart
            val invokeClose = text.indexOf("</invoke>", sliceStart)
            if (invokeClose in sliceStart until sliceEnd) sliceEnd = invokeClose
            val tcClose = text.indexOf("</tool_call>", sliceStart)
            if (tcClose in sliceStart until sliceEnd) sliceEnd = tcClose

            val slice = text.substring(sliceStart, sliceEnd)
            val paramMatches = nameAttrRegex.findAll(slice).toList()
            val argsObj = JSONObject()
            for (pIdx in paramMatches.indices) {
                val pm = paramMatches[pIdx]
                val key = pm.groupValues[1]
                val valStart = pm.range.last + 1
                var valEnd = if (pIdx + 1 < paramMatches.size) paramMatches[pIdx + 1].range.first else slice.length
                val pClose = slice.indexOf("</parameter>", valStart)
                if (pClose in valStart until valEnd) valEnd = pClose
                val rawVal = slice.substring(valStart, valEnd).trim()
                if (rawVal.isNotEmpty()) {
                    argsObj.put(key, coerceJsonScalar(rawVal))
                }
            }
            results += toolName to argsObj
        }
        return results
    }

    private fun executeLocalTool(core: MonolithToolCore, name: String, args: JSONObject): Map<String, Any> {
        return when (name) {
            "webSearch" -> core.webSearch(args.optNonNullString("query"), args.optInt("maxResults", 5))
            "fetchWebPage" -> core.fetchWebPage(args.optNonNullString("url"), args.optInt("maxChars", 4000))
            "listFiles" -> core.listFiles(args.optNonNullString("path"))
            "createDirectory" -> core.createDirectory(args.optNonNullString("path"))
            "moveFileOrFolder" -> core.moveFileOrFolder(args.optNonNullString("sourcePath"), args.optNonNullString("destinationPath"))
            "moveMultiple" -> core.moveMultiple(args.optNonNullString("sourcePathsCsv"), args.optNonNullString("destinationDir"))
            "copyFileOrFolder" -> core.copyFileOrFolder(args.optNonNullString("sourcePath"), args.optNonNullString("destinationPath"))
            "readTextFile" -> core.readTextFile(args.optNonNullString("path"), args.optInt("maxChars", 8000))
            "writeTextFile" -> core.writeTextFile(args.optNonNullString("path"), args.optNonNullString("content"), args.optBoolean("append", false))
            "searchFiles" -> core.searchFiles(args.optNonNullString("rootPath").ifBlank { args.optNonNullString("directory") }, args.optNonNullString("query"))
            "deleteFile" -> core.deleteFile(args.optNonNullString("path"))
            "copyToClipboard" -> core.copyToClipboard(args.optNonNullString("text"))
            "readClipboard" -> core.readClipboard()
            "openUrl" -> core.openUrl(args.optNonNullString("url"))
            "runShell" -> core.runShell(args.optNonNullString("command"))
            "runTermuxCommand" -> core.runTermuxCommand(args.optNonNullString("commandPath"), args.optNonNullString("argumentsCsv"))
            "searchMemory" -> core.searchMemory(args.optNonNullString("query"), args.optInt("topK", args.optInt("top_k", 4)))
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
        addTool("runShell", "Run shell command (/system/bin/sh) in /storage/emulated/0.", JSONObject().put("command", prop("string", "Shell command")), listOf("command"))
        addTool("runTermuxCommand", "Run command in Termux.", JSONObject().put("commandPath", prop("string", "Executable path")).put("argumentsCsv", prop("string", "CSV args")), listOf("commandPath"))
        addTool("searchMemory", "Semantic search across user's saved local memory and archived logs (RAG). Call ONLY when personal notes, past conversations, projects, or saved preferences are needed.", JSONObject().put("query", prop("string", "Concise semantic search query")).put("topK", prop("integer", "Max chunks 1..6")), listOf("query"))
        return arr
    }

    private fun mapToJsonString(map: Map<String, Any>): String {
        return runCatching { JSONObject(map).toString() }.getOrElse { map.toString() }
    }
}
