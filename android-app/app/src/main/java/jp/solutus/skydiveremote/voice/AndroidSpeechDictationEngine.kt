package jp.solutus.skydiveremote.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Push-to-Talk friendly wrapper around Android's built-in [SpeechRecognizer].
 *
 * Always invokes [SpeechRecognizer] APIs on the main Looper thread as required by Android,
 * streams partial transcripts and normalized RMS levels while the user holds PTT, and
 * guarantees a final callback (falling back to the latest partial transcript if the engine
 * does not return `onResults` promptly after `stopListening()`).
 */
class AndroidSpeechDictationEngine(private val appContext: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isListening = false
    private var lastPartialText = ""
    private var deliveredFinal = false
    private var finalizeFallbackRunnable: Runnable? = null

    private var onPartialCallback: ((String) -> Unit)? = null
    private var onRmsLevelCallback: ((Float) -> Unit)? = null
    private var onFinalCallback: ((String) -> Unit)? = null
    private var onErrorCallback: ((String) -> Unit)? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(
        onPartial: (String) -> Unit,
        onRmsLevel: (Float) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            cancelFinalizeFallbackLocked()
            onPartialCallback = onPartial
            onRmsLevelCallback = onRmsLevel
            onFinalCallback = onFinal
            onErrorCallback = onError
            lastPartialText = ""
            deliveredFinal = false

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                isListening = false
                onError("この端末では音声認識サービスが利用できません")
                return@post
            }

            try {
                destroyRecognizerLocked()
                val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
                sr.setRecognitionListener(listener)
                recognizer = sr

                val languageTag = Locale.getDefault().toLanguageTag().ifBlank { "ja-JP" }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                }

                isListening = true
                sr.startListening(intent)
            } catch (e: Exception) {
                isListening = false
                destroyRecognizerLocked()
                onError("音声認識を開始できませんでした: ${e.localizedMessage ?: "エラー"}")
            }
        }
    }

    /**
     * Signals end-of-speech when the user releases the PTT button.
     */
    fun stopAndFinalize() {
        mainHandler.post {
            if (!isListening && deliveredFinal) return@post
            try {
                recognizer?.stopListening()
            } catch (_: Exception) {
            }

            cancelFinalizeFallbackLocked()
            val fallback = Runnable {
                if (!deliveredFinal) {
                    val text = lastPartialText.trim()
                    finishSessionLocked()
                    if (text.isNotEmpty()) {
                        onFinalCallback?.invoke(text)
                    } else {
                        onErrorCallback?.invoke("音声を認識できませんでした")
                    }
                }
            }
            finalizeFallbackRunnable = fallback
            mainHandler.postDelayed(fallback, 1600L)
        }
    }

    fun cancel() {
        mainHandler.post {
            deliveredFinal = true
            finishSessionLocked()
        }
    }

    fun destroy() {
        cancel()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (!isListening) return
            // rmsdB typically ranges from -2dB (silence) to 10dB+ (loud voice)
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            onRmsLevelCallback?.invoke(normalized)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val best = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (best.isNotEmpty()) {
                lastPartialText = best
                onPartialCallback?.invoke(best)
            }
        }

        override fun onResults(results: Bundle?) {
            if (deliveredFinal) return
            val best = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
                .ifEmpty { lastPartialText.trim() }

            finishSessionLocked()
            if (best.isNotEmpty()) {
                onFinalCallback?.invoke(best)
            } else {
                onErrorCallback?.invoke("音声を認識できませんでした")
            }
        }

        override fun onError(error: Int) {
            if (deliveredFinal) return
            val fallback = lastPartialText.trim()
            finishSessionLocked()
            if (fallback.isNotEmpty() && (
                    error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    )
            ) {
                onFinalCallback?.invoke(fallback)
                return
            }

            val message = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "音声が聞き取れませんでした"
                SpeechRecognizer.ERROR_AUDIO -> "マイクの取得に失敗しました"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "マイク権限が必要です"
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "音声認識のネットワークエラー"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "音声認識がビジー状態です"
                else -> "音声認識エラー (code=$error)"
            }
            onErrorCallback?.invoke(message)
        }
    }

    private fun finishSessionLocked() {
        deliveredFinal = true
        isListening = false
        cancelFinalizeFallbackLocked()
        onRmsLevelCallback?.invoke(0f)
        destroyRecognizerLocked()
    }

    private fun cancelFinalizeFallbackLocked() {
        finalizeFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        finalizeFallbackRunnable = null
    }

    private fun destroyRecognizerLocked() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }
}
