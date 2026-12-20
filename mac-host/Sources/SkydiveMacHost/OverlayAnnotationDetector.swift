import Foundation
@preconcurrency import ScreenCaptureKit
import CoreGraphics
import CoreMedia
import CoreVideo
import SkydiveAnnotationCore

/// Monitors macOS `windowLayer > 0` overlay windows on the captured display using public
/// CoreGraphics (`CGWindowListCopyWindowInfo`) and ScreenCaptureKit (`SCContentFilter(display:including:)`)
/// APIs to locate Skydive on-screen annotations without relying on private OpenAI protocols.
final class OverlayAnnotationDetector: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    var onAnnotationPayload: (([String: Any], AnnotationTarget) -> Void)?

    private let strictOpenAIOnly: Bool
    private let debugLogging: Bool
    private let selfPID: Int32 = ProcessInfo.processInfo.processIdentifier

    private let detectorQueue = DispatchQueue(label: "jp.solutus.skydive.annotation", qos: .utility)
    private let analyzer = AnnotationGridAnalyzer()
    private var wireEmitter = AnnotationWireEmitter()
    private var cursorWindowTracker = SoftwareCursorWindowTracker()

    private var activeDisplay: SCDisplay?
    private var pollTimer: DispatchSourceTimer?
    private var overlayStream: SCStream?
    private var capturedWindowIDs: [UInt32] = []
    private var loggedWindowIDs: Set<UInt32> = []
    private var isSyncingStream: Bool = false
    private var isStopped: Bool = true

    private var lastSampledCells: [OverlayCellSample]?
    private var lastStreamSampleAt: TimeInterval = 0
    private var usingBoundsFallbackRects: [CGRect] = []

    private let overlayWidth = 320
    private let overlayHeight = 200
    private let overlayFps = 6

    init(strictOpenAIOnly: Bool = false, debugLogging: Bool = false) {
        self.strictOpenAIOnly = strictOpenAIOnly
        self.debugLogging = debugLogging
        super.init()
    }

    func start(display: SCDisplay) {
        detectorQueue.async { [weak self] in
            guard let self = self else { return }
            self.activeDisplay = display
            self.isStopped = false
            self.capturedWindowIDs = []
            self.lastSampledCells = nil
            self.usingBoundsFallbackRects = []

            // Anchor boot timestamp immediately so pre-existing HUD bars at launch are absorbed,
            // while overlay windows appearing later in the session are tracked immediately.
            let bootNow = ProcessInfo.processInfo.systemUptime
            _ = self.pollWindowsAndSync(now: bootNow, isInitialBootPoll: true)

            let timer = DispatchSource.makeTimerSource(queue: self.detectorQueue)
            timer.schedule(deadline: .now() + .milliseconds(350), repeating: .milliseconds(350))
            timer.setEventHandler { [weak self] in
                guard let self = self, !self.isStopped else { return }
                let now = ProcessInfo.processInfo.systemUptime
                self.pollWindowsAndSync(now: now, isInitialBootPoll: false)
            }
            timer.resume()
            self.pollTimer = timer
        }
    }

    func stop() async {
        let streamToStop: SCStream? = await withCheckedContinuation { continuation in
            detectorQueue.async {
                self.isStopped = true
                self.pollTimer?.cancel()
                self.pollTimer = nil
                let existing = self.overlayStream
                self.overlayStream = nil
                self.capturedWindowIDs = []
                self.lastSampledCells = nil
                self.usingBoundsFallbackRects = []
                self.analyzer.reset()
                continuation.resume(returning: existing)
            }
        }
        if let stream = streamToStop {
            try? await stream.stopCapture()
        }
    }

    func notifyShortcut(_ action: ShortcutInjector.Action) {
        detectorQueue.async {
            let now = ProcessInfo.processInfo.systemUptime
            switch action {
            case .toggleSkydive:
                self.analyzer.notifySkydiveToggle(at: now)
            case .emergencyStop:
                self.analyzer.reset()
                self.lastSampledCells = nil
                self.emitIfNeeded(target: .inactive, at: now)
            case .toggleVoice:
                break
            }
        }
    }

    // MARK: - Window Polling & Stream Synchronization

    @discardableResult
    private func pollWindowsAndSync(now: TimeInterval, isInitialBootPoll: Bool) -> Bool {
        guard let display = activeDisplay else { return false }
        let displayBounds = CGDisplayBounds(display.displayID)
        guard displayBounds.width > 1, displayBounds.height > 1 else { return false }

        let cursorPoint = CGEvent(source: nil)?.location
        let (normCursorX, normCursorY) = normalizedCursor(point: cursorPoint, displayBounds: displayBounds)

        let cgCandidates = queryCGOverlayCandidates()
        let cursorLockedIDs = cursorWindowTracker.update(
            candidates: cgCandidates,
            displayBounds: displayBounds,
            cursorPoint: cursorPoint
        )
        let selectedCG = OverlayWindowClassifier.selectOverlayWindows(
            cgCandidates,
            displayBounds: displayBounds,
            selfPID: selfPID,
            cursorLockedWindowIDs: cursorLockedIDs,
            strictOpenAIOnly: strictOpenAIOnly
        )

        logOverlayChangesIfNeeded(selectedCG)

        if selectedCG.isEmpty {
            if !isInitialBootPoll || cgCandidates.isEmpty {
                let target = analyzer.processEmptyOverlay(at: now)
                emitIfNeeded(target: target, at: now)
            }
            usingBoundsFallbackRects = []
            lastSampledCells = nil
            if overlayStream != nil && !isSyncingStream {
                teardownOverlayStreamAsync()
            }
            return false
        }

        let desiredIDs = selectedCG.map(\.windowID)
        if desiredIDs != capturedWindowIDs && !isSyncingStream {
            syncOverlayStreamAsync(
                display: display,
                displayBounds: displayBounds,
                desiredCGWindows: selectedCG,
                cursorLockedIDs: cursorLockedIDs
            )
        }

        // If ScreenCaptureKit could not attach to the window(s) and we fell back to tight window bounds,
        // or if WindowServer coalesced idle SCStream callbacks for a static annotation, advance analyzer clock.
        if !usingBoundsFallbackRects.isEmpty {
            let synthetic = AnnotationGridAnalyzer.synthesizeGrid(fromNormalizedRects: usingBoundsFallbackRects)
            let target = analyzer.processFrame(
                cells: synthetic,
                cursorX: normCursorX,
                cursorY: normCursorY,
                timestamp: now,
                source: "window_bounds"
            )
            emitIfNeeded(target: target, at: now)
        } else if overlayStream != nil,
                  now - lastStreamSampleAt >= 0.45,
                  let cachedCells = lastSampledCells {
            let target = analyzer.processFrame(
                cells: cachedCells,
                cursorX: normCursorX,
                cursorY: normCursorY,
                timestamp: now,
                source: "overlay_pixels"
            )
            emitIfNeeded(target: target, at: now)
        }

        return true
    }

    private func queryCGOverlayCandidates() -> [OverlayWindowCandidate] {
        guard let infoList = CGWindowListCopyWindowInfo(
            [.optionOnScreenOnly, .excludeDesktopElements],
            kCGNullWindowID
        ) as? [[String: Any]] else {
            return []
        }

        var result: [OverlayWindowCandidate] = []
        result.reserveCapacity(16)

        for entry in infoList {
            guard let layer = (entry[kCGWindowLayer as String] as? NSNumber)?.intValue,
                  layer > 0,
                  let winID = (entry[kCGWindowNumber as String] as? NSNumber)?.uint32Value,
                  let ownerPID = (entry[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value else {
                continue
            }

            let alpha = (entry[kCGWindowAlpha as String] as? NSNumber)?.doubleValue ?? 1.0
            guard alpha > 0.02 else { continue }

            guard let rawBounds = entry[kCGWindowBounds as String],
                  CFGetTypeID(rawBounds as CFTypeRef) == CFDictionaryGetTypeID(),
                  let rect = CGRect(dictionaryRepresentation: rawBounds as! CFDictionary) else {
                continue
            }

            let ownerName = (entry[kCGWindowOwnerName as String] as? String) ?? ""
            let title = entry[kCGWindowName as String] as? String

            result.append(
                OverlayWindowCandidate(
                    windowID: winID,
                    ownerPID: ownerPID,
                    ownerName: ownerName,
                    bundleIdentifier: nil,
                    title: title,
                    windowLayer: layer,
                    alpha: alpha,
                    frame: rect
                )
            )
        }

        return result
    }

    private func syncOverlayStreamAsync(
        display: SCDisplay,
        displayBounds: CGRect,
        desiredCGWindows: [OverlayWindowCandidate],
        cursorLockedIDs: Set<UInt32>
    ) {
        isSyncingStream = true
        let desiredIDSet = Set(desiredCGWindows.map(\.windowID))

        Task { [weak self] in
            guard let self = self else { return }
            do {
                let shareable = try await SCShareableContent.excludingDesktopWindows(true, onScreenWindowsOnly: true)

                // Enrich candidates with bundleIdentifier from SCRunningApplication and re-run classifier
                var scByID: [UInt32: SCWindow] = [:]
                var enrichedCandidates: [OverlayWindowCandidate] = []
                for scWin in shareable.windows where desiredIDSet.contains(scWin.windowID) {
                    scByID[scWin.windowID] = scWin
                    let app = scWin.owningApplication
                    enrichedCandidates.append(
                        OverlayWindowCandidate(
                            windowID: scWin.windowID,
                            ownerPID: app?.processID ?? 0,
                            ownerName: app?.applicationName ?? "",
                            bundleIdentifier: app?.bundleIdentifier,
                            title: scWin.title,
                            windowLayer: scWin.windowLayer,
                            alpha: 1.0,
                            frame: scWin.frame
                        )
                    )
                }

                let refined = OverlayWindowClassifier.selectOverlayWindows(
                    enrichedCandidates,
                    displayBounds: displayBounds,
                    selfPID: self.selfPID,
                    cursorLockedWindowIDs: cursorLockedIDs,
                    strictOpenAIOnly: self.strictOpenAIOnly
                )
                let targetSCWindows = refined.compactMap { scByID[$0.windowID] }

                if targetSCWindows.isEmpty {
                    await self.applyBoundsFallbackOrStop(
                        desiredCGWindows: desiredCGWindows,
                        displayBounds: displayBounds
                    )
                    return
                }

                let filter = SCContentFilter(display: display, including: targetSCWindows)
                let newIDs = refined.map(\.windowID)

                let existingStream: SCStream? = await withCheckedContinuation { cont in
                    self.detectorQueue.async {
                        cont.resume(returning: self.isStopped ? nil : self.overlayStream)
                    }
                }

                if let stream = existingStream {
                    try await stream.updateContentFilter(filter)
                    self.detectorQueue.async {
                        self.capturedWindowIDs = newIDs
                        self.usingBoundsFallbackRects = []
                        self.isSyncingStream = false
                    }
                } else {
                    let config = self.makeOverlayStreamConfig()
                    let newStream = SCStream(filter: filter, configuration: config, delegate: self)
                    try newStream.addStreamOutput(self, type: .screen, sampleHandlerQueue: self.detectorQueue)
                    try await newStream.startCapture()

                    self.detectorQueue.async {
                        if self.isStopped {
                            Task { try? await newStream.stopCapture() }
                        } else {
                            self.overlayStream = newStream
                            self.capturedWindowIDs = newIDs
                            self.usingBoundsFallbackRects = []
                        }
                        self.isSyncingStream = false
                    }
                }
            } catch {
                if self.debugLogging {
                    print("[Annotation] ScreenCaptureKit オーバーレイ分離エラー (\(error.localizedDescription)) → ウィンドウ境界フォールバックへ切替")
                }
                await self.applyBoundsFallbackOrStop(
                    desiredCGWindows: desiredCGWindows,
                    displayBounds: displayBounds
                )
            }
        }
    }

    private func applyBoundsFallbackOrStop(
        desiredCGWindows: [OverlayWindowCandidate],
        displayBounds: CGRect
    ) async {
        // Only fall back to CGWindow bounds for confirmed OpenAI/ChatGPT/Skydive windows whose bounds are tight
        let openAIOnly = desiredCGWindows.filter {
            OverlayWindowClassifier.isSkydiveFamily(
                ownerName: $0.ownerName,
                bundleIdentifier: $0.bundleIdentifier,
                title: $0.title
            )
        }
        let tightRects = OverlayWindowClassifier.tightNormalizedBounds(
            from: openAIOnly,
            displayBounds: displayBounds
        )

        let streamToStop: SCStream? = await withCheckedContinuation { cont in
            detectorQueue.async {
                let s = self.overlayStream
                self.overlayStream = nil
                self.capturedWindowIDs = desiredCGWindows.map(\.windowID)
                self.lastSampledCells = nil
                self.usingBoundsFallbackRects = tightRects
                self.isSyncingStream = false
                cont.resume(returning: s)
            }
        }
        if let stream = streamToStop {
            try? await stream.stopCapture()
        }
    }

    private func teardownOverlayStreamAsync() {
        isSyncingStream = true
        let streamToStop = overlayStream
        overlayStream = nil
        capturedWindowIDs = []
        Task { [weak self] in
            if let stream = streamToStop {
                try? await stream.stopCapture()
            }
            self?.detectorQueue.async {
                self?.isSyncingStream = false
            }
        }
    }

    private static let clearBackgroundColor = CGColor(red: 0, green: 0, blue: 0, alpha: 0)

    private func makeOverlayStreamConfig() -> SCStreamConfiguration {
        let config = SCStreamConfiguration()
        config.width = overlayWidth
        config.height = overlayHeight
        config.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(overlayFps))
        config.queueDepth = 2
        config.showsCursor = false
        config.capturesAudio = false
        config.pixelFormat = kCVPixelFormatType_32BGRA
        config.backgroundColor = Self.clearBackgroundColor
        config.shouldBeOpaque = false
        return config
    }

    // MARK: - SCStreamDelegate & SCStreamOutput

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        detectorQueue.async {
            if self.debugLogging {
                print("[Annotation] オーバーレイストリーム停止: \(error.localizedDescription)")
            }
            if self.overlayStream === stream {
                self.overlayStream = nil
                self.capturedWindowIDs = []
                self.lastSampledCells = nil
            }
        }
    }

    func stream(
        _ stream: SCStream,
        didOutputSampleBuffer sampleBuffer: CMSampleBuffer,
        of type: SCStreamOutputType
    ) {
        guard !isStopped, type == .screen, CMSampleBufferIsValid(sampleBuffer) else { return }
        guard let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              let attachment = attachments.first,
              let rawStatus = attachment[.status] as? Int,
              let status = SCFrameStatus(rawValue: rawStatus) else {
            return
        }

        let now = ProcessInfo.processInfo.systemUptime
        lastStreamSampleAt = now

        let displayBounds = activeDisplay.map { CGDisplayBounds($0.displayID) } ?? .zero
        let (normCursorX, normCursorY) = normalizedCursor(
            point: CGEvent(source: nil)?.location,
            displayBounds: displayBounds
        )

        switch status {
        case .complete:
            guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer),
                  !CVPixelBufferIsPlanar(pixelBuffer) else {
                return
            }
            CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly)
            let width = CVPixelBufferGetWidth(pixelBuffer)
            let height = CVPixelBufferGetHeight(pixelBuffer)
            let bpr = CVPixelBufferGetBytesPerRow(pixelBuffer)
            let cells: [OverlayCellSample]? = CVPixelBufferGetBaseAddress(pixelBuffer).map { base in
                AnnotationGridAnalyzer.downsampleBGRA(
                    baseAddress: base,
                    width: width,
                    height: height,
                    bytesPerRow: bpr,
                    cols: analyzer.config.cols,
                    rows: analyzer.config.rows
                )
            }
            CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly)

            guard let sampled = cells else { return }
            lastSampledCells = sampled
            let target = analyzer.processFrame(
                cells: sampled,
                cursorX: normCursorX,
                cursorY: normCursorY,
                timestamp: now,
                source: "overlay_pixels"
            )
            emitIfNeeded(target: target, at: now)

        case .idle:
            // ScreenCaptureKit emits `.idle` (no pixelBuffer) while a static annotation remains unchanged on screen.
            guard let cached = lastSampledCells else { return }
            let target = analyzer.processFrame(
                cells: cached,
                cursorX: normCursorX,
                cursorY: normCursorY,
                timestamp: now,
                source: "overlay_pixels"
            )
            emitIfNeeded(target: target, at: now)

        case .blank:
            lastSampledCells = nil
            let target = analyzer.processEmptyOverlay(at: now)
            emitIfNeeded(target: target, at: now)

        default:
            break
        }
    }

    // MARK: - Helpers

    private func normalizedCursor(point: CGPoint?, displayBounds: CGRect) -> (Double, Double) {
        guard let pt = point, displayBounds.width > 1, displayBounds.height > 1 else {
            return (0.5, 0.5)
        }
        let rx = min(max((pt.x - displayBounds.minX) / displayBounds.width, 0.0), 1.0)
        let ry = min(max((pt.y - displayBounds.minY) / displayBounds.height, 0.0), 1.0)
        return (rx, ry)
    }

    private func emitIfNeeded(target: AnnotationTarget, at timestamp: TimeInterval) {
        guard let payload = wireEmitter.nextPayloadIfNeeded(for: target, at: timestamp) else {
            return
        }
        if debugLogging {
            if target.active {
                print(String(
                    format: "[Annotation] active (%.3f, %.3f) size=(%.3f, %.3f) [%@]",
                    target.centerX,
                    target.centerY,
                    target.width,
                    target.height,
                    target.source
                ))
            } else {
                print("[Annotation] cleared")
            }
        }
        onAnnotationPayload?(payload, target)
    }

    private func logOverlayChangesIfNeeded(_ selected: [OverlayWindowCandidate]) {
        let currentIDs = Set(selected.map(\.windowID))
        let added = selected.filter { !loggedWindowIDs.contains($0.windowID) }
        loggedWindowIDs = currentIDs
        guard debugLogging, !added.isEmpty else { return }

        for win in added {
            print("[Annotation] 監視対象オーバーレイ検出: id=\(win.windowID) owner='\(win.ownerName)' title='\(win.title ?? "")' layer=\(win.windowLayer) bounds=\(Int(win.frame.origin.x)),\(Int(win.frame.origin.y)) \(Int(win.frame.width))x\(Int(win.frame.height))")
        }
    }
}
