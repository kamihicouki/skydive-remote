import Foundation

/// Bit-exact 16-bit signed little-endian mono PCM <-> 4-bit IMA-ADPCM 4:1 audio codec.
///
/// Block wire payload layout (immediately following packet opcode `0x07` or `0x08`):
/// - Bytes `0..1`: `initialPredictor` (`Int16` little-endian, encoder state BEFORE `sample[0]`)
/// - Byte  `2`:    `initialStepIndex` (`UInt8`, clamped `0..88`, encoder state BEFORE `sample[0]`)
/// - Byte  `3`:    `oddSampleFlag` (`UInt8`: `1` if odd sample count so final byte uses low nibble only, `0` if even)
/// - Bytes `4..`:  Packed 4-bit IMA-ADPCM nibbles for all `N` samples (`sample[0]` in low nibble `byte & 0x0F`,
///                 `sample[1]` in high nibble `(byte >> 4) & 0x0F`, etc.).
///
/// Because every block header snapshots the encoder state prior to `sample[0]`, each 20 ms packet
/// self-synchronizes cleanly after network packet drops without cumulative drift.
public enum ImaAdpcmCodec {
    /// Mac -> Android compressed 24 kHz mono system audio wire opcode.
    public static let systemAudioPacketType: UInt8 = 0x07
    /// Android -> Mac compressed 24 kHz mono Push-to-Talk voice wire opcode.
    public static let pttAudioPacketType: UInt8 = 0x08
    /// Size in bytes of the per-block synchronization header.
    public static let blockHeaderSize: Int = 4

    /// Standard 89-entry IMA-ADPCM quantizer step size table (`0..88`).
    public static let stepTable: [Int] = [
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    ]

    /// Standard 16-entry IMA-ADPCM step index adaptation table (`0..15`).
    public static let indexTable: [Int] = [
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    ]

    // MARK: - Stateful Encoder

    public final class Encoder {
        public private(set) var predictor: Int = 0
        public private(set) var stepIndex: Int = 0

        public init(initialPredictor: Int16 = 0, initialStepIndex: Int = 0) {
            self.predictor = Int(initialPredictor)
            self.stepIndex = min(max(initialStepIndex, 0), 88)
        }

        public func reset() {
            predictor = 0
            stepIndex = 0
        }

        /// Encodes an array of 16-bit signed mono PCM samples into a self-synchronizing IMA-ADPCM block payload.
        public func encode(samples: [Int16]) -> Data {
            let count = samples.count
            guard count > 0 else { return Data() }

            let headerPred = Int16(clamping: predictor)
            let headerPredBits = UInt16(bitPattern: headerPred)
            let headerStep = UInt8(min(max(stepIndex, 0), 88))
            let oddFlag: UInt8 = (count & 1) != 0 ? 1 : 0

            let packedCount = (count + 1) / 2
            var out = Data(count: blockHeaderSize + packedCount)

            out.withUnsafeMutableBytes { rawBuf in
                guard let dst = rawBuf.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                dst[0] = UInt8(headerPredBits & 0xFF)
                dst[1] = UInt8((headerPredBits >> 8) & 0xFF)
                dst[2] = headerStep
                dst[3] = oddFlag

                var pred = self.predictor
                var idx = self.stepIndex
                var pendingLowNibble: UInt8 = 0
                var outPos = blockHeaderSize

                for i in 0..<count {
                    let nibble = ImaAdpcmCodec.encodeSample(Int(samples[i]), predictor: &pred, stepIndex: &idx)
                    if (i & 1) == 0 {
                        pendingLowNibble = nibble
                    } else {
                        dst[outPos] = pendingLowNibble | (nibble << 4)
                        outPos += 1
                    }
                }

                if (count & 1) != 0 {
                    dst[outPos] = pendingLowNibble
                }

                self.predictor = pred
                self.stepIndex = idx
            }

            return out
        }

        /// Encodes raw 16-bit signed little-endian mono PCM bytes (`s16le`) into an IMA-ADPCM block payload.
        public func encode(pcmS16LE: Data) -> Data {
            let sampleCount = pcmS16LE.count / 2
            guard sampleCount > 0 else { return Data() }

            var samples = [Int16](repeating: 0, count: sampleCount)
            pcmS16LE.withUnsafeBytes { rawBuf in
                guard let src = rawBuf.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                for i in 0..<sampleCount {
                    let lo = UInt16(src[i * 2])
                    let hi = UInt16(src[i * 2 + 1]) << 8
                    samples[i] = Int16(bitPattern: lo | hi)
                }
            }
            return encode(samples: samples)
        }

        /// Encodes raw `s16le` PCM data and prepends the 1-byte wire opcode (`0x07` or `0x08`).
        public func encodeToWirePacket(pcmS16LE: Data, packetType: UInt8 = ImaAdpcmCodec.systemAudioPacketType) -> Data {
            let payload = encode(pcmS16LE: pcmS16LE)
            guard !payload.isEmpty else { return Data() }
            var packet = Data(capacity: 1 + payload.count)
            packet.append(packetType)
            packet.append(payload)
            return packet
        }
    }

    // MARK: - Stateful Decoder

    public final class Decoder {
        public private(set) var predictor: Int = 0
        public private(set) var stepIndex: Int = 0

        public init() {}

        public func reset() {
            predictor = 0
            stepIndex = 0
        }

        /// Decodes an IMA-ADPCM block payload (starting at the 4-byte block header) into `[Int16]` mono samples.
        public func decode(adpcmPayload: Data) -> [Int16] {
            guard adpcmPayload.count >= blockHeaderSize else { return [] }

            return adpcmPayload.withUnsafeBytes { rawBuf -> [Int16] in
                guard let src = rawBuf.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return [] }
                let lo = UInt16(src[0])
                let hi = UInt16(src[1]) << 8
                var pred = Int(Int16(bitPattern: lo | hi))
                var idx = min(max(Int(src[2]), 0), 88)
                let oddFlag = (src[3] & 0x01) != 0

                let nibbleByteCount = adpcmPayload.count - blockHeaderSize
                guard nibbleByteCount > 0 else {
                    self.predictor = pred
                    self.stepIndex = idx
                    return []
                }

                let sampleCount = nibbleByteCount * 2 - (oddFlag ? 1 : 0)
                guard sampleCount > 0 else {
                    self.predictor = pred
                    self.stepIndex = idx
                    return []
                }

                var out = [Int16](repeating: 0, count: sampleCount)
                var outIdx = 0

                for byteOffset in 0..<nibbleByteCount {
                    let packed = src[blockHeaderSize + byteOffset]

                    // Low nibble -> even sample
                    if outIdx < sampleCount {
                        out[outIdx] = ImaAdpcmCodec.decodeNibble(Int(packed & 0x0F), predictor: &pred, stepIndex: &idx)
                        outIdx += 1
                    }

                    // High nibble -> odd sample
                    if outIdx < sampleCount {
                        out[outIdx] = ImaAdpcmCodec.decodeNibble(Int((packed >> 4) & 0x0F), predictor: &pred, stepIndex: &idx)
                        outIdx += 1
                    }
                }

                self.predictor = pred
                self.stepIndex = idx
                return out
            }
        }

        /// Decodes an IMA-ADPCM block payload directly into 16-bit signed little-endian mono PCM `Data` (`s16le`).
        public func decodeToPcmS16LE(adpcmPayload: Data) -> Data {
            let samples = decode(adpcmPayload: adpcmPayload)
            guard !samples.isEmpty else { return Data() }

            var out = Data(count: samples.count * 2)
            out.withUnsafeMutableBytes { rawBuf in
                guard let dst = rawBuf.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return }
                for i in 0..<samples.count {
                    let bits = UInt16(bitPattern: samples[i])
                    dst[i * 2] = UInt8(bits & 0xFF)
                    dst[i * 2 + 1] = UInt8((bits >> 8) & 0xFF)
                }
            }
            return out
        }
    }

    // MARK: - Bit-Exact Core Quantizer & Reconstructor

    @inline(__always)
    private static func encodeSample(_ sample: Int, predictor: inout Int, stepIndex: inout Int) -> UInt8 {
        let step = stepTable[stepIndex]
        var diff = sample - predictor
        var nibble = 0
        if diff < 0 {
            nibble = 8
            diff = -diff
        }

        var vpdiff = step >> 3
        if diff >= step {
            nibble |= 4
            diff -= step
            vpdiff += step
        }
        let stepHalf = step >> 1
        if diff >= stepHalf {
            nibble |= 2
            diff -= stepHalf
            vpdiff += stepHalf
        }
        let stepQuarter = step >> 2
        if diff >= stepQuarter {
            nibble |= 1
            vpdiff += stepQuarter
        }

        if (nibble & 8) != 0 {
            predictor -= vpdiff
        } else {
            predictor += vpdiff
        }

        if predictor > 32767 {
            predictor = 32767
        } else if predictor < -32768 {
            predictor = -32768
        }

        stepIndex += indexTable[nibble & 0x0F]
        if stepIndex < 0 {
            stepIndex = 0
        } else if stepIndex > 88 {
            stepIndex = 88
        }

        return UInt8(nibble & 0x0F)
    }

    @inline(__always)
    private static func decodeNibble(_ nibble: Int, predictor: inout Int, stepIndex: inout Int) -> Int16 {
        let step = stepTable[stepIndex]
        var vpdiff = step >> 3
        if (nibble & 4) != 0 {
            vpdiff += step
        }
        if (nibble & 2) != 0 {
            vpdiff += step >> 1
        }
        if (nibble & 1) != 0 {
            vpdiff += step >> 2
        }

        if (nibble & 8) != 0 {
            predictor -= vpdiff
        } else {
            predictor += vpdiff
        }

        if predictor > 32767 {
            predictor = 32767
        } else if predictor < -32768 {
            predictor = -32768
        }

        stepIndex += indexTable[nibble & 0x0F]
        if stepIndex < 0 {
            stepIndex = 0
        } else if stepIndex > 88 {
            stepIndex = 88
        }

        return Int16(predictor)
    }
}
