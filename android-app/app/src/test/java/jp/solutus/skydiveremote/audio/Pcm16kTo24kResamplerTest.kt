package jp.solutus.skydiveremote.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Pcm16kTo24kResamplerTest {

    private fun shortsToBytes(samples: ShortArray): ByteArray {
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) buf.putShort(s)
        return buf.array()
    }

    private fun bytesToShorts(bytes: ByteArray): ShortArray {
        val out = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }

    @Test
    fun upsamples20msChunk16kTo24kExactSize() {
        val resampler = Pcm16kTo24kResampler()
        // 20 ms @ 16 kHz = 320 samples = 640 bytes
        val input = ShortArray(320) { 12000 }
        val (packet, level) = resampler.upsampleToWirePacket(shortsToBytes(input), 640)

        // Wire header 0x03 + 20 ms @ 24 kHz (480 samples = 960 bytes)
        assertEquals(0x03.toByte(), packet[0])
        assertEquals(1 + 960, packet.size)
        assertTrue("Expected positive RMS level", level > 0.5f)

        val outSamples = bytesToShorts(packet.copyOfRange(1, packet.size))
        assertEquals(480, outSamples.size)
        for (s in outSamples) {
            assertEquals(12000.toShort(), s)
        }
    }

    @Test
    fun linearInterpolatesRampAccurately() {
        val resampler = Pcm16kTo24kResampler()
        val input = shortArrayOf(0, 300, 600, 900)
        val outBytes = resampler.upsample(shortsToBytes(input), input.size * 2)
        val out = bytesToShorts(outBytes)

        // 4 input samples -> 6 output samples at positions 0, 2/3, 4/3, 2, 8/3, 10/3
        assertEquals(6, out.size)
        assertEquals(0.toShort(), out[0])
        assertEquals(200.toShort(), out[1])
        assertEquals(400.toShort(), out[2])
        assertEquals(600.toShort(), out[3])
        assertEquals(800.toShort(), out[4])
        assertEquals(900.toShort(), out[5])
    }

    @Test
    fun handlesEmptyAndOddByteLengthSafely() {
        val resampler = Pcm16kTo24kResampler()
        assertEquals(0, resampler.upsample(ByteArray(0), 0).size)
        val out = resampler.upsample(ByteArray(5), 5)
        // 5 bytes -> 2 complete 16-bit samples -> 3 output samples (6 bytes)
        assertEquals(6, out.size)
    }
}
