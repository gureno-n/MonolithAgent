package com.guenmaru.monolithagent.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.guenmaru.monolithagent.data.TtsEngineMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

enum class VoiceState {
    IDLE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING
}

/**
 * Full-duplex voice pipeline supporting both Android built-in TTS (default, reliable Japanese)
 * and Kokoro ONNX TTS (with automatic fallback to Android TTS if Kokoro returns empty audio).
 * Can be toggled ON/OFF freely during active LLM generation without cancelling generation.
 */
class VoicePipelineController(
    private val voiceEngine: SherpaVoiceEngine,
    private val androidTts: AndroidTtsEngine,
    private val irodoriTts: IrodoriTtsEngine,
    private val irodoriModelFileProvider: () -> File?,
    private val ensureKokoroReady: () -> Boolean = { false },
    private val scope: CoroutineScope,
    private val onStateChanged: (VoiceState) -> Unit,
    private val onBargeIn: () -> Unit,
    private val onUtteranceTranscribed: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val dictating = AtomicBoolean(false)
    private val dictationTranscribeOnStop = AtomicBoolean(false)
    private val speakingOrGenerating = AtomicBoolean(false)
    private val activeGenerationEpoch = AtomicInteger(0)

    private var micJob: Job? = null
    private var dictationJob: Job? = null
    private var ttsJob: Job? = null
    private var ttsChannel: Channel<Pair<Int, String>>? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    var ttsEngineMode: TtsEngineMode = TtsEngineMode.ANDROID
    @Volatile
    var ttsSpeakerId: Int = SherpaVoiceEngine.DEFAULT_JP_SPEAKER_ID
    @Volatile
    var irodoriVoice: String = "a"
    @Volatile
    var ttsSpeed: Float = 1.05f

    val isRunning: Boolean get() = running.get()
    val isDictating: Boolean get() = dictating.get()

    /**
     * Single-shot voice dictation: records speech, stops automatically on VAD end-of-speech
     * (or early when stopDictation(transcribeCaptured = true) is called), and returns transcribed text.
     */
    @SuppressLint("MissingPermission")
    fun startDictation(
        onStatusChanged: (String) -> Unit,
        onResult: (String) -> Unit,
        onFinished: () -> Unit
    ): Boolean {
        if (!voiceEngine.isVadReady || !voiceEngine.isSttReady) return false
        if (running.get()) stop()
        if (!dictating.compareAndSet(false, true)) return true
        dictationTranscribeOnStop.set(false)
        onStatusChanged("録音中...")

        dictationJob = scope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val windowSamples = 512
            val maxSamples = sampleRate * 45 // 45s cap
            val captured = ArrayList<Float>(sampleRate * 8)
            val minBufBytes = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(windowSamples * 4)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufBytes * 2
            )
            val vad = voiceEngine.vad
            vad?.reset()

            val pcmBuffer = ShortArray(windowSamples)
            val floatBuffer = FloatArray(windowSamples)
            var delivered = false

            try {
                recorder.startRecording()
                while (dictating.get() && scope.isActive && captured.size < maxSamples) {
                    val read = recorder.read(pcmBuffer, 0, windowSamples)
                    if (read <= 0) continue
                    for (i in 0 until read) {
                        val f = pcmBuffer[i] / 32768.0f
                        floatBuffer[i] = f
                        captured.add(f)
                    }
                    if (vad != null) {
                        val frame = if (read == windowSamples) floatBuffer else floatBuffer.copyOf(read)
                        vad.acceptWaveform(frame)
                        if (!vad.empty()) {
                            val segment = vad.front()
                            vad.pop()
                            if (segment.samples.size >= sampleRate / 4) {
                                onStatusChanged("文字起こし中...")
                                val text = runCatching { voiceEngine.transcribe(segment.samples) }.getOrDefault("").trim()
                                if (text.isNotBlank()) {
                                    delivered = true
                                    onResult(text)
                                }
                                break
                            }
                        }
                    }
                }

                // If user tapped Mic to finish manually (or hit max length) without VAD triggering yet
                if (!delivered && dictationTranscribeOnStop.get() && captured.size >= sampleRate / 4) {
                    onStatusChanged("文字起こし中...")
                    val allSamples = FloatArray(captured.size) { captured[it] }
                    val text = runCatching { voiceEngine.transcribe(allSamples) }.getOrDefault("").trim()
                    if (text.isNotBlank()) {
                        onResult(text)
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                dictating.set(false)
                dictationTranscribeOnStop.set(false)
                onStatusChanged("")
                onFinished()
            }
        }
        return true
    }

    fun stopDictation(transcribeCaptured: Boolean = true) {
        if (!dictating.get()) return
        dictationTranscribeOnStop.set(transcribeCaptured)
        dictating.set(false)
        if (!transcribeCaptured) {
            dictationJob?.cancel()
            dictationJob = null
        }
    }

    @SuppressLint("MissingPermission")
    fun start(currentlyGenerating: Boolean = false): Boolean {
        if (!voiceEngine.isVadReady || !voiceEngine.isSttReady) return false
        if (!running.compareAndSet(false, true)) return true

        val channel = Channel<Pair<Int, String>>(Channel.UNLIMITED)
        ttsChannel = channel
        speakingOrGenerating.set(currentlyGenerating)
        onStateChanged(if (currentlyGenerating) VoiceState.THINKING else VoiceState.LISTENING)

        ttsJob = scope.launch(Dispatchers.IO) {
            runTtsPlaybackLoop(channel)
        }

        micJob = scope.launch(Dispatchers.IO) {
            runMicVadLoop()
        }
        return true
    }

    /**
     * Stops mic & TTS playback only. Never cancels ongoing LLM text generation.
     */
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        interruptOutput()
        micJob?.cancel()
        micJob = null
        ttsChannel?.close()
        ttsChannel = null
        ttsJob?.cancel()
        ttsJob = null
        onStateChanged(VoiceState.IDLE)
    }

    fun markGenerationStarted(): Int {
        val epoch = activeGenerationEpoch.incrementAndGet()
        if (running.get()) {
            speakingOrGenerating.set(true)
            onStateChanged(VoiceState.THINKING)
        }
        return epoch
    }

    fun enqueueSpeechClause(epoch: Int, clause: String) {
        if (!running.get() || epoch != activeGenerationEpoch.get()) return
        val cleaned = clause.replace(Regex("^\\[VOICE_MODE\\]\\s*"), "").trim()
        if (cleaned.isBlank()) return
        ttsChannel?.trySend(epoch to cleaned)
    }

    fun markGenerationFinished(epoch: Int) {
        if (epoch == activeGenerationEpoch.get() && running.get()) {
            val chEmpty = ttsChannel?.isEmpty ?: true
            val trackStopped = audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING
            if (chEmpty && trackStopped && !speakingOrGenerating.get()) {
                onStateChanged(VoiceState.LISTENING)
            } else if (chEmpty && trackStopped) {
                speakingOrGenerating.set(false)
                onStateChanged(VoiceState.LISTENING)
            }
        }
    }

    fun interruptOutput() {
        activeGenerationEpoch.incrementAndGet()
        speakingOrGenerating.set(false)
        val ch = ttsChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) { /* discard */ }
        }
        androidTts.stop()
        audioTrack?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runMicVadLoop() {
        val sampleRate = 16000
        val windowSamples = 512
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(windowSamples * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBufBytes * 2
        )

        val vad = voiceEngine.vad ?: run {
            recorder.release()
            return
        }
        vad.reset()

        val pcmBuffer = ShortArray(windowSamples)
        val floatBuffer = FloatArray(windowSamples)
        val minSpeechSamples = (sampleRate * 4) / 10 // 0.40s minimum utterance

        try {
            recorder.startRecording()
            while (running.get() && scope.isActive) {
                val read = recorder.read(pcmBuffer, 0, windowSamples)
                if (read <= 0) continue

                for (i in 0 until read) {
                    floatBuffer[i] = pcmBuffer[i] / 32768.0f
                }

                val frame = if (read == windowSamples) floatBuffer else floatBuffer.copyOf(read)
                vad.acceptWaveform(frame)

                // Do NOT auto-interrupt ongoing output on speech detection;
                // captured utterances are transcribed and queued by ViewModel.
                while (!vad.empty()) {
                    val segment = vad.front()
                    vad.pop()
                    val samples = segment.samples
                    if (samples.size < minSpeechSamples) continue

                    var sumSq = 0.0
                    for (s in samples) {
                        sumSq += s * s
                    }
                    val rms = kotlin.math.sqrt(sumSq / samples.size.coerceAtLeast(1))
                    val minRms = if (speakingOrGenerating.get()) 0.025 else 0.015
                    if (rms < minRms) continue

                    val wasBusy = speakingOrGenerating.get()
                    if (!wasBusy) {
                        onStateChanged(VoiceState.TRANSCRIBING)
                    }
                    val transcript = voiceEngine.transcribe(samples)
                    val durationSec = samples.size.toFloat() / sampleRate.toFloat()
                    if (!isNoiseHallucination(transcript, durationSec)) {
                        onUtteranceTranscribed(transcript.trim())
                    } else if (running.get() && !speakingOrGenerating.get()) {
                        onStateChanged(VoiceState.LISTENING)
                    }
                }
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun runTtsPlaybackLoop(channel: Channel<Pair<Int, String>>) {
        var track: AudioTrack? = null
        var trackSampleRate = 0
        fun ensureTrack(rate: Int): AudioTrack {
            val current = track
            if (current != null && trackSampleRate == rate) return current
            runCatching { current?.stop() }
            runCatching { current?.release() }
            return buildAudioTrack(rate).also {
                track = it
                trackSampleRate = rate
                audioTrack = it
            }
        }
        try {
            for ((epoch, clause) in channel) {
                if (!running.get() || epoch != activeGenerationEpoch.get()) continue

                speakingOrGenerating.set(true)
                onStateChanged(VoiceState.SPEAKING)

                var played = false

                when (ttsEngineMode) {
                    TtsEngineMode.IRODORI -> {
                        val modelFile = irodoriModelFileProvider()
                        if (modelFile != null && modelFile.exists()) {
                            played = irodoriTts.synthesizeStreaming(
                                modelFile = modelFile,
                                text = clause,
                                voice = irodoriVoice,
                                speed = ttsSpeed,
                                shouldContinue = { running.get() && epoch == activeGenerationEpoch.get() }
                            ) { chunk, rate ->
                                if (running.get() && epoch == activeGenerationEpoch.get()) {
                                    val activeTrack = ensureTrack(rate)
                                    if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                        activeTrack.play()
                                    }
                                    val chunkSize = (rate / 25).coerceAtLeast(512)
                                    var offset = 0
                                    while (offset < chunk.size && running.get() && epoch == activeGenerationEpoch.get()) {
                                        val count = minOf(chunkSize, chunk.size - offset)
                                        activeTrack.write(chunk, offset, count, AudioTrack.WRITE_BLOCKING)
                                        offset += count
                                    }
                                }
                            }
                        }
                    }
                    TtsEngineMode.KOKORO -> {
                        if (!voiceEngine.isTtsReady) {
                            runCatching { ensureKokoroReady() }
                        }
                        if (voiceEngine.isTtsReady) {
                            val generated = runCatching {
                                voiceEngine.synthesize(clause, ttsSpeakerId, ttsSpeed)
                            }.getOrNull()
                            if (generated != null && generated.samples.isNotEmpty() && running.get() && epoch == activeGenerationEpoch.get()) {
                                val activeTrack = ensureTrack(voiceEngine.ttsSampleRate)
                                if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                    activeTrack.play()
                                }
                                val samples = normalizeLoudness(generated.samples)
                                val chunkSize = (voiceEngine.ttsSampleRate / 25).coerceAtLeast(512)
                                var offset = 0
                                while (offset < samples.size && running.get() && epoch == activeGenerationEpoch.get()) {
                                    val count = minOf(chunkSize, samples.size - offset)
                                    activeTrack.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                                    offset += count
                                }
                                played = true
                            }
                        }
                    }
                    TtsEngineMode.ANDROID -> { /* handled by primary Android path below */ }
                }

                // Primary path for ANDROID mode, or automatic fallback when Kokoro produced empty audio
                if (!played && running.get() && epoch == activeGenerationEpoch.get() && androidTts.isReady) {
                    androidTts.speakBlocking(clause, ttsSpeed)
                }

                if (epoch == activeGenerationEpoch.get() && channel.isEmpty && running.get()) {
                    speakingOrGenerating.set(false)
                    onStateChanged(VoiceState.LISTENING)
                }
            }
        } finally {
            androidTts.stop()
            runCatching { track?.stop() }
            runCatching { track?.release() }
            audioTrack = null
        }
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(sampleRate / 5 * 4)

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().apply {
                setVolume(AudioTrack.getMaxVolume())
            }
    }

    private fun normalizeLoudness(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        var peak = 0f
        for (s in input) {
            val a = abs(s)
            if (a > peak) peak = a
        }
        if (peak < 1e-4f) return input
        val gain = (0.90f / peak).coerceIn(1.0f, 2.2f)
        if (gain <= 1.02f) return input
        return FloatArray(input.size) { i ->
            (input[i] * gain).coerceIn(-0.98f, 0.98f)
        }
    }

    private fun isNoiseHallucination(transcript: String, durationSec: Float): Boolean {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) return true
        val stripped = trimmed.replace(Regex("[\\p{P}\\p{Z}\\s]+"), "").lowercase()
        if (stripped.isEmpty()) return true
        if (stripped.length == 1 && stripped[0] in 'a'..'z') return true
        if (durationSec < 1.3f && stripped in SHORT_NOISE_HALLUCINATIONS) return true
        return false
    }

    companion object {
        private val SHORT_NOISE_HALLUCINATIONS = setOf(
            "the", "i", "a", "an", "uh", "um", "oh", "ah", "mm", "hmm", "hm",
            "thankyou", "thanks", "you", "it", "is", "to", "of", "in", "and", "so", "bye"
        )
    }
}
