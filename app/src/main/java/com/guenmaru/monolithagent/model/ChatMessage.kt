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

data class PendingAttachment(
    val displayName: String,
    val localPath: String,
    val mimeType: String,
    val isImage: Boolean,
    val textPreview: String? = null,
    val sizeBytes: Long = 0L
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String,
    val thought: String = "",
    val toolLogs: List<String> = emptyList(),
    val mode: InteractionMode = InteractionMode.TEXT,
    val isStreaming: Boolean = false,
    val statusText: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val attachmentName: String? = null,
    val attachmentPath: String? = null,
    val isImageAttachment: Boolean = false
)
