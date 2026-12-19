import Foundation
import CoreAudio
import SkydiveAnnotationCore

/// Dynamically switches macOS's system default audio input device to the virtual microphone
/// (e.g. "BlackHole 2ch") ONLY while Android Push-to-Talk or Car VAD is active, and restores
/// the user's original microphone (e.g. MacBook Mic or AirPods) immediately afterward.
final class DynamicInputDeviceSwitcher {
    struct InputDeviceInfo {
        let id: AudioDeviceID
        let name: String
        let inputChannels: UInt32
    }

    struct ActivationOutcome {
        let isVirtualMicActive: Bool
        let didSwitchJustNow: Bool
    }

    var onStateChanged: ((Bool) -> Void)?

    private let queue = DispatchQueue(label: "jp.solutus.skydive.mic-switch", qos: .userInteractive)
    private let policy: DynamicMicSwitchPolicy
    private var preferredVirtualSubstring: String
    private var enabled: Bool
    private var restoreWorkItem: DispatchWorkItem?
    private var cachedVirtualInputID: AudioDeviceID?
    private var cachedVirtualInputName: String = ""

    var isEnabled: Bool {
        queue.sync { enabled }
    }

    var isSwitchedToVirtualMic: Bool {
        queue.sync { policy.isSwitched }
    }

    var virtualInputDeviceName: String {
        queue.sync { cachedVirtualInputName }
    }

    init(
        preferredVirtualSubstring: String = "BlackHole 2ch",
        enabled: Bool = true,
        restoreHoldMs: Int64 = 450
    ) {
        self.preferredVirtualSubstring = preferredVirtualSubstring
        self.enabled = enabled
        self.policy = DynamicMicSwitchPolicy(restoreHoldMs: restoreHoldMs)
        _ = resolveVirtualInputDevice()
    }

    deinit {
        restoreImmediately()
    }

    func setEnabled(_ newValue: Bool) {
        var didChange = false
        queue.sync {
            guard enabled != newValue else { return }
            enabled = newValue
            didChange = true
            if !newValue {
                forceRestoreLocked(reason: "auto-switch disabled")
            }
        }
        if didChange {
            notifyStateChanged()
        }
    }

    /// Synchronously switches macOS default audio input to the virtual microphone (`BlackHole 2ch`)
    /// BEFORE Skydive unmutes its microphone, eliminating the race where Skydive binds to the built-in mic.
    @discardableResult
    func activateForPttSync() -> ActivationOutcome {
        var outcome = ActivationOutcome(isVirtualMicActive: false, didSwitchJustNow: false)
        var shouldNotify = false

        queue.sync {
            guard self.enabled else {
                if let vid = self.resolveVirtualInputDeviceLocked(),
                   let cur = Self.getDefaultInputDeviceID() {
                    outcome = ActivationOutcome(isVirtualMicActive: cur == vid, didSwitchJustNow: false)
                }
                return
            }
            guard let virtualID = self.resolveVirtualInputDeviceLocked(),
                  let currentDefaultID = Self.getDefaultInputDeviceID() else {
                return
            }

            let action = self.policy.onPttActivated(
                currentDefaultInputID: currentDefaultID,
                virtualInputID: virtualID
            )
            switch action {
            case .switchToDevice(let targetID):
                self.restoreWorkItem?.cancel()
                self.restoreWorkItem = nil
                let prevName = Self.deviceName(for: currentDefaultID)
                let nextName = Self.deviceName(for: targetID)
                if Self.setDefaultInputDeviceID(targetID) {
                    print("[MicSwitch] PTT 開始: デフォルト入力を '\(prevName)' -> '\(nextName)' へ同期切替完了")
                    outcome = ActivationOutcome(isVirtualMicActive: true, didSwitchJustNow: true)
                    shouldNotify = true
                } else {
                    _ = self.policy.onForceRestore()
                    print("[MicSwitch] 警告: デフォルト入力の切替に失敗しました (target=\(targetID))")
                }

            case .cancelPendingRestore:
                self.restoreWorkItem?.cancel()
                self.restoreWorkItem = nil
                outcome = ActivationOutcome(isVirtualMicActive: true, didSwitchJustNow: false)

            case .none:
                outcome = ActivationOutcome(
                    isVirtualMicActive: (currentDefaultID == virtualID) || self.policy.isSwitched,
                    didSwitchJustNow: false
                )

            case .scheduleRestore, .restoreToDevice:
                break
            }
        }

        if shouldNotify {
            notifyStateChanged()
        }
        return outcome
    }

    /// Async wrapper for non-blocking callers (e.g. incoming audio packets already mid-session).
    func activateForPtt() {
        queue.async { [weak self] in
            guard let self = self, self.enabled else { return }
            guard let virtualID = self.resolveVirtualInputDeviceLocked() else { return }
            guard let currentDefaultID = Self.getDefaultInputDeviceID() else { return }

            let action = self.policy.onPttActivated(
                currentDefaultInputID: currentDefaultID,
                virtualInputID: virtualID
            )
            switch action {
            case .switchToDevice(let targetID):
                self.restoreWorkItem?.cancel()
                self.restoreWorkItem = nil
                let prevName = Self.deviceName(for: currentDefaultID)
                let nextName = Self.deviceName(for: targetID)
                if Self.setDefaultInputDeviceID(targetID) {
                    print("[MicSwitch] PTT 開始: デフォルト入力を '\(prevName)' -> '\(nextName)' へ自動切替")
                    self.notifyStateChanged()
                } else {
                    _ = self.policy.onForceRestore()
                    print("[MicSwitch] 警告: デフォルト入力の切替に失敗しました (target=\(targetID))")
                }

            case .cancelPendingRestore:
                self.restoreWorkItem?.cancel()
                self.restoreWorkItem = nil

            case .none, .scheduleRestore, .restoreToDevice:
                break
            }
        }
    }

    /// Call when Android releases PTT (`0x04`). Waits for the short hold window so tail audio drains.
    func scheduleRestoreAfterPtt() {
        queue.async { [weak self] in
            guard let self = self else { return }
            let nowMs = Self.monotonicMs()
            let action = self.policy.onPttReleased(nowMs: nowMs)
            switch action {
            case .scheduleRestore(let delayMs):
                self.scheduleRestoreTimerLocked(delayMs: delayMs)
            case .restoreToDevice(let deviceID):
                self.applyRestoreLocked(to: deviceID, reason: "PTT released")
            case .none, .switchToDevice, .cancelPendingRestore:
                break
            }
        }
    }

    /// Synchronously restores the user's original microphone (used on disconnect or shutdown).
    func restoreImmediately() {
        queue.sync {
            forceRestoreLocked(reason: "immediate restore")
        }
    }

    private func scheduleRestoreTimerLocked(delayMs: Int64) {
        restoreWorkItem?.cancel()
        let item = DispatchWorkItem { [weak self] in
            guard let self = self else { return }
            let nowMs = Self.monotonicMs()
            let action = self.policy.onRestoreTimerFired(nowMs: nowMs)
            switch action {
            case .restoreToDevice(let deviceID):
                self.restoreWorkItem = nil
                self.applyRestoreLocked(to: deviceID, reason: "PTT tail drained")
            case .scheduleRestore(let remainingMs):
                self.scheduleRestoreTimerLocked(delayMs: remainingMs)
            case .none, .switchToDevice, .cancelPendingRestore:
                self.restoreWorkItem = nil
            }
        }
        restoreWorkItem = item
        queue.asyncAfter(deadline: .now() + .milliseconds(Int(max(10, delayMs))), execute: item)
    }

    private func forceRestoreLocked(reason: String) {
        restoreWorkItem?.cancel()
        restoreWorkItem = nil
        if case .restoreToDevice(let deviceID) = policy.onForceRestore() {
            applyRestoreLocked(to: deviceID, reason: reason)
        }
    }

    private func applyRestoreLocked(to deviceID: AudioDeviceID, reason: String) {
        let name = Self.deviceName(for: deviceID)
        if Self.setDefaultInputDeviceID(deviceID) {
            print("[MicSwitch] デフォルト入力を '\(name)' へ復元しました (\(reason))")
        } else {
            print("[MicSwitch] 警告: デフォルト入力の復元に失敗しました (deviceID=\(deviceID), \(reason))")
        }
        notifyStateChanged()
    }

    private func notifyStateChanged() {
        let switched = policy.isSwitched
        DispatchQueue.main.async { [weak self] in
            self?.onStateChanged?(switched)
        }
    }

    @discardableResult
    func resolveVirtualInputDevice() -> AudioDeviceID? {
        queue.sync { resolveVirtualInputDeviceLocked() }
    }

    private func resolveVirtualInputDeviceLocked() -> AudioDeviceID? {
        if let cached = cachedVirtualInputID, Self.inputChannelCount(for: cached) > 0 {
            return cached
        }
        let inputs = Self.listInputDevices()
        let matched = inputs.first(where: {
            $0.name.localizedCaseInsensitiveContains(preferredVirtualSubstring)
        }) ?? inputs.first(where: {
            $0.name.localizedCaseInsensitiveContains("BlackHole")
        })
        cachedVirtualInputID = matched?.id
        cachedVirtualInputName = matched?.name ?? ""
        return matched?.id
    }

    private static func monotonicMs() -> Int64 {
        Int64(DispatchTime.now().uptimeNanoseconds / 1_000_000)
    }

    // MARK: - CoreAudio Helpers

    static func listInputDevices() -> [InputDeviceInfo] {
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

        let count = Int(dataSize) / MemoryLayout<AudioDeviceID>.size
        var ids = Array(repeating: AudioDeviceID(0), count: count)
        guard AudioObjectGetPropertyData(
            AudioObjectID(kAudioObjectSystemObject),
            &propAddr,
            0,
            nil,
            &dataSize,
            &ids
        ) == noErr else {
            return []
        }

        var result: [InputDeviceInfo] = []
        for id in ids {
            let channels = inputChannelCount(for: id)
            guard channels > 0 else { continue }
            result.append(InputDeviceInfo(
                id: id,
                name: deviceName(for: id),
                inputChannels: channels
            ))
        }
        return result
    }

    static func getDefaultInputDeviceID() -> AudioDeviceID? {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultInputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var deviceID = AudioDeviceID(0)
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        let status = AudioObjectGetPropertyData(
            AudioObjectID(kAudioObjectSystemObject),
            &addr,
            0,
            nil,
            &size,
            &deviceID
        )
        guard status == noErr, deviceID != 0 else { return nil }
        return deviceID
    }

    @discardableResult
    static func setDefaultInputDeviceID(_ deviceID: AudioDeviceID) -> Bool {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDefaultInputDevice,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var mutableID = deviceID
        let size = UInt32(MemoryLayout<AudioDeviceID>.size)
        let status = AudioObjectSetPropertyData(
            AudioObjectID(kAudioObjectSystemObject),
            &addr,
            0,
            nil,
            size,
            &mutableID
        )
        return status == noErr
    }

    static func deviceName(for id: AudioDeviceID) -> String {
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

    private static func inputChannelCount(for id: AudioDeviceID) -> UInt32 {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioDevicePropertyStreamConfiguration,
            mScope: kAudioObjectPropertyScopeInput,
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
        let listPtr = rawPtr.assumingMemoryBound(to: AudioBufferList.self)
        guard AudioObjectGetPropertyData(id, &addr, 0, nil, &size, listPtr) == noErr else {
            return 0
        }
        let buffers = UnsafeMutableAudioBufferListPointer(listPtr)
        return buffers.reduce(0) { $0 + $1.mNumberChannels }
    }
}
