package com.guenmaru.monolithagent.model

import java.util.UUID

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "新しいチャット",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val messages: List<ChatMessage> = emptyList(),
    val compactedSummary: String = "",
    val compactedCount: Int = 0
)
