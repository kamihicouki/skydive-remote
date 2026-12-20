import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import SkydiveAnnotationCore

/// Dedicated controller for OpenAI Skydive (`com.openai.sky.dive` / `/Users/d/.codex/skydive/Skydive.app`).
final class SkydiveController {
    struct LiveState {
        let app: NSRunningApplication?
        let pid: pid_t
        let launcherBounds: CGRect?
        let overlayState: SkydiveOverlayState
        let micState: SkydiveMicState
        let micButton: AXUIElement?
        let stopButton: AXUIElement?
        let closeButton: AXUIElement?
        let textField: AXUIElement?
        let isTextFieldFocused: Bool
    }

    struct VoiceActivationResult {
        let isUnmutedOrTriggered: Bool
        let toggledBySession: Bool
        let postMicState: SkydiveMicState
    }

    private let selfPID: pid_t = ProcessInfo.processInfo.processIdentifier

    // MARK: - Live State Inspection

    func inspectLiveState() -> LiveState {
        let skydiveApp = findOpenAISkydiveApplication()
        let windowInfo = findSkydiveLauncherWindow(expectedPid: skydiveApp?.processIdentifier)
        let pid = skydiveApp?.processIdentifier ?? windowInfo.pid

        guard pid > 0 else {
            return LiveState(
                app: nil,
                pid: 0,
                launcherBounds: nil,
                overlayState: .hidden,
                micState: .muted,
                micButton: nil,
                stopButton: nil,
                closeButton: nil,
                textField: nil,
                isTextFieldFocused: false
            )
        }

        let axScan = scanAccessibilityTree(pid: pid)
        let hasWindow = (windowInfo.bounds != nil) || axScan.hasAnyWindow

        let overlayState: SkydiveOverlayState
        if !hasWindow {
            overlayState = .hidden
        } else if axScan.stopButton != nil ||
                    axScan.closeButton != nil ||
                    axScan.isTextFieldFocused ||
                    axScan.explicitMicState != nil ||
                    (skydiveApp?.isActive == true) {
            overlayState = .activeComposer
        } else {
            overlayState = .passivePill
        }

        let resolvedMicState: SkydiveMicState
        if let explicit = axScan.explicitMicState {
            resolvedMicState = explicit
        } else if overlayState == .hidden || overlayState == .passivePill {
            resolvedMicState = .muted
        } else {
            resolvedMicState = .unknown
        }

        return LiveState(
            app: skydiveApp,
            pid: pid,
            launcherBounds: windowInfo.bounds,
            overlayState: overlayState,
            micState: resolvedMicState,
            micButton: axScan.micButton ?? axScan.genericMicButton,
            stopButton: axScan.stopButton,
            closeButton: axScan.closeButton,
            textField: axScan.textField,
            isTextFieldFocused: axScan.isTextFieldFocused
        )
    }

    // MARK: - Live Voice PTT Control (BlackHole + Unmute/Mute)

    @discardableResult
    func ensureUnmutedForLiveVoice(notifyAnnotation: (() -> Void)? = nil) -> VoiceActivationResult {
        var state = inspectLiveState()

        if state.micState == .unmuted {
            print("[SkydiveCtrl] Skydive は既にマイク ON (unmuted) 状態です")
            return VoiceActivationResult(
                isUnmutedOrTriggered: true,
                toggledBySession: false,
                postMicState: .unmuted
            )
        }

        // 1. Summon Skydive if hidden or not running
        if state.overlayState == .hidden {
            if state.app == nil {
                launchSkydiveAppIfInstalled()
                usleep(220_000)
            }
            notifyAnnotation?()
            ShortcutInjector.perform(.toggleSkydive)
            usleep(170_000)
            state = inspectLiveState()
            if state.micState == .unmuted {
                print("[SkydiveCtrl] ⌃Space 起動で Skydive がマイク ON になりました")
                return VoiceActivationResult(
                    isUnmutedOrTriggered: true,
                    toggledBySession: true,
                    postMicState: .unmuted
                )
            }
        }

        // 2. Tier 1: Direct Accessibility press on the microphone button (zero focus steal, zero ⌘D collision)
        if let micBtn = state.micButton {
            if AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                usleep(95_000)
                let after = inspectLiveState()
                if after.micState == .unmuted {
                    print("[SkydiveCtrl] AXPress で Skydive マイクを ON (Unmute) に切替完了")
                    return VoiceActivationResult(
                        isUnmutedOrTriggered: true,
                        toggledBySession: true,
                        postMicState: .unmuted
                    )
                }
            }
        }

        // 3. Tier 2: Bring main Skydive app (`com.openai.sky.dive`) to focus, then try AXPress / ⌃Space
        if let app = state.app, !app.isActive {
            _ = AppActivationHelper.activate(app)
            for _ in 0..<8 {
                if NSWorkspace.shared.frontmostApplication?.processIdentifier == state.pid {
                    break
                }
                usleep(25_000)
            }
            state = inspectLiveState()
            if state.micState == .unmuted {
                print("[SkydiveCtrl] Skydive 前面化後にマイク ON を確認")
                return VoiceActivationResult(
                    isUnmutedOrTriggered: true,
                    toggledBySession: false,
                    postMicState: .unmuted
                )
            }
            if let activeMicBtn = state.micButton,
               AXUIElementPerformAction(activeMicBtn, kAXPressAction as CFString) == .success {
                usleep(95_000)
                let after = inspectLiveState()
                if after.micState == .unmuted {
                    print("[SkydiveCtrl] Skydive 前面化後の AXPress でマイクを ON に切替完了")
                    return VoiceActivationResult(
                        isUnmutedOrTriggered: true,
                        toggledBySession: true,
                        postMicState: .unmuted
                    )
                }
            }
        }

        if state.overlayState == .passivePill {
            notifyAnnotation?()
            ShortcutInjector.perform(.toggleSkydive)
            usleep(150_000)
            state = inspectLiveState()
            if state.micState == .unmuted {
                print("[SkydiveCtrl] ピル展開 (⌃Space) により Skydive マイク ON を確認")
                return VoiceActivationResult(
                    isUnmutedOrTriggered: true,
                    toggledBySession: true,
                    postMicState: .unmuted
                )
            }
            if let expandedMicBtn = state.micButton,
               AXUIElementPerformAction(expandedMicBtn, kAXPressAction as CFString) == .success {
                usleep(90_000)
                let after = inspectLiveState()
                if after.micState == .unmuted {
                    print("[SkydiveCtrl] ピル展開後の AXPress で Skydive マイクを ON に切替完了")
                    return VoiceActivationResult(
                        isUnmutedOrTriggered: true,
                        toggledBySession: true,
                        postMicState: .unmuted
                    )
                }
            }
        }

        // 4. Tier 3: Single-fire verified Command + D targeted to Skydive
        if sendSingleSafeCommandD(to: state, desiredState: .unmuted) {
            let after = inspectLiveState()
            if after.micState == .unmuted || state.launcherBounds == nil {
                print("[SkydiveCtrl] Command + D で Skydive マイク切替を実行完了 (postMicState=\(after.micState.rawValue))")
                return VoiceActivationResult(
                    isUnmutedOrTriggered: true,
                    toggledBySession: true,
                    postMicState: after.micState
                )
            }
            // If AX explicitly still says muted even after Cmd+D, fall through to pixel click
            state = after
        }

        // 5. Tier 4: Pixel-verified click on passive pill's right-hand mic icon when AX tree is unavailable
        if let bounds = state.launcherBounds {
            let micPoint = SkydiveLauncherGeometry.micButtonPoint(in: bounds)
            clickScreenPointPreservingCursor(micPoint)
            usleep(90_000)
            let after = inspectLiveState()
            print("[SkydiveCtrl] ピル右端マイク座標クリックフォールバック実行 (postMicState=\(after.micState.rawValue))")
            return VoiceActivationResult(
                isUnmutedOrTriggered: true,
                toggledBySession: true,
                postMicState: after.micState
            )
        }

        return VoiceActivationResult(
            isUnmutedOrTriggered: false,
            toggledBySession: false,
            postMicState: state.micState
        )
    }

    func muteAfterLiveVoice(toggledBySession: Bool) {
        let state = inspectLiveState()
        guard state.overlayState.isVisible else { return }

        switch state.micState {
        case .muted:
            return

        case .unmuted:
            if let micBtn = state.micButton,
               AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                usleep(85_000)
                let after = inspectLiveState()
                if after.micState != .unmuted {
                    print("[SkydiveCtrl] PTT終了: AXPress で Skydive マイクを自動ミュートしました")
                    return
                }
            }
            if sendSingleSafeCommandD(to: state, desiredState: .muted) {
                print("[SkydiveCtrl] PTT終了: Command + D で Skydive マイクを自動ミュートしました")
            }

        case .unknown:
            guard toggledBySession else { return }
            if let micBtn = state.micButton,
               AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
                print("[SkydiveCtrl] PTT終了: AXPress で Skydive マイクを復元トグルしました")
                return
            }
            _ = sendSingleSafeCommandD(to: state, desiredState: .muted)
        }
    }

    func toggleMicrophoneManually(notifyAnnotation: (() -> Void)? = nil) {
        var state = inspectLiveState()
        if state.overlayState == .hidden {
            notifyAnnotation?()
            ShortcutInjector.perform(.toggleSkydive)
            usleep(160_000)
            state = inspectLiveState()
        }
        if let micBtn = state.micButton,
           AXUIElementPerformAction(micBtn, kAXPressAction as CFString) == .success {
            print("[SkydiveCtrl] 手動マイク切替: AXPress を実行しました (prev=\(state.micState.rawValue))")
            return
        }
        let targetDesired: SkydiveMicState? = switch state.micState {
        case .muted: .unmuted
        case .unmuted: .muted
        case .unknown: nil
        }
        _ = sendSingleSafeCommandD(to: state, desiredState: targetDesired)
    }

    // MARK: - Text Dictation into Skydive ("Control computer")

    func injectTextIntoSkydive(
        _ text: String,
        submitWithReturn: Bool,
        notifyAnnotation: (() -> Void)? = nil
    ) {
        guard !text.isEmpty else { return }
        var state = inspectLiveState()

        if state.overlayState == .hidden {
            if state.app == nil {
                launchSkydiveAppIfInstalled()
                usleep(220_000)
            }
            notifyAnnotation?()
            ShortcutInjector.perform(.toggleSkydive)
            usleep(170_000)
            state = inspectLiveState()
        }

        if state.micState == .unmuted {
            if let micBtn = state.micButton {
                _ = AXUIElementPerformAction(micBtn, kAXPressAction as CFString)
                usleep(75_000)
                state = inspectLiveState()
            } else {
                _ = sendSingleSafeCommandD(to: state, desiredState: .muted)
                state = inspectLiveState()
            }
        }

        if let app = state.app {
            _ = AppActivationHelper.activate(app)
            usleep(45_000)
        }

        var focused = state.isTextFieldFocused
        if !focused, let tf = state.textField {
            _ = AXUIElementSetAttributeValue(tf, kAXFocusedAttribute as CFString, kCFBooleanTrue)
            _ = AXUIElementPerformAction(tf, kAXPressAction as CFString)
            usleep(65_000)
            focused = inspectLiveState().isTextFieldFocused
        }

        if !focused {
            if let bounds = state.launcherBounds {
                let tfPoint = SkydiveLauncherGeometry.textFieldPoint(in: bounds)
                clickScreenPointPreservingCursor(tfPoint)
                usleep(105_000)
            } else if state.overlayState == .passivePill {
                notifyAnnotation?()
                ShortcutInjector.perform(.toggleSkydive)
                usleep(150_000)
            }
        }

        RemoteInputInjector.typeText(text, submitWithReturn: submitWithReturn)
        print("[SkydiveCtrl] Skydive 'Control computer' へテキスト入力完了 (chars=\(text.count), submit=\(submitWithReturn))")
    }

    // MARK: - Stop Skydive (`Stop Skydive · ⇧⌘.`)

    func stopSkydiveSession() {
        let state = inspectLiveState()
        if let stopBtn = state.stopButton,
           AXUIElementPerformAction(stopBtn, kAXPressAction as CFString) == .success {
            print("[SkydiveCtrl] AXPress('Stop Skydive') でセッションを停止しました")
            return
        }

        ShortcutInjector.postStopSkydiveShortcutOnly(targetPid: state.pid > 0 ? state.pid : nil)

        if !state.isTextFieldFocused {
            DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.06) {
                ShortcutInjector.postKeyStroke(keyCode: 53, flags: [])
                DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.08) {
                    ShortcutInjector.postKeyStroke(keyCode: 53, flags: [])
                }
            }
        }
    }

    // MARK: - Private Helpers

    private func findOpenAISkydiveApplication() -> NSRunningApplication? {
        let apps = NSWorkspace.shared.runningApplications.filter { app in
            guard app.processIdentifier != selfPID else { return false }
            let name = app.localizedName ?? ""
            if VoiceTargetClassifier.isSkydiveRemoteSelf(appName: name, bundleIdentifier: app.bundleIdentifier) {
                return false
            }
            if VoiceTargetClassifier.isSkydiveHelperProcess(appName: name, bundleIdentifier: app.bundleIdentifier) {
                return false
            }
            return true
        }

        // Pass 1: Strict exact bundle identifier match for main interactive Skydive app
        let exactMatches = apps.filter { ($0.bundleIdentifier?.lowercased() ?? "") == "com.openai.sky.dive" }
        if let regularExact = exactMatches.first(where: { $0.activationPolicy == .regular }) {
            return regularExact
        }
        if let anyExact = exactMatches.first {
            return anyExact
        }

        // Pass 2: Prefix match excluding .agent / helper processes (already filtered above)
        let prefixMatches = apps.filter { ($0.bundleIdentifier?.lowercased() ?? "").hasPrefix("com.openai.sky") }
        if let regularPrefix = prefixMatches.first(where: { $0.activationPolicy == .regular }) {
            return regularPrefix
        }
        if let anyPrefix = prefixMatches.first {
            return anyPrefix
        }

        // Pass 3: Exact display name "Skydive"
        if let byName = apps.first(where: {
            ($0.localizedName ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == "skydive"
        }) {
            return byName
        }

        // Pass 4: ChatGPT desktop fallback
        return apps.first(where: { ($0.bundleIdentifier?.lowercased() ?? "").contains("com.openai.chat") })
    }

    private func findSkydiveLauncherWindow(expectedPid: pid_t?) -> (pid: pid_t, bounds: CGRect?) {
        guard let infoList = CGWindowListCopyWindowInfo(
            [.optionOnScreenOnly, .excludeDesktopElements],
            kCGNullWindowID
        ) as? [[String: Any]] else {
            return (expectedPid ?? 0, nil)
        }

        var bestBounds: CGRect?
        var matchedPid: pid_t = expectedPid ?? 0

        for info in infoList {
            let ownerPid = (info[kCGWindowOwnerPID as String] as? NSNumber)?.int32Value ?? 0
            guard ownerPid != selfPID, ownerPid > 0 else { continue }

            let ownerName = (info[kCGWindowOwnerName as String] as? String) ?? ""
            let title = (info[kCGWindowName as String] as? String) ?? ""
            guard !VoiceTargetClassifier.isSkydiveRemoteSelf(
                appName: ownerName,
                bundleIdentifier: nil,
                windowTitle: title
            ) else {
                continue
            }

            let ownerLower = ownerName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let isTargetOwner: Bool
            if let expected = expectedPid, expected > 0 {
                isTargetOwner = (ownerPid == expected) || (ownerLower == "skydive")
            } else {
                isTargetOwner = (ownerLower == "skydive" || ownerLower == "chatgpt")
            }
            guard isTargetOwner else { continue }

            let alpha = (info[kCGWindowAlpha as String] as? NSNumber)?.doubleValue ?? 1.0
            let layer = (info[kCGWindowLayer as String] as? NSNumber)?.intValue ?? 0
            guard alpha > 0.05, layer >= 0 else { continue }

            let titleLower = title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if titleLower == "skydive composer backdrop" {
                continue
            }

            guard let rawBounds = info[kCGWindowBounds as String],
                  CFGetTypeID(rawBounds as CFTypeRef) == CFDictionaryGetTypeID(),
                  let rect = CGRect(dictionaryRepresentation: rawBounds as! CFDictionary),
                  rect.width >= 160,
                  rect.height >= 32 else {
                continue
            }

            if titleLower == "skydive launcher" {
                return (ownerPid, rect)
            }
            if rect.width <= 900 && rect.height <= 360 && bestBounds == nil {
                bestBounds = rect
                matchedPid = ownerPid
            }
        }

        return (matchedPid, bestBounds)
    }

    private struct AXScanSummary {
        var hasAnyWindow: Bool = false
        var explicitMicState: SkydiveMicState? = nil
        var micButton: AXUIElement? = nil
        var genericMicButton: AXUIElement? = nil
        var stopButton: AXUIElement? = nil
        var closeButton: AXUIElement? = nil
        var textField: AXUIElement? = nil
        var textFieldScore: Int = 0
        var isTextFieldFocused: Bool = false
    }

    private func scanAccessibilityTree(pid: pid_t) -> AXScanSummary {
        var summary = AXScanSummary()
        guard AXIsProcessTrusted(), pid > 0 else { return summary }

        let appElement = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(appElement, 0.12)

        var roots: [AXUIElement] = []
        if let wins = copyAXElementArray(appElement, attribute: kAXWindowsAttribute as String) {
            roots.append(contentsOf: wins)
        }
        if let children = copyAXElementArray(appElement, attribute: kAXChildrenAttribute as String) {
            for child in children where !roots.contains(where: { CFEqual($0, child) }) {
                roots.append(child)
            }
        }
        guard !roots.isEmpty else { return summary }

        var queue: [(element: AXUIElement, depth: Int)] = roots.map { ($0, 0) }
        var visited = 0
        let maxVisited = 160
        let maxDepth = 9

        while !queue.isEmpty && visited < maxVisited {
            let (el, depth) = queue.removeFirst()
            visited += 1

            let role = copyAXString(el, attribute: kAXRoleAttribute as String) ?? ""
            if role == (kAXWindowRole as String) || role == "AXPanel" {
                summary.hasAnyWindow = true
            }

            let isButtonRole = (role == (kAXButtonRole as String) || role == "AXCheckBox" || role == "AXRadioButton")
            let labels = collectAXLabels(el, includeImmediateChildLabels: isButtonRole)

            if isButtonRole {
                if let micState = SkydiveAccessibilityParser.classifyMicButton(labels: labels) {
                    summary.explicitMicState = micState
                    summary.micButton = el
                } else if SkydiveAccessibilityParser.isStopSkydiveButton(labels: labels) {
                    summary.stopButton = el
                } else if SkydiveAccessibilityParser.isCloseButton(labels: labels) {
                    summary.closeButton = el
                } else if summary.genericMicButton == nil &&
                            SkydiveAccessibilityParser.isGenericMicTrigger(labels: labels) {
                    summary.genericMicButton = el
                }
            } else {
                let tfScore = SkydiveAccessibilityParser.scoreControlComputerTextField(role: role, labels: labels)
                if tfScore > 0 {
                    let isFocused = (copyAXBool(el, attribute: kAXFocusedAttribute as String) == true)
                    if isFocused {
                        summary.textField = el
                        summary.textFieldScore = max(tfScore, summary.textFieldScore)
                        summary.isTextFieldFocused = true
                    } else if tfScore > summary.textFieldScore && !summary.isTextFieldFocused {
                        summary.textField = el
                        summary.textFieldScore = tfScore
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

    private func collectAXLabels(_ element: AXUIElement, includeImmediateChildLabels: Bool = false) -> [String] {
        let attrs = [
            kAXDescriptionAttribute as String,
            kAXTitleAttribute as String,
            kAXHelpAttribute as String,
            kAXPlaceholderValueAttribute as String,
            kAXIdentifierAttribute as String
        ]
        var values: [String] = []
        values.reserveCapacity(includeImmediateChildLabels ? 10 : attrs.count)
        for attr in attrs {
            if let str = copyAXString(element, attribute: attr), !str.isEmpty {
                values.append(str)
            }
        }
        if includeImmediateChildLabels,
           let kids = copyAXElementArray(element, attribute: kAXChildrenAttribute as String) {
            for kid in kids.prefix(4) {
                for attr in [
                    kAXDescriptionAttribute as String,
                    kAXTitleAttribute as String,
                    kAXHelpAttribute as String,
                    kAXValueAttribute as String
                ] {
                    if let str = copyAXString(kid, attribute: attr), !str.isEmpty {
                        values.append(str)
                    }
                }
            }
        }
        return values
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

    private func copyAXElementArray(_ element: AXUIElement, attribute: String) -> [AXUIElement]? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &ref) == .success,
              let arr = ref as? [AXUIElement] else {
            return nil
        }
        return arr
    }

    @discardableResult
    private func sendSingleSafeCommandD(to state: LiveState, desiredState: SkydiveMicState?) -> Bool {
        guard state.pid > 0 else { return false }

        ShortcutInjector.postKeyStrokeToPid(state.pid, keyCode: 2, flags: .maskCommand)
        usleep(85_000)

        let afterPid = inspectLiveState()
        if let desired = desiredState, afterPid.micState == desired {
            return true
        }
        if state.micState != .unknown && afterPid.micState != .unknown && afterPid.micState != state.micState {
            return true
        }

        if let app = state.app {
            _ = AppActivationHelper.activate(app)
            for _ in 0..<4 {
                if NSWorkspace.shared.frontmostApplication?.processIdentifier == state.pid {
                    break
                }
                usleep(25_000)
            }
        }

        guard !ShortcutInjector.isFrontmostAntigravity() else {
            return false
        }
        if let front = NSWorkspace.shared.frontmostApplication,
           (front.processIdentifier == state.pid ||
            VoiceTargetClassifier.isOpenAISkydiveApp(
                appName: front.localizedName ?? "",
                bundleIdentifier: front.bundleIdentifier
            )) {
            ShortcutInjector.postKeyStroke(keyCode: 2, flags: .maskCommand)
            usleep(85_000)
            return true
        }

        return state.micState == .unknown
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

    private func launchSkydiveAppIfInstalled() {
        let home = FileManager.default.homeDirectoryForCurrentUser.path
        let candidatePaths = [
            "\(home)/.codex/skydive/Skydive.app",
            "/Applications/Skydive.app"
        ]
        for path in candidatePaths where FileManager.default.fileExists(atPath: path) {
            let task = Process()
            task.executableURL = URL(fileURLWithPath: "/usr/bin/open")
            task.arguments = [path]
            try? task.run()
            print("[SkydiveCtrl] Skydive.app を起動しました: \(path)")
            return
        }
    }
}
