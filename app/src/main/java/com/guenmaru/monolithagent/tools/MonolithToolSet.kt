package com.guenmaru.monolithagent.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import com.guenmaru.monolithagent.data.AppSettingsRepository
import com.guenmaru.monolithagent.model.ModelPaths
import com.guenmaru.monolithagent.rag.LocalRagManager
import kotlinx.coroutines.runBlocking
import android.util.Xml
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Factory that builds ONLY the enabled individual ToolSet wrappers so disabled tools
 * consume zero tokens in LiteRT-LM's prompt context.
 */
object MonolithToolRegistry {
    fun buildEnabledTools(
        appContext: Context,
        enabledToolIds: Set<String>,
        onToolLog: (String) -> Unit = {}
    ): List<ToolSet> {
        val core = MonolithToolCore(appContext, onToolLog)
        val result = mutableListOf<ToolSet>()
        if ("webSearch" in enabledToolIds) result += WebSearchTool(core)
        if ("fetchWebPage" in enabledToolIds) result += FetchWebPageTool(core)
        if ("listFiles" in enabledToolIds) result += ListFilesTool(core)
        if ("createDirectory" in enabledToolIds) result += CreateDirectoryTool(core)
        if ("moveFileOrFolder" in enabledToolIds) result += MoveFileTool(core)
        if ("moveMultiple" in enabledToolIds) result += MoveMultipleTool(core)
        if ("copyFileOrFolder" in enabledToolIds) result += CopyFileTool(core)
        if ("readTextFile" in enabledToolIds) result += ReadTextFileTool(core)
        if ("writeTextFile" in enabledToolIds) result += WriteTextFileTool(core)
        if ("searchFiles" in enabledToolIds) result += SearchFilesTool(core)
        if ("deleteFile" in enabledToolIds) result += DeleteFileTool(core)
        if ("copyToClipboard" in enabledToolIds) result += CopyClipboardTool(core)
        if ("readClipboard" in enabledToolIds) result += ReadClipboardTool(core)
        if ("openUrl" in enabledToolIds) result += OpenUrlTool(core)
        if ("runShell" in enabledToolIds) result += ShellTool(core)
        if ("runTermuxCommand" in enabledToolIds) result += TermuxTool(core)
        if ("searchMemory" in enabledToolIds) result += SearchMemoryTool(core)
        return result
    }
}

class SearchMemoryTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Semantic search across the user's saved local memory and archived logs (EmbeddingGemma 2 RAG). Call ONLY when personal notes, past conversations, projects, or saved preferences are needed.")
    fun searchMemory(
        @ToolParam(description = "Concise semantic search query.") query: String,
        @ToolParam(description = "Maximum number of relevant chunks to return (1 to 6, default 4).") topK: Int = 4
    ): Map<String, Any> = core.searchMemory(query, topK)
}

class WebSearchTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Search the web and latest news (Google News RSS + DuckDuckGo). Returns concrete dated headlines, sources, URLs, and snippets.")
    fun webSearch(
        @ToolParam(description = "Concise search keywords (avoid filler words like まとめ).") query: String,
        @ToolParam(description = "Maximum number of results to return (1 to 8, default 5).") maxResults: Int = 5
    ): Map<String, Any> = core.webSearch(query, maxResults)
}

class FetchWebPageTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Fetch and extract readable plain text from an https:// web page URL.")
    fun fetchWebPage(
        @ToolParam(description = "Full https:// URL to read.") url: String,
        @ToolParam(description = "Maximum characters to return (default 4000, max 10000).") maxChars: Int = 4000
    ): Map<String, Any> = core.fetchWebPage(url, maxChars)
}

class ListFilesTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "List files and folders in Android internal storage (/storage/emulated/0). Pass empty string or relative path like 'Documents' or 'Download'.")
    fun listFiles(
        @ToolParam(description = "Relative path from internal storage root (e.g. '', 'Documents', 'Download') or absolute path.") path: String = ""
    ): Map<String, Any> = core.listFiles(path)
}

class CreateDirectoryTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Create a new directory (and any missing parent directories) in Android internal storage (/storage/emulated/0).")
    fun createDirectory(
        @ToolParam(description = "Relative path from /storage/emulated/0 (e.g. 'Documents/Archives') or absolute path.") path: String
    ): Map<String, Any> = core.createDirectory(path)
}

class MoveFileTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Move or rename a single file or folder in Android internal storage (/storage/emulated/0). Safe to retry (returns already_moved if already at destination).")
    fun moveFileOrFolder(
        @ToolParam(description = "Source file or folder path relative to /storage/emulated/0.") sourcePath: String,
        @ToolParam(description = "Destination path or existing target folder relative to /storage/emulated/0.") destinationPath: String
    ): Map<String, Any> = core.moveFileOrFolder(sourcePath, destinationPath)
}

class MoveMultipleTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Move multiple files or folders into one destination directory in a single call. Prefer this when moving 2 or more items.")
    fun moveMultiple(
        @ToolParam(description = "Comma-separated source paths relative to /storage/emulated/0.") sourcePathsCsv: String,
        @ToolParam(description = "Destination directory relative to /storage/emulated/0. Created automatically if missing.") destinationDir: String
    ): Map<String, Any> = core.moveMultiple(sourcePathsCsv, destinationDir)
}

class CopyFileTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Copy a file or folder recursively in Android internal storage (/storage/emulated/0).")
    fun copyFileOrFolder(
        @ToolParam(description = "Source file or folder path relative to /storage/emulated/0.") sourcePath: String,
        @ToolParam(description = "Destination path or existing target folder relative to /storage/emulated/0.") destinationPath: String
    ): Map<String, Any> = core.copyFileOrFolder(sourcePath, destinationPath)
}

class ReadTextFileTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Read a UTF-8 text file (Markdown, txt, json, code, etc.) from Android internal storage.")
    fun readTextFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 or absolute path.") path: String,
        @ToolParam(description = "Maximum characters to return (default 8000, max 20000).") maxChars: Int = 8000
    ): Map<String, Any> = core.readTextFile(path, maxChars)
}

class WriteTextFileTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Create, overwrite, or append to a UTF-8 text file in Android internal storage (/storage/emulated/0).")
    fun writeTextFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 or absolute path.") path: String,
        @ToolParam(description = "Text content to write.") content: String,
        @ToolParam(description = "If true, append to the end of the file; if false, overwrite.") append: Boolean = false
    ): Map<String, Any> = core.writeTextFile(path, content, append)
}

class SearchFilesTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Search for files or folders by name substring in Android internal storage.")
    fun searchFiles(
        @ToolParam(description = "Starting directory relative to /storage/emulated/0 (e.g. '' or 'Documents').") directory: String,
        @ToolParam(description = "Case-insensitive filename substring to search for.") query: String
    ): Map<String, Any> = core.searchFiles(directory, query)
}

class DeleteFileTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Delete a single file or empty directory in Android internal storage.")
    fun deleteFile(
        @ToolParam(description = "Relative path from /storage/emulated/0 or absolute path.") path: String
    ): Map<String, Any> = core.deleteFile(path)
}

class CopyClipboardTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Copy text to the Android system clipboard.")
    fun copyToClipboard(
        @ToolParam(description = "Text to copy into the clipboard.") text: String
    ): Map<String, Any> = core.copyToClipboard(text)
}

class ReadClipboardTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Read the current plain text from the Android system clipboard.")
    fun readClipboard(): Map<String, Any> = core.readClipboard()
}

class OpenUrlTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Open an https URL in the default Android browser.")
    fun openUrl(
        @ToolParam(description = "Full https:// URL to open.") url: String
    ): Map<String, Any> = core.openUrl(url)
}

class ShellTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Run a shell command (/system/bin/sh) with working directory /storage/emulated/0 and return stdout, stderr, and exitCode. Use for mv, cp, mkdir -p, find, rm, grep, ls, wc. Tip: when using find under /storage/emulated/0, append 2>/dev/null to ignore Android/data permission warnings, and pipe long outputs to wc -l or head -n 50.")
    fun runShell(
        @ToolParam(description = "Shell command to execute in /storage/emulated/0, e.g. 'mkdir -p Pictures && mv Download/*.png Pictures/'.") command: String
    ): Map<String, Any> = core.runShell(command)
}

class TermuxTool(private val core: MonolithToolCore) : ToolSet {
    @Tool(description = "Run a bash command inside Termux and return stdout, stderr, and exitCode (requires Termux permission and allow-external-apps=true). Pass the full bash command string in commandPath, e.g. '~/bin/gh-ops.sh apply-latest'.")
    fun runTermuxCommand(
        @ToolParam(description = "Full bash command string to execute in Termux (e.g. '~/bin/gh-ops.sh apply-latest' or 'git status').") commandPath: String
    ): Map<String, Any> = core.runTermuxCommand(commandPath, "")
}

/**
 * Shared implementation for all local & web tools.
 */
class MonolithToolCore(
    private val appContext: Context,
    private val onToolLog: (String) -> Unit = {}
) {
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

    // ---- Web Search (Google News RSS for news/fresh queries + DuckDuckGo + Wikipedia JP) ----
    fun searchMemory(query: String, topK: Int = 4): Map<String, Any> {
        val q = query.trim()
        if (q.isEmpty()) return mapOf("status" to "error", "message" to "Empty query")
        val limit = topK.coerceIn(1, 6)
        return try {
            val inv = ModelPaths.scan(appContext)
            val embFile = inv.embeddingModelFile
            if (embFile == null || !embFile.exists()) {
                onToolLog("searchMemory($q) -> 未配置")
                return mapOf("status" to "error", "message" to "EmbeddingGemma 2 model not found")
            }
            val settings = AppSettingsRepository(appContext).load()
            val rag = LocalRagManager.getShared(appContext)
            val res = runBlocking {
                rag.retrieveContext(
                    modelFile = embFile,
                    query = q,
                    folderPaths = listOf(settings.memoryFolderPath, settings.archiveFolderPath),
                    topK = limit,
                    minScore = 0.34f,
                    maxTotalChars = 2200
                )
            }
            if (res.hitCount == 0 || res.contextBlock.isBlank()) {
                onToolLog("searchMemory($q) -> 0件")
                mapOf("status" to "ok", "hits" to 0, "message" to "No relevant memory found.")
            } else {
                onToolLog("searchMemory($q) -> ${res.hitCount}件 (${res.topFiles.joinToString(", ")})")
                mapOf("status" to "ok", "hits" to res.hitCount, "files" to res.topFiles, "context" to res.contextBlock)
            }
        } catch (t: Throwable) {
            onToolLog("searchMemory($q) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "RAG search failed"))
        }
    }

    fun webSearch(query: String, maxResults: Int): Map<String, Any> {
        val q = query.trim()
        if (q.isEmpty()) return mapOf("status" to "error", "message" to "Empty query")
        val limit = maxResults.coerceIn(1, 8)
        val lower = q.lowercase(Locale.US)
        val wantsFreshNews = listOf("ニュース", "最新", "速報", "今日", "今週", "動向", "news", "latest", "today", "recent")
            .any { lower.contains(it) }

        return try {
            if (wantsFreshNews) {
                val newsQuery = q
                    .replace(Regex("(まとめ|一覧|教えて|について|に関する)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .ifBlank { q }
                val newsResults = searchGoogleNewsRss(newsQuery, limit)
                if (newsResults.isNotEmpty()) {
                    onToolLog("webSearch($q) -> News (${newsResults.size} hits)")
                    return mapOf(
                        "status" to "ok",
                        "source" to "google_news_rss",
                        "query" to newsQuery,
                        "note" to "具体的な記事タイトル・日付・媒体名を挙げて箇条書きで要約してください。",
                        "results" to newsResults
                    )
                }
            }

            val ddgResults = searchDuckDuckGo(q, limit, freshOnly = wantsFreshNews)
            if (ddgResults.isNotEmpty()) {
                onToolLog("webSearch($q) -> Web (${ddgResults.size} hits)")
                mapOf(
                    "status" to "ok",
                    "source" to "duckduckgo",
                    "query" to q,
                    "note" to "検索結果の具体的なタイトルと内容をもとに回答してください。",
                    "results" to ddgResults
                )
            } else {
                val newsFallback = searchGoogleNewsRss(q, limit)
                if (newsFallback.isNotEmpty()) {
                    onToolLog("webSearch($q) -> News (${newsFallback.size} hits)")
                    mapOf("status" to "ok", "source" to "google_news_rss", "query" to q, "results" to newsFallback)
                } else {
                    val wikiResults = searchWikipedia(q, limit)
                    onToolLog("webSearch($q) -> Wiki (${wikiResults.size} hits)")
                    mapOf("status" to "ok", "source" to "wikipedia", "query" to q, "results" to wikiResults)
                }
            }
        } catch (t: Throwable) {
            onToolLog("webSearch($q) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "web search failed"))
        }
    }

    fun fetchWebPage(url: String, maxChars: Int): Map<String, Any> {
        val target = url.trim()
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            return mapOf("status" to "error", "message" to "URL must start with http:// or https://")
        }
        val cap = maxChars.coerceIn(500, 10000)
        return try {
            val html = fetchHttpText(target)
            if (html.isBlank()) {
                onToolLog("fetchWebPage -> empty")
                return mapOf("status" to "error", "message" to "Empty response")
            }
            val cleaned = html
                .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
                .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
                .replace(Regex("<noscript[^>]*>.*?</noscript>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
                .replace(Regex("<[^>]+>"), " ")
            val text = unescapeHtml(cleaned).replace(Regex("\\s+"), " ").trim()
            val snippet = text.take(cap)
            onToolLog("fetchWebPage -> OK (${snippet.length} chars)")
            mapOf(
                "status" to "ok",
                "url" to target,
                "truncated" to (text.length > cap),
                "content" to snippet
            )
        } catch (t: Throwable) {
            onToolLog("fetchWebPage -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "fetch failed"))
        }
    }

    private fun searchGoogleNewsRss(query: String, limit: Int): List<Map<String, String>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val xml = fetchHttpText("https://news.google.com/rss/search?q=$encoded&hl=ja&gl=JP&ceid=JP:ja")
        if (xml.isBlank()) return emptyList()

        val items = mutableListOf<Triple<Long, Map<String, String>, Int>>()
        val rfcFmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        val outFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN)

        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            var inItem = false
            var title = ""
            var link = ""
            var pubDate = ""
            var source = ""
            var idx = 0

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "item" -> {
                                inItem = true
                                title = ""; link = ""; pubDate = ""; source = ""
                            }
                            "title" -> if (inItem) title = parser.nextText().trim()
                            "link" -> if (inItem) link = parser.nextText().trim()
                            "pubDate" -> if (inItem) pubDate = parser.nextText().trim()
                            "source" -> if (inItem) source = parser.nextText().trim()
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "item" && inItem) {
                            inItem = false
                            if (title.isNotBlank()) {
                                val parsedTime = runCatching { rfcFmt.parse(pubDate)?.time ?: 0L }.getOrDefault(0L)
                                val displayDate = if (parsedTime > 0L) outFmt.format(Date(parsedTime)) else pubDate
                                val entry = mapOf(
                                    "title" to title,
                                    "published" to displayDate,
                                    "source" to source,
                                    "url" to link
                                )
                                items += Triple(parsedTime, entry, idx++)
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        }

        return items
            .sortedByDescending { it.first }
            .take(limit)
            .map { it.second }
    }

    private fun fetchHttpText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 9000
            readTimeout = 10000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "ja,en-US;q=0.9,en;q=0.8")
        }
        return try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            if (stream == null) "" else BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun searchDuckDuckGo(query: String, limit: Int, freshOnly: Boolean = false): List<Map<String, String>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val freshParam = if (freshOnly) "&df=m" else ""
        val html = fetchHttpText("https://html.duckduckgo.com/html/?q=$encoded&kl=jp-jp$freshParam")
        if (html.isBlank()) return emptyList()

        val linkRegex = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val snippetRegex = Regex("""<(?:a|div)[^>]*class="result__snippet"[^>]*>(.*?)</(?:a|div)>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()
        val results = mutableListOf<Map<String, String>>()

        for (i in 0 until minOf(links.size, limit)) {
            val rawUrl = unescapeHtml(links[i].groupValues[1])
            val cleanUrl = extractDdgTargetUrl(rawUrl)
            val title = stripTags(links[i].groupValues[2])
            val snippet = if (i < snippets.size) stripTags(snippets[i].groupValues[1]) else ""
            if (title.isNotBlank()) {
                results += mapOf(
                    "title" to title,
                    "url" to cleanUrl,
                    "snippet" to snippet.take(360)
                )
            }
        }
        return results
    }

    private fun searchWikipedia(query: String, limit: Int): List<Map<String, String>> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val json = fetchHttpText("https://ja.wikipedia.org/w/api.php?action=opensearch&search=$encoded&limit=$limit&format=json")
        if (json.isBlank()) return emptyList()
        val arr = JSONArray(json)
        if (arr.length() < 4) return emptyList()
        val titles = arr.getJSONArray(1)
        val descs = arr.getJSONArray(2)
        val urls = arr.getJSONArray(3)
        val out = mutableListOf<Map<String, String>>()
        for (i in 0 until titles.length()) {
            out += mapOf(
                "title" to titles.optString(i),
                "url" to urls.optString(i),
                "snippet" to descs.optString(i)
            )
        }
        return out
    }

    private fun extractDdgTargetUrl(raw: String): String {
        val uddg = Regex("""uddg=([^&]+)""").find(raw)?.groupValues?.get(1)
        if (uddg != null) {
            return runCatching { java.net.URLDecoder.decode(uddg, "UTF-8") }.getOrDefault(raw)
        }
        return if (raw.startsWith("//")) "https:$raw" else raw
    }

    private fun stripTags(html: String): String {
        return unescapeHtml(html.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun unescapeHtml(s: String): String {
        return s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
    }

    // ---- Storage & System Tools ----
    fun listFiles(path: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("listFiles($path) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val dir = resolveStoragePath(path)
            if (!dir.exists()) {
                onToolLog("listFiles($path) -> ERR: not found")
                return mapOf("status" to "error", "message" to "Directory not found: ${dir.absolutePath}")
            }
            if (!dir.isDirectory) {
                onToolLog("listFiles($path) -> ERR: not dir")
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
            onToolLog("listFiles($path) -> OK (${entries.size} items)")
            mapOf("status" to "ok", "path" to dir.absolutePath, "count" to entries.size, "entries" to entries)
        } catch (t: Throwable) {
            onToolLog("listFiles($path) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "list failed"))
        }
    }

    fun createDirectory(path: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("createDirectory($path) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val dir = resolveStoragePath(path)
            if (dir.exists()) {
                return if (dir.isDirectory) {
                    onToolLog("createDirectory($path) -> OK (exists)")
                    mapOf("status" to "ok", "alreadyExisted" to true, "path" to dir.absolutePath)
                } else {
                    onToolLog("createDirectory($path) -> ERR: file exists")
                    mapOf("status" to "error", "message" to "A file with the same name already exists: ${dir.absolutePath}")
                }
            }
            val created = dir.mkdirs()
            onToolLog("createDirectory($path) -> ${if (created) "OK" else "ERR"}")
            if (created) mapOf("status" to "ok", "alreadyExisted" to false, "path" to dir.absolutePath)
            else mapOf("status" to "error", "message" to "Failed to create directory: ${dir.absolutePath}")
        } catch (t: Throwable) {
            onToolLog("createDirectory($path) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "mkdir failed"))
        }
    }

    private fun moveSingleInternal(sourcePath: String, destinationPath: String): Map<String, Any> {
        val src = resolveStoragePath(sourcePath)
        val rawDest = resolveStoragePath(destinationPath)
        val target = if (rawDest.exists() && rawDest.isDirectory) File(rawDest, src.name) else rawDest

        if (!src.exists()) {
            if (target.exists()) {
                return mapOf("status" to "already_moved", "from" to src.absolutePath, "to" to target.absolutePath)
            }
            return mapOf("status" to "error", "message" to "Source not found: ${src.absolutePath}")
        }
        if (src.canonicalFile == storageRoot.canonicalFile) {
            return mapOf("status" to "error", "message" to "Refusing to move storage root")
        }
        if (src.canonicalFile == target.canonicalFile) {
            return mapOf("status" to "already_moved", "from" to src.absolutePath, "to" to target.absolutePath)
        }
        if (src.isDirectory && target.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
            return mapOf("status" to "error", "message" to "Cannot move a folder into itself")
        }
        if (target.exists()) {
            return mapOf("status" to "error", "message" to "Destination already exists: ${target.absolutePath}")
        }

        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val moved = src.renameTo(target) || run {
            val copied = src.copyRecursively(target, overwrite = false)
            if (copied) src.deleteRecursively() else false
        }
        return if (moved) mapOf("status" to "ok", "from" to src.absolutePath, "to" to target.absolutePath)
        else mapOf("status" to "error", "message" to "Failed to move ${src.absolutePath} to ${target.absolutePath}")
    }

    fun moveFileOrFolder(sourcePath: String, destinationPath: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("move($sourcePath -> $destinationPath) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val res = moveSingleInternal(sourcePath, destinationPath)
            onToolLog("move($sourcePath -> $destinationPath) -> ${res["status"]}")
            res
        } catch (t: Throwable) {
            onToolLog("move($sourcePath -> $destinationPath) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "move failed"))
        }
    }

    fun moveMultiple(sourcePathsCsv: String, destinationDir: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("moveMultiple -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val destDirFile = resolveStoragePath(destinationDir)
            if (!destDirFile.exists()) destDirFile.mkdirs()
            val items = sourcePathsCsv.split(",", "、", "\n").map { it.trim() }.filter { it.isNotEmpty() }
            val succeeded = mutableListOf<String>()
            val alreadyMoved = mutableListOf<String>()
            val failed = mutableListOf<Map<String, String>>()
            for (item in items) {
                val r = moveSingleInternal(item, destDirFile.absolutePath)
                when (r["status"]) {
                    "ok" -> succeeded.add(item)
                    "already_moved" -> alreadyMoved.add(item)
                    else -> failed.add(mapOf("path" to item, "error" to (r["message"]?.toString() ?: "failed")))
                }
            }
            onToolLog("moveMultiple(${items.size} -> $destinationDir) -> ok:${succeeded.size}, already:${alreadyMoved.size}, err:${failed.size}")
            mapOf(
                "status" to if (failed.isEmpty()) "ok" else "partial",
                "destination" to destDirFile.absolutePath,
                "moved" to succeeded,
                "alreadyMoved" to alreadyMoved,
                "failed" to failed
            )
        } catch (t: Throwable) {
            onToolLog("moveMultiple -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "batch move failed"))
        }
    }

    fun copyFileOrFolder(sourcePath: String, destinationPath: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("copy($sourcePath -> $destinationPath) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val src = resolveStoragePath(sourcePath)
            if (!src.exists()) {
                onToolLog("copy($sourcePath) -> ERR: not found")
                return mapOf("status" to "error", "message" to "Source not found: ${src.absolutePath}")
            }
            val rawDest = resolveStoragePath(destinationPath)
            val target = if (rawDest.exists() && rawDest.isDirectory) File(rawDest, src.name) else rawDest
            if (src.isDirectory && target.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
                return mapOf("status" to "error", "message" to "Cannot copy a folder into itself")
            }
            target.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val copied = src.copyRecursively(target, overwrite = false)
            onToolLog("copy($sourcePath -> $destinationPath) -> ${if (copied) "OK" else "ERR"}")
            if (copied) mapOf("status" to "ok", "from" to src.absolutePath, "to" to target.absolutePath)
            else mapOf("status" to "error", "message" to "Failed to copy to ${target.absolutePath}")
        } catch (t: Throwable) {
            onToolLog("copy($sourcePath) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "copy failed"))
        }
    }

    fun readTextFile(path: String, maxChars: Int): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("readTextFile($path) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val file = resolveStoragePath(path)
            if (!file.exists() || !file.isFile) {
                onToolLog("readTextFile($path) -> ERR: not found")
                return mapOf("status" to "error", "message" to "File not found: ${file.absolutePath}")
            }
            val limit = if (maxChars in 1..20000) maxChars else 8000
            val fullText = file.readText(Charsets.UTF_8)
            val truncated = fullText.length > limit
            onToolLog("readTextFile($path) -> OK (${fullText.length} chars)")
            mapOf(
                "status" to "ok",
                "path" to file.absolutePath,
                "totalChars" to fullText.length,
                "truncated" to truncated,
                "content" to if (truncated) fullText.take(limit) else fullText
            )
        } catch (t: Throwable) {
            onToolLog("readTextFile($path) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "read failed"))
        }
    }

    fun writeTextFile(path: String, content: String, append: Boolean): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("writeTextFile($path) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val file = resolveStoragePath(path)
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            if (append) file.appendText(content, Charsets.UTF_8) else file.writeText(content, Charsets.UTF_8)
            onToolLog("writeTextFile($path) -> OK (${file.length()} bytes)")
            mapOf("status" to "ok", "path" to file.absolutePath, "bytes" to file.length(), "mode" to if (append) "append" else "overwrite")
        } catch (t: Throwable) {
            onToolLog("writeTextFile($path) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "write failed"))
        }
    }

    fun searchFiles(directory: String, query: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("searchFiles($directory, $query) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val root = resolveStoragePath(directory)
            if (!root.exists() || !root.isDirectory) {
                onToolLog("searchFiles($directory) -> ERR: not found")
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
                    if (child.isDirectory && depth < 5) queue.add(child to depth + 1)
                }
            }
            onToolLog("searchFiles($directory, $query) -> OK (${matches.size} hits)")
            mapOf("status" to "ok", "count" to matches.size, "matches" to matches)
        } catch (t: Throwable) {
            onToolLog("searchFiles($directory) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "search failed"))
        }
    }

    fun deleteFile(path: String): Map<String, Any> {
        if (!hasStorageAccess()) {
            onToolLog("deleteFile($path) -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val target = resolveStoragePath(path)
            if (target.canonicalFile == storageRoot.canonicalFile) {
                return mapOf("status" to "error", "message" to "Refusing to delete storage root")
            }
            if (!target.exists()) {
                onToolLog("deleteFile($path) -> ERR: not found")
                return mapOf("status" to "error", "message" to "Not found: ${target.absolutePath}")
            }
            val deleted = target.delete()
            onToolLog("deleteFile($path) -> ${if (deleted) "OK" else "ERR"}")
            mapOf("status" to if (deleted) "ok" else "error", "path" to target.absolutePath)
        } catch (t: Throwable) {
            onToolLog("deleteFile($path) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "delete failed"))
        }
    }

    fun copyToClipboard(text: String): Map<String, Any> {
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
        val ok = err.get() == null
        onToolLog("copyToClipboard(${text.take(24)}) -> ${if (ok) "OK" else "ERR"}")
        return if (ok) mapOf("status" to "ok", "length" to text.length)
        else mapOf("status" to "error", "message" to (err.get() ?: "unknown"))
    }

    fun readClipboard(): Map<String, Any> {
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
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        onToolLog("readClipboard() -> OK (${result.get().length} chars)")
        return mapOf("status" to "ok", "text" to result.get())
    }

    fun openUrl(url: String): Map<String, Any> {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return mapOf("status" to "error", "message" to "URL must start with http:// or https://")
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            onToolLog("openUrl($url) -> OK")
            mapOf("status" to "ok", "url" to url)
        } catch (t: Throwable) {
            onToolLog("openUrl($url) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "intent failed"))
        }
    }

    fun runShell(command: String): Map<String, Any> {
        val cmd = command.trim()
        if (cmd.isEmpty()) return mapOf("status" to "error", "message" to "command is empty")
        if (!hasStorageAccess()) {
            onToolLog("runShell -> PERMISSION_REQUIRED")
            return permissionDeniedResult()
        }
        return try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", cmd).apply {
                directory(storageRoot)
            }
            val proc = pb.start()
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread {
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                        val buf = CharArray(2048)
                        while (true) {
                            val n = r.read(buf)
                            if (n <= 0) break
                            if (outBuf.length < 8000) outBuf.append(buf, 0, n)
                        }
                    }
                }
            }.apply { start() }
            val tErr = Thread {
                runCatching {
                    proc.errorStream.bufferedReader(Charsets.UTF_8).use { r ->
                        val buf = CharArray(2048)
                        while (true) {
                            val n = r.read(buf)
                            if (n <= 0) break
                            if (errBuf.length < 4000) errBuf.append(buf, 0, n)
                        }
                    }
                }
            }.apply { start() }

            val finished = proc.waitFor(20, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                tOut.join(500)
                tErr.join(500)
                onToolLog("runShell(${cmd.take(36)}) -> TIMEOUT")
                return mapOf(
                    "status" to "timeout",
                    "exitCode" to -1,
                    "stdout" to outBuf.toString().take(6000),
                    "stderr" to "Command timed out after 20s"
                )
            }
            tOut.join(1000)
            tErr.join(1000)
            val exitCode = proc.exitValue()
            val stdout = outBuf.toString().take(6000)
            val stderr = errBuf.toString().take(3000)
            val onlyPermWarnings = exitCode == 1 &&
                stdout.isNotBlank() &&
                stderr.isNotBlank() &&
                stderr.lines().filter { it.isNotBlank() }.all {
                    it.contains("Permission denied", ignoreCase = true)
                }
            onToolLog("runShell(${cmd.take(36)}) -> exit=$exitCode" + if (onlyPermWarnings) " (partial ok)" else "")
            if (onlyPermWarnings) {
                mapOf(
                    "status" to "ok",
                    "exitCode" to exitCode,
                    "stdout" to stdout,
                    "note" to "Restricted Android subdirectories (e.g. Android/data, Android/obb) were skipped due to permissions; stdout contains all accessible matches."
                )
            } else {
                mapOf(
                    "status" to if (exitCode == 0) "ok" else "error",
                    "exitCode" to exitCode,
                    "stdout" to stdout,
                    "stderr" to stderr
                )
            }
        } catch (t: Throwable) {
            onToolLog("runShell -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "shell execution failed"))
        }
    }

    fun runTermuxCommand(commandPath: String, argumentsCsv: String): Map<String, Any> {
        val rawPath = commandPath.trim()
        if (rawPath.isEmpty()) {
            return mapOf("status" to "error", "message" to "commandPath is empty")
        }
        val (execPath, args) = if (rawPath.startsWith("/")) {
            val parsedArgs = if (argumentsCsv.isBlank()) {
                emptyArray()
            } else {
                argumentsCsv.split(",").map { it.trim() }.toTypedArray()
            }
            rawPath to parsedArgs
        } else {
            val fullCmd = if (argumentsCsv.isBlank()) rawPath else "$rawPath $argumentsCsv"
            "/data/data/com.termux/files/usr/bin/bash" to arrayOf("-lc", fullCmd)
        }

        val reqId = (System.nanoTime() and 0x7FFFFFFF).toInt()
        val resultAction = "com.guenmaru.monolithagent.TERMUX_RESULT_$reqId"
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Map<String, Any>?>(null)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, resIntent: Intent?) {
                val bundle = resIntent?.getBundleExtra("result")
                if (bundle != null) {
                    val stdout = bundle.getString("stdout", "").orEmpty().take(6000)
                    val stderr = bundle.getString("stderr", "").orEmpty().take(3000)
                    val exitCode = bundle.getInt("exitCode", -1)
                    val errCode = bundle.getInt("err", 0)
                    val errMsg = bundle.getString("errmsg", "").orEmpty()
                    val status = when {
                        errCode != 0 || errMsg.isNotBlank() -> "error"
                        exitCode == 0 -> "ok"
                        else -> "error"
                    }
                    resultRef.set(
                        buildMap {
                            put("status", status)
                            put("exitCode", exitCode)
                            put("stdout", stdout)
                            put("stderr", stderr)
                            if (errMsg.isNotBlank()) put("message", errMsg)
                        }
                    )
                } else {
                    resultRef.set(mapOf("status" to "ok", "message" to "Completed (no result bundle)"))
                }
                latch.countDown()
            }
        }

        return try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(resultAction),
                ContextCompat.RECEIVER_EXPORTED
            )
            val callbackIntent = Intent(resultAction).setPackage(appContext.packageName)
            val piFlags = PendingIntent.FLAG_ONE_SHOT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(appContext, reqId, callbackIntent, piFlags)

            val intent = Intent("com.termux.RUN_COMMAND").apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                putExtra("com.termux.RUN_COMMAND_PATH", execPath)
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
                putExtra("com.termux.RUN_COMMAND_WORKDIR", storageRoot.absolutePath)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { ContextCompat.startForegroundService(appContext, intent) }
                    .onFailure { appContext.startService(intent) }
            } else {
                appContext.startService(intent)
            }

            val completed = latch.await(45, TimeUnit.SECONDS)
            if (completed) {
                val res = resultRef.get() ?: mapOf("status" to "ok")
                onToolLog("runTermux(${rawPath.take(32)}) -> ${res["status"]} (exit=${res["exitCode"] ?: "-"})")
                res
            } else {
                onToolLog("runTermux(${rawPath.take(32)}) -> TIMEOUT")
                mapOf(
                    "status" to "timeout",
                    "message" to "Termuxからの応答が25秒以内に返りませんでした（~/.termux/termux.properties に allow-external-apps=true が設定されているか確認してください）"
                )
            }
        } catch (t: Throwable) {
            onToolLog("runTermux(${rawPath.take(32)}) -> ERR: ${t.message}")
            mapOf("status" to "error", "message" to (t.message ?: "Termux launch failed"))
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }
}
