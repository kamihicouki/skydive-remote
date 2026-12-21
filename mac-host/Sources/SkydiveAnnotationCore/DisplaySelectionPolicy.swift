import Foundation

/// Classification of a macOS display for presentation ordering and physical-first default selection.
public enum DisplayKind: String, Equatable, Codable, Sendable {
    case builtin
    case physical
    case virtual
    case unknown
}

/// Wire-safe metadata describing a capturable macOS display.
public struct DisplayDescriptor: Equatable, Codable, Sendable {
    public let id: UInt32
    public let index: Int
    public let name: String
    public let width: Int
    public let height: Int
    public let isMain: Bool
    public let isBuiltin: Bool
    public let isVirtual: Bool
    public let kind: DisplayKind

    public var isPhysical: Bool { !isVirtual }

    public init(
        id: UInt32,
        index: Int,
        name: String,
        width: Int,
        height: Int,
        isMain: Bool,
        isBuiltin: Bool,
        isVirtual: Bool,
        kind: DisplayKind
    ) {
        self.id = id
        self.index = index
        self.name = name
        self.width = width
        self.height = height
        self.isMain = isMain
        self.isBuiltin = isBuiltin
        self.isVirtual = isVirtual
        self.kind = kind
    }

    public func toWireDict() -> [String: Any] {
        [
            "id": id,
            "index": index,
            "name": name,
            "width": width,
            "height": height,
            "isMain": isMain,
            "isBuiltin": isBuiltin,
            "isVirtual": isVirtual,
            "kind": kind.rawValue
        ]
    }
}

/// Snapshot of currently available macOS displays and the active capture target.
public struct DisplayCatalogSnapshot: Equatable, Sendable {
    public let displays: [DisplayDescriptor]
    public let activeDisplayId: UInt32?
    public let revision: UInt64
    public let reason: String

    public init(
        displays: [DisplayDescriptor],
        activeDisplayId: UInt32?,
        revision: UInt64,
        reason: String
    ) {
        self.displays = displays
        self.activeDisplayId = activeDisplayId
        self.revision = revision
        self.reason = reason
    }

    public func toWirePayload() -> [String: Any] {
        var payload: [String: Any] = [
            "type": "displays",
            "revision": revision,
            "reason": reason,
            "displays": displays.map { $0.toWireDict() }
        ]
        if let activeDisplayId = activeDisplayId {
            payload["activeDisplayId"] = activeDisplayId
        }
        return payload
    }
}

/// Captures how the target display was requested (automatic, CLI index, or explicit CGDirectDisplayID).
public enum DisplaySelectionRequest: Equatable, Sendable {
    case automatic
    case byIndex(Int)
    case byDisplayId(UInt32)
}

/// Pure, testable policy for classifying physical vs. virtual displays, ordering them for UI display,
/// and resolving the target display across startup, manual switching, reconnects, and topology changes.
public enum DisplaySelectionPolicy {
    private static let virtualNamePatterns: [String] = [
        "agent screen",
        "virtual",
        "dummy",
        "headless",
        "betterdisplay",
        "sidecar",
        "airplay",
        "spacedesk",
        "luna display",
        "duet"
    ]

    /// Classifies a display using hardware flags and conservative name heuristics.
    /// Built-in panels are always classified as `.builtin` (physical).
    /// Virtual display heuristics are best-effort hints; users can still manually select any display.
    public static func classifyKind(
        name: String,
        isBuiltin: Bool,
        vendorNumber: UInt32? = nil,
        modelNumber: UInt32? = nil,
        isMarkedVirtual: Bool = false
    ) -> (kind: DisplayKind, isVirtual: Bool) {
        if isBuiltin {
            return (.builtin, false)
        }
        if isMarkedVirtual {
            return (.virtual, true)
        }
        let normalized = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !normalized.isEmpty {
            for pattern in virtualNamePatterns where normalized.contains(pattern) {
                return (.virtual, true)
            }
        }
        if normalized.isEmpty && vendorNumber == nil && modelNumber == nil {
            return (.unknown, false)
        }
        return (.physical, false)
    }

    /// Orders displays for presentation so physical screens appear before virtual screens:
    /// 1. Physical + Main
    /// 2. Built-in (physical)
    /// 3. Other physical displays
    /// 4. Virtual displays (main virtual first, then by raw index)
    public static func sortForPresentation(_ displays: [DisplayDescriptor]) -> [DisplayDescriptor] {
        displays.sorted { lhs, rhs in
            let lRank = presentationRank(lhs)
            let rRank = presentationRank(rhs)
            if lRank != rRank {
                return lRank < rRank
            }
            if lhs.index != rhs.index {
                return lhs.index < rhs.index
            }
            return lhs.id < rhs.id
        }
    }

    private static func presentationRank(_ display: DisplayDescriptor) -> Int {
        if !display.isVirtual {
            if display.isMain { return 0 }
            if display.isBuiltin { return 1 }
            return 2
        }
        return display.isMain ? 3 : 4
    }

    /// Picks the best default display when no explicit user/CLI selection is active or when the chosen display disappears.
    /// Priority: physical main -> built-in -> any physical -> main (virtual) -> first available.
    public static func bestDefaultDisplay(from displays: [DisplayDescriptor]) -> DisplayDescriptor? {
        guard !displays.isEmpty else { return nil }
        if let physicalMain = displays.first(where: { !$0.isVirtual && $0.isMain }) {
            return physicalMain
        }
        if let builtin = displays.first(where: { $0.isBuiltin && !$0.isVirtual }) {
            return builtin
        }
        if let anyPhysical = displays.first(where: { !$0.isVirtual }) {
            return anyPhysical
        }
        if let anyMain = displays.first(where: { $0.isMain }) {
            return anyMain
        }
        return displays.first
    }

    /// Resolves which display should be captured given the current available displays,
    /// the active selection request, and any previously captured display ID.
    public static func resolveTarget(
        displays: [DisplayDescriptor],
        request: DisplaySelectionRequest,
        previousActiveId: UInt32? = nil
    ) -> DisplayDescriptor? {
        guard !displays.isEmpty else { return nil }

        switch request {
        case .byDisplayId(let targetId):
            if let exact = displays.first(where: { $0.id == targetId }) {
                return exact
            }
            return bestDefaultDisplay(from: displays)

        case .byIndex(let requestedIndex):
            if let exactByRawIndex = displays.first(where: { $0.index == requestedIndex }) {
                return exactByRawIndex
            }
            let byRawOrder = displays.sorted { $0.index < $1.index }
            let safeIndex = min(max(requestedIndex, 0), byRawOrder.count - 1)
            return byRawOrder[safeIndex]

        case .automatic:
            if let prevId = previousActiveId,
               let prev = displays.first(where: { $0.id == prevId }) {
                // Keep the previous active display if it is physical, or if no physical display exists.
                let hasPhysical = displays.contains(where: { !$0.isVirtual })
                if !prev.isVirtual || !hasPhysical {
                    return prev
                }
            }
            return bestDefaultDisplay(from: displays)
        }
    }

    /// Maps normalized `(0...1, 0...1)` viewport coordinates onto a specific macOS display's
    /// global CoreGraphics coordinate space (including secondary displays with negative origins).
    public static func mapNormalizedPoint(
        normalizedX: Double,
        normalizedY: Double,
        boundsOriginX: Double,
        boundsOriginY: Double,
        boundsWidth: Double,
        boundsHeight: Double
    ) -> (x: Double, y: Double)? {
        guard normalizedX.isFinite, normalizedY.isFinite,
              boundsOriginX.isFinite, boundsOriginY.isFinite,
              boundsWidth.isFinite, boundsHeight.isFinite,
              boundsWidth > 0, boundsHeight > 0 else {
            return nil
        }
        let clampedX = min(max(normalizedX, 0.0), 1.0)
        let clampedY = min(max(normalizedY, 0.0), 1.0)
        let maxOffsetX = max(boundsWidth - 1.0, 0.0)
        let maxOffsetY = max(boundsHeight - 1.0, 0.0)
        return (
            x: boundsOriginX + clampedX * maxOffsetX,
            y: boundsOriginY + clampedY * maxOffsetY
        )
    }
}
