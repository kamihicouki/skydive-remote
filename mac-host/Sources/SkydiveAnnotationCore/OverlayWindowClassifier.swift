import Foundation
import CoreGraphics

/// Normalized representation of an on-screen window discovered via CoreGraphics / ScreenCaptureKit.
public struct OverlayWindowCandidate: Equatable, Sendable {
    public let windowID: UInt32
    public let ownerPID: Int32
    public let ownerName: String
    public let bundleIdentifier: String?
    public let title: String?
    public let windowLayer: Int
    public let alpha: Double
    public let frame: CGRect

    public init(
        windowID: UInt32,
        ownerPID: Int32,
        ownerName: String,
        bundleIdentifier: String?,
        title: String?,
        windowLayer: Int,
        alpha: Double,
        frame: CGRect
    ) {
        self.windowID = windowID
        self.ownerPID = ownerPID
        self.ownerName = ownerName
        self.bundleIdentifier = bundleIdentifier
        self.title = title
        self.windowLayer = windowLayer
        self.alpha = alpha
        self.frame = frame
    }
}

/// Tracks untitled small floating windows across frames to identify cursor-attached halo windows
/// without suppressing stationary circle annotations that happen to appear near the cursor.
public struct SoftwareCursorWindowTracker: Sendable {
    private struct Sample: Sendable {
        var lastCursor: CGPoint
        var coMoveCount: Int
    }

    private var samples: [UInt32: Sample] = [:]
    private var confirmedCursorWindowIDs: Set<UInt32> = []

    public init() {}

    public mutating func update(
        candidates: [OverlayWindowCandidate],
        displayBounds: CGRect,
        cursorPoint: CGPoint?
    ) -> Set<UInt32> {
        let activeIDs = Set(candidates.map(\.windowID))
        samples = samples.filter { activeIDs.contains($0.key) }
        confirmedCursorWindowIDs = confirmedCursorWindowIDs.intersection(activeIDs)

        guard let cursor = cursorPoint else {
            return confirmedCursorWindowIDs
        }

        for win in candidates where win.windowLayer > 0 {
            let clipped = win.frame.intersection(displayBounds)
            guard !clipped.isNull, clipped.width <= 180.0, clipped.height <= 180.0 else { continue }
            let distToCursor = hypot(clipped.midX - cursor.x, clipped.midY - cursor.y)
            guard distToCursor <= 26.0 else { continue }

            if var prev = samples[win.windowID] {
                let cursorMoved = hypot(cursor.x - prev.lastCursor.x, cursor.y - prev.lastCursor.y)
                if cursorMoved >= 18.0 {
                    prev.coMoveCount += 1
                    prev.lastCursor = cursor
                    samples[win.windowID] = prev
                    if prev.coMoveCount >= 2 {
                        confirmedCursorWindowIDs.insert(win.windowID)
                    }
                }
            } else {
                samples[win.windowID] = Sample(lastCursor: cursor, coMoveCount: 0)
            }
        }

        return confirmedCursorWindowIDs
    }
}

/// Filters macOS `windowLayer > 0` windows using only documented public metadata
/// (`CGWindowListCopyWindowInfo` / `SCShareableContent`) without relying on private OpenAI IPC.
public enum OverlayWindowClassifier {
    private static let skydiveTokens: [String] = [
        "openai",
        "chatgpt",
        "skydive",
        "skycomputeruse"
    ]

    /// Skydive's own top control bar / composer chrome windows (`layer = 104`) that are UI controls,
    /// NOT on-screen target annotations drawn over the user's apps.
    private static let excludedSkydiveChromeTitles: Set<String> = [
        "skydive launcher",
        "skydive composer backdrop"
    ]

    private static let excludedOwnerNames: Set<String> = [
        "window server",
        "windowserver",
        "dock",
        "control center",
        "controlcenter",
        "systemuiserver",
        "notification center",
        "notificationcenter",
        "spotlight",
        "finder",
        "wallpaper",
        "loginwindow",
        "textinputmenuagent",
        "textinputswitcher",
        "autofill",
        "cursoruiviewservice",
        "universalaccessauthwarn",
        "screencapturekit",
        "screencaptureui",
        "wifiagent",
        "coreservicesuiagent",
        "japaneseim",
        "kotoeri",
        "googlejapaneseinput",
        "skydive remote",
        "skydive-mac-host"
    ]

    public static func isSkydiveFamily(
        ownerName: String,
        bundleIdentifier: String?,
        title: String?
    ) -> Bool {
        if VoiceTargetClassifier.isSkydiveRemoteSelf(
            appName: ownerName,
            bundleIdentifier: bundleIdentifier,
            windowTitle: title
        ) {
            return false
        }
        let ownerLower = ownerName.lowercased()
        let bundleLower = bundleIdentifier?.lowercased() ?? ""
        let titleLower = title?.lowercased() ?? ""
        for token in skydiveTokens {
            if ownerLower.contains(token) || bundleLower.contains(token) || titleLower.contains(token) {
                return true
            }
        }
        return false
    }

    public static func isSkydiveControlChromeWindow(title: String?) -> Bool {
        guard let titleLower = title?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !titleLower.isEmpty else {
            return false
        }
        if excludedSkydiveChromeTitles.contains(titleLower) {
            return true
        }
        return false
    }

    public static func isSoftwareCursorWindow(
        windowID: UInt32,
        title: String?,
        cursorLockedWindowIDs: Set<UInt32> = []
    ) -> Bool {
        if cursorLockedWindowIDs.contains(windowID) {
            return true
        }
        if let titleLower = title?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           titleLower.contains("software cursor") || titleLower == "cursor" {
            return true
        }
        return false
    }

    public static func selectOverlayWindows(
        _ candidates: [OverlayWindowCandidate],
        displayBounds: CGRect,
        selfPID: Int32,
        cursorLockedWindowIDs: Set<UInt32> = [],
        strictOpenAIOnly: Bool = false
    ) -> [OverlayWindowCandidate] {
        guard displayBounds.width > 1.0, displayBounds.height > 1.0 else { return [] }

        var skydiveMatches: [OverlayWindowCandidate] = []
        var fallbackMatches: [OverlayWindowCandidate] = []

        for win in candidates {
            guard win.ownerPID != selfPID else { continue }
            guard win.windowLayer > 0 else { continue }
            guard win.alpha > 0.02 else { continue }

            if VoiceTargetClassifier.isSkydiveRemoteSelf(
                appName: win.ownerName,
                bundleIdentifier: win.bundleIdentifier,
                windowTitle: win.title
            ) {
                continue
            }

            if isSkydiveControlChromeWindow(title: win.title) {
                continue
            }

            let clipped = win.frame.intersection(displayBounds)
            guard !clipped.isNull, !clipped.isEmpty, clipped.width >= 8.0, clipped.height >= 8.0 else {
                continue
            }

            // Exclude macOS top menu bar status strip
            if clipped.minY <= displayBounds.minY + 4.0,
               clipped.maxY <= displayBounds.minY + 38.0,
               clipped.height <= 38.0 {
                continue
            }

            if isSoftwareCursorWindow(
                windowID: win.windowID,
                title: win.title,
                cursorLockedWindowIDs: cursorLockedIDs
            ) {
                continue
            }

            let ownerLower = win.ownerName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let bundleLower = win.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""

            // Exclude Apple system UI and Input Method Editor (IME) conversion popups
            if bundleLower.hasPrefix("com.apple.") || bundleLower.contains("inputmethod") {
                continue
            }
            if excludedOwnerNames.contains(ownerLower) || ownerLower.contains("inputmethod") {
                continue
            }

            if isSkydiveFamily(ownerName: win.ownerName, bundleIdentifier: win.bundleIdentifier, title: win.title) {
                skydiveMatches.append(win)
            } else if !strictOpenAIOnly {
                fallbackMatches.append(win)
            }
        }

        // Prefer OpenAI / ChatGPT / Skydive overlay windows whenever at least one is present so
        // unrelated floating utilities never cause false camera jumps.
        let chosen = !skydiveMatches.isEmpty ? skydiveMatches : fallbackMatches
        return chosen.sorted { $0.windowID < $1.windowID }
    }

    /// Converts tightly-bounded overlay windows into normalized `[0, 1]` display rectangles.
    /// Full-screen canvas windows (`>= 78%` width and height, or `>= 42%` display area) are intentionally
    /// excluded here because their window frame covers the whole screen and requires pixel-alpha analysis.
    public static func tightNormalizedBounds(
        from windows: [OverlayWindowCandidate],
        displayBounds: CGRect
    ) -> [CGRect] {
        guard displayBounds.width > 1.0, displayBounds.height > 1.0 else { return [] }
        let displayArea = displayBounds.width * displayBounds.height

        var rects: [CGRect] = []
        for win in windows {
            let clipped = win.frame.intersection(displayBounds)
            guard !clipped.isNull, clipped.width >= 12.0, clipped.height >= 12.0 else { continue }

            let widthRatio = clipped.width / displayBounds.width
            let heightRatio = clipped.height / displayBounds.height
            let areaRatio = (clipped.width * clipped.height) / displayArea

            if (widthRatio >= 0.78 && heightRatio >= 0.78) || areaRatio >= 0.42 {
                continue
            }

            let normX = min(max((clipped.minX - displayBounds.minX) / displayBounds.width, 0.0), 1.0)
            let normY = min(max((clipped.minY - displayBounds.minY) / displayBounds.height, 0.0), 1.0)
            let normW = min(max(widthRatio, 0.0), 1.0 - normX)
            let normH = min(max(heightRatio, 0.0), 1.0 - normY)
            if normW > 0.005, normH > 0.005 {
                rects.append(CGRect(x: normX, y: normY, width: normW, height: normH))
            }
        }
        return rects
    }
}
