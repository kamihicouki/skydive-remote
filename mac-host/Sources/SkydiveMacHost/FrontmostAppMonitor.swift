import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import SkydiveAnnotationCore

/// Observes the macOS frontmost application, focused window title, Accessibility text-input focus,
/// and OpenAI Skydive's live overlay/microphone state, broadcasting `active_target` changes to
/// connected Android clients and activating requested target apps (`Antigravity`, `Gemini`, `Skydive`).
final class FrontmostAppMonitor {
    var onActiveTargetChanged: ((ActiveTargetClassification) -> Void)?
    var hasConnectedClients: (() -> Bool)?

    private let skydiveController: SkydiveController
    private let queue = DispatchQueue(label: "jp.solutus.skydive.frontmost", qos: .utility)
    private var pollTimer: DispatchSourceTimer?
    private var workspaceObserver: NSObjectProtocol?
    private var lastPublished: ActiveTargetClassification?
    private var isRunning = false

    init(skydiveController: SkydiveController) {
        self.skydiveController = skydiveController
    }

    func start() {
        queue.async { [weak self] in
            guard let self = self, !self.isRunning else { return }
            self.isRunning = true

            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.workspaceObserver = NSWorkspace.shared.notificationCenter.addObserver(
                    forName: NSWorkspace.didActivateApplicationNotification,
                    object: nil,
                    queue: nil
                ) { [weak self] _ in
                    self?.queue.async {
                        self?.pollAndPublishIfNeeded(force: false)
                    }
                }
            }

            let timer = DispatchSource.makeTimerSource(queue: self.queue)
            timer.schedule(deadline: .now() + .milliseconds(400), repeating: .milliseconds(1100))
            timer.setEventHandler { [weak self] in
                guard let self = self else { return }
                guard self.hasConnectedClients?() == true else { return }
                self.pollAndPublishIfNeeded(force: false)
            }
            timer.resume()
            self.pollTimer = timer
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.isRunning = false
            self.pollTimer?.cancel()
            self.pollTimer = nil
            DispatchQueue.main.async { [weak self] in
                if let observer = self?.workspaceObserver {
                    NSWorkspace.shared.notificationCenter.removeObserver(observer)
                    self?.workspaceObserver = nil
                }
            }
        }
    }

    func publishCurrentImmediately() {
        queue.async { [weak self] in
            self?.pollAndPublishIfNeeded(force: true)
        }
    }

    func currentSnapshot() -> FrontmostAppSnapshot {
        let frontApp = NSWorkspace.shared.frontmostApplication
        let appName = frontApp?.localizedName ?? ""
        let bundleId = frontApp?.bundleIdentifier ?? ""
        let pid = frontApp?.processIdentifier ?? 0

        let isBrowser = VoiceTargetClassifier.isBrowserApp(appName: appName, bundleIdentifier: bundleId)
        let axInfo = readAccessibilityFocus(frontPid: pid, inspectBrowserURL: isBrowser)
        let skydiveState = skydiveController.inspectLiveState()

        return FrontmostAppSnapshot(
            appName: appName,
            bundleIdentifier: bundleId,
            windowTitle: axInfo.windowTitle,
            hasFocusedTextInput: axInfo.hasTextInput,
            skydiveWindowVisible: skydiveState.overlayState.isVisible,
            skydiveOverlayState: skydiveState.overlayState,
            skydiveMicState: skydiveState.micState,
            browserURL: axInfo.browserURL
        )
    }

    /// Brings the requested target application to the front if not already frontmost.
    /// Returns `true` if an application activation switch was initiated (caller should wait briefly).
    @discardableResult
    func activateTargetApp(_ target: VoiceTargetMode) -> Bool {
        let frontBundle = NSWorkspace.shared.frontmostApplication?.bundleIdentifier?.lowercased() ?? ""
        let frontName = NSWorkspace.shared.frontmostApplication?.localizedName?.lowercased() ?? ""

        switch target {
        case .auto:
            return false

        case .skydive:
            let state = skydiveController.inspectLiveState()
            if state.overlayState == .hidden {
                ShortcutInjector.perform(.toggleSkydive)
                return true
            }
            if let app = state.app, !app.isActive {
                return AppActivationHelper.activate(app)
            }
            return false

        case .antigravity:
            if frontName.contains("antigravity") || frontBundle.contains("antigravity") {
                return false
            }
            if let running = NSWorkspace.shared.runningApplications.first(where: { app in
                let name = app.localizedName?.lowercased() ?? ""
                let bid = app.bundleIdentifier?.lowercased() ?? ""
                return name.contains("antigravity") || bid.contains("antigravity")
            }) {
                let ok = AppActivationHelper.activate(running)
                print("[TargetRouter] Antigravity を前面化しました (activated=\(ok))")
                return ok
            }
            let launchTask = Process()
            launchTask.executableURL = URL(fileURLWithPath: "/usr/bin/open")
            launchTask.arguments = ["-a", "Antigravity"]
            try? launchTask.run()
            print("[TargetRouter] Antigravity の起動を試行しました")
            return true

        case .gemini:
            let snapshot = currentSnapshot()
            if VoiceTargetClassifier.classify(snapshot: snapshot).resolvedTarget == "gemini" {
                return false
            }
            let runningApps = NSWorkspace.shared.runningApplications
            if let geminiApp = runningApps.first(where: { app in
                let name = app.localizedName?.lowercased() ?? ""
                let bid = app.bundleIdentifier?.lowercased() ?? ""
                return name.contains("gemini") || bid.contains("gemini")
            }) {
                let ok = AppActivationHelper.activate(geminiApp)
                print("[TargetRouter] Gemini アプリを前面化しました (activated=\(ok))")
                return ok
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
                    let ok = AppActivationHelper.activate(browser)
                    print("[TargetRouter] ブラウザ (\(browser.localizedName ?? browserBid)) を前面化しました (activated=\(ok))")
                    return ok
                }
            }
            return false
        }
    }

    // MARK: - Private Helpers

    private func pollAndPublishIfNeeded(force: Bool) {
        let snapshot = currentSnapshot()
        let classified = VoiceTargetClassifier.classify(snapshot: snapshot)
        if force || classified != lastPublished {
            lastPublished = classified
            onActiveTargetChanged?(classified)
        }
    }

    private func readAccessibilityFocus(
        frontPid: pid_t,
        inspectBrowserURL: Bool
    ) -> (windowTitle: String, hasTextInput: Bool, browserURL: String) {
        guard AXIsProcessTrusted() else {
            return ("", false, "")
        }

        let systemWide = AXUIElementCreateSystemWide()
        AXUIElementSetMessagingTimeout(systemWide, 0.10)
        var focusedRef: CFTypeRef?
        var hasTextInput = false

        if AXUIElementCopyAttributeValue(
            systemWide,
            kAXFocusedUIElementAttribute as CFString,
            &focusedRef
        ) == .success, let focusedObj = focusedRef {
            let element = focusedObj as! AXUIElement
            var roleRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(element, kAXRoleAttribute as CFString, &roleRef) == .success,
               let role = roleRef as? String {
                hasTextInput = VoiceTargetClassifier.isTextInputRole(role)
            }
        }

        var windowTitle = ""
        var browserURL = ""
        if frontPid > 0 {
            let appElement = AXUIElementCreateApplication(frontPid)
            AXUIElementSetMessagingTimeout(appElement, 0.10)
            var winRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(
                appElement,
                kAXFocusedWindowAttribute as CFString,
                &winRef
            ) == .success, let winObj = winRef {
                let winElement = winObj as! AXUIElement
                var titleRef: CFTypeRef?
                if AXUIElementCopyAttributeValue(
                    winElement,
                    kAXTitleAttribute as CFString,
                    &titleRef
                ) == .success, let title = titleRef as? String {
                    windowTitle = title
                }
                if inspectBrowserURL && !windowTitle.lowercased().contains("gemini") {
                    browserURL = readBrowserURLFromWindow(winElement)
                }
            }
        }

        return (windowTitle, hasTextInput, browserURL)
    }

    /// Lightweight BFS over browser chrome/web area to read the active tab URL (e.g. `gemini.google.com`)
    /// so Web Gemini is detected even when the tab title changes to a conversation name.
    private func readBrowserURLFromWindow(_ windowElement: AXUIElement) -> String {
        var queue: [(AXUIElement, Int)] = [(windowElement, 0)]
        var visited = 0
        let maxVisited = 120
        let maxDepth = 9

        while !queue.isEmpty && visited < maxVisited {
            let (el, depth) = queue.removeFirst()
            visited += 1

            var urlRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(el, "AXURL" as CFString, &urlRef) == .success,
               let urlObj = urlRef {
                if let url = urlObj as? URL, !url.absoluteString.isEmpty {
                    return url.absoluteString
                }
                if let str = urlObj as? String, !str.isEmpty {
                    return str
                }
            }

            var roleRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(el, kAXRoleAttribute as CFString, &roleRef) == .success,
               let role = roleRef as? String,
               role == "AXTextField" {
                var valRef: CFTypeRef?
                if AXUIElementCopyAttributeValue(el, kAXValueAttribute as CFString, &valRef) == .success,
                   let str = valRef as? String,
                   str.lowercased().contains("gemini.google.com") {
                    return str
                }
            }

            if depth < maxDepth {
                var kidsRef: CFTypeRef?
                if AXUIElementCopyAttributeValue(el, kAXChildrenAttribute as CFString, &kidsRef) == .success,
                   let kids = kidsRef as? [AXUIElement] {
                    for kid in kids {
                        queue.append((kid, depth + 1))
                    }
                }
            }
        }
        return ""
    }
}
