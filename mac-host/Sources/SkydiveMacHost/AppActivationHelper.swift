import Foundation
import AppKit

/// Reliably activates a target `NSRunningApplication` from a background `LSUIElement` menu-bar host
/// across macOS 14+ cooperative window activation rules (where `.activateIgnoringOtherApps` has no effect).
enum AppActivationHelper {
    @discardableResult
    static func activate(_ app: NSRunningApplication) -> Bool {
        if #available(macOS 14.0, *) {
            NSApplication.shared.yieldActivation(to: app)
        }
        let directOk = app.activate()
        usleep(35_000)

        if app.isActive || NSWorkspace.shared.frontmostApplication?.processIdentifier == app.processIdentifier {
            return true
        }

        // LaunchServices fallback reliably foregrounds running apps from non-active accessory processes on macOS 14+
        if let bundleURL = app.bundleURL {
            let semaphore = DispatchSemaphore(value: 0)
            var launchOk = false
            let config = NSWorkspace.OpenConfiguration()
            config.activates = true
            config.addsToRecentItems = false
            NSWorkspace.shared.openApplication(at: bundleURL, configuration: config) { _, err in
                launchOk = (err == nil)
                semaphore.signal()
            }
            _ = semaphore.wait(timeout: .now() + .milliseconds(220))
            if launchOk {
                return true
            }
        }

        return directOk
    }
}
