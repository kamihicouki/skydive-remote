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
    case geminiAudio = "gemini_audio"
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

/// Observed microphone listening state of Web Gemini (`gemini.google.com`).
public enum GeminiMicState: String, Equatable, Sendable {
    case idle = "idle"
    case listening = "listening"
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
    public let browserURL: String

    public init(
        appName: String,
        bundleIdentifier: String,
        windowTitle: String,
        hasFocusedTextInput: Bool,
        skydiveWindowVisible: Bool,
        skydiveOverlayState: SkydiveOverlayState? = nil,
        skydiveMicState: SkydiveMicState = .unknown,
        browserURL: String = ""
    ) {
        self.appName = appName
        self.bundleIdentifier = bundleIdentifier
        self.windowTitle = windowTitle
        self.hasFocusedTextInput = hasFocusedTextInput
        let resolvedOverlay = skydiveOverlayState ?? (skydiveWindowVisible ? .activeComposer : .hidden)
        self.skydiveOverlayState = resolvedOverlay
        self.skydiveWindowVisible = skydiveWindowVisible || resolvedOverlay.isVisible
        self.skydiveMicState = skydiveMicState
        self.browserURL = browserURL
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
    /// Parses a button's AX labels (`AXDescription`, `AXTitle`, `AXHelp`, `AXIdentifier`, plus child `AXImage`)
    /// to determine whether it is Skydive's microphone toggle button (`⌘D`) and its current mute state.
    public static func classifyMicButton(labels: [String]) -> SkydiveMicState? {
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        guard !joined.isEmpty else { return nil }

        // 1. Check "unmute" / "ミュート解除" / "mic.slash" FIRST ("unmute" contains "mute"!)
        if joined.contains("unmute") ||
            joined.contains("ミュートを解除") ||
            joined.contains("ミュート解除") ||
            joined.contains("mic.slash") ||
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
    /// where the tooltip or SF Symbol child may simply say `"Microphone"`, `"mic"`, `"Speak"`, or `"マイク"`.
    public static func isGenericMicTrigger(labels: [String]) -> Bool {
        let normalized = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        guard !normalized.isEmpty else { return false }
        if isStopSkydiveButton(labels: labels) || isCloseButton(labels: labels) {
            return false
        }
        let joined = normalized.joined(separator: " | ")
        return joined.contains("microphone") ||
            joined.contains("マイク") ||
            joined.contains("speak to skydive") ||
            joined.contains("⌘d") ||
            normalized.contains(where: {
                $0 == "voice" || $0 == "speak" || $0 == "mic" || $0 == "mic.fill" || $0 == "waveform"
            })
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

    /// Scores a candidate text field inside Skydive:
    /// - `2`: Explicit match on `"Control computer"` / `"コンピュータ"` / `"Skydive"`
    /// - `1`: Generic direct text input role (`AXTextField` / `AXTextArea` / `AXSearchField` / `AXComboBox`)
    /// - `0`: Not a text input field
    public static func scoreControlComputerTextField(role: String?, labels: [String]) -> Int {
        guard let role = role, VoiceTargetClassifier.isDirectTextFieldRole(role) else {
            return 0
        }
        let joined = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
            .joined(separator: " | ")
        if joined.contains("control computer") ||
            joined.contains("コンピュータ") ||
            joined.contains("skydive") {
            return 2
        }
        return 1
    }

    public static func isControlComputerTextField(role: String?, labels: [String]) -> Bool {
        scoreControlComputerTextField(role: role, labels: labels) > 0
    }
}

/// Pixel-verified fallback coordinates within the `"Skydive Launcher"` window (`509 x 116` logical points).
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

/// Pure, unit-testable parser for Web Gemini (`gemini.google.com`) Accessibility buttons.
public enum GeminiAccessibilityParser {
    /// Classifies a browser AX button as Web Gemini's prompt microphone button (`.idle` or `.listening`).
    /// Explicitly excludes Gemini Live / camera / screen-share / file-upload buttons.
    public static func classifyMicButton(labels: [String]) -> GeminiMicState? {
        let normalized = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        guard !normalized.isEmpty else { return nil }

        let joined = normalized.joined(separator: " | ")

        // Exclude non-dictation controls (Gemini Live conversation mode, media/camera/file buttons, Skydive)
        if joined.contains("gemini live") ||
            joined.contains("live mode") ||
            joined.contains("talk live") ||
            joined.contains("ライブ") ||
            joined.contains("カメラ") ||
            joined.contains("camera") ||
            joined.contains("screen") ||
            joined.contains("画面") ||
            joined.contains("upload") ||
            joined.contains("アップロード") ||
            joined.contains("skydive") ||
            joined.contains("⌘d") {
            return nil
        }

        // 1. Active listening / stop dictation state (check BEFORE generic mic keywords)
        if joined.contains("stop listening") ||
            joined.contains("stop microphone") ||
            joined.contains("stop mic") ||
            joined.contains("stop voice") ||
            joined.contains("stop recording") ||
            joined.contains("stop dictat") ||
            joined.contains("マイクを停止") ||
            joined.contains("マイクの停止") ||
            joined.contains("音声入力を停止") ||
            joined.contains("音声入力の停止") ||
            joined.contains("録音を停止") ||
            joined.contains("録音停止") ||
            joined.contains("聞き取りを停止") ||
            normalized.contains(where: { $0 == "listening" || $0 == "聞き取り中" }) {
            return .listening
        }

        // 2. Idle microphone trigger button
        if joined.contains("use microphone") ||
            joined.contains("microphone") ||
            joined.contains("voice input") ||
            joined.contains("start voice") ||
            joined.contains("dictate") ||
            joined.contains("マイクを使用") ||
            joined.contains("音声入力") ||
            joined.contains("音声で入力") ||
            normalized.contains(where: { $0 == "マイク" || $0 == "mic" || $0 == "voice" }) {
            return .idle
        }

        return nil
    }

    /// Matches Web Gemini's submit / send prompt button.
    public static func isSendButton(labels: [String]) -> Bool {
        let normalized = labels
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        guard !normalized.isEmpty else { return false }
        let joined = normalized.joined(separator: " | ")
        if joined.contains("stop") || joined.contains("停止") || joined.contains("cancel") {
            return false
        }
        return joined.contains("send message") ||
            joined.contains("send prompt") ||
            joined.contains("プロンプトを送信") ||
            joined.contains("メッセージを送信") ||
            normalized.contains(where: { $0 == "send" || $0 == "送信" || $0 == "submit" })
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

    /// Returns `true` when the given process is a background helper/agent/XPC process
    /// (such as `Skydive Helper` / `com.openai.sky.dive.agent`) rather than the interactive UI app.
    public static func isSkydiveHelperProcess(
        appName: String,
        bundleIdentifier: String?
    ) -> Bool {
        let appLower = appName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let bundleLower = bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""

        if bundleLower.hasSuffix(".agent") ||
            bundleLower.contains(".helper") ||
            bundleLower.contains(".xpc.") ||
            bundleLower.contains("viewservice") {
            return true
        }
        if appLower.contains("helper") ||
            appLower.contains("agent") ||
            appLower.contains("viewservice") ||
            appLower.contains("autofill") {
            return true
        }
        return false
    }

    /// Returns `true` ONLY for genuine interactive OpenAI Skydive (`com.openai.sky.dive` / `Skydive.app`)
    /// or OpenAI ChatGPT desktop processes hosting Skydive (`com.openai.chat`), never `Skydive Remote`
    /// or background `Skydive Helper` (`com.openai.sky.dive.agent`).
    public static func isOpenAISkydiveApp(
        appName: String,
        bundleIdentifier: String?
    ) -> Bool {
        if isSkydiveRemoteSelf(appName: appName, bundleIdentifier: bundleIdentifier) ||
            isSkydiveHelperProcess(appName: appName, bundleIdentifier: bundleIdentifier) {
            return false
        }
        let appLower = appName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let bundleLower = bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""

        if bundleLower == "com.openai.sky.dive" ||
            bundleLower.contains("com.openai.chat") {
            return true
        }
        if bundleLower.hasPrefix("com.openai.sky") {
            return true
        }
        if appLower == "skydive" || appLower == "chatgpt" {
            return true
        }
        return false
    }

    public static func isBrowserApp(
        appName: String,
        bundleIdentifier: String?
    ) -> Bool {
        let appLower = appName.lowercased()
        let bundleLower = bundleIdentifier?.lowercased() ?? ""
        return browserBundleHints.contains(where: { bundleLower.contains($0) }) ||
            appLower.contains("chrome") ||
            appLower.contains("safari") ||
            appLower.contains("arc") ||
            appLower.contains("brave") ||
            appLower.contains("edge")
    }

    public static func isBrowserOrGeminiApp(
        appName: String,
        bundleIdentifier: String?
    ) -> Bool {
        let appLower = appName.lowercased()
        let bundleLower = bundleIdentifier?.lowercased() ?? ""
        return appLower.contains("gemini") ||
            bundleLower.contains("gemini") ||
            isBrowserApp(appName: appName, bundleIdentifier: bundleIdentifier)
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

        // 2. Antigravity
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

        // 3. Gemini (web app in browser or dedicated Gemini desktop/PWA) -> direct mic button click + BlackHole audio
        let urlLower = snapshot.browserURL.lowercased()
        let isBrowser = isBrowserApp(appName: snapshot.appName, bundleIdentifier: snapshot.bundleIdentifier)
        if appLower.contains("gemini") ||
            bundleLower.contains("gemini") ||
            (isBrowser && (titleLower.contains("gemini") || urlLower.contains("gemini.google.com"))) {
            return ActiveTargetClassification(
                resolvedTarget: "gemini",
                route: .geminiAudio,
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
