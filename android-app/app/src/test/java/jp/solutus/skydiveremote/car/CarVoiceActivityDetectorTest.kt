package jp.solutus.skydiveremote.car

import jp.solutus.skydiveremote.car.CarVoiceActivityDetector.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarVoiceActivityDetectorTest {

    @Test
    fun stopsAfterInitialNoSpeechTimeoutWhenUserNeverSpeaks() {
        val vad = CarVoiceActivityDetector()
        vad.reset(startTimeMs = 10_000L)

        // Quiet cabin noise below 0.08f threshold for 6.48s
        var now = 10_020L
        while (now < 16_500L) {
            val eval = vad.onAudioFrame(level = 0.03f, nowMs = now)
            assertFalse("Should not stop before 6.5s (t=${now - 10_000L}ms)", eval.shouldStop)
            assertEquals(StopReason.NONE, eval.stopReason)
            assertFalse(eval.hasDetectedSpeech)
            now += 20L
        }

        val timeoutEval = vad.onAudioFrame(level = 0.02f, nowMs = 16_500L)
        assertTrue(timeoutEval.shouldStop)
        assertEquals(StopReason.INITIAL_NO_SPEECH, timeoutEval.stopReason)
        assertFalse(timeoutEval.hasDetectedSpeech)
    }

    @Test
    fun rejectsTransientClickPopsShorterThanActivationFrames() {
        val vad = CarVoiceActivityDetector(
            speechLevelThreshold = 0.08f,
            speechActivationFrames = 3,
            trailingSilenceTimeoutMs = 1_800L,
            initialNoSpeechTimeoutMs = 6_500L
        )
        vad.reset(startTimeMs = 0L)

        // Two loud frames (40 ms click/pop) followed by silence must NOT activate speech
        assertFalse(vad.onAudioFrame(0.35f, 1_000L).hasDetectedSpeech)
        assertFalse(vad.onAudioFrame(0.30f, 1_020L).hasDetectedSpeech)
        val afterPop = vad.onAudioFrame(0.02f, 1_040L)
        assertFalse(afterPop.hasDetectedSpeech)
        assertFalse(afterPop.shouldStop)

        // Even 2s later, trailing silence must NOT fire because speech was never confirmed
        val later = vad.onAudioFrame(0.02f, 3_500L)
        assertFalse(later.hasDetectedSpeech)
        assertFalse(later.shouldStop)

        // Another 2-frame bump still fails activation; initial no-speech fires at 6.5s
        assertFalse(vad.onAudioFrame(0.40f, 4_000L).hasDetectedSpeech)
        assertFalse(vad.onAudioFrame(0.40f, 4_020L).hasDetectedSpeech)
        assertFalse(vad.onAudioFrame(0.01f, 4_040L).hasDetectedSpeech)

        val finalEval = vad.onAudioFrame(0.01f, 6_500L)
        assertTrue(finalEval.shouldStop)
        assertEquals(StopReason.INITIAL_NO_SPEECH, finalEval.stopReason)
        assertFalse(finalEval.hasDetectedSpeech)
    }

    @Test
    fun stopsAfterTrailingSilenceFollowingConfirmedSpeech() {
        val vad = CarVoiceActivityDetector()
        vad.reset(startTimeMs = 1_000L)

        // 3 consecutive speech frames activate speech at t = 1_240 ms
        assertFalse(vad.onAudioFrame(0.15f, 1_200L).hasDetectedSpeech)
        assertFalse(vad.onAudioFrame(0.22f, 1_220L).hasDetectedSpeech)
        val activated = vad.onAudioFrame(0.18f, 1_240L)
        assertTrue(activated.hasDetectedSpeech)
        assertFalse(activated.shouldStop)

        // Silence for 1,780 ms -> still listening
        val justBefore = vad.onAudioFrame(0.02f, 3_020L)
        assertFalse(justBefore.shouldStop)
        assertEquals(StopReason.NONE, justBefore.stopReason)
        assertTrue(justBefore.hasDetectedSpeech)

        // Silence reaches 1,800 ms at t = 3_040 ms -> auto-stop
        val stopped = vad.onAudioFrame(0.02f, 3_040L)
        assertTrue(stopped.shouldStop)
        assertEquals(StopReason.TRAILING_SILENCE, stopped.stopReason)
        assertTrue(stopped.hasDetectedSpeech)
    }

    @Test
    fun speechContinuationResetsTrailingSilenceTimer() {
        val vad = CarVoiceActivityDetector()
        vad.reset(startTimeMs = 0L)

        // Confirm speech at t = 240 ms
        vad.onAudioFrame(0.16f, 200L)
        vad.onAudioFrame(0.20f, 220L)
        assertTrue(vad.onAudioFrame(0.19f, 240L).hasDetectedSpeech)

        // Pause for 1.4 s (under 1.8 s timeout)
        val midPause = vad.onAudioFrame(0.01f, 1_640L)
        assertFalse(midPause.shouldStop)

        // User resumes speaking at t = 1_700 ms
        val resumed = vad.onAudioFrame(0.25f, 1_700L)
        assertFalse(resumed.shouldStop)
        assertTrue(resumed.hasDetectedSpeech)

        // At t = 2_500 ms (would have exceeded 1.8 s from original 240 ms), must stay active
        val stillActive = vad.onAudioFrame(0.02f, 2_500L)
        assertFalse(stillActive.shouldStop)

        // At t = 3_480 ms (1,780 ms after 1_700 ms), still active
        assertFalse(vad.onAudioFrame(0.02f, 3_480L).shouldStop)

        // At t = 3_500 ms (1,800 ms after 1_700 ms), stops for trailing silence
        val stopped = vad.onAudioFrame(0.02f, 3_500L)
        assertTrue(stopped.shouldStop)
        assertEquals(StopReason.TRAILING_SILENCE, stopped.stopReason)
        assertTrue(stopped.hasDetectedSpeech)
    }

    @Test
    fun enforcesMaxSessionDurationSafetyCutoffDuringContinuousSpeech() {
        val vad = CarVoiceActivityDetector()
        vad.reset(startTimeMs = 5_000L)

        // Continuous speaking for 44.5 seconds
        var t = 5_100L
        while (t < 50_000L) {
            val eval = vad.onAudioFrame(level = 0.25f, nowMs = t)
            assertFalse("Should not trigger max duration before 45s", eval.shouldStop)
            t += 200L
        }

        // At exactly 45.0s elapsed (t = 50_000 ms), hard cap fires
        val capped = vad.onAudioFrame(level = 0.25f, nowMs = 50_000L)
        assertTrue(capped.shouldStop)
        assertEquals(StopReason.MAX_DURATION, capped.stopReason)
        assertTrue(capped.hasDetectedSpeech)
    }

    @Test
    fun resetClearsPreviousStateAndHandlesNaNLevels() {
        val vad = CarVoiceActivityDetector()
        vad.reset(startTimeMs = 0L)
        vad.onAudioFrame(0.2f, 20L)
        vad.onAudioFrame(0.2f, 40L)
        assertTrue(vad.onAudioFrame(0.2f, 60L).hasDetectedSpeech)

        // Reset for a fresh session
        vad.reset(startTimeMs = 100_000L)
        val afterReset = vad.onAudioFrame(Float.NaN, 100_020L)
        assertFalse(afterReset.shouldStop)
        assertFalse(afterReset.hasDetectedSpeech)
        assertEquals(StopReason.NONE, afterReset.stopReason)
    }
}
