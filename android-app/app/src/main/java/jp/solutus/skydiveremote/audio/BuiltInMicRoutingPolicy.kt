package jp.solutus.skydiveremote.audio

import android.media.AudioDeviceInfo

/**
 * User-selectable microphone input source preference on Android.
 * Defaults to [BUILTIN] so Pixel 8 captures clean voice from its bottom microphone
 * while keeping Bluetooth earphones in high-quality A2DP stereo playback mode.
 */
enum class MicInputMode(
    val prefKey: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    BUILTIN("builtin", "本体マイク", "本体", "既定 · BT再生は高音質A2DP維持"),
    BLUETOOTH("bluetooth", "BTマイク", "BT", "イヤホンマイク（SCO通話品質）"),
    AUTO("auto", "OS自動", "自動", "Android標準ルーティングに従う"),
    MUTE("mute", "消音", "消音", "マイク入力を一時停止");

    fun next(bluetoothAvailable: Boolean): MicInputMode = when (this) {
        BUILTIN -> if (bluetoothAvailable) BLUETOOTH else AUTO
        BLUETOOTH -> AUTO
        AUTO -> MUTE
        MUTE -> BUILTIN
    }

    companion object {
        fun fromPref(value: String?): MicInputMode {
            val normalized = value?.trim()?.lowercase() ?: return BUILTIN
            return entries.firstOrNull { it.prefKey == normalized } ?: BUILTIN
        }
    }
}

/**
 * Pure, JVM-unit-testable descriptor for audio input devices so microphone selection
 * can be verified without Android runtime mocks.
 */
data class InputMicCandidate(
    val id: Int,
    val type: Int,
    val address: String = "",
    val productName: String = ""
)

/**
 * Resolves the preferred audio input device ID for each [MicInputMode].
 */
object BuiltInMicRoutingPolicy {
    fun selectPreferredMicId(
        candidates: List<InputMicCandidate>,
        mode: MicInputMode = MicInputMode.BUILTIN
    ): Int? = when (mode) {
        MicInputMode.BUILTIN -> selectPreferredBuiltInMicId(candidates)
        MicInputMode.BLUETOOTH -> selectPreferredBluetoothMicId(candidates)
        MicInputMode.AUTO, MicInputMode.MUTE -> null
    }

    fun selectPreferredBuiltInMicId(candidates: List<InputMicCandidate>): Int? {
        val builtIns = candidates.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (builtIns.isEmpty()) return null

        // Prefer the primary bottom speech microphone on Pixel devices when multiple built-in mics exist.
        builtIns.firstOrNull { it.address.equals("bottom", ignoreCase = true) }?.let { return it.id }
        builtIns.firstOrNull {
            val addr = it.address.lowercase()
            !addr.contains("back") && !addr.contains("top") && !addr.contains("rear")
        }?.let { return it.id }

        return builtIns.first().id
    }

    fun selectPreferredBluetoothMicId(candidates: List<InputMicCandidate>): Int? {
        candidates.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { return it.id }
        candidates.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }?.let { return it.id }
        return null
    }

    fun isBluetoothHeadsetType(deviceType: Int): Boolean {
        return deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER
    }
}
