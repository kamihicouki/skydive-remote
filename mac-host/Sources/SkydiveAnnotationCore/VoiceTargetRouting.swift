import Foundation

/// Voice input target selected by the Android client.
public enum VoiceTargetMode: String, CaseIterable, Equatable {
    case auto = "auto"
    case skydive = "skydive"
    case antigravity = "antigravity"
    case gemini = "gemini"

    /// Parses wire value from Android JSON. Defaults to `.skydive` when omitted so
    /// legacy clients and Android Auto / Car VAD continue routing directly to Skydive.
    public static func from(wireValue: String?) -> VoiceTargetMode {
        guard let raw = wireValue?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !raw.isEmpty else {
            return .skydive
        }
        switch raw {
        case "auto":
            return .auto
        case "skydive", "chatgpt":
            return .skydive
        case "antigravity", "agy":
            return .antigravity
        case "gemini":
            return .gemini
        default:
            return .skydive
        }
    }
}

/// Effective input transport route on macOS.
public enum ResolvedVoiceRoute: String, Equatable {
    case skydiveAudio = "skydive_audio"
    case textInjection = "text_injection"
}

/// Snapshot of the current macOS frontmost application, focused window title,
/// Accessibility text-input focus, and whether ChatGPT/Skydive is currently visible.
public struct FrontmostAppSnapshot: Equatable {
    public let appName: String
    public let bundleIdentifier: String
    public let windowTitle: String
    public let hasFocusedTextInput: Bool
    public let skydiveWindowVisible: Bool

    public init(
        appName: String,
        bundleIdentifier: String,
        windowTitle: String,
        hasFocusedTextInput: Bool,
        skydiveWindowVisible: Bool
    ) {
        self.appName = appName
        self.bundleIdentifier = bundleIdentifier
        self.windowTitle = windowTitle
        self.hasFocusedTextInput = hasFocusedTextInput
        self.skydiveWindowVisible = skydiveWindowVisible
    }
}

/// Classified target payload broadcast to Android (`"type": "active_target"`).
public struct ActiveTargetClassification: Equatable {
    public let resolvedTarget: String
    public let route: ResolvedVoiceRoute
    public let appName: String
    public let bundleIdentifier: String
    public let windowTitle: String
    public let hasTextInput: Bool
    public let skydiveVisible: Bool

    public init(
        resolvedTarget: String,
        route: ResolvedVoiceRoute,
        appName: String,
        bundleIdentifier: String,
        windowTitle: String,
        hasTextInput: Bool,
        skydiveVisible: Bool
    ) {
        self.resolvedTarget = resolvedTarget
        self.route = route
        self.appName = appName
        self.bundleIdentifier = bundleIdentifier
        self.windowTitle = windowTitle
        self.hasTextInput = hasTextInput
        self.skydiveVisible = skydiveVisible
    }

    public func toWirePayload() -> [String: Any] {
        return [
            "type": "active_target",
            "resolved": resolvedTarget,
            "route": route.rawValue,
            "appName": appName,
            "bundleId": bundleIdentifier,
            "windowTitle": windowTitle,
            "hasTextInput": hasTextInput,
            "skydiveVisible": skydiveVisible
        ]
    }
}

/// Pure, unit-testable classifier for determining the active macOS voice input target
/// and whether Skydive should be auto-summoned via Control + Space on PTT start.
public enum VoiceTargetClassifier {
    private static let browserBundleHints = [
        "com.google.chrome",
        "company.thebrowser.browser",
        "com.apple.safari",
        "com.brave.browser",
        "com.microsoft.edgemac",
        "org.mozilla.firefox",
        "com.vivaldi.vivaldi"
    ]

    private static let textInputRoles: Set<String> = [
        "AXTextField",
        "AXTextArea",
        "AXComboBox",
        "AXSearchField",
        "AXWebArea"
    ]

    public static func isTextInputRole(_ role: String?) -> Bool {
        guard let role = role, !role.isEmpty else { return false }
        return textInputRoles.contains(role)
    }

    public static func classify(snapshot: FrontmostAppSnapshot) -> ActiveTargetClassification {
        let appLower = snapshot.appName.lowercased()
        let bundleLower = snapshot.bundleIdentifier.lowercased()
        let titleLower = snapshot.windowTitle.lowercased()

        // 1. OpenAI ChatGPT / Skydive
        if bundleLower.contains("com.openai.chat") ||
            appLower.contains("skydive") ||
            appLower.contains("chatgpt") {
            return ActiveTargetClassification(
                resolvedTarget: "skydive",
                route: .skydiveAudio,
                appName: snapshot.appName.isEmpty ? "Skydive" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: snapshot.hasFocusedTextInput,
                skydiveVisible: true
            )
        }

        // 2. Antigravity
        if bundleLower.contains("antigravity") ||
            appLower.contains("antigravity") ||
            titleLower.contains("antigravity") {
            return ActiveTargetClassification(
                resolvedTarget: "antigravity",
                route: .textInjection,
                appName: snapshot.appName.isEmpty ? "Antigravity" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: true,
                skydiveVisible: snapshot.skydiveWindowVisible
            )
        }

        // 3. Gemini (web app in browser or dedicated Gemini desktop/PWA)
        let isBrowser = browserBundleHints.contains(where: { bundleLower.contains($0) }) ||
            appLower.contains("chrome") ||
            appLower.contains("safari") ||
            appLower.contains("arc") ||
            appLower.contains("brave")
        if appLower.contains("gemini") ||
            bundleLower.contains("gemini") ||
            (isBrowser && titleLower.contains("gemini")) {
            return ActiveTargetClassification(
                resolvedTarget: "gemini",
                route: .textInjection,
                appName: snapshot.appName.isEmpty ? "Gemini" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: true,
                skydiveVisible: snapshot.skydiveWindowVisible
            )
        }

        // 4. Any other app with an active focused text field
        if snapshot.hasFocusedTextInput {
            return ActiveTargetClassification(
                resolvedTarget: "text",
                route: .textInjection,
                appName: snapshot.appName.isEmpty ? "Mac" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: true,
                skydiveVisible: snapshot.skydiveWindowVisible
            )
        }

        // 5. Fallback (Desktop / Finder / non-text app) -> Skydive voice audio
        return ActiveTargetClassification(
            resolvedTarget: "skydive",
            route: .skydiveAudio,
            appName: snapshot.appName.isEmpty ? "Desktop" : snapshot.appName,
            bundleIdentifier: snapshot.bundleIdentifier,
            windowTitle: snapshot.windowTitle,
            hasTextInput: false,
            skydiveVisible: snapshot.skydiveWindowVisible
        )
    }

    /// Returns true when PTT should automatically summon Skydive with Control + Space.
    public static func shouldAutoOpenSkydive(
        requestedTarget: VoiceTargetMode,
        snapshot: FrontmostAppSnapshot
    ) -> Bool {
        if snapshot.skydiveWindowVisible {
            return false
        }
        switch requestedTarget {
        case .skydive:
            return true
        case .auto:
            let classified = classify(snapshot: snapshot)
            return classified.route == .skydiveAudio
        case .antigravity, .gemini:
            return false
        }
    }
}
