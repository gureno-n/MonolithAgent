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
    fun initialize(inventory: ModelInventory, numThreads: Int = 4) {
        release()

        // 1. Silero VAD (16 kHz, 512-sample window = 32 ms)
        inventory.vadModelFile?.takeIf { it.exists() }?.let { vadFile ->
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadFile.absolutePath,
                    threshold = 0.50f,
                    minSilenceDuration = 0.55f,
                    minSpeechDuration = 0.25f,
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

        // 3. Kokoro multi-lang OR VITS Offline TTS
        if (inventory.isTtsReady) {
            val ttsModelConfig = when (inventory.ttsBackend) {
                TtsBackendKind.KOKORO -> OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = inventory.ttsModelFile!!.absolutePath,
                        voices = inventory.ttsVoicesFile!!.absolutePath,
                        tokens = inventory.ttsTokensFile!!.absolutePath,
                        dataDir = inventory.ttsDataDir!!.absolutePath,
                        lexicon = inventory.ttsLexiconFile?.absolutePath ?: "",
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

    fun synthesize(text: String, speakerId: Int = 0, speed: Float = 1.05f): GeneratedAudio? {
        val engine = tts ?: return null
        if (text.isBlank()) return null
        return engine.generate(text = text, sid = speakerId, speed = speed)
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
}
