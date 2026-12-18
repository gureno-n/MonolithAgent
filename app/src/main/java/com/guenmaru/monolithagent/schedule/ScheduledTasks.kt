package com.guenmaru.monolithagent.schedule

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.guenmaru.monolithagent.MainActivity
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.data.SessionRepository
import com.guenmaru.monolithagent.llm.LiteRtLmEngineManager
import com.guenmaru.monolithagent.llm.RemoteLlmClient
import com.guenmaru.monolithagent.model.ChatMessage
import com.guenmaru.monolithagent.model.ChatSession
import com.guenmaru.monolithagent.model.InteractionMode
import com.guenmaru.monolithagent.model.MessageRole
import com.guenmaru.monolithagent.model.ModelPaths
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ScheduledTask(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val prompt: String = "",
    val intervalMinutes: Long = 60L,
    val enabled: Boolean = true,
    val lastRunAtMs: Long = 0L,
    val lastStatus: String = "未実行",
    val lastOutputPreview: String = ""
)

private data class StoredScheduleDto(
    val id: String? = null,
    val name: String? = null,
    val prompt: String? = null,
    val intervalMinutes: Long? = null,
    val enabled: Boolean? = null,
    val lastRunAtMs: Long? = null,
    val lastStatus: String? = null,
    val lastOutputPreview: String? = null
)

class ScheduleRepository(context: Context) {
    private val file = File(context.applicationContext.filesDir, "schedules.json")
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    @Synchronized
    fun loadAll(): List<ScheduledTask> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<StoredScheduleDto>>() {}.type
            val raw: List<StoredScheduleDto> = gson.fromJson(file.readText(Charsets.UTF_8), type) ?: emptyList()
            raw.map { dto ->
                ScheduledTask(
                    id = dto.id ?: UUID.randomUUID().toString(),
                    name = dto.name ?: "定期タスク",
                    prompt = dto.prompt ?: "",
                    intervalMinutes = (dto.intervalMinutes ?: 60L).coerceAtLeast(15L),
                    enabled = dto.enabled ?: true,
                    lastRunAtMs = dto.lastRunAtMs ?: 0L,
                    lastStatus = dto.lastStatus ?: "未実行",
                    lastOutputPreview = dto.lastOutputPreview ?: ""
                )
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveAll(tasks: List<ScheduledTask>) {
        runCatching {
            file.writeText(gson.toJson(tasks), Charsets.UTF_8)
        }
    }

    @Synchronized
    fun updateTaskResult(taskId: String, status: String, preview: String) {
        val list = loadAll().map { t ->
            if (t.id == taskId) {
                t.copy(
                    lastRunAtMs = System.currentTimeMillis(),
                    lastStatus = status,
                    lastOutputPreview = preview.take(180)
                )
            } else t
        }
        saveAll(list)
    }
}

object ScheduleManager {
    const val KEY_TASK_ID = "task_id"

    @Volatile
    var onTaskUpdated: (() -> Unit)? = null

    fun sessionIdForTask(taskId: String) = "sched_$taskId"

    private fun uniqueWorkName(taskId: String) = "monolith_sched_$taskId"

    fun syncTask(context: Context, task: ScheduledTask) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!task.enabled || task.prompt.isBlank()) {
            wm.cancelUniqueWork(uniqueWorkName(task.id))
            return
        }
        val interval = task.intervalMinutes.coerceAtLeast(15L)
        val data = Data.Builder().putString(KEY_TASK_ID, task.id).build()
        val req = PeriodicWorkRequestBuilder<MonolithScheduleWorker>(interval, TimeUnit.MINUTES)
            .setInitialDelay(interval, TimeUnit.MINUTES)
            .setInputData(data)
            .build()
        wm.enqueueUniquePeriodicWork(
            uniqueWorkName(task.id),
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            req
        )
    }

    fun cancelTask(context: Context, taskId: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueWorkName(taskId))
    }

    fun runNow(context: Context, taskId: String) {
        val data = Data.Builder().putString(KEY_TASK_ID, taskId).build()
        val req = OneTimeWorkRequestBuilder<MonolithScheduleWorker>()
            .setInputData(data)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueue(req)
    }
}

class MonolithScheduleWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(ScheduleManager.KEY_TASK_ID) ?: return Result.failure()
        val scheduleRepo = ScheduleRepository(applicationContext)
        val task = scheduleRepo.loadAll().firstOrNull { it.id == taskId } ?: return Result.success()

        // Guard against OS OOM-kill -> WorkManager infinite retry / overheating loop
        if (runAttemptCount >= 1) {
            scheduleRepo.updateTaskResult(taskId, "中断: 前回異常終了のため再試行停止", "")
            return Result.success()
        }

        val settings = AppSettingsRepository(applicationContext).load()
        val toolLogs = mutableListOf<String>()
        val thoughtBuf = StringBuilder()
        val textBuf = StringBuilder()

        val isRemote = settings.selectedModelId.startsWith("remote:") && settings.remoteBaseUrl.isNotBlank()
        val runRes: kotlin.Result<Unit> = if (isRemote) {
            val remoteModel = settings.selectedModelId.removePrefix("remote:").trim()
                .ifBlank {
                    settings.discoveredRemoteModels.firstOrNull()
                        ?: AppSettingsRepository.PRESET_REMOTE_MODELS.first()
                }
            val remoteClient = RemoteLlmClient(applicationContext) { log -> toolLogs += log }
            remoteClient.streamReply(
                baseUrl = settings.remoteBaseUrl,
                apiKey = settings.remoteApiKey,
                modelName = remoteModel,
                systemPrompt = settings.systemPrompt,
                memoryFolderPath = settings.memoryFolderPath,
                skillsFolderPath = settings.skillsFolderPath,
                compactedSummary = "",
                history = emptyList(),
                userText = task.prompt,
                mode = InteractionMode.TEXT,
                maxContextTokens = settings.maxContextTokens,
                enabledToolIds = settings.enabledToolIds,
                autoCompactEnabled = settings.autoCompactEnabled,
                onThoughtDelta = { thoughtBuf.append(it) },
                onTextDelta = { textBuf.append(it) }
            )
        } else {
            val sharedManager = LiteRtLmEngineManager.getActiveManager()
            if (sharedManager != null) {
                // Reuse the already-loaded in-process Gemma 4 engine via a lightweight temporary Conversation
                val oneShot = sharedManager.runOneShotPrompt(
                    userPrompt = task.prompt,
                    systemPrompt = settings.systemPrompt
                )
                oneShot.onSuccess { textBuf.append(it) }
                oneShot.map { Unit }
            } else if (LiteRtLmEngineManager.hasActiveEngine()) {
                scheduleRepo.updateTaskResult(taskId, "スキップ: ローカルLLM初期化中", "")
                ScheduleManager.onTaskUpdated?.invoke()
                return Result.success()
            } else {
                val inventory = ModelPaths.scan(applicationContext)
                val llmFile = inventory.llmModelFile
                if (!inventory.isLlmReady || llmFile == null) {
                    scheduleRepo.updateTaskResult(taskId, "エラー: LLM未配置", "")
                    ScheduleManager.onTaskUpdated?.invoke()
                    return Result.success()
                }

                val manager = LiteRtLmEngineManager(applicationContext) { log -> toolLogs += log }
                try {
                    // Lightweight background cold-start: CPU + 2048 ctx + no tools to avoid Android background GPU/OOM kills
                    val initRes = manager.initialize(
                        modelFile = llmFile,
                        preferGpu = false,
                        enableVision = false,
                        maxNumTokens = 2048,
                        systemPrompt = settings.systemPrompt,
                        enabledToolIds = emptySet(),
                        memoryFolderPath = settings.memoryFolderPath,
                        skillsFolderPath = settings.skillsFolderPath
                    )
                    if (initRes.isFailure) {
                        val msg = initRes.exceptionOrNull()?.message ?: "LLM init failed"
                        scheduleRepo.updateTaskResult(taskId, "エラー: $msg", "")
                        ScheduleManager.onTaskUpdated?.invoke()
                        return Result.success()
                    }

                    val oneShot = manager.runOneShotPrompt(
                        userPrompt = task.prompt,
                        systemPrompt = settings.systemPrompt
                    )
                    oneShot.onSuccess { textBuf.append(it) }
                    oneShot.map { Unit }
                } finally {
                    manager.close()
                }
            }
        }

        val output = textBuf.toString().replace(Regex("""\[VOICE_MODE\]\s*"""), "").trim()
        if (runRes.isSuccess) {
            val sessionRepo = SessionRepository(applicationContext)
            val dedicatedId = ScheduleManager.sessionIdForTask(task.id)
            val existing = sessionRepo.loadAll().firstOrNull { it.id == dedicatedId }
            val nowMs = System.currentTimeMillis()
            val newMessages = listOf(
                ChatMessage(role = MessageRole.USER, text = task.prompt, mode = InteractionMode.TEXT, timestampMs = nowMs),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    text = output.ifBlank { "(応答なし)" },
                    thought = thoughtBuf.toString().trim(),
                    toolLogs = toolLogs.toList(),
                    mode = InteractionMode.TEXT,
                    isStreaming = false,
                    timestampMs = nowMs + 1
                )
            )
            val session = (existing ?: ChatSession(
                id = dedicatedId,
                title = task.name.take(32),
                createdAtMs = nowMs,
                scheduledTaskId = task.id
            )).copy(
                title = task.name.take(32),
                updatedAtMs = nowMs,
                messages = (existing?.messages.orEmpty() + newMessages).takeLast(80),
                scheduledTaskId = task.id
            )
            sessionRepo.save(session)
            val posted = postNotification(task.name, output.ifBlank { "定期タスクが完了しました。" })
            val statusLabel = if (posted) "成功" else "成功 (通知権限オフ)"
            scheduleRepo.updateTaskResult(taskId, statusLabel, output)
        } else {
            val err = runRes.exceptionOrNull()?.message ?: "実行エラー"
            scheduleRepo.updateTaskResult(taskId, "エラー: $err", output)
            postNotification(task.name, "エラー: $err")
        }
        ScheduleManager.onTaskUpdated?.invoke()
        return Result.success()
    }

    private fun postNotification(title: String, body: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "monolith_schedules_v2"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "定期実行タスク", NotificationManager.IMPORTANCE_HIGH)
            nm.createNotificationChannel(ch)
        }
        val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            applicationContext,
            title.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("MonolithAgent [定期]: $title")
            .setContentText(body.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(600)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(title.hashCode(), notif)
        return true
    }
}
