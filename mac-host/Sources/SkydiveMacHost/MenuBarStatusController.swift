import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import SkydiveAnnotationCore

/// Manages a lightweight macOS menu bar (`NSStatusItem`) controller for Skydive Remote Mac Host,
/// displaying connection status, macOS permission diagnostics, copyable LAN/Tailscale endpoints,
/// stream preset selection, and quick Skydive shortcut triggers.
final class MenuBarStatusController: NSObject {
    struct HostStatusSnapshot: Equatable {
        var port: UInt16
        var endpoints: [String]
        var clientCount: Int
        var presetName: String
        var targetAudioDevice: String
        var screenCaptureGranted: Bool
        var accessibilityGranted: Bool
        var autoMicSwitchEnabled: Bool = true
        var isMicSwitchedNow: Bool = false
        var availableDisplays: [DisplayDescriptor] = []
        var activeDisplayId: UInt32? = nil

        static func withLivePermissions(
            port: UInt16,
            endpoints: [String],
            clientCount: Int,
            presetName: String,
            targetAudioDevice: String,
            autoMicSwitchEnabled: Bool = true,
            isMicSwitchedNow: Bool = false,
            availableDisplays: [DisplayDescriptor] = [],
            activeDisplayId: UInt32? = nil
        ) -> HostStatusSnapshot {
            HostStatusSnapshot(
                port: port,
                endpoints: endpoints,
                clientCount: clientCount,
                presetName: presetName,
                targetAudioDevice: targetAudioDevice,
                screenCaptureGranted: CGPreflightScreenCaptureAccess(),
                accessibilityGranted: AXIsProcessTrusted(),
                autoMicSwitchEnabled: autoMicSwitchEnabled,
                isMicSwitchedNow: isMicSwitchedNow,
                availableDisplays: availableDisplays,
                activeDisplayId: activeDisplayId
            )
        }
    }

    private struct PresetChoice {
        let modeKey: String
        let title: String
    }

    private static let presetChoices: [PresetChoice] = [
        PresetChoice(modeKey: "lan", title: "LAN高画質"),
        PresetChoice(modeKey: "auto", title: "Auto最適化"),
        PresetChoice(modeKey: "mobile", title: "Mobile省帯域")
    ]

    var onToggleSkydive: (() -> Void)?
    var onEmergencyStop: (() -> Void)?
    var onSelectPreset: ((String) -> Void)?
    var onSelectDisplay: ((UInt32) -> Void)?
    var onRefreshDisplays: (() -> Void)?
    var onOpenSetupWindow: (() -> Void)?
    var onToggleAutoMicSwitch: ((Bool) -> Void)?
    var onQuitRequested: (() -> Void)?

    private let enabled: Bool
    @MainActor private var statusItem: NSStatusItem?
    @MainActor private var latestSnapshot: HostStatusSnapshot?
    @MainActor private var isActivated: Bool = false

    init(enabled: Bool = true) {
        self.enabled = enabled
        super.init()
    }

    /// Returns `true` when running inside an active macOS Aqua GUI WindowServer session.
    static func isGUISessionAvailable() -> Bool {
        let env = ProcessInfo.processInfo.environment
        if env["SSH_CONNECTION"] != nil {
            return false
        }
        guard CGMainDisplayID() != 0 else {
            return false
        }
        return CGSessionCopyCurrentDictionary() != nil
    }

    /// Activates the menu bar icon and status menu if enabled and a GUI session is available.
    @discardableResult
    func activateIfPossible(initialStatus: HostStatusSnapshot) -> Bool {
        guard enabled, Self.isGUISessionAvailable() else {
            return false
        }

        if Thread.isMainThread {
            return MainActor.assumeIsolated {
                activateOnMain(initialStatus: initialStatus)
            }
        } else {
            return DispatchQueue.main.sync {
                MainActor.assumeIsolated {
                    activateOnMain(initialStatus: initialStatus)
                }
            }
        }
    }

    /// Thread-safely refreshes the menu bar status, diagnostics, copyable endpoints, and preset selection.
    func updateStatus(_ snapshot: HostStatusSnapshot) {
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self = self else { return }
                self.latestSnapshot = snapshot
                guard self.isActivated else { return }
                self.applySnapshotOnMain(snapshot)
            }
        }
    }

    /// Removes the status item from the macOS menu bar.
    func deactivate() {
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self = self else { return }
                if let item = self.statusItem {
                    NSStatusBar.system.removeStatusItem(item)
                    self.statusItem = nil
                }
                self.isActivated = false
            }
        }
    }

    // MARK: - Menu Construction

    @MainActor
    private func activateOnMain(initialStatus: HostStatusSnapshot) -> Bool {
        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)

        if statusItem == nil {
            let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
            configureButton(item.button)
            statusItem = item
        }

        isActivated = true
        latestSnapshot = initialStatus
        applySnapshotOnMain(initialStatus)
        return true
    }

    @MainActor
    private func configureButton(_ button: NSStatusBarButton?) {
        guard let button = button else { return }
        let symbol = NSImage(
            systemSymbolName: "waveform.circle.fill",
            accessibilityDescription: "Skydive Remote"
        ) ?? NSImage(
            systemSymbolName: "antenna.radiowaves.left.and.right",
            accessibilityDescription: "Skydive Remote"
        )

        if let symbol = symbol {
            symbol.isTemplate = true
            button.image = symbol
            button.imagePosition = .imageLeading
            button.title = ""
        } else {
            button.title = "Skydive"
        }
        button.toolTip = "Skydive Remote Mac Host"
    }

    @MainActor
    private func applySnapshotOnMain(_ snapshot: HostStatusSnapshot) {
        guard let statusItem = statusItem else { return }

        if let button = statusItem.button {
            if button.image != nil {
                button.title = snapshot.clientCount > 0 ? " \(snapshot.clientCount)" : ""
            } else {
                button.title = snapshot.clientCount > 0 ? "Skydive(\(snapshot.clientCount))" : "Skydive"
            }
            let activeDisplaySummary = activeDisplayShortLabel(for: snapshot)
            let displaySuffix = activeDisplaySummary.isEmpty ? "" : " · \(activeDisplaySummary)"
            button.toolTip = snapshot.clientCount > 0
                ? "Skydive Remote: \(snapshot.clientCount)台接続中 (ポート \(snapshot.port))\(displaySuffix)"
                : "Skydive Remote: クライアント待機中 (ポート \(snapshot.port))\(displaySuffix)"
        }

        statusItem.menu = buildMenu(for: snapshot)
    }

    @MainActor
    private func buildMenu(for snapshot: HostStatusSnapshot) -> NSMenu {
        let menu = NSMenu(title: "Skydive Remote")
        menu.autoenablesItems = false

        // 1. Header status
        let headerTitle = snapshot.clientCount > 0
            ? "待受中: \(snapshot.clientCount)台接続 (ポート \(snapshot.port))"
            : "クライアント待機中 (ポート \(snapshot.port))"
        menu.addItem(makeInfoItem(title: headerTitle))
        let activeDisplaySummary = activeDisplayShortLabel(for: snapshot)
        if !activeDisplaySummary.isEmpty {
            menu.addItem(makeInfoItem(title: "現在画面: \(activeDisplaySummary)"))
        }
        menu.addItem(.separator())

        // 2. Permission & audio diagnostics
        let screenStatus = snapshot.screenCaptureGranted ? "許可済" : "未許可"
        let axStatus = snapshot.accessibilityGranted ? "許可済" : "未許可"
        let audioDevice = snapshot.targetAudioDevice.isEmpty ? "未設定" : snapshot.targetAudioDevice

        menu.addItem(makeInfoItem(title: "画面収録: \(screenStatus)"))
        menu.addItem(makeInfoItem(title: "アクセシビリティ: \(axStatus)"))
        let micStateSuffix = snapshot.isMicSwitchedNow
            ? " (PTT入力中)"
            : (snapshot.autoMicSwitchEnabled ? " (PTT時のみ自動切替)" : " (手動)")
        menu.addItem(makeInfoItem(title: "仮想マイク: \(audioDevice)\(micStateSuffix)"))

        let autoMicItem = NSMenuItem(
            title: "PTT 時のみマイク自動切替",
            action: #selector(handleToggleAutoMicSwitch(_:)),
            keyEquivalent: ""
        )
        autoMicItem.target = self
        autoMicItem.isEnabled = true
        autoMicItem.state = snapshot.autoMicSwitchEnabled ? .on : .off
        menu.addItem(autoMicItem)

        let setupItem = NSMenuItem(
            title: "Android セットアップ QR を表示...",
            action: #selector(handleOpenSetupWindow(_:)),
            keyEquivalent: "s"
        )
        setupItem.target = self
        setupItem.isEnabled = true
        menu.addItem(setupItem)
        menu.addItem(.separator())

        // 3. Copyable endpoints
        let formattedEndpoints = normalizedEndpoints(snapshot.endpoints, port: snapshot.port)
        if formattedEndpoints.isEmpty {
            menu.addItem(makeInfoItem(title: "接続先: ローカルIP未検出 (:\(snapshot.port))"))
        } else {
            for endpoint in formattedEndpoints {
                let copyItem = NSMenuItem(
                    title: "接続先をコピー: \(endpoint)",
                    action: #selector(handleCopyEndpoint(_:)),
                    keyEquivalent: ""
                )
                copyItem.target = self
                copyItem.representedObject = endpoint
                copyItem.isEnabled = true
                menu.addItem(copyItem)
            }
        }
        menu.addItem(.separator())

        // 3.5 Capture display submenu
        let displaySubmenu = NSMenu(title: "キャプチャ画面")
        displaySubmenu.autoenablesItems = false
        if snapshot.availableDisplays.isEmpty {
            displaySubmenu.addItem(makeInfoItem(title: "ディスプレイ未検出"))
        } else {
            for display in snapshot.availableDisplays {
                let kindTag: String
                switch display.kind {
                case .builtin: kindTag = "[内蔵]"
                case .physical: kindTag = "[物理]"
                case .virtual: kindTag = "[仮想]"
                case .unknown: kindTag = ""
                }
                let mainTag = display.isMain ? " ★" : ""
                let title = "\(kindTag) \(display.name)\(mainTag) (\(display.width)x\(display.height))"
                let item = NSMenuItem(
                    title: title.trimmingCharacters(in: .whitespaces),
                    action: #selector(handleSelectDisplay(_:)),
                    keyEquivalent: ""
                )
                item.target = self
                item.representedObject = NSNumber(value: display.id)
                item.isEnabled = true
                item.state = (snapshot.activeDisplayId == display.id) ? .on : .off
                displaySubmenu.addItem(item)
            }
        }
        displaySubmenu.addItem(.separator())
        let refreshDisplayItem = NSMenuItem(
            title: "画面一覧を更新",
            action: #selector(handleRefreshDisplays(_:)),
            keyEquivalent: ""
        )
        refreshDisplayItem.target = self
        refreshDisplayItem.isEnabled = true
        displaySubmenu.addItem(refreshDisplayItem)

        let displayRootTitle = activeDisplaySummary.isEmpty
            ? "キャプチャ画面"
            : "キャプチャ画面: \(activeDisplaySummary)"
        let displayRoot = NSMenuItem(title: displayRootTitle, action: nil, keyEquivalent: "")
        displayRoot.submenu = displaySubmenu
        displayRoot.isEnabled = true
        menu.addItem(displayRoot)

        // 4. Stream presets submenu
        let presetSubmenu = NSMenu(title: "画質プリセット")
        presetSubmenu.autoenablesItems = false
        let activeKey = snapshot.presetName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        for choice in Self.presetChoices {
            let item = NSMenuItem(
                title: choice.title,
                action: #selector(handleSelectPreset(_:)),
                keyEquivalent: ""
            )
            item.target = self
            item.representedObject = choice.modeKey
            item.isEnabled = true
            item.state = (activeKey == choice.modeKey) ? .on : .off
            presetSubmenu.addItem(item)
        }

        let activePresetLabel = Self.presetChoices.first(where: { $0.modeKey == activeKey })?.title
            ?? (snapshot.presetName.isEmpty ? "LAN高画質" : snapshot.presetName)
        let presetRoot = NSMenuItem(title: "プリセット: \(activePresetLabel)", action: nil, keyEquivalent: "")
        presetRoot.submenu = presetSubmenu
        presetRoot.isEnabled = true
        menu.addItem(presetRoot)
        menu.addItem(.separator())

        // 5. Quick actions
        let toggleItem = NSMenuItem(
            title: "Skydive 表示切替 (⌃Space)",
            action: #selector(handleToggleSkydive(_:)),
            keyEquivalent: ""
        )
        toggleItem.target = self
        toggleItem.isEnabled = true
        menu.addItem(toggleItem)

        let stopItem = NSMenuItem(
            title: "Skydive 緊急停止 (⇧⌘.)",
            action: #selector(handleEmergencyStop(_:)),
            keyEquivalent: ""
        )
        stopItem.target = self
        stopItem.isEnabled = true
        menu.addItem(stopItem)
        menu.addItem(.separator())

        // 6. Quit
        let quitItem = NSMenuItem(
            title: "終了",
            action: #selector(handleQuit(_:)),
            keyEquivalent: "q"
        )
        quitItem.target = self
        quitItem.isEnabled = true
        menu.addItem(quitItem)

        return menu
    }

    private func activeDisplayShortLabel(for snapshot: HostStatusSnapshot) -> String {
        guard let activeId = snapshot.activeDisplayId,
              let display = snapshot.availableDisplays.first(where: { $0.id == activeId }) else {
            return ""
        }
        let kindTag: String
        switch display.kind {
        case .builtin: kindTag = "[内蔵]"
        case .physical: kindTag = "[物理]"
        case .virtual: kindTag = "[仮想]"
        case .unknown: kindTag = ""
        }
        return "\(kindTag) \(display.name)".trimmingCharacters(in: .whitespaces)
    }

    @MainActor
    private func makeInfoItem(title: String) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: nil, keyEquivalent: "")
        item.isEnabled = false
        return item
    }

    private func normalizedEndpoints(_ rawEndpoints: [String], port: UInt16) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for raw in rawEndpoints {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }

            let hostPart: String
            if let range = trimmed.range(of: ": ") {
                hostPart = String(trimmed[range.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
            } else {
                hostPart = trimmed
            }
            guard !hostPart.isEmpty else { continue }

            let formatted: String
            if hostPart.contains(":") {
                formatted = hostPart
            } else {
                formatted = "\(hostPart):\(port)"
            }

            if seen.insert(formatted).inserted {
                result.append(formatted)
            }
        }
        return result
    }

    // MARK: - Actions

    @MainActor
    @objc private func handleCopyEndpoint(_ sender: NSMenuItem) {
        guard let endpoint = sender.representedObject as? String else { return }
        let pasteboard = NSPasteboard.general
        pasteboard.clearContents()
        pasteboard.setString(endpoint, forType: .string)
    }

    @MainActor
    @objc private func handleSelectPreset(_ sender: NSMenuItem) {
        guard let modeKey = sender.representedObject as? String else { return }
        onSelectPreset?(modeKey)
    }

    @MainActor
    @objc private func handleSelectDisplay(_ sender: NSMenuItem) {
        guard let num = sender.representedObject as? NSNumber else { return }
        onSelectDisplay?(num.uint32Value)
    }

    @MainActor
    @objc private func handleRefreshDisplays(_ sender: NSMenuItem) {
        onRefreshDisplays?()
    }

    @MainActor
    @objc private func handleToggleSkydive(_ sender: NSMenuItem) {
        onToggleSkydive?()
    }

    @MainActor
    @objc private func handleEmergencyStop(_ sender: NSMenuItem) {
        onEmergencyStop?()
    }

    @MainActor
    @objc private func handleOpenSetupWindow(_ sender: NSMenuItem) {
        onOpenSetupWindow?()
    }

    @MainActor
    @objc private func handleToggleAutoMicSwitch(_ sender: NSMenuItem) {
        let nextState = (sender.state != .on)
        onToggleAutoMicSwitch?(nextState)
    }

    @MainActor
    @objc private func handleQuit(_ sender: NSMenuItem) {
        if let onQuitRequested = onQuitRequested {
            onQuitRequested()
        } else {
            NSApplication.shared.terminate(nil)
        }
    }
}
