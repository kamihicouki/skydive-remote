package jp.solutus.skydiveremote.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BuiltInMicRoutingPolicyTest {
    @Test
    fun prefersBottomBuiltInMicOverBluetoothScoAndBleHeadset() {
        val candidates = listOf(
            InputMicCandidate(id = 10, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, productName = "Pixel Buds"),
            InputMicCandidate(id = 11, type = AudioDeviceInfo.TYPE_BLE_HEADSET, productName = "AirPods"),
            InputMicCandidate(id = 20, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "back"),
            InputMicCandidate(id = 21, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "bottom"),
            InputMicCandidate(id = 22, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "top")
        )

        assertEquals(21, BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
        assertEquals(21, BuiltInMicRoutingPolicy.selectPreferredMicId(candidates, MicInputMode.BUILTIN))
    }

    @Test
    fun selectsBluetoothMicWhenExplicitlyRequested() {
        val candidates = listOf(
            InputMicCandidate(id = 10, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, productName = "Buds SCO"),
            InputMicCandidate(id = 11, type = AudioDeviceInfo.TYPE_BLE_HEADSET, productName = "Buds BLE"),
            InputMicCandidate(id = 21, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "bottom")
        )

        assertEquals(11, BuiltInMicRoutingPolicy.selectPreferredMicId(candidates, MicInputMode.BLUETOOTH))
        assertNull(BuiltInMicRoutingPolicy.selectPreferredMicId(candidates, MicInputMode.AUTO))
        assertNull(BuiltInMicRoutingPolicy.selectPreferredMicId(candidates, MicInputMode.MUTE))
    }

    @Test
    fun fallsBackToNonBackBuiltInMicWhenBottomAddressIsAbsent() {
        val candidates = listOf(
            InputMicCandidate(id = 30, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "back"),
            InputMicCandidate(id = 31, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, address = "")
        )

        assertEquals(31, BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
    }

    @Test
    fun returnsNullWhenOnlyBluetoothInputsExistForBuiltInMode() {
        val candidates = listOf(
            InputMicCandidate(id = 40, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
            InputMicCandidate(id = 41, type = AudioDeviceInfo.TYPE_USB_HEADSET)
        )

        assertNull(BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates))
    }

    @Test
    fun micInputModeDefaultsToBuiltinAndCyclesCleanly() {
        assertEquals(MicInputMode.BUILTIN, MicInputMode.fromPref(null))
        assertEquals(MicInputMode.BUILTIN, MicInputMode.fromPref("unknown"))
        assertEquals(MicInputMode.BLUETOOTH, MicInputMode.BUILTIN.next(bluetoothAvailable = true))
        assertEquals(MicInputMode.AUTO, MicInputMode.BUILTIN.next(bluetoothAvailable = false))
        assertEquals(MicInputMode.BUILTIN, MicInputMode.MUTE.next(bluetoothAvailable = true))
    }
}
