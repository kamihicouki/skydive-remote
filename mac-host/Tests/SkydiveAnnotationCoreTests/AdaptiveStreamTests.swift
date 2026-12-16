import XCTest
import Foundation
@testable import SkydiveAnnotationCore

final class AdaptiveStreamTests: XCTestCase {

    // MARK: - FrameChangeDetector Tests

    func testFrameChangeDetectorTransitionsAndHeartbeat() {
        let detector = FrameChangeDetector()
        let baseGrid = [UInt8](repeating: 80, count: 32 * 20)

        // 1. First frame ever must encode full frame
        XCTAssertEqual(
            detector.evaluate(lumaGrid: baseGrid, cursorX: 10_000, cursorY: 20_000, timestamp: 0.0),
            .encodeFullFrame
        )

        // 2. Static screen + sub-epsilon cursor jitter (< 48) -> skipCompletely
        XCTAssertEqual(
            detector.evaluate(lumaGrid: baseGrid, cursorX: 10_030, cursorY: 20_047, timestamp: 0.05),
            .skipCompletely
        )

        // 3. Static screen + cursor motion >= 48 -> sendCursorOnly, then skipCompletely when cursor stops
        XCTAssertEqual(
            detector.evaluate(lumaGrid: baseGrid, cursorX: 10_048, cursorY: 20_020, timestamp: 0.10),
            .sendCursorOnly
        )
        XCTAssertEqual(
            detector.evaluate(lumaGrid: baseGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 0.15),
            .skipCompletely
        )

        // 4. Single cell max delta >= 28 (e.g. text caret or notification badge) -> encodeFullFrame
        var caretGrid = baseGrid
        caretGrid[315] = 80 + 28
        XCTAssertEqual(
            detector.evaluate(lumaGrid: caretGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 0.20),
            .encodeFullFrame
        )

        // 5. Fraction of cells differing by >= 6 exceeding 1.5% (10 / 640 = 0.015625 > 0.015) -> encodeFullFrame
        var subtleScrollGrid = caretGrid
        for idx in 0..<9 {
            subtleScrollGrid[idx] = caretGrid[idx] + 6
        }
        // 9 / 640 == 0.0140625 <= 0.015 -> still static
        XCTAssertEqual(
            detector.evaluate(lumaGrid: subtleScrollGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 0.30),
            .skipCompletely
        )
        subtleScrollGrid[9] = caretGrid[9] + 6
        XCTAssertEqual(
            detector.evaluate(lumaGrid: subtleScrollGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 0.35),
            .encodeFullFrame
        )

        // 6. Idle keyframe heartbeat after >= 1.5s of static screen
        XCTAssertEqual(
            detector.evaluate(lumaGrid: subtleScrollGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 1.80),
            .skipCompletely
        )
        XCTAssertEqual(
            detector.evaluate(lumaGrid: subtleScrollGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 1.85),
            .encodeFullFrame
        )

        // 7. Explicit forceKeyframe overrides static screen immediately
        XCTAssertEqual(
            detector.evaluate(lumaGrid: subtleScrollGrid, cursorX: 10_055, cursorY: 20_025, timestamp: 1.90, forceKeyframe: true),
            .encodeFullFrame
        )
    }

    func testFrameChangeDetectorRgb1920AndExtractLumaGrid() {
        let detector = FrameChangeDetector()
        var rgbGrid = [UInt8](repeating: 100, count: 32 * 20 * 3)
        XCTAssertEqual(
            detector.evaluate(lumaGrid: rgbGrid, cursorX: 1000, cursorY: 1000, timestamp: 0.0),
            .encodeFullFrame
        )
        XCTAssertEqual(
            detector.evaluate(lumaGrid: rgbGrid, cursorX: 1000, cursorY: 1000, timestamp: 0.1),
            .skipCompletely
        )

        // Chromatic change >= 28 in a single RGB cell triggers full frame
        rgbGrid[0] = 132
        XCTAssertEqual(
            detector.evaluate(lumaGrid: rgbGrid, cursorX: 1000, cursorY: 1000, timestamp: 0.2),
            .encodeFullFrame
        )

        // Verify BGRA -> 32x20 luma downsampling helper
        let width = 128
        let height = 80
        let bpr = width * 4
        var bgra = [UInt8](repeating: 0, count: height * bpr)
        for i in stride(from: 0, to: bgra.count, by: 4) {
            bgra[i] = 200     // B
            bgra[i + 1] = 200 // G
            bgra[i + 2] = 200 // R
            bgra[i + 3] = 255 // A
        }
        let extracted = bgra.withUnsafeBytes { ptr in
            FrameChangeDetector.extractLumaGrid(
                bgraBaseAddress: ptr.baseAddress!,
                width: width,
                height: height,
                bytesPerRow: bpr
            )
        }
        XCTAssertEqual(extracted.count, 640)
        XCTAssertTrue(extracted.allSatisfy { abs(Int($0) - 200) <= 2 })
    }

    // MARK: - AdaptiveStreamController Tests

    func testAdaptiveStreamControllerDegradationCooldownAndConservativeUpgrade() {
        let controller = AdaptiveStreamController()
        // Default tier is Tier 1 ("lan")
        XCTAssertEqual(controller.currentTier, .lan)
        XCTAssertEqual(controller.currentTier.maxWidth, 1280)
        XCTAssertEqual(controller.currentTier.fps, 20)
        XCTAssertEqual(controller.currentTier.h264BitrateBps, 2_000_000)

        // Moderate RTT congestion (> 120 ms) degrades quickly to Tier 2 ("mobile")
        XCTAssertEqual(controller.recordRtt(ms: 145, at: 1.0), .mobile)

        // Cooldown (minStepInterval = 3.0s) prevents oscillating/double-stepping at t = 2.5
        XCTAssertEqual(controller.recordRtt(ms: 150, at: 2.5), .mobile)

        // Severe RTT spike (> 240 ms) jumps directly to emergency Tier 3 ("saver")
        XCTAssertEqual(controller.recordRtt(ms: 275, at: 3.0), .saver)
        XCTAssertEqual(controller.currentTier.maxWidth, 720)
        XCTAssertEqual(controller.currentTier.fps, 8)
        XCTAssertEqual(controller.currentTier.h264BitrateBps, 600_000)

        // Sustained low RTT (< 45 ms) must NOT upgrade before 6.0s of zero-drop clean delivery since t = 3.0
        XCTAssertEqual(controller.recordRtt(ms: 28, at: 5.0), .saver)
        XCTAssertEqual(controller.recordRtt(ms: 30, at: 7.0), .saver)
        XCTAssertEqual(controller.recordRtt(ms: 26, at: 8.9), .saver)

        // At t = 9.1 (6.1s clean since t = 3.0, > 3.0s cooldown), upgrades conservatively 1 tier -> "mobile"
        XCTAssertEqual(controller.recordRtt(ms: 28, at: 9.1), .mobile)

        // Must wait minStepInterval (3.0s) before stepping from "mobile" -> "lan"
        XCTAssertEqual(controller.recordRtt(ms: 28, at: 11.0), .mobile)
        XCTAssertEqual(controller.recordRtt(ms: 28, at: 12.2), .lan)

        // Another 3.0s clean interval with RTT < 45 ms steps from "lan" -> "ultra_lan" (Tier 0)
        XCTAssertEqual(controller.recordRtt(ms: 25, at: 15.3), .ultraLan)
        XCTAssertEqual(controller.currentTier.maxWidth, 1440)
        XCTAssertEqual(controller.currentTier.fps, 24)
        XCTAssertEqual(controller.currentTier.h264BitrateBps, 2_800_000)

        // 3 backpressure drops within window trigger immediate step-down from "ultra_lan" -> "lan"
        XCTAssertEqual(controller.recordBackpressureDrop(at: 20.0), .ultraLan)
        XCTAssertEqual(controller.recordBackpressureDrop(at: 20.4), .ultraLan)
        XCTAssertEqual(controller.recordBackpressureDrop(at: 20.8), .lan)
    }

    func testAdaptiveStreamControllerRespectsTier1RttCeiling() {
        let controller = AdaptiveStreamController(initialTierIndex: 2) // Start at "mobile"
        // Sustained 65 ms RTT (< 85 ms, >= 45 ms) upgrades to Tier 1 ("lan") after 6.0s, but never Tier 0 ("ultra_lan")
        XCTAssertEqual(controller.recordRtt(ms: 65, at: 0.0), .mobile)
        XCTAssertEqual(controller.recordRtt(ms: 64, at: 3.0), .mobile)
        XCTAssertEqual(controller.recordRtt(ms: 66, at: 6.1), .lan)
        XCTAssertEqual(controller.recordRtt(ms: 63, at: 10.0), .lan)
        XCTAssertEqual(controller.recordRtt(ms: 65, at: 14.0), .lan)
    }

    // MARK: - ImaAdpcmCodec Tests

    func testImaAdpcmSineWaveSnrAndPacketDropSelfResync() {
        // Single 20 ms @ 24 kHz (480 samples) voice-band 250 Hz sine wave
        let sampleRate = 24_000.0
        let singlePacketSamples: [Int16] = (0..<480).map { i in
            Int16( (16_000.0 * sin(2.0 * Double.pi * 250.0 * Double(i) / sampleRate)).rounded() )
        }

        let encoder = ImaAdpcmCodec.Encoder()
        let decoder = ImaAdpcmCodec.Decoder()

        let encoded = encoder.encode(samples: singlePacketSamples)
        XCTAssertEqual(encoded.count, 4 + 240, "480 samples must encode to exact 244-byte block payload")

        let decoded = decoder.decode(adpcmPayload: encoded)
        XCTAssertEqual(decoded.count, 480)

        let coldStartSnr = Self.computeSnrDb(original: singlePacketSamples, reconstructed: decoded)
        XCTAssertGreaterThan(coldStartSnr, 25.0, "Expected > 25 dB SNR on 20ms sine block, got \(coldStartSnr) dB")

        // Multi-packet 440 Hz stream with simulated network packet drops (drop packets 1 and 2)
        let streamEncoder = ImaAdpcmCodec.Encoder()
        var packets: [Data] = []
        var originalChunks: [[Int16]] = []

        for chunkIdx in 0..<5 {
            let chunk: [Int16] = (0..<480).map { i in
                let sampleIndex = chunkIdx * 480 + i
                return Int16((20_000.0 * sin(2.0 * Double.pi * 440.0 * Double(sampleIndex) / sampleRate)).rounded())
            }
            originalChunks.append(chunk)
            packets.append(streamEncoder.encode(samples: chunk))
        }

        let losslessDecoder = ImaAdpcmCodec.Decoder()
        let losslessOutputs = packets.map { losslessDecoder.decode(adpcmPayload: $0) }

        let steadySnr = Self.computeSnrDb(original: originalChunks[3], reconstructed: losslessOutputs[3])
        XCTAssertGreaterThan(steadySnr, 35.0)

        let lossyDecoder = ImaAdpcmCodec.Decoder()
        _ = lossyDecoder.decode(adpcmPayload: packets[0])
        // Simulate dropping packets[1] and packets[2]; packets[3] must self-resynchronize bit-for-bit!
        let resyncedChunk3 = lossyDecoder.decode(adpcmPayload: packets[3])
        XCTAssertEqual(resyncedChunk3, losslessOutputs[3], "4-byte pre-sample[0] header must guarantee bit-exact self-resync after packet loss")
    }

    func testImaAdpcmCrossPlatformBitExactVectors() {
        let encoder = ImaAdpcmCodec.Encoder()
        let decoder = ImaAdpcmCodec.Decoder()

        // Vector 1: Odd sample count (9 samples -> oddSampleFlag = 1, 9 bytes total)
        let input1: [Int16] = [0, 1200, 2400, 1500, -600, -2800, -1900, 400, 1800]
        let expectedWire1: [UInt8] = [0x00, 0x00, 0x00, 0x01, 0x70, 0x77, 0xFF, 0x7F, 0x03]
        let expectedDecoded1: [Int16] = [0, 11, 41, 104, -32, -325, -956, 401, 1759]

        let wire1 = encoder.encode(samples: input1)
        XCTAssertEqual([UInt8](wire1), expectedWire1)
        XCTAssertEqual(decoder.decode(adpcmPayload: wire1), expectedDecoded1)

        // Vector 2: Continuation frame with even sample count (8 samples -> oddSampleFlag = 0, 8 bytes total)
        let input2: [Int16] = [2500, 900, -1100, -3200, -1400, 700, 2100, 300]
        let expectedWire2: [UInt8] = [0xDF, 0x06, 0x37, 0x00, 0xD2, 0xBC, 0x43, 0xB2]
        let expectedDecoded2: [Int16] = [2640, 878, -1234, -3222, -1415, 697, 2117, 310]

        let wire2 = encoder.encode(samples: input2)
        XCTAssertEqual([UInt8](wire2), expectedWire2)
        XCTAssertEqual(decoder.decode(adpcmPayload: wire2), expectedDecoded2)
    }

    private static func computeSnrDb(original: [Int16], reconstructed: [Int16]) -> Double {
        var signalPower = 0.0
        var errorPower = 0.0
        for i in 0..<min(original.count, reconstructed.count) {
            let s = Double(original[i])
            let e = s - Double(reconstructed[i])
            signalPower += s * s
            errorPower += e * e
        }
        guard errorPower > 0.0 else { return 100.0 }
        return 10.0 * log10(signalPower / errorPower)
    }
}
