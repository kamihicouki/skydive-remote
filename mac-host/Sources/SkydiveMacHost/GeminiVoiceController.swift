import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import SkydiveAnnotationCore

/// Dedicated controller for Web Gemini (`gemini.google.com` in Chrome/Safari/Arc/Brave/Edge or Gemini PWA).
/// Directly activates/clicks Web Gemini's microphone button while Mac Host routes Pixel/Car audio via BlackHole 2ch.
final class GeminiVoiceController {
    struct LiveState {
        let app: NSRunningApplication?
        let pid: pid_t
        let micState: GeminiMicState
        let micButton: AXUIElement?
        let micButtonCenter: CGPoint?
        let sendButton: AXUIElement?
        let sendButtonCenter: CGPoint?
    }

    struct VoiceActivationResult {
        let isListeningOrTriggered: Bool
        let toggledBySession: Bool
        let postMicState: GeminiMicState
    }

    private let selfPID: pid_t = ProcessInfo.processInfo.processIdentifier
    private var lastClickedMicCenter: CGPoint?
    private var lastTargetPid: pid_t = 0

    // MARK: - Live State Inspection

    func inspectLiveState(preferredPid: pid_t? = nil) -> LiveState {
        let targetApp = resolveTargetBrowserOrGeminiApp(preferredPid: preferredPid)
        guard let app = targetApp else {
            return LiveState(
                app: nil,
                pid: 0,
                micState: .unknown,
                micButton: nil,
                micButtonCenter: nil,
                sendButton: nil,
                sendButtonCenter: nil
            )
        }

        let pid = app.processIdentifier
        let scan = scanAccessibilityTree(pid: pid)
        return LiveState(
            app: app,
            pid: pid,
            micState: scan.micState,
            micButton: scan.micButton,
            micButtonCenter: scan.micButtonCenter,
            sendButton: scan.sendButton,
            sendButtonCenter: scan.sendButtonCenter
        )
    }

    // MARK: - Start / Stop Web Gemini Voice Input

    @discardableResult
    func ensureListening(frontmostMonitor: FrontmostAppMonitor?) -> VoiceActivationResult {
        var state = inspectLiveState()
        if state.app == nil || state.app?.isActive != true {
            if frontmostMonitor?.activateTargetApp(.gemini) == true {
                usleep(140_000)
                state = inspectLiveState()
            }
        }

        guard state.pid > 0 else {
            print("[GeminiCtrl] Gemini ブラウザ/アプリが見つかりませんでした")
            return VoiceActivationResult(
                isListeningOrTriggered: false,
                toggledBySession: false,
                postMicState: .unknown
            )
        }

        lastTargetPid = state.pid

        if state.micState == .listening {
            print("[GeminiCtrl] Web Gemini は既に音声入力中 (listening) です")
            return VoiceActivationResult(
                isListeningOrTriggered: true,
                toggledBySession: false,
                postMicState: .listening
            )
        }

        if let micBtn = state.micButton {
            if let center = state.micButtonCenter {
                lastClickedMicCenter = center
            }

            // Tier 1: Direct AXPress on the Web Gemini microphone button
            if AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                usleep(130_000)
                let after = inspectLiveState(preferredPid: state.pid)
                if after.micState == .listening {
                    print("[GeminiCtrl] AXPress で Web Gemini マイクボタンを開始しました")
                    return VoiceActivationResult(
                        isListeningOrTriggered: true,
                        toggledBySession: true,
                        postMicState: .listening
                    )
                }
            }

            // Tier 2: Coordinate click on the verified AX button center (for Web Components ignoring AXPress)
            if let center = state.micButtonCenter {
                clickScreenPointPreservingCursor(center)
                usleep(130_000)
                let after = inspectLiveState(preferredPid: state.pid)
                print("[GeminiCtrl] 座標クリックで Web Gemini マイクボタンを開始しました (postState=\(after.micState.rawValue))")
                return VoiceActivationResult(
                    isListeningOrTriggered: true,
                    toggledBySession: true,
                    postMicState: after.micState
                )
            }
        }

        print("[GeminiCtrl] Web Gemini のマイクボタンを AX ツリーから検出できませんでした (pid=\(state.pid))")
        return VoiceActivationResult(
            isListeningOrTriggered: false,
            toggledBySession: false,
            postMicState: state.micState
        )
    }

    func stopListening(toggledBySession: Bool, autoSubmit: Bool) {
        let preferredPid = lastTargetPid > 0 ? lastTargetPid : nil
        let state = inspectLiveState(preferredPid: preferredPid)
        guard state.pid > 0 else { return }

        var didStop = false
        if state.micState == .listening {
            if let micBtn = state.micButton,
               AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                usleep(110_000)
                let after = inspectLiveState(preferredPid: state.pid)
                if after.micState != .listening {
                    didStop = true
                    print("[GeminiCtrl] PTT終了: AXPress で Web Gemini 音声入力を停止しました")
                }
            }
            if !didStop, let center = state.micButtonCenter ?? lastClickedMicCenter {
                clickScreenPointPreservingCursor(center)
                usleep(110_000)
                didStop = true
                print("[GeminiCtrl] PTT終了: 座標クリックで Web Gemini 音声入力を停止しました")
            }
        } else if toggledBySession, state.micState == .unknown {
            if let micBtn = state.micButton,
               AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                usleep(110_000)
                didStop = true
                print("[GeminiCtrl] PTT終了: AXPress で Web Gemini マイクを復元トグルしました")
            } else if let center = state.micButtonCenter ?? lastClickedMicCenter {
                clickScreenPointPreservingCursor(center)
                usleep(110_000)
                didStop = true
                print("[GeminiCtrl] PTT終了: 保存座標クリックで Web Gemini マイクを復元トグルしました")
            }
        }

        if autoSubmit && (didStop || toggledBySession) {
            // Allow browser Web Speech API a brief moment to commit the final transcript into the prompt box
            usleep(260_000)
            let postState = inspectLiveState(preferredPid: state.pid)
            if let sendBtn = postState.sendButton,
               AXUIElementPerformAction(sendBtn, kAXPressAction as CFString) == .success {
                print("[GeminiCtrl] Web Gemini の送信ボタンを AXPress で実行しました")
            } else if let sendCenter = postState.sendButtonCenter {
                clickScreenPointPreservingCursor(sendCenter)
                print("[GeminiCtrl] Web Gemini の送信ボタンを座標クリックで実行しました")
            }
        }
    }

    // MARK: - Private Helpers

    private func resolveTargetBrowserOrGeminiApp(preferredPid: pid_t?) -> NSRunningApplication? {
        if let pid = preferredPid, pid > 0,
           let app = NSRunningApplication(processIdentifier: pid),
           !app.isTerminated {
            return app
        }

        if let front = NSWorkspace.shared.frontmostApplication,
           front.processIdentifier != selfPID {
            let name = front.localizedName ?? ""
            let bid = front.bundleIdentifier ?? ""
            if VoiceTargetClassifier.isBrowserOrGeminiApp(appName: name, bundleIdentifier: bid) {
                return front
            }
        }

        let runningApps = NSWorkspace.shared.runningApplications
        if let geminiApp = runningApps.first(where: { app in
            guard app.processIdentifier != selfPID else { return false }
            let name = app.localizedName?.lowercased() ?? ""
            let bid = app.bundleIdentifier?.lowercased() ?? ""
            return name.contains("gemini") || bid.contains("gemini")
        }) {
            return geminiApp
        }

        let preferredBrowsers = [
            "com.google.Chrome",
            "company.thebrowser.Browser",
            "com.apple.Safari",
            "com.brave.Browser",
            "com.microsoft.edgemac"
        ]
        for browserBid in preferredBrowsers {
            if let browser = runningApps.first(where: {
                $0.bundleIdentifier?.caseInsensitiveCompare(browserBid) == .orderedSame
            }) {
                return browser
            }
        }
        return nil
    }

    private struct AXScanSummary {
        var micState: GeminiMicState = .unknown
        var micButton: AXUIElement? = nil
        var micButtonCenter: CGPoint? = nil
        var sendButton: AXUIElement? = nil
        var sendButtonCenter: CGPoint? = nil
    }

    private func scanAccessibilityTree(pid: pid_t) -> AXScanSummary {
        var summary = AXScanSummary()
        guard AXIsProcessTrusted(), pid > 0 else { return summary }

        let appElement = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(appElement, 0.12)
        // Enable Chromium/Electron accessibility tree exposure for web content
        _ = AXUIElementSetAttributeValue(appElement, "AXEnhancedUserInterface" as CFString, kCFBooleanTrue)

        var roots: [AXUIElement] = []
        if let focusedWin = copyAXElement(appElement, attribute: kAXFocusedWindowAttribute as String) {
            roots.append(focusedWin)
        } else if let wins = copyAXElementArray(appElement, attribute: kAXWindowsAttribute as String),
                  let firstWin = wins.first {
            roots.append(firstWin)
        }
        guard !roots.isEmpty else { return summary }

        var queue: [(element: AXUIElement, depth: Int)] = roots.map { ($0, 0) }
        var visited = 0
        let maxVisited = 450
        let maxDepth = 18

        while !queue.isEmpty && visited < maxVisited {
            let (el, depth) = queue.removeFirst()
            visited += 1

            let role = copyAXString(el, attribute: kAXRoleAttribute as String) ?? ""
            let isButtonRole = (role == (kAXButtonRole as String) || role == "AXCheckBox" || role == "AXPopUpButton")

            if isButtonRole {
                let labels = collectAXLabels(el)
                if let state = GeminiAccessibilityParser.classifyMicButton(labels: labels) {
                    let center = readElementCenter(el)
                    // Prefer a listening button if found, otherwise keep the last/lowest-Y composer mic button
                    if summary.micButton == nil ||
                        state == .listening ||
                        (center != nil && (summary.micButtonCenter?.y ?? -1) < (center?.y ?? -1)) {
                        summary.micState = state
                        summary.micButton = el
                        summary.micButtonCenter = center
                    }
                } else if summary.sendButton == nil && GeminiAccessibilityParser.isSendButton(labels: labels) {
                    if copyAXBool(el, attribute: kAXEnabledAttribute as String) != false {
                        summary.sendButton = el
                        summary.sendButtonCenter = readElementCenter(el)
                    }
                }
            }

            if depth < maxDepth,
               let kids = copyAXElementArray(el, attribute: kAXChildrenAttribute as String) {
                for kid in kids {
                    queue.append((kid, depth + 1))
                }
            }
        }

        return summary
    }

    private func collectAXLabels(_ element: AXUIElement) -> [String] {
        let attrs = [
            kAXDescriptionAttribute as String,
            kAXTitleAttribute as String,
            kAXHelpAttribute as String,
            kAXValueAttribute as String,
            kAXIdentifierAttribute as String,
            "AXDOMIdentifier"
        ]
        var values: [String] = []
        values.reserveCapacity(attrs.count)
        for attr in attrs {
            if let str = copyAXString(element, attribute: attr), !str.isEmpty {
                values.append(str)
            }
        }
        return values
    }

    private func readElementCenter(_ element: AXUIElement) -> CGPoint? {
        var posRef: CFTypeRef?
        var sizeRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, kAXPositionAttribute as CFString, &posRef) == .success,
              AXUIElementCopyAttributeValue(element, kAXSizeAttribute as CFString, &sizeRef) == .success,
              let posVal = posRef,
              let sizeVal = sizeRef,
              CFGetTypeID(posVal) == AXValueGetTypeID(),
              CFGetTypeID(sizeVal) == AXValueGetTypeID() else {
            return nil
        }

        var origin = CGPoint.zero
        var size = CGSize.zero
        guard AXValueGetValue(posVal as! AXValue, .cgPoint, &origin),
              AXValueGetValue(sizeVal as! AXValue, .cgSize, &size),
              size.width > 1,
              size.height > 1 else {
            return nil
        }
        return CGPoint(x: origin.x + size.width / 2.0, y: origin.y + size.height / 2.0)
    }

    private func copyAXString(_ element: AXUIElement, attribute: String) -> String? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let str = ref as? String else {
            return nil
        }
        return str
    }

    private func copyAXBool(_ element: AXUIElement, attribute: String) -> Bool? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let num = ref as? NSNumber else {
            return nil
        }
        return num.boolValue
    }

    private func copyAXElement(_ element: AXUIElement, attribute: String) -> AXUIElement? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let obj = ref,
              CFGetTypeID(obj) == AXUIElementGetTypeID() else {
            return nil
        }
        return (obj as! AXUIElement)
    }

    private func copyAXElementArray(_ element: AXUIElement, attribute: String) -> [AXUIElement]? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let arr = ref as? [AXUIElement] else {
            return nil
        }
        return arr
    }

    private func clickScreenPointPreservingCursor(_ point: CGPoint) {
        guard let source = CGEventSource(stateID: .hidSystemState) else { return }
        let savedCursor = CGEvent(source: nil)?.location

        if let move = CGEvent(
            mouseEventSource: source,
            mouseType: .mouseMoved,
            mouseCursorPosition: point,
            mouseButton: .left
        ) {
            move.post(tap: .cghidEventTap)
            usleep(20_000)
        }

        if let down = CGEvent(
            mouseEventSource: source,
            mouseType: .leftMouseDown,
            mouseCursorPosition: point,
            mouseButton: .left
        ), let up = CGEvent(
            mouseEventSource: source,
            mouseType: .leftMouseUp,
            mouseCursorPosition: point,
            mouseButton: .left
        ) {
            down.setIntegerValueField(.mouseEventClickState, value: 1)
            up.setIntegerValueField(.mouseEventClickState, value: 1)
            down.post(tap: .cghidEventTap)
            usleep(18_000)
            up.post(tap: .cghidEventTap)
        }

        if let saved = savedCursor,
           let restoreMove = CGEvent(
            mouseEventSource: source,
            mouseType: .mouseMoved,
            mouseCursorPosition: saved,
            mouseButton: .left
           ) {
            usleep(18_000)
            restoreMove.post(tap: .cghidEventTap)
        }
    }
}
