package jp.solutus.skydiveremote.audio

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin PCM resampler converting 16 kHz signed 16-bit little-endian mono audio
 * (as delivered by Android Auto / AARE CarAudioRecord) to 24 kHz s16le mono audio
 * (expected by SkydiveMacHost).
 *
 * Uses exact 2:3 linear interpolation: every 2 input samples at 16 kHz produce 3 output
 * samples at 24 kHz (positions 0.0, 0.6667, 1.3333 in input sample space), maintaining
 * continuity across consecutive chunks via [lastSample].
 */
class Pcm16kTo24kResampler {
    private var lastSample: Int = 0
    private var hasPrevious: Boolean = false

    fun reset() {
        lastSample = 0
        hasPrevious = false
    }

    /**
     * Upsamples [src] (first [lengthBytes] bytes, rounded down to even 16-bit samples)
     * from 16 kHz to 24 kHz s16le mono and returns a `[0x03][pcm_s16le...]` wire packet,
     * along with normalized RMS audio level (0f..1f).
     */
    fun upsampleToWirePacket(src: ByteArray, lengthBytes: Int): Pair<ByteArray, Float> {
        val pcm24k = upsample(src, lengthBytes)
        val packet = ByteArray(1 + pcm24k.size)
        packet[0] = 0x03
        System.arraycopy(pcm24k, 0, packet, 1, pcm24k.size)
        val level = computeRmsLevel(pcm24k, pcm24k.size)
        return packet to level
    }

    fun upsample(src: ByteArray, lengthBytes: Int): ByteArray {
        val inSamples = (lengthBytes.coerceAtMost(src.size) / 2).coerceAtLeast(0)
        if (inSamples == 0) return ByteArray(0)

        val outSamples = (inSamples * 3) / 2
        if (outSamples == 0) {
            lastSample = readS16LE(src, 0)
            hasPrevious = true
            return ByteArray(0)
        }

        val out = ByteArray(outSamples * 2)
        val prev0 = if (hasPrevious) lastSample else readS16LE(src, 0)

        for (j in 0 until outSamples) {
            // Exact rational position in input samples: pos = j * 2 / 3
            val num = j * 2
            val baseIdx = num / 3
            val rem = num % 3 // 0 -> exact sample, 1 -> +1/3, 2 -> +2/3

            val s0 = if (baseIdx < inSamples) readS16LE(src, baseIdx * 2) else prev0
            val sample = when (rem) {
                0 -> s0
                1 -> {
                    val s1 = if (baseIdx + 1 < inSamples) readS16LE(src, (baseIdx + 1) * 2) else s0
                    ((s0 * 2 + s1) / 3.0).roundToInt()
                }
                else -> {
                    val s1 = if (baseIdx + 1 < inSamples) readS16LE(src, (baseIdx + 1) * 2) else s0
                    ((s0 + s1 * 2) / 3.0).roundToInt()
                }
            }.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            writeS16LE(out, j * 2, sample)
        }

        lastSample = readS16LE(src, (inSamples - 1) * 2)
        hasPrevious = true
        return out
    }

    companion object {
        fun computeRmsLevel(pcmBytes: ByteArray, lengthBytes: Int): Float {
            val samples = (lengthBytes.coerceAtMost(pcmBytes.size) / 2).coerceAtLeast(0)
            if (samples == 0) return 0f
            var sumSq = 0.0
            for (i in 0 until samples) {
                val norm = readS16LE(pcmBytes, i * 2) / 32768.0
                sumSq += norm * norm
            }
            val rms = sqrt(sumSq / samples).toFloat()
            return (rms * 3.8f).coerceIn(0f, 1f)
        }

        private fun readS16LE(buf: ByteArray, offset: Int): Int {
            val lo = buf[offset].toInt() and 0xFF
            val hi = buf[offset + 1].toInt()
            return (hi shl 8) or lo
        }

        private fun writeS16LE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }
    }
}
