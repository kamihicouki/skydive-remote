package jp.solutus.skydiveremote.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTargetRoutingTest {
    @Test
    fun parsesPreferenceValuesWithExpectedDefaults() {
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref(null))
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref(""))
        assertEquals(VoiceTarget.SKYDIVE, VoiceTarget.fromPref("skydive"))
        assertEquals(VoiceTarget.ANTIGRAVITY, VoiceTarget.fromPref("antigravity"))
        assertEquals(VoiceTarget.GEMINI, VoiceTarget.fromPref("GEMINI"))
        assertEquals(VoiceTarget.AUTO, VoiceTarget.fromPref("unknown"))

        assertEquals(MicTriggerMode.HOLD, MicTriggerMode.fromPref(null))
        assertEquals(MicTriggerMode.TOGGLE, MicTriggerMode.fromPref("toggle"))
        assertEquals(MicTriggerMode.TOGGLE, MicTriggerMode.HOLD.next())
        assertEquals(MicTriggerMode.HOLD, MicTriggerMode.TOGGLE.next())

        assertEquals(SkydiveInputMode.LIVE_VOICE, SkydiveInputMode.fromPref(null))
        assertEquals(SkydiveInputMode.TEXT_DICTATION, SkydiveInputMode.fromPref("text_dictation"))
        assertEquals(SkydiveInputMode.TEXT_DICTATION, SkydiveInputMode.LIVE_VOICE.next())
    }

    @Test
    fun autoRoutesToTextDictationWhenAntigravityIsFrontmost() {
        val macState = MacActiveTarget(
            resolved = "antigravity",
            route = "text_injection",
            appName = "Antigravity",
            hasTextInput = true,
            skydiveVisible = true,
            skydiveOverlayState = "passive_pill",
            skydiveMicState = "muted"
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.AUTO, macState)
        assertTrue(route is EffectiveVoiceRoute.TextDictation)
        val textRoute = route as EffectiveVoiceRoute.TextDictation
        assertEquals("auto", textRoute.wireTarget)
        assertEquals("Antigravity", textRoute.displayTargetName)
        assertFalse(VoiceTargetRouter.isTargetingSkydive(VoiceTarget.AUTO, macState))
    }

    @Test
    fun skydivePassivePillOrMutedComposerFlagsAutoUnmuteActivation() {
        val passivePillState = MacActiveTarget(
            resolved = "skydive",
            route = "skydive_audio",
            appName = "Finder",
            hasTextInput = false,
            skydiveVisible = true,
            skydiveOverlayState = "passive_pill",
            skydiveMicState = "muted"
        )
        val route = VoiceTargetRouter.resolve(VoiceTarget.SKYDIVE, passivePillState)
        assertTrue(route is EffectiveVoiceRoute.SkydiveAudio)
        val audioRoute = route as EffectiveVoiceRoute.SkydiveAudio
        assertEquals("skydive", audioRoute.wireTarget)
        assertTrue("Passive pill is muted and must trigger auto-unmute", audioRoute.willAutoOpenSkydive)

        val unmutedComposerState = MacActiveTarget(
            resolved = "skydive",
            route = "skydive_audio",
            appName = "Skydive",
            hasTextInput = false,
            skydiveVisible = true,
            skydiveOverlayState = "active_composer",
            skydiveMicState = "unmuted"
        )
        val unmutedRoute = VoiceTargetRouter.resolve(VoiceTarget.SKYDIVE, unmutedComposerState)
        assertTrue(unmutedRoute is EffectiveVoiceRoute.SkydiveAudio)
        assertFalse((unmutedRoute as EffectiveVoiceRoute.SkydiveAudio).willAutoOpenSkydive)
    }

    @Test
    fun skydiveTextDictationModeRoutesSkydiveToControlComputerTextInput() {
        val macState = MacActiveTarget(
            resolved = "antigravity",
            route = "text_injection",
            appName = "Antigravity",
            hasTextInput = true,
            skydiveVisible = true,
            skydiveOverlayState = "passive_pill",
            skydiveMicState = "muted"
        )
        val route = VoiceTargetRouter.resolve(
            selected = VoiceTarget.SKYDIVE,
            macTarget = macState,
            skydiveInputMode = SkydiveInputMode.TEXT_DICTATION
        )
        assertTrue(route is EffectiveVoiceRoute.TextDictation)
        val textRoute = route as EffectiveVoiceRoute.TextDictation
        assertEquals("skydive", textRoute.wireTarget)
        assertEquals("Skydive", textRoute.displayTargetName)
    }

    @Test
    fun explicitGeminiAndAutoWebGeminiRouteToLiveBlackHoleAudio() {
        val skydiveMacState = MacActiveTarget(
            resolved = "skydive",
            route = "skydive_audio",
            appName = "Skydive",
            hasTextInput = false,
            skydiveVisible = true,
            skydiveOverlayState = "active_composer",
            skydiveMicState = "unmuted"
        )
        val explicitRoute = VoiceTargetRouter.resolve(
            selected = VoiceTarget.GEMINI,
            macTarget = skydiveMacState,
            skydiveInputMode = SkydiveInputMode.LIVE_VOICE
        )
        assertTrue(explicitRoute is EffectiveVoiceRoute.SkydiveAudio)
        val explicitAudio = explicitRoute as EffectiveVoiceRoute.SkydiveAudio
        assertEquals("gemini", explicitAudio.wireTarget)
        assertFalse(explicitAudio.willAutoOpenSkydive)

        val geminiBrowserState = MacActiveTarget(
            resolved = "gemini",
            route = "gemini_audio",
            appName = "Google Chrome",
            windowTitle = "Google Gemini - Google Chrome",
            hasTextInput = true,
            skydiveVisible = false
        )
        val autoRoute = VoiceTargetRouter.resolve(
            selected = VoiceTarget.AUTO,
            macTarget = geminiBrowserState,
            skydiveInputMode = SkydiveInputMode.LIVE_VOICE
        )
        assertTrue(autoRoute is EffectiveVoiceRoute.SkydiveAudio)
        val autoAudio = autoRoute as EffectiveVoiceRoute.SkydiveAudio
        assertEquals("auto", autoAudio.wireTarget)
        assertFalse(autoAudio.willAutoOpenSkydive)
        assertFalse(VoiceTargetRouter.isTargetingSkydive(VoiceTarget.AUTO, geminiBrowserState))
    }
}
