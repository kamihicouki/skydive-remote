package jp.solutus.skydiveremote.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin

class ImaAdpcmCodecTest {

    @Test
    fun encodes20ms24kHzSineWaveToExact244BytesWithHighSnr() {
        val sampleRate = 24_000.0
        // 20 ms @ 24 kHz = 480 mono samples
        val input = ShortArray(480) { i ->
            (16_000.0 * sin(2.0 * PI * 250.0 * i / sampleRate)).roundToInt().toShort()
        }

        val encoder = ImaAdpcmCodec.Encoder()
        val decoder = ImaAdpcmCodec.Decoder()

        val payload = encoder.encode(input)
        assertEquals(4 + 240, payload.size)
        assertEquals(0.toByte(), payload[3]) // even sample count -> oddSampleFlag == 0

        val decoded = decoder.decode(payload)
        assertEquals(480, decoded.size)

        val snrDb = computeSnrDb(input, decoded)
        assertTrue("Expected > 25 dB SNR on 480-sample 20ms block, got $snrDb dB", snrDb > 25.0)
    }

    @Test
    fun selfSynchronizesWithoutDriftAfterDroppedPackets() {
        val sampleRate = 24_000.0
        val encoder = ImaAdpcmCodec.Encoder()

        val chunks = Array(5) { chunkIdx ->
            ShortArray(480) { i ->
                val sampleIdx = chunkIdx * 480 + i
                (20_000.0 * sin(2.0 * PI * 440.0 * sampleIdx / sampleRate)).roundToInt().toShort()
            }
        }
        val payloads = Array(5) { idx -> encoder.encode(chunks[idx]) }

        val fullDecoder = ImaAdpcmCodec.Decoder()
        val fullOutputs = Array(5) { idx -> fullDecoder.decode(payloads[idx]) }

        val steadySnr = computeSnrDb(chunks[3], fullOutputs[3])
        assertTrue("Expected > 35 dB steady-state 440 Hz SNR, got $steadySnr dB", steadySnr > 35.0)

        // Drop packets 1 and 2, then decode packet 3 directly
        val lossyDecoder = ImaAdpcmCodec.Decoder()
        lossyDecoder.decode(payloads[0])
        val recoveredChunk3 = lossyDecoder.decode(payloads[3])

        assertArrayEquals(fullOutputs[3], recoveredChunk3)
    }

    @Test
    fun handlesOddSampleCountsAndPcmS16LEByteHelpers() {
        val samples = ShortArray(481) { i -> ((i * 97) - 12_000).coerceIn(-30_000, 30_000).toShort() }
        val pcmBytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (s in samples) putShort(s)
        }.array()

        val encoder = ImaAdpcmCodec.Encoder()
        val wirePacket = encoder.encodeToWirePacket(pcmBytes, 0, pcmBytes.size, ImaAdpcmCodec.PACKET_TYPE_PTT_AUDIO)

        // 1 opcode byte + 4 header bytes + ceil(481 / 2) = 1 + 4 + 241 = 246 bytes
        assertEquals(ImaAdpcmCodec.PACKET_TYPE_PTT_AUDIO, wirePacket[0])
        assertEquals(1 + 4 + 241, wirePacket.size)
        assertEquals(1.toByte(), wirePacket[4]) // byte 3 of payload -> oddSampleFlag == 1

        val decoder = ImaAdpcmCodec.Decoder()
        val outPcmBytes = decoder.decodeToPcmBytes(wirePacket, offset = 1, length = wirePacket.size - 1)
        assertEquals(481 * 2, outPcmBytes.size)
    }

    @Test
    fun matchesExactKnownCrossPlatformSwiftTestVectors() {
        val encoder = ImaAdpcmCodec.Encoder()
        val decoder = ImaAdpcmCodec.Decoder()

        // Vector 1: Odd sample count (9 samples -> oddSampleFlag = 1, 9 bytes)
        val input1 = shortArrayOf(0, 1200, 2400, 1500, -600, -2800, -1900, 400, 1800)
        val expectedWire1 = byteArrayOf(
            0x00, 0x00, 0x00, 0x01,
            0x70, 0x77, 0xFF.toByte(), 0x7F, 0x03
        )
        val expectedDecoded1 = shortArrayOf(0, 11, 41, 104, -32, -325, -956, 401, 1759)

        val wire1 = encoder.encode(input1)
        assertArrayEquals(expectedWire1, wire1)
        assertArrayEquals(expectedDecoded1, decoder.decode(wire1))

        // Vector 2: Continuation frame with even sample count (8 samples -> oddSampleFlag = 0, 8 bytes)
        val input2 = shortArrayOf(2500, 900, -1100, -3200, -1400, 700, 2100, 300)
        val expectedWire2 = byteArrayOf(
            0xDF.toByte(), 0x06, 0x37, 0x00,
            0xD2.toByte(), 0xBC.toByte(), 0x43, 0xB2.toByte()
        )
        val expectedDecoded2 = shortArrayOf(2640, 878, -1234, -3222, -1415, 697, 2117, 310)

        val wire2 = encoder.encode(input2)
        assertArrayEquals(expectedWire2, wire2)
        assertArrayEquals(expectedDecoded2, decoder.decode(wire2))
    }

    private fun computeSnrDb(original: ShortArray, reconstructed: ShortArray): Double {
        var signalPower = 0.0
        var errorPower = 0.0
        val count = minOf(original.size, reconstructed.size)
        for (i in 0 until count) {
            val s = original[i].toDouble()
            val err = s - reconstructed[i].toDouble()
            signalPower += s * s
            errorPower += err * err
        }
        if (errorPower <= 0.0) return 100.0
        return 10.0 * log10(signalPower / errorPower)
    }
}
