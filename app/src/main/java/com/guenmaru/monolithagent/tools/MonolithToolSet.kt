package com.guenmaru.monolithagent.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Local Android toolset exposed to LiteRT-LM via Function Calling.
 * Covers: Full Internal Storage (/storage/emulated/0) file & folder operations,
 * Clipboard, Android Intents, and Termux RUN_COMMAND bridge.
 */
class MonolithToolSet(
    private val appContext: Context,
    private val onToolLog: (String) -> Unit = {}
) : ToolSet {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val storageRoot: File
        get() = Environment.getExternalStorageDirectory()

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun permissionDeniedResult(): Map<String, Any> = mapOf(
        "status" to "permission_required",
        "message" to "全ファイルアクセス権限が未許可です。アプリ上部の STORAGE チップまたは設定から許可してください。"
    )

    private fun resolveStoragePath(rawPath: String): File {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "/") {
            return storageRoot
        }
        if (trimmed.startsWith("/storage/") || trimmed.startsWith("/sdcard/")) {
            val normalized = if (trimmed.startsWith("/sdcard/")) {
                File(storageRoot, trimmed.removePrefix("/sdcard/"))
            } else {
                File(trimmed)
            }
            return normalized.canonicalFile
        }
        return File(storageRoot, trimmed.removePrefix("./").removePrefix("/")).canonicalFile
    }

    @Tool(description = "List files and folders in Android internal storage (/storage/emulated/0). Pass empty string or relative path like 'Documents' or 'Download'.")
    fun listFiles(
        @ToolParam(description = "Relative path from internal storage root (e.g. '', 'Documents', 'Download') or absolute path.") path: String
    ): Map<String, Any> {
        onToolLog("Tool: listFiles ($path)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val dir = resolveStoragePath(path)
            if (!dir.exists()) {
                return mapOf("status" to "error", "message" to "Directory not found: ${dir.absolutePath}")
            }
            if (!dir.isDirectory) {
                return mapOf("status" to "error", "message" to "Not a directory: ${dir.absolutePath}")
            }
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            val entries = dir.listFiles()
                ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
                ?.take(80)
                ?.map { f ->
                    mapOf(
                        "name" to f.name,
                        "type" to if (f.isDirectory) "dir" else "file",
                        "sizeBytes" to if (f.isFile) f.length() else 0L,
                        "modified" to fmt.format(Date(f.lastModified()))
                    )
                }.orEmpty()
            mapOf(
                "status" to "ok",
                "path" to dir.absolutePath,
                "count" to entries.size,
                "entries" to entries
            )
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "list failed"))
        }
    }

    @Tool(description = "Create a new directory (and any missing parent directories) in Android internal storage (/storage/emulated/0).")
    fun createDirectory(
        @ToolParam(description = "Relative path from /storage/emulated/0 (e.g. 'Documents/Archives') or absolute path.") path: String
    ): Map<String, Any> {
        onToolLog("Tool: createDirectory ($path)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val dir = resolveStoragePath(path)
            if (dir.exists()) {
                return if (dir.isDirectory) {
                    mapOf("status" to "ok", "alreadyExisted" to true, "path" to dir.absolutePath)
                } else {
                    mapOf("status" to "error", "message" to "A file with the same name already exists: ${dir.absolutePath}")
                }
            }
            val created = dir.mkdirs()
            if (created) {
                mapOf("status" to "ok", "alreadyExisted" to false, "path" to dir.absolutePath)
            } else {
                mapOf("status" to "error", "message" to "Failed to create directory: ${dir.absolutePath}")
            }
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "mkdir failed"))
        }
    }

    @Tool(description = "Move or rename a file or folder in Android internal storage (/storage/emulated/0). If destinationPath is an existing directory, the source item is moved inside it.")
    fun moveFileOrFolder(
        @ToolParam(description = "Source file or folder path relative to /storage/emulated/0 (e.g. 'Download/MyFolder') or absolute path.") sourcePath: String,
        @ToolParam(description = "Destination path or existing target folder relative to /storage/emulated/0 (e.g. 'Documents/Archives' or 'Documents/Archives/MyFolder').") destinationPath: String
    ): Map<String, Any> {
        onToolLog("Tool: move ($sourcePath -> $destinationPath)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val src = resolveStoragePath(sourcePath)
            if (!src.exists()) {
                return mapOf("status" to "error", "message" to "Source not found: ${src.absolutePath}")
            }
            if (src.canonicalFile == storageRoot.canonicalFile) {
                return mapOf("status" to "error", "message" to "Refusing to move storage root")
            }

            val rawDest = resolveStoragePath(destinationPath)
            val target = if (rawDest.exists() && rawDest.isDirectory) {
                File(rawDest, src.name)
            } else {
                rawDest
            }

            if (src.canonicalFile == target.canonicalFile) {
                return mapOf("status" to "ok", "from" to src.absolutePath, "to" to target.absolutePath)
            }
            if (src.isDirectory && target.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
                return mapOf("status" to "error", "message" to "Cannot move a folder into itself")
            }
            if (target.exists()) {
                return mapOf("status" to "error", "message" to "Destination already exists: ${target.absolutePath}")
            }

            target.parentFile?.let { if (!it.exists()) it.mkdirs() }

            // Fast atomic rename on the same filesystem, with copy+delete fallback
            val moved = src.renameTo(target) || run {
                val copied = src.copyRecursively(target, overwrite = false)
                if (copied) src.deleteRecursively() else false
            }

            if (moved) {
                mapOf("status" to "ok", "from" to src.absolutePath, "to" to target.absolutePath)
            } else {
                mapOf("status" to "error", "message" to "Failed to move ${src.absolutePath} to ${target.absolutePath}")
            }
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "move failed"))
        }
    }

    @Tool(description = "Copy a file or folder recursively in Android internal storage (/storage/emulated/0). If destinationPath is an existing directory, copies inside it.")
    fun copyFileOrFolder(
        @ToolParam(description = "Source file or folder path relative to /storage/emulated/0 or absolute path.") sourcePath: String,
        @ToolParam(description = "Destination path or existing target folder relative to /storage/emulated/0.") destinationPath: String
    ): Map<String, Any> {
        onToolLog("Tool: copy ($sourcePath -> $destinationPath)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val src = resolveStoragePath(sourcePath)
            if (!src.exists()) {
                return mapOf("status" to "error", "message" to "Source not found: ${src.absolutePath}")
            }
            val rawDest = resolveStoragePath(destinationPath)
            val target = if (rawDest.exists() && rawDest.isDirectory) {
                File(rawDest, src.name)
            } else {
                rawDest
            }
            if (src.isDirectory && target.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
                return mapOf("status" to "error", "message" to "Cannot copy a folder into itself")
            }
            target.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val copied = src.copyRecursively(target, overwrite = false)
            if (copied) {
                mapOf("status" to "ok", "from" to src.absolutePath, "to" to target.absolutePath)
            } else {
                mapOf("status" to "error", "message" to "Failed to copy to ${target.absolutePath}")
            }
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "copy failed"))
        }
    }

    @Tool(description = "Read a UTF-8 text file (Markdown, txt, json, code, etc.) from Android internal storage.")
    fun readTextFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 (e.g. 'Documents/todo.md') or absolute path.") path: String,
        @ToolParam(description = "Maximum characters to return (default 8000, max 20000).") maxChars: Int
    ): Map<String, Any> {
        onToolLog("Tool: readTextFile ($path)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val file = resolveStoragePath(path)
            if (!file.exists() || !file.isFile) {
                return mapOf("status" to "error", "message" to "File not found: ${file.absolutePath}")
            }
            val limit = if (maxChars in 1..20000) maxChars else 8000
            val fullText = file.readText(Charsets.UTF_8)
            val truncated = fullText.length > limit
            mapOf(
                "status" to "ok",
                "path" to file.absolutePath,
                "totalChars" to fullText.length,
                "truncated" to truncated,
                "content" to if (truncated) fullText.take(limit) else fullText
            )
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "read failed"))
        }
    }

    @Tool(description = "Create, overwrite, or append to a UTF-8 text file in Android internal storage (/storage/emulated/0). Parent folders are created automatically.")
    fun writeTextFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 (e.g. 'Documents/notes/idea.md') or absolute path.") path: String,
        @ToolParam(description = "Text content to write.") content: String,
        @ToolParam(description = "If true, append to the end of the file; if false, overwrite.") append: Boolean
    ): Map<String, Any> {
        onToolLog("Tool: writeTextFile ($path, append=$append)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val file = resolveStoragePath(path)
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            if (append) {
                file.appendText(content, Charsets.UTF_8)
            } else {
                file.writeText(content, Charsets.UTF_8)
            }
            mapOf(
                "status" to "ok",
                "path" to file.absolutePath,
                "bytes" to file.length(),
                "mode" to if (append) "append" else "overwrite"
            )
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "write failed"))
        }
    }

    @Tool(description = "Search for files or folders by name substring in Android internal storage.")
    fun searchFiles(
        @ToolParam(description = "Starting directory relative to /storage/emulated/0 (e.g. '' or 'Documents').") directory: String,
        @ToolParam(description = "Case-insensitive filename substring to search for.") query: String
    ): Map<String, Any> {
        onToolLog("Tool: searchFiles ($directory, q=$query)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val root = resolveStoragePath(directory)
            if (!root.exists() || !root.isDirectory) {
                return mapOf("status" to "error", "message" to "Directory not found: ${root.absolutePath}")
            }
            val needle = query.trim().lowercase(Locale.ROOT)
            val matches = mutableListOf<String>()
            val queue = ArrayDeque<Pair<File, Int>>()
            queue.add(root to 0)
            var visited = 0
            while (queue.isNotEmpty() && matches.size < 40 && visited < 2000) {
                val (current, depth) = queue.removeFirst()
                visited++
                val children = current.listFiles() ?: continue
                for (child in children) {
                    if (child.name == "Android" && depth == 0) continue
                    if (child.name.lowercase(Locale.ROOT).contains(needle)) {
                        matches.add(child.absolutePath.removePrefix(storageRoot.absolutePath).removePrefix("/"))
                        if (matches.size >= 40) break
                    }
                    if (child.isDirectory && depth < 5) {
                        queue.add(child to depth + 1)
                    }
                }
            }
            mapOf("status" to "ok", "count" to matches.size, "matches" to matches)
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "search failed"))
        }
    }

    @Tool(description = "Delete a single file or empty directory in Android internal storage.")
    fun deleteFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 or absolute path.") path: String
    ): Map<String, Any> {
        onToolLog("Tool: deleteFile ($path)")
        if (!hasStorageAccess()) return permissionDeniedResult()
        return try {
            val target = resolveStoragePath(path)
            if (target.canonicalFile == storageRoot.canonicalFile) {
                return mapOf("status" to "error", "message" to "Refusing to delete storage root")
            }
            if (!target.exists()) {
                return mapOf("status" to "error", "message" to "Not found: ${target.absolutePath}")
            }
            val deleted = target.delete()
            mapOf("status" to if (deleted) "ok" else "error", "path" to target.absolutePath)
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "delete failed"))
        }
    }

    @Tool(description = "Copy text to the Android system clipboard.")
    fun copyToClipboard(
        @ToolParam(description = "Text to copy into the clipboard.") text: String
    ): Map<String, Any> {
        onToolLog("Tool: copyToClipboard (${text.take(32)})")
        val latch = CountDownLatch(1)
        val err = AtomicReference<String?>(null)
        mainHandler.post {
            try {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MonolithAgent", text))
            } catch (t: Throwable) {
                err.set(t.message)
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return if (err.get() == null) {
            mapOf("status" to "ok", "length" to text.length)
        } else {
            mapOf("status" to "error", "message" to (err.get() ?: "unknown"))
        }
    }

    @Tool(description = "Read the current plain text from the Android system clipboard.")
    fun readClipboard(): Map<String, Any> {
        onToolLog("Tool: readClipboard")
        val latch = CountDownLatch(1)
        val result = AtomicReference("")
        mainHandler.post {
            try {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    result.set(clip.getItemAt(0).coerceToText(appContext)?.toString().orEmpty())
                }
            } catch (_: Throwable) {
                // Ignore background clipboard restriction errors
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return mapOf("status" to "ok", "text" to result.get())
    }

    @Tool(description = "Open an https URL in the default Android browser.")
    fun openUrl(
        @ToolParam(description = "Full https:// URL to open.") url: String
    ): Map<String, Any> {
        onToolLog("Tool: openUrl ($url)")
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return mapOf("status" to "error", "message" to "URL must start with http:// or https://")
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            mapOf("status" to "ok", "url" to url)
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "intent failed"))
        }
    }

    @Tool(description = "Run a command inside Termux via RUN_COMMAND intent (requires Termux allow-external-apps=true). Do NOT use Termux for normal file/folder operations; use native storage tools instead.")
    fun runTermuxCommand(
        @ToolParam(description = "Absolute executable path inside Termux, e.g. /data/data/com.termux/files/usr/bin/bash") commandPath: String,
        @ToolParam(description = "Comma-separated command arguments, e.g. -c,date") argumentsCsv: String
    ): Map<String, Any> {
        onToolLog("Tool: runTermuxCommand ($commandPath)")
        return try {
            val args = if (argumentsCsv.isBlank()) emptyArray() else argumentsCsv.split(",").map { it.trim() }.toTypedArray()
            val intent = Intent("com.termux.RUN_COMMAND").apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                putExtra("com.termux.RUN_COMMAND_PATH", commandPath)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            }
            appContext.startService(intent)
            mapOf("status" to "dispatched", "commandPath" to commandPath)
        } catch (t: Throwable) {
            mapOf("status" to "error", "message" to (t.message ?: "Termux launch failed"))
        }
    }
}
