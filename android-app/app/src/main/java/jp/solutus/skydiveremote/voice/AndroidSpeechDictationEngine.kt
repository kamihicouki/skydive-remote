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
 * Pure, JVM-unit-testable transcript accumulator used to stitch multiple recognition segments
 * seamlessly when the user speaks in Toggle mode with natural thinking pauses.
 */
class TranscriptAccumulator {
    private val committedSegments = mutableListOf<String>()
    private var currentPartial: String = ""

    fun reset() {
        committedSegments.clear()
        currentPartial = ""
    }

    fun onPartial(partial: String): String {
        val trimmed = partial.trim()
        if (trimmed.isNotEmpty()) {
            currentPartial = trimmed
        }
        return previewText()
    }

    fun commitSegment(segment: String? = null): String {
        val chosen = segment?.trim().orEmpty().ifEmpty { currentPartial.trim() }
        if (chosen.isNotEmpty()) {
            committedSegments.add(chosen)
        }
        currentPartial = ""
        return previewText()
    }

    fun hasAnyContent(): Boolean = committedSegments.isNotEmpty() || currentPartial.isNotBlank()

    fun previewText(): String {
        val parts = buildList {
            addAll(committedSegments)
            if (currentPartial.isNotBlank()) add(currentPartial)
        }
        return joinNaturalSegments(parts)
    }

    fun consumeFinalTranscript(latestResult: String? = null): String {
        if (!latestResult.isNullOrBlank()) {
            committedSegments.add(latestResult.trim())
            currentPartial = ""
        } else if (currentPartial.isNotBlank()) {
            committedSegments.add(currentPartial.trim())
            currentPartial = ""
        }
        val finalString = joinNaturalSegments(committedSegments)
        reset()
        return finalString
    }

    companion object {
        fun joinNaturalSegments(segments: List<String>): String {
            if (segments.isEmpty()) return ""
            val sb = StringBuilder()
            for (raw in segments) {
                val seg = raw.trim()
                if (seg.isEmpty()) continue
                if (sb.isNotEmpty()) {
                    val prevLast = sb.last()
                    val nextFirst = seg.first()
                    val bothAsciiWord = (prevLast.code < 128 && prevLast.isLetterOrDigit()) &&
                        (nextFirst.code < 128 && nextFirst.isLetterOrDigit())
                    sb.append(if (bothAsciiWord) " " else " ")
                }
                sb.append(seg)
            }
            return sb.toString().trim()
        }
    }
}

/**
 * Push-to-Talk & Toggle-mode friendly wrapper around Android's built-in [SpeechRecognizer].
 *
 * - In **Hold mode** (`continuousUntilStopped = false`), captures a single utterance while held
 *   and finalizes immediately on release.
 * - In **Toggle mode** (`continuousUntilStopped = true`), accumulates recognized segments across
 *   natural pauses (restarting `SpeechRecognizer` transparently on intermediate silence cutoffs)
 *   and delivers the complete stitched transcript once the user taps Toggle OFF.
 */
class AndroidSpeechDictationEngine(private val appContext: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val accumulator = TranscriptAccumulator()
    private var recognizer: SpeechRecognizer? = null
    private var isListening = false
    private var continuousMode = false
    private var userRequestedStop = false
    private var deliveredFinal = false
    private var finalizeFallbackRunnable: Runnable? = null
    private var restartRunnable: Runnable? = null

    private var onPartialCallback: ((String) -> Unit)? = null
    private var onRmsLevelCallback: ((Float) -> Unit)? = null
    private var onFinalCallback: ((String) -> Unit)? = null
    private var onErrorCallback: ((String) -> Unit)? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(
        continuousUntilStopped: Boolean = false,
        onPartial: (String) -> Unit,
        onRmsLevel: (Float) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            cancelPendingTimersLocked()
            accumulator.reset()
            onPartialCallback = onPartial
            onRmsLevelCallback = onRmsLevel
            onFinalCallback = onFinal
            onErrorCallback = onError
            continuousMode = continuousUntilStopped
            userRequestedStop = false
            deliveredFinal = false

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                isListening = false
                onError("この端末では音声認識サービスが利用できません")
                return@post
            }

            startRecognizerInstanceLocked()
        }
    }

    /**
     * Signals end-of-speech when the user releases the Hold button or taps Toggle OFF.
     */
    fun stopAndFinalize() {
        mainHandler.post {
            if (deliveredFinal) return@post
            userRequestedStop = true
            restartRunnable?.let { mainHandler.removeCallbacks(it) }
            restartRunnable = null

            if (!isListening && accumulator.hasAnyContent()) {
                val text = accumulator.consumeFinalTranscript()
                finishSessionLocked()
                if (text.isNotEmpty()) {
                    onFinalCallback?.invoke(text)
                } else {
                    onErrorCallback?.invoke("音声を認識できませんでした")
                }
                return@post
            }

            try {
                recognizer?.stopListening()
            } catch (_: Exception) {
            }

            cancelFinalizeFallbackLocked()
            val timeoutMs = if (continuousMode && accumulator.hasAnyContent()) 1000L else 1500L
            val fallback = Runnable {
                if (!deliveredFinal) {
                    val text = accumulator.consumeFinalTranscript()
                    finishSessionLocked()
                    if (text.isNotEmpty()) {
                        onFinalCallback?.invoke(text)
                    } else {
                        onErrorCallback?.invoke("音声を認識できませんでした")
                    }
                }
            }
            finalizeFallbackRunnable = fallback
            mainHandler.postDelayed(fallback, timeoutMs)
        }
    }

    fun cancel() {
        mainHandler.post {
            deliveredFinal = true
            userRequestedStop = true
            accumulator.reset()
            finishSessionLocked()
        }
    }

    fun destroy() {
        cancel()
    }

    private fun startRecognizerInstanceLocked() {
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
                if (continuousMode) {
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L)
                }
            }

            isListening = true
            sr.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            destroyRecognizerLocked()
            if (accumulator.hasAnyContent()) {
                val text = accumulator.consumeFinalTranscript()
                finishSessionLocked()
                onFinalCallback?.invoke(text)
            } else {
                finishSessionLocked()
                onErrorCallback?.invoke("音声認識を開始できませんでした: ${e.localizedMessage ?: "エラー"}")
            }
        }
    }

    private fun scheduleContinuousRestartLocked(delayMs: Long = 75L) {
        isListening = false
        destroyRecognizerLocked()
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            restartRunnable = null
            if (!deliveredFinal && continuousMode && !userRequestedStop) {
                startRecognizerInstanceLocked()
            }
        }
        restartRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (!isListening) return
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            onRmsLevelCallback?.invoke(normalized)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (deliveredFinal) return
            val best = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (best.isNotEmpty()) {
                val preview = accumulator.onPartial(best)
                onPartialCallback?.invoke(preview)
            }
        }

        override fun onResults(results: Bundle?) {
            if (deliveredFinal) return
            val segment = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()

            // In Toggle mode, keep listening across pauses until the user explicitly taps Stop
            if (continuousMode && !userRequestedStop) {
                val preview = accumulator.commitSegment(segment)
                if (preview.isNotEmpty()) {
                    onPartialCallback?.invoke(preview)
                }
                scheduleContinuousRestartLocked(delayMs = 65L)
                return
            }

            val finalText = accumulator.consumeFinalTranscript(segment.ifEmpty { null })
            finishSessionLocked()
            if (finalText.isNotEmpty()) {
                onFinalCallback?.invoke(finalText)
            } else {
                onErrorCallback?.invoke("音声を認識できませんでした")
            }
        }

        override fun onError(error: Int) {
            if (deliveredFinal) return

            val isSilenceOrNoMatch = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

            // In Toggle mode while still active, silently chain a fresh recognition window on pauses
            if (continuousMode && !userRequestedStop && (isSilenceOrNoMatch || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                val preview = accumulator.commitSegment(null)
                if (preview.isNotEmpty()) {
                    onPartialCallback?.invoke(preview)
                }
                scheduleContinuousRestartLocked(delayMs = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 220L else 85L)
                return
            }

            val fallback = accumulator.consumeFinalTranscript()
            finishSessionLocked()
            if (fallback.isNotEmpty() && isSilenceOrNoMatch) {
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
        cancelPendingTimersLocked()
        onRmsLevelCallback?.invoke(0f)
        destroyRecognizerLocked()
    }

    private fun cancelPendingTimersLocked() {
        cancelFinalizeFallbackLocked()
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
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
