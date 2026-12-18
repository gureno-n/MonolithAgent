package com.guenmaru.monolithagent.model

import java.util.UUID

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "新しいチャット",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList(),
    val compactedSummary: String = "",
    val compactedBlocks: List<String> = emptyList(),
    val compactedCount: Int = 0,
    val scheduledTaskId: String? = null
) {
    val isScheduledSession: Boolean
        get() = !scheduledTaskId.isNullOrBlank() || title.startsWith("[定期]")
}
