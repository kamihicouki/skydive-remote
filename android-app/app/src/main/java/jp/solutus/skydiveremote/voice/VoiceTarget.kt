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
    SKYDIVE("skydive", "Skydive", "Skydiveへ音声またはテキスト指示を送信"),
    ANTIGRAVITY("antigravity", "Antigravity", "音声認識してAntigravityへ入力"),
    GEMINI("gemini", "Gemini", "Web Geminiのマイクを直接開始し音声送信");

    fun next(): VoiceTarget = when (this) {
        AUTO -> SKYDIVE
        SKYDIVE -> ANTIGRAVITY
        ANTIGRAVITY -> GEMINI
        GEMINI -> AUTO
    }

    companion object {
        fun fromPref(value: String?): VoiceTarget {
            val normalized = value?.trim()?.lowercase() ?: return AUTO
            return entries.firstOrNull { it.wireKey == normalized } ?: AUTO
        }
    }
}

/**
 * Microphone button interaction mode:
 * - [HOLD]: Traditional Push-to-Talk (active while finger is pressed down, stops/sends on release).
 * - [TOGGLE]: Tap once to start listening/transmitting, tap again to stop and submit.
 */
enum class MicTriggerMode(
    val prefKey: String,
    val shortLabel: String,
    val toastDescription: String
) {
    HOLD("hold", "ホールド", "マイク方式: ホールド（押している間だけ入力）"),
    TOGGLE("toggle", "トグル", "マイク方式: トグル（タップで開始 / 再タップで停止・送信）");

    fun next(): MicTriggerMode = when (this) {
        HOLD -> TOGGLE
        TOGGLE -> HOLD
    }

    companion object {
        fun fromPref(value: String?): MicTriggerMode {
            val normalized = value?.trim()?.lowercase() ?: return HOLD
            return entries.firstOrNull { it.prefKey == normalized } ?: HOLD
        }
    }
}

/**
 * Delivery transport when targeting OpenAI Skydive (`com.openai.sky.dive`):
 * - [LIVE_VOICE]: Streams live audio via `BlackHole 2ch` and automatically unmutes/mutes Skydive (`⌘D`).
 * - [TEXT_DICTATION]: Recognizes speech on Android and types into Skydive's `"Control computer"` input box.
 */
enum class SkydiveInputMode(
    val prefKey: String,
    val shortLabel: String,
    val toastDescription: String
) {
    LIVE_VOICE("live_voice", "ライブ音声", "Skydive入力: ライブ音声（BlackHole + ⌘D 自動ミュート解除）"),
    TEXT_DICTATION("text_dictation", "テキスト認識", "Skydive入力: 音声認識テキスト（Control computer欄へ入力）");

    fun next(): SkydiveInputMode = when (this) {
        LIVE_VOICE -> TEXT_DICTATION
        TEXT_DICTATION -> LIVE_VOICE
    }

    companion object {
        fun fromPref(value: String?): SkydiveInputMode {
            val normalized = value?.trim()?.lowercase() ?: return LIVE_VOICE
            return entries.firstOrNull { it.prefKey == normalized } ?: LIVE_VOICE
        }
    }
}

/**
 * Live snapshot of the Mac's frontmost application and Skydive state broadcast via `"type": "active_target"`.
 */
data class MacActiveTarget(
    val resolved: String = "skydive",
    val route: String = "skydive_audio",
    val appName: String = "",
    val windowTitle: String = "",
    val hasTextInput: Boolean = false,
    val skydiveVisible: Boolean = false,
    val skydiveOverlayState: String = "hidden",
    val skydiveMicState: String = "unknown"
) {
    val isSkydiveMicUnmuted: Boolean
        get() = skydiveMicState == "unmuted"

    val displayAppName: String
        get() = when {
            resolved == "skydive" -> when {
                isSkydiveMicUnmuted -> "Skydive (マイクON)"
                skydiveOverlayState == "active_composer" -> "Skydive (ミュート中)"
                skydiveOverlayState == "passive_pill" || skydiveVisible -> "Skydive (待機バー)"
                else -> "Skydive (未表示)"
            }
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
 * Concrete execution path when the user activates the microphone pad.
 */
sealed class EffectiveVoiceRoute {
    /**
     * Streams live PCM/ADPCM audio through Mac BlackHole 2ch + automatic Skydive Unmute/Mute (`⌘D`).
     */
    data class SkydiveAudio(
        val wireTarget: String,
        val willAutoOpenSkydive: Boolean
    ) : EffectiveVoiceRoute()

    /**
     * Captures speech via Android SpeechRecognizer, then sends `"voice_text"`
     * to Mac where the host activates the target app and types the text.
     */
    data class TextDictation(
        val wireTarget: String,
        val displayTargetName: String
    ) : EffectiveVoiceRoute()
}

object VoiceTargetRouter {
    fun isTargetingSkydive(selected: VoiceTarget, macTarget: MacActiveTarget): Boolean {
        if (selected == VoiceTarget.SKYDIVE) return true
        if (selected != VoiceTarget.AUTO) return false
        val isGeminiRoute = macTarget.route == "gemini_audio" || macTarget.resolved == "gemini"
        if (isGeminiRoute) return false
        val isTextRoute = macTarget.route == "text_injection" ||
            macTarget.resolved == "antigravity" ||
            macTarget.resolved == "text" ||
            macTarget.hasTextInput
        return !isTextRoute
    }

    fun resolve(
        selected: VoiceTarget,
        macTarget: MacActiveTarget,
        skydiveInputMode: SkydiveInputMode = SkydiveInputMode.LIVE_VOICE
    ): EffectiveVoiceRoute {
        val needsSkydiveActivation = !macTarget.isSkydiveMicUnmuted &&
            (!macTarget.skydiveVisible ||
                macTarget.skydiveOverlayState != "active_composer" ||
                macTarget.skydiveMicState == "muted")

        return when (selected) {
            VoiceTarget.SKYDIVE -> when (skydiveInputMode) {
                SkydiveInputMode.LIVE_VOICE -> EffectiveVoiceRoute.SkydiveAudio(
                    wireTarget = VoiceTarget.SKYDIVE.wireKey,
                    willAutoOpenSkydive = needsSkydiveActivation
                )
                SkydiveInputMode.TEXT_DICTATION -> EffectiveVoiceRoute.TextDictation(
                    wireTarget = VoiceTarget.SKYDIVE.wireKey,
                    displayTargetName = "Skydive"
                )
            }

            VoiceTarget.ANTIGRAVITY -> EffectiveVoiceRoute.TextDictation(
                wireTarget = VoiceTarget.ANTIGRAVITY.wireKey,
                displayTargetName = "Antigravity"
            )

            VoiceTarget.GEMINI -> EffectiveVoiceRoute.SkydiveAudio(
                wireTarget = VoiceTarget.GEMINI.wireKey,
                willAutoOpenSkydive = false
            )

            VoiceTarget.AUTO -> {
                val isGeminiAudio = macTarget.route == "gemini_audio" ||
                    macTarget.resolved == "gemini"
                val isTextRoute = !isGeminiAudio && (
                    macTarget.route == "text_injection" ||
                        macTarget.resolved == "antigravity" ||
                        macTarget.resolved == "text" ||
                        macTarget.hasTextInput
                    )
                when {
                    isGeminiAudio -> EffectiveVoiceRoute.SkydiveAudio(
                        wireTarget = VoiceTarget.AUTO.wireKey,
                        willAutoOpenSkydive = false
                    )
                    isTextRoute -> EffectiveVoiceRoute.TextDictation(
                        wireTarget = VoiceTarget.AUTO.wireKey,
                        displayTargetName = macTarget.displayAppName
                    )
                    else -> when (skydiveInputMode) {
                        SkydiveInputMode.LIVE_VOICE -> EffectiveVoiceRoute.SkydiveAudio(
                            wireTarget = VoiceTarget.AUTO.wireKey,
                            willAutoOpenSkydive = needsSkydiveActivation
                        )
                        SkydiveInputMode.TEXT_DICTATION -> EffectiveVoiceRoute.TextDictation(
                            wireTarget = VoiceTarget.SKYDIVE.wireKey,
                            displayTargetName = "Skydive"
                        )
                    }
                }
            }
        }
    }
}
