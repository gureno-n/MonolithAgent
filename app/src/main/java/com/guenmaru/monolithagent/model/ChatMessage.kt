package com.guenmaru.monolithagent.model

import java.util.UUID

enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM
}

enum class InteractionMode {
    TEXT,
    VOICE
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val thought: String = "",
    val toolLogs: List<String> = emptyList(),
    val mode: InteractionMode = InteractionMode.TEXT,
    val isStreaming: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)
