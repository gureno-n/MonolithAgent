package com.guenmaru.monolithagent.audio

import android.content.Context
import android.os.Environment
import android.util.Base64
import android.util.Log
import com.guenmaru.monolithagent.model.ModelPaths
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/**
 * On-device Japanese TTS engine backed by irodori-cpu (ARM64 NEON/SDOT build from afjk/irodori-android).
 * Runs the native `libirodori.so` worker executable over JSON-lines stdin/stdout and streams 16-bit PCM chunks.
 * Supports bundled presets (a/b/c), random (none), and custom *.voice.gguf files under MonolithModels/tts/irodori/.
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
    private var activeVoiceSignature: String? = null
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

    /**
     * Discovers custom *.voice.gguf files placed in:
     * 1. /storage/emulated/0/Documents/MonolithModels/tts/irodori/
     * 2. /storage/emulated/0/Documents/MonolithModels/
     * 3. <filesDir>/irodori_custom_voices/
     * Returns triples of (voiceKey, displayLabel, file).
     */
    fun discoverCustomVoices(): List<Triple<String, String, File>> {
        val dirs = buildList {
            ModelPaths.getExternalModelsRoot(context)?.let { ext ->
                add(File(ext, "tts/irodori"))
                add(ext)
            }
            add(File(context.filesDir, "irodori_custom_voices"))
        }
        val seenKeys = linkedSetOf<String>()
        val result = mutableListOf<Triple<String, String, File>>()
        for (dir in dirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".voice.gguf", ignoreCase = true) && it.length() > 0L }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    val stem = file.name.removeSuffix(".voice.gguf").removeSuffix(".VOICE.GGUF")
                    val safeKey = "u_" + stem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32)
                    if (seenKeys.add(safeKey)) {
                        val label = stem.removePrefix("voice_").take(12).ifBlank { safeKey }
                        result.add(Triple(safeKey, label, file))
                    }
                }
        }
        return result
    }

    fun listVoiceOptions(): List<Pair<String, String>> {
        val custom = discoverCustomVoices().map { (key, label, _) -> key to label }
        return VOICE_OPTIONS + custom
    }

    private fun resolveAllVoiceFiles(): List<Pair<String, File>> {
        val presets = extractVoicePresets()
        val custom = discoverCustomVoices().map { (key, _, file) -> key to file }
        return presets + custom
    }

    private fun ensureConnectedLocked(modelFile: File) {
        if (!modelFile.exists() || !modelFile.isFile) {
            throw IOException("Irodori GGUF model not found: ${modelFile.absolutePath}")
        }
        val voiceFiles = resolveAllVoiceFiles()
        val voiceSig = voiceFiles.joinToString("|") { "${it.first}=${it.second.absolutePath}:${it.second.lastModified()}" }

        if (worker?.isAlive == true && activeModelPath == modelFile.absolutePath && activeVoiceSignature == voiceSig) {
            return
        }
        destroyWorkerLocked()

        val binary = File(context.applicationInfo.nativeLibraryDir, "libirodori.so")
        if (!binary.exists()) {
            throw IOException("libirodori.so not found in nativeLibraryDir")
        }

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
        activeVoiceSignature = voiceSig
        responses = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
        requests = BufferedWriter(OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8))

        val ready = readResponseLocked()
        if (ready.optString("type") != "ready") {
            val err = ready.optJSONObject("error")?.optString("message") ?: "Worker init failed"
            destroyWorkerLocked()
            throw IOException(err)
        }
        sampleRate = ready.optJSONObject("model")?.optInt("sample_rate", 44100) ?: 44100
        Log.i(TAG, "Irodori worker ready (sampleRate=$sampleRate, voices=${voiceFiles.size}, model=${modelFile.name})")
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
        activeVoiceSignature = null
    }

    /**
     * Converts a synthesized FloatArray PCM clip into a reusable .voice.gguf file
     * using `libirodori.so voice --model <model> <wav> <out.voice.gguf>`.
     * Returns Pair(voiceKey, displayLabel) on success, or null on failure (details in lastError).
     */
    fun createVoiceFromPcm(
        modelFile: File,
        samples: FloatArray,
        sampleRateHz: Int,
        voiceName: String
    ): Pair<String, String>? {
        if (samples.isEmpty() || !modelFile.exists()) {
            lastError = "音声またはモデルがありません"
            return null
        }
        synchronized(workerLock) {
            lastError = null
            // Release worker first to keep peak RAM low during codec encoding
            destroyWorkerLocked()
            val binary = File(context.applicationInfo.nativeLibraryDir, "libirodori.so")
            if (!binary.exists()) {
                lastError = "libirodori.so not found"
                return null
            }

            val wavFile = File(context.cacheDir, "irodori_capture.wav")
            val outDir = runCatching {
                val ext = ModelPaths.getExternalModelsRoot(context)
                if (ext != null && Environment.isExternalStorageManager()) {
                    File(ext, "tts/irodori").apply { mkdirs() }
                } else {
                    File(context.filesDir, "irodori_custom_voices").apply { mkdirs() }
                }
            }.getOrElse {
                File(context.filesDir, "irodori_custom_voices").apply { mkdirs() }
            }

            val cleanStem = voiceName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "custom" }
            val outFile = File(outDir, "$cleanStem.voice.gguf")
            val logFile = File(context.cacheDir, "irodori_voice_create.log")

            return try {
                writeMono16BitWav(wavFile, samples, sampleRateHz)
                val proc = ProcessBuilder(
                    binary.absolutePath,
                    "voice",
                    "--model", modelFile.absolutePath,
                    wavFile.absolutePath,
                    outFile.absolutePath
                )
                    .redirectErrorStream(true)
                    .redirectOutput(logFile)
                    .start()
                val exitCode = proc.waitFor()
                wavFile.delete()
                if (exitCode != 0 || !outFile.exists() || outFile.length() == 0L) {
                    val errText = runCatching { logFile.readText().trim().lines().lastOrNull() }.getOrNull()
                    lastError = errText?.take(80) ?: "exit=$exitCode"
                    runCatching { outFile.delete() }
                    null
                } else {
                    val key = "u_" + cleanStem.take(32)
                    val label = cleanStem.removePrefix("voice_").take(12).ifBlank { key }
                    key to label
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create voice.gguf", e)
                lastError = e.message?.take(80) ?: e.javaClass.simpleName
                runCatching { wavFile.delete() }
                null
            }
        }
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
                val validKeys = buildSet {
                    add("none")
                    add("a")
                    add("b")
                    add("c")
                    discoverCustomVoices().forEach { add(it.first) }
                }
                val safeVoice = if (voice in validKeys) voice else "a"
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

    private fun writeMono16BitWav(outFile: File, samples: FloatArray, rate: Int) {
        val dataBytes = samples.size * 2
        val pcmBytes = ByteArray(dataBytes)
        var bi = 0
        for (s in samples) {
            val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt()
            pcmBytes[bi] = (clamped and 0xFF).toByte()
            pcmBytes[bi + 1] = ((clamped shr 8) and 0xFF).toByte()
            bi += 2
        }
        RandomAccessFile(outFile, "rw").use { raf ->
            raf.setLength(0)
            raf.writeBytes("RIFF")
            raf.writeInt(Integer.reverseBytes(dataBytes + 36))
            raf.writeBytes("WAVEfmt ")
            raf.writeInt(Integer.reverseBytes(16))
            raf.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            raf.writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            raf.writeInt(Integer.reverseBytes(rate))
            raf.writeInt(Integer.reverseBytes(rate * 2))
            raf.writeShort(java.lang.Short.reverseBytes(2.toShort()).toInt())
            raf.writeShort(java.lang.Short.reverseBytes(16.toShort()).toInt())
            raf.writeBytes("data")
            raf.writeInt(Integer.reverseBytes(dataBytes))
            raf.write(pcmBytes)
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
