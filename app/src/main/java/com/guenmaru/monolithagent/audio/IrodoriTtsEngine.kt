package com.guenmaru.monolithagent.audio

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/**
 * On-device Japanese TTS engine backed by irodori-cpu (ARM64 NEON/SDOT build from afjk/irodori-android).
 * Runs the native `libirodori.so` worker executable over JSON-lines stdin/stdout and streams 16-bit PCM chunks.
 */
class IrodoriTtsEngine(private val context: Context) {

    companion object {
        private const val TAG = "IrodoriTtsEngine"
        private const val ASSET_DIR = "irodori"
        private val VOICE_PRESETS = listOf(
            "a" to "preset-1.voice.gguf",
            "b" to "preset-19.voice.gguf",
            "c" to "preset-73.voice.gguf"
        )
        val VOICE_OPTIONS: List<Pair<String, String>> = listOf(
            "none" to "ランダム",
            "a" to "声A",
            "b" to "声B",
            "c" to "声C"
        )
    }

    private val workerLock = Any()
    private val requestCounter = AtomicInteger(0)

    @Volatile
    private var worker: Process? = null
    private var activeModelPath: String? = null
    private var responses: BufferedReader? = null
    private var requests: BufferedWriter? = null

    @Volatile
    var sampleRate: Int = 44100
        private set

    @Volatile
    var lastError: String? = null
        private set

    val isRunning: Boolean
        get() = worker?.isAlive == true

    private fun extractVoicePresets(): List<Pair<String, File>> {
        val dir = File(context.filesDir, "irodori_voices").apply { mkdirs() }
        return VOICE_PRESETS.map { (key, filename) ->
            val outFile = File(dir, filename)
            if (!outFile.exists() || outFile.length() == 0L) {
                context.assets.open("$ASSET_DIR/$filename").use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 8192)
                    }
                }
            }
            key to outFile
        }
    }

    private fun ensureConnectedLocked(modelFile: File) {
        if (!modelFile.exists() || !modelFile.isFile) {
            throw IOException("Irodori GGUF model not found: ${modelFile.absolutePath}")
        }
        if (worker?.isAlive == true && activeModelPath == modelFile.absolutePath) {
            return
        }
        destroyWorkerLocked()

        val binary = File(context.applicationInfo.nativeLibraryDir, "libirodori.so")
        if (!binary.exists()) {
            throw IOException("libirodori.so not found in nativeLibraryDir")
        }

        val voiceFiles = extractVoicePresets()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val cmd = buildList {
            add(binary.absolutePath)
            add("worker")
            add(modelFile.absolutePath)
            add("--threads")
            add(threads.toString())
            add("--precision")
            add("int8")
            for ((voiceKey, file) in voiceFiles) {
                add("--add-voice")
                add("$voiceKey=${file.absolutePath}")
            }
        }

        val logFile = File(context.cacheDir, "irodori_worker.log")
        val process = ProcessBuilder(cmd)
            .redirectError(logFile)
            .start()
        worker = process
        activeModelPath = modelFile.absolutePath
        responses = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
        requests = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))

        val ready = readResponseLocked()
        if (ready.optString("type") != "ready") {
            val err = ready.optJSONObject("error")?.optString("message") ?: "Worker init failed"
            destroyWorkerLocked()
            throw IOException(err)
        }
        sampleRate = ready.optJSONObject("model")?.optInt("sample_rate", 44100) ?: 44100
        Log.i(TAG, "Irodori worker ready (sampleRate=$sampleRate, model=${modelFile.name})")
    }

    private fun readResponseLocked(): JSONObject {
        val line = responses?.readLine() ?: throw EOFException("Irodori worker exited unexpectedly")
        return JSONObject(line)
    }

    private fun destroyWorkerLocked() {
        runCatching { requests?.close() }
        runCatching { responses?.close() }
        runCatching { worker?.destroy() }
        requests = null
        responses = null
        worker = null
        activeModelPath = null
    }

    fun synthesizeStreaming(
        modelFile: File,
        text: String,
        voice: String = "a",
        speed: Float = 1.0f,
        seed: Int = 1,
        shouldContinue: () -> Boolean = { true },
        onChunk: (FloatArray, Int) -> Unit
    ): Boolean {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return false

        synchronized(workerLock) {
            lastError = null
            try {
                ensureConnectedLocked(modelFile)
                val id = requestCounter.incrementAndGet().toString()
                val safeVoice = if (voice in setOf("none", "a", "b", "c")) voice else "a"
                val safeSpeed = speed.coerceIn(0.7f, 1.5f).toDouble()
                val req = JSONObject()
                    .put("type", "synthesize")
                    .put("id", id)
                    .put("text", cleaned)
                    .put("voice", safeVoice)
                    .put("speed", safeSpeed)
                    .put("seed", seed)

                val out = requests ?: throw IOException("Worker stdin unavailable")
                out.write(req.toString())
                out.newLine()
                out.flush()

                var producedAny = false
                while (true) {
                    if (!shouldContinue()) {
                        // Interrupt active synthesis cleanly so no stale frames remain in stdout
                        destroyWorkerLocked()
                        return producedAny
                    }
                    val msg = readResponseLocked()
                    if (msg.optString("id") != id) {
                        throw IOException("Mismatched response id from Irodori worker")
                    }
                    when (msg.optString("type")) {
                        "chunk" -> {
                            val b64 = msg.optString("pcm", "")
                            if (b64.isNotEmpty() && shouldContinue()) {
                                val pcmBytes = Base64.decode(b64, Base64.DEFAULT)
                                val floats = pcm16LeToFloat(pcmBytes)
                                if (floats.isNotEmpty()) {
                                    producedAny = true
                                    onChunk(floats, sampleRate)
                                }
                            }
                        }
                        "end" -> {
                            return producedAny
                        }
                        else -> {
                            val err = msg.optJSONObject("error")?.optString("message") ?: "Synthesis error"
                            throw IOException(err)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Irodori synthesis failed", e)
                lastError = e.message?.take(80) ?: e.javaClass.simpleName
                destroyWorkerLocked()
                return false
            }
        }
    }

    fun synthesize(
        modelFile: File,
        text: String,
        voice: String = "a",
        speed: Float = 1.0f,
        seed: Int = 1
    ): Pair<FloatArray, Int>? {
        val chunks = mutableListOf<FloatArray>()
        var total = 0
        val ok = synthesizeStreaming(modelFile, text, voice, speed, seed) { chunk, _ ->
            chunks.add(chunk)
            total += chunk.size
        }
        if (!ok || total == 0) return null
        val merged = FloatArray(total)
        var offset = 0
        for (c in chunks) {
            System.arraycopy(c, 0, merged, offset, c.size)
            offset += c.size
        }
        return merged to sampleRate
    }

    fun release() {
        synchronized(workerLock) {
            destroyWorkerLocked()
        }
    }

    private fun pcm16LeToFloat(bytes: ByteArray): FloatArray {
        val count = bytes.size / 2
        if (count <= 0) return FloatArray(0)
        val out = FloatArray(count)
        var i = 0
        var bi = 0
        while (i < count) {
            val lo = bytes[bi].toInt() and 0xFF
            val hi = bytes[bi + 1].toInt()
            val sample = (hi shl 8) or lo
            out[i] = (sample / 32768f).coerceIn(-1f, 1f)
            i++
            bi += 2
        }
        return out
    }
}
