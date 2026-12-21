import XCTest
import CoreGraphics
@testable import SkydiveAnnotationCore

final class VoiceTargetRoutingTests: XCTestCase {
    func testWireValueParsingDefaultsToSkydiveForBackwardCompatibility() {
        XCTAssertEqual(VoiceTargetMode.from(wireValue: nil), .skydive)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: ""), .skydive)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "auto"), .auto)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "SKYDIVE"), .skydive)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "antigravity"), .antigravity)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "agy"), .antigravity)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "gemini"), .gemini)
        XCTAssertEqual(VoiceTargetMode.from(wireValue: "unknown"), .skydive)
    }

    func testClassifiesDedicatedOpenAISkydiveProcessAndExcludesSkydiveRemoteSelf() {
        XCTAssertTrue(VoiceTargetClassifier.isOpenAISkydiveApp(
            appName: "Skydive",
            bundleIdentifier: "com.openai.sky.dive"
        ))
        XCTAssertFalse(VoiceTargetClassifier.isOpenAISkydiveApp(
            appName: "Skydive Remote",
            bundleIdentifier: "jp.solutus.skydiveremote.machost"
        ))
        XCTAssertTrue(VoiceTargetClassifier.isSkydiveRemoteSelf(
            appName: "Skydive Remote",
            bundleIdentifier: "jp.solutus.skydiveremote.machost",
            windowTitle: "Skydive Remote セットアップ"
        ))

        let skydiveSnapshot = FrontmostAppSnapshot(
            appName: "Skydive",
            bundleIdentifier: "com.openai.sky.dive",
            windowTitle: "Skydive Launcher",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true,
            skydiveOverlayState: .activeComposer,
            skydiveMicState: .unmuted
        )
        let result = VoiceTargetClassifier.classify(snapshot: skydiveSnapshot)
        XCTAssertEqual(result.resolvedTarget, "skydive")
        XCTAssertEqual(result.route, .skydiveAudio)
        XCTAssertTrue(result.skydiveVisible)
        XCTAssertEqual(result.skydiveOverlayState, .activeComposer)
        XCTAssertEqual(result.skydiveMicState, .unmuted)
    }

    func testSkydiveRemoteSetupWindowWithTextFocusDoesNotHijackToTextInjection() {
        let selfSnapshot = FrontmostAppSnapshot(
            appName: "Skydive Remote",
            bundleIdentifier: "jp.solutus.skydiveremote.machost",
            windowTitle: "Skydive Remote セットアップ",
            hasFocusedTextInput: true,
            skydiveWindowVisible: false,
            skydiveOverlayState: .hidden,
            skydiveMicState: .muted
        )
        let result = VoiceTargetClassifier.classify(snapshot: selfSnapshot)
        XCTAssertEqual(result.resolvedTarget, "skydive")
        XCTAssertEqual(result.route, .skydiveAudio)
        XCTAssertFalse(result.skydiveVisible)
    }

    func testClassifiesAntigravityAsTextInjectionEvenWhenProjectTitleContainsSkydiveRemote() {
        let snapshot = FrontmostAppSnapshot(
            appName: "Antigravity",
            bundleIdentifier: "com.google.antigravity",
            windowTitle: "skydive-remote — Antigravity",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true,
            skydiveOverlayState: .passivePill,
            skydiveMicState: .muted
        )
        let result = VoiceTargetClassifier.classify(snapshot: snapshot)
        XCTAssertEqual(result.resolvedTarget, "antigravity")
        XCTAssertEqual(result.route, .textInjection)
        XCTAssertTrue(result.hasTextInput)
    }

    func testClassifiesChromeGeminiTabAsGeminiAudioByTitleOrURL() {
        let titleSnapshot = FrontmostAppSnapshot(
            appName: "Google Chrome",
            bundleIdentifier: "com.google.Chrome",
            windowTitle: "Google Gemini - Google Chrome",
            hasFocusedTextInput: true,
            skydiveWindowVisible: false
        )
        let titleResult = VoiceTargetClassifier.classify(snapshot: titleSnapshot)
        XCTAssertEqual(titleResult.resolvedTarget, "gemini")
        XCTAssertEqual(titleResult.route, .geminiAudio)

        let urlSnapshot = FrontmostAppSnapshot(
            appName: "Google Chrome",
            bundleIdentifier: "com.google.Chrome",
            windowTitle: "Pixel 8 音声設定の確認 - Google Chrome",
            hasFocusedTextInput: false,
            skydiveWindowVisible: false,
            browserURL: "https://gemini.google.com/app/123456"
        )
        let urlResult = VoiceTargetClassifier.classify(snapshot: urlSnapshot)
        XCTAssertEqual(urlResult.resolvedTarget, "gemini")
        XCTAssertEqual(urlResult.route, .geminiAudio)
    }

    func testGeminiAccessibilityParserClassifiesMicAndSendButtons() {
        XCTAssertEqual(GeminiAccessibilityParser.classifyMicButton(labels: ["マイクを使用"]), .idle)
        XCTAssertEqual(GeminiAccessibilityParser.classifyMicButton(labels: ["Use microphone"]), .idle)
        XCTAssertEqual(GeminiAccessibilityParser.classifyMicButton(labels: ["マイクを停止"]), .listening)
        XCTAssertEqual(GeminiAccessibilityParser.classifyMicButton(labels: ["Stop listening"]), .listening)
        XCTAssertNil(GeminiAccessibilityParser.classifyMicButton(labels: ["Gemini Live と話す"]))
        XCTAssertNil(GeminiAccessibilityParser.classifyMicButton(labels: ["Talk Live"]))
        XCTAssertNil(GeminiAccessibilityParser.classifyMicButton(labels: ["Unmute microphone · ⌘D"]))
        XCTAssertTrue(GeminiAccessibilityParser.isSendButton(labels: ["プロンプトを送信"]))
        XCTAssertTrue(GeminiAccessibilityParser.isSendButton(labels: ["Send message"]))
        XCTAssertFalse(GeminiAccessibilityParser.isSendButton(labels: ["回答を停止"]))
    }

    func testClassifiesGenericAppWithFocusedTextFieldAsText() {
        let snapshot = FrontmostAppSnapshot(
            appName: "Slack",
            bundleIdentifier: "com.tinyspeck.slackmacgap",
            windowTitle: "#general",
            hasFocusedTextInput: true,
            skydiveWindowVisible: false
        )
        let result = VoiceTargetClassifier.classify(snapshot: snapshot)
        XCTAssertEqual(result.resolvedTarget, "text")
        XCTAssertEqual(result.route, .textInjection)
    }

    func testShouldAutoOpenSkydiveHandlesHiddenPassivePillAndMutedActiveComposer() {
        let hiddenSnapshot = FrontmostAppSnapshot(
            appName: "Finder",
            bundleIdentifier: "com.apple.finder",
            windowTitle: "",
            hasFocusedTextInput: false,
            skydiveWindowVisible: false,
            skydiveOverlayState: .hidden,
            skydiveMicState: .muted
        )
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .auto, snapshot: hiddenSnapshot))
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: hiddenSnapshot))
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .antigravity, snapshot: hiddenSnapshot))
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .gemini, snapshot: hiddenSnapshot))

        let passivePillSnapshot = FrontmostAppSnapshot(
            appName: "Finder",
            bundleIdentifier: "com.apple.finder",
            windowTitle: "",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true,
            skydiveOverlayState: .passivePill,
            skydiveMicState: .muted
        )
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: passivePillSnapshot))

        let mutedComposerSnapshot = FrontmostAppSnapshot(
            appName: "Skydive",
            bundleIdentifier: "com.openai.sky.dive",
            windowTitle: "Skydive Launcher",
            hasFocusedTextInput: true,
            skydiveWindowVisible: true,
            skydiveOverlayState: .activeComposer,
            skydiveMicState: .muted
        )
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: mutedComposerSnapshot))

        let unmutedComposerSnapshot = FrontmostAppSnapshot(
            appName: "Skydive",
            bundleIdentifier: "com.openai.sky.dive",
            windowTitle: "Skydive Launcher",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true,
            skydiveOverlayState: .activeComposer,
            skydiveMicState: .unmuted
        )
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: unmutedComposerSnapshot))
    }

    func testSkydiveAccessibilityParserDistinguishesUnmuteFromMuteAndScoresTextField() {
        XCTAssertEqual(
            SkydiveAccessibilityParser.classifyMicButton(labels: ["Unmute microphone · ⌘D"]),
            .muted
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.classifyMicButton(labels: ["mic.slash"]),
            .muted
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.classifyMicButton(labels: ["マイクのミュートを解除 · ⌘D"]),
            .muted
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.classifyMicButton(labels: ["Mute microphone · ⌘D"]),
            .unmuted
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.classifyMicButton(labels: ["マイクをミュート · ⌘D"]),
            .unmuted
        )
        XCTAssertNil(SkydiveAccessibilityParser.classifyMicButton(labels: ["Stop Skydive · ⇧⌘."]))
        XCTAssertTrue(SkydiveAccessibilityParser.isStopSkydiveButton(labels: ["Stop Skydive · ⇧⌘."]))
        XCTAssertTrue(SkydiveAccessibilityParser.isGenericMicTrigger(labels: ["Microphone"]))
        XCTAssertTrue(SkydiveAccessibilityParser.isGenericMicTrigger(labels: ["mic.fill"]))
        XCTAssertFalse(SkydiveAccessibilityParser.isGenericMicTrigger(labels: ["Stop Skydive · ⇧⌘."]))

        XCTAssertEqual(
            SkydiveAccessibilityParser.scoreControlComputerTextField(role: "AXTextField", labels: ["Control computer"]),
            2
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.scoreControlComputerTextField(role: "AXTextField", labels: []),
            1
        )
        XCTAssertEqual(
            SkydiveAccessibilityParser.scoreControlComputerTextField(role: "AXButton", labels: ["Control computer"]),
            0
        )
    }

    func testSkydiveLauncherGeometryMatchesMeasuredWindowBounds() {
        let bounds = CGRect(x: 1036, y: 3, width: 509, height: 116)
        let micPt = SkydiveLauncherGeometry.micButtonPoint(in: bounds)
        let textPt = SkydiveLauncherGeometry.textFieldPoint(in: bounds)
        XCTAssertEqual(micPt.x, 1036 + 509 * 0.681, accuracy: 0.5)
        XCTAssertEqual(micPt.y, 3 + 58, accuracy: 0.5)
        XCTAssertEqual(textPt.x, 1036 + 509 * 0.400, accuracy: 0.5)
        XCTAssertLessThan(textPt.x, micPt.x)
    }

    func testOverlayWindowClassifierExcludesSkydiveLauncherBarAndSkydiveRemoteSelf() {
        let displayBounds = CGRect(x: 0, y: 0, width: 2205, height: 999)
        let launcherBar = OverlayWindowCandidate(
            windowID: 6942, ownerPID: 67661, ownerName: "Skydive", bundleIdentifier: "com.openai.sky.dive",
            title: "Skydive Launcher", windowLayer: 104, alpha: 1.0,
            frame: CGRect(x: 1036, y: 3, width: 509, height: 116)
        )
        let backdrop = OverlayWindowCandidate(
            windowID: 6941, ownerPID: 67661, ownerName: "Skydive", bundleIdentifier: "com.openai.sky.dive",
            title: "Skydive composer backdrop", windowLayer: 104, alpha: 1.0,
            frame: CGRect(x: 1092, y: 0, width: 397, height: 167)
        )
        let selfWindow = OverlayWindowCandidate(
            windowID: 7001, ownerPID: 888, ownerName: "Skydive Remote",
            bundleIdentifier: "jp.solutus.skydiveremote.machost",
            title: "Skydive Remote セットアップ", windowLayer: 8, alpha: 1.0,
            frame: CGRect(x: 500, y: 200, width: 460, height: 590)
        )
        let realAnnotation = OverlayWindowCandidate(
            windowID: 6999, ownerPID: 67661, ownerName: "Skydive", bundleIdentifier: "com.openai.sky.dive",
            title: "Annotation Canvas", windowLayer: 105, alpha: 1.0,
            frame: CGRect(x: 300, y: 300, width: 260, height: 140)
        )

        let selected = OverlayWindowClassifier.selectOverlayWindows(
            [launcherBar, backdrop, selfWindow, realAnnotation],
            displayBounds: displayBounds,
            selfPID: 999
        )
        XCTAssertEqual(selected.map(\.windowID), [6999])
    }

    func testSkydiveHelperAgentIsExcludedFromOpenAISkydiveDetection() {
        XCTAssertTrue(
            VoiceTargetClassifier.isSkydiveHelperProcess(
                appName: "Skydive Helper",
                bundleIdentifier: "com.openai.sky.dive.agent"
            )
        )
        XCTAssertFalse(
            VoiceTargetClassifier.isOpenAISkydiveApp(
                appName: "Skydive Helper",
                bundleIdentifier: "com.openai.sky.dive.agent"
            )
        )
        XCTAssertFalse(
            VoiceTargetClassifier.isOpenAISkydiveApp(
                appName: "AutoFill (Skydive)",
                bundleIdentifier: "com.apple.SafariPlatformSupport.Helper"
            )
        )
        XCTAssertTrue(
            VoiceTargetClassifier.isOpenAISkydiveApp(
                appName: "Skydive",
                bundleIdentifier: "com.openai.sky.dive"
            )
        )
    }

    func testTextInputRoleDetection() {
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXTextField"))
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXTextArea"))
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXWebArea"))
        XCTAssertFalse(VoiceTargetClassifier.isTextInputRole("AXButton"))
        XCTAssertFalse(VoiceTargetClassifier.isTextInputRole(nil))
    }
}
