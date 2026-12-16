import Foundation
import Darwin

struct HostCLIOptions {
    var port: UInt16 = 8787
    var deviceName: String = "BlackHole 2ch"
    var displayIndex: Int = 0
    var initialPreset: StreamPreset = .lan
    var token: String? = nil
    var listDevicesOnly: Bool = false
    var detectAnnotations: Bool = true
    var strictOpenAIOverlays: Bool = false
    var debugAnnotations: Bool = false

    static func parse() -> HostCLIOptions {
        var opts = HostCLIOptions()
        let args = Array(CommandLine.arguments.dropFirst())
        var i = 0
        while i < args.count {
            switch args[i] {
            case "--port", "-p":
                if i + 1 < args.count, let p = UInt16(args[i + 1]) {
                    opts.port = p
                    i += 1
                }
            case "--device", "-d":
                if i + 1 < args.count {
                    opts.deviceName = args[i + 1]
                    i += 1
                }
            case "--display":
                if i + 1 < args.count, let idx = Int(args[i + 1]) {
                    opts.displayIndex = idx
                    i += 1
                }
            case "--preset":
                if i + 1 < args.count {
                    opts.initialPreset = StreamPreset.from(mode: args[i + 1])
                    i += 1
                }
            case "--token":
                if i + 1 < args.count {
                    opts.token = args[i + 1]
                    i += 1
                }
            case "--no-annotation-detect":
                opts.detectAnnotations = false
            case "--strict-openai-overlays":
                opts.strictOpenAIOverlays = true
            case "--debug-annotations":
                opts.debugAnnotations = true
            case "--list-devices":
                opts.listDevicesOnly = true
            case "--help", "-h":
                printUsage()
                exit(0)
            default:
                break
            }
            i += 1
        }
        return opts
    }

    static func printUsage() {
        print("""
        Skydive Remote Mac Host (Phase 1 LAN / Phase 2 Tailscale Ready)

        使い方:
          swift run skydive-mac-host [オプション]

        オプション:
          --port, -p <PORT>          待受WebSocketポート (既定: 8787)
          --device, -d <NAME>        PTT音声の再生先仮想オーディオ名 (既定: "BlackHole 2ch")
          --display <INDEX>          キャプチャ対象ディスプレイ番号 (既定: 0)
          --preset <lan|mobile>      初期配信プリセット (既定: lan)
          --token <SECRET>           接続ハンドシェイク認証トークン (映像/音声/操作すべて保護)
          --no-annotation-detect     オーバーレイ注釈検出を無効化
          --strict-openai-overlays   OpenAI/ChatGPT/Skydive系プロセスのオーバーレイのみ監視
          --debug-annotations        オーバーレイ注釈検出の診断ログを表示
          --list-devices             利用可能なオーディオ出力デバイス一覧を表示して終了
        """)
    }
}

func localIPv4Addresses() -> [String] {
    var addresses: [String] = []
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return [] }
    defer { freeifaddrs(firstAddr) }

    var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
    while let current = ptr {
        let interface = current.pointee
        if let addr = interface.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
            let name = String(cString: interface.ifa_name)
            if name != "lo0" {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(
                    addr,
                    socklen_t(addr.pointee.sa_len),
                    &hostname,
                    socklen_t(hostname.count),
                    nil,
                    0,
                    NI_NUMERICHOST
                ) == 0 {
                    addresses.append("\(name): \(String(cString: hostname))")
                }
            }
        }
        ptr = interface.ifa_next
    }
    return addresses
}

// MARK: - Entry Point

let options = HostCLIOptions.parse()

if options.listDevicesOnly {
    print("=== 検出された macOS オーディオ出力デバイス ===")
    for dev in BlackHoleAudioOutput.listOutputDevices() {
        print(" - [ID \(dev.id)] \(dev.name) (\(Int(dev.nominalSampleRate)) Hz, \(dev.outputChannels) ch)")
    }
    exit(0)
}

print("====================================================")
print(" Skydive Remote Mac Host")
print("====================================================")

_ = ShortcutInjector.promptAccessibilityIfNeeded()

let blackHoleOutput = BlackHoleAudioOutput()
do {
    try blackHoleOutput.start(preferredDeviceSubstring: options.deviceName)
} catch {
    fputs("[エラー] \(error.localizedDescription)\n", stderr)
    exit(1)
}

let capturer = ScreenAndAudioCapturer()
let server = WebSocketRelayServer(
    authToken: options.token,
    annotationDetectionEnabled: options.detectAnnotations
)
let annotationDetector: OverlayAnnotationDetector? = options.detectAnnotations
    ? OverlayAnnotationDetector(
        strictOpenAIOnly: options.strictOpenAIOverlays,
        debugLogging: options.debugAnnotations
    )
    : nil

capturer.onVideoFrame = { [weak server] jpeg, cx, cy in
    server?.broadcastVideoFrame(jpegData: jpeg, cursorX: cx, cursorY: cy)
}

capturer.onAudioChunk = { [weak server] pcm in
    server?.broadcastSystemAudio(pcmData: pcm)
}

capturer.onDisplayRecovered = { [weak annotationDetector] recoveredDisplay in
    guard let annotationDetector = annotationDetector else { return }
    Task {
        await annotationDetector.stop()
        annotationDetector.start(display: recoveredDisplay)
    }
}

annotationDetector?.onAnnotationPayload = { [weak server] payload, target in
    server?.broadcastAnnotation(payload: payload, isActive: target.active)
}

server.onPttAudioPacket = { [weak blackHoleOutput] pcm in
    blackHoleOutput?.enqueuePCM24kMono(pcm)
}

server.onPttReleased = { [weak blackHoleOutput] in
    blackHoleOutput?.flushSilence()
}

server.onShortcutRequested = { [weak annotationDetector] action in
    annotationDetector?.notifyShortcut(action)
    ShortcutInjector.perform(action)
}

server.onPresetRequested = { [weak capturer] preset in
    capturer?.updatePreset(preset)
}

do {
    try server.start(port: options.port)
} catch {
    fputs("[エラー] サーバー起動失敗: \(error.localizedDescription)\n", stderr)
    exit(1)
}

let ips = localIPv4Addresses()
if !ips.isEmpty {
    print("[Network] Android アプリから以下のアドレスに接続できます (ポート \(options.port)):")
    for ip in ips {
        print("   • \(ip)")
    }
}
print("[Tip] macOS の「システム設定 → サウンド → 入力」を '\(blackHoleOutput.targetDeviceName)' に設定した状態で ChatGPT Skydive を起動してください。")
if options.detectAnnotations {
    print("[Annotation] オーバーレイ注釈検出: 有効 (\(options.strictOpenAIOverlays ? "OpenAI系限定" : "OpenAI系優先 + 非システムオーバーレイ"))")
}

Task {
    do {
        let display = try await capturer.start(displayIndex: options.displayIndex, preset: options.initialPreset)
        annotationDetector?.start(display: display)
    } catch {
        fputs("[エラー] ScreenCaptureKit 開始失敗: \(error.localizedDescription)\n", stderr)
        exit(1)
    }
}

signal(SIGINT, SIG_IGN)
let sigSource = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
sigSource.setEventHandler {
    print("\n[Host] 終了処理中...")
    server.stop()
    blackHoleOutput.stop()
    Task {
        await annotationDetector?.stop()
        await capturer.stop()
        exit(0)
    }
}
sigSource.resume()

dispatchMain()
