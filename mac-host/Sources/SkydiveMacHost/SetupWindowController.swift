import Foundation
import AppKit
import CoreImage

/// Native macOS Setup & Android QR onboarding window using AppKit + CoreImage (`CIQRCodeGenerator`).
/// Displays live macOS permission checks, dynamic mic status, and a scannable QR code that installs
/// the Android APK and auto-pairs via `skydive://pair`.
final class SetupWindowController: NSObject {
    struct ViewModel {
        let setupURL: String?
        let hasLocalApk: Bool
        let screenCaptureGranted: Bool
        let accessibilityGranted: Bool
        let virtualMicName: String
        let autoMicSwitchEnabled: Bool
        let clientCount: Int
    }

    var onRefreshRequested: (() -> Void)?

    @MainActor private var window: NSWindow?
    @MainActor private var qrImageView: NSImageView?
    @MainActor private var urlLabel: NSTextField?
    @MainActor private var apkStatusLabel: NSTextField?
    @MainActor private var screenStatusLabel: NSTextField?
    @MainActor private var axStatusLabel: NSTextField?
    @MainActor private var micStatusLabel: NSTextField?
    @MainActor private var connectionStatusLabel: NSTextField?
    @MainActor private var copyURLButton: NSButton?
    @MainActor private var currentURL: String?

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
                self?.window?.orderOut(nil)
            }
        }
    }

    @MainActor
    private func ensureWindowOnMain() {
        if window != nil { return }

        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 460, height: 590),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        win.title = "Skydive Remote セットアップ"
        win.isReleasedWhenClosed = false

        let contentView = NSView(frame: win.contentView?.bounds ?? NSRect(x: 0, y: 0, width: 460, height: 590))
        contentView.autoresizingMask = [.width, .height]

        let stack = NSStackView()
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 12
        stack.edgeInsets = NSEdgeInsets(top: 20, left: 24, bottom: 20, right: 24)
        stack.translatesAutoresizingMaskIntoConstraints = false
        contentView.addSubview(stack)

        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: contentView.topAnchor),
            stack.bottomAnchor.constraint(equalTo: contentView.bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor)
        ])

        let title = makeLabel("Android クイックセットアップ", size: 18, weight: .bold)
        let subtitle = makeLabel(
            "Android カメラで QR を読み取ると、APK ダウンロードと自動ペアリングを1画面で完了できます。",
            size: 12,
            weight: .regular,
            color: .secondaryLabelColor
        )
        subtitle.alignment = .center
        subtitle.maximumNumberOfLines = 2
        subtitle.preferredMaxLayoutWidth = 400

        let qrView = NSImageView()
        qrView.imageScaling = .scaleProportionallyUpOrDown
        qrView.wantsLayer = true
        qrView.layer?.backgroundColor = NSColor.white.cgColor
        qrView.layer?.cornerRadius = 12
        qrView.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            qrView.widthAnchor.constraint(equalToConstant: 210),
            qrView.heightAnchor.constraint(equalToConstant: 210)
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

        let divider = NSBox()
        divider.boxType = .separator
        divider.translatesAutoresizingMaskIntoConstraints = false
        divider.widthAnchor.constraint(equalToConstant: 400).isActive = true

        let statusBox = NSStackView()
        statusBox.orientation = .vertical
        statusBox.alignment = .leading
        statusBox.spacing = 8
        statusBox.translatesAutoresizingMaskIntoConstraints = false
        statusBox.widthAnchor.constraint(equalToConstant: 400).isActive = true

        let screenLbl = makeLabel("画面収録: 確認中...", size: 12, weight: .medium)
        let axLbl = makeLabel("アクセシビリティ: 確認中...", size: 12, weight: .medium)
        let micLbl = makeLabel("仮想マイク: 確認中...", size: 12, weight: .medium)
        let connLbl = makeLabel("Android 接続: 待機中", size: 12, weight: .medium)

        statusBox.addArrangedSubview(makeStatusRow(label: screenLbl, buttonTitle: "設定を開く", action: #selector(openScreenRecordingSettings)))
        statusBox.addArrangedSubview(makeStatusRow(label: axLbl, buttonTitle: "設定を開く", action: #selector(openAccessibilitySettings)))
        statusBox.addArrangedSubview(micLbl)
        statusBox.addArrangedSubview(connLbl)

        stack.addArrangedSubview(title)
        stack.addArrangedSubview(subtitle)
        stack.addArrangedSubview(qrView)
        stack.addArrangedSubview(urlLbl)
        stack.addArrangedSubview(apkLbl)
        stack.addArrangedSubview(actionRow)
        stack.addArrangedSubview(divider)
        stack.addArrangedSubview(statusBox)

        win.contentView = contentView

        self.window = win
        self.qrImageView = qrView
        self.urlLabel = urlLbl
        self.apkStatusLabel = apkLbl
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
            qrImageView?.image = Self.generateQRImage(from: url, size: 210)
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

        screenStatusLabel?.stringValue = "画面収録: " + (model.screenCaptureGranted ? "許可済" : "未許可（システム設定で許可してください）")
        axStatusLabel?.stringValue = "アクセシビリティ: " + (model.accessibilityGranted ? "許可済" : "未許可（システム設定で許可してください）")

        let micMode = model.autoMicSwitchEnabled ? "PTT 時のみ自動切替 ON" : "手動切替モード"
        let micName = model.virtualMicName.isEmpty ? "未検出" : model.virtualMicName
        micStatusLabel?.stringValue = "仮想マイク: \(micName)（\(micMode)）"

        connectionStatusLabel?.stringValue = model.clientCount > 0
            ? "Android 接続: \(model.clientCount) 台接続中"
            : "Android 接続: 待機中（QR スキャンまたは自動発見で接続）"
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
        row.widthAnchor.constraint(equalToConstant: 400).isActive = true

        let btn = NSButton(title: buttonTitle, target: self, action: action)
        btn.bezelStyle = .rounded
        btn.controlSize = .small
        btn.setContentHuggingPriority(.required, for: .horizontal)

        row.addArrangedSubview(label)
        row.addArrangedSubview(btn)
        return row
    }

    @MainActor
    @objc private func handleCopyURL() {
        guard let url = currentURL else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(url, forType: .string)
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
