package jp.solutus.skydiveremote.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTargetRoutingTest {
    @Test
    fun parsesPreferenceValuesWithAutoDefault() {
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref(null))
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref(""))
        assertEquals(VoiceTarget.SKYDIVE, VoiceTarget.fromPref("skydive"))
        assertEquals(VoiceTarget.ANTIGRAVITY, VoiceTarget.fromPref("antigravity"))
        assertEquals(VoiceTarget.GEMINI, VoiceTarget.fromPref("GEMINI"))
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref("unknown"))
    }

    @Test
    fun autoRoutesToTextDictationWhenAntigravityIsFrontmost() {
        val macState = MacActiveTarget(
            resolved = "antigravity",
            route = "text_injection",
            appName = "Antigravity",
            hasTextInput = true,
            skydiveVisible = false
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.AUTO, macState)
        assertTrue(route is EffectiveVoiceRoute.TextDictation)
        val textRoute = route as EffectiveVoiceRoute.TextDictation
        assertEquals("auto", textRoute.wireTarget)
        assertEquals("Antigravity", textRoute.displayTargetName)
    }

    @Test
    fun autoRoutesToSkydiveAudioWithAutoOpenWhenDesktopIsFrontmost() {
        val macState = MacActiveTarget(
            resolved = "skydive",
            route = "skydive_audio",
            appName = "Finder",
            hasTextInput = false,
            skydiveVisible = false
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.AUTO, macState)
        assertTrue(route is EffectiveVoiceRoute.SkydiveAudio)
        val audioRoute = route as EffectiveVoiceRoute.SkydiveAudio
        assertEquals("auto", audioRoute.wireTarget)
        assertTrue(audioRoute.willAutoOpenSkydive)
    }

    @Test
    fun explicitSkydiveDoesNotFlagAutoOpenWhenSkydiveAlreadyVisible() {
        val macState = MacActiveTarget(
            resolved = "antigravity",
            route = "text_injection",
            appName = "Antigravity",
            hasTextInput = true,
            skydiveVisible = true
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.SKYDIVE, macState)
        assertTrue(route is EffectiveVoiceRoute.SkydiveAudio)
        val audioRoute = route as EffectiveVoiceRoute.SkydiveAudio
        assertEquals("skydive", audioRoute.wireTarget)
        assertFalse(audioRoute.willAutoOpenSkydive)
    }

    @Test
    fun explicitGeminiAlwaysRoutesToTextDictationWithGeminiTarget() {
        val macState = MacActiveTarget(
            resolved = "skydive",
            route = "skydive_audio",
            appName = "ChatGPT",
            hasTextInput = false,
            skydiveVisible = true
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.GEMINI, macState)
        assertTrue(route is EffectiveVoiceRoute.TextDictation)
        val textRoute = route as EffectiveVoiceRoute.TextDictation
        assertEquals("gemini", textRoute.wireTarget)
        assertEquals("Gemini", textRoute.displayTargetName)
    }
}
