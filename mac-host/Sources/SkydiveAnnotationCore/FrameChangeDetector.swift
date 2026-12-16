import Foundation

/// Downsampled spatial signature of a video frame (default 32x20 = 640 luma bytes or 1920 RGB bytes).
public struct FrameGridSignature: Equatable, Sendable {
    public let cols: Int
    public let rows: Int
    public let samples: [UInt8]

    public init(cols: Int = 32, rows: Int = 20, samples: [UInt8]) {
        self.cols = cols
        self.rows = rows
        self.samples = samples
    }

    /// Number of channels per cell (`1` for luma, `3` for RGB), or `0` if dimensions do not match.
    public var channelsPerCell: Int {
        let cellCount = cols * rows
        guard cellCount > 0 else { return 0 }
        if samples.count == cellCount { return 1 }
        if samples.count == cellCount * 3 { return 3 }
        return 0
    }
}

/// Action chosen for a captured screen sample.
public enum FrameDecision: Equatable, Sendable {
    case encodeFullFrame
    case sendCursorOnly
    case skipCompletely
}

/// Fast screen change detector that suppresses redundant video encodes on static frames
/// while separating lightweight cursor-only movement from pixel updates and periodic idle heartbeats.
public final class FrameChangeDetector {
    /// Wire packet opcode for lightweight cursor-only updates: `[0x05][cursorX_u16_be][cursorY_u16_be]`.
    public static let cursorOnlyPacketType: UInt8 = 0x05

    public let cols: Int
    public let rows: Int
    public var cellDeltaThreshold: Int
    public var singleCellMaxDeltaThreshold: Int
    public var changedCellRatioThreshold: Double
    public var maxIdleKeyframeInterval: TimeInterval
    public var cursorEpsilon: Int

    public private(set) var lastSignature: FrameGridSignature?
    public private(set) var lastFullFrameAt: TimeInterval?
    public private(set) var lastSentCursorX: UInt16 = 0
    public private(set) var lastSentCursorY: UInt16 = 0

    public init(
        cols: Int = 32,
        rows: Int = 20,
        cellDeltaThreshold: Int = 6,
        singleCellMaxDeltaThreshold: Int = 28,
        changedCellRatioThreshold: Double = 0.015,
        maxIdleKeyframeInterval: TimeInterval = 1.5,
        cursorEpsilon: Int = 48
    ) {
        self.cols = max(1, cols)
        self.rows = max(1, rows)
        self.cellDeltaThreshold = max(1, cellDeltaThreshold)
        self.singleCellMaxDeltaThreshold = max(1, singleCellMaxDeltaThreshold)
        self.changedCellRatioThreshold = max(0.0, changedCellRatioThreshold)
        self.maxIdleKeyframeInterval = max(0.05, maxIdleKeyframeInterval)
        self.cursorEpsilon = max(1, cursorEpsilon)
    }

    public func reset() {
        lastSignature = nil
        lastFullFrameAt = nil
        lastSentCursorX = 0
        lastSentCursorY = 0
    }

    /// Evaluates a downsampled `cols x rows` luma (`count == cols * rows`, e.g. 640) or RGB
    /// (`count == cols * rows * 3`, e.g. 1920) sample grid alongside normalized `[0..65535]` cursor coordinates.
    public func evaluate(
        lumaGrid: [UInt8],
        cursorX: UInt16,
        cursorY: UInt16,
        timestamp: TimeInterval,
        forceKeyframe: Bool = false
    ) -> FrameDecision {
        let sig = FrameGridSignature(cols: cols, rows: rows, samples: lumaGrid)
        return evaluate(
            signature: sig,
            cursorX: cursorX,
            cursorY: cursorY,
            timestamp: timestamp,
            forceKeyframe: forceKeyframe
        )
    }

    /// Evaluates a `FrameGridSignature` against the last encoded full-frame baseline.
    public func evaluate(
        signature: FrameGridSignature,
        cursorX: UInt16,
        cursorY: UInt16,
        timestamp: TimeInterval,
        forceKeyframe: Bool = false
    ) -> FrameDecision {
        let cellCount = cols * rows
        let channels = signature.channelsPerCell

        // Force full frame on explicit request, invalid/resized grid, first frame, or idle keyframe interval
        guard !forceKeyframe,
              signature.cols == cols,
              signature.rows == rows,
              channels == 1 || channels == 3,
              let previous = lastSignature,
              previous.samples.count == signature.samples.count,
              let lastFrameTime = lastFullFrameAt,
              (timestamp - lastFrameTime) < maxIdleKeyframeInterval else {
            commitFullFrame(signature: signature, cursorX: cursorX, cursorY: cursorY, timestamp: timestamp)
            return .encodeFullFrame
        }

        // Compare against last encoded full-frame signature so gradual fades cannot drift undetected
        var changedCells = 0
        var maxDelta = 0
        let cur = signature.samples
        let prev = previous.samples

        if channels == 1 {
            for idx in 0..<cellCount {
                let delta = abs(Int(cur[idx]) - Int(prev[idx]))
                if delta >= cellDeltaThreshold {
                    changedCells += 1
                }
                if delta > maxDelta {
                    maxDelta = delta
                }
            }
        } else {
            for idx in 0..<cellCount {
                let base = idx * 3
                let d0 = abs(Int(cur[base]) - Int(prev[base]))
                let d1 = abs(Int(cur[base + 1]) - Int(prev[base + 1]))
                let d2 = abs(Int(cur[base + 2]) - Int(prev[base + 2]))
                let delta = max(d0, max(d1, d2))
                if delta >= cellDeltaThreshold {
                    changedCells += 1
                }
                if delta > maxDelta {
                    maxDelta = delta
                }
            }
        }

        let changedRatio = Double(changedCells) / Double(cellCount)
        if changedRatio > changedCellRatioThreshold || maxDelta >= singleCellMaxDeltaThreshold {
            commitFullFrame(signature: signature, cursorX: cursorX, cursorY: cursorY, timestamp: timestamp)
            return .encodeFullFrame
        }

        // Screen pixels are static; emit lightweight cursor update if pointer moved by >= cursorEpsilon
        let dx = abs(Int(cursorX) - Int(lastSentCursorX))
        let dy = abs(Int(cursorY) - Int(lastSentCursorY))
        if dx >= cursorEpsilon || dy >= cursorEpsilon {
            lastSentCursorX = cursorX
            lastSentCursorY = cursorY
            return .sendCursorOnly
        }

        return .skipCompletely
    }

    private func commitFullFrame(
        signature: FrameGridSignature,
        cursorX: UInt16,
        cursorY: UInt16,
        timestamp: TimeInterval
    ) {
        lastSignature = signature
        lastFullFrameAt = timestamp
        lastSentCursorX = cursorX
        lastSentCursorY = cursorY
    }

    // MARK: - BGRA Downsampling & Wire Helpers

    /// Extracts a `cols x rows` (default 32x20 = 640-byte) luma grid from a 32-bit BGRA pixel buffer
    /// using fast integer BT.601 luma `(77*R + 150*G + 29*B) >> 8` over a strided subgrid per cell.
    public static func extractLumaGrid(
        bgraBaseAddress: UnsafeRawPointer,
        width: Int,
        height: Int,
        bytesPerRow: Int,
        cols: Int = 32,
        rows: Int = 20
    ) -> [UInt8] {
        let safeCols = max(1, cols)
        let safeRows = max(1, rows)
        guard width > 0, height > 0, bytesPerRow >= width * 4 else {
            return [UInt8](repeating: 0, count: safeCols * safeRows)
        }

        let pixels = bgraBaseAddress.assumingMemoryBound(to: UInt8.self)
        var out = [UInt8](repeating: 0, count: safeCols * safeRows)

        for r in 0..<safeRows {
            let y0 = (r * height) / safeRows
            let y1 = max(y0 + 1, ((r + 1) * height) / safeRows)
            let stepY = max(1, (y1 - y0) / 8)

            for c in 0..<safeCols {
                let x0 = (c * width) / safeCols
                let x1 = max(x0 + 1, ((c + 1) * width) / safeCols)
                let stepX = max(1, (x1 - x0) / 8)

                var lumaSum = 0
                var sampleCount = 0

                var y = y0
                while y < y1 {
                    let rowBase = y * bytesPerRow
                    var x = x0
                    while x < x1 {
                        let px = rowBase + x * 4
                        let b = Int(pixels[px])
                        let g = Int(pixels[px + 1])
                        let rVal = Int(pixels[px + 2])
                        lumaSum += (29 * b + 150 * g + 77 * rVal) >> 8
                        sampleCount += 1
                        x += stepX
                    }
                    y += stepY
                }

                out[r * safeCols + c] = sampleCount > 0 ? UInt8(clamping: lumaSum / sampleCount) : 0
            }
        }

        return out
    }

    /// Extracts a `cols x rows * 3` (default 32x20x3 = 1920-byte) RGB grid from a 32-bit BGRA pixel buffer.
    public static func extractRgbGrid(
        bgraBaseAddress: UnsafeRawPointer,
        width: Int,
        height: Int,
        bytesPerRow: Int,
        cols: Int = 32,
        rows: Int = 20
    ) -> [UInt8] {
        let safeCols = max(1, cols)
        let safeRows = max(1, rows)
        guard width > 0, height > 0, bytesPerRow >= width * 4 else {
            return [UInt8](repeating: 0, count: safeCols * safeRows * 3)
        }

        let pixels = bgraBaseAddress.assumingMemoryBound(to: UInt8.self)
        var out = [UInt8](repeating: 0, count: safeCols * safeRows * 3)

        for r in 0..<safeRows {
            let y0 = (r * height) / safeRows
            let y1 = max(y0 + 1, ((r + 1) * height) / safeRows)
            let stepY = max(1, (y1 - y0) / 8)

            for c in 0..<safeCols {
                let x0 = (c * width) / safeCols
                let x1 = max(x0 + 1, ((c + 1) * width) / safeCols)
                let stepX = max(1, (x1 - x0) / 8)

                var rSum = 0
                var gSum = 0
                var bSum = 0
                var sampleCount = 0

                var y = y0
                while y < y1 {
                    let rowBase = y * bytesPerRow
                    var x = x0
                    while x < x1 {
                        let px = rowBase + x * 4
                        bSum += Int(pixels[px])
                        gSum += Int(pixels[px + 1])
                        rSum += Int(pixels[px + 2])
                        sampleCount += 1
                        x += stepX
                    }
                    y += stepY
                }

                let dst = (r * safeCols + c) * 3
                if sampleCount > 0 {
                    out[dst] = UInt8(clamping: rSum / sampleCount)
                    out[dst + 1] = UInt8(clamping: gSum / sampleCount)
                    out[dst + 2] = UInt8(clamping: bSum / sampleCount)
                }
            }
        }

        return out
    }

    /// Builds a 5-byte cursor-only wire packet `[0x05][cursorX_u16_be][cursorY_u16_be]`.
    public static func makeCursorOnlyPacket(cursorX: UInt16, cursorY: UInt16) -> Data {
        Data([
            cursorOnlyPacketType,
            UInt8((cursorX >> 8) & 0xFF),
            UInt8(cursorX & 0xFF),
            UInt8((cursorY >> 8) & 0xFF),
            UInt8(cursorY & 0xFF)
        ])
    }
}
