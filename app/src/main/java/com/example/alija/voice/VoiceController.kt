package com.example.alija.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.alija.data.PreferredLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

private const val TAG = "VoiceController"

data class VoiceUiState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val speakingMessageId: String? = null,
    val ttsReady: Boolean = false,
    val errorMessage: String? = null
)

class VoiceController(context: Context) {

    private val appContext = context.applicationContext
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    init {
        initTts()
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            _state.value = _state.value.copy(speakingMessageId = null)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            _state.value = _state.value.copy(speakingMessageId = null)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            _state.value = _state.value.copy(speakingMessageId = null)
                        }
                    })
                    _state.value = _state.value.copy(ttsReady = true)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "TTS init failed", e)
        }
    }

    fun startListening(
        language: PreferredLanguage,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            val msg = "Speech recognition is not available on this device."
            _state.value = _state.value.copy(isListening = false, errorMessage = msg)
            onError(msg)
            return
        }

        try {
            speechRecognizer?.destroy()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
            speechRecognizer = recognizer

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = _state.value.copy(
                        isListening = true,
                        partialTranscript = "",
                        errorMessage = null
                    )
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(isListening = false)
                }

                override fun onError(error: Int) {
                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "I couldn't hear that clearly. Please try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected. Tap the mic and try again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Network issue while listening. Please try again."
                        else -> "Could not recognize speech. Please try again."
                    }
                    _state.value = _state.value.copy(
                        isListening = false,
                        partialTranscript = "",
                        errorMessage = message
                    )
                    if (error != SpeechRecognizer.ERROR_CLIENT) {
                        onError(message)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    _state.value = _state.value.copy(isListening = false, partialTranscript = "")
                    if (text.isNotEmpty()) {
                        onFinalResult(text)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        _state.value = _state.value.copy(partialTranscript = partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val localeTag = when (language) {
                PreferredLanguage.NEPALI -> "ne-NP"
                PreferredLanguage.ENGLISH -> "en-US"
                PreferredLanguage.AUTO -> Locale.getDefault().toLanguageTag().ifBlank { "en-US" }
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start speech recognizer", e)
            val msg = "Microphone unavailable right now."
            _state.value = _state.value.copy(isListening = false, errorMessage = msg)
            onError(msg)
        }
    }

    fun stopListening() {
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        _state.value = _state.value.copy(isListening = false, partialTranscript = "")
    }

    fun speak(messageId: String, text: String, preferredLanguage: PreferredLanguage) {
        val engine = tts ?: return
        val cleanText = stripMarkdownForSpeech(text)
        if (cleanText.isBlank()) return

        if (_state.value.speakingMessageId == messageId) {
            stopSpeaking()
            return
        }

        val hasDevanagari = cleanText.any { it in '\u0900'..'\u097F' }
        val targetLocale = when {
            hasDevanagari || preferredLanguage == PreferredLanguage.NEPALI -> Locale.forLanguageTag("ne-NP")
            else -> Locale.US
        }
        val langResult = engine.setLanguage(targetLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }

        _state.value = _state.value.copy(speakingMessageId = messageId)
        val utteranceId = "${messageId}_${UUID.randomUUID()}"
        engine.speak(cleanText.take(3500), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun stopSpeaking() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        _state.value = _state.value.copy(speakingMessageId = null)
    }

    fun release() {
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {
        }
        try {
            tts?.stop()
            tts?.shutdown()
            tts = null
        } catch (_: Exception) {
        }
    }

    private fun stripMarkdownForSpeech(input: String): String =
        input
            .replace(Regex("```[\\s\\S]*?```"), " Code block omitted. ")
            .replace(Regex("\\[([^]]+)]\\(https?://[^)]+\\)"), "$1")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[#*_`>~]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
}
