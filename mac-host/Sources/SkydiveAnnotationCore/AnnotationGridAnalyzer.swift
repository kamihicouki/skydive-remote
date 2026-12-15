import Foundation
import CoreGraphics

/// Aggregated RGBA sample for a single grid cell of the isolated overlay buffer.
public struct OverlayCellSample: Equatable, Sendable {
    public var r: UInt8
    public var g: UInt8
    public var b: UInt8
    public var meanAlpha: UInt8
    public var maxAlpha: UInt8

    public static let clear = OverlayCellSample(r: 0, g: 0, b: 0, meanAlpha: 0, maxAlpha: 0)

    public init(r: UInt8, g: UInt8, b: UInt8, meanAlpha: UInt8, maxAlpha: UInt8) {
        self.r = r
        self.g = g
        self.b = b
        self.meanAlpha = meanAlpha
        self.maxAlpha = maxAlpha
    }
}

/// Normalized `[0, 1]` target emitted by `AnnotationGridAnalyzer`.
public struct AnnotationTarget: Equatable, Sendable {
    public let active: Bool
    public let centerX: Double
    public let centerY: Double
    public let width: Double
    public let height: Double
    public let source: String

    public static let inactive = AnnotationTarget(
        active: false,
        centerX: 0.5,
        centerY: 0.5,
        width: 0.0,
        height: 0.0,
        source: "none"
    )

    public init(
        active: Bool,
        centerX: Double,
        centerY: Double,
        width: Double,
        height: Double,
        source: String
    ) {
        self.active = active
        self.centerX = min(max(centerX, 0.0), 1.0)
        self.centerY = min(max(centerY, 0.0), 1.0)
        self.width = min(max(width, 0.0), 1.0)
        self.height = min(max(height, 0.0), 1.0)
        self.source = source
    }
}

/// Stateful spatial-temporal analyzer for isolated `windowLayer > 0` overlay frames.
///
/// Handles both full-screen transparent annotation canvases and individual floating callout windows,
/// while suppressing:
/// - Uniform faint screen dimmers and 4-edge glowing screen-sharing borders
/// - Persistent Skydive HUD bars and internal micro-animations (such as pulsing waveform icons)
/// - Floating software cursor halos around the live cursor location
public final class AnnotationGridAnalyzer {
    public struct Configuration: Sendable {
        public var cols: Int = 80
        public var rows: Int = 50
        public var foregroundAlphaMargin: Int = 24
        public var chromeColorDeltaThreshold: Int = 80
        public var cursorExclusionRadiusX: Double = 0.038
        public var cursorExclusionRadiusY: Double = 0.060
        public var clusterBridgeRadiusCells: Int = 2
        public var coOccurringMergeDistance: Double = 0.24
        public var coOccurringWindowSeconds: TimeInterval = 0.65
        public var minClusterCells: Int = 2
        public var fastConfirmCellCount: Int = 6
        public var onsetConfirmationFrames: Int = 2
        public var maxAnnotationDimensionFraction: Double = 0.86
        public var bootBaselineWindowSeconds: TimeInterval = 1.2
        public var skydiveToggleGraceSeconds: TimeInterval = 2.5
        public var stationaryChromeAbsorptionSeconds: TimeInterval = 25.0
        public var knownHudMicroChangeMaxCells: Int = 14
        public var releaseHoldSeconds: TimeInterval = 1.2

        public init() {}
    }

    private struct RawCluster {
        var cells: [Int]
        var minCol: Int
        var maxCol: Int
        var minRow: Int
        var maxRow: Int
        var normRect: CGRect
    }

    private struct TrackedCluster {
        let id: Int
        var normRect: CGRect
        var cells: [Int]
        var firstSeenAt: TimeInterval
        var lastUpdatedAt: TimeInterval
        var lastGrowthOrMoveAt: TimeInterval
        var seenFrames: Int
    }

    public let config: Configuration

    private var startTimestamp: TimeInterval?
    private var absorbedBootFrame: Bool = false
    private var lastSkydiveToggleAt: TimeInterval?

    private var chromeBaseline: [OverlayCellSample]
    private var knownHudRects: [CGRect] = []
    private var trackedClusters: [TrackedCluster] = []
    private var nextClusterID: Int = 1

    private var smoothedTarget: AnnotationTarget?
    private var lastActiveAt: TimeInterval?

    public init(config: Configuration = Configuration()) {
        self.config = config
        self.chromeBaseline = Array(repeating: .clear, count: config.cols * config.rows)
    }

    /// Call when the user triggers `⌃Space` (`toggle_skydive`) so a newly summoned persistent
    /// top/bottom control pill is absorbed as HUD chrome rather than treated as an annotation.
    public func notifySkydiveToggle(at timestamp: TimeInterval) {
        lastSkydiveToggleAt = timestamp
    }

    /// Call when `Esc x 2` (`emergency_stop`) is sent or when resetting session state.
    public func reset() {
        chromeBaseline = Array(repeating: .clear, count: config.cols * config.rows)
        knownHudRects.removeAll()
        trackedClusters.removeAll()
        smoothedTarget = nil
        lastActiveAt = nil
        absorbedBootFrame = true
    }

    /// Call when zero candidate overlay windows exist on screen.
    public func processEmptyOverlay(at timestamp: TimeInterval) -> AnnotationTarget {
        ensureStartTime(timestamp)
        absorbedBootFrame = true
        trackedClusters.removeAll()
        chromeBaseline = Array(repeating: .clear, count: config.cols * config.rows)
        knownHudRects.removeAll()

        if let held = smoothedTarget,
           held.active,
           let activeAt = lastActiveAt,
           timestamp - activeAt < config.releaseHoldSeconds {
            return held
        }

        smoothedTarget = nil
        lastActiveAt = nil
        return .inactive
    }

    /// Processes a downsampled `cols x rows` overlay grid and returns the active annotation target (if any).
    public func processFrame(
        cells: [OverlayCellSample],
        cursorX: Double,
        cursorY: Double,
        timestamp: TimeInterval,
        source: String = "overlay_pixels"
    ) -> AnnotationTarget {
        let total = config.cols * config.rows
        guard cells.count == total else { return .inactive }

        let bootAt = ensureStartTime(timestamp)
        let foregroundThreshold = computeForegroundAlphaThreshold(cells: cells)

        // If skydive-mac-host just booted while Skydive's persistent HUD bar was already on screen,
        // absorb any already-present non-empty frame within the boot window as static chrome baseline.
        if !absorbedBootFrame {
            absorbedBootFrame = true
            if timestamp - bootAt <= config.bootBaselineWindowSeconds {
                let hasAnyOpaque = cells.contains { Int($0.maxAlpha) >= foregroundThreshold }
                if hasAnyOpaque {
                    chromeBaseline = cells
                    registerBaselineHudComponents(from: cells, threshold: foregroundThreshold)
                    return .inactive
                }
            }
        }

        // Step 1: Identify foreground cells & suppress 4-edge glowing screen borders
        var isForeground = Array(repeating: false, count: total)
        for idx in 0..<total {
            if Int(cells[idx].maxAlpha) >= foregroundThreshold {
                isForeground[idx] = true
            }
        }
        suppressPerimeterBorderIfPresent(&isForeground)

        // Step 2: Detect cells newly opaque or significantly changed relative to absorbed static chrome
        var isActiveCell = Array(repeating: false, count: total)
        for idx in 0..<total {
            guard isForeground[idx] else { continue }
            let cur = cells[idx]
            let base = chromeBaseline[idx]
            if Int(base.maxAlpha) < foregroundThreshold {
                isActiveCell[idx] = true
            } else {
                let colorDelta =
                    abs(Int(cur.r) - Int(base.r)) +
                    abs(Int(cur.g) - Int(base.g)) +
                    abs(Int(cur.b) - Int(base.b)) +
                    abs(Int(cur.maxAlpha) - Int(base.maxAlpha))
                if colorDelta >= config.chromeColorDeltaThreshold {
                    isActiveCell[idx] = true
                }
            }
        }

        // If a cell in chromeBaseline has completely disappeared (alpha returned to clear), release its baseline
        // so future annotations drawn at that location are detected cleanly.
        for idx in 0..<total {
            if !isForeground[idx] && chromeBaseline[idx].maxAlpha > 0 {
                chromeBaseline[idx] = .clear
            }
        }
        if !isForeground.contains(true) {
            knownHudRects.removeAll()
        }

        // Step 3: Suppress micro-animations (e.g. pulsing listening waveform icon) confined inside known HUD bars
        suppressKnownHudMicroAnimations(&isActiveCell)

        // Step 4: Connected-component clustering with gap bridging for multi-word text / dashed strokes
        let rawClusters = extractClusters(from: isActiveCell)
        let filteredClusters = rawClusters.filter { cluster in
            guard cluster.cells.count >= config.minClusterCells else { return false }
            if cluster.normRect.width > config.maxAnnotationDimensionFraction &&
                cluster.normRect.height > config.maxAnnotationDimensionFraction {
                return false
            }
            if isPureCursorHalo(cluster: cluster, cursorX: cursorX, cursorY: cursorY) {
                return false
            }
            return true
        }

        // Step 5: Update temporal cluster tracking & absorb stationary HUD / long-lived static chrome
        updateTrackedClusters(with: filteredClusters, cells: cells, timestamp: timestamp)

        // Step 6: Pick winning annotation cluster(s)
        let confirmed = trackedClusters.filter {
            $0.seenFrames >= config.onsetConfirmationFrames || $0.cells.count >= config.fastConfirmCellCount
        }

        guard let primary = confirmed.max(by: { lhs, rhs in
            if abs(lhs.lastGrowthOrMoveAt - rhs.lastGrowthOrMoveAt) > 0.05 {
                return lhs.lastGrowthOrMoveAt < rhs.lastGrowthOrMoveAt
            }
            return lhs.cells.count < rhs.cells.count
        }) else {
            if let held = smoothedTarget,
               held.active,
               let activeAt = lastActiveAt,
               timestamp - activeAt < config.releaseHoldSeconds {
                return held
            }
            smoothedTarget = nil
            lastActiveAt = nil
            return .inactive
        }

        // Union co-occurring nearby clusters (e.g. circle + adjacent text callout drawn together)
        var combinedRect = primary.normRect
        for other in confirmed where other.id != primary.id {
            if abs(other.lastGrowthOrMoveAt - primary.lastGrowthOrMoveAt) <= config.coOccurringWindowSeconds,
               rectEdgeDistance(combinedRect, other.normRect) <= config.coOccurringMergeDistance {
                combinedRect = combinedRect.union(other.normRect)
            }
        }

        let rawTarget = AnnotationTarget(
            active: true,
            centerX: combinedRect.midX,
            centerY: combinedRect.midY,
            width: combinedRect.width,
            height: combinedRect.height,
            source: source
        )

        lastActiveAt = timestamp
        let smoothed = applyTemporalSmoothing(next: rawTarget)
        smoothedTarget = smoothed
        return smoothed
    }

    // MARK: - Downsampling & Synthesis Helpers

    /// Downsamples a non-planar `kCVPixelFormatType_32BGRA` buffer into a `cols x rows` grid.
    public static func downsampleBGRA(
        baseAddress: UnsafeRawPointer,
        width: Int,
        height: Int,
        bytesPerRow: Int,
        cols: Int = 80,
        rows: Int = 50
    ) -> [OverlayCellSample] {
        let total = cols * rows
        guard width > 0, height > 0, cols > 0, rows > 0, bytesPerRow >= width * 4 else {
            return Array(repeating: .clear, count: max(total, 0))
        }

        let bytes = baseAddress.assumingMemoryBound(to: UInt8.self)
        var out = Array(repeating: OverlayCellSample.clear, count: total)

        for row in 0..<rows {
            let y0 = (row * height) / rows
            let y1 = max(y0 + 1, ((row + 1) * height) / rows)

            for col in 0..<cols {
                let x0 = (col * width) / cols
                let x1 = max(x0 + 1, ((col + 1) * width) / cols)

                var sumAlpha = 0
                var maxAlpha = 0
                var fgSumR = 0
                var fgSumG = 0
                var fgSumB = 0
                var fgCount = 0
                var pixelCount = 0

                var y = y0
                while y < y1 {
                    let rowOffset = y * bytesPerRow
                    var x = x0
                    while x < x1 {
                        let px = rowOffset + x * 4
                        let b = Int(bytes[px])
                        let g = Int(bytes[px + 1])
                        let r = Int(bytes[px + 2])
                        let a = Int(bytes[px + 3])

                        sumAlpha += a
                        if a > maxAlpha { maxAlpha = a }
                        if a > 16 {
                            fgSumR += r
                            fgSumG += g
                            fgSumB += b
                            fgCount += 1
                        }
                        pixelCount += 1
                        x += 1
                    }
                    y += 1
                }

                let idx = row * cols + col
                if pixelCount > 0 && maxAlpha > 0 {
                    let meanA = UInt8(min(max(sumAlpha / pixelCount, 0), 255))
                    if fgCount > 0 {
                        out[idx] = OverlayCellSample(
                            r: UInt8(min(max(fgSumR / fgCount, 0), 255)),
                            g: UInt8(min(max(fgSumG / fgCount, 0), 255)),
                            b: UInt8(min(max(fgSumB / fgCount, 0), 255)),
                            meanAlpha: meanA,
                            maxAlpha: UInt8(min(maxAlpha, 255))
                        )
                    } else {
                        out[idx] = OverlayCellSample(
                            r: 0,
                            g: 0,
                            b: 0,
                            meanAlpha: meanA,
                            maxAlpha: UInt8(min(maxAlpha, 255))
                        )
                    }
                }
            }
        }

        return out
    }

    /// Synthesizes a `cols x rows` grid from normalized `[0, 1]` window rectangles (`window_bounds` fallback).
    public static func synthesizeGrid(
        fromNormalizedRects rects: [CGRect],
        cols: Int = 80,
        rows: Int = 50
    ) -> [OverlayCellSample] {
        var grid = Array(repeating: OverlayCellSample.clear, count: cols * rows)
        guard !rects.isEmpty else { return grid }

        let fill = OverlayCellSample(r: 255, g: 200, b: 64, meanAlpha: 255, maxAlpha: 255)
        for rect in rects {
            let c0 = min(max(Int(floor(rect.minX * Double(cols))), 0), cols - 1)
            let c1 = min(max(Int(ceil(rect.maxX * Double(cols))) - 1, c0), cols - 1)
            let r0 = min(max(Int(floor(rect.minY * Double(rows))), 0), rows - 1)
            let r1 = min(max(Int(ceil(rect.maxY * Double(rows))) - 1, r0), rows - 1)
            for r in r0...r1 {
                for c in c0...c1 {
                    grid[r * cols + c] = fill
                }
            }
        }
        return grid
    }

    // MARK: - Internal Pipeline Stages

    @discardableResult
    private func ensureStartTime(_ timestamp: TimeInterval) -> TimeInterval {
        if let existing = startTimestamp {
            return existing
        }
        startTimestamp = timestamp
        return timestamp
    }

    private func computeForegroundAlphaThreshold(cells: [OverlayCellSample]) -> Int {
        var histogram = [Int](repeating: 0, count: 256)
        for cell in cells {
            histogram[Int(cell.maxAlpha)] += 1
        }
        let half = cells.count / 2
        var cumulative = 0
        var median = 0
        for alpha in 0..<256 {
            cumulative += histogram[alpha]
            if cumulative > half {
                median = alpha
                break
            }
        }
        return min(240, max(24, median + config.foregroundAlphaMargin))
    }

    private func suppressPerimeterBorderIfPresent(_ isForeground: inout [Bool]) {
        let cols = config.cols
        let rows = config.rows
        guard cols >= 10, rows >= 10 else { return }

        let band = 2
        var topLit = 0, topTotal = 0
        var bottomLit = 0, bottomTotal = 0
        var leftLit = 0, leftTotal = 0
        var rightLit = 0, rightTotal = 0

        for r in 0..<band {
            for c in 0..<cols {
                topTotal += 1
                if isForeground[r * cols + c] { topLit += 1 }
            }
        }
        for r in (rows - band)..<rows {
            for c in 0..<cols {
                bottomTotal += 1
                if isForeground[r * cols + c] { bottomLit += 1 }
            }
        }
        for r in 0..<rows {
            for c in 0..<band {
                leftTotal += 1
                if isForeground[r * cols + c] { leftLit += 1 }
            }
            for c in (cols - band)..<cols {
                rightTotal += 1
                if isForeground[r * cols + c] { rightLit += 1 }
            }
        }

        var litEdges = 0
        if Double(topLit) / Double(max(topTotal, 1)) >= 0.35 { litEdges += 1 }
        if Double(bottomLit) / Double(max(bottomTotal, 1)) >= 0.35 { litEdges += 1 }
        if Double(leftLit) / Double(max(leftTotal, 1)) >= 0.35 { litEdges += 1 }
        if Double(rightLit) / Double(max(rightTotal, 1)) >= 0.35 { litEdges += 1 }

        guard litEdges >= 3 else { return }

        for r in 0..<rows {
            for c in 0..<cols {
                if r < band || r >= rows - band || c < band || c >= cols - band {
                    isForeground[r * cols + c] = false
                }
            }
        }
    }

    private func registerBaselineHudComponents(from cells: [OverlayCellSample], threshold: Int) {
        var mask = Array(repeating: false, count: cells.count)
        for i in 0..<cells.count where Int(cells[i].maxAlpha) >= threshold {
            mask[i] = true
        }
        suppressPerimeterBorderIfPresent(&mask)
        for cluster in extractClusters(from: mask) where cluster.cells.count >= config.minClusterCells {
            if cluster.normRect.width <= 0.65 && cluster.normRect.height <= 0.30 {
                appendKnownHudRect(cluster.normRect)
            }
        }
    }

    private func appendKnownHudRect(_ rect: CGRect) {
        let padX = 1.5 / Double(config.cols)
        let padY = 1.5 / Double(config.rows)
        let padded = rect.insetBy(dx: -padX, dy: -padY)
        for i in 0..<knownHudRects.count {
            if knownHudRects[i].intersects(padded) {
                knownHudRects[i] = knownHudRects[i].union(padded)
                return
            }
        }
        knownHudRects.append(padded)
    }

    private func suppressKnownHudMicroAnimations(_ isActiveCell: inout [Bool]) {
        guard !knownHudRects.isEmpty else { return }
        let cols = config.cols
        let rows = config.rows

        for hudRect in knownHudRects {
            var insideIndices: [Int] = []
            for r in 0..<rows {
                let ny = (Double(r) + 0.5) / Double(rows)
                guard ny >= hudRect.minY && ny <= hudRect.maxY else { continue }
                for c in 0..<cols {
                    let nx = (Double(c) + 0.5) / Double(cols)
                    if nx >= hudRect.minX && nx <= hudRect.maxX {
                        let idx = r * cols + c
                        if isActiveCell[idx] {
                            insideIndices.append(idx)
                        }
                    }
                }
            }

            if !insideIndices.isEmpty && insideIndices.count <= config.knownHudMicroChangeMaxCells {
                for idx in insideIndices {
                    isActiveCell[idx] = false
                }
            }
        }
    }

    private func extractClusters(from mask: [Bool]) -> [RawCluster] {
        let cols = config.cols
        let rows = config.rows
        let radius = max(config.clusterBridgeRadiusCells, 1)
        var visited = Array(repeating: false, count: mask.count)
        var clusters: [RawCluster] = []
        var queue: [Int] = []

        for start in 0..<mask.count {
            guard mask[start], !visited[start] else { continue }
            visited[start] = true
            queue.removeAll(keepingCapacity: true)
            queue.append(start)

            var head = 0
            var minCol = cols, maxCol = 0
            var minRow = rows, maxRow = 0

            while head < queue.count {
                let curr = queue[head]
                head += 1

                let r = curr / cols
                let c = curr % cols
                if c < minCol { minCol = c }
                if c > maxCol { maxCol = c }
                if r < minRow { minRow = r }
                if r > maxRow { maxRow = r }

                let r0 = max(0, r - radius)
                let r1 = min(rows - 1, r + radius)
                let c0 = max(0, c - radius)
                let c1 = min(cols - 1, c + radius)

                for nr in r0...r1 {
                    for nc in c0...c1 {
                        let nIdx = nr * cols + nc
                        if mask[nIdx] && !visited[nIdx] {
                            visited[nIdx] = true
                            queue.append(nIdx)
                        }
                    }
                }
            }

            let normX = Double(minCol) / Double(cols)
            let normY = Double(minRow) / Double(rows)
            let normW = Double(maxCol - minCol + 1) / Double(cols)
            let normH = Double(maxRow - minRow + 1) / Double(rows)

            clusters.append(
                RawCluster(
                    cells: queue,
                    minCol: minCol,
                    maxCol: maxCol,
                    minRow: minRow,
                    maxRow: maxRow,
                    normRect: CGRect(x: normX, y: normY, width: normW, height: normH)
                )
            )
        }

        return clusters
    }

    private func isPureCursorHalo(cluster: RawCluster, cursorX: Double, cursorY: Double) -> Bool {
        let cols = Double(config.cols)
        let rows = Double(config.rows)
        for idx in cluster.cells {
            let r = Double(idx / config.cols) + 0.5
            let c = Double(idx % config.cols) + 0.5
            let nx = c / cols
            let ny = r / rows
            if abs(nx - cursorX) > config.cursorExclusionRadiusX ||
                abs(ny - cursorY) > config.cursorExclusionRadiusY {
                return false
            }
        }
        return true
    }

    private func isHudBarShape(_ rect: CGRect) -> Bool {
        let centeredHorizontally = rect.midX >= 0.25 && rect.midX <= 0.75
        let nearTopOrBottom = rect.midY <= 0.16 || rect.midY >= 0.84
        let compactBar = rect.width <= 0.52 && rect.height <= 0.13
        return centeredHorizontally && nearTopOrBottom && compactBar
    }

    private func updateTrackedClusters(
        with current: [RawCluster],
        cells: [OverlayCellSample],
        timestamp: TimeInterval
    ) {
        var matchedTrackIDs = Set<Int>()
        var updatedTracks: [TrackedCluster] = []

        let inToggleGrace: Bool = {
            guard let toggleAt = lastSkydiveToggleAt else { return false }
            return timestamp - toggleAt <= config.skydiveToggleGraceSeconds
        }()

        for raw in current {
            // If `toggle_skydive` was just sent, absorb a newly summoned top/bottom HUD control bar immediately.
            if inToggleGrace && isHudBarShape(raw.normRect) {
                for idx in raw.cells {
                    chromeBaseline[idx] = cells[idx]
                }
                appendKnownHudRect(raw.normRect)
                continue
            }

            if let matchIndex = trackedClusters.firstIndex(where: { track in
                !matchedTrackIDs.contains(track.id) && rectsRoughlyMatch(track.normRect, raw.normRect)
            }) {
                var track = trackedClusters[matchIndex]
                matchedTrackIDs.insert(track.id)

                let significantChange = !rectsCloselyStationary(track.normRect, raw.normRect)
                track.normRect = raw.normRect
                track.cells = raw.cells
                track.lastUpdatedAt = timestamp
                track.seenFrames += 1
                if significantChange {
                    track.lastGrowthOrMoveAt = timestamp
                }

                // Promote long-lived completely stationary components to static HUD/chrome baseline.
                if timestamp - track.lastGrowthOrMoveAt >= config.stationaryChromeAbsorptionSeconds {
                    for idx in raw.cells {
                        chromeBaseline[idx] = cells[idx]
                    }
                    appendKnownHudRect(raw.normRect)
                } else {
                    updatedTracks.append(track)
                }
            } else {
                let id = nextClusterID
                nextClusterID += 1
                updatedTracks.append(
                    TrackedCluster(
                        id: id,
                        normRect: raw.normRect,
                        cells: raw.cells,
                        firstSeenAt: timestamp,
                        lastUpdatedAt: timestamp,
                        lastGrowthOrMoveAt: timestamp,
                        seenFrames: 1
                    )
                )
            }
        }

        trackedClusters = updatedTracks
    }

    private func rectsRoughlyMatch(_ a: CGRect, _ b: CGRect) -> Bool {
        if a.intersects(b) { return true }
        return hypot(a.midX - b.midX, a.midY - b.midY) <= 0.08
    }

    private func rectsCloselyStationary(_ a: CGRect, _ b: CGRect) -> Bool {
        abs(a.midX - b.midX) <= 0.020 &&
            abs(a.midY - b.midY) <= 0.020 &&
            abs(a.width - b.width) <= 0.025 &&
            abs(a.height - b.height) <= 0.025
    }

    private func rectEdgeDistance(_ a: CGRect, _ b: CGRect) -> Double {
        let dx = max(0.0, max(a.minX - b.maxX, b.minX - a.maxX))
        let dy = max(0.0, max(a.minY - b.maxY, b.minY - a.maxY))
        return hypot(dx, dy)
    }

    private func applyTemporalSmoothing(next: AnnotationTarget) -> AnnotationTarget {
        guard let prev = smoothedTarget, prev.active else {
            return next
        }
        let dist = hypot(next.centerX - prev.centerX, next.centerY - prev.centerY)
        let sizeDelta = abs(next.width - prev.width) + abs(next.height - prev.height)

        // Deadband to ignore sub-cell quantization jitter
        if dist < 0.008 && sizeDelta < 0.015 {
            return prev
        }

        // Jump quickly when a new annotation appears far away; smooth gently on local expansions
        let alpha = dist > 0.09 ? 0.78 : 0.45
        return AnnotationTarget(
            active: true,
            centerX: prev.centerX + (next.centerX - prev.centerX) * alpha,
            centerY: prev.centerY + (next.centerY - prev.centerY) * alpha,
            width: prev.width + (next.width - prev.width) * alpha,
            height: prev.height + (next.height - prev.height) * alpha,
            source: next.source
        )
    }
}
