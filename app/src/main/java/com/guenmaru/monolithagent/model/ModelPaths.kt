package com.guenmaru.monolithagent.model

import android.content.Context
import android.os.Environment
import com.guenmaru.monolithagent.data.AppSettingsRepository
import java.io.File

/**
 * Resolves and validates external on-device model files.
 * Primary unified location (survives app reinstall, no ADB needed):
 *   /storage/emulated/0/Documents/MonolithModels/
 * Fallback app-internal location:
 *   <app filesDir>/models/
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
    val irodoriModelFile: File? = null,
    val embeddingModelFile: File? = null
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
    val isEmbeddingReady: Boolean get() = embeddingModelFile?.exists() == true
    val isVoicePipelineReady: Boolean get() = isLlmReady && isVadReady && isSttReady && (isTtsReady || isIrodoriReady)
}

enum class TtsBackendKind {
    KOKORO,
    VITS,
    NONE
}

object ModelPaths {

    const val SHARED_MODELS_SUBPATH = "Documents/MonolithModels"

    fun getExternalModelsRoot(context: Context? = null): File? = runCatching {
        val configured = if (context != null) {
            AppSettingsRepository(context).loadModelsFolderPath()
        } else {
            SHARED_MODELS_SUBPATH
        }
        if (configured.startsWith("/")) {
            File(configured)
        } else {
            File(Environment.getExternalStorageDirectory(), configured)
        }
    }.getOrNull()

    fun getModelsRoot(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getSearchRoots(context: Context): List<File> = buildList {
        getExternalModelsRoot(context)?.takeIf { it.exists() && it.isDirectory }?.let { add(it) }
        add(getModelsRoot(context))
    }

    fun scan(context: Context): ModelInventory {
        val internalRoot = getModelsRoot(context)
        val roots = getSearchRoots(context)
        val primaryRoot = roots.firstOrNull() ?: internalRoot

        // 1. LLM: All *.litertlm files under <root>/llm/ and <root>/ (external first, deduped by name)
        val llmFiles = buildList {
            val seenNames = linkedSetOf<String>()
            val seenPaths = linkedSetOf<String>()
            for (root in roots) {
                for (dir in listOf(File(root, "llm"), root)) {
                    dir.listFiles()
                        ?.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) && !it.name.contains("embedding", ignoreCase = true) }
                        ?.sortedBy { it.name.lowercase() }
                        ?.forEach { f ->
                            val pathKey = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                            val nameKey = f.name.lowercase()
                            if (seenPaths.add(pathKey) && seenNames.add(nameKey)) {
                                add(f)
                            }
                        }
                }
            }
        }
        val llmFile = llmFiles.firstOrNull()

        // 2. VAD: silero_vad.onnx under <root>/vad/ or <root>/
        val vadFile = roots.firstNotNullOfOrNull { root ->
            firstExisting(
                File(root, "vad/silero_vad.onnx"),
                File(root, "silero_vad.onnx")
            )
        }

        // 3. STT: SenseVoiceSmall (model.int8.onnx or model.onnx + tokens.txt in the same stt/ dir)
        val (sttModel, sttTokens) = findStt(roots)

        // 4. TTS: Prefer Kokoro multi-lang if voices.bin + espeak-ng-data exist, else VITS
        val (ttsKind, ttsModel, ttsTokens, ttsVoices, ttsDataDir, ttsLexicon) = findSherpaTts(roots)

        // 5. Irodori-TTS GGUF
        val irodoriModel = findIrodoriModel(roots)

        // 6. EmbeddingGemma 2 (.litertlm under <root>/embedding/ or <root>/)
        val embeddingModel = findEmbeddingModel(roots)

        return ModelInventory(
            rootDir = primaryRoot,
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
            irodoriModelFile = irodoriModel,
            embeddingModelFile = embeddingModel
        )
    }

    private fun findStt(roots: List<File>): Pair<File?, File?> {
        for (root in roots) {
            val sttDir = File(root, "stt")
            val model = firstExisting(
                File(sttDir, "model.int8.onnx"),
                File(sttDir, "model.onnx")
            ) ?: findFirstByExtension(sttDir, ".onnx")
            val tokens = firstExisting(File(sttDir, "tokens.txt"))
            if (model != null && tokens != null) return model to tokens
        }
        return null to null
    }

    private fun findSherpaTts(roots: List<File>): TtsTuple {
        for (root in roots) {
            val kokoroDir = File(root, "tts/kokoro")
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
            if (kokoroModel != null && kokoroVoices != null && kokoroTokens != null && kokoroDataDir != null) {
                return TtsTuple(TtsBackendKind.KOKORO, kokoroModel, kokoroTokens, kokoroVoices, kokoroDataDir, kokoroLexicon)
            }
        }
        for (root in roots) {
            val vitsDir = File(root, "tts/vits")
            val genericTtsDir = File(root, "tts")
            val vitsModel = findFirstByExtension(vitsDir, ".onnx")
                ?: findFirstByExtension(genericTtsDir, ".onnx")
            val vitsTokens = firstExisting(File(vitsDir, "tokens.txt"), File(genericTtsDir, "tokens.txt"))
            val vitsLexicon = firstExisting(File(vitsDir, "lexicon.txt"), File(genericTtsDir, "lexicon.txt"))
            val vitsDataDir = firstExistingDir(File(vitsDir, "espeak-ng-data"), File(genericTtsDir, "espeak-ng-data"))
            if (vitsModel != null && vitsTokens != null) {
                return TtsTuple(TtsBackendKind.VITS, vitsModel, vitsTokens, null, vitsDataDir, vitsLexicon)
            }
        }
        return TtsTuple(TtsBackendKind.NONE, null, null, null, null, null)
    }

    private fun findEmbeddingModel(roots: List<File>): File? {
        for (root in roots) {
            val embDir = File(root, "embedding")
            embDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.firstOrNull()
                ?.let { return it }
            for (dir in listOf(root, File(root, "llm"))) {
                dir.listFiles()
                    ?.filter {
                        it.isFile &&
                            it.name.endsWith(".litertlm", ignoreCase = true) &&
                            it.name.contains("embedding", ignoreCase = true)
                    }
                    ?.sortedBy { it.name.lowercase() }
                    ?.firstOrNull()
                    ?.let { return it }
            }
        }
        return null
    }

    private fun findIrodoriModel(roots: List<File>): File? {
        for (root in roots) {
            findIrodoriModelInDir(File(root, "tts/irodori"), requireNameMatch = false)?.let { return it }
            findIrodoriModelInDir(File(root, "tts"), requireNameMatch = true)?.let { return it }
            findIrodoriModelInDir(root, requireNameMatch = true)?.let { return it }
        }
        val downloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (downloads != null) {
            findIrodoriModelInDir(downloads, requireNameMatch = true)?.let { return it }
        }
        return null
    }

    private fun findIrodoriModelInDir(dir: File, requireNameMatch: Boolean): File? {
        if (!dir.exists() || !dir.isDirectory) return null
        return dir.listFiles()
            ?.filter {
                it.isFile &&
                    it.name.endsWith(".gguf", ignoreCase = true) &&
                    !it.name.endsWith(".voice.gguf", ignoreCase = true) &&
                    it.length() > 10L * 1024 * 1024 &&
                    (!requireNameMatch || it.name.contains("irodori", ignoreCase = true))
            }
            ?.sortedByDescending { it.lastModified() }
            ?.firstOrNull()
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

    private fun findFirstByExtension(dir: File, ext: String): File? {
        if (!dir.exists() || !dir.isDirectory) return null
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(ext, ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }
}
