package com.guenmaru.monolithagent.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import java.io.File
import java.util.UUID

/**
 * Persists chat sessions as JSON files under <app filesDir>/sessions/.
 * Uses nullable DTOs during deserialization so older session files remain
 * forward-compatible whenever new fields (e.g. toolLogs, attachments) are added.
 */
class SessionRepository(appContext: Context) {

    private val sessionsDir: File = File(appContext.filesDir, "sessions").apply {
        if (!exists()) mkdirs()
    }
    private val gson: Gson = GsonBuilder().create()

    private data class StoredSessionDto(
        val id: String? = null,
        val title: String? = null,
        val createdAtMs: Long? = null,
        val updatedAtMs: Long? = null,
        val messages: List<StoredMessageDto>? = null,
        val compactedSummary: String? = null,
        val compactedBlocks: List<String>? = null,
        val compactedCount: Int? = null,
        val scheduledTaskId: String? = null
    )

    private data class StoredMessageDto(
        val id: String? = null,
        val role: MessageRole? = null,
        val text: String? = null,
        val thought: String? = null,
        val toolLogs: List<String>? = null,
        val mode: InteractionMode? = null,
        val timestampMs: Long? = null,
        val attachmentName: String? = null,
        val attachmentPath: String? = null,
        val isImageAttachment: Boolean? = null
    )

    @Synchronized
    fun loadAll(): List<ChatSession> {
        val files = sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return emptyList()
        val now = System.currentTimeMillis()
        return files.mapNotNull { file ->
            runCatching {
                val dto = gson.fromJson(file.readText(), StoredSessionDto::class.java)
                    ?: return@runCatching null
                val msgs = dto.messages.orEmpty().map { m ->
                    ChatMessage(
                        id = m.id ?: UUID.randomUUID().toString(),
                        role = m.role ?: MessageRole.ASSISTANT,
                        text = m.text.orEmpty(),
                        thought = m.thought.orEmpty(),
                        toolLogs = m.toolLogs.orEmpty(),
                        mode = m.mode ?: InteractionMode.TEXT,
                        isStreaming = false,
                        timestampMs = m.timestampMs ?: now,
                        attachmentName = m.attachmentName,
                        attachmentPath = m.attachmentPath,
                        isImageAttachment = m.isImageAttachment ?: false
                    )
                }
                ChatSession(
                    id = dto.id ?: file.nameWithoutExtension,
                    title = dto.title?.ifBlank { "チャット履歴" } ?: "チャット履歴",
                    createdAtMs = dto.createdAtMs ?: file.lastModified(),
                    updatedAtMs = dto.updatedAtMs ?: file.lastModified(),
                    messages = msgs,
                    compactedSummary = dto.compactedSummary.orEmpty(),
                    compactedBlocks = dto.compactedBlocks.orEmpty(),
                    compactedCount = (dto.compactedCount ?: 0).coerceIn(0, msgs.size),
                    scheduledTaskId = dto.scheduledTaskId
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun save(session: ChatSession) {
        val safeId = session.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val target = File(sessionsDir, "$safeId.json")
        val tmp = File(sessionsDir, "$safeId.json.tmp")
        val dto = StoredSessionDto(
            id = session.id,
            title = session.title,
            createdAtMs = session.createdAtMs,
            updatedAtMs = session.updatedAtMs,
            messages = session.messages.map { m ->
                StoredMessageDto(
                    id = m.id,
                    role = m.role,
                    text = m.text,
                    thought = m.thought,
                    toolLogs = m.toolLogs,
                    mode = m.mode,
                    timestampMs = m.timestampMs,
                    attachmentName = m.attachmentName,
                    attachmentPath = m.attachmentPath,
                    isImageAttachment = m.isImageAttachment
                )
            },
            compactedSummary = session.compactedSummary,
            compactedBlocks = session.compactedBlocks,
            compactedCount = session.compactedCount,
            scheduledTaskId = session.scheduledTaskId
        )
        val json = gson.toJson(dto)
        runCatching {
            tmp.writeText(json)
            if (!tmp.renameTo(target)) {
                target.writeText(json)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun delete(sessionId: String) {
        val safeId = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        runCatching { File(sessionsDir, "$safeId.json").delete() }
    }
}
