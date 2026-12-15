import XCTest
import CoreGraphics
@testable import SkydiveAnnotationCore

final class AnnotationTrackingTests: XCTestCase {
    private let cols = 80
    private let rows = 50

    private func makeEmptyGrid() -> [OverlayCellSample] {
        Array(repeating: .clear, count: cols * rows)
    }

    private func paintRect(
        in grid: inout [OverlayCellSample],
        normX: Double,
        normY: Double,
        normW: Double,
        normH: Double,
        sample: OverlayCellSample = OverlayCellSample(r: 255, g: 180, b: 32, meanAlpha: 220, maxAlpha: 255)
    ) {
        let c0 = min(max(Int(floor(normX * Double(cols))), 0), cols - 1)
        let c1 = min(max(Int(ceil((normX + normW) * Double(cols))) - 1, c0), cols - 1)
        let r0 = min(max(Int(floor(normY * Double(rows))), 0), rows - 1)
        let r1 = min(max(Int(ceil((normY + normH) * Double(rows))) - 1, r0), rows - 1)
        for r in r0...r1 {
            for c in c0...c1 {
                grid[r * cols + c] = sample
            }
        }
    }

    func testDownsampleBGRADetectsThinStrokeAndLocalizedAnnotation() {
        let width = 320
        let height = 200
        let bpr = width * 4
        var raw = [UInt8](repeating: 0, count: height * bpr)

        // Draw a 1px hollow circle/box outline around normalized center (0.75, 0.35), size ~(0.10, 0.12)
        let x0 = Int(0.70 * Double(width))
        let x1 = Int(0.80 * Double(width))
        let y0 = Int(0.29 * Double(height))
        let y1 = Int(0.41 * Double(height))

        for x in x0...x1 {
            for y in [y0, y1] {
                let idx = y * bpr + x * 4
                raw[idx] = 40      // B
                raw[idx + 1] = 190 // G
                raw[idx + 2] = 255 // R
                raw[idx + 3] = 240 // A
            }
        }
        for y in y0...y1 {
            for x in [x0, x1] {
                let idx = y * bpr + x * 4
                raw[idx] = 40
                raw[idx + 1] = 190
                raw[idx + 2] = 255
                raw[idx + 3] = 240
            }
        }

        let cells = raw.withUnsafeBytes { ptr in
            AnnotationGridAnalyzer.downsampleBGRA(
                baseAddress: ptr.baseAddress!,
                width: width,
                height: height,
                bytesPerRow: bpr,
                cols: cols,
                rows: rows
            )
        }

        let analyzer = AnnotationGridAnalyzer()
        _ = analyzer.processEmptyOverlay(at: 0.0)

        let target = analyzer.processFrame(
            cells: cells,
            cursorX: 0.20,
            cursorY: 0.80,
            timestamp: 2.0
        )

        XCTAssertTrue(target.active)
        XCTAssertEqual(target.centerX, 0.75, accuracy: 0.03)
        XCTAssertEqual(target.centerY, 0.35, accuracy: 0.03)
        XCTAssertEqual(target.width, 0.10, accuracy: 0.04)
        XCTAssertEqual(target.height, 0.12, accuracy: 0.05)
    }

    func testBootHudBaselineAndWaveformMicroAnimationSuppression() {
        let analyzer = AnnotationGridAnalyzer()

        // Frame at boot (t = 0.1s) already has Skydive's top-center HUD pill at x=0.40..0.60, y=0.02..0.08
        var hudGrid = makeEmptyGrid()
        paintRect(in: &hudGrid, normX: 0.40, normY: 0.02, normW: 0.20, normH: 0.06)

        let bootTarget = analyzer.processFrame(
            cells: hudGrid,
            cursorX: 0.50,
            cursorY: 0.50,
            timestamp: 0.1
        )
        XCTAssertFalse(bootTarget.active, "Pre-existing HUD bar at host boot should be absorbed as baseline")

        // Simulate animated listening waveform inside the HUD pill (4 cells changing color)
        var waveformGrid = hudGrid
        paintRect(
            in: &waveformGrid,
            normX: 0.56,
            normY: 0.03,
            normW: 0.025,
            normH: 0.04,
            sample: OverlayCellSample(r: 64, g: 255, b: 160, meanAlpha: 255, maxAlpha: 255)
        )
        let t1 = analyzer.processFrame(cells: waveformGrid, cursorX: 0.5, cursorY: 0.5, timestamp: 3.0)
        let t2 = analyzer.processFrame(cells: waveformGrid, cursorX: 0.5, cursorY: 0.5, timestamp: 3.2)
        XCTAssertFalse(t1.active)
        XCTAssertFalse(t2.active, "Animated waveform inside persistent HUD bar must not trigger false annotation")

        // Now Skydive draws a real callout at (0.25, 0.70) while the HUD waveform continues animating
        var annotatedGrid = waveformGrid
        paintRect(in: &annotatedGrid, normX: 0.18, normY: 0.64, normW: 0.14, normH: 0.12)
        let activeTarget = analyzer.processFrame(cells: annotatedGrid, cursorX: 0.5, cursorY: 0.5, timestamp: 4.0)

        XCTAssertTrue(activeTarget.active)
        XCTAssertEqual(activeTarget.centerX, 0.25, accuracy: 0.03)
        XCTAssertEqual(activeTarget.centerY, 0.70, accuracy: 0.03)
    }

    func testGlowingFourEdgeScreenBorderAndTintDoNotMaskInteriorAnnotation() {
        let analyzer = AnnotationGridAnalyzer()
        _ = analyzer.processEmptyOverlay(at: 0.0)

        // Faint full-screen tint (alpha = 16) + glowing 4-edge screen border
        let faintTint = OverlayCellSample(r: 10, g: 10, b: 20, meanAlpha: 16, maxAlpha: 16)
        var borderGrid = Array(repeating: faintTint, count: cols * rows)
        let glow = OverlayCellSample(r: 80, g: 180, b: 255, meanAlpha: 220, maxAlpha: 240)
        for c in 0..<cols {
            borderGrid[0 * cols + c] = glow
            borderGrid[(rows - 1) * cols + c] = glow
        }
        for r in 0..<rows {
            borderGrid[r * cols + 0] = glow
            borderGrid[r * cols + (cols - 1)] = glow
        }

        let borderOnly = analyzer.processFrame(cells: borderGrid, cursorX: 0.3, cursorY: 0.3, timestamp: 2.0)
        let borderOnly2 = analyzer.processFrame(cells: borderGrid, cursorX: 0.3, cursorY: 0.3, timestamp: 2.2)
        XCTAssertFalse(borderOnly.active)
        XCTAssertFalse(borderOnly2.active, "4-edge screen border alone must not trigger annotation follow")

        // Add interior annotation circle around (0.65, 0.45)
        paintRect(in: &borderGrid, normX: 0.60, normY: 0.39, normW: 0.10, normH: 0.12)
        let interior = analyzer.processFrame(cells: borderGrid, cursorX: 0.3, cursorY: 0.3, timestamp: 3.0)
        XCTAssertTrue(interior.active)
        XCTAssertEqual(interior.centerX, 0.65, accuracy: 0.03)
        XCTAssertEqual(interior.centerY, 0.45, accuracy: 0.03)
        XCTAssertLessThan(interior.width, 0.25)
    }

    func testCursorHaloSuppressedWhileLargerAnnotationOverCursorDetected() {
        let analyzer = AnnotationGridAnalyzer()
        _ = analyzer.processEmptyOverlay(at: 0.0)

        var haloOnly = makeEmptyGrid()
        paintRect(in: &haloOnly, normX: 0.49, normY: 0.48, normW: 0.025, normH: 0.04)
        let r1 = analyzer.processFrame(cells: haloOnly, cursorX: 0.50, cursorY: 0.50, timestamp: 2.0)
        let r2 = analyzer.processFrame(cells: haloOnly, cursorX: 0.50, cursorY: 0.50, timestamp: 2.2)
        XCTAssertFalse(r1.active)
        XCTAssertFalse(r2.active)

        // Larger circle annotation drawn around the cursor location
        var circleAtCursor = makeEmptyGrid()
        paintRect(in: &circleAtCursor, normX: 0.42, normY: 0.40, normW: 0.16, normH: 0.20)
        let r3 = analyzer.processFrame(cells: circleAtCursor, cursorX: 0.50, cursorY: 0.50, timestamp: 3.0)
        XCTAssertTrue(r3.active)
        XCTAssertEqual(r3.centerX, 0.50, accuracy: 0.03)
    }

    func testStepByStepShiftAndReleaseHoldHysteresis() {
        let analyzer = AnnotationGridAnalyzer()
        _ = analyzer.processEmptyOverlay(at: 0.0)

        // Step 1 annotation on left (0.20, 0.30)
        var grid1 = makeEmptyGrid()
        paintRect(in: &grid1, normX: 0.14, normY: 0.24, normW: 0.12, normH: 0.12)
        let step1 = analyzer.processFrame(cells: grid1, cursorX: 0.5, cursorY: 0.5, timestamp: 2.0)
        XCTAssertTrue(step1.active)
        XCTAssertEqual(step1.centerX, 0.20, accuracy: 0.03)

        // Step 2 annotation appears on right (0.82, 0.72) while Step 1 is still visible
        var grid2 = grid1
        paintRect(in: &grid2, normX: 0.76, normY: 0.66, normW: 0.12, normH: 0.12)
        _ = analyzer.processFrame(cells: grid2, cursorX: 0.5, cursorY: 0.5, timestamp: 4.0)
        let step2 = analyzer.processFrame(cells: grid2, cursorX: 0.5, cursorY: 0.5, timestamp: 4.2)
        XCTAssertTrue(step2.active)
        XCTAssertGreaterThan(step2.centerX, 0.65, "Newest annotation cluster should take focus priority")

        // Clear annotations at t = 5.0: should hold during 1.2s grace period, then release
        let empty = makeEmptyGrid()
        let held = analyzer.processFrame(cells: empty, cursorX: 0.5, cursorY: 0.5, timestamp: 5.0)
        XCTAssertTrue(held.active, "Target should remain held briefly during multi-step transitions")

        let released = analyzer.processFrame(cells: empty, cursorX: 0.5, cursorY: 0.5, timestamp: 6.0)
        XCTAssertFalse(released.active, "Target should clear once hold duration expires")
    }

    func testOverlayWindowClassifierFilteringAndCursorCoMovement() {
        let displayBounds = CGRect(x: 0, y: 0, width: 1440, height: 900)
        let selfPID: Int32 = 999

        let dockWin = OverlayWindowCandidate(
            windowID: 1, ownerPID: 100, ownerName: "Dock", bundleIdentifier: "com.apple.dock",
            title: nil, windowLayer: 20, alpha: 1.0, frame: CGRect(x: 200, y: 830, width: 1040, height: 70)
        )
        let imeWin = OverlayWindowCandidate(
            windowID: 2, ownerPID: 101, ownerName: "GoogleJapaneseInput",
            bundleIdentifier: "com.google.inputmethod.Japanese", title: "Candidates",
            windowLayer: 25, alpha: 1.0, frame: CGRect(x: 400, y: 500, width: 220, height: 160)
        )
        let softwareCursorNamed = OverlayWindowCandidate(
            windowID: 3, ownerPID: 200, ownerName: "SkyComputerUseService", bundleIdentifier: nil,
            title: "Software Cursor", windowLayer: 26, alpha: 1.0, frame: CGRect(x: 500, y: 400, width: 126, height: 126)
        )
        let thirdPartyOverlay = OverlayWindowCandidate(
            windowID: 4, ownerPID: 300, ownerName: "ThirdPartyHUD", bundleIdentifier: "com.example.hud",
            title: "Floating", windowLayer: 3, alpha: 1.0, frame: CGRect(x: 50, y: 50, width: 200, height: 100)
        )
        let skydiveCanvas = OverlayWindowCandidate(
            windowID: 5, ownerPID: 200, ownerName: "ChatGPT", bundleIdentifier: "com.openai.chat",
            title: "Skydive Overlay", windowLayer: 26, alpha: 1.0, frame: displayBounds
        )
        let skydiveCallout = OverlayWindowCandidate(
            windowID: 6, ownerPID: 200, ownerName: "ChatGPT", bundleIdentifier: "com.openai.chat",
            title: nil, windowLayer: 27, alpha: 1.0, frame: CGRect(x: 900, y: 300, width: 280, height: 110)
        )

        let selected = OverlayWindowClassifier.selectOverlayWindows(
            [dockWin, imeWin, softwareCursorNamed, thirdPartyOverlay, skydiveCanvas, skydiveCallout],
            displayBounds: displayBounds,
            selfPID: selfPID
        )

        XCTAssertEqual(selected.map(\.windowID), [5, 6], "Should select only OpenAI/Skydive non-cursor overlays")

        let tight = OverlayWindowClassifier.tightNormalizedBounds(from: selected, displayBounds: displayBounds)
        XCTAssertEqual(tight.count, 1, "Full-screen canvas must be excluded from tight window-bounds fallback")
        XCTAssertEqual(tight[0].midX, (900.0 + 140.0) / 1440.0, accuracy: 0.001)

        // Verify untitled cursor-follower window tracking
        var tracker = SoftwareCursorWindowTracker()
        let f1 = OverlayWindowCandidate(
            windowID: 77, ownerPID: 200, ownerName: "SkyComputerUseService", bundleIdentifier: nil,
            title: nil, windowLayer: 102, alpha: 1.0, frame: CGRect(x: 100 - 63, y: 100 - 63, width: 126, height: 126)
        )
        let f2 = OverlayWindowCandidate(
            windowID: 77, ownerPID: 200, ownerName: "SkyComputerUseService", bundleIdentifier: nil,
            title: nil, windowLayer: 102, alpha: 1.0, frame: CGRect(x: 200 - 63, y: 150 - 63, width: 126, height: 126)
        )
        let f3 = OverlayWindowCandidate(
            windowID: 77, ownerPID: 200, ownerName: "SkyComputerUseService", bundleIdentifier: nil,
            title: nil, windowLayer: 102, alpha: 1.0, frame: CGRect(x: 320 - 63, y: 240 - 63, width: 126, height: 126)
        )
        XCTAssertTrue(tracker.update(candidates: [f1], displayBounds: displayBounds, cursorPoint: CGPoint(x: 100, y: 100)).isEmpty)
        XCTAssertTrue(tracker.update(candidates: [f2], displayBounds: displayBounds, cursorPoint: CGPoint(x: 200, y: 150)).isEmpty)
        let locked = tracker.update(candidates: [f3], displayBounds: displayBounds, cursorPoint: CGPoint(x: 320, y: 240))
        XCTAssertTrue(locked.contains(77))
    }

    func testWireEmitterGatingAndHeartbeats() {
        var emitter = AnnotationWireEmitter(heartbeatIntervalSeconds: 2.0, positionEpsilon: 0.01)

        // Initial inactive state should not emit noise
        XCTAssertNil(emitter.nextPayloadIfNeeded(for: .inactive, at: 1.0))

        let active = AnnotationTarget(active: true, centerX: 0.72, centerY: 0.34, width: 0.10, height: 0.12, source: "overlay_pixels")
        let p1 = emitter.nextPayloadIfNeeded(for: active, at: 2.0)
        XCTAssertEqual(p1?["active"] as? Bool, true)

        // Sub-epsilon jitter before heartbeat interval should be suppressed
        let jitter = AnnotationTarget(active: true, centerX: 0.723, centerY: 0.341, width: 0.10, height: 0.12, source: "overlay_pixels")
        XCTAssertNil(emitter.nextPayloadIfNeeded(for: jitter, at: 2.5))

        // Heartbeat after 2.0s while still active
        XCTAssertNotNil(emitter.nextPayloadIfNeeded(for: jitter, at: 4.1))

        // Immediate emission on deactivation, then silence
        let clear = emitter.nextPayloadIfNeeded(for: .inactive, at: 4.5)
        XCTAssertEqual(clear?["active"] as? Bool, false)
        XCTAssertNil(emitter.nextPayloadIfNeeded(for: .inactive, at: 5.0))
    }
}
