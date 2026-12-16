package jp.solutus.skydiveremote.audio

/**
 * Bit-exact 16-bit signed little-endian mono PCM <-> 4-bit IMA-ADPCM 4:1 audio codec,
 * cross-compatible byte-for-byte with Swift `ImaAdpcmCodec` on `SkydiveMacHost`.
 *
 * Block wire payload layout (immediately following packet opcode `0x07` or `0x08`):
 * - Bytes `0..1`: `initialPredictor` (`Int16` little-endian, encoder state BEFORE `sample[0]`)
 * - Byte  `2`:    `initialStepIndex` (`UInt8`, clamped `0..88`, encoder state BEFORE `sample[0]`)
 * - Byte  `3`:    `oddSampleFlag` (`UInt8`: `1` if odd sample count so final byte uses low nibble only, `0` if even)
 * - Bytes `4..`:  Packed 4-bit IMA-ADPCM nibbles for all `N` samples (`sample[0]` in low nibble `byte & 0x0F`,
 *                 `sample[1]` in high nibble `(byte ushr 4) & 0x0F`, etc.).
 */
object ImaAdpcmCodec {
    /** Mac -> Android compressed 24 kHz mono system audio wire opcode. */
    const val PACKET_TYPE_SYSTEM_AUDIO: Byte = 0x07
    /** Android -> Mac compressed 24 kHz mono Push-to-Talk voice wire opcode. */
    const val PACKET_TYPE_PTT_AUDIO: Byte = 0x08
    /** Size in bytes of the per-block synchronization header. */
    const val BLOCK_HEADER_SIZE: Int = 4

    /** Standard 89-entry IMA-ADPCM quantizer step size table (`0..88`). */
    val STEP_TABLE: IntArray = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    /** Standard 16-entry IMA-ADPCM step index adaptation table (`0..15`). */
    val INDEX_TABLE: IntArray = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    /**
     * Stateful IMA-ADPCM block encoder writing its current state prior to `sample[0]` into the 4-byte header.
     */
    class Encoder(
        initialPredictor: Short = 0,
        initialStepIndex: Int = 0
    ) {
        var predictor: Int = initialPredictor.toInt()
            private set
        var stepIndex: Int = initialStepIndex.coerceIn(0, 88)
            private set

        fun reset() {
            predictor = 0
            stepIndex = 0
        }

        /** Encodes [sampleCount] mono 16-bit samples from [samples] into a self-synchronizing IMA-ADPCM payload. */
        fun encode(samples: ShortArray, sampleCount: Int = samples.size): ByteArray {
            val count = sampleCount.coerceIn(0, samples.size)
            if (count == 0) return ByteArray(0)

            val headerPred = predictor.coerceIn(-32768, 32767)
            val headerStep = stepIndex.coerceIn(0, 88)
            val oddFlag = if ((count and 1) != 0) 1 else 0

            val packedBytes = (count + 1) / 2
            val out = ByteArray(BLOCK_HEADER_SIZE + packedBytes)
            out[0] = (headerPred and 0xFF).toByte()
            out[1] = ((headerPred ushr 8) and 0xFF).toByte()
            out[2] = headerStep.toByte()
            out[3] = oddFlag.toByte()

            var pred = predictor
            var idx = stepIndex
            var pendingLowNibble = 0
            var outPos = BLOCK_HEADER_SIZE

            for (i in 0 until count) {
                val sample = samples[i].toInt()
                val step = STEP_TABLE[idx]
                var diff = sample - pred
                var nibble = 0
                if (diff < 0) {
                    nibble = 8
                    diff = -diff
                }

                var vpdiff = step shr 3
                if (diff >= step) {
                    nibble = nibble or 4
                    diff -= step
                    vpdiff += step
                }
                val stepHalf = step shr 1
                if (diff >= stepHalf) {
                    nibble = nibble or 2
                    diff -= stepHalf
                    vpdiff += stepHalf
                }
                val stepQuarter = step shr 2
                if (diff >= stepQuarter) {
                    nibble = nibble or 1
                    vpdiff += stepQuarter
                }

                if ((nibble and 8) != 0) {
                    pred -= vpdiff
                } else {
                    pred += vpdiff
                }
                if (pred > 32767) {
                    pred = 32767
                } else if (pred < -32768) {
                    pred = -32768
                }

                idx += INDEX_TABLE[nibble and 0x0F]
                if (idx < 0) {
                    idx = 0
                } else if (idx > 88) {
                    idx = 88
                }

                val cleanNibble = nibble and 0x0F
                if ((i and 1) == 0) {
                    pendingLowNibble = cleanNibble
                } else {
                    out[outPos++] = (pendingLowNibble or (cleanNibble shl 4)).toByte()
                }
            }

            if ((count and 1) != 0) {
                out[outPos] = pendingLowNibble.toByte()
            }

            predictor = pred
            stepIndex = idx
            return out
        }

        /** Encodes raw 16-bit signed little-endian mono PCM bytes (`s16le`) into an IMA-ADPCM block payload. */
        fun encodePcmBytes(
            pcmS16LE: ByteArray,
            offset: Int = 0,
            lengthBytes: Int = pcmS16LE.size - offset
        ): ByteArray {
            if (offset < 0 || offset >= pcmS16LE.size || lengthBytes <= 1) return ByteArray(0)
            val safeBytes = lengthBytes.coerceAtMost(pcmS16LE.size - offset)
            val sampleCount = safeBytes / 2
            if (sampleCount <= 0) return ByteArray(0)

            val samples = ShortArray(sampleCount)
            for (i in 0 until sampleCount) {
                val base = offset + i * 2
                val lo = pcmS16LE[base].toInt() and 0xFF
                val hi = pcmS16LE[base + 1].toInt()
                samples[i] = ((hi shl 8) or lo).toShort()
            }
            return encode(samples, sampleCount)
        }

        /** Encodes raw `s16le` PCM bytes and prepends [packetType] (`0x08` for PTT mic or `0x07` for system audio). */
        fun encodeToWirePacket(
            pcmS16LE: ByteArray,
            offset: Int = 0,
            lengthBytes: Int = pcmS16LE.size - offset,
            packetType: Byte = PACKET_TYPE_PTT_AUDIO
        ): ByteArray {
            val payload = encodePcmBytes(pcmS16LE, offset, lengthBytes)
            if (payload.isEmpty()) return ByteArray(0)
            val packet = ByteArray(1 + payload.size)
            packet[0] = packetType
            System.arraycopy(payload, 0, packet, 1, payload.size)
            return packet
        }
    }

    /**
     * Stateful IMA-ADPCM block decoder that self-synchronizes from each block's 4-byte header.
     */
    class Decoder {
        var predictor: Int = 0
            private set
        var stepIndex: Int = 0
            private set

        fun reset() {
            predictor = 0
            stepIndex = 0
        }

        /** Decodes an IMA-ADPCM block payload (starting at the 4-byte header) into 16-bit mono PCM samples. */
        fun decode(
            adpcmPayload: ByteArray,
            offset: Int = 0,
            length: Int = adpcmPayload.size - offset
        ): ShortArray {
            if (offset < 0 || length < BLOCK_HEADER_SIZE || offset + length > adpcmPayload.size) {
                return ShortArray(0)
            }

            val predLo = adpcmPayload[offset].toInt() and 0xFF
            val predHi = adpcmPayload[offset + 1].toInt() // sign-extended high byte
            var pred = ((predHi shl 8) or predLo).toShort().toInt()
            var idx = (adpcmPayload[offset + 2].toInt() and 0xFF).coerceIn(0, 88)
            val oddFlag = (adpcmPayload[offset + 3].toInt() and 0x01) != 0

            val nibbleByteCount = length - BLOCK_HEADER_SIZE
            if (nibbleByteCount <= 0) {
                predictor = pred
                stepIndex = idx
                return ShortArray(0)
            }

            val sampleCount = nibbleByteCount * 2 - (if (oddFlag) 1 else 0)
            if (sampleCount <= 0) {
                predictor = pred
                stepIndex = idx
                return ShortArray(0)
            }

            val out = ShortArray(sampleCount)
            var outIdx = 0

            for (bIdx in 0 until nibbleByteCount) {
                val packed = adpcmPayload[offset + BLOCK_HEADER_SIZE + bIdx].toInt() and 0xFF

                // Low nibble -> even sample
                if (outIdx < sampleCount) {
                    val nibble = packed and 0x0F
                    val step = STEP_TABLE[idx]
                    var vpdiff = step shr 3
                    if ((nibble and 4) != 0) vpdiff += step
                    if ((nibble and 2) != 0) vpdiff += step shr 1
                    if ((nibble and 1) != 0) vpdiff += step shr 2
                    if ((nibble and 8) != 0) pred -= vpdiff else pred += vpdiff
                    if (pred > 32767) pred = 32767 else if (pred < -32768) pred = -32768
                    idx += INDEX_TABLE[nibble]
                    if (idx < 0) idx = 0 else if (idx > 88) idx = 88
                    out[outIdx++] = pred.toShort()
                }

                // High nibble -> odd sample
                if (outIdx < sampleCount) {
                    val nibble = (packed ushr 4) and 0x0F
                    val step = STEP_TABLE[idx]
                    var vpdiff = step shr 3
                    if ((nibble and 4) != 0) vpdiff += step
                    if ((nibble and 2) != 0) vpdiff += step shr 1
                    if ((nibble and 1) != 0) vpdiff += step shr 2
                    if ((nibble and 8) != 0) pred -= vpdiff else pred += vpdiff
                    if (pred > 32767) pred = 32767 else if (pred < -32768) pred = -32768
                    idx += INDEX_TABLE[nibble]
                    if (idx < 0) idx = 0 else if (idx > 88) idx = 88
                    out[outIdx++] = pred.toShort()
                }
            }

            predictor = pred
            stepIndex = idx
            return out
        }

        /** Decodes an IMA-ADPCM block payload directly into 16-bit signed little-endian mono PCM bytes (`s16le`). */
        fun decodeToPcmBytes(
            adpcmPayload: ByteArray,
            offset: Int = 0,
            length: Int = adpcmPayload.size - offset
        ): ByteArray {
            val samples = decode(adpcmPayload, offset, length)
            if (samples.isEmpty()) return ByteArray(0)
            val out = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val v = samples[i].toInt()
                out[i * 2] = (v and 0xFF).toByte()
                out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }
    }
}
