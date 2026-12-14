package com.guenmaru.monolithagent.llm

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolChoice
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.ai.edge.litertlm.tool
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.tools.MonolithToolRegistry
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-owner manager for LiteRT-LM Engine and Conversation.
 * Supports multimodal vision input (Content.ImageFile), automatic current date/time injection,
 * custom system prompt, and per-tool registration to save context tokens.
 */
class LiteRtLmEngineManager(
    private val appContext: Context,
    private val onToolLog: (String) -> Unit = {}
) {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MonolithLiteRtLm").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var activeBackendName: String = "NONE"
    private var activeVisionEnabled: Boolean = false
    private var activeMaxTokens: Int = 8192
    private var activeSystemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT
    private var activeEnabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds
    private var activeMemoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH
    private var activeCompactedSummary: String = ""
    private val gson = Gson()
    private val cancelRequested = AtomicBoolean(false)
    @Volatile
    private var activeSummaryConv: Conversation? = null
    private val isClosed = AtomicBoolean(false)

    val isReady: Boolean get() = engine != null && conversation != null
    val backendLabel: String get() = activeBackendName
    val supportsVision: Boolean get() = activeVisionEnabled
    val maxTokens: Int get() = activeMaxTokens

    suspend fun initialize(
        modelFile: File,
        preferGpu: Boolean = true,
        maxNumTokens: Int = 8192,
        systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
        enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
        memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH,
        initialHistory: List<ChatMessage> = emptyList(),
        compactedSummary: String = ""
    ): Result<String> = withContext(dispatcher) {
        runCatching {
            closeInternal()
            Engine.setNativeMinLogSeverity(LogSeverity.ERROR)

            val cacheDir = File(appContext.cacheDir, "litertlm_cache").apply { mkdirs() }

            val attempts: List<Triple<Backend, Backend?, String>> = if (preferGpu) {
                listOf(
                    Triple(Backend.GPU(), Backend.GPU(), "GPU"),
                    Triple(Backend.GPU(), Backend.CPU(), "GPU"),
                    Triple(Backend.GPU(), null, "GPU"),
                    Triple(Backend.CPU(), Backend.CPU(), "CPU"),
                    Triple(Backend.CPU(), null, "CPU")
                )
            } else {
                listOf(
                    Triple(Backend.CPU(), Backend.CPU(), "CPU"),
                    Triple(Backend.CPU(), null, "CPU")
                )
            }

            var initializedEngine: Engine? = null
            var chosenLabel = "CPU"
            var visionOk = false
            var lastErr: Throwable? = null

            for ((backend, visionBackend, label) in attempts) {
                val candidate = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = backend,
                        visionBackend = visionBackend,
                        maxNumTokens = maxNumTokens,
                        maxNumImages = if (visionBackend != null) 1 else null,
                        cacheDir = cacheDir.absolutePath
                    )
                )
                try {
                    candidate.initialize()
                    initializedEngine = candidate
                    chosenLabel = label
                    visionOk = visionBackend != null
                    break
                } catch (t: Throwable) {
                    lastErr = t
                    runCatching { candidate.close() }
                }
            }

            val readyEngine = initializedEngine
                ?: throw (lastErr ?: IllegalStateException("LiteRT-LM engine failed to initialize"))

            engine = readyEngine
            activeBackendName = chosenLabel
            activeVisionEnabled = visionOk
            activeMaxTokens = maxNumTokens
            activeSystemPrompt = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            activeEnabledToolIds = enabledToolIds
            activeMemoryFolderPath = memoryFolderPath.trim().ifBlank { AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH }
            activeCompactedSummary = compactedSummary
            conversation = createUnifiedConversation(readyEngine, initialHistory, compactedSummary)
            chosenLabel
        }
    }

    private fun createUnifiedConversation(
        readyEngine: Engine,
        history: List<ChatMessage> = emptyList(),
        compactedSummary: String = ""
    ): Conversation {
        val enabledToolSets = MonolithToolRegistry.buildEnabledTools(
            appContext = appContext,
            enabledToolIds = activeEnabledToolIds,
            onToolLog = onToolLog
        )

        val nowStr = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.JAPAN).format(Date())
        val basePrompt = activeSystemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
        val memPathFull = if (activeMemoryFolderPath.startsWith("/")) activeMemoryFolderPath else "/storage/emulated/0/$activeMemoryFolderPath"
        val runtimeContext = "$basePrompt\n\n現在日時: $nowStr JST（最新情報の検索時はこの年・日付を基準にすること）\n共有メモリフォルダ: $memPathFull（記憶・STATUS.md・進捗の参照や編集はこのフォルダを基準に行うこと）"
        val summaryBlock = if (compactedSummary.isNotBlank()) {
            "\n\n【これまでの会話の圧縮要約】\n${compactedSummary.trim()}"
        } else ""
        val historyBlock = buildHistoryContext(history)
        val recentBlock = if (historyBlock.isNotBlank()) {
            "\n\n【直近の会話履歴】\n$historyBlock"
        } else ""
        val fullSystemPrompt = "$runtimeContext$summaryBlock$recentBlock"

        return readyEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(fullSystemPrompt),
                tools = enabledToolSets.map { tool(it) },
                automaticToolCalling = false,
                thinkingConfig = ThinkingConfig(enableThinking = true)
            )
        )
    }

    private fun buildHistoryContext(history: List<ChatMessage>): String {
        val valid = history.filter { (it.text.isNotBlank() || it.attachmentName != null) && it.role != MessageRole.SYSTEM }
        if (valid.isEmpty()) return ""
        val maxHistoryChars = when {
            activeMaxTokens >= 16384 -> 10000
            activeMaxTokens >= 8192 -> 6000
            else -> 3200
        }
        val recent = valid.takeLast(16)
        val sb = StringBuilder()
        var total = 0
        for (msg in recent) {
            val prefix = if (msg.role == MessageRole.USER) "User: " else "Assistant: "
            val attachNote = if (msg.attachmentName != null) "[添付:${msg.attachmentName}] " else ""
            val snippet = (attachNote + msg.text).replace("\n", " ").take(500)
            val line = "$prefix$snippet\n"
            if (total + line.length > maxHistoryChars) break
            sb.append(line)
            total += line.length
        }
        return sb.toString().trim()
    }

    suspend fun resetConversation(
        history: List<ChatMessage> = emptyList(),
        systemPrompt: String? = null,
        enabledToolIds: Set<String>? = null,
        memoryFolderPath: String? = null,
        compactedSummary: String = ""
    ): Result<Unit> = withContext(dispatcher) {
        runCatching {
            val eng = engine ?: throw IllegalStateException("Engine not initialized")
            if (systemPrompt != null) {
                activeSystemPrompt = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            }
            if (enabledToolIds != null) {
                activeEnabledToolIds = enabledToolIds
            }
            if (memoryFolderPath != null) {
                activeMemoryFolderPath = memoryFolderPath.trim().ifBlank { AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH }
            }
            conversation?.let { conv ->
                runCatching { conv.close() }
            }
            activeCompactedSummary = compactedSummary
            conversation = createUnifiedConversation(eng, history, compactedSummary)
        }
    }


    /**
     * Fast on-device context compaction using a lightweight tool-less non-thinking Conversation.
     */
    suspend fun summarizeForCompaction(
        messagesToCompact: List<ChatMessage>,
        previousSummary: String
    ): Result<String> = withContext(dispatcher) {
        runCatching {
            val eng = engine ?: throw IllegalStateException("Engine not initialized")
            val transcript = buildString {
                if (previousSummary.isNotBlank()) {
                    appendLine("【既存の要約】")
                    appendLine(previousSummary.trim())
                    appendLine()
                }
                appendLine("【新しく圧縮する会話】")
                for (m in messagesToCompact) {
                    if (m.role == MessageRole.SYSTEM) continue
                    val role = if (m.role == MessageRole.USER) "User" else "Assistant"
                    val att = if (m.attachmentName != null) "[添付:${m.attachmentName}] " else ""
                    appendLine("$role: ${att}${m.text.replace("\n", " ").take(600)}")
                }
            }.take(6000)

            val tempConv = eng.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(
                        "あなたは会話コンテキスト圧縮器です。必ず以下の2セクション形式のみで日本語出力してください（前置き・挨拶不要）。\n[FACTS]\n既存の重要事実と今回の会話を統合し、変わらない前提・決定事項・パス・進行中タスクを3〜5行の箇条書き（250文字以内）で最新化する。\n[BLOCK]\n今回新しく圧縮する会話の要点だけを3〜5行の箇条書き（250文字以内）で要約する。"
                    ),
                    tools = emptyList(),
                    automaticToolCalling = false,
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
            )
            val sb = StringBuilder()
            try {
                tempConv.sendMessageAsync(
                    transcript,
                    emptyMap(),
                    null,
                    null,
                    null,
                    null,
                    ThinkingConfig(enableThinking = false),
                    null,
                    ToolChoice.None
                ).collect { msg: Message ->
                    val chunk = extractText(msg)
                    if (chunk.isNotEmpty()) sb.append(chunk)
                }
            } finally {
                runCatching { tempConv.close() }
            }
            sb.toString().trim().ifBlank {
                throw IllegalStateException("要約の生成が空でした")
            }
        }
    }

    private suspend fun summarizeMidLoop(eng: Engine, transcript: String): String? {
        if (cancelRequested.get() || transcript.isBlank()) return null
        val tempConv = eng.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(
                    "あなたはエージェントのタスク実行中コンテキスト圧縮器です。これまでのやり取りとツール実行結果を、タスク継続に必要な事実・判明した内容・ファイルパス・未完了ステップに絞って日本語の箇条書き（350文字以内）で簡潔に要約してください。前置き不要。"
                ),
                tools = emptyList(),
                automaticToolCalling = false,
                thinkingConfig = ThinkingConfig(enableThinking = false)
            )
        )
        activeSummaryConv = tempConv
        val sb = StringBuilder()
        return try {
            tempConv.sendMessageAsync(
                transcript.take(5500),
                emptyMap(),
                null,
                null,
                null,
                null,
                ThinkingConfig(enableThinking = false),
                null,
                ToolChoice.None
            ).collect { msg: Message ->
                val chunk = extractText(msg)
                if (chunk.isNotEmpty()) sb.append(chunk)
            }
            sb.toString().trim().take(1000).ifBlank { null }
        } catch (_: Throwable) {
            null
        } finally {
            if (activeSummaryConv === tempConv) activeSummaryConv = null
            runCatching { tempConv.close() }
        }
    }

    suspend fun streamReply(
        userText: String,
        mode: InteractionMode,
        imageFilePath: String? = null,
        autoCompactEnabled: Boolean = true,
        onStatusChanged: (String) -> Unit = {},
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ): Result<Unit> = withContext(dispatcher) {
        cancelRequested.set(false)
        runCatching {
            val eng = engine ?: throw IllegalStateException("LLM engine is not initialized")
            var activeConv = conversation ?: throw IllegalStateException("LLM is not initialized")

            val prompt = when (mode) {
                InteractionMode.TEXT -> userText
                InteractionMode.VOICE -> "[VOICE_MODE] $userText"
            }

            val thinkingConfig = when (mode) {
                InteractionMode.TEXT -> ThinkingConfig(enableThinking = true)
                InteractionMode.VOICE -> ThinkingConfig(enableThinking = false)
            }

            val toolChoice: ToolChoice = when {
                mode == InteractionMode.VOICE -> ToolChoice.None
                activeEnabledToolIds.isEmpty() -> ToolChoice.None
                else -> ToolChoice.Auto
            }

            val validImagePath = imageFilePath?.takeIf { it.isNotBlank() && activeVisionEnabled && File(it).exists() }
            var nextMessage: Message = if (validImagePath != null) {
                Message.user(
                    Contents.of(
                        listOf(
                            Content.ImageFile(validImagePath),
                            Content.Text(prompt)
                        )
                    )
                )
            } else {
                Message.user(prompt)
            }

            val turnTrace = StringBuilder()
            turnTrace.appendLine("User: ${prompt.replace("\n", " ").take(800)}")

            val threshold = (activeMaxTokens * 0.80f).toInt()
            var midCompactionCount = 0
            var toolParseRetries = 0
            var round = 0

            while (round < 8 && !cancelRequested.get()) {
                round++
                val roundText = StringBuilder()
                val pendingToolCalls = mutableListOf<ToolCall>()

                val roundResult = runCatching {
                    activeConv.sendMessageAsync(
                        nextMessage,
                        emptyMap(),
                        null,
                        null,
                        null,
                        null,
                        thinkingConfig,
                        null,
                        toolChoice
                    )
                        .catch { throw it }
                        .collect { msg: Message ->
                            val thoughtChunk = msg.channels["thought"].orEmpty()
                            if (thoughtChunk.isNotEmpty()) {
                                onThoughtDelta(thoughtChunk)
                            }
                            val textChunk = extractText(msg)
                            if (textChunk.isNotEmpty()) {
                                roundText.append(textChunk)
                                onTextDelta(textChunk)
                            }
                            if (msg.toolCalls.isNotEmpty()) {
                                pendingToolCalls.addAll(msg.toolCalls)
                            }
                        }
                }
                if (roundResult.isFailure) {
                    val err = roundResult.exceptionOrNull()!!
                    val msgStr = err.message.orEmpty()
                    if (toolParseRetries < 1 && !cancelRequested.get() &&
                        (msgStr.contains("parse tool calls", ignoreCase = true) ||
                            msgStr.contains("parse FC tool calls", ignoreCase = true))
                    ) {
                        toolParseRetries++
                        onToolLog("↻ ツール構文エラーを自動リトライ")
                        nextMessage = Message.user("直前のツール呼び出し構文が不正でした。正しいツール名と引数形式で1つずつやり直してください。")
                        continue
                    }
                    throw err
                }

                if (roundText.isNotBlank()) {
                    turnTrace.appendLine("Assistant: ${roundText.toString().replace("\n", " ").take(500)}")
                }

                if (pendingToolCalls.isEmpty() || cancelRequested.get()) break

                // Execute requested tools locally via SDK ToolManager
                val rawResults = mutableListOf<Pair<String, JsonElement>>()
                for (tc in pendingToolCalls) {
                    if (cancelRequested.get()) break
                    onStatusChanged("Tool: ${tc.name}")
                    val argsObj = runCatching {
                        val el = gson.toJsonTree(tc.arguments)
                        if (el != null && el.isJsonObject) el.asJsonObject else JsonObject()
                    }.getOrDefault(JsonObject())

                    val resultEl: JsonElement = runCatching {
                        activeConv.toolManager.execute(tc.name, argsObj)
                    }.getOrElse { err ->
                        gson.toJsonTree(mapOf("status" to "error", "message" to (err.message ?: "tool failed")))
                    }
                    rawResults += tc.name to resultEl
                    turnTrace.appendLine("Tool(${tc.name}): ${resultEl.toString().replace("\n", " ").take(500)}")
                }

                if (cancelRequested.get()) break

                // Check real KV-cache token usage + incoming tool outputs
                val currentKvTokens = runCatching { activeConv.getTokenCount() }.getOrDefault(0)
                val perToolCharCap = ((activeMaxTokens * 0.40f) / rawResults.size.coerceAtLeast(1)).toInt()
                    .coerceIn(1000, 10000)

                var addedTokens = 0
                var trimmedAny = false
                val safeToolPairs = rawResults.map { (name, el) ->
                    val serialized = el.toString()
                    val finalPayload: Any = if (autoCompactEnabled && serialized.length > perToolCharCap) {
                        trimmedAny = true
                        val headLen = (perToolCharCap * 0.70f).toInt()
                        val tailLen = (perToolCharCap * 0.25f).toInt()
                        val clipped = serialized.take(headLen) +
                            "\n...（コンテキスト保護のため中略: 元${serialized.length}文字）...\n" +
                            serialized.takeLast(tailLen)
                        mapOf("result" to clipped)
                    } else {
                        el
                    }
                    addedTokens += ToolCatalog.estimateTextTokens(finalPayload.toString()) + 16
                    name to finalPayload
                }

                if (trimmedAny) {
                    onToolLog("✂ ツール出力トリミング(Local): 長文結果を安全長に調整")
                }

                val projectedTokens = currentKvTokens + addedTokens
                if (autoCompactEnabled && threshold > 0 && projectedTokens >= threshold && midCompactionCount < 2) {
                    onStatusChanged("Compacting...")
                    val midSummary = summarizeMidLoop(eng, turnTrace.toString())
                    if (!midSummary.isNullOrBlank() && !cancelRequested.get()) {
                        val mergedSummary = buildString {
                            if (activeCompactedSummary.isNotBlank()) {
                                appendLine(activeCompactedSummary.trim())
                                appendLine()
                            }
                            appendLine("【タスク実行中の途中圧縮要約】")
                            append(midSummary.trim())
                        }.trim()

                        runCatching { activeConv.close() }
                        val freshConv = createUnifiedConversation(
                            readyEngine = eng,
                            history = emptyList(),
                            compactedSummary = mergedSummary
                        )
                        conversation = freshConv
                        activeConv = freshConv
                        midCompactionCount++

                        val continuationPrompt = buildString {
                            appendLine("以下の依頼を途中圧縮の要約を踏まえて続行してください。")
                            appendLine("【元の依頼】${prompt.take(1000)}")
                            appendLine("【直前のツール実行結果】")
                            for ((name, payload) in safeToolPairs) {
                                appendLine("- $name: ${payload.toString().take(perToolCharCap)}")
                            }
                            appendLine("上記の結果をもとに次のステップまたは最終回答を出力してください。")
                        }
                        val afterKvTokens = runCatching { freshConv.getTokenCount() }.getOrDefault(0)
                        onToolLog("⚡ 途中圧縮(Local): ${currentKvTokens}→${afterKvTokens} tok")
                        onStatusChanged("Generating...")
                        nextMessage = Message.user(continuationPrompt)
                        continue
                    }
                }

                onStatusChanged("Generating...")
                val toolContents = safeToolPairs.map { (name, payload) ->
                    Content.ToolResponse(name, payload)
                }
                nextMessage = Message.tool(Contents.of(toolContents))
            }
        }
    }

    fun cancelActiveGeneration() {
        cancelRequested.set(true)
        runCatching { activeSummaryConv?.cancelProcess() }
        runCatching { conversation?.cancelProcess() }
    }

    suspend fun releaseEngine() = withContext(dispatcher) {
        if (!isClosed.get()) {
            closeInternal()
        }
    }

    suspend fun close() = withContext(dispatcher) {
        if (isClosed.compareAndSet(false, true)) {
            closeInternal()
            executor.shutdown()
        }
    }

    private fun closeInternal() {
        conversation?.let { conv ->
            runCatching { conv.close() }
        }
        conversation = null
        engine?.let { eng ->
            runCatching { eng.close() }
        }
        engine = null
        activeBackendName = "NONE"
        activeVisionEnabled = false
    }

    private fun extractText(message: Message): String {
        val parts = message.contents.contents
        if (parts.isEmpty()) return ""
        val sb = StringBuilder()
        for (part in parts) {
            if (part is Content.Text) {
                sb.append(part.text)
            }
        }
        return sb.toString()
    }
}
