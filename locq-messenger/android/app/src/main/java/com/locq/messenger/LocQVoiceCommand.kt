package com.locq.messenger

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Hands-free voice command engine + TextToSpeech voice confirmations
 * routed over Bluetooth SCO / earpiece with screen-off continuous backoff restart.
 */
class LocQVoiceCommand(
    private val context: Context,
    private val onCommand: (String) -> Unit
) {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile var listening = false
    private var lastHandledAt = 0L

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                ttsReady = true
            }
        }
    }

    fun speakConfirmation(text: String) {
        if (ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "locq-conf")
        }
    }

    fun toggleListening(): Boolean {
        listening = !listening
        if (listening) {
            mainHandler.post { startRecognizer() }
        } else {
            mainHandler.post { stopRecognizer() }
        }
        return listening
    }

    fun ensureListening() {
        if (!listening) {
            listening = true
            mainHandler.post { startRecognizer() }
        }
    }

    private fun startRecognizer() {
        stopRecognizer()
        if (!listening || !SpeechRecognizer.isRecognitionAvailable(context)) {
            listening = false
            return
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 800L else 350L
                    if (listening) mainHandler.postDelayed({ startListeningIntent() }, delay)
                }
                override fun onResults(results: Bundle?) {
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!phrase.isNullOrBlank()) {
                        lastHandledAt = System.currentTimeMillis()
                        onCommand(phrase)
                    }
                    if (listening) mainHandler.postDelayed({ startListeningIntent() }, 200L)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val phrase = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                    val now = System.currentTimeMillis()
                    if (now - lastHandledAt > 1800L && isInstantVoiceKeyword(phrase)) {
                        lastHandledAt = now
                        onCommand(phrase)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        startListeningIntent()
    }

    private fun isInstantVoiceKeyword(phrase: String): Boolean {
        val l = phrase.lowercase()
        return listOf(
            "answer", "reject", "stop radio", "stop fm", "next station",
            "play radio", "play fm", "scan fm", "scan radio", "partial mute", "unmute"
        ).any { l.contains(it) }
    }

    private fun startListeningIntent() {
        if (!listening) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        try { recognizer?.startListening(intent) } catch (_: Exception) {}
    }

    private fun stopRecognizer() {
        mainHandler.removeCallbacksAndMessages(null)
        try { recognizer?.stopListening(); recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    fun destroy() {
        listening = false
        stopRecognizer()
        tts?.shutdown()
    }
}
