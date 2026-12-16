import Foundation
import ScreenCaptureKit
import CoreMedia
import CoreVideo
import CoreImage
import CoreGraphics
import ImageIO

struct StreamPreset: Equatable {
    let name: String
    let maxWidth: Int
    let fps: Int
    let jpegQuality: CGFloat

    static let lan = StreamPreset(name: "lan", maxWidth: 1280, fps: 22, jpegQuality: 0.66)
    static let mobile = StreamPreset(name: "mobile", maxWidth: 960, fps: 12, jpegQuality: 0.50)

    static func from(mode: String) -> StreamPreset {
        mode.lowercased() == "mobile" ? .mobile : .lan
    }
}

/// Captures both the live MacBook display (GPU-scaled JPEG + cursor coordinates)
/// and internal macOS system audio (24 kHz mono Int16 PCM, excluding own process)
/// via ScreenCaptureKit so Skydive's voice never loops back into BlackHole 2ch.
///
/// Automatically recovers and restarts capture when macOS stops SCStream due to
/// display sleep/wake, lock screen transitions, or resolution changes.
final class ScreenAndAudioCapturer: NSObject, SCStreamOutput, SCStreamDelegate {
    var onVideoFrame: ((_ jpegData: Data, _ cursorX: UInt16, _ cursorY: UInt16) -> Void)?
    var onAudioChunk: ((_ pcm24kMonoInt16LE: Data) -> Void)?
    var onDisplayRecovered: ((SCDisplay) -> Void)?

    private var stream: SCStream?
    private(set) var activeDisplay: SCDisplay?
    private var currentPreset: StreamPreset = .lan
    private var requestedDisplayIndex: Int = 0
    private var isManuallyStopped: Bool = false
    private var recoveryTask: Task<Void, Never>?

    private let videoQueue = DispatchQueue(label: "jp.solutus.skydive.video", qos: .userInteractive)
    private let audioQueue = DispatchQueue(label: "jp.solutus.skydive.audio", qos: .userInteractive)
    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let colorSpace = CGColorSpaceCreateDeviceRGB()

    private let frameLock = NSLock()
    private var isEncodingFrame = false

    @discardableResult
    func start(displayIndex: Int = 0, preset: StreamPreset = .lan) async throws -> SCDisplay {
        isManuallyStopped = false
        recoveryTask?.cancel()
        recoveryTask = nil
        requestedDisplayIndex = displayIndex
        currentPreset = preset

        return try await startCaptureInternal(displayIndex: displayIndex, preset: preset)
    }

    private func startCaptureInternal(displayIndex: Int, preset: StreamPreset) async throws -> SCDisplay {
        if let existing = stream {
            try? await existing.stopCapture()
            stream = nil
        }

        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        guard !content.displays.isEmpty else {
            throw NSError(domain: "ScreenAndAudioCapturer", code: -1, userInfo: [
                NSLocalizedDescriptionKey: "キャプチャ可能なディスプレイが見つかりません。「画面収録とシステムオーディオ録音」の権限を確認してください。"
            ])
        }

        let safeIndex = min(max(displayIndex, 0), content.displays.count - 1)
        let display = content.displays[safeIndex]
        self.activeDisplay = display

        let filter = SCContentFilter(display: display, excludingWindows: [])
        let config = makeStreamConfiguration(for: display, preset: preset)

        let scStream = SCStream(filter: filter, configuration: config, delegate: self)
        try scStream.addStreamOutput(self, type: .screen, sampleHandlerQueue: videoQueue)
        try scStream.addStreamOutput(self, type: .audio, sampleHandlerQueue: audioQueue)
        try await scStream.startCapture()
        self.stream = scStream

        print("[Capture] ディスプレイ #\(safeIndex) (\(display.width)x\(display.height)) → 配信解像度 \(config.width)x\(config.height) @ \(preset.fps)fps (\(preset.name))")
        return display
    }

    func updatePreset(_ preset: StreamPreset) {
        guard preset != currentPreset else { return }
        currentPreset = preset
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
        // Align width/height to even numbers for hardware scaler
        let evenW = (targetW / 2) * 2
        let evenH = max((Int(Double(evenW) * aspect) / 2) * 2, 2)

        config.width = evenW
        config.height = evenH
        config.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(preset.fps))
        config.queueDepth = 3
        config.showsCursor = true
        config.pixelFormat = kCVPixelFormatType_32BGRA

        // System audio capture excluding this relay daemon process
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
        scheduleStreamRecovery()
    }

    private func scheduleStreamRecovery() {
        guard !isManuallyStopped else { return }
        recoveryTask?.cancel()
        let targetIndex = requestedDisplayIndex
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
                        displayIndex: targetIndex,
                        preset: self.currentPreset.name.isEmpty ? targetPreset : self.currentPreset
                    )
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
        @unknown default:
            break
        }
    }

    private func handleScreenSample(_ sampleBuffer: CMSampleBuffer) {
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
        frameLock.unlock()
        defer {
            frameLock.lock()
            isEncodingFrame = false
            frameLock.unlock()
        }

        let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
        let qualityKey = CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String)
        guard let jpegData = ciContext.jpegRepresentation(
            of: ciImage,
            colorSpace: colorSpace,
            options: [qualityKey: currentPreset.jpegQuality]
        ) else {
            return
        }

        let (normX, normY) = normalizedCursorCoordinates()
        onVideoFrame?(jpegData, normX, normY)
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
