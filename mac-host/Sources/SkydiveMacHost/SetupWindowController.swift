import Foundation
import AppKit
import CoreImage
import SkydiveAnnotationCore

/// Native macOS Setup & Android QR onboarding window using AppKit + CoreImage (`CIQRCodeGenerator`).
/// Displays live macOS permission checks, active capture display switcher, dynamic mic status,
/// and a scannable QR code that installs the Android APK and auto-pairs via `skydive://pair`.
final class SetupWindowController: NSObject {
    struct ViewModel {
        let setupURL: String?
        let hasLocalApk: Bool
        let screenCaptureGranted: Bool
        let accessibilityGranted: Bool
        let virtualMicName: String
        let autoMicSwitchEnabled: Bool
        let clientCount: Int
        let availableDisplays: [DisplayDescriptor]
        let activeDisplayId: UInt32?

        init(
            setupURL: String?,
            hasLocalApk: Bool,
            screenCaptureGranted: Bool,
            accessibilityGranted: Bool,
            virtualMicName: String,
            autoMicSwitchEnabled: Bool,
            clientCount: Int,
            availableDisplays: [DisplayDescriptor] = [],
            activeDisplayId: UInt32? = nil
        ) {
            self.setupURL = setupURL
            self.hasLocalApk = hasLocalApk
            self.screenCaptureGranted = screenCaptureGranted
            self.accessibilityGranted = accessibilityGranted
            self.virtualMicName = virtualMicName
            self.autoMicSwitchEnabled = autoMicSwitchEnabled
            self.clientCount = clientCount
            self.availableDisplays = availableDisplays
            self.activeDisplayId = activeDisplayId
        }
    }

    var onRefreshRequested: (() -> Void)?
    var onSelectDisplay: ((UInt32) -> Void)?

    @MainActor private var window: NSWindow?
    @MainActor private var qrImageView: NSImageView?
    @MainActor private var urlLabel: NSTextField?
    @MainActor private var apkStatusLabel: NSTextField?
    @MainActor private var displayPopup: NSPopUpButton?
    @MainActor private var displayHintLabel: NSTextField?
    @MainActor private var screenStatusLabel: NSTextField?
    @MainActor private var axStatusLabel: NSTextField?
    @MainActor private var micStatusLabel: NSTextField?
    @MainActor private var connectionStatusLabel: NSTextField?
    @MainActor private var copyURLButton: NSButton?
    @MainActor private var currentURL: String?
    @MainActor private var copyResetWorkItem: DispatchWorkItem?

    func show(with model: ViewModel) {
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self = self else { return }
                self.ensureWindowOnMain()
                self.applyOnMain(model)
                NSApplication.shared.activate(ignoringOtherApps: true)
                self.window?.center()
                self.window?.makeKeyAndOrderFront(nil)
            }
        }
    }

    func update(with model: ViewModel) {
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                guard let self = self, self.window?.isVisible == true else { return }
                self.applyOnMain(model)
            }
        }
    }

    func close() {
        DispatchQueue.main.async { [weak self] in
            MainActor.assumeIsolated {
                self?.copyResetWorkItem?.cancel()
                self?.window?.orderOut(nil)
            }
        }
    }

    @MainActor
    private func ensureWindowOnMain() {
        if window != nil { return }

        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 472, height: 660),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        win.title = "Skydive Remote セットアップ"
        win.isReleasedWhenClosed = false

        let contentView = NSView(frame: win.contentView?.bounds ?? NSRect(x: 0, y: 0, width: 472, height: 660))
        contentView.autoresizingMask = [.width, .height]

        let stack = NSStackView()
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 12
        stack.edgeInsets = NSEdgeInsets(top: 18, left: 24, bottom: 18, right: 24)
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: contentView.topAnchor),
            stack.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor)
        ])

        let title = makeLabel("Android クイックセットアップ", size: 17, weight: .bold)
        let subtitle = makeLabel(
            "Android カメラで QR を読み取ると、APK ダウンロードと自動ペアリングを1画面で完了できます。",
            size: 12,
            weight: .regular,
            color: .secondaryLabelColor
        )
        subtitle.alignment = .center
        subtitle.maximumNumberOfLines = 2
        subtitle.preferredMaxLayoutWidth = 416

        let qrView = NSImageView()
        qrView.imageScaling = .scaleProportionallyUpOrDown
        qrView.wantsLayer = true
        qrView.layer?.backgroundColor = NSColor.white.cgColor
        qrView.layer?.cornerRadius = 12
        qrView.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            qrView.widthAnchor.constraint(equalToConstant: 196),
            qrView.heightAnchor.constraint(equalToConstant: 196)
        ])

        let urlLbl = makeLabel("URL を生成中...", size: 11, weight: .medium, color: .secondaryLabelColor)
        urlLbl.isSelectable = true
        urlLbl.alignment = .center

        let apkLbl = makeLabel("", size: 11, weight: .regular, color: .secondaryLabelColor)

        let actionRow = NSStackView()
        actionRow.orientation = .horizontal
        actionRow.spacing = 10

        let copyBtn = NSButton(title: "セットアップ URL をコピー", target: self, action: #selector(handleCopyURL))
        copyBtn.bezelStyle = .rounded

        let refreshBtn = NSButton(title: "状態を更新", target: self, action: #selector(handleRefresh))
        refreshBtn.bezelStyle = .rounded

        actionRow.addArrangedSubview(copyBtn)
        actionRow.addArrangedSubview(refreshBtn)

        // Grouped Host Status & Capture Display Card (Gestalt Enclosure)
        let statusCard = NSBox()
        statusCard.boxType = .primary
        statusCard.title = "Mac ホスト状態・キャプチャ画面"
        statusCard.titlePosition = .atTop
        statusCard.translatesAutoresizingMaskIntoConstraints = false
        statusCard.widthAnchor.constraint(equalToConstant: 420).isActive = true

        let statusBox = NSStackView()
        statusBox.orientation = .vertical
        statusBox.alignment = .leading
        statusBox.spacing = 9
        statusBox.edgeInsets = NSEdgeInsets(top: 10, left: 12, bottom: 10, right: 12)
        statusBox.translatesAutoresizingMaskIntoConstraints = false

        // Capture Display selector row
        let displayRow = NSStackView()
        displayRow.orientation = .horizontal
        displayRow.alignment = .centerY
        displayRow.spacing = 8
        displayRow.translatesAutoresizingMaskIntoConstraints = false
        displayRow.widthAnchor.constraint(equalToConstant: 392).isActive = true

        let displayTitle = makeLabel("送信画面:", size: 12, weight: .semibold)
        displayTitle.setContentHuggingPriority(.required, for: .horizontal)

        let popup = NSPopUpButton(frame: .zero, pullsDown: false)
        popup.target = self
        popup.action = #selector(handleDisplaySelectionChanged(_:))
        popup.controlSize = .regular
        popup.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        displayRow.addArrangedSubview(displayTitle)
        displayRow.addArrangedSubview(popup)

        let dispHint = makeLabel("", size: 11, weight: .medium, color: .systemOrange)
        dispHint.maximumNumberOfLines = 2
        dispHint.preferredMaxLayoutWidth = 392
        dispHint.isHidden = true

        let screenLbl = makeLabel("画面収録: 確認中...", size: 12, weight: .medium)
        let axLbl = makeLabel("アクセシビリティ: 確認中...", size: 12, weight: .medium)
        let micLbl = makeLabel("仮想マイク: 確認中...", size: 12, weight: .medium)
        let connLbl = makeLabel("Android 接続: 待機中", size: 12, weight: .medium)

        statusBox.addArrangedSubview(displayRow)
        statusBox.addArrangedSubview(dispHint)
        statusBox.addArrangedSubview(makeStatusRow(label: screenLbl, buttonTitle: "設定を開く", action: #selector(openScreenRecordingSettings)))
        statusBox.addArrangedSubview(makeStatusRow(label: axLbl, buttonTitle: "設定を開く", action: #selector(openAccessibilitySettings)))
        statusBox.addArrangedSubview(micLbl)
        statusBox.addArrangedSubview(connLbl)

        statusCard.contentView = statusBox

        stack.addArrangedSubview(title)
        stack.addArrangedSubview(subtitle)
        stack.addArrangedSubview(qrView)
        stack.addArrangedSubview(urlLbl)
        stack.addArrangedSubview(apkLbl)
        stack.addArrangedSubview(actionRow)
        stack.addArrangedSubview(statusCard)

        win.contentView = contentView

        self.window = win
        self.qrImageView = qrView
        self.urlLabel = urlLbl
        self.apkStatusLabel = apkLbl
        self.displayPopup = popup
        self.displayHintLabel = dispHint
        self.screenStatusLabel = screenLbl
        self.axStatusLabel = axLbl
        self.micStatusLabel = micLbl
        self.connectionStatusLabel = connLbl
        self.copyURLButton = copyBtn
    }

    @MainActor
    private func applyOnMain(_ model: ViewModel) {
        currentURL = model.setupURL
        if let url = model.setupURL {
            qrImageView?.image = Self.generateQRImage(from: url, size: 196)
            urlLabel?.stringValue = url
            copyURLButton?.isEnabled = true
        } else {
            qrImageView?.image = nil
            urlLabel?.stringValue = "LAN / Tailscale IP が検出されていません"
            copyURLButton?.isEnabled = false
        }

        apkStatusLabel?.stringValue = model.hasLocalApk
            ? "APK 配信元: Mac 内ローカル APK（高速インストール可）"
            : "APK 配信元: GitHub Releases 最新版へリダイレクト"

        // Populate Capture Display selector
        if let popup = displayPopup {
            popup.removeAllItems()
            if model.availableDisplays.isEmpty {
                popup.addItem(withTitle: "ディスプレイを検出中...")
                popup.isEnabled = false
                displayHintLabel?.isHidden = true
            } else {
                popup.isEnabled = true
                var selectedIdx = 0
                for (idx, display) in model.availableDisplays.enumerated() {
                    let kindTag: String
                    switch display.kind {
                    case .builtin: kindTag = "[内蔵]"
                    case .physical: kindTag = "[物理]"
                    case .virtual: kindTag = "[仮想]"
                    case .unknown: kindTag = ""
                    }
                    let mainTag = display.isMain ? " ★" : ""
                    let itemTitle = "\(kindTag) \(display.name)\(mainTag) (\(display.width)x\(display.height))"
                        .trimmingCharacters(in: .whitespaces)
                    popup.addItem(withTitle: itemTitle)
                    popup.lastItem?.representedObject = NSNumber(value: display.id)
                    if model.activeDisplayId == display.id {
                        selectedIdx = idx
                    }
                }
                popup.selectItem(at: selectedIdx)

                let activeDisplay = model.availableDisplays.first(where: { $0.id == model.activeDisplayId })
                let hasPhysical = model.availableDisplays.contains(where: { !$0.isVirtual })
                if let active = activeDisplay, active.isVirtual && hasPhysical {
                    displayHintLabel?.stringValue = "注意: 現在は仮想ディスプレイ（\(active.name)）を送信中です。上の選択から物理画面へ切り替えられます。"
                    displayHintLabel?.isHidden = false
                } else {
                    displayHintLabel?.isHidden = true
                }
            }
        }

        screenStatusLabel?.stringValue = "画面収録: " + (model.screenCaptureGranted ? "● 許可済" : "▲ 未許可（システム設定で許可）")
        screenStatusLabel?.textColor = model.screenCaptureGranted ? .systemGreen : .systemOrange

        axStatusLabel?.stringValue = "アクセシビリティ: " + (model.accessibilityGranted ? "● 許可済" : "▲ 未許可（システム設定で許可）")
        axStatusLabel?.textColor = model.accessibilityGranted ? .systemGreen : .systemOrange

        let micMode = model.autoMicSwitchEnabled ? "PTT 時のみ自動切替 ON" : "手動切替モード"
        let micName = model.virtualMicName.isEmpty ? "未検出" : model.virtualMicName
        micStatusLabel?.stringValue = "仮想マイク: \(micName)（\(micMode)）"
        micStatusLabel?.textColor = model.virtualMicName.isEmpty ? .systemOrange : .labelColor

        if model.clientCount > 0 {
            connectionStatusLabel?.stringValue = "Android 接続: ● \(model.clientCount) 台接続中"
            connectionStatusLabel?.textColor = .systemGreen
        } else {
            connectionStatusLabel?.stringValue = "Android 接続: 待機中（QR スキャンまたは自動発見で接続）"
            connectionStatusLabel?.textColor = .secondaryLabelColor
        }
    }

    @MainActor
    private func makeLabel(
        _ text: String,
        size: CGFloat,
        weight: NSFont.Weight,
        color: NSColor = .labelColor
    ) -> NSTextField {
        let field = NSTextField(labelWithString: text)
        field.font = NSFont.systemFont(ofSize: size, weight: weight)
        field.textColor = color
        return field
    }

    @MainActor
    private func makeStatusRow(label: NSTextField, buttonTitle: String, action: Selector) -> NSStackView {
        let row = NSStackView()
        row.orientation = .horizontal
        row.alignment = .centerY
        row.distribution = .fill
        row.translatesAutoresizingMaskIntoConstraints = false
        row.widthAnchor.constraint(equalToConstant: 392).isActive = true

        let btn = NSButton(title: buttonTitle, target: self, action: action)
        btn.bezelStyle = .rounded
        btn.controlSize = .small
        btn.setContentHuggingPriority(.required, for: .horizontal)

        row.addArrangedSubview(label)
        row.addArrangedSubview(btn)
        return row
    }

    @MainActor
    @objc private func handleDisplaySelectionChanged(_ sender: NSPopUpButton) {
        guard let num = sender.selectedItem?.representedObject as? NSNumber else { return }
        onSelectDisplay?(num.uint32Value)
    }

    @MainActor
    @objc private func handleCopyURL() {
        guard let url = currentURL else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(url, forType: .string)

        copyResetWorkItem?.cancel()
        copyURLButton?.title = "コピーしました"
        let reset = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated {
                self?.copyURLButton?.title = "セットアップ URL をコピー"
            }
        }
        copyResetWorkItem = reset
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.8, execute: reset)
    }

    @MainActor
    @objc private func handleRefresh() {
        onRefreshRequested?()
    }

    @MainActor
    @objc private func openScreenRecordingSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") {
            NSWorkspace.shared.open(url)
        }
    }

    @MainActor
    @objc private func openAccessibilitySettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    private static func generateQRImage(from string: String, size: CGFloat) -> NSImage? {
        guard let data = string.data(using: .utf8),
              let filter = CIFilter(name: "CIQRCodeGenerator") else {
            return nil
        }
        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage else { return nil }

        let extent = output.extent.integral
        let scale = max(1.0, floor(size / max(extent.width, extent.height)))
        let transformed = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let rep = NSCIImageRep(ciImage: transformed)
        let nsImage = NSImage(size: rep.size)
        nsImage.addRepresentation(rep)
        return nsImage
    }
}
