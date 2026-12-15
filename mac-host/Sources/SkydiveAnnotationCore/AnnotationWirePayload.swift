import Foundation

/// Serializes `AnnotationTarget` updates into WebSocket JSON messages while gating redundant repeats.
public struct AnnotationWireEmitter {
    public var heartbeatIntervalSeconds: TimeInterval
    public var positionEpsilon: Double

    private var lastSentTarget: AnnotationTarget?
    private var lastSentAt: TimeInterval?

    public init(
        heartbeatIntervalSeconds: TimeInterval = 2.0,
        positionEpsilon: Double = 0.006
    ) {
        self.heartbeatIntervalSeconds = heartbeatIntervalSeconds
        self.positionEpsilon = positionEpsilon
    }

    /// Returns a JSON dictionary when `target` represents a meaningful state change or periodic active heartbeat.
    public mutating func nextPayloadIfNeeded(
        for target: AnnotationTarget,
        at timestamp: TimeInterval
    ) -> [String: Any]? {
        if let prev = lastSentTarget, let prevAt = lastSentAt {
            if !target.active && !prev.active {
                return nil
            }
            if target.active && prev.active {
                let moved =
                    abs(target.centerX - prev.centerX) >= positionEpsilon ||
                    abs(target.centerY - prev.centerY) >= positionEpsilon ||
                    abs(target.width - prev.width) >= positionEpsilon ||
                    abs(target.height - prev.height) >= positionEpsilon ||
                    target.source != prev.source
                let dueForHeartbeat = (timestamp - prevAt) >= heartbeatIntervalSeconds
                if !moved && !dueForHeartbeat {
                    return nil
                }
            }
        } else if !target.active {
            // Do not emit an unsolicited inactive message before any annotation has ever been active.
            lastSentTarget = target
            lastSentAt = timestamp
            return nil
        }

        lastSentTarget = target
        lastSentAt = timestamp
        return Self.makeJSONPayload(for: target)
    }

    public static func makeJSONPayload(for target: AnnotationTarget) -> [String: Any] {
        if target.active {
            return [
                "type": "annotation",
                "active": true,
                "x": roundTo4(target.centerX),
                "y": roundTo4(target.centerY),
                "w": roundTo4(target.width),
                "h": roundTo4(target.height),
                "source": target.source
            ]
        } else {
            return [
                "type": "annotation",
                "active": false,
                "x": 0.5,
                "y": 0.5,
                "w": 0.0,
                "h": 0.0,
                "source": "none"
            ]
        }
    }

    private static func roundTo4(_ value: Double) -> Double {
        (value * 10000.0).rounded() / 10000.0
    }
}
