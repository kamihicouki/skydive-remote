import Foundation
import CoreGraphics
import ApplicationServices

/// Injects macOS keyboard shortcuts used to control OpenAI ChatGPT Skydive remotely:
/// - Command + D : Toggle Voice / Typing (starts or stops Skydive microphone listening)
/// - Control + Space : Open / minimize Skydive overlay
/// - Escape x 2 : Emergency stop Skydive session immediately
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

    static func perform(_ action: Action) {
        switch action {
        case .toggleVoice:
            // Command + D (ANSI D keyCode = 2)
            postKeyStroke(keyCode: 2, flags: .maskCommand)
            print("[Shortcut] Sent Command + D (Voice / Typing 切替)")

        case .toggleSkydive:
            // Control + Space (Space keyCode = 49)
            postKeyStroke(keyCode: 49, flags: .maskControl)
            print("[Shortcut] Sent Control + Space (Skydive 表示切替)")

        case .emergencyStop:
            // Escape twice within 1 second (Escape keyCode = 53)
            postKeyStroke(keyCode: 53, flags: [])
            DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.09) {
                postKeyStroke(keyCode: 53, flags: [])
            }
            print("[Shortcut] Sent Esc x 2 (Skydive 緊急停止)")
        }
    }

    private static func postKeyStroke(keyCode: CGKeyCode, flags: CGEventFlags) {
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
