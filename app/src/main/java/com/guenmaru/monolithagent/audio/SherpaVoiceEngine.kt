package com.guenmaru.monolithagent.audio

import com.guenmaru.monolithagent.model.ModelInventory
import com.guenmaru.monolithagent.model.TtsBackendKind
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Wraps sherpa-onnx VAD (Silero), STT (SenseVoiceSmall), and TTS (Kokoro multi-lang or VITS)
 * loaded from external app filesDir paths (assetManager = null).
 */
class SherpaVoiceEngine {

    var vad: Vad? = null
        private set
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null

    val ttsSampleRate: Int
        get() = tts?.sampleRate() ?: 24000

    val isVadReady: Boolean get() = vad != null
    val isSttReady: Boolean get() = recognizer != null
    val isTtsReady: Boolean get() = tts != null

    @Synchronized
    fun initialize(inventory: ModelInventory, numThreads: Int = 4, loadTts: Boolean = false) {
        release()

        // 1. Silero VAD (16 kHz, 512-sample window = 32 ms)
        inventory.vadModelFile?.takeIf { it.exists() }?.let { vadFile ->
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadFile.absolutePath,
                    threshold = 0.68f,
                    minSilenceDuration = 0.65f,
                    minSpeechDuration = 0.40f,
                    windowSize = 512,
                    maxSpeechDuration = 20.0f
                ),
                sampleRate = 16000,
                numThreads = 2,
                provider = "cpu",
                debug = false
            )
            vad = Vad(assetManager = null, config = vadConfig)
        }

        // 2. SenseVoiceSmall Offline STT (JP/EN auto-language + ITN)
        if (inventory.isSttReady) {
            val sttConfig = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = inventory.sttModelFile!!.absolutePath,
                        language = "auto",
                        useInverseTextNormalization = true
                    ),
                    tokens = inventory.sttTokensFile!!.absolutePath,
                    numThreads = numThreads,
                    debug = false,
                    provider = "cpu"
                ),
                decodingMethod = "greedy_search"
            )
            recognizer = OfflineRecognizer(assetManager = null, config = sttConfig)
        }

        // 3. Kokoro multi-lang OR VITS Offline TTS (only load when explicitly needed to save RAM)
        if (loadTts) {
            ensureTtsLoaded(inventory, numThreads)
        }
    }

    @Synchronized
    fun ensureTtsLoaded(inventory: ModelInventory, numThreads: Int = 4) {
        if (tts != null || !inventory.isTtsReady) return
        if (true) {
            val ttsModelConfig = when (inventory.ttsBackend) {
                TtsBackendKind.KOKORO -> OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = inventory.ttsModelFile!!.absolutePath,
                        voices = inventory.ttsVoicesFile!!.absolutePath,
                        tokens = inventory.ttsTokensFile!!.absolutePath,
                        dataDir = inventory.ttsDataDir!!.absolutePath,
                        lexicon = "",
                        lang = "ja",
                        lengthScale = 1.0f
                    ),
                    numThreads = numThreads,
                    debug = false,
                    provider = "cpu"
                )
                TtsBackendKind.VITS -> OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = inventory.ttsModelFile!!.absolutePath,
                        lexicon = inventory.ttsLexiconFile?.absolutePath ?: "",
                        tokens = inventory.ttsTokensFile!!.absolutePath,
                        dataDir = inventory.ttsDataDir?.absolutePath ?: "",
                        lengthScale = 1.0f
                    ),
                    numThreads = numThreads,
                    debug = false,
                    provider = "cpu"
                )
                TtsBackendKind.NONE -> null
            }

            if (ttsModelConfig != null) {
                tts = OfflineTts(
                    assetManager = null,
                    config = OfflineTtsConfig(model = ttsModelConfig)
                )
            }
        }
    }

    fun transcribe(samples16k: FloatArray): String {
        val rec = recognizer ?: return ""
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(samples16k, 16000)
            rec.decode(stream)
            rec.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /**
     * Synthesizes speech. Default speakerId = 37 (jf_alpha, Japanese female in kokoro-multi-lang-v1_0).
     * Japanese speakers in kokoro-multi-lang-v1_0:
     *   37: jf_alpha, 38: jf_gongitsune, 39: jf_nezumi, 40: jf_tebukuro, 41: jm_kumo
     */
    fun synthesize(text: String, speakerId: Int = DEFAULT_JP_SPEAKER_ID, speed: Float = 1.02f): GeneratedAudio? {
        val engine = tts ?: return null
        val cleaned = text.replace(Regex("^\\[VOICE_MODE\\]\\s*"), "").trim()
        if (cleaned.isBlank()) return null
        return engine.generate(text = cleaned, sid = speakerId, speed = speed)
    }

    @Synchronized
    fun release() {
        runCatching { vad?.release() }
        vad = null
        runCatching { recognizer?.release() }
        recognizer = null
        runCatching { tts?.release() }
        tts = null
    }

    companion object {
        const val DEFAULT_JP_SPEAKER_ID = 37 // jf_alpha in kokoro-multi-lang-v1_0
    }
}
