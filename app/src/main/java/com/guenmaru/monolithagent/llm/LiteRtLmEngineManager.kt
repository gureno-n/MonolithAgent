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
import com.google.ai.edge.litertlm.ToolChoice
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-owner manager for LiteRT-LM Engine and Conversation.
 * Supports custom system prompt and per-tool registration to save context tokens.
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
    private var activeMaxTokens: Int = 8192
    private var activeSystemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT
    private var activeEnabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds
    private val isClosed = AtomicBoolean(false)

    val isReady: Boolean get() = engine != null && conversation != null
    val backendLabel: String get() = activeBackendName
    val maxTokens: Int get() = activeMaxTokens

    suspend fun initialize(
        modelFile: File,
        preferGpu: Boolean = true,
        maxNumTokens: Int = 8192,
        systemPrompt: String = AppSettingsRepository.DEFAULT_SYSTEM_PROMPT,
        enabledToolIds: Set<String> = ToolCatalog.defaultEnabledIds,
        initialHistory: List<ChatMessage> = emptyList()
    ): Result<String> = withContext(dispatcher) {
        runCatching {
            closeInternal()
            Engine.setNativeMinLogSeverity(LogSeverity.ERROR)

            val cacheDir = File(appContext.cacheDir, "litertlm_cache").apply { mkdirs() }
            val backends = if (preferGpu) {
                listOf(Backend.GPU() to "GPU", Backend.CPU() to "CPU")
            } else {
                listOf(Backend.CPU() to "CPU")
            }

            var initializedEngine: Engine? = null
            var chosenLabel = "CPU"
            var lastErr: Throwable? = null

            for ((backend, label) in backends) {
                val candidate = Engine(
                    EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = backend,
                        maxNumTokens = maxNumTokens,
                        cacheDir = cacheDir.absolutePath
                    )
                )
                try {
                    candidate.initialize()
                    initializedEngine = candidate
                    chosenLabel = label
                    break
                } catch (t: Throwable) {
                    lastErr = t
                }
            }

            val readyEngine = initializedEngine
                ?: throw (lastErr ?: IllegalStateException("LiteRT-LM engine failed to initialize"))

            engine = readyEngine
            activeBackendName = chosenLabel
            activeMaxTokens = maxNumTokens
            activeSystemPrompt = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            activeEnabledToolIds = enabledToolIds
            conversation = createUnifiedConversation(readyEngine, initialHistory)
            chosenLabel
        }
    }

    private fun createUnifiedConversation(
        readyEngine: Engine,
        history: List<ChatMessage> = emptyList()
    ): Conversation {
        val enabledToolSets = MonolithToolRegistry.buildEnabledTools(
            appContext = appContext,
            enabledToolIds = activeEnabledToolIds,
            onToolLog = onToolLog
        )

        val basePrompt = activeSystemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
        val historyBlock = buildHistoryContext(history)
        val fullSystemPrompt = if (historyBlock.isBlank()) {
            basePrompt
        } else {
            "$basePrompt\n\n以下はこのセッションのこれまでの会話履歴です。文脈を引き継いで応答してください。\n$historyBlock"
        }

        return readyEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(fullSystemPrompt),
                tools = enabledToolSets.map { tool(it) },
                automaticToolCalling = true,
                thinkingConfig = ThinkingConfig(enableThinking = true)
            )
        )
    }

    private fun buildHistoryContext(history: List<ChatMessage>): String {
        val valid = history.filter { it.text.isNotBlank() && it.role != MessageRole.SYSTEM }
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
            val snippet = msg.text.replace("\n", " ").take(500)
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
        enabledToolIds: Set<String>? = null
    ): Result<Unit> = withContext(dispatcher) {
        runCatching {
            val eng = engine ?: throw IllegalStateException("Engine not initialized")
            if (systemPrompt != null) {
                activeSystemPrompt = systemPrompt.ifBlank { AppSettingsRepository.DEFAULT_SYSTEM_PROMPT }
            }
            if (enabledToolIds != null) {
                activeEnabledToolIds = enabledToolIds
            }
            conversation?.let { conv ->
                runCatching { conv.close() }
            }
            conversation = createUnifiedConversation(eng, history)
        }
    }

    suspend fun streamReply(
        userText: String,
        mode: InteractionMode,
        onThoughtDelta: (String) -> Unit,
        onTextDelta: (String) -> Unit
    ): Result<Unit> = withContext(dispatcher) {
        runCatching {
            val conv = conversation ?: throw IllegalStateException("LLM is not initialized")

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

            conv.sendMessageAsync(
                prompt,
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
                        onTextDelta(textChunk)
                    }
                }
        }
    }

    fun cancelActiveGeneration() {
        runCatching { conversation?.cancelProcess() }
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
