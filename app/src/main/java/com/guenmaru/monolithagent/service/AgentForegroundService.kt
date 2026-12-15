package com.guenmaru.monolithagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.guenmaru.monolithagent.MainActivity
import com.guenmaru.monolithagent.R

/**
 * Keeps CPU & network sockets active while MonolithAgent is executing a task
 * in the background (screen off or switched to another app).
 *
 * Guarantees startForeground() is always invoked even if stop() races with
 * Context.startForegroundService() (prevents ForegroundServiceDidNotStartInTimeException).
 */
class AgentForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        promoteToForeground("タスク実行中...")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val statusText = intent?.getStringExtra(EXTRA_STATUS)?.takeIf { it.isNotBlank() }
            ?: "バックグラウンドでタスクを実行中..."
        promoteToForeground(statusText)

        if (intent?.action == ACTION_STOP || pendingStop) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        acquireWakeLockIfNeeded()
        return START_NOT_STICKY
    }

    private fun promoteToForeground(statusText: String) {
        ensureChannel()
        val notification = buildNotification(statusText)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        }
    }

    private fun acquireWakeLockIfNeeded() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MonolithAgent:TaskExecution").apply {
                setReferenceCounted(false)
                acquire(15L * 60L * 1000L) // 15 min safety cap
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun stopSelfCleanly() {
        pendingStop = false
        isActive = false
        releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        isForegroundStarted = false
        stopSelf()
    }

    override fun onDestroy() {
        isForegroundStarted = false
        isActive = false
        pendingStop = false
        releaseWakeLock()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "タスク実行",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "バックグラウンドでのエージェント実行状態を維持します"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("MonolithAgent")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "monolith_agent_running"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "com.guenmaru.monolithagent.action.START_AGENT_FGS"
        private const val ACTION_STOP = "com.guenmaru.monolithagent.action.STOP_AGENT_FGS"
        private const val EXTRA_STATUS = "extra_status"

        @Volatile
        private var isActive = false

        @Volatile
        private var isForegroundStarted = false

        @Volatile
        private var pendingStop = false

        fun start(context: Context, statusText: String = "タスク実行中...") {
            pendingStop = false
            if (isForegroundStarted) {
                isActive = true
                updateStatus(context, statusText)
                return
            }
            isActive = true
            runCatching {
                val intent = Intent(context.applicationContext, AgentForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_STATUS, statusText)
                }
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun updateStatus(context: Context, statusText: String) {
            if (!isActive || !isForegroundStarted) return
            runCatching {
                val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val openIntent = Intent(context.applicationContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pi = PendingIntent.getActivity(
                    context.applicationContext,
                    0,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context.applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("MonolithAgent")
                    .setContentText(statusText)
                    .setOngoing(true)
                    .setSilent(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setCategory(NotificationCompat.CATEGORY_SERVICE)
                    .setContentIntent(pi)
                    .build()
                nm.notify(NOTIFICATION_ID, notif)
            }
        }

        fun stop(context: Context) {
            if (!isActive && !isForegroundStarted) return
            isActive = false
            if (!isForegroundStarted) {
                // Service start is still in flight; defer stop until onStartCommand() calls startForeground()
                pendingStop = true
                return
            }
            pendingStop = false
            runCatching {
                val intent = Intent(context.applicationContext, AgentForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.applicationContext.stopService(intent)
            }
        }
    }
}
