package jp.solutus.skydiveremote.car

/**
 * Pure Kotlin Voice Activity Detector (VAD) state machine tuned for in-vehicle cabin audio.
 *
 * Consumes normalized RMS frame levels (`0f..1f`, matching [jp.solutus.skydiveremote.audio.Pcm16kTo24kResampler])
 * and decides when an active hands-free steering-wheel mic session should automatically stop.
 */
class CarVoiceActivityDetector(
    private val speechLevelThreshold: Float = 0.08f,
    private val speechActivationFrames: Int = 3,
    private val trailingSilenceTimeoutMs: Long = 1_800L,
    private val initialNoSpeechTimeoutMs: Long = 6_500L,
    private val maxSessionDurationMs: Long = 45_000L
) {
    enum class StopReason {
        NONE,
        TRAILING_SILENCE,
        INITIAL_NO_SPEECH,
        MAX_DURATION
    }

    data class Evaluation(
        val shouldStop: Boolean,
        val stopReason: StopReason,
        val hasDetectedSpeech: Boolean
    )

    private var initialized: Boolean = false
    private var sessionStartMs: Long = 0L
    private var consecutiveSpeechFrames: Int = 0
    private var hasDetectedSpeech: Boolean = false
    private var lastSpeechTimeMs: Long = 0L

    init {
        require(speechLevelThreshold in 0f..1f) { "speechLevelThreshold must be in 0f..1f" }
        require(speechActivationFrames >= 1) { "speechActivationFrames must be >= 1" }
        require(trailingSilenceTimeoutMs > 0L) { "trailingSilenceTimeoutMs must be > 0" }
        require(initialNoSpeechTimeoutMs > 0L) { "initialNoSpeechTimeoutMs must be > 0" }
        require(maxSessionDurationMs > 0L) { "maxSessionDurationMs must be > 0" }
    }

    fun reset(startTimeMs: Long) {
        initialized = true
        sessionStartMs = startTimeMs
        consecutiveSpeechFrames = 0
        hasDetectedSpeech = false
        lastSpeechTimeMs = startTimeMs
    }

    fun onAudioFrame(level: Float, nowMs: Long): Evaluation {
        if (!initialized) {
            reset(nowMs)
        }

        val safeNowMs = if (nowMs < sessionStartMs) sessionStartMs else nowMs
        val safeLevel = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)
        val isSpeechFrame = safeLevel >= speechLevelThreshold

        if (isSpeechFrame) {
            consecutiveSpeechFrames += 1
            if (hasDetectedSpeech || consecutiveSpeechFrames >= speechActivationFrames) {
                hasDetectedSpeech = true
                lastSpeechTimeMs = safeNowMs
            }
        } else {
            consecutiveSpeechFrames = 0
        }

        val sessionElapsedMs = safeNowMs - sessionStartMs
        if (sessionElapsedMs >= maxSessionDurationMs) {
            return Evaluation(
                shouldStop = true,
                stopReason = StopReason.MAX_DURATION,
                hasDetectedSpeech = hasDetectedSpeech
            )
        }

        if (hasDetectedSpeech) {
            if (!isSpeechFrame && (safeNowMs - lastSpeechTimeMs) >= trailingSilenceTimeoutMs) {
                return Evaluation(
                    shouldStop = true,
                    stopReason = StopReason.TRAILING_SILENCE,
                    hasDetectedSpeech = true
                )
            }
        } else {
            if (sessionElapsedMs >= initialNoSpeechTimeoutMs) {
                return Evaluation(
                    shouldStop = true,
                    stopReason = StopReason.INITIAL_NO_SPEECH,
                    hasDetectedSpeech = false
                )
            }
        }

        return Evaluation(
            shouldStop = false,
            stopReason = StopReason.NONE,
            hasDetectedSpeech = hasDetectedSpeech
        )
    }
}
