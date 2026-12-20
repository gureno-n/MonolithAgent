package com.guenmaru.monolithagent.rag

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Environment
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

data class RagIndexStats(
    val fileCount: Int = 0,
    val chunkCount: Int = 0
)

data class RagRetrievalResult(
    val contextBlock: String,
    val hitCount: Int,
    val topFiles: List<String>
)

/**
 * On-device Local RAG manager backed by LiteRT-LM EmbeddingEngine (EmbeddingGemma 2)
 * and a lightweight SQLite vector store.
 *
 * Uses CPU backend by default so it does not compete with Gemma 4 GPU VRAM,
 * and supports incremental file indexing and lazy engine release under memory pressure.
 */
class LocalRagManager(context: Context) {

    private val appContext = context.applicationContext
    private val dbHelper = RagDbHelper(appContext)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MonolithRagEmbedder").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val isClosed = AtomicBoolean(false)

    private var engine: EmbeddingEngine? = null
    private var loadedModelPath: String? = null

    val isEngineLoaded: Boolean get() = engine != null

    fun getStats(): RagIndexStats = runCatching {
        val db = dbHelper.readableDatabase
        var files = 0
        var chunks = 0
        db.rawQuery("SELECT COUNT(*) FROM rag_files", null).use { c ->
            if (c.moveToFirst()) files = c.getInt(0)
        }
        db.rawQuery("SELECT COUNT(*) FROM rag_chunks", null).use { c ->
            if (c.moveToFirst()) chunks = c.getInt(0)
        }
        RagIndexStats(fileCount = files, chunkCount = chunks)
    }.getOrDefault(RagIndexStats())

    suspend fun syncIndex(
        modelFile: File,
        folderPaths: List<String>,
        forceRebuild: Boolean = false
    ): Result<RagIndexStats> = withContext(dispatcher) {
        runCatching {
            if (isClosed.get()) return@runCatching getStats()
            if (!modelFile.exists()) throw IllegalStateException("Embeddingモデルが見つかりません")

            val targetFiles = collectTargetFiles(folderPaths)
            val db = dbHelper.writableDatabase

            if (forceRebuild) {
                db.execSQL("DELETE FROM rag_chunks")
                db.execSQL("DELETE FROM rag_files")
            }

            // Read existing file metadata
            val existingMeta = HashMap<String, Pair<Long, Long>>()
            db.rawQuery("SELECT path, mtime, size FROM rag_files", null).use { c ->
                while (c.moveToNext()) {
                    existingMeta[c.getString(0)] = c.getLong(1) to c.getLong(2)
                }
            }

            val currentPaths = targetFiles.map { it.absolutePath }.toHashSet()
            // Remove deleted files
            for (oldPath in existingMeta.keys) {
                if (oldPath !in currentPaths) {
                    db.delete("rag_chunks", "file_path = ?", arrayOf(oldPath))
                    db.delete("rag_files", "path = ?", arrayOf(oldPath))
                }
            }

            // Identify added or modified files
            val changedFiles = targetFiles.filter { f ->
                val prev = existingMeta[f.absolutePath]
                prev == null || prev.first != f.lastModified() || prev.second != f.length()
            }

            if (changedFiles.isNotEmpty()) {
                val embEngine = ensureEngineLocked(modelFile)
                val options = EmbeddingOptions(normalize = true)
                for (file in changedFiles) {
                    if (isClosed.get()) break
                    val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
                    val chunks = chunkText(text)
                    val title = file.nameWithoutExtension.ifBlank { "none" }
                    val relLabel = toDisplayPath(file)

                    val vectors = ArrayList<Pair<String, ByteArray>>(chunks.size)
                    for (chunk in chunks) {
                        val trimmed = chunk.trim()
                        if (trimmed.length < MIN_CHUNK_CHARS) continue
                        val formatted = "title: $title | text: $trimmed"
                        val vec = runCatching {
                            embEngine.computeEmbedding(listOf(InputData.Text(formatted)), options).embedding
                        }.getOrNull() ?: continue
                        if (vec.isNotEmpty()) {
                            vectors += trimmed to floatArrayToBytes(l2Normalize(vec))
                        }
                    }

                    db.beginTransaction()
                    try {
                        db.delete("rag_chunks", "file_path = ?", arrayOf(file.absolutePath))
                        for ((idx, pair) in vectors.withIndex()) {
                            val cv = ContentValues().apply {
                                put("file_path", file.absolutePath)
                                put("display_path", relLabel)
                                put("chunk_index", idx)
                                put("content", pair.first)
                                put("vector", pair.second)
                            }
                            db.insert("rag_chunks", null, cv)
                        }
                        val fcv = ContentValues().apply {
                            put("path", file.absolutePath)
                            put("mtime", file.lastModified())
                            put("size", file.length())
                        }
                        db.insertWithOnConflict("rag_files", null, fcv, SQLiteDatabase.CONFLICT_REPLACE)
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
            }

            getStats()
        }
    }

    suspend fun retrieveContext(
        modelFile: File,
        query: String,
        folderPaths: List<String>,
        topK: Int = 4,
        minScore: Float = 0.36f,
        maxTotalChars: Int = 2000
    ): RagRetrievalResult = withContext(dispatcher) {
        if (isClosed.get() || !modelFile.exists() || query.isBlank()) {
            return@withContext RagRetrievalResult("", 0, emptyList())
        }

        // If index is empty, do a fast initial sync first
        val stats = getStats()
        if (stats.chunkCount == 0) {
            runCatching { syncIndexInternal(modelFile, folderPaths) }
        }

        val queryVec = runCatching {
            val embEngine = ensureEngineLocked(modelFile)
            val formatted = "task: search result | query: ${query.trim()}"
            val raw = embEngine.computeEmbedding(
                listOf(InputData.Text(formatted)),
                EmbeddingOptions(normalize = true)
            ).embedding
            l2Normalize(raw)
        }.getOrNull() ?: return@withContext RagRetrievalResult("", 0, emptyList())

        if (queryVec.isEmpty()) {
            return@withContext RagRetrievalResult("", 0, emptyList())
        }

        data class ScoredChunk(
            val displayPath: String,
            val content: String,
            val score: Float
        )

        val candidates = ArrayList<ScoredChunk>(64)
        runCatching {
            val db = dbHelper.readableDatabase
            db.rawQuery("SELECT display_path, content, vector FROM rag_chunks", null).use { c ->
                while (c.moveToNext()) {
                    val displayPath = c.getString(0)
                    val content = c.getString(1)
                    val blob = c.getBlob(2) ?: continue
                    val score = dotProductBytes(queryVec, blob)
                    if (score >= minScore) {
                        candidates += ScoredChunk(displayPath, content, score)
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            return@withContext RagRetrievalResult("", 0, emptyList())
        }

        val top = candidates.sortedByDescending { it.score }.take(topK)
        val sb = StringBuilder()
        sb.append("【ローカルRAG参照記憶】\n")
        val usedFiles = LinkedHashSet<String>()
        var usedChars = 0
        var count = 0
        for (item in top) {
            val snippet = item.content.take((maxTotalChars - usedChars).coerceAtLeast(0)).trim()
            if (snippet.isEmpty()) break
            val scoreStr = String.format(java.util.Locale.US, "%.2f", item.score)
            val entry = "[${count + 1}] ${item.displayPath} ($scoreStr)\n$snippet\n\n"
            if (usedChars + entry.length > maxTotalChars && count > 0) break
            sb.append(entry)
            usedChars += entry.length
            usedFiles += File(item.displayPath).name
            count++
        }

        if (count == 0) {
            RagRetrievalResult("", 0, emptyList())
        } else {
            RagRetrievalResult(
                contextBlock = sb.toString().trim(),
                hitCount = count,
                topFiles = usedFiles.toList()
            )
        }
    }

    private fun syncIndexInternal(modelFile: File, folderPaths: List<String>) {
        val targetFiles = collectTargetFiles(folderPaths)
        if (targetFiles.isEmpty()) return
        val db = dbHelper.writableDatabase
        val embEngine = ensureEngineLocked(modelFile)
        val options = EmbeddingOptions(normalize = true)
        for (file in targetFiles) {
            if (isClosed.get()) break
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val chunks = chunkText(text)
            val title = file.nameWithoutExtension.ifBlank { "none" }
            val relLabel = toDisplayPath(file)

            val vectors = ArrayList<Pair<String, ByteArray>>(chunks.size)
            for (chunk in chunks) {
                val trimmed = chunk.trim()
                if (trimmed.length < MIN_CHUNK_CHARS) continue
                val formatted = "title: $title | text: $trimmed"
                val vec = runCatching {
                    embEngine.computeEmbedding(listOf(InputData.Text(formatted)), options).embedding
                }.getOrNull() ?: continue
                if (vec.isNotEmpty()) {
                    vectors += trimmed to floatArrayToBytes(l2Normalize(vec))
                }
            }

            db.beginTransaction()
            try {
                db.delete("rag_chunks", "file_path = ?", arrayOf(file.absolutePath))
                for ((idx, pair) in vectors.withIndex()) {
                    val cv = ContentValues().apply {
                        put("file_path", file.absolutePath)
                        put("display_path", relLabel)
                        put("chunk_index", idx)
                        put("content", pair.first)
                        put("vector", pair.second)
                    }
                    db.insert("rag_chunks", null, cv)
                }
                val fcv = ContentValues().apply {
                    put("path", file.absolutePath)
                    put("mtime", file.lastModified())
                    put("size", file.length())
                }
                db.insertWithOnConflict("rag_files", null, fcv, SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    suspend fun releaseEngine() = withContext(dispatcher) {
        closeEngineLocked()
    }

    suspend fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        withContext(dispatcher) {
            closeEngineLocked()
            runCatching { dbHelper.close() }
        }
        executor.shutdown()
    }

    private fun ensureEngineLocked(modelFile: File): EmbeddingEngine {
        val current = engine
        if (current != null && loadedModelPath == modelFile.absolutePath ) {
            return current
        }
        closeEngineLocked()

        val cacheDir = File(appContext.cacheDir, "litertlm_embed_cache").apply { mkdirs() }
        val backends = listOf(Backend.CPU(), Backend.GPU())
        var lastErr: Throwable? = null
        for (backend in backends) {
            val candidate = EmbeddingEngine(
                EmbeddingEngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    cacheDir = cacheDir.absolutePath
                )
            )
            try {
                candidate.initialize()
                engine = candidate
                loadedModelPath = modelFile.absolutePath
                return candidate
            } catch (t: Throwable) {
                lastErr = t
                runCatching { candidate.close() }
            }
        }
        throw (lastErr ?: IllegalStateException("EmbeddingEngine initialization failed"))
    }

    private fun closeEngineLocked() {
        engine?.let { runCatching { it.close() } }
        engine = null
        loadedModelPath = null
    }

    private fun collectTargetFiles(folderPaths: List<String>): List<File> {
        val extRoot = Environment.getExternalStorageDirectory()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<File>()
        for (raw in folderPaths) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            val rootDir = if (clean.startsWith("/")) File(clean) else File(extRoot, clean)
            if (!rootDir.exists() || !rootDir.isDirectory) continue
            walkDir(rootDir, depth = 0, seen = seen, out = result)
        }
        return result.sortedByDescending { it.lastModified() }.take(MAX_INDEXED_FILES)
    }

    private fun walkDir(dir: File, depth: Int, seen: MutableSet<String>, out: MutableList<File>) {
        if (depth > MAX_WALK_DEPTH || out.size >= MAX_INDEXED_FILES) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= MAX_INDEXED_FILES) break
            val name = child.name
            if (name.startsWith(".") || name in SKIP_DIRS) continue
            if (child.isDirectory) {
                walkDir(child, depth + 1, seen, out)
            } else if (child.isFile) {
                val ext = child.extension.lowercase()
                if (ext in INDEXABLE_EXTENSIONS && child.length() in 1L..MAX_FILE_BYTES) {
                    val key = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                    if (seen.add(key)) {
                        out += child
                    }
                }
            }
        }
    }

    private fun chunkText(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        if (normalized.length <= CHUNK_SIZE_CHARS) return listOf(normalized)

        val chunks = ArrayList<String>()
        var start = 0
        while (start < normalized.length && chunks.size < MAX_CHUNKS_PER_FILE) {
            val idealEnd = (start + CHUNK_SIZE_CHARS).coerceAtMost(normalized.length)
            var end = idealEnd
            if (idealEnd < normalized.length) {
                val paraBreak = normalized.lastIndexOf("\n\n", idealEnd)
                val lineBreak = normalized.lastIndexOf('\n', idealEnd)
                end = when {
                    paraBreak > start + CHUNK_SIZE_CHARS / 2 -> paraBreak
                    lineBreak > start + CHUNK_SIZE_CHARS / 2 -> lineBreak
                    else -> idealEnd
                }
            }
            val piece = normalized.substring(start, end).trim()
            if (piece.length >= MIN_CHUNK_CHARS) {
                chunks += piece
            }
            if (end >= normalized.length) break
            start = (end - CHUNK_OVERLAP_CHARS).coerceAtLeast(start + 1)
        }
        return chunks
    }

    private fun toDisplayPath(file: File): String {
        val rootPath = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val abs = file.absolutePath
        return if (abs.startsWith("$rootPath/")) abs.removePrefix("$rootPath/") else file.name
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-8f) return vec
        val out = FloatArray(vec.size)
        for (i in vec.indices) out[i] = vec[i] / norm
        return out
    }

    private fun floatArrayToBytes(vec: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vec) buf.putFloat(v)
        return buf.array()
    }

    private fun dotProductBytes(query: FloatArray, blob: ByteArray): Float {
        if (blob.size != query.size * 4) return -1f
        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0f
        for (i in query.indices) {
            sum += query[i] * buf.getFloat(i * 4)
        }
        return sum
    }

    private class RagDbHelper(context: Context) : SQLiteOpenHelper(context, "monolith_rag.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS rag_files (
                    path TEXT PRIMARY KEY,
                    mtime INTEGER NOT NULL,
                    size INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS rag_chunks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    file_path TEXT NOT NULL,
                    display_path TEXT NOT NULL,
                    chunk_index INTEGER NOT NULL,
                    content TEXT NOT NULL,
                    vector BLOB NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_rag_chunks_file ON rag_chunks(file_path)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS rag_chunks")
            db.execSQL("DROP TABLE IF EXISTS rag_files")
            onCreate(db)
        }
    }

    companion object {
        @Volatile
        private var sharedInstance: LocalRagManager? = null

        fun getShared(context: Context): LocalRagManager {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: LocalRagManager(context.applicationContext).also { sharedInstance = it }
            }
        }

        private const val CHUNK_SIZE_CHARS = 700
        private const val CHUNK_OVERLAP_CHARS = 120
        private const val MIN_CHUNK_CHARS = 20
        private const val MAX_CHUNKS_PER_FILE = 80
        private const val MAX_INDEXED_FILES = 300
        private const val MAX_WALK_DEPTH = 5
        private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
        private val INDEXABLE_EXTENSIONS = setOf("md", "txt", "json", "yaml", "yml", "csv", "log", "kt", "py")
        private val SKIP_DIRS = setOf(".git", "node_modules", "build", ".gradle", "__pycache__")
    }
}
