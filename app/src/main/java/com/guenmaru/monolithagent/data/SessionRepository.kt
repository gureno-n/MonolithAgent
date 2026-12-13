package com.guenmaru.monolithagent.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.guenmaru.monolithagent.model.ChatSession
import java.io.File

/**
 * Persists chat sessions as JSON files under <app filesDir>/sessions/.
 */
class SessionRepository(appContext: Context) {

    private val sessionsDir: File = File(appContext.filesDir, "sessions").apply {
        if (!exists()) mkdirs()
    }
    private val gson: Gson = GsonBuilder().create()

    @Synchronized
    fun loadAll(): List<ChatSession> {
        val files = sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                val parsed = gson.fromJson(file.readText(), ChatSession::class.java)
                parsed?.copy(
                    messages = parsed.messages.map { it.copy(isStreaming = false) }
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    @Synchronized
    fun save(session: ChatSession) {
        val safeId = session.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val target = File(sessionsDir, "$safeId.json")
        val tmp = File(sessionsDir, "$safeId.json.tmp")
        val cleanSession = session.copy(
            messages = session.messages.map { it.copy(isStreaming = false) }
        )
        runCatching {
            tmp.writeText(gson.toJson(cleanSession))
            if (!tmp.renameTo(target)) {
                target.writeText(gson.toJson(cleanSession))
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
