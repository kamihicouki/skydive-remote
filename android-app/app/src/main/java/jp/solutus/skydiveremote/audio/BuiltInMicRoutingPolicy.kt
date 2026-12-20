package jp.solutus.skydiveremote.audio

import android.media.AudioDeviceInfo

/**
 * Pure, JVM-unit-testable descriptor for audio input devices so built-in microphone selection
 * can be verified without Android runtime mocks.
 */
data class InputMicCandidate(
    val id: Int,
    val type: Int,
    val address: String = "",
    val productName: String = ""
)

/**
 * Enforces the user preference: always capture voice from the phone's built-in microphone
 * (`TYPE_BUILTIN_MIC`) even when Bluetooth earphones/headsets (SCO / BLE / A2DP) or wired
 * headsets are connected, while leaving media playback free to route to Bluetooth A2DP.
 */
object BuiltInMicRoutingPolicy {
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

    fun isBluetoothHeadsetType(deviceType: Int): Boolean {
        return deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER
    }
}
