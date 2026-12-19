import XCTest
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

    func testClassifiesChatGPTSkydiveWindow() {
        let snapshot = FrontmostAppSnapshot(
            appName: "ChatGPT",
            bundleIdentifier: "com.openai.chat",
            windowTitle: "Skydive",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true
        )
        let result = VoiceTargetClassifier.classify(snapshot: snapshot)
        XCTAssertEqual(result.resolvedTarget, "skydive")
        XCTAssertEqual(result.route, .skydiveAudio)
        XCTAssertTrue(result.skydiveVisible)
    }

    func testClassifiesAntigravityAsTextInjection() {
        let snapshot = FrontmostAppSnapshot(
            appName: "Antigravity",
            bundleIdentifier: "com.google.antigravity",
            windowTitle: "skydive-remote — Antigravity",
            hasFocusedTextInput: false,
            skydiveWindowVisible: false
        )
        let result = VoiceTargetClassifier.classify(snapshot: snapshot)
        XCTAssertEqual(result.resolvedTarget, "antigravity")
        XCTAssertEqual(result.route, .textInjection)
        XCTAssertTrue(result.hasTextInput)
    }

    func testClassifiesChromeGeminiTabAsGemini() {
        let snapshot = FrontmostAppSnapshot(
            appName: "Google Chrome",
            bundleIdentifier: "com.google.Chrome",
            windowTitle: "Google Gemini - Google Chrome",
            hasFocusedTextInput: true,
            skydiveWindowVisible: false
        )
        let result = VoiceTargetClassifier.classify(snapshot: snapshot)
        XCTAssertEqual(result.resolvedTarget, "gemini")
        XCTAssertEqual(result.route, .textInjection)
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

    func testDesktopFallbackAutoOpensSkydiveOnAutoAndSkydiveTargetsOnly() {
        let desktopSnapshot = FrontmostAppSnapshot(
            appName: "Finder",
            bundleIdentifier: "com.apple.finder",
            windowTitle: "",
            hasFocusedTextInput: false,
            skydiveWindowVisible: false
        )
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .auto, snapshot: desktopSnapshot))
        XCTAssertTrue(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: desktopSnapshot))
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .antigravity, snapshot: desktopSnapshot))
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .gemini, snapshot: desktopSnapshot))

        let visibleSkydiveSnapshot = FrontmostAppSnapshot(
            appName: "Finder",
            bundleIdentifier: "com.apple.finder",
            windowTitle: "",
            hasFocusedTextInput: false,
            skydiveWindowVisible: true
        )
        XCTAssertFalse(VoiceTargetClassifier.shouldAutoOpenSkydive(requestedTarget: .skydive, snapshot: visibleSkydiveSnapshot))
    }

    func testTextInputRoleDetection() {
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXTextField"))
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXTextArea"))
        XCTAssertTrue(VoiceTargetClassifier.isTextInputRole("AXWebArea"))
        XCTAssertFalse(VoiceTargetClassifier.isTextInputRole("AXButton"))
        XCTAssertFalse(VoiceTargetClassifier.isTextInputRole(nil))
    }
}
