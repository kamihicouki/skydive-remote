import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import SkydiveAnnotationCore

/// Injects macOS keyboard shortcuts used to control OpenAI Skydive (`com.openai.sky.dive`) remotely:
/// - Command + D : Toggle Voice / Typing (`Unmute microphone · ⌘D` / `Mute microphone · ⌘D`)
/// - Control + Space : Open / minimize Skydive overlay
/// - Shift + Command + . : Official `Stop Skydive · ⇧⌘.` shortcut (works even when caret is in text box)
/// - Escape x 2 : Emergency stop fallback
enum ShortcutInjector {
    enum Action: String {
        case toggleVoice = "toggle_voice"
        case toggleSkydive = "toggle_skydive"
        case emergencyStop = "emergency_stop"
    }

    static func promptAccessibilityIfNeeded() -> Bool {
        let key = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
        let options = [key: true] as CFDictionary
        let trusted = AXIsProcessTrustedWithOptions(options)
        if !trusted {
            print("[Accessibility] ショートカット送出を使うには「システム設定 → プライバシーとセキュリティ → アクセシビリティ」でこのターミナル/バイナリを許可してください。")
        }
        return trusted
    }

    /// Returns `true` if the frontmost macOS application is Antigravity (where `⌘D` means "Split Pane Right").
    static func isFrontmostAntigravity() -> Bool {
        guard let front = NSWorkspace.shared.frontmostApplication else { return false }
        return VoiceTargetClassifier.isAntigravityApp(
            appName: front.localizedName ?? "",
            bundleIdentifier: front.bundleIdentifier
        )
    }

    static func perform(_ action: Action) {
        switch action {
        case .toggleVoice:
            // Guard against accidental Command + D misfire into Antigravity (Split Pane Right)
            if isFrontmostAntigravity() {
                print("[Shortcut] 安全ガード: 前面が Antigravity のためグローバル Command + D 送出を抑止しました")
                return
            }
            // Command + D (ANSI D keyCode = 2)
            postKeyStroke(keyCode: 2, flags: .maskCommand)
            print("[Shortcut] Sent Command + D (Voice / Typing 切替)")

        case .toggleSkydive:
            // Control + Space (Space keyCode = 49)
            postKeyStroke(keyCode: 49, flags: .maskControl)
            print("[Shortcut] Sent Control + Space (Skydive 表示切替)")

        case .emergencyStop:
            // Official Stop Skydive shortcut: Shift + Command + . (ANSI Period keyCode = 47)
            postKeyStroke(keyCode: 47, flags: [.maskShift, .maskCommand])
            // Also send Escape twice after 60 ms as backup when not focused on a text draft
            DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.06) {
                postKeyStroke(keyCode: 53, flags: [])
                DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.08) {
                    postKeyStroke(keyCode: 53, flags: [])
                }
            }
            print("[Shortcut] Sent Shift+Command+. & Esc x 2 (Skydive 緊急停止)")
        }
    }

    /// Sends `⇧⌘.` (`Stop Skydive`) without `Esc × 2` so any blinking text caret draft is preserved.
    static func postStopSkydiveShortcutOnly(targetPid: pid_t? = nil) {
        if let pid = targetPid, pid > 0 {
            postKeyStrokeToPid(pid, keyCode: 47, flags: [.maskShift, .maskCommand])
        }
        postKeyStroke(keyCode: 47, flags: [.maskShift, .maskCommand])
        print("[Shortcut] Sent Shift + Command + . (Stop Skydive)")
    }

    /// Posts a keystroke directly to a specific process PID (`CGEvent.postToPid`), completely isolating
    /// shortcuts like `⌘D` from other frontmost apps such as Antigravity.
    static func postKeyStrokeToPid(_ pid: pid_t, keyCode: CGKeyCode, flags: CGEventFlags) {
        guard pid > 0,
              let source = CGEventSource(stateID: .hidSystemState),
              let keyDown = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: true),
              let keyUp = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: false) else {
            return
        }
        keyDown.flags = flags
        keyUp.flags = flags
        keyDown.postToPid(pid)
        usleep(12_000)
        keyUp.postToPid(pid)
    }

    static func postKeyStroke(keyCode: CGKeyCode, flags: CGEventFlags) {
        guard let source = CGEventSource(stateID: .hidSystemState),
              let keyDown = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: true),
              let keyUp = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: false) else {
            return
        }
        keyDown.flags = flags
        keyUp.flags = flags
        keyDown.post(tap: .cghidEventTap)
        usleep(12_000)
        keyUp.post(tap: .cghidEventTap)
    }
}
