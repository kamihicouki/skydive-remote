import Foundation
import CoreGraphics
import ApplicationServices

/// Injects remote mouse, scroll, text, and navigation key events on macOS via CoreGraphics.
/// Requires macOS Accessibility permission (`AXIsProcessTrusted()`).
enum RemoteInputInjector {
    enum MouseButton: String {
        case left
        case right
    }

    private static let maxUTF16ChunkLength = 16
    private static let keyMap: [String: CGKeyCode] = [
        "enter": 36,
        "return": 36,
        "backspace": 51,
        "delete": 51,
        "tab": 48,
        "escape": 53,
        "esc": 53,
        "space": 49,
        "up": 126,
        "down": 125,
        "left": 123,
        "right": 124
    ]

    /// Moves the cursor to `(normalizedX, normalizedY)` on `displayID` and performs a mouse click
    /// (supports single and double click via `.mouseEventClickState`).
    static func click(
        normalizedX: Double,
        normalizedY: Double,
        displayID: CGDirectDisplayID,
        button: MouseButton = .left,
        clickCount: Int = 1
    ) {
        guard let point = displayPoint(
            normalizedX: normalizedX,
            normalizedY: normalizedY,
            displayID: displayID
        ), let source = CGEventSource(stateID: .hidSystemState) else {
            return
        }

        let cgButton: CGMouseButton
        let downType: CGEventType
        let upType: CGEventType

        switch button {
        case .left:
            cgButton = .left
            downType = .leftMouseDown
            upType = .leftMouseUp
        case .right:
            cgButton = .right
            downType = .rightMouseDown
            upType = .rightMouseUp
        }

        if let moveEvent = CGEvent(
            mouseEventSource: source,
            mouseType: .mouseMoved,
            mouseCursorPosition: point,
            mouseButton: cgButton
        ) {
            moveEvent.post(tap: .cghidEventTap)
            usleep(6_000)
        }

        let clampedClicks = min(max(clickCount, 1), 3)
        for clickState in 1...clampedClicks {
            guard let downEvent = CGEvent(
                mouseEventSource: source,
                mouseType: downType,
                mouseCursorPosition: point,
                mouseButton: cgButton
            ), let upEvent = CGEvent(
                mouseEventSource: source,
                mouseType: upType,
                mouseCursorPosition: point,
                mouseButton: cgButton
            ) else {
                return
            }

            downEvent.setIntegerValueField(.mouseEventClickState, value: Int64(clickState))
            upEvent.setIntegerValueField(.mouseEventClickState, value: Int64(clickState))

            downEvent.post(tap: .cghidEventTap)
            usleep(12_000)
            upEvent.post(tap: .cghidEventTap)

            if clickState < clampedClicks {
                usleep(28_000)
            }
        }
    }

    /// Moves the macOS mouse pointer to `(normalizedX, normalizedY)` on `displayID`.
    static func move(
        normalizedX: Double,
        normalizedY: Double,
        displayID: CGDirectDisplayID
    ) {
        guard let point = displayPoint(
            normalizedX: normalizedX,
            normalizedY: normalizedY,
            displayID: displayID
        ), let source = CGEventSource(stateID: .hidSystemState),
              let moveEvent = CGEvent(
                  mouseEventSource: source,
                  mouseType: .mouseMoved,
                  mouseCursorPosition: point,
                  mouseButton: .left
              ) else {
            return
        }
        moveEvent.post(tap: .cghidEventTap)
    }

    /// Optionally moves the cursor to `(normalizedX, normalizedY)` and posts a pixel-unit scroll wheel event.
    static func scroll(
        deltaX: Int32,
        deltaY: Int32,
        normalizedX: Double?,
        normalizedY: Double?,
        displayID: CGDirectDisplayID
    ) {
        if let nx = normalizedX, let ny = normalizedY {
            move(normalizedX: nx, normalizedY: ny, displayID: displayID)
            usleep(4_000)
        }

        guard let source = CGEventSource(stateID: .hidSystemState),
              let scrollEvent = CGEvent(
                  scrollWheelEvent2Source: source,
                  units: .pixel,
                  wheelCount: 2,
                  wheel1: deltaY,
                  wheel2: deltaX,
                  wheel3: 0
              ) else {
            return
        }
        scrollEvent.post(tap: .cghidEventTap)
    }

    /// Types arbitrary Unicode text (Japanese, ASCII, emoji) in UTF-16 chunks of up to 16 code units.
    /// Optionally presses Return (`keyCode: 36`) 15 ms after the final chunk.
    static func typeText(_ text: String, submitWithReturn: Bool = false) {
        guard let source = CGEventSource(stateID: .hidSystemState) else { return }

        let codeUnits = Array(text.utf16)
        var index = 0
        while index < codeUnits.count {
            var end = min(index + maxUTF16ChunkLength, codeUnits.count)
            // Keep UTF-16 surrogate pairs together across chunk boundaries.
            if end < codeUnits.count {
                let lastUnit = codeUnits[end - 1]
                if (0xD800...0xDBFF).contains(lastUnit) && end - index > 1 {
                    end -= 1
                }
            }

            let chunk = Array(codeUnits[index..<end])
            postUnicodeChunk(chunk, source: source)
            index = end
            if index < codeUnits.count {
                usleep(6_000)
            }
        }

        if submitWithReturn {
            usleep(15_000)
            postVirtualKey(36, source: source)
        }
    }

    /// Sends a single named key (`enter`, `backspace`, `tab`, `escape`, `space`, `up`, `down`, `left`, `right`).
    static func sendKey(name: String) {
        let normalized = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard let keyCode = keyMap[normalized],
              let source = CGEventSource(stateID: .hidSystemState) else {
            return
        }
        postVirtualKey(keyCode, source: source)
    }

    // MARK: - Private Helpers

    private static func displayPoint(
        normalizedX: Double,
        normalizedY: Double,
        displayID: CGDirectDisplayID
    ) -> CGPoint? {
        guard normalizedX.isFinite, normalizedY.isFinite else { return nil }
        let bounds = CGDisplayBounds(displayID)
        guard bounds.width > 0, bounds.height > 0 else { return nil }

        let clampedX = min(max(normalizedX, 0.0), 1.0)
        let clampedY = min(max(normalizedY, 0.0), 1.0)
        let maxOffsetX = max(bounds.width - 1.0, 0.0)
        let maxOffsetY = max(bounds.height - 1.0, 0.0)

        return CGPoint(
            x: bounds.origin.x + clampedX * maxOffsetX,
            y: bounds.origin.y + clampedY * maxOffsetY
        )
    }

    private static func postUnicodeChunk(_ chunk: [UniChar], source: CGEventSource) {
        guard !chunk.isEmpty,
              let keyDown = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: true),
              let keyUp = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: false) else {
            return
        }

        keyDown.flags = []
        keyUp.flags = []
        chunk.withUnsafeBufferPointer { buffer in
            guard let base = buffer.baseAddress else { return }
            keyDown.keyboardSetUnicodeString(stringLength: buffer.count, unicodeString: base)
            keyUp.keyboardSetUnicodeString(stringLength: buffer.count, unicodeString: base)
        }

        keyDown.post(tap: .cghidEventTap)
        usleep(4_000)
        keyUp.post(tap: .cghidEventTap)
    }

    private static func postVirtualKey(_ keyCode: CGKeyCode, source: CGEventSource) {
        guard let keyDown = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: true),
              let keyUp = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: false) else {
            return
        }
        keyDown.flags = []
        keyUp.flags = []
        keyDown.post(tap: .cghidEventTap)
        usleep(12_000)
        keyUp.post(tap: .cghidEventTap)
    }
}
