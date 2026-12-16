package com.guenmaru.monolithagent.model

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Resolves and validates external on-device model files stored under:
 *   <app filesDir>/models/
 * Models are intentionally excluded from the APK and pushed via ADB or downloaded on-device.
 */
data class ModelInventory(
    val rootDir: File,
    val llmModelFile: File?,
    val llmModelFiles: List<File> = listOfNotNull(llmModelFile),
    val vadModelFile: File?,
    val sttModelFile: File?,
    val sttTokensFile: File?,
    val ttsBackend: TtsBackendKind,
    val ttsModelFile: File?,
    val ttsTokensFile: File?,
    val ttsVoicesFile: File?,
    val ttsDataDir: File?,
    val ttsLexiconFile: File?,
    val irodoriModelFile: File? = null
) {
    val isLlmReady: Boolean get() = llmModelFile != null && llmModelFile.exists()
    val isVadReady: Boolean get() = vadModelFile != null && vadModelFile.exists()
    val isSttReady: Boolean get() = sttModelFile != null && sttModelFile.exists() && sttTokensFile != null && sttTokensFile.exists()
    val isTtsReady: Boolean
        get() = when (ttsBackend) {
            TtsBackendKind.KOKORO -> ttsModelFile?.exists() == true &&
                ttsTokensFile?.exists() == true &&
                ttsVoicesFile?.exists() == true &&
                ttsDataDir?.exists() == true
            TtsBackendKind.VITS -> ttsModelFile?.exists() == true &&
                ttsTokensFile?.exists() == true
            TtsBackendKind.NONE -> false
        }

    val isIrodoriReady: Boolean get() = irodoriModelFile?.exists() == true
    val isVoicePipelineReady: Boolean get() = isLlmReady && isVadReady && isSttReady && (isTtsReady || isIrodoriReady)
}

enum class TtsBackendKind {
    KOKORO,
    VITS,
    NONE
}

object ModelPaths {

    fun getModelsRoot(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun scan(context: Context): ModelInventory {
        val root = getModelsRoot(context)

        // 1. LLM: All *.litertlm files under models/llm/ and models/
        val llmDir = File(root, "llm")
        val llmFiles = buildList {
            val seen = linkedSetOf<String>()
            for (dir in listOf(llmDir, root)) {
                dir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
                    ?.sortedBy { it.name.lowercase() }
                    ?.forEach { f ->
                        val key = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                        if (seen.add(key)) add(f)
                    }
            }
        }
        val llmFile = llmFiles.firstOrNull()

        // 2. VAD: silero_vad.onnx under models/vad/ or models/
        val vadDir = File(root, "vad")
        val vadFile = firstExisting(
            File(vadDir, "silero_vad.onnx"),
            File(root, "silero_vad.onnx")
        )

        // 3. STT: SenseVoiceSmall (model.int8.onnx or model.onnx + tokens.txt)
        val sttDir = File(root, "stt")
        val sttModel = firstExisting(
            File(sttDir, "model.int8.onnx"),
            File(sttDir, "model.onnx")
        ) ?: findFirstByExtension(sttDir, ".onnx")
        val sttTokens = firstExisting(File(sttDir, "tokens.txt"))

        // 4. TTS: Prefer Kokoro multi-lang if voices.bin + espeak-ng-data exist, else VITS
        val kokoroDir = File(root, "tts/kokoro")
        val vitsDir = File(root, "tts/vits")
        val genericTtsDir = File(root, "tts")

        val kokoroModel = firstExisting(
            File(kokoroDir, "model.onnx"),
            File(kokoroDir, "model.int8.onnx"),
            File(genericTtsDir, "kokoro.onnx")
        )
        val kokoroVoices = firstExisting(
            File(kokoroDir, "voices.bin"),
            File(genericTtsDir, "voices.bin")
        )
        val kokoroTokens = firstExisting(
            File(kokoroDir, "tokens.txt"),
            File(genericTtsDir, "tokens.txt")
        )
        val kokoroDataDir = firstExistingDir(
            File(kokoroDir, "espeak-ng-data"),
            File(genericTtsDir, "espeak-ng-data")
        )
        val kokoroLexicon = firstExisting(
            File(kokoroDir, "lexicon-us-en.txt"),
            File(kokoroDir, "lexicon.txt")
        )

        val (ttsKind, ttsModel, ttsTokens, ttsVoices, ttsDataDir, ttsLexicon) =
            if (kokoroModel != null && kokoroVoices != null && kokoroTokens != null && kokoroDataDir != null) {
                TtsTuple(TtsBackendKind.KOKORO, kokoroModel, kokoroTokens, kokoroVoices, kokoroDataDir, kokoroLexicon)
            } else {
                val vitsModel = findFirstByExtension(vitsDir, ".onnx")
                    ?: findFirstByExtension(genericTtsDir, ".onnx")
                val vitsTokens = firstExisting(File(vitsDir, "tokens.txt"), File(genericTtsDir, "tokens.txt"))
                val vitsLexicon = firstExisting(File(vitsDir, "lexicon.txt"), File(genericTtsDir, "lexicon.txt"))
                val vitsDataDir = firstExistingDir(File(vitsDir, "espeak-ng-data"), File(genericTtsDir, "espeak-ng-data"))
                if (vitsModel != null && vitsTokens != null) {
                    TtsTuple(TtsBackendKind.VITS, vitsModel, vitsTokens, null, vitsDataDir, vitsLexicon)
                } else {
                    TtsTuple(TtsBackendKind.NONE, null, null, null, null, null)
                }
            }

        return ModelInventory(
            rootDir = root,
            llmModelFile = llmFile,
            llmModelFiles = llmFiles,
            vadModelFile = vadFile,
            sttModelFile = sttModel,
            sttTokensFile = sttTokens,
            ttsBackend = ttsKind,
            ttsModelFile = ttsModel,
            ttsTokensFile = ttsTokens,
            ttsVoicesFile = ttsVoices,
            ttsDataDir = ttsDataDir,
            ttsLexiconFile = ttsLexicon,
            irodoriModelFile = findIrodoriModel(root)
        )
    }

    private data class TtsTuple(
        val kind: TtsBackendKind,
        val model: File?,
        val tokens: File?,
        val voices: File?,
        val dataDir: File?,
        val lexicon: File?
    )

    private fun firstExisting(vararg files: File): File? =
        files.firstOrNull { it.exists() && it.isFile }

    private fun firstExistingDir(vararg dirs: File): File? =
        dirs.firstOrNull { it.exists() && it.isDirectory }

    private fun findIrodoriModel(root: File): File? {
        val irodoriDir = File(root, "tts/irodori")
        findFirstByExtension(irodoriDir, ".gguf")?.let { return it }

        val candidateDirs = buildList {
            add(File(root, "tts"))
            runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
                .getOrNull()?.let { add(it) }
            runCatching { File(Environment.getExternalStorageDirectory(), "Documents/MonolithModels") }
                .getOrNull()?.let { add(it) }
        }
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val match = dir.listFiles()
                ?.filter {
                    it.isFile &&
                        it.name.endsWith(".gguf", ignoreCase = true) &&
                        it.name.contains("irodori", ignoreCase = true)
                }
                ?.sortedByDescending { it.lastModified() }
                ?.firstOrNull()
            if (match != null) return match
        }
        return null
    }

    private fun findFirstByExtension(dir: File, ext: String): File? {
        if (!dir.exists() || !dir.isDirectory) return null
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(ext, ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }
}
