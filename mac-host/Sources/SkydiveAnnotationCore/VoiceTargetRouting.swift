import Foundation
import CoreGraphics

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

/// Observed UI state of OpenAI Skydive (`com.openai.sky.dive`) on macOS.
public enum SkydiveOverlayState: String, Equatable, Sendable {
    /// Skydive is not running or has no visible on-screen window.
    case hidden = "hidden"
    /// Collapsed passive `"Skydive Launcher"` pill (`Control computer` + mic icon) is visible on screen,
    /// not currently expanded or listening.
    case passivePill = "passive_pill"
    /// Expanded / active `"Control computer"` composer is open (has `Unmute/Mute microphone`, `Stop Skydive`, or active focus).
    case activeComposer = "active_composer"

    public var isVisible: Bool {
        self != .hidden
    }
}

/// Observed microphone listening state of OpenAI Skydive (`Unmute microphone · ⌘D` vs `Mute microphone · ⌘D`).
public enum SkydiveMicState: String, Equatable, Sendable {
    case muted = "muted"
    case unmuted = "unmuted"
    case unknown = "unknown"
}

/// Snapshot of the current macOS frontmost application, focused window title,
/// Accessibility text-input focus, and OpenAI Skydive overlay & microphone states.
public struct FrontmostAppSnapshot: Equatable {
    public let appName: String
    public let bundleIdentifier: String
    public let windowTitle: String
    public let hasFocusedTextInput: Bool
    public let skydiveWindowVisible: Bool
    public let skydiveOverlayState: SkydiveOverlayState
    public let skydiveMicState: SkydiveMicState

    public init(
        appName: String,
        bundleIdentifier: String,
        windowTitle: String,
        hasFocusedTextInput: Bool,
        skydiveWindowVisible: Bool,
        skydiveOverlayState: SkydiveOverlayState? = nil,
        skydiveMicState: SkydiveMicState = .unknown
    ) {
        self.appName = appName
        self.bundleIdentifier = bundleIdentifier
        self.windowTitle = windowTitle
        self.hasFocusedTextInput = hasFocusedTextInput
        let resolvedOverlay = skydiveOverlayState ?? (skydiveWindowVisible ? .activeComposer : .hidden)
        self.skydiveOverlayState = resolvedOverlay
        self.skydiveWindowVisible = skydiveWindowVisible || resolvedOverlay.isVisible
        self.skydiveMicState = skydiveMicState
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
    public let skydiveOverlayState: SkydiveOverlayState
    public let skydiveMicState: SkydiveMicState

    public init(
        resolvedTarget: String,
        route: ResolvedVoiceRoute,
        appName: String,
        bundleIdentifier: String,
        windowTitle: String,
        hasTextInput: Bool,
        skydiveVisible: Bool,
        skydiveOverlayState: SkydiveOverlayState? = nil,
        skydiveMicState: SkydiveMicState = .unknown
    ) {
        self.resolvedTarget = resolvedTarget
        self.route = route
        self.appName = appName
        self.bundleIdentifier = bundleIdentifier
        self.windowTitle = windowTitle
        self.hasTextInput = hasTextInput
        let resolvedOverlay = skydiveOverlayState ?? (skydiveVisible ? .activeComposer : .hidden)
        self.skydiveOverlayState = resolvedOverlay
        self.skydiveVisible = skydiveVisible || resolvedOverlay.isVisible
        self.skydiveMicState = skydiveMicState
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
            "skydiveVisible": skydiveVisible,
            "skydiveOverlayState": skydiveOverlayState.rawValue,
            "skydiveMicState": skydiveMicState.rawValue
        ]
    }
}

/// Pure, unit-testable parser for OpenAI Skydive (`com.openai.sky.dive`) Accessibility elements
/// and `"Skydive Launcher"` window fallback coordinates.
public enum SkydiveAccessibilityParser {
    /// Parses a button's AX labels (`AXDescription`, `AXTitle`, `AXHelp`, `AXIdentifier`) to determine
    /// whether it is Skydive's microphone toggle button (`⌘D`) and its current mute state.
    ///
    /// Note: `"Unmute microphone · ⌘D"` means the microphone is CURRENTLY `.muted`,
    /// whereas `"Mute microphone · ⌘D"` means the microphone is CURRENTLY `.unmuted`.
    /// Must check `"unmute"` / `"解除"` BEFORE `"mute"` to avoid substring false positives!
    public static func classifyMicButton(labels: [String]) -> SkydiveMicState? {
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        guard !joined.isEmpty else { return nil }

        // 1. Check "unmute" / "ミュート解除" FIRST ("unmute" contains "mute" as a substring!)
        if joined.contains("unmute") ||
            joined.contains("ミュートを解除") ||
            joined.contains("ミュート解除") ||
            joined.contains("start voice") ||
            joined.contains("音声入力を開始") ||
            joined.contains("音声を開始") {
            return .muted
        }

        // 2. Active listening state -> button offers to mute
        if joined.contains("mute microphone") ||
            joined.contains("mute mic") ||
            joined.contains("mute ·") ||
            joined.contains("マイクをミュート") ||
            joined.contains("ミュートにする") ||
            (joined.contains("mute") && (joined.contains("mic") || joined.contains("⌘d") || joined.contains("voice"))) ||
            (joined.contains("ミュート") && (joined.contains("マイク") || joined.contains("⌘d"))) {
            return .unmuted
        }

        return nil
    }

    /// Matches generic microphone / voice trigger buttons on the collapsed `"Skydive Launcher"` pill
    /// where the tooltip may simply say `"Microphone"`, `"Speak"`, `"Voice"`, or `"マイク"`.
    public static func isGenericMicTrigger(labels: [String]) -> Bool {
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        guard !joined.isEmpty else { return false }
        if isStopSkydiveButton(labels: labels) || isCloseButton(labels: labels) {
            return false
        }
        return joined.contains("microphone") ||
            joined.contains("マイク") ||
            joined == "voice" ||
            joined == "speak" ||
            joined.contains("speak to skydive") ||
            joined.contains("⌘d")
    }

    /// Matches Skydive's Stop button (`"Stop Skydive · ⇧⌘."`).
    public static func isStopSkydiveButton(labels: [String]) -> Bool {
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        guard !joined.isEmpty else { return false }
        return joined.contains("stop skydive") ||
            joined.contains("⇧⌘.") ||
            joined == "stop" ||
            joined == "停止" ||
            joined.contains("タスクを停止")
    }

    /// Matches Skydive's top-left `×` minimize / close button.
    public static func isCloseButton(labels: [String]) -> Bool {
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        guard !joined.isEmpty else { return false }
        return joined == "close" ||
            joined.contains("close skydive") ||
            joined.contains("minimize") ||
            joined.contains("dismiss") ||
            joined == "閉じる"
    }

    /// Matches Skydive's `"Control computer"` text input field.
    public static func isControlComputerTextField(role: String?, labels: [String]) -> Bool {
        guard let role = role, VoiceTargetClassifier.isDirectTextFieldRole(role) else {
            return false
        }
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        if joined.isEmpty {
            // Single text field inside Skydive Launcher
            return true
        }
        return joined.contains("control computer") ||
            joined.contains("コンピュータ") ||
            joined.contains("skydive") ||
            joined.contains("ask") ||
            joined.contains("message") ||
            joined.contains("入力") ||
            true
    }
}

/// Pixel-verified fallback coordinates within the `"Skydive Launcher"` window (`509 x 116` logical points,
/// dark pill spanning normalized X `[0.263, 0.736]`, Y `[0.345, 0.651]`).
public enum SkydiveLauncherGeometry {
    /// Center of the right-hand microphone icon inside `"Skydive Launcher"`.
    public static func micButtonPoint(in windowBounds: CGRect) -> CGPoint {
        CGPoint(
            x: windowBounds.minX + windowBounds.width * 0.681,
            y: windowBounds.minY + windowBounds.height * 0.500
        )
    }

    /// Center of the `"Control computer"` text field area inside `"Skydive Launcher"`.
    public static func textFieldPoint(in windowBounds: CGRect) -> CGPoint {
        CGPoint(
            x: windowBounds.minX + windowBounds.width * 0.400,
            y: windowBounds.minY + windowBounds.height * 0.500
        )
    }
}

/// Pure, unit-testable classifier for determining the active macOS voice input target
/// and whether Skydive needs to be summoned or unmuted on PTT start.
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

    private static let directTextFieldRoles: Set<String> = [
        "AXTextField",
        "AXTextArea",
        "AXComboBox",
        "AXSearchField"
    ]

    public static func isTextInputRole(_ role: String?) -> Bool {
        guard let role = role, !role.isEmpty else { return false }
        return textInputRoles.contains(role)
    }

    public static func isDirectTextFieldRole(_ role: String?) -> Bool {
        guard let role = role, !role.isEmpty else { return false }
        return directTextFieldRoles.contains(role)
    }

    /// Returns `true` when the given process/window belongs to our own `Skydive Remote` host app,
    /// preventing self-detection as OpenAI's `Skydive` (`com.openai.sky.dive`).
    public static func isSkydiveRemoteSelf(
        appName: String,
        bundleIdentifier: String?,
        windowTitle: String? = nil
    ) -> Bool {
        let appLower = appName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let bundleLower = bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        let titleLower = windowTitle?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""

        if bundleLower.contains("jp.solutus.skydiveremote") ||
            bundleLower.contains("skydiveremote") ||
            bundleLower.contains("skydive-remote") {
            return true
        }
        if appLower.contains("skydive remote") ||
            appLower.contains("skydive-mac-host") ||
            appLower == "skydiveremote" {
            return true
        }
        if titleLower.contains("skydive remote セットアップ") {
            return true
        }
        return false
    }

    /// Returns `true` ONLY for genuine OpenAI Skydive (`com.openai.sky.dive` / `Skydive.app`)
    /// or OpenAI ChatGPT desktop processes hosting Skydive (`com.openai.chat`), never `Skydive Remote`.
    public static func isOpenAISkydiveApp(
        appName: String,
        bundleIdentifier: String?
    ) -> Bool {
        if isSkydiveRemoteSelf(appName: appName, bundleIdentifier: bundleIdentifier) {
            return false
        }
        let appLower = appName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let bundleLower = bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""

        if bundleLower == "com.openai.sky.dive" ||
            bundleLower.hasPrefix("com.openai.sky") ||
            bundleLower.contains("com.openai.chat") {
            return true
        }
        if appLower == "skydive" || appLower == "chatgpt" {
            return true
        }
        return false
    }

    public static func isAntigravityApp(
        appName: String,
        bundleIdentifier: String?,
        windowTitle: String? = nil
    ) -> Bool {
        let appLower = appName.lowercased()
        let bundleLower = bundleIdentifier?.lowercased() ?? ""
        let titleLower = windowTitle?.lowercased() ?? ""
        return bundleLower.contains("antigravity") ||
            appLower.contains("antigravity") ||
            titleLower.contains("antigravity")
    }

    public static func classify(snapshot: FrontmostAppSnapshot) -> ActiveTargetClassification {
        let appLower = snapshot.appName.lowercased()
        let bundleLower = snapshot.bundleIdentifier.lowercased()
        let titleLower = snapshot.windowTitle.lowercased()

        // 1. Genuine OpenAI Skydive / ChatGPT (excluding Skydive Remote itself!)
        if isOpenAISkydiveApp(appName: snapshot.appName, bundleIdentifier: snapshot.bundleIdentifier) {
            let overlay: SkydiveOverlayState = snapshot.skydiveOverlayState == .hidden
                ? .activeComposer
                : snapshot.skydiveOverlayState
            return ActiveTargetClassification(
                resolvedTarget: "skydive",
                route: .skydiveAudio,
                appName: snapshot.appName.isEmpty ? "Skydive" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: snapshot.hasFocusedTextInput,
                skydiveVisible: true,
                skydiveOverlayState: overlay,
                skydiveMicState: snapshot.skydiveMicState
            )
        }

        // 2. Antigravity (check before generic text or window title words like "skydive-remote — Antigravity")
        if isAntigravityApp(
            appName: snapshot.appName,
            bundleIdentifier: snapshot.bundleIdentifier,
            windowTitle: snapshot.windowTitle
        ) {
            return ActiveTargetClassification(
                resolvedTarget: "antigravity",
                route: .textInjection,
                appName: snapshot.appName.isEmpty ? "Antigravity" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: true,
                skydiveVisible: snapshot.skydiveWindowVisible,
                skydiveOverlayState: snapshot.skydiveOverlayState,
                skydiveMicState: snapshot.skydiveMicState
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
                skydiveVisible: snapshot.skydiveWindowVisible,
                skydiveOverlayState: snapshot.skydiveOverlayState,
                skydiveMicState: snapshot.skydiveMicState
            )
        }

        // 4. Any other app (excluding Skydive Remote setup window) with an active focused text field
        if snapshot.hasFocusedTextInput &&
            !isSkydiveRemoteSelf(
                appName: snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle
            ) {
            return ActiveTargetClassification(
                resolvedTarget: "text",
                route: .textInjection,
                appName: snapshot.appName.isEmpty ? "Mac" : snapshot.appName,
                bundleIdentifier: snapshot.bundleIdentifier,
                windowTitle: snapshot.windowTitle,
                hasTextInput: true,
                skydiveVisible: snapshot.skydiveWindowVisible,
                skydiveOverlayState: snapshot.skydiveOverlayState,
                skydiveMicState: snapshot.skydiveMicState
            )
        }

        // 5. Fallback (Desktop / Finder / Skydive Remote setup / non-text app) -> Skydive voice audio
        return ActiveTargetClassification(
            resolvedTarget: "skydive",
            route: .skydiveAudio,
            appName: snapshot.appName.isEmpty ? "Desktop" : snapshot.appName,
            bundleIdentifier: snapshot.bundleIdentifier,
            windowTitle: snapshot.windowTitle,
            hasTextInput: false,
            skydiveVisible: snapshot.skydiveWindowVisible,
            skydiveOverlayState: snapshot.skydiveOverlayState,
            skydiveMicState: snapshot.skydiveMicState
        )
    }

    /// Returns true when PTT needs to summon or unmute Skydive (`⌃Space` / `⌘D`).
    /// Note: Even when the passive `"Skydive Launcher"` pill is visible on screen (`.passivePill`),
    /// or when `.activeComposer` is open with `skydiveMicState == .muted`, Skydive is NOT listening yet!
    public static func shouldAutoOpenSkydive(
        requestedTarget: VoiceTargetMode,
        snapshot: FrontmostAppSnapshot
    ) -> Bool {
        let needsActivation: Bool
        switch snapshot.skydiveOverlayState {
        case .hidden, .passivePill:
            needsActivation = (snapshot.skydiveMicState != .unmuted)
        case .activeComposer:
            needsActivation = (snapshot.skydiveMicState == .muted)
        }

        guard needsActivation else { return false }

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
