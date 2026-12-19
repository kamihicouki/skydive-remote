import Foundation

/// Pure state machine governing transparent, PTT-linked macOS default input device switching.
///
/// While idle, macOS keeps the user's normal microphone (e.g. MacBook Mic or AirPods).
/// When Android starts Push-to-Talk or Car VAD audio, the policy switches the default input
/// to the virtual microphone (e.g. BlackHole 2ch) and remembers the previous device.
/// After PTT release + a short tail-drain hold window, it restores the saved device.
public final class DynamicMicSwitchPolicy {
    public enum State: Equatable {
        case idle
        case switched(previousDeviceID: UInt32, virtualDeviceID: UInt32)
        case pendingRestore(previousDeviceID: UInt32, virtualDeviceID: UInt32, restoreDeadlineMs: Int64)
    }

    public enum Action: Equatable {
        case none
        case switchToDevice(UInt32)
        case scheduleRestore(delayMs: Int64)
        case cancelPendingRestore
        case restoreToDevice(UInt32)
    }

    public private(set) var state: State = .idle
    public let restoreHoldMs: Int64

    public init(restoreHoldMs: Int64 = 450) {
        self.restoreHoldMs = max(0, restoreHoldMs)
    }

    public var isSwitched: Bool {
        switch state {
        case .idle:
            return false
        case .switched, .pendingRestore:
            return true
        }
    }

    /// Called when Android activates PTT (`ptt_start` or first PTT audio packet).
    public func onPttActivated(currentDefaultInputID: UInt32, virtualInputID: UInt32) -> Action {
        guard virtualInputID != 0 else { return .none }

        switch state {
        case .idle:
            // User already manually selected the virtual mic as default; do not hijack restore target.
            if currentDefaultInputID == virtualInputID {
                return .none
            }
            state = .switched(previousDeviceID: currentDefaultInputID, virtualDeviceID: virtualInputID)
            return .switchToDevice(virtualInputID)

        case .switched:
            return .none

        case .pendingRestore(let previousDeviceID, let activeVirtualID, _):
            state = .switched(previousDeviceID: previousDeviceID, virtualDeviceID: activeVirtualID)
            return .cancelPendingRestore
        }
    }

    /// Called when Android releases PTT (`0x04` flush packet).
    public func onPttReleased(nowMs: Int64) -> Action {
        switch state {
        case .idle:
            return .none

        case .switched(let previousDeviceID, let virtualDeviceID):
            if restoreHoldMs == 0 {
                state = .idle
                return .restoreToDevice(previousDeviceID)
            }
            let deadline = nowMs + restoreHoldMs
            state = .pendingRestore(
                previousDeviceID: previousDeviceID,
                virtualDeviceID: virtualDeviceID,
                restoreDeadlineMs: deadline
            )
            return .scheduleRestore(delayMs: restoreHoldMs)

        case .pendingRestore:
            return .none
        }
    }

    /// Called when the scheduled restore timer fires.
    public func onRestoreTimerFired(nowMs: Int64) -> Action {
        switch state {
        case .pendingRestore(let previousDeviceID, _, let deadline):
            if nowMs >= deadline {
                state = .idle
                return .restoreToDevice(previousDeviceID)
            }
            return .scheduleRestore(delayMs: deadline - nowMs)
        case .idle, .switched:
            return .none
        }
    }

    /// Called on client disconnect, feature disable, or host shutdown to immediately restore.
    public func onForceRestore() -> Action {
        switch state {
        case .idle:
            return .none
        case .switched(let previousDeviceID, _),
             .pendingRestore(let previousDeviceID, _, _):
            state = .idle
            return .restoreToDevice(previousDeviceID)
        }
    }
}
