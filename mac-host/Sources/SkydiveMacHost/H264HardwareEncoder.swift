import Foundation
import VideoToolbox
import CoreMedia
import CoreVideo

/// Real-time macOS 14+ hardware H.264 Annex-B video encoder backed by `VTCompressionSession`.
///
/// Configured for ultra-low-latency interactive remote desktop streaming:
/// - Baseline profile (`kVTProfileLevel_H264_Baseline_AutoLevel`)
/// - Real-time encoding (`kVTCompressionPropertyKey_RealTime = true`)
/// - Zero B-frames / zero frame reordering (`kVTCompressionPropertyKey_AllowFrameReordering = false`)
/// - Converts AVCC output buffers into Annex-B (`0x00 0x00 0x00 0x01` start codes) with SPS + PPS prepended to every IDR keyframe.
public final class H264HardwareEncoder {
    /// Binary wire opcode for H.264 video packets: `[0x06][flags][cursorX_u16_be][cursorY_u16_be][annexB...]`.
    public static let videoPacketType: UInt8 = 0x06

    private static let annexBStartCode: [UInt8] = [0x00, 0x00, 0x00, 0x01]

    /// Callback invoked on VideoToolbox's output queue for each encoded Annex-B access unit.
    public var onEncodedFrame: ((_ annexBData: Data, _ isKeyframe: Bool, _ cursorX: UInt16, _ cursorY: UInt16) -> Void)?

    public private(set) var width: Int = 0
    public private(set) var height: Int = 0
    public private(set) var bitrateBps: Int
    public let maxKeyFrameInterval: Int
    public let expectedFrameRate: Int

    private let lock = NSLock()
    private var session: VTCompressionSession?
    private var forceNextKeyframe: Bool = true
    private var syntheticFrameIndex: Int64 = 0

    public init(
        bitrateBps: Int = 2_000_000,
        maxKeyFrameInterval: Int = 30,
        expectedFrameRate: Int = 24
    ) {
        self.bitrateBps = max(100_000, bitrateBps)
        self.maxKeyFrameInterval = max(1, maxKeyFrameInterval)
        self.expectedFrameRate = max(1, expectedFrameRate)
    }

    deinit {
        invalidate()
    }

    /// Forces the next encoded frame to be emitted as an IDR keyframe with prepended SPS and PPS NAL units.
    public func requestKeyframe() {
        lock.lock()
        forceNextKeyframe = true
        lock.unlock()
    }

    /// Dynamically updates the target average H.264 bitrate in bits per second on the active compression session.
    public func updateBitrate(_ bps: Int) {
        let clampedBps = max(100_000, bps)
        lock.lock()
        bitrateBps = clampedBps
        let activeSession = session
        lock.unlock()

        if let activeSession = activeSession {
            Self.applyBitrateProperties(to: activeSession, bitrateBps: clampedBps)
        }
    }

    /// Convenience entry point encoding a `CMSampleBuffer` directly from `ScreenCaptureKit`.
    public func encode(sampleBuffer: CMSampleBuffer, cursorX: UInt16, cursorY: UInt16) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let dur = CMSampleBufferGetDuration(sampleBuffer)
        encode(
            pixelBuffer: pixelBuffer,
            presentationTimeStamp: pts.isValid ? pts : nil,
            duration: dur,
            cursorX: cursorX,
            cursorY: cursorY
        )
    }

    /// Encodes a `CVPixelBuffer` into an Annex-B H.264 frame, automatically creating or recreating the
    /// underlying `VTCompressionSession` when dimensions initialize or change.
    public func encode(
        pixelBuffer: CVPixelBuffer,
        presentationTimeStamp: CMTime? = nil,
        duration: CMTime = .invalid,
        cursorX: UInt16,
        cursorY: UInt16
    ) {
        let bufWidth = CVPixelBufferGetWidth(pixelBuffer)
        let bufHeight = CVPixelBufferGetHeight(pixelBuffer)
        guard bufWidth > 0, bufHeight > 0 else { return }

        lock.lock()
        if session == nil || bufWidth != width || bufHeight != height {
            invalidateLocked()
            guard createSessionLocked(width: bufWidth, height: bufHeight) else {
                lock.unlock()
                return
            }
        }

        guard let activeSession = session else {
            lock.unlock()
            return
        }

        let shouldForceKeyframe = forceNextKeyframe
        forceNextKeyframe = false
        let frameIndex = syntheticFrameIndex
        syntheticFrameIndex += 1
        lock.unlock()

        let pts: CMTime
        if let providedPts = presentationTimeStamp, providedPts.isValid {
            pts = providedPts
        } else {
            pts = CMTime(value: frameIndex, timescale: CMTimeScale(expectedFrameRate))
        }

        var frameProps: CFDictionary?
        if shouldForceKeyframe {
            let dict: [CFString: Any] = [
                kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue as Any
            ]
            frameProps = dict as CFDictionary
        }

        var infoFlags = VTEncodeInfoFlags()
        let status = VTCompressionSessionEncodeFrame(
            activeSession,
            imageBuffer: pixelBuffer,
            presentationTimeStamp: pts,
            duration: duration,
            frameProperties: frameProps,
            infoFlagsOut: &infoFlags
        ) { [weak self] encodeStatus, flags, sampleBuffer in
            guard let self = self else { return }
            guard encodeStatus == noErr,
                  !flags.contains(.frameDropped),
                  let sampleBuffer = sampleBuffer,
                  CMSampleBufferDataIsReady(sampleBuffer) else {
                if encodeStatus != noErr {
                    self.requestKeyframe()
                }
                return
            }

            if let (annexB, isKeyframe) = Self.convertAvccSampleBufferToAnnexB(sampleBuffer) {
                self.onEncodedFrame?(annexB, isKeyframe, cursorX, cursorY)
            }
        }

        if status != noErr {
            // Recreate session cleanly on next frame if hardware encoder encountered a transient error
            lock.lock()
            invalidateLocked()
            forceNextKeyframe = true
            lock.unlock()
        }
    }

    /// Tears down the active `VTCompressionSession` and releases hardware encoder resources.
    public func invalidate() {
        lock.lock()
        invalidateLocked()
        lock.unlock()
    }

    /// Builds a binary WebSocket wire packet: `[0x06][flags: bit0 = isKeyframe][cursorX_u16_be][cursorY_u16_be][annexBData]`.
    public static func makeWirePacket(
        annexBData: Data,
        isKeyframe: Bool,
        cursorX: UInt16,
        cursorY: UInt16
    ) -> Data {
        var packet = Data(capacity: 6 + annexBData.count)
        packet.append(videoPacketType)
        packet.append(isKeyframe ? 0x01 : 0x00)
        packet.append(UInt8((cursorX >> 8) & 0xFF))
        packet.append(UInt8(cursorX & 0xFF))
        packet.append(UInt8((cursorY >> 8) & 0xFF))
        packet.append(UInt8(cursorY & 0xFF))
        packet.append(annexBData)
        return packet
    }

    // MARK: - Private Session Management

    private func invalidateLocked() {
        if let existing = session {
            VTCompressionSessionInvalidate(existing)
            session = nil
        }
        width = 0
        height = 0
    }

    private func createSessionLocked(width: Int, height: Int) -> Bool {
        var newSession: VTCompressionSession?
        let hwSpec: [CFString: Any] = [
            kVTVideoEncoderSpecification_EnableHardwareAcceleratedVideoEncoder: kCFBooleanTrue as Any
        ]

        var status = VTCompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            width: Int32(width),
            height: Int32(height),
            codecType: kCMVideoCodecType_H264,
            encoderSpecification: hwSpec as CFDictionary,
            imageBufferAttributes: nil,
            compressedDataAllocator: nil,
            outputCallback: nil,
            refcon: nil,
            compressionSessionOut: &newSession
        )

        // Graceful fallback to default encoder specification on headless/virtualized macOS environments
        if status != noErr || newSession == nil {
            newSession = nil
            status = VTCompressionSessionCreate(
                allocator: kCFAllocatorDefault,
                width: Int32(width),
                height: Int32(height),
                codecType: kCMVideoCodecType_H264,
                encoderSpecification: nil,
                imageBufferAttributes: nil,
                compressedDataAllocator: nil,
                outputCallback: nil,
                refcon: nil,
                compressionSessionOut: &newSession
            )
        }

        guard status == noErr, let created = newSession else {
            return false
        }

        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_Baseline_AutoLevel)
        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: NSNumber(value: maxKeyFrameInterval))
        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: NSNumber(value: 2.0))
        VTSessionSetProperty(created, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: NSNumber(value: expectedFrameRate))
        Self.applyBitrateProperties(to: created, bitrateBps: bitrateBps)
        VTCompressionSessionPrepareToEncodeFrames(created)

        self.session = created
        self.width = width
        self.height = height
        self.forceNextKeyframe = true
        return true
    }

    private static func applyBitrateProperties(to session: VTCompressionSession, bitrateBps: Int) {
        VTSessionSetProperty(
            session,
            key: kVTCompressionPropertyKey_AverageBitRate,
            value: NSNumber(value: bitrateBps)
        )
        // Cap short-term burst rate to 2x target bitrate over a 1-second window
        let maxBytesPerSecond = max(bitrateBps / 4, 50_000)
        let rateLimits: [NSNumber] = [NSNumber(value: maxBytesPerSecond), NSNumber(value: 1)]
        VTSessionSetProperty(
            session,
            key: kVTCompressionPropertyKey_DataRateLimits,
            value: rateLimits as CFArray
        )
    }

    // MARK: - AVCC -> Annex-B Conversion

    private static func convertAvccSampleBufferToAnnexB(_ sampleBuffer: CMSampleBuffer) -> (Data, Bool)? {
        guard let formatDesc = CMSampleBufferGetFormatDescription(sampleBuffer),
              let blockBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) else {
            return nil
        }

        var isSyncSample = true
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[CFString: Any]],
           let first = attachments.first,
           let notSync = first[kCMSampleAttachmentKey_NotSync] as? Bool {
            isSyncSample = !notSync
        }

        var paramSetCount: Int = 0
        var nalHeaderLength: Int32 = 4
        let headerQueryStatus = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
            formatDesc,
            parameterSetIndex: 0,
            parameterSetPointerOut: nil,
            parameterSetSizeOut: nil,
            parameterSetCountOut: &paramSetCount,
            nalUnitHeaderLengthOut: &nalHeaderLength
        )
        let lengthFieldBytes = (headerQueryStatus == noErr && (nalHeaderLength == 1 || nalHeaderLength == 2 || nalHeaderLength == 4))
            ? Int(nalHeaderLength)
            : 4

        let totalLength = CMBlockBufferGetDataLength(blockBuffer)
        guard totalLength > lengthFieldBytes else { return nil }

        // Access blockBuffer directly when contiguous, otherwise copy into a temporary contiguous buffer
        var lengthAtOffset: Int = 0
        var totalLengthOut: Int = 0
        var directPtr: UnsafeMutablePointer<Int8>?
        let ptrStatus = CMBlockBufferGetDataPointer(
            blockBuffer,
            atOffset: 0,
            lengthAtOffsetOut: &lengthAtOffset,
            totalLengthOut: &totalLengthOut,
            dataPointerOut: &directPtr
        )

        var fallbackBuffer: Data?
        let rawBasePtr: UnsafePointer<UInt8>
        if ptrStatus == kCMBlockBufferNoErr,
           let ptr = directPtr,
           lengthAtOffset == totalLength {
            rawBasePtr = UnsafeRawPointer(ptr).assumingMemoryBound(to: UInt8.self)
        } else {
            var temp = Data(count: totalLength)
            let copyStatus = temp.withUnsafeMutableBytes { dest -> OSStatus in
                guard let base = dest.baseAddress else { return -1 }
                return CMBlockBufferCopyDataBytes(blockBuffer, atOffset: 0, dataLength: totalLength, destination: base)
            }
            guard copyStatus == kCMBlockBufferNoErr else { return nil }
            fallbackBuffer = temp
            rawBasePtr = fallbackBuffer!.withUnsafeBytes { $0.baseAddress!.assumingMemoryBound(to: UInt8.self) }
        }

        return withExtendedLifetime(fallbackBuffer) {
            var nalBody = Data(capacity: totalLength + 64)
            var containsIdrSlice = false
            var offset = 0

            while offset + lengthFieldBytes <= totalLength {
                var nalUnitLength = 0
                for i in 0..<lengthFieldBytes {
                    nalUnitLength = (nalUnitLength << 8) | Int(rawBasePtr[offset + i])
                }
                offset += lengthFieldBytes

                guard nalUnitLength > 0, offset + nalUnitLength <= totalLength else {
                    break
                }

                let nalType = rawBasePtr[offset] & 0x1F
                if nalType == 5 {
                    containsIdrSlice = true
                }

                nalBody.append(contentsOf: annexBStartCode)
                nalBody.append(rawBasePtr.advanced(by: offset), count: nalUnitLength)
                offset += nalUnitLength
            }

            guard !nalBody.isEmpty else { return nil }

            let isKeyframe = isSyncSample || containsIdrSlice
            if isKeyframe && headerQueryStatus == noErr && paramSetCount > 0 {
                var keyframeOutput = Data(capacity: nalBody.count + 128)
                for idx in 0..<paramSetCount {
                    var paramPtr: UnsafePointer<UInt8>?
                    var paramSize: Int = 0
                    let psStatus = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                        formatDesc,
                        parameterSetIndex: idx,
                        parameterSetPointerOut: &paramPtr,
                        parameterSetSizeOut: &paramSize,
                        parameterSetCountOut: nil,
                        nalUnitHeaderLengthOut: nil
                    )
                    if psStatus == noErr, let ptr = paramPtr, paramSize > 0 {
                        keyframeOutput.append(contentsOf: annexBStartCode)
                        keyframeOutput.append(ptr, count: paramSize)
                    }
                }
                keyframeOutput.append(nalBody)
                return (keyframeOutput, true)
            }

            return (nalBody, isKeyframe)
        }
    }
}
