package jp.solutus.skydiveremote.voice

/**
 * Target application/mode selected via the Android target chips (Plan A).
 */
enum class VoiceTarget(
    val wireKey: String,
    val label: String,
    val description: String
) {
    AUTO("auto", "Auto", "Macの前面ウィンドウを自動判定"),
    SKYDIVE("skydive", "Skydive", "仮想マイクでSkydiveへ直接音声送信"),
    ANTIGRAVITY("antigravity", "Antigravity", "音声認識してAntigravityへ入力"),
    GEMINI("gemini", "Gemini", "音声認識してGeminiへ入力");

    companion object {
        fun fromPref(value: String?): VoiceTarget {
            val normalized = value?.trim()?.lowercase() ?: return AUTO
            return entries.firstOrNull { it.wireKey == normalized } ?: AUTO
        }
    }
}

/**
 * Live snapshot of the Mac's frontmost application broadcast via `"type": "active_target"`.
 */
data class MacActiveTarget(
    val resolved: String = "skydive",
    val route: String = "skydive_audio",
    val appName: String = "",
    val windowTitle: String = "",
    val hasTextInput: Boolean = false,
    val skydiveVisible: Boolean = false
) {
    val displayAppName: String
        get() = when {
            resolved == "skydive" -> if (skydiveVisible) "Skydive" else "Skydive (待機)"
            resolved == "antigravity" -> "Antigravity"
            resolved == "gemini" -> "Gemini"
            appName.isNotBlank() -> appName
            else -> "Mac"
        }

    companion object {
        val Unknown = MacActiveTarget()
    }
}

/**
 * Concrete execution path when the user presses the Push-to-Talk pad.
 */
sealed class EffectiveVoiceRoute {
    /**
     * Streams live PCM/ADPCM audio through Mac BlackHole 2ch (Method A dynamic mic switch).
     */
    data class SkydiveAudio(
        val wireTarget: String,
        val willAutoOpenSkydive: Boolean
    ) : EffectiveVoiceRoute()

    /**
     * Captures Japanese/system speech via Android SpeechRecognizer, then sends `"voice_text"`
     * to Mac where the host activates the target app (if explicit) and types the text.
     */
    data class TextDictation(
        val wireTarget: String,
        val displayTargetName: String
    ) : EffectiveVoiceRoute()
}

object VoiceTargetRouter {
    fun resolve(selected: VoiceTarget, macTarget: MacActiveTarget): EffectiveVoiceRoute {
        return when (selected) {
            VoiceTarget.SKYDIVE -> EffectiveVoiceRoute.SkydiveAudio(
                wireTarget = VoiceTarget.SKYDIVE.wireKey,
                willAutoOpenSkydive = !macTarget.skydiveVisible
            )

            VoiceTarget.ANTIGRAVITY -> EffectiveVoiceRoute.TextDictation(
                wireTarget = VoiceTarget.ANTIGRAVITY.wireKey,
                displayTargetName = "Antigravity"
            )

            VoiceTarget.GEMINI -> EffectiveVoiceRoute.TextDictation(
                wireTarget = VoiceTarget.GEMINI.wireKey,
                displayTargetName = "Gemini"
            )

            VoiceTarget.AUTO -> {
                val isTextRoute = macTarget.route == "text_injection" ||
                    macTarget.resolved == "antigravity" ||
                    macTarget.resolved == "gemini" ||
                    macTarget.resolved == "text" ||
                    macTarget.hasTextInput
                if (isTextRoute) {
                    EffectiveVoiceRoute.TextDictation(
                        wireTarget = VoiceTarget.AUTO.wireKey,
                        displayTargetName = macTarget.displayAppName
                    )
                } else {
                    EffectiveVoiceRoute.SkydiveAudio(
                        wireTarget = VoiceTarget.AUTO.wireKey,
                        willAutoOpenSkydive = !macTarget.skydiveVisible
                    )
                }
            }
        }
    }
}
