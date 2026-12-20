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
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolChoice
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.ai.edge.litertlm.tool
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.SkillIndexScanner
import com.guenmaru.monolithagent.data.ToolCatalog
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.tools.MonolithToolRegistry
import android.os.Process
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    @Volatile
    private var activeThinkingEnabled: Boolean = true
    private var activeHistorySnapshot: List<ChatMessage> = emptyList()
    private var activeSystemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT
    private var activeEnabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds
    private var activeMemoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH
    private var activeSkillsFolderPath: String = AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH
    private var activeCompactedSummary: String = ""
    private val gson = Gson()
    private val cancelRequested = AtomicBoolean(false)
    @Volatile
    private var activeSummaryConv: Conversation? = null
    private val isClosed = AtomicBoolean(false)
    private val holdsGlobalEngineSlot = AtomicBoolean(false)

    @Volatile
    var resourceLimitActive: Boolean = false

    @Volatile
    var loadedSessionId: String? = null

    val isReady: Boolean get() = engine != null && conversation != null
    val backendLabel: String get() = activeBackendName
    val supportsVision: Boolean get() = activeVisionEnabled
    val maxTokens: Int get() = activeMaxTokens

    suspend fun initialize(
        modelFile: File,
        preferGpu: Boolean = true,
        enableVision: Boolean = false,
        maxNumTokens: Int = 8192,
        systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
        enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
        memoryFolderPath: String = AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH,
        skillsFolderPath: String = AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH,
        initialHistory: List<ChatMessage> = emptyList(),
        compactedSummary: String = ""
    ): Result<String> = withContext(dispatcher) {
        runCatching {
            closeInternal()
            if (holdsGlobalEngineSlot.compareAndSet(false, true)) {
                activeEngineCount.incrementAndGet()
            }
            Engine.setNativeMinLogSeverity(LogSeverity.ERROR)

            val cacheDir = File(appContext.cacheDir, "litertlm_cache").apply { mkdirs() }

            val attempts: List<Triple<Backend, Backend?, String>> = when {
                preferGpu && enableVision -> listOf(
                    Triple(Backend.GPU(), Backend.GPU(), "GPU"),
                    Triple(Backend.GPU(), Backend.CPU(), "GPU"),
                    Triple(Backend.GPU(), null, "GPU"),
                    Triple(Backend.CPU(), Backend.CPU(), "CPU"),
                    Triple(Backend.CPU(), null, "CPU")
                )
                preferGpu && !enableVision -> listOf(
                    Triple(Backend.GPU(), null, "GPU"),
                    Triple(Backend.CPU(), null, "CPU")
                )
                !preferGpu && enableVision -> listOf(
                    Triple(Backend.CPU(), Backend.CPU(), "CPU"),
                    Triple(Backend.CPU(), null, "CPU")
                )
                else -> listOf(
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

            val readyEngine = initializedEngine ?: run {
                if (holdsGlobalEngineSlot.compareAndSet(true, false)) {
                    activeEngineCount.decrementAndGet()
                }
                throw (lastErr ?: IllegalStateException("LiteRT-LM engine failed to initialize"))
            }

            engine = readyEngine
            activeManagerRef = this@LiteRtLmEngineManager
            activeBackendName = chosenLabel
            activeVisionEnabled = visionOk
            activeMaxTokens = maxNumTokens
            activeSystemPrompt = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            activeEnabledToolIds = enabledToolIds
            activeMemoryFolderPath = memoryFolderPath.trim().ifBlank { AppSettingsRepository.DEFAULT_MEMORY_FOLDER_PATH }
            activeSkillsFolderPath = skillsFolderPath.trim().ifBlank { AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH }
            activeCompactedSummary = compactedSummary
            conversation = createUnifiedConversation(readyEngine, initialHistory, compactedSummary)
            chosenLabel
        }
    }

    private fun createUnifiedConversation(
        readyEngine: Engine,
        history: List<ChatMessage> = emptyList(),
        compactedSummary: String = "",
        enableThinking: Boolean = true
    ): Conversation {
        activeThinkingEnabled = enableThinking
        activeHistorySnapshot = history
        val enabledToolSets = MonolithToolRegistry.buildEnabledTools(
            appContext = appContext,
            enabledToolIds = activeEnabledToolIds,
            onToolLog = onToolLog
        )

        val nowStr = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.JAPAN).format(Date())
        val rawBasePrompt = activeSystemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
        val basePrompt = if (enableThinking) stripVoiceModeLines(rawBasePrompt) else rawBasePrompt
        val memPathFull = if (activeMemoryFolderPath.startsWith("/")) activeMemoryFolderPath else "/storage/emulated/0/$activeMemoryFolderPath"
        val qualityDirectives = if (enableThinking) """
            【ローカル推論・精度優先ルール】
            - 最新情報・端末ファイル・数値集計が必要な依頼は推測せず、必ず先にツールで事実を確認すること。
            - 複雑な依頼は Thinking 内で「手順→根拠確認→結論」を整理してから、簡潔かつ正確な日本語で答えること。
            - ツールが空結果やエラーを返したら、パス・表記ゆれ・権限・検索語を見直して別手法で再確認すること。
            - /storage/emulated/0 を find 等で探索する際は 2>/dev/null を付けるか Android/data・Android/obb を除外し、長文出力は wc -l や head で絞ること。
        """.trimIndent() else """
            【リアルタイム音声会話モード】
            - 思考出力は行わず、自然な日本語の口語で1〜3文以内に即答すること。
        """.trimIndent()
        val skillsBlock = if (enableThinking) SkillIndexScanner.buildPromptSection(activeSkillsFolderPath, activeMemoryFolderPath) else ""
        val runtimeContext = "$basePrompt\n\n$qualityDirectives\n\n現在日時: $nowStr JST（最新情報の検索時はこの年・日付を基準にすること）\n共有メモリフォルダ: $memPathFull（記憶・STATUS.md・進捗の参照や編集はこのフォルダを基準に行うこと）$skillsBlock"
        val summaryBlock = if (compactedSummary.isNotBlank()) {
            "\n\n【これまでの会話の圧縮要約】\n${compactedSummary.trim()}"
        } else ""
        val fullSystemPrompt = "$runtimeContext$summaryBlock"
        val initialMessages = buildInitialMessages(history)

        return readyEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(fullSystemPrompt),
                initialMessages = initialMessages,
                tools = enabledToolSets.map { tool(it) },
                samplerConfig = SamplerConfig(topK = 64, topP = 0.95, temperature = 1.0),
                automaticToolCalling = false,
                prefillPrefaceOnInit = true,
                thinkingConfig = if (enableThinking) {
                    ThinkingConfig(
                        enableThinking = true,
                        thinkingTokenBudget = thinkingBudgetForContext(activeMaxTokens)
                    )
                } else {
                    ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
                }
            )
        )
    }

    private fun thinkingBudgetForContext(maxTokens: Int): Int = when {
        maxTokens >= 16384 -> 3072
        maxTokens >= 8192 -> 2048
        else -> 1024
    }

    private fun buildInitialMessages(history: List<ChatMessage>): List<Message> {
        val valid = history.filter { (it.text.isNotBlank() || it.attachmentName != null) && it.role != MessageRole.SYSTEM }
        if (valid.isEmpty()) return emptyList()
        val maxHistoryChars = when {
            activeMaxTokens >= 16384 -> 12000
            activeMaxTokens >= 8192 -> 6400
            else -> 3200
        }
        val recent = valid.takeLast(16)
        val selected = mutableListOf<Pair<MessageRole, String>>()
        var total = 0
        for (msg in recent.asReversed()) {
            val attachNote = if (msg.attachmentName != null) "[添付:${msg.attachmentName}] " else ""
            val content = (attachNote + msg.text).trim().take(1200)
            if (content.isBlank()) continue
            if (total + content.length > maxHistoryChars && selected.isNotEmpty()) break
            selected.add(msg.role to content)
            total += content.length
        }
        selected.reverse()
        val normalized = mutableListOf<Pair<MessageRole, String>>()
        for ((role, text) in selected) {
            if (normalized.isEmpty() && role != MessageRole.USER) continue
            if (normalized.isNotEmpty() && normalized.last().first == role) {
                val prev = normalized.removeAt(normalized.lastIndex)
                normalized.add(role to "${prev.second}\n$text")
            } else {
                normalized.add(role to text)
            }
        }
        if (normalized.isNotEmpty() && normalized.last().first == MessageRole.USER) {
            normalized.removeAt(normalized.lastIndex)
        }
        return normalized.map { (role, text) ->
            if (role == MessageRole.USER) Message.user(text) else Message.model(text)
        }
    }

    suspend fun resetConversation(
        history: List<ChatMessage> = emptyList(),
        systemPrompt: String? = null,
        enabledToolIds: Set<String>? = null,
        memoryFolderPath: String? = null,
        skillsFolderPath: String? = null,
        compactedSummary: String = "",
        enableThinking: Boolean = true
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
            if (skillsFolderPath != null) {
                activeSkillsFolderPath = skillsFolderPath.trim().ifBlank { AppSettingsRepository.DEFAULT_SKILLS_FOLDER_PATH }
            }
            conversation?.let { conv ->
                runCatching { conv.close() }
            }
            activeCompactedSummary = compactedSummary
            conversation = createUnifiedConversation(eng, history, compactedSummary, enableThinking)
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
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.90, temperature = 0.25),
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
            sanitizeOutputText(sb.toString()).ifBlank {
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
                samplerConfig = SamplerConfig(topK = 40, topP = 0.90, temperature = 0.25),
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
        historyForModeSwitch: List<ChatMessage>? = null,
        onStatusChanged: (String) -> Unit = {},
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ): Result<Unit> = withContext(dispatcher) {
        cancelRequested.set(false)
        runCatching {
            val eng = engine ?: throw IllegalStateException("LLM engine is not initialized")
            val wantThinking = mode != InteractionMode.VOICE
            if (conversation == null || activeThinkingEnabled != wantThinking) {
                runCatching { conversation?.close() }
                conversation = createUnifiedConversation(
                    readyEngine = eng,
                    history = historyForModeSwitch ?: activeHistorySnapshot,
                    compactedSummary = activeCompactedSummary,
                    enableThinking = wantThinking
                )
            }
            var activeConv = conversation ?: throw IllegalStateException("LLM is not initialized")

            val prompt = when (mode) {
                InteractionMode.TEXT -> userText
                InteractionMode.VOICE -> "[VOICE_MODE] $userText"
            }

            var appliedThrottle = resourceLimitActive
            runCatching {
                Process.setThreadPriority(
                    if (appliedThrottle) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_DEFAULT
                )
            }

            val baseThinkBudget = thinkingBudgetForContext(activeMaxTokens)
            val effectiveThinkBudget = if (appliedThrottle) minOf(baseThinkBudget, 512) else baseThinkBudget
            val thinkingConfig = when (mode) {
                InteractionMode.TEXT -> ThinkingConfig(
                    enableThinking = true,
                    thinkingTokenBudget = effectiveThinkBudget
                )
                InteractionMode.VOICE -> ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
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

            while (round < 10 && !cancelRequested.get()) {
                round++
                val roundText = StringBuilder()
                val thoughtTail = StringBuilder()
                val textTail = StringBuilder()
                val pendingToolCalls = mutableListOf<ToolCall>()
                var loopTriggered = false

                val roundResult = runCatching {
                    activeConv.sendMessageAsync(
                        nextMessage,
                        if (wantThinking) emptyMap() else mapOf("enable_thinking" to false),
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
                            val wantThrottle = resourceLimitActive
                            if (wantThrottle != appliedThrottle) {
                                appliedThrottle = wantThrottle
                                runCatching {
                                    Process.setThreadPriority(
                                        if (appliedThrottle) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_DEFAULT
                                    )
                                }
                            }
                            val thoughtChunk = msg.channels["thought"].orEmpty()
                            if (wantThinking && thoughtChunk.isNotEmpty()) {
                                onThoughtDelta(thoughtChunk)
                                thoughtTail.append(thoughtChunk)
                                if (thoughtTail.length > 260) thoughtTail.delete(0, thoughtTail.length - 200)
                                if (isRepetitionLoop(thoughtTail)) {
                                    loopTriggered = true
                                    runCatching { activeConv.cancelProcess() }
                                    throw RepetitionLoopException()
                                }
                            }
                            val textChunk = extractText(msg)
                            if (textChunk.isNotEmpty()) {
                                roundText.append(textChunk)
                                onTextDelta(textChunk)
                                textTail.append(textChunk)
                                if (textTail.length > 260) textTail.delete(0, textTail.length - 200)
                                if (isRepetitionLoop(textTail)) {
                                    loopTriggered = true
                                    runCatching { activeConv.cancelProcess() }
                                    throw RepetitionLoopException()
                                }
                            }
                            if (msg.toolCalls.isNotEmpty()) {
                                pendingToolCalls.addAll(msg.toolCalls)
                            }
                            if (appliedThrottle) {
                                delay(10L)
                            }
                        }
                }
                if (loopTriggered || roundResult.exceptionOrNull() is RepetitionLoopException) {
                    onToolLog("⚠ 反復ループを検知して自動停止")
                    if (roundText.isBlank()) {
                        onTextDelta("反復ループを検知したため生成を自動停止しました。プロンプトを短くするか、対象を絞って再試行してください。")
                    }
                    break
                }
                if (roundResult.isFailure) {
                    val err = roundResult.exceptionOrNull()!!
                    val msgStr = err.message.orEmpty()
                    if (toolParseRetries < 2 && !cancelRequested.get() &&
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

                    injectDefaultToolArgs(tc.name, argsObj)
                    val resultEl: JsonElement = runCatching {
                        activeConv.toolManager.execute(tc.name, argsObj)
                    }.getOrElse { err ->
                        onToolLog("⚠ ${tc.name} -> ERR: ${err.message ?: err.javaClass.simpleName}")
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
        if (activeManagerRef === this) activeManagerRef = null
        if (holdsGlobalEngineSlot.compareAndSet(true, false)) {
            activeEngineCount.decrementAndGet()
        }
        activeBackendName = "NONE"
        activeVisionEnabled = false
    }

    private fun stripVoiceModeLines(prompt: String): String {
        return prompt.lineSequence()
            .filterNot { it.contains("[VOICE_MODE]") }
            .joinToString("\n")
            .trim()
    }

    private fun sanitizeOutputText(text: String): String {
        return text.replace(Regex("""\[VOICE_MODE\]\s*"""), "").trim()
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

    private class RepetitionLoopException : RuntimeException("Repetition loop detected")

    private fun injectDefaultToolArgs(toolName: String, argsObj: JsonObject) {
        when (toolName) {
            "readTextFile" -> {
                if (!argsObj.has("max_chars") && !argsObj.has("maxChars")) {
                    argsObj.addProperty("max_chars", 8000)
                }
            }
            "fetchWebPage" -> {
                if (!argsObj.has("max_chars") && !argsObj.has("maxChars")) {
                    argsObj.addProperty("max_chars", 4000)
                }
            }
            "webSearch" -> {
                if (!argsObj.has("maxResults") && !argsObj.has("max_results")) {
                    argsObj.addProperty("maxResults", 5)
                }
            }
            "searchMemory" -> {
                if (!argsObj.has("topK") && !argsObj.has("top_k")) {
                    argsObj.addProperty("topK", 4)
                }
            }
            "writeTextFile" -> {
                if (!argsObj.has("append")) {
                    argsObj.addProperty("append", false)
                }
            }
            "listFiles" -> {
                if (!argsObj.has("path")) {
                    argsObj.addProperty("path", "")
                }
            }
            "runTermuxCommand" -> {
                if (!argsObj.has("commandPath") && argsObj.has("command")) {
                    argsObj.addProperty("commandPath", argsObj.get("command").asString)
                }
            }
        }
    }

    private fun isRepetitionLoop(buf: CharSequence): Boolean {
        val len = buf.length
        if (len < 48) return false
        val tail = buf.subSequence((len - 160).coerceAtLeast(0), len).toString()
        val tLen = tail.length
        for (unitLen in 1..16) {
            val minRepeats = if (unitLen <= 3) 14 else 6
            if (tLen < unitLen * minRepeats) continue
            val unit = tail.substring(tLen - unitLen, tLen)
            var repeats = 1
            var pos = tLen - unitLen * 2
            while (pos >= 0 && tail.regionMatches(pos, unit, 0, unitLen)) {
                repeats++
                if (repeats >= minRepeats) return true
                pos -= unitLen
            }
        }
        return false
    }

    suspend fun runOneShotPrompt(
        userPrompt: String,
        systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT
    ): Result<String> = withContext(dispatcher) {
        runCatching {
            val eng = engine ?: throw IllegalStateException("LLM engine is not initialized")
            val nowStr = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.JAPAN).format(Date())
            val cleanSys = stripVoiceModeLines(systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT })
            val fullSys = "$cleanSys\n\n現在日時: $nowStr JST\n定期実行タスクの通知文として、簡潔な日本語で直接返答してください。"
            val tempConv = eng.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(fullSys),
                    tools = emptyList(),
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.90, temperature = 0.6),
                    automaticToolCalling = false,
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
            )
            val sb = StringBuilder()
            try {
                tempConv.sendMessageAsync(
                    userPrompt,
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
            sb.toString().trim()
        }
    }

    companion object {
        private val activeEngineCount = AtomicInteger(0)

        @Volatile
        private var activeManagerRef: LiteRtLmEngineManager? = null

        fun hasActiveEngine(): Boolean = activeEngineCount.get() > 0

        fun getActiveManager(): LiteRtLmEngineManager? = activeManagerRef?.takeIf { it.isReady }
    }
}
