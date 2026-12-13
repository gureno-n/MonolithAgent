package com.guenmaru.monolithagent.audio

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wraps Android's built-in system TextToSpeech (Google Speech / Samsung TTS)
 * with USAGE_MEDIA routing and blocking utterance completion for clean voice pipeline coordination.
 */
class AndroidTtsEngine(private val appContext: Context) {

    @Volatile
    private var tts: TextToSpeech? = null

    private val readyFlag = AtomicBoolean(false)
    private val latches = ConcurrentHashMap<String, CountDownLatch>()

    val isReady: Boolean get() = readyFlag.get()

    fun initialize(onReadyChanged: (Boolean) -> Unit = {}) {
        if (tts != null && readyFlag.get()) {
            onReadyChanged(true)
            return
        }
        release()
        tts = TextToSpeech(appContext.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine != null) {
                    val langRes = engine.setLanguage(Locale.JAPAN)
                    if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let { latches.remove(it)?.countDown() }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let { latches.remove(it)?.countDown() }
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            utteranceId?.let { latches.remove(it)?.countDown() }
                        }
                    })
                    readyFlag.set(true)
                    onReadyChanged(true)
                }
            } else {
                readyFlag.set(false)
                onReadyChanged(false)
            }
        }
    }

    /**
     * Speaks text via Android TTS and blocks until playback completes, is interrupted via stop(), or times out.
     */
    fun speakBlocking(text: String, speechRate: Float = 1.05f): Boolean {
        val engine = tts ?: return false
        if (!readyFlag.get()) return false
        val cleaned = cleanForSpeech(text)
        if (cleaned.isBlank()) return false

        val utteranceId = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        latches[utteranceId] = latch

        engine.setSpeechRate(speechRate.coerceIn(0.6f, 1.8f))
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val queued = engine.speak(cleaned, TextToSpeech.QUEUE_ADD, params, utteranceId)
        if (queued != TextToSpeech.SUCCESS) {
            latches.remove(utteranceId)
            return false
        }
        // Wait up to 30s per clause
        runCatching { latch.await(30, TimeUnit.SECONDS) }
        latches.remove(utteranceId)
        return true
    }

    fun speakImmediate(text: String, speechRate: Float = 1.05f): Boolean {
        val engine = tts ?: return false
        if (!readyFlag.get()) return false
        val cleaned = cleanForSpeech(text)
        if (cleaned.isBlank()) return false
        stop()
        engine.setSpeechRate(speechRate.coerceIn(0.6f, 1.8f))
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        return engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, params, UUID.randomUUID().toString()) == TextToSpeech.SUCCESS
    }

    fun stop() {
        runCatching { tts?.stop() }
        val keys = latches.keys.toList()
        for (k in keys) {
            latches.remove(k)?.countDown()
        }
    }

    fun release() {
        stop()
        readyFlag.set(false)
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun cleanForSpeech(raw: String): String {
        return raw
            .replace(Regex("^\\[VOICE_MODE\\]\\s*"), "")
            .replace(Regex("[*#`~>]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
