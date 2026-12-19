import Foundation
import CoreAudio
import AudioToolbox

/// Routes incoming 24 kHz mono Int16 PCM audio from Android Push-to-Talk
/// directly to a specific macOS virtual audio output device (e.g. "BlackHole 2ch"),
/// without touching the system default speaker output.
final class BlackHoleAudioOutput {
    struct AudioDeviceInfo {
        let id: AudioDeviceID
        let name: String
        let outputChannels: UInt32
        let nominalSampleRate: Float64
    }

    private var audioUnit: AudioComponentInstance?
    private let lock = NSLock()
    private var ringBuffer: [Float]
    private var readIndex: Int = 0
    private var writeIndex: Int = 0
    private var bufferedCount: Int = 0
    private var isDrainPaused: Bool = false
    private let capacity: Int

    private(set) var targetDeviceRate: Float64 = 48000.0
    private(set) var targetDeviceName: String = ""
    private let inputSampleRate: Float64 = 24000.0
    private var lastInputSample: Float = 0.0
    private var resamplePhase: Float64 = 0.0

    /// Maximum buffered audio allowed before trimming old samples (420 ms during unmute handshake, 220 ms steady-state).
    private var maxAllowedBufferedSamples: Int {
        Int(targetDeviceRate * (isDrainPaused ? 0.42 : 0.22))
    }

    init(bufferSeconds: Double = 1.0) {
        let cap = Int(48000.0 * bufferSeconds) * 2
        self.capacity = max(cap, 96000)
        self.ringBuffer = Array(repeating: 0.0, count: self.capacity)
    }

    deinit {
        stop()
    }

    /// Holds playback drain briefly (e.g. 50-180 ms) while Skydive is summoning/unmuting its microphone
    /// so the user's opening syllable is buffered rather than lost before Skydive opens BlackHole input.
    func setDrainPaused(_ paused: Bool) {
        lock.lock()
        isDrainPaused = paused
        lock.unlock()
    }

    // MARK: - Device Enumeration

    static func listOutputDevices() -> [AudioDeviceInfo] {
        var propAddr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDevices,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var dataSize: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(
            AudioObjectID(kAudioObjectSystemObject),
            &propAddr,
            0,
            nil,
            &dataSize
        ) == noErr, dataSize > 0 else {
            return []
        }

        let deviceCount = Int(dataSize) / MemoryLayout<AudioDeviceID>.size
        var deviceIDs = Array(repeating: AudioDeviceID(0), count: deviceCount)
        guard AudioObjectGetPropertyData(
            AudioObjectID(kAudioObjectSystemObject),
            &propAddr,
            0,
            nil,
            &dataSize,
            &deviceIDs
        ) == noErr else {
            return []
        }

        var results: [AudioDeviceInfo] = []
        for id in deviceIDs {
            let channels = outputChannelCount(for: id)
            guard channels > 0 else { continue }
            let name = deviceName(for: id)
            let rate = nominalSampleRate(for: id)
            results.append(AudioDeviceInfo(
                id: id,
                name: name,
                outputChannels: channels,
                nominalSampleRate: rate
            ))
        }
        return results
    }

    private static func deviceName(for id: AudioDeviceID) -> String {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioObjectPropertyName,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var unmanagedName: Unmanaged<CFString>?
        var size = UInt32(MemoryLayout<Unmanaged<CFString>?>.size)
        let status = AudioObjectGetPropertyData(id, &addr, 0, nil, &size, &unmanagedName)
        guard status == noErr, let cfStr = unmanagedName?.takeRetainedValue() else {
            return "Unknown (\(id))"
        }
        return cfStr as String
    }

    private static func nominalSampleRate(for id: AudioDeviceID) -> Float64 {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyNominalSampleRate,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var rate: Float64 = 48000.0
        var size = UInt32(MemoryLayout<Float64>.size)
        AudioObjectGetPropertyData(id, &addr, 0, nil, &size, &rate)
        return rate > 0 ? rate : 48000.0
    }

    private static func outputChannelCount(for id: AudioDeviceID) -> UInt32 {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyStreamConfiguration,
            mScope: kAudioObjectPropertyScopeOutput,
            mElement: kAudioObjectPropertyElementMain
        )
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(id, &addr, 0, nil, &size) == noErr, size > 0 else {
            return 0
        }
        let rawPtr = UnsafeMutableRawPointer.allocate(
            byteCount: Int(size),
            alignment: MemoryLayout<AudioBufferList>.alignment
        )
        defer { rawPtr.deallocate() }

        let bufferListPtr = rawPtr.assumingMemoryBound(to: AudioBufferList.self)
        guard AudioObjectGetPropertyData(id, &addr, 0, nil, &size, bufferListPtr) == noErr else {
            return 0
        }
        let buffers = UnsafeMutableAudioBufferListPointer(bufferListPtr)
        var totalChannels: UInt32 = 0
        for buf in buffers {
            totalChannels += buf.mNumberChannels
        }
        return totalChannels
    }

    // MARK: - Lifecycle

    func start(preferredDeviceSubstring: String = "BlackHole 2ch") throws {
        let devices = Self.listOutputDevices()
        let matched = devices.first(where: {
            $0.name.localizedCaseInsensitiveContains(preferredDeviceSubstring)
        }) ?? devices.first(where: {
            $0.name.localizedCaseInsensitiveContains("BlackHole")
        })

        guard let target = matched else {
            let available = devices.map { "\($0.name) (\(Int($0.nominalSampleRate))Hz, \($0.outputChannels)ch)" }
                .joined(separator: ", ")
            throw NSError(
                domain: "BlackHoleAudioOutput",
                code: -1,
                userInfo: [
                    NSLocalizedDescriptionKey:
                        "仮想オーディオ出力 '\(preferredDeviceSubstring)' が見つかりません。`brew install blackhole-2ch` 後に再起動してください。検出済み出力: [\(available)]"
                ]
            )
        }

        self.targetDeviceRate = target.nominalSampleRate
        self.targetDeviceName = target.name

        var compDesc = AudioComponentDescription(
            componentType: kAudioUnitType_Output,
            componentSubType: kAudioUnitSubType_HALOutput,
            componentManufacturer: kAudioUnitManufacturer_Apple,
            componentFlags: 0,
            componentFlagsMask: 0
        )
        guard let comp = AudioComponentFindNext(nil, &compDesc) else {
            throw NSError(domain: "BlackHoleAudioOutput", code: -2, userInfo: [
                NSLocalizedDescriptionKey: "HALOutput AudioComponent の取得に失敗しました"
            ])
        }

        var unit: AudioComponentInstance?
        var status = AudioComponentInstanceNew(comp, &unit)
        guard status == noErr, let audioUnit = unit else {
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "AudioComponentInstanceNew failed (\(status))"
            ])
        }

        var enableOutput: UInt32 = 1
        AudioUnitSetProperty(
            audioUnit,
            kAudioOutputUnitProperty_EnableIO,
            kAudioUnitScope_Output,
            0,
            &enableOutput,
            UInt32(MemoryLayout<UInt32>.size)
        )

        var disableInput: UInt32 = 0
        AudioUnitSetProperty(
            audioUnit,
            kAudioOutputUnitProperty_EnableIO,
            kAudioUnitScope_Input,
            1,
            &disableInput,
            UInt32(MemoryLayout<UInt32>.size)
        )

        var deviceID = target.id
        status = AudioUnitSetProperty(
            audioUnit,
            kAudioOutputUnitProperty_CurrentDevice,
            kAudioUnitScope_Global,
            0,
            &deviceID,
            UInt32(MemoryLayout<AudioDeviceID>.size)
        )
        guard status == noErr else {
            AudioComponentInstanceDispose(audioUnit)
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "BlackHole デバイスバインドに失敗しました (\(status))"
            ])
        }

        var streamFormat = AudioStreamBasicDescription(
            mSampleRate: target.nominalSampleRate,
            mFormatID: kAudioFormatLinearPCM,
            mFormatFlags: kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked,
            mBytesPerPacket: 8,
            mFramesPerPacket: 1,
            mBytesPerFrame: 8,
            mChannelsPerFrame: 2,
            mBitsPerChannel: 32,
            mReserved: 0
        )
        status = AudioUnitSetProperty(
            audioUnit,
            kAudioUnitProperty_StreamFormat,
            kAudioUnitScope_Input,
            0,
            &streamFormat,
            UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        )
        guard status == noErr else {
            AudioComponentInstanceDispose(audioUnit)
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "AudioUnit ストリームフォーマット設定に失敗しました (\(status))"
            ])
        }

        var callbackStruct = AURenderCallbackStruct(
            inputProc: Self.renderCallback,
            inputProcRefCon: Unmanaged.passUnretained(self).toOpaque()
        )
        status = AudioUnitSetProperty(
            audioUnit,
            kAudioUnitProperty_SetRenderCallback,
            kAudioUnitScope_Input,
            0,
            &callbackStruct,
            UInt32(MemoryLayout<AURenderCallbackStruct>.size)
        )
        guard status == noErr else {
            AudioComponentInstanceDispose(audioUnit)
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "AudioUnit レンダーコールバック設定に失敗しました (\(status))"
            ])
        }

        status = AudioUnitInitialize(audioUnit)
        guard status == noErr else {
            AudioComponentInstanceDispose(audioUnit)
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "AudioUnitInitialize failed (\(status))"
            ])
        }

        status = AudioOutputUnitStart(audioUnit)
        guard status == noErr else {
            AudioUnitUninitialize(audioUnit)
            AudioComponentInstanceDispose(audioUnit)
            throw NSError(domain: "BlackHoleAudioOutput", code: Int(status), userInfo: [
                NSLocalizedDescriptionKey: "AudioOutputUnitStart failed (\(status))"
            ])
        }

        self.audioUnit = audioUnit
        print("[AudioOut] バインド完了: \(target.name) (\(Int(target.nominalSampleRate)) Hz, Stereo)")
    }

    func stop() {
        if let unit = audioUnit {
            AudioOutputUnitStop(unit)
            AudioUnitUninitialize(unit)
            AudioComponentInstanceDispose(unit)
            audioUnit = nil
        }
    }

    // MARK: - Enqueue PTT Audio (24 kHz Mono Int16 LE)

    func enqueuePCM24kMono(_ pcmData: Data) {
        let sampleCount = pcmData.count / 2
        guard sampleCount > 0 else { return }

        var monoFloats = [Float](repeating: 0.0, count: sampleCount)
        pcmData.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress?.assumingMemoryBound(to: Int16.self) else { return }
            for i in 0..<sampleCount {
                let s = Int16(littleEndian: base[i])
                monoFloats[i] = Float(s) / 32768.0
            }
        }

        let step = inputSampleRate / targetDeviceRate
        var resampled: [Float] = []
        resampled.reserveCapacity(Int(Double(sampleCount) / step) + 4)

        var idx = 0
        while idx < sampleCount {
            let current = monoFloats[idx]
            while resamplePhase < 1.0 {
                let interp = lastInputSample + Float(resamplePhase) * (current - lastInputSample)
                resampled.append(interp)
                resamplePhase += step
            }
            resamplePhase -= 1.0
            lastInputSample = current
            idx += 1
        }

        lock.lock()
        defer { lock.unlock() }

        for sample in resampled {
            if bufferedCount == capacity {
                readIndex = (readIndex + 1) % capacity
                bufferedCount -= 1
            }
            ringBuffer[writeIndex] = sample
            writeIndex = (writeIndex + 1) % capacity
            bufferedCount += 1
        }

        let limit = maxAllowedBufferedSamples
        if bufferedCount > limit {
            let dropCount = bufferedCount - limit
            readIndex = (readIndex + dropCount) % capacity
            bufferedCount -= dropCount
        }
    }

    func flushSilence() {
        lock.lock()
        isDrainPaused = false
        readIndex = 0
        writeIndex = 0
        bufferedCount = 0
        lastInputSample = 0.0
        resamplePhase = 0.0
        lock.unlock()
    }

    // MARK: - CoreAudio Render Callback

    private static let renderCallback: AURenderCallback = { (
        inRefCon,
        _,
        _,
        _,
        inNumberFrames,
        ioData
    ) -> OSStatus in
        guard let ioData = ioData else { return noErr }
        let instance = Unmanaged<BlackHoleAudioOutput>.fromOpaque(inRefCon).takeUnretainedValue()
        let buffers = UnsafeMutableAudioBufferListPointer(ioData)
        guard let firstBuf = buffers.first,
              let outPtr = firstBuf.mData?.assumingMemoryBound(to: Float.self) else {
            return noErr
        }

        let frames = Int(inNumberFrames)
        instance.lock.lock()
        if instance.isDrainPaused {
            for frame in 0..<frames {
                outPtr[frame * 2] = 0.0
                outPtr[frame * 2 + 1] = 0.0
            }
            instance.lock.unlock()
            return noErr
        }

        for frame in 0..<frames {
            let sample: Float
            if instance.bufferedCount > 0 {
                sample = instance.ringBuffer[instance.readIndex]
                instance.readIndex = (instance.readIndex + 1) % instance.capacity
                instance.bufferedCount -= 1
            } else {
                sample = 0.0
            }
            outPtr[frame * 2] = sample
            outPtr[frame * 2 + 1] = sample
        }
        instance.lock.unlock()
        return noErr
    }
}
