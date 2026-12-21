import Foundation
import AppKit
import CoreImage
import SkydiveAnnotationCore

/// Native macOS Setup, Live Host Diagnostics, and Android QR Pairing window.
/// Uses explicit Auto Layout constraints inside custom rounded NSBox cards (Rams × Vignelli clarity).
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
    @MainActor private var connectionBadgeLabel: NSTextField?
    @MainActor private var connectionBadgeBox: NSBox?
    @MainActor private var displayPopup: NSPopUpButton?
    @MainActor private var displayHintBox: NSBox?
    @MainActor private var displayHintLabel: NSTextField?
    @MainActor private var screenStatusLabel: NSTextField?
    @MainActor private var axStatusLabel: NSTextField?
    @MainActor private var micStatusLabel: NSTextField?
    @MainActor private var qrImageView: NSImageView?
    @MainActor private var urlLabel: NSTextField?
    @MainActor private var apkStatusLabel: NSTextField?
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
            contentRect: NSRect(x: 0, y: 0, width: 540, height: 556),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        win.title = "Skydive Remote"
        win.titlebarAppearsTransparent = true
        win.isReleasedWhenClosed = false

        let rootView = NSView(frame: NSRect(x: 0, y: 0, width: 540, height: 556))
        rootView.translatesAutoresizingMaskIntoConstraints = false

        let mainStack = NSStackView()
        mainStack.orientation = .vertical
        mainStack.alignment = .leading
        mainStack.spacing = 14
        mainStack.translatesAutoresizingMaskIntoConstraints = false
        rootView.addSubview(mainStack)

        NSLayoutConstraint.activate([
            mainStack.topAnchor.constraint(equalTo: rootView.topAnchor, constant: 16),
            mainStack.leadingAnchor.constraint(equalTo: rootView.leadingAnchor, constant: 20),
            mainStack.trailingAnchor.constraint(equalTo: rootView.trailingAnchor, constant: -20),
            mainStack.bottomAnchor.constraint(lessThanOrEqualTo: rootView.bottomAnchor, constant: -18)
        ])

        // MARK: - Header Row (Title + Live Connection Pill)
        let headerRow = NSStackView()
        headerRow.orientation = .horizontal
        headerRow.alignment = .centerY
        headerRow.spacing = 10
        headerRow.translatesAutoresizingMaskIntoConstraints = false

        let titleColumn = NSStackView()
        titleColumn.orientation = .vertical
        titleColumn.alignment = .leading
        titleColumn.spacing = 2

        let titleLabel = makeLabel("Skydive Remote", size: 18, weight: .bold)
        let subtitleLabel = makeWrappingLabel(
            "Mac の配信画面切替・権限診断・Android QR ペアリング",
            size: 12,
            weight: .regular,
            color: .secondaryLabelColor
        )
        titleColumn.addArrangedSubview(titleLabel)
        titleColumn.addArrangedSubview(subtitleLabel)

        let badgeBox = NSBox()
        badgeBox.boxType = .custom
        badgeBox.cornerRadius = 11
        badgeBox.borderWidth = 1
        badgeBox.borderColor = NSColor.separatorColor
        badgeBox.fillColor = NSColor.controlBackgroundColor
        badgeBox.contentViewMargins = NSSize(width: 10, height: 4)
        badgeBox.translatesAutoresizingMaskIntoConstraints = false
        badgeBox.setContentHuggingPriority(.required, for: .horizontal)

        let badgeLbl = makeLabel("待機中", size: 11, weight: .semibold, color: .secondaryLabelColor)
        badgeLbl.translatesAutoresizingMaskIntoConstraints = false
        if let badgeContent = badgeBox.contentView {
            badgeContent.addSubview(badgeLbl)
            NSLayoutConstraint.activate([
                badgeLbl.topAnchor.constraint(equalTo: badgeContent.topAnchor),
                badgeLbl.bottomAnchor.constraint(equalTo: badgeContent.bottomAnchor),
                badgeLbl.leadingAnchor.constraint(equalTo: badgeContent.leadingAnchor),
                badgeLbl.trailingAnchor.constraint(equalTo: badgeContent.trailingAnchor)
            ])
        }

        let headerSpacer = NSView()
        headerSpacer.setContentHuggingPriority(.defaultLow, for: .horizontal)

        headerRow.addArrangedSubview(titleColumn)
        headerRow.addArrangedSubview(headerSpacer)
        headerRow.addArrangedSubview(badgeBox)

        mainStack.addArrangedSubview(headerRow)
        headerRow.widthAnchor.constraint(equalTo: mainStack.widthAnchor).isActive = true

        // MARK: - Card 1: Capture Display & Host Diagnostics
        let hostStack = NSStackView()
        hostStack.orientation = .vertical
        hostStack.alignment = .leading
        hostStack.spacing = 10
        hostStack.translatesAutoresizingMaskIntoConstraints = false

        let hostSectionTitle = makeLabel("キャプチャ画面・ホスト状態", size: 11, weight: .semibold, color: .secondaryLabelColor)
        hostStack.addArrangedSubview(hostSectionTitle)

        // Display Picker Row
        let displayRow = NSStackView()
        displayRow.orientation = .horizontal
        displayRow.alignment = .centerY
        displayRow.spacing = 8
        displayRow.translatesAutoresizingMaskIntoConstraints = false

        let displayCaption = makeLabel("送信画面", size: 12, weight: .medium)
        displayCaption.setContentHuggingPriority(.required, for: .horizontal)

        let popup = NSPopUpButton(frame: .zero, pullsDown: false)
        popup.target = self
        popup.action = #selector(handleDisplaySelectionChanged(_:))
        popup.setContentHuggingPriority(.defaultLow, for: .horizontal)
        popup.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        let refreshBtn = NSButton(title: "更新", target: self, action: #selector(handleRefresh))
        refreshBtn.bezelStyle = .rounded
        refreshBtn.controlSize = .regular
        refreshBtn.setContentHuggingPriority(.required, for: .horizontal)

        displayRow.addArrangedSubview(displayCaption)
        displayRow.addArrangedSubview(popup)
        displayRow.addArrangedSubview(refreshBtn)
        hostStack.addArrangedSubview(displayRow)
        displayRow.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true

        // Virtual display warning banner (hidden unless virtual is active while physical exists)
        let hintLbl = makeWrappingLabel("", size: 11, weight: .medium, color: .systemOrange)
        hintLbl.translatesAutoresizingMaskIntoConstraints = false
        let hintCard = makeCard(
            content: hintLbl,
            padding: NSEdgeInsets(top: 8, left: 10, bottom: 8, right: 10),
            fillColor: NSColor.systemOrange.withAlphaComponent(0.10),
            borderColor: NSColor.systemOrange.withAlphaComponent(0.45),
            cornerRadius: 8
        )
        hintCard.isHidden = true
        hostStack.addArrangedSubview(hintCard)
        hintCard.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true

        // Divider inside Card 1
        let innerDivider = makeSeparator()
        hostStack.addArrangedSubview(innerDivider)
        innerDivider.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true

        // Permission & Mic Status Rows
        let screenLbl = makeLabel("画面収録: 確認中...", size: 12, weight: .medium)
        let axLbl = makeLabel("アクセシビリティ: 確認中...", size: 12, weight: .medium)
        let micLbl = makeWrappingLabel("仮想マイク: 確認中...", size: 12, weight: .medium)

        let screenRow = makeStatusRow(label: screenLbl, buttonTitle: "設定を開く", action: #selector(openScreenRecordingSettings))
        let axRow = makeStatusRow(label: axLbl, buttonTitle: "設定を開く", action: #selector(openAccessibilitySettings))

        hostStack.addArrangedSubview(screenRow)
        hostStack.addArrangedSubview(axRow)
        hostStack.addArrangedSubview(micLbl)
        screenRow.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true
        axRow.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true
        micLbl.widthAnchor.constraint(equalTo: hostStack.widthAnchor).isActive = true

        let hostCard = makeCard(
            content: hostStack,
            padding: NSEdgeInsets(top: 14, left: 16, bottom: 14, right: 16)
        )
        mainStack.addArrangedSubview(hostCard)
        hostCard.widthAnchor.constraint(equalTo: mainStack.widthAnchor).isActive = true

        // MARK: - Card 2: Android QR Quick Pairing (Horizontal Split)
        let qrCardStack = NSStackView()
        qrCardStack.orientation = .vertical
        qrCardStack.alignment = .leading
        qrCardStack.spacing = 10
        qrCardStack.translatesAutoresizingMaskIntoConstraints = false

        let qrSectionTitle = makeLabel("Android クイックペアリング (QR)", size: 11, weight: .semibold, color: .secondaryLabelColor)
        qrCardStack.addArrangedSubview(qrSectionTitle)

        let qrBodyRow = NSStackView()
        qrBodyRow.orientation = .horizontal
        qrBodyRow.alignment = .centerY
        qrBodyRow.spacing = 16
        qrBodyRow.translatesAutoresizingMaskIntoConstraints = false

        // Crisp white quiet-zone container around QR code
        let qrView = NSImageView()
        qrView.imageScaling = .scaleProportionallyUpOrDown
        qrView.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            qrView.widthAnchor.constraint(equalToConstant: 148),
            qrView.heightAnchor.constraint(equalToConstant: 148)
        ])

        let qrFrame = makeCard(
            content: qrView,
            padding: NSEdgeInsets(top: 10, left: 10, bottom: 10, right: 10),
            fillColor: .white,
            borderColor: NSColor.black.withAlphaComponent(0.12),
            cornerRadius: 12
        )
        qrFrame.setContentHuggingPriority(.required, for: .horizontal)

        // Right column: description, URL, APK source, Copy button
        let qrInfoStack = NSStackView()
        qrInfoStack.orientation = .vertical
        qrInfoStack.alignment = .leading
        qrInfoStack.spacing = 8
        qrInfoStack.translatesAutoresizingMaskIntoConstraints = false

        let qrDesc = makeWrappingLabel(
            "Android カメラで読み取ると、APK ダウンロードと自動ペアリングを1画面で完了できます。",
            size: 12,
            weight: .regular,
            color: .secondaryLabelColor
        )

        let urlLbl = makeWrappingLabel("URL を生成中...", size: 11, weight: .medium, color: .labelColor)
        urlLbl.font = NSFont.monospacedSystemFont(ofSize: 11, weight: .medium)
        urlLbl.isSelectable = true

        let apkLbl = makeWrappingLabel("", size: 11, weight: .regular, color: .secondaryLabelColor)

        let copyBtn = NSButton(title: "セットアップ URL をコピー", target: self, action: #selector(handleCopyURL))
        copyBtn.bezelStyle = .rounded

        qrInfoStack.addArrangedSubview(qrDesc)
        qrInfoStack.addArrangedSubview(urlLbl)
        qrInfoStack.addArrangedSubview(apkLbl)
        qrInfoStack.addArrangedSubview(copyBtn)
        qrDesc.widthAnchor.constraint(equalTo: qrInfoStack.widthAnchor).isActive = true
        urlLbl.widthAnchor.constraint(equalTo: qrInfoStack.widthAnchor).isActive = true
        apkLbl.widthAnchor.constraint(equalTo: qrInfoStack.widthAnchor).isActive = true

        qrBodyRow.addArrangedSubview(qrFrame)
        qrBodyRow.addArrangedSubview(qrInfoStack)
        qrCardStack.addArrangedSubview(qrBodyRow)
        qrBodyRow.widthAnchor.constraint(equalTo: qrCardStack.widthAnchor).isActive = true

        let qrCard = makeCard(
            content: qrCardStack,
            padding: NSEdgeInsets(top: 14, left: 16, bottom: 14, right: 16)
        )
        mainStack.addArrangedSubview(qrCard)
        qrCard.widthAnchor.constraint(equalTo: mainStack.widthAnchor).isActive = true

        win.contentView = rootView

        self.window = win
        self.connectionBadgeLabel = badgeLbl
        self.connectionBadgeBox = badgeBox
        self.displayPopup = popup
        self.displayHintBox = hintCard
        self.displayHintLabel = hintLbl
        self.screenStatusLabel = screenLbl
        self.axStatusLabel = axLbl
        self.micStatusLabel = micLbl
        self.qrImageView = qrView
        self.urlLabel = urlLbl
        self.apkStatusLabel = apkLbl
        self.copyURLButton = copyBtn
    }

    @MainActor
    private func applyOnMain(_ model: ViewModel) {
        currentURL = model.setupURL
        if let url = model.setupURL {
            qrImageView?.image = Self.generateQRImage(from: url, size: 148)
            urlLabel?.stringValue = url
            copyURLButton?.isEnabled = true
        } else {
            qrImageView?.image = nil
            urlLabel?.stringValue = "LAN / Tailscale IP が検出されていません"
            copyURLButton?.isEnabled = false
        }

        // Connection badge
        if model.clientCount > 0 {
            connectionBadgeLabel?.stringValue = "● \(model.clientCount) 台接続中"
            connectionBadgeLabel?.textColor = .systemGreen
            connectionBadgeBox?.fillColor = NSColor.systemGreen.withAlphaComponent(0.14)
            connectionBadgeBox?.borderColor = NSColor.systemGreen.withAlphaComponent(0.45)
        } else {
            connectionBadgeLabel?.stringValue = "● 待機中"
            connectionBadgeLabel?.textColor = .secondaryLabelColor
            connectionBadgeBox?.fillColor = NSColor.controlBackgroundColor
            connectionBadgeBox?.borderColor = NSColor.separatorColor
        }

        // APK status
        apkStatusLabel?.stringValue = model.hasLocalApk
            ? "APK 配信元: Mac 内ローカル APK（高速インストール可）"
            : "APK 配信元: GitHub Releases 最新版へリダイレクト"

        // Capture Display selector
        if let popup = displayPopup {
            popup.removeAllItems()
            if model.availableDisplays.isEmpty {
                popup.addItem(withTitle: "ディスプレイを検出中...")
                popup.isEnabled = false
                displayHintBox?.isHidden = true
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
                    displayHintBox?.isHidden = false
                } else {
                    displayHintBox?.isHidden = true
                }
            }
        }

        // Permissions & Virtual Mic
        screenStatusLabel?.stringValue = "画面収録: " + (model.screenCaptureGranted ? "● 許可済" : "▲ 未許可（システム設定で許可）")
        screenStatusLabel?.textColor = model.screenCaptureGranted ? .systemGreen : .systemOrange

        axStatusLabel?.stringValue = "アクセシビリティ: " + (model.accessibilityGranted ? "● 許可済" : "▲ 未許可（システム設定で許可）")
        axStatusLabel?.textColor = model.accessibilityGranted ? .systemGreen : .systemOrange

        let micMode = model.autoMicSwitchEnabled ? "PTT 時のみ自動切替 ON" : "手動切替モード"
        let micName = model.virtualMicName.isEmpty ? "未検出" : model.virtualMicName
        micStatusLabel?.stringValue = "仮想マイク: \(micName)（\(micMode)）"
        micStatusLabel?.textColor = model.virtualMicName.isEmpty ? .systemOrange : .labelColor
    }

    // MARK: - UI Factory Helpers

    @MainActor
    private func makeCard(
        content: NSView,
        padding: NSEdgeInsets,
        fillColor: NSColor = NSColor.controlBackgroundColor,
        borderColor: NSColor = NSColor.separatorColor,
        cornerRadius: CGFloat = 12
    ) -> NSBox {
        let box = NSBox()
        box.boxType = .custom
        box.titlePosition = .noTitle
        box.cornerRadius = cornerRadius
        box.borderWidth = 1
        box.borderColor = borderColor
        box.fillColor = fillColor
        box.contentViewMargins = .zero
        box.translatesAutoresizingMaskIntoConstraints = false

        content.translatesAutoresizingMaskIntoConstraints = false
        if let container = box.contentView {
            container.addSubview(content)
            NSLayoutConstraint.activate([
                content.topAnchor.constraint(equalTo: container.topAnchor, constant: padding.top),
                content.bottomAnchor.constraint(equalTo: container.bottomAnchor, constant: -padding.bottom),
                content.leadingAnchor.constraint(equalTo: container.leadingAnchor, constant: padding.left),
                content.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -padding.right)
            ])
        }
        return box
    }

    @MainActor
    private func makeSeparator() -> NSBox {
        let line = NSBox()
        line.boxType = .separator
        line.translatesAutoresizingMaskIntoConstraints = false
        return line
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
        field.lineBreakMode = .byTruncatingTail
        return field
    }

    @MainActor
    private func makeWrappingLabel(
        _ text: String,
        size: CGFloat,
        weight: NSFont.Weight,
        color: NSColor = .labelColor
    ) -> NSTextField {
        let field = NSTextField(wrappingLabelWithString: text)
        field.font = NSFont.systemFont(ofSize: size, weight: weight)
        field.textColor = color
        field.usesSingleLineMode = false
        field.lineBreakMode = .byWordWrapping
        field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return field
    }

    @MainActor
    private func makeStatusRow(label: NSTextField, buttonTitle: String, action: Selector) -> NSStackView {
        let row = NSStackView()
        row.orientation = .horizontal
        row.alignment = .centerY
        row.spacing = 10
        row.translatesAutoresizingMaskIntoConstraints = false

        label.setContentHuggingPriority(.defaultLow, for: .horizontal)
        label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        let btn = NSButton(title: buttonTitle, target: self, action: action)
        btn.bezelStyle = .rounded
        btn.controlSize = .small
        btn.setContentHuggingPriority(.required, for: .horizontal)

        row.addArrangedSubview(label)
        row.addArrangedSubview(btn)
        return row
    }

    // MARK: - Actions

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
        copyURLButton?.title = "コピーしました ✓"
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
