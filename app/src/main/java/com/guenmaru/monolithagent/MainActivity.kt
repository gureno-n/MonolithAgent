package com.guenmaru.monolithagent

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.guenmaru.monolithagent.ui.MonolithScreen
import com.guenmaru.monolithagent.ui.MonolithViewModel
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MonolithViewModel by viewModels()
    private val hasAudioPermission = mutableStateOf(false)
    private val hasAllFilesAccess = mutableStateOf(false)
    private val lastCrashLog = mutableStateOf<String?>(null)

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission.value = granted
        if (granted) {
            viewModel.toggleVoiceMode(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        installCrashHandler()
        loadPreviousCrashLog()
        refreshPermissions()

        setContent {
            MonolithScreen(
                viewModel = viewModel,
                hasAudioPermission = hasAudioPermission.value,
                hasAllFilesAccess = hasAllFilesAccess.value,
                onRequestAudioPermission = {
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onRequestAllFilesAccess = {
                    openAllFilesAccessSettings()
                }
            )

            lastCrashLog.value?.let { crashText ->
                AlertDialog(
                    onDismissRequest = { lastCrashLog.value = null },
                    containerColor = Color(0xFF0A0A0A),
                    titleContentColor = Color(0xFFFF6B6B),
                    textContentColor = Color(0xFFE5E7EB),
                    title = { Text("クラッシュログ", fontSize = 15.sp, fontFamily = FontFamily.Monospace) },
                    text = {
                        Text(
                            text = crashText.take(3500),
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("CrashLog", crashText))
                            Toast.makeText(this@MainActivity, "コピー", Toast.LENGTH_SHORT).show()
                            lastCrashLog.value = null
                        }) {
                            Text("コピー", color = Color(0xFF38BDF8))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { lastCrashLog.value = null }) {
                            Text("閉じる", color = Color(0xFF9CA3AF))
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.setAppInBackground(false)
    }

    override fun onStop() {
        viewModel.setAppInBackground(true)
        super.onStop()
    }

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date())
                val report = "[$ts] Thread: ${thread.name}\n${sw}"
                File(filesDir, "last_crash.txt").writeText(report, Charsets.UTF_8)
                runCatching {
                    val logDir = File(Environment.getExternalStorageDirectory(), "Documents/MonolithLogs")
                    if (!logDir.exists()) logDir.mkdirs()
                    File(logDir, "last_crash.txt").writeText(report, Charsets.UTF_8)
                }
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun loadPreviousCrashLog() {
        val file = File(filesDir, "last_crash.txt")
        if (file.exists()) {
            val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            runCatching { file.delete() }
            if (!content.isNullOrBlank()) {
                lastCrashLog.value = content
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            viewModel.releaseVoiceEngineIfIdle()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        hasAudioPermission.value = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        hasAllFilesAccess.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(intent) }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
}
