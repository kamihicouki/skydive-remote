package jp.solutus.skydiveremote.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class MicMeterLevelTest {
    @Test
    fun silenceMapsToZero() {
        assertEquals(0f, DuplexAudioEngine.rmsToMeterLevel(0f), 1e-4f)
        assertEquals(0f, DuplexAudioEngine.rmsToMeterLevel(-0.1f), 1e-4f)
        // -70 dBFS ambient floor stays 0
        val minus70Db = 10.0.pow(-70.0 / 20.0).toFloat()
        assertEquals(0f, DuplexAudioEngine.rmsToMeterLevel(minus70Db), 1e-4f)
    }

    @Test
    fun deskAndCarDistanceSpeechVisiblyMovesMeter() {
        // -45 dBFS quiet/distant speech -> ~0.35 (well above 0.05 UI floor)
        val minus45Db = 10.0.pow(-45.0 / 20.0).toFloat()
        val quietLevel = DuplexAudioEngine.rmsToMeterLevel(minus45Db)
        assertTrue("Expected -45 dBFS to exceed 0.30, got $quietLevel", quietLevel > 0.30f && quietLevel < 0.45f)

        // -26 dBFS normal speech -> ~0.75
        val minus26Db = 10.0.pow(-26.0 / 20.0).toFloat()
        val normalLevel = DuplexAudioEngine.rmsToMeterLevel(minus26Db)
        assertTrue("Expected -26 dBFS to exceed 0.70, got $normalLevel", normalLevel > 0.70f && normalLevel < 0.85f)
    }

    @Test
    fun loudSpeechClampsToOne() {
        val minus10Db = 10.0.pow(-10.0 / 20.0).toFloat()
        assertEquals(1f, DuplexAudioEngine.rmsToMeterLevel(minus10Db), 1e-4f)
        assertEquals(1f, DuplexAudioEngine.rmsToMeterLevel(1f), 1e-4f)
    }
}
