package jp.solutus.skydiveremote.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInMicRoutingPolicyTest {
    @Test
    fun selectsBuiltInBottomMicEvenWhenBluetoothAndWiredHeadsetsConnected() {
        val candidates = listOf(
            InputMicCandidate(id = 10, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, productName = "AirPods Pro"),
            InputMicCandidate(id = 11, type = AudioDeviceInfo.TYPE_BLE_HEADSET, productName = "Pixel Buds"),
            InputMicCandidate(id = 12, type = AudioDeviceInfo.TYPE_USB_HEADSET, productName = "USB-C Mic"),
            InputMicCandidate(id = 21, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "back"),
            InputMicCandidate(id = 20, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "bottom")
        )
        assertEquals(20, BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
    }

    @Test
    fun fallsBackToNonRearBuiltInMicWhenBottomAddressAbsent() {
        val candidates = listOf(
            InputMicCandidate(id = 10, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
            InputMicCandidate(id = 21, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "back"),
            InputMicCandidate(id = 22, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "")
        )
        assertEquals(22, BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
    }

    @Test
    fun returnsNullWhenOnlyBluetoothMicPresent() {
        val candidates = listOf(
            InputMicCandidate(id = 10, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        )
        assertNull(BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
        assertTrue(BuiltInMicRoutingPolicy.isBluetoothHeadsetType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(BuiltInMicRoutingPolicy.isBluetoothHeadsetType(AudioDeviceInfo.TYPE_BLE_HEADSET))
    }
}
