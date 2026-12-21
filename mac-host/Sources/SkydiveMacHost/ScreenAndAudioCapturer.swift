import Foundation
import AppKit
@preconcurrency import ScreenCaptureKit
import CoreMedia
import CoreVideo
import CoreImage
import CoreGraphics
import ImageIO
import SkydiveAnnotationCore

struct StreamPreset: Equatable {
    let name: String
    let maxWidth: Int
    let fps: Int
    let jpegQuality: CGFloat
    let h264BitrateBps: Int
    let isAdaptive: Bool

    /// High-DPI sharp detail preset automatically engaged while the Android user zooms into the display.
    static let detail = StreamPreset(
        name: "detail",
        maxWidth: 1920,
        fps: 18,
        jpegQuality: 0.80,
        h264BitrateBps: 3_600_000,
        isAdaptive: false
    )
    static let lan = StreamPreset(
        name: "lan",
        maxWidth: 1280,
        fps: 22,
        jpegQuality: 0.66,
        h264BitrateBps: 2_200_000,
        isAdaptive: false
    )
    static let mobile = StreamPreset(
        name: "mobile",
        maxWidth: 960,
        fps: 12,
        jpegQuality: 0.50,
        h264BitrateBps: 1_000_000,
        isAdaptive: false
    )
    static let auto = StreamPreset.fromTier(.lan, modeName: "auto", isAdaptive: true)

    static func fromTier(_ tier: AdaptiveQualityTier, modeName: String = "auto", isAdaptive: Bool = true) -> StreamPreset {
        StreamPreset(
            name: modeName,
            maxWidth: tier.maxWidth,
            fps: tier.fps,
            jpegQuality: CGFloat(tier.jpegQuality),
            h264BitrateBps: tier.h264BitrateBps,
            isAdaptive: isAdaptive
        )
    }

    static func from(mode: String) -> StreamPreset {
        switch mode.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "detail":
            return .detail
        case "mobile":
            return .mobile
        case "auto":
            return .auto
        default:
            return .lan
        }
    }
}

/// Captures both the live MacBook display (GPU-scaled JPEG / Hardware H.264 + cursor coordinates)
/// and internal macOS system audio (24 kHz mono Int16 PCM, excluding own process) via ScreenCaptureKit.
///
/// Includes:
/// - `FrameChangeDetector`: skips redundant encoding on static screens and sends 5-byte cursor-only updates (`0x05`)
/// - `AdaptiveStreamController`: dynamically scales resolution, FPS, and bitrate from RTT & backpressure telemetry
/// - `H264HardwareEncoder`: low-latency `VideoToolbox` Annex-B hardware video streaming (`0x06`)
/// - `zoomDetailBoost`: temporarily boosts capture sharpness to 1920px while Android viewport is zoomed in
/// - Automatic `SCStream` recovery across display sleep/wake and resolution changes
final class ScreenAndAudioCapturer: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    var onVideoFrame: ((_ jpegData: Data, _ cursorX: UInt16, _ cursorY: UInt16) -> Void)?
    var onCursorOnlyFrame: ((_ cursorX: UInt16, _ cursorY: UInt16) -> Void)?
    var onH264Frame: ((_ annexBData: Data, _ isKeyframe: Bool, _ cursorX: UInt16, _ cursorY: UInt16) -> Void)?
    var onAudioChunk: ((_ pcm24kMonoInt16LE: Data) -> Void)?
    var onDisplayRecovered: ((SCDisplay) -> Void)?
    var onDisplayCatalogChanged: ((DisplayCatalogSnapshot) -> Void)?

    /// Queries active client codec demands so we avoid running JPEG or H.264 encoders when no client needs them.
    var activeCodecNeeds: () -> (hasClients: Bool, needsJpeg: Bool, needsH264: Bool) = { (true, true, false) }

    private var stream: SCStream?
    private(set) var activeDisplay: SCDisplay?
    private(set) var latestCatalogSnapshot: DisplayCatalogSnapshot?
    private var basePreset: StreamPreset = .auto
    private var currentPreset: StreamPreset = .auto
    private var isZoomDetailBoosted: Bool = false
    private var selectionRequest: DisplaySelectionRequest = .automatic
    private var catalogRevision: UInt64 = 0
    private var isManuallyStopped: Bool = false
    private var recoveryTask: Task<Void, Never>?
    private var screenParamsObserver: NSObjectProtocol?
    private var topologyDebounceTask: Task<Void, Never>?

    private let videoQueue = DispatchQueue(label: "jp.solutus.skydive.video", qos: .userInteractive)
    private let audioQueue = DispatchQueue(label: "jp.solutus.skydive.audio", qos: .userInteractive)
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let colorSpace = CGColorSpaceCreateDeviceRGB()

    private let frameChangeDetector = FrameChangeDetector()
    private let adaptiveController = AdaptiveStreamController()
    private let h264Encoder = H264HardwareEncoder()

    private let frameLock = NSLock()
    private var isEncodingFrame = false
    private var forceNextFullFrame = true

    override init() {
        super.init()
        h264Encoder.onEncodedFrame = { [weak self] annexB, isKeyframe, cx, cy in
            self?.onH264Frame?(annexB, isKeyframe, cx, cy)
        }
        adaptiveController.onTierChanged = { [weak self] newTier in
            guard let self = self, self.basePreset.isAdaptive, !self.isZoomDetailBoosted else { return }
            let updatedPreset = StreamPreset.fromTier(newTier, modeName: "auto", isAdaptive: true)
            print("[Adaptive] 回線状況に応じて配信品質を自動調整: \(newTier.name) (\(newTier.maxWidth)px @ \(newTier.fps)fps)")
            self.applyStreamPresetInternal(updatedPreset)
        }
    }

    /// Builds wire-safe display descriptors by combining ScreenCaptureKit displays with NSScreen/CoreGraphics metadata.
    static func buildDisplayDescriptors(from scDisplays: [SCDisplay]) -> [DisplayDescriptor] {
        let mainDisplayId = CGMainDisplayID()
        let screenNamesById: [CGDirectDisplayID: String] = {
            let key = NSDeviceDescriptionKey("NSScreenNumber")
            var map: [CGDirectDisplayID: String] = [:]
            for screen in NSScreen.screens {
                if let num = screen.deviceDescription[key] as? NSNumber {
                    map[CGDirectDisplayID(num.uint32Value)] = screen.localizedName
                }
            }
            return map
        }()

        let descriptors = scDisplays.enumerated().map { idx, scDisplay -> DisplayDescriptor in
            let id = scDisplay.displayID
            let isMain = (id == mainDisplayId)
            let isBuiltin = (CGDisplayIsBuiltin(id) != 0)
            let vendor = CGDisplayVendorNumber(id)
            let model = CGDisplayModelNumber(id)
            let rawName = screenNamesById[id]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let fallbackName = isBuiltin ? "Built-in Display" : "Display #\(idx)"
            let displayName = rawName.isEmpty ? fallbackName : rawName
            let (kind, isVirtual) = DisplaySelectionPolicy.classifyKind(
                name: displayName,
                isBuiltin: isBuiltin,
                vendorNumber: vendor == 0 ? nil : vendor,
                modelNumber: model == 0 ? nil : model
            )
            return DisplayDescriptor(
                id: id,
                index: idx,
                name: displayName,
                width: scDisplay.width,
                height: scDisplay.height,
                isMain: isMain,
                isBuiltin: isBuiltin,
                isVirtual: isVirtual,
                kind: kind
            )
        }
        return DisplaySelectionPolicy.sortForPresentation(descriptors)
    }

    static func listAvailableDisplays() async throws -> [DisplayDescriptor] {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        return buildDisplayDescriptors(from: content.displays)
    }

    @discardableResult
    func start(displayIndex: Int? = nil, preset: StreamPreset = .auto) async throws -> SCDisplay {
        isManuallyStopped = false
        recoveryTask?.cancel()
        recoveryTask = nil
        selectionRequest = displayIndex.map { .byIndex($0) } ?? .automatic
        basePreset = preset
        currentPreset = resolveEffectivePreset(base: preset, zoomBoost: isZoomDetailBoosted)
        adaptiveController.reset()
        frameChangeDetector.reset()
        h264Encoder.updateBitrate(currentPreset.h264BitrateBps)
        requestKeyframe()
        installScreenParametersObserverIfNeeded()

        return try await startCaptureInternal(
            request: selectionRequest,
            preset: currentPreset,
            catalogReason: "initial"
        )
    }

    /// Switches capture to a specific display (by CGDirectDisplayID or fallback raw index) at runtime.
    @discardableResult
    func selectDisplay(displayId: UInt32?, index: Int? = nil) async throws -> SCDisplay {
        let newRequest: DisplaySelectionRequest
        if let displayId = displayId, displayId != 0 {
            newRequest = .byDisplayId(displayId)
        } else if let index = index {
            newRequest = .byIndex(index)
        } else {
            newRequest = .automatic
        }

        selectionRequest = newRequest
        recoveryTask?.cancel()
        recoveryTask = nil
        frameChangeDetector.reset()
        h264Encoder.invalidate()
        h264Encoder.updateBitrate(currentPreset.h264BitrateBps)
        requestKeyframe()

        let display = try await startCaptureInternal(
            request: newRequest,
            preset: currentPreset,
            catalogReason: "user_select"
        )
        onDisplayRecovered?(display)
        return display
    }

    /// Refreshes the display catalog without interrupting capture unless the active display vanished.
    @discardableResult
    func refreshDisplayCatalog(reason: String = "refresh") async throws -> DisplayCatalogSnapshot {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        let descriptors = Self.buildDisplayDescriptors(from: content.displays)
        let currentActiveId = activeDisplay?.displayID

        if !descriptors.isEmpty,
           let currentId = currentActiveId,
           !descriptors.contains(where: { $0.id == currentId }) {
            print("[Capture] キャプチャ中のディスプレイ (ID=\(currentId)) が消失したため、利用可能な画面へ自動フォールバックします。")
            let recovered = try await startCaptureInternal(
                request: selectionRequest,
                preset: currentPreset,
                catalogReason: "topology_change"
            )
            onDisplayRecovered?(recovered)
            if let snapshot = latestCatalogSnapshot {
                return snapshot
            }
        }

        return publishCatalogSnapshot(
            displays: descriptors,
            activeDisplayId: activeDisplay?.displayID,
            reason: reason
        )
    }

    private func installScreenParametersObserverIfNeeded() {
        guard screenParamsObserver == nil else { return }
        screenParamsObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            guard let self = self, !self.isManuallyStopped else { return }
            self.topologyDebounceTask?.cancel()
            self.topologyDebounceTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 350_000_000)
                guard let self = self, !Task.isCancelled, !self.isManuallyStopped else { return }
                _ = try? await self.refreshDisplayCatalog(reason: "topology_change")
            }
        }
    }

    @discardableResult
    private func publishCatalogSnapshot(
        displays: [DisplayDescriptor],
        activeDisplayId: UInt32?,
        reason: String
    ) -> DisplayCatalogSnapshot {
        catalogRevision &+= 1
        let snapshot = DisplayCatalogSnapshot(
            displays: displays,
            activeDisplayId: activeDisplayId,
            revision: catalogRevision,
            reason: reason
        )
        latestCatalogSnapshot = snapshot
        onDisplayCatalogChanged?(snapshot)
        return snapshot
    }

    private func startCaptureInternal(
        request: DisplaySelectionRequest,
        preset: StreamPreset,
        catalogReason: String
    ) async throws -> SCDisplay {
        if let existing = stream {
            try? await existing.stopCapture()
            stream = nil
        }

        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        guard !content.displays.isEmpty else {
            _ = publishCatalogSnapshot(displays: [], activeDisplayId: nil, reason: catalogReason)
            throw NSError(domain: "ScreenAndAudioCapturer", code: -1, userInfo: [
                NSLocalizedDescriptionKey: "キャプチャ可能なディスプレイが見つかりません。「画面収録とシステムオーディオ録音」の権限を確認してください。"
            ])
        }

        let descriptors = Self.buildDisplayDescriptors(from: content.displays)
        let resolvedDescriptor = DisplaySelectionPolicy.resolveTarget(
            displays: descriptors,
            request: request,
            previousActiveId: activeDisplay?.displayID
        )
        let display = resolvedDescriptor.flatMap { target in
            content.displays.first(where: { $0.displayID == target.id })
        } ?? content.displays[0]

        self.activeDisplay = display

        let filter = SCContentFilter(display: display, excludingWindows: [])
        let config = makeStreamConfiguration(for: display, preset: preset)

        let scStream = SCStream(filter: filter, configuration: config, delegate: self)
        try scStream.addStreamOutput(self, type: .screen, sampleHandlerQueue: videoQueue)
        try scStream.addStreamOutput(self, type: .audio, sampleHandlerQueue: audioQueue)
        try await scStream.startCapture()
        self.stream = scStream

        let matched = descriptors.first(where: { $0.id == display.displayID })
        let label = matched.map { "\($0.name) [\($0.kind.rawValue), id=\($0.id), idx=\($0.index)]" } ?? "id=\(display.displayID)"
        print("[Capture] ディスプレイ \(label) (\(display.width)x\(display.height)) → 配信解像度 \(config.width)x\(config.height) @ \(preset.fps)fps (\(preset.name))")

        _ = publishCatalogSnapshot(
            displays: descriptors,
            activeDisplayId: display.displayID,
            reason: catalogReason
        )
        return display
    }

    func requestKeyframe() {
        frameLock.lock()
        forceNextFullFrame = true
        frameLock.unlock()
        h264Encoder.requestKeyframe()
    }

    func recordClientRtt(ms: Int) {
        guard ms > 0 else { return }
        videoQueue.async { [weak self] in
            guard let self = self, self.basePreset.isAdaptive else { return }
            let now = ProcessInfo.processInfo.systemUptime
            self.adaptiveController.recordRtt(ms: ms, at: now)
        }
    }

    func recordBackpressureDrop() {
        videoQueue.async { [weak self] in
            guard let self = self, self.basePreset.isAdaptive else { return }
            let now = ProcessInfo.processInfo.systemUptime
            self.adaptiveController.recordBackpressureDrop(at: now)
        }
    }

    func updatePreset(_ preset: StreamPreset) {
        basePreset = preset
        let effective = resolveEffectivePreset(base: preset, zoomBoost: isZoomDetailBoosted)
        guard effective != currentPreset else { return }
        applyStreamPresetInternal(effective)
    }

    /// Engages or releases temporary 1920px high-detail capture when Android user zooms into the display.
    func setZoomDetailBoost(_ boosted: Bool) {
        guard isZoomDetailBoosted != boosted else { return }
        isZoomDetailBoosted = boosted
        let effective = resolveEffectivePreset(base: basePreset, zoomBoost: boosted)
        guard effective != currentPreset else {
            requestKeyframe()
            return
        }
        applyStreamPresetInternal(effective)
    }

    private func resolveEffectivePreset(base: StreamPreset, zoomBoost: Bool) -> StreamPreset {
        if zoomBoost && base.name != "mobile" {
            return .detail
        }
        if base.isAdaptive {
            return StreamPreset.fromTier(adaptiveController.currentTier, modeName: "auto", isAdaptive: true)
        }
        return base
    }

    private func applyStreamPresetInternal(_ preset: StreamPreset) {
        currentPreset = preset
        h264Encoder.updateBitrate(preset.h264BitrateBps)
        requestKeyframe()
        guard let stream = stream, let display = activeDisplay else { return }
        let config = makeStreamConfiguration(for: display, preset: preset)
        Task {
            do {
                try await stream.updateConfiguration(config)
                print("[Capture] プリセット切替完了: \(preset.name) (\(config.width)x\(config.height) @ \(preset.fps)fps)")
            } catch {
                print("[Capture] プリセット更新失敗 (\(error.localizedDescription))。ストリーム再起動を試みます...")
                scheduleStreamRecovery()
            }
        }
    }

    func stop() async {
        isManuallyStopped = true
        recoveryTask?.cancel()
        recoveryTask = nil
        topologyDebounceTask?.cancel()
        topologyDebounceTask = nil
        if let observer = screenParamsObserver {
            NotificationCenter.default.removeObserver(observer)
            screenParamsObserver = nil
        }
        h264Encoder.invalidate()
        if let stream = stream {
            try? await stream.stopCapture()
            self.stream = nil
        }
    }

    private func makeStreamConfiguration(for display: SCDisplay, preset: StreamPreset) -> SCStreamConfiguration {
        let config = SCStreamConfiguration()
        let srcW = max(display.width, 1)
        let srcH = max(display.height, 1)
        let targetW = min(preset.maxWidth, srcW)
        let aspect = Double(srcH) / Double(srcW)
        let evenW = (targetW / 2) * 2
        let evenH = max((Int(Double(evenW) * aspect) / 2) * 2, 2)

        config.width = evenW
        config.height = evenH
        config.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(preset.fps))
        config.queueDepth = 3
        config.showsCursor = true
        config.pixelFormat = kCVPixelFormatType_32BGRA

        config.capturesAudio = true
        config.excludesCurrentProcessAudio = true
        config.sampleRate = 24000
        config.channelCount = 1
        return config
    }

    // MARK: - SCStreamDelegate & Auto-Recovery

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        print("[Capture] ストリーム停止検知: \(error.localizedDescription)")
        guard !isManuallyStopped else { return }
        self.stream = nil
        h264Encoder.invalidate()
        scheduleStreamRecovery()
    }

    private func scheduleStreamRecovery() {
        guard !isManuallyStopped else { return }
        recoveryTask?.cancel()
        let targetPreset = currentPreset

        recoveryTask = Task { [weak self] in
            var attempt = 0
            while !Task.isCancelled {
                guard let self = self, !self.isManuallyStopped else { return }
                let delaySeconds = min(pow(1.8, Double(attempt)), 10.0)
                let delayNs = UInt64(delaySeconds * 1_000_000_000)
                try? await Task.sleep(nanoseconds: delayNs)
                guard !Task.isCancelled, !self.isManuallyStopped else { return }

                attempt += 1
                do {
                    print("[Capture] ストリーム自動復旧を試行中 (#\(attempt))...")
                    let recoveredDisplay = try await self.startCaptureInternal(
                        request: self.selectionRequest,
                        preset: self.currentPreset.name.isEmpty ? targetPreset : self.currentPreset,
                        catalogReason: "recovery"
                    )
                    self.requestKeyframe()
                    print("[Capture] ストリーム自動復旧に成功しました。")
                    self.onDisplayRecovered?(recoveredDisplay)
                    return
                } catch {
                    print("[Capture] 自動復旧失敗 (#\(attempt)): \(error.localizedDescription)")
                }
            }
        }
    }

    // MARK: - SCStreamOutput

    func stream(
        _ stream: SCStream,
        didOutputSampleBuffer sampleBuffer: CMSampleBuffer,
        of type: SCStreamOutputType
    ) {
        guard CMSampleBufferIsValid(sampleBuffer) else { return }

        switch type {
        case .screen:
            handleScreenSample(sampleBuffer)
        case .audio:
            handleAudioSample(sampleBuffer)
        default:
            break
        }
    }

    private func handleScreenSample(_ sampleBuffer: CMSampleBuffer) {
        let demands = activeCodecNeeds()
        guard demands.hasClients else { return }

        guard let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              let attachment = attachments.first,
              let rawStatus = attachment[.status] as? Int,
              let status = SCFrameStatus(rawValue: rawStatus),
              status == .complete,
              let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else {
            return
        }

        frameLock.lock()
        if isEncodingFrame {
            frameLock.unlock()
            return
        }
        isEncodingFrame = true
        let forceKeyframe = forceNextFullFrame
        forceNextFullFrame = false
        frameLock.unlock()
        defer {
            frameLock.lock()
            isEncodingFrame = false
            frameLock.unlock()
        }

        let (normX, normY) = normalizedCursorCoordinates()
        let now = ProcessInfo.processInfo.systemUptime

        // Fast 32x20 luma grid evaluation BEFORE running expensive JPEG or H.264 encode
        var decision: FrameDecision = .encodeFullFrame
        if CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly) == kCVReturnSuccess {
            if let baseAddr = CVPixelBufferGetBaseAddress(pixelBuffer) {
                let width = CVPixelBufferGetWidth(pixelBuffer)
                let height = CVPixelBufferGetHeight(pixelBuffer)
                let bpr = CVPixelBufferGetBytesPerRow(pixelBuffer)
                let lumaGrid = FrameChangeDetector.extractLumaGrid(
                    bgraBaseAddress: baseAddr,
                    width: width,
                    height: height,
                    bytesPerRow: bpr
                )
                decision = frameChangeDetector.evaluate(
                    lumaGrid: lumaGrid,
                    cursorX: normX,
                    cursorY: normY,
                    timestamp: now,
                    forceKeyframe: forceKeyframe
                )
            }
            CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly)
        }

        switch decision {
        case .skipCompletely:
            return

        case .sendCursorOnly:
            onCursorOnlyFrame?(normX, normY)
            return

        case .encodeFullFrame:
            break
        }

        if demands.needsH264 {
            let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
            let dur = CMSampleBufferGetDuration(sampleBuffer)
            h264Encoder.encode(
                pixelBuffer: pixelBuffer,
                presentationTimeStamp: pts.isValid ? pts : nil,
                duration: dur,
                cursorX: normX,
                cursorY: normY
            )
        }

        if demands.needsJpeg {
            let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
            let qualityKey = CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String)
            if let jpegData = ciContext.jpegRepresentation(
                of: ciImage,
                colorSpace: colorSpace,
                options: [qualityKey: currentPreset.jpegQuality]
            ) {
                onVideoFrame?(jpegData, normX, normY)
            }
        }
    }

    private func normalizedCursorCoordinates() -> (UInt16, UInt16) {
        guard let display = activeDisplay,
              let mouseLoc = CGEvent(source: nil)?.location else {
            return (32768, 32768)
        }
        let bounds = CGDisplayBounds(display.displayID)
        guard bounds.width > 1, bounds.height > 1 else {
            return (32768, 32768)
        }
        let relX = min(max((mouseLoc.x - bounds.origin.x) / bounds.width, 0.0), 1.0)
        let relY = min(max((mouseLoc.y - bounds.origin.y) / bounds.height, 0.0), 1.0)
        return (UInt16(relX * 65535.0), UInt16(relY * 65535.0))
    }

    private func handleAudioSample(_ sampleBuffer: CMSampleBuffer) {
        guard activeCodecNeeds().hasClients else { return }
        guard let formatDesc = CMSampleBufferGetFormatDescription(sampleBuffer),
              let asbdPtr = CMAudioFormatDescriptionGetStreamBasicDescription(formatDesc),
              let blockBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) else {
            return
        }

        let asbd = asbdPtr.pointee
        let totalLength = CMBlockBufferGetDataLength(blockBuffer)
        guard totalLength > 0 else { return }

        var rawBytes = Data(count: totalLength)
        let copyStatus = rawBytes.withUnsafeMutableBytes { dest -> OSStatus in
            guard let base = dest.baseAddress else { return -1 }
            return CMBlockBufferCopyDataBytes(blockBuffer, atOffset: 0, dataLength: totalLength, destination: base)
        }
        guard copyStatus == kCMBlockBufferNoErr else { return }

        let isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0
        let isNonInterleaved = (asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0
        let channels = max(Int(asbd.mChannelsPerFrame), 1)
        let numFrames = CMSampleBufferGetNumSamples(sampleBuffer)
        guard numFrames > 0 else { return }

        var outPCM = Data(capacity: numFrames * 2)

        if isFloat {
            rawBytes.withUnsafeBytes { buf in
                guard let floats = buf.baseAddress?.assumingMemoryBound(to: Float.self) else { return }
                let floatCount = totalLength / MemoryLayout<Float>.size
                for frame in 0..<numFrames {
                    let sample: Float
                    if isNonInterleaved || channels == 1 {
                        sample = frame < floatCount ? floats[frame] : 0.0
                    } else {
                        let idx = frame * channels
                        sample = idx < floatCount ? floats[idx] : 0.0
                    }
                    let clamped = min(max(sample, -1.0), 1.0)
                    var int16Val = Int16(clamped * 32767.0).littleEndian
                    withUnsafeBytes(of: &int16Val) { outPCM.append(contentsOf: $0) }
                }
            }
        } else if asbd.mBitsPerChannel == 16 {
            if channels == 1 {
                outPCM = rawBytes
            } else {
                rawBytes.withUnsafeBytes { buf in
                    guard let shorts = buf.baseAddress?.assumingMemoryBound(to: Int16.self) else { return }
                    for frame in 0..<numFrames {
                        let idx = isNonInterleaved ? frame : frame * channels
                        var val = shorts[idx]
                        withUnsafeBytes(of: &val) { outPCM.append(contentsOf: $0) }
                    }
                }
            }
        }

        if !outPCM.isEmpty {
            onAudioChunk?(outPCM)
        }
    }
}
