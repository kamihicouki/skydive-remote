import Foundation
import AppKit
import CoreGraphics
import ApplicationServices
import Darwin
import SkydiveAnnotationCore

struct HostCLIOptions {
    var port: UInt16 = 8787
    var setupPort: UInt16? = nil
    var deviceName: String = "BlackHole 2ch"
    var displayIndex: Int? = nil
    var initialPreset: StreamPreset = .auto
    var token: String? = nil
    var apkPath: String? = nil
    var listDevicesOnly: Bool = false
    var listDisplaysOnly: Bool = false
    var detectAnnotations: Bool = true
    var strictOpenAIOverlays: Bool = false
    var debugAnnotations: Bool = false
    var enableMenuBar: Bool = true
    var enableAutoMicSwitch: Bool = true
    var forceShowSetupWindow: Bool = false
    var suppressSetupWindow: Bool = false

    var resolvedSetupPort: UInt16 {
        setupPort ?? (port < UInt16.max ? port + 1 : 8788)
    }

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
            case "--setup-port":
                if i + 1 < args.count, let p = UInt16(args[i + 1]) {
                    opts.setupPort = p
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
            case "--apk":
                if i + 1 < args.count {
                    opts.apkPath = args[i + 1]
                    i += 1
                }
            case "--no-auto-mic-switch":
                opts.enableAutoMicSwitch = false
            case "--setup", "--show-setup":
                opts.forceShowSetupWindow = true
            case "--no-setup-window":
                opts.suppressSetupWindow = true
            case "--no-annotation-detect":
                opts.detectAnnotations = false
            case "--strict-openai-overlays":
                opts.strictOpenAIOverlays = true
            case "--debug-annotations":
                opts.debugAnnotations = true
            case "--no-menubar", "--headless":
                opts.enableMenuBar = false
            case "--list-devices":
                opts.listDevicesOnly = true
            case "--list-displays":
                opts.listDisplaysOnly = true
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
        Skydive Remote Mac Host v0.9.0 (Adaptive Streaming + QR Setup + Skydive AX Mic Control)

        使い方:
          swift run skydive-mac-host [オプション]

        オプション:
          --port, -p <PORT>          待受WebSocketポート (既定: 8787)
          --setup-port <PORT>        Android QRセットアップ / APK配信 HTTPポート (既定: PORT+1 = 8788)
          --device, -d <NAME>        PTT音声の再生先仮想オーディオ名 (既定: "BlackHole 2ch")
          --apk <PATH>               QRセットアップで直接配信する Android APK のパス
          --display <INDEX>          キャプチャ対象ディスプレイ番号 (既定: 物理/メイン画面を自動優先)
          --preset <auto|lan|mobile> 初期配信プリセット (既定: auto)
          --token <SECRET>           接続ハンドシェイク認証トークン (映像/音声/操作すべて保護)
          --no-auto-mic-switch       PTT押下時のみmacOSデフォルト入力を自動切替する機能を無効化
          --setup, --show-setup      起動時に Android QR セットアップ画面を表示
          --no-setup-window          起動時の自動セットアップ画面表示を抑止
          --no-menubar, --headless   macOS メニューバー常駐アイコンを無効化 (CLIのみ)
          --no-annotation-detect     オーバーレイ注釈検出を無効化
          --strict-openai-overlays   OpenAI/ChatGPT/Skydive系プロセスのオーバーレイのみ監視
          --debug-annotations        オーバーレイ注釈検出の診断ログを表示
          --list-devices             利用可能なオーディオ出力デバイス一覧を表示して終了
          --list-displays            検出されたディスプレイ一覧（物理/仮想・ID・解像度）を表示して終了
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

if options.listDisplaysOnly {
    let semaphore = DispatchSemaphore(value: 0)
    Task {
        do {
            let displays = try await ScreenAndAudioCapturer.listAvailableDisplays()
            print("=== 検出された macOS ディスプレイ (物理優先順) ===")
            for d in displays {
                let mainLabel = d.isMain ? " [MAIN]" : ""
                let kindLabel = d.isVirtual ? "virtual" : d.kind.rawValue
                print(" - [idx=\(d.index), id=\(d.id), \(kindLabel)\(mainLabel)] \(d.name) (\(d.width)x\(d.height))")
            }
        } catch {
            fputs("[エラー] ディスプレイ一覧の取得に失敗: \(error.localizedDescription)\n", stderr)
        }
        semaphore.signal()
    }
    semaphore.wait()
    exit(0)
}

print("====================================================")
print(" Skydive Remote Mac Host v0.9.0")
print("====================================================")

_ = ShortcutInjector.promptAccessibilityIfNeeded()

let blackHoleOutput = BlackHoleAudioOutput()
var blackHoleReady = false
do {
    try blackHoleOutput.start(preferredDeviceSubstring: options.deviceName)
    blackHoleReady = true
} catch {
    fputs("[警告] \(error.localizedDescription)\n", stderr)
    if !options.enableMenuBar {
        exit(1)
    }
}

let micSwitcher = DynamicInputDeviceSwitcher(
    preferredVirtualSubstring: options.deviceName,
    enabled: options.enableAutoMicSwitch && blackHoleReady
)

let capturer = ScreenAndAudioCapturer()
let server = WebSocketRelayServer(
    authToken: options.token,
    annotationDetectionEnabled: options.detectAnnotations
)
let setupHttpServer = SetupHttpServer(
    config: SetupHttpServer.Configuration(
        setupPort: options.resolvedSetupPort,
        wsPort: options.port,
        authToken: options.token,
        explicitApkPath: options.apkPath,
        apkFallbackReleaseURL: "https://github.com/kamihicouki/skydive-remote/releases"
    ),
    endpointsProvider: { localIPv4Addresses() }
)
let setupWindowController = SetupWindowController()

let annotationDetector: OverlayAnnotationDetector? = options.detectAnnotations
    ? OverlayAnnotationDetector(
        strictOpenAIOnly: options.strictOpenAIOverlays,
        debugLogging: options.debugAnnotations
    )
    : nil
enum ActivePttDriveTarget {
    case none
    case skydive
    case gemini
}

let skydiveController = SkydiveController()
let geminiVoiceController = GeminiVoiceController()
let frontmostMonitor = FrontmostAppMonitor(skydiveController: skydiveController)

let pttSessionLock = NSLock()
var isPttSessionActive = false
var pttGeneration: UInt64 = 0
var currentPttAutoMute: Bool = true
var currentPttAutoSubmit: Bool = true
var activePttDriveTarget: ActivePttDriveTarget = .none
var unmutedSkydiveInSession: Bool = false
var toggledGeminiInSession: Bool = false
var pendingPttReleaseItem: DispatchWorkItem? = nil

let inputQueue = DispatchQueue(label: "jp.solutus.skydive.input", qos: .userInteractive)
let menuBarController = MenuBarStatusController(enabled: options.enableMenuBar)
var activePresetName = options.initialPreset.name

let ips = localIPv4Addresses()

func makeSetupViewModel(clientCount: Int? = nil) -> SetupWindowController.ViewModel {
    SetupWindowController.ViewModel(
        setupURL: setupHttpServer.currentSetupURL(),
        hasLocalApk: setupHttpServer.hasLocalApk,
        screenCaptureGranted: CGPreflightScreenCaptureAccess(),
        accessibilityGranted: AXIsProcessTrusted(),
        virtualMicName: blackHoleReady ? blackHoleOutput.targetDeviceName : "",
        autoMicSwitchEnabled: micSwitcher.isEnabled,
        clientCount: clientCount ?? server.connectedClientCount,
        availableDisplays: capturer.latestCatalogSnapshot?.displays ?? [],
        activeDisplayId: capturer.latestCatalogSnapshot?.activeDisplayId ?? capturer.activeDisplay?.displayID
    )
}

func refreshMenuBarStatus(clientCount: Int? = nil) {
    let count = clientCount ?? server.connectedClientCount
    let snapshot = MenuBarStatusController.HostStatusSnapshot.withLivePermissions(
        port: options.port,
        endpoints: localIPv4Addresses(),
        clientCount: count,
        presetName: activePresetName,
        targetAudioDevice: blackHoleReady ? blackHoleOutput.targetDeviceName : "",
        autoMicSwitchEnabled: micSwitcher.isEnabled,
        isMicSwitchedNow: micSwitcher.isSwitchedToVirtualMic,
        availableDisplays: capturer.latestCatalogSnapshot?.displays ?? [],
        activeDisplayId: capturer.latestCatalogSnapshot?.activeDisplayId ?? capturer.activeDisplay?.displayID
    )
    menuBarController.updateStatus(snapshot)
    setupWindowController.update(with: makeSetupViewModel(clientCount: count))
}

func gracefulShutdown() {
    print("\n[Host] 終了処理中...")
    pttSessionLock.lock()
    pendingPttReleaseItem?.cancel()
    pendingPttReleaseItem = nil
    let shouldMuteSkydive = isPttSessionActive && currentPttAutoMute
    let toggledBySession = unmutedSkydiveInSession
    isPttSessionActive = false
    unmutedSkydiveInSession = false
    pttGeneration &+= 1
    pttSessionLock.unlock()

    if shouldMuteSkydive {
        skydiveController.muteAfterLiveVoice(toggledBySession: toggledBySession)
    }
    micSwitcher.restoreImmediately()
    frontmostMonitor.stop()
    setupWindowController.close()
    menuBarController.deactivate()
    setupHttpServer.stop()
    server.stop()
    blackHoleOutput.stop()
    Task {
        await annotationDetector?.stop()
        await capturer.stop()
        exit(0)
    }
}

micSwitcher.onStateChanged = { _ in
    refreshMenuBarStatus()
}

setupWindowController.onRefreshRequested = {
    refreshMenuBarStatus()
}

setupWindowController.onSelectDisplay = { [weak capturer] displayId in
    Task {
        do {
            _ = try await capturer?.selectDisplay(displayId: displayId, index: nil)
        } catch {
            fputs("[警告] セットアップ画面からのディスプレイ切替失敗: \(error.localizedDescription)\n", stderr)
        }
    }
}

capturer.activeCodecNeeds = { [weak server] in
    server?.activeCodecDemands() ?? (false, false, false)
}

capturer.onVideoFrame = { [weak server] jpeg, cx, cy in
    server?.broadcastVideoFrame(jpegData: jpeg, cursorX: cx, cursorY: cy)
}

capturer.onH264Frame = { [weak server] annexB, isKeyframe, cx, cy in
    server?.broadcastH264Frame(annexBData: annexB, isKeyframe: isKeyframe, cursorX: cx, cursorY: cy)
}

capturer.onCursorOnlyFrame = { [weak server] cx, cy in
    server?.broadcastCursorOnly(cursorX: cx, cursorY: cy)
}

capturer.onAudioChunk = { [weak server] pcm in
    server?.broadcastSystemAudio(pcmData: pcm)
}

capturer.onDisplayCatalogChanged = { [weak server] snapshot in
    server?.broadcastDisplayCatalog(payload: snapshot.toWirePayload())
    refreshMenuBarStatus()
}

capturer.onDisplayRecovered = { [weak annotationDetector] recoveredDisplay in
    refreshMenuBarStatus()
    guard let annotationDetector = annotationDetector else { return }
    Task {
        await annotationDetector.stop()
        annotationDetector.start(display: recoveredDisplay)
    }
}

annotationDetector?.onAnnotationPayload = { [weak server] payload, target in
    server?.broadcastAnnotation(payload: payload, isActive: target.active)
}

frontmostMonitor.hasConnectedClients = { [weak server] in
    (server?.connectedClientCount ?? 0) > 0
}
frontmostMonitor.onActiveTargetChanged = { [weak server] classification in
    server?.broadcastActiveTarget(payload: classification.toWirePayload())
}

server.onPttStarted = { [weak blackHoleOutput, weak micSwitcher, weak frontmostMonitor, weak annotationDetector, weak skydiveController, weak geminiVoiceController] target, autoMute, autoSubmit in
    pttSessionLock.lock()
    pendingPttReleaseItem?.cancel()
    pendingPttReleaseItem = nil
    let isNewSession = !isPttSessionActive
    if isNewSession {
        isPttSessionActive = true
        pttGeneration &+= 1
        currentPttAutoMute = autoMute
        currentPttAutoSubmit = autoSubmit
        activePttDriveTarget = .none
        unmutedSkydiveInSession = false
        toggledGeminiInSession = false
        // Hold BlackHole playback drain briefly so opening speech frames arriving during
        // the 40-180ms mic-activation handshake are buffered rather than lost.
        blackHoleOutput?.setDrainPaused(true)
    }
    let sessionGen = pttGeneration
    pttSessionLock.unlock()

    guard isNewSession else {
        micSwitcher?.activateForPtt()
        return
    }

    inputQueue.async {
        defer {
            blackHoleOutput?.setDrainPaused(false)
        }

        // 1. Switch macOS default input to BlackHole 2ch SYNCHRONOUSLY before starting Skydive or Web Gemini mic
        let micOutcome = micSwitcher?.activateForPttSync()
        if micOutcome?.didSwitchJustNow == true {
            usleep(45_000)
        }

        pttSessionLock.lock()
        let stillActive = isPttSessionActive && (pttGeneration == sessionGen)
        pttSessionLock.unlock()
        guard stillActive else { return }

        // 2. Resolve whether to drive OpenAI Skydive or Web Gemini direct microphone button
        let driveTarget: ActivePttDriveTarget
        switch target {
        case .skydive:
            driveTarget = .skydive
        case .gemini:
            driveTarget = .gemini
        case .auto:
            if let snapshot = frontmostMonitor?.currentSnapshot() {
                let classified = VoiceTargetClassifier.classify(snapshot: snapshot)
                switch classified.route {
                case .geminiAudio:
                    driveTarget = .gemini
                case .skydiveAudio:
                    driveTarget = .skydive
                case .textInjection:
                    driveTarget = .none
                }
            } else {
                driveTarget = .skydive
            }
        case .antigravity:
            driveTarget = .none
        }

        pttSessionLock.lock()
        if isPttSessionActive && pttGeneration == sessionGen {
            activePttDriveTarget = driveTarget
        }
        pttSessionLock.unlock()

        switch driveTarget {
        case .skydive:
            if let ctrl = skydiveController {
                let result = ctrl.ensureUnmutedForLiveVoice {
                    annotationDetector?.notifyShortcut(.toggleSkydive)
                }
                pttSessionLock.lock()
                if isPttSessionActive && pttGeneration == sessionGen {
                    unmutedSkydiveInSession = result.toggledBySession
                }
                pttSessionLock.unlock()
                frontmostMonitor?.publishCurrentImmediately()
            }

        case .gemini:
            if let gCtrl = geminiVoiceController {
                let result = gCtrl.ensureListening(frontmostMonitor: frontmostMonitor)
                pttSessionLock.lock()
                if isPttSessionActive && pttGeneration == sessionGen {
                    toggledGeminiInSession = result.toggledBySession
                }
                pttSessionLock.unlock()
                frontmostMonitor?.publishCurrentImmediately()
            }

        case .none:
            break
        }
    }
}

server.onPttAudioPacket = { [weak blackHoleOutput] pcm in
    blackHoleOutput?.enqueuePCM24kMono(pcm)
}

server.onPttReleased = { [weak blackHoleOutput, weak micSwitcher, weak skydiveController, weak geminiVoiceController, weak frontmostMonitor] in
    pttSessionLock.lock()
    guard isPttSessionActive else {
        pttSessionLock.unlock()
        return
    }
    isPttSessionActive = false
    let expectedGen = pttGeneration
    let shouldAutoMute = currentPttAutoMute
    let shouldAutoSubmit = currentPttAutoSubmit
    let driveTarget = activePttDriveTarget
    let toggledSkydive = unmutedSkydiveInSession
    let toggledGemini = toggledGeminiInSession
    activePttDriveTarget = .none
    unmutedSkydiveInSession = false
    toggledGeminiInSession = false
    pendingPttReleaseItem?.cancel()

    // Ensure drain gate is open so buffered audio finishes playing into BlackHole during the 260ms tail window
    blackHoleOutput?.setDrainPaused(false)

    let workItem = DispatchWorkItem {
        pttSessionLock.lock()
        let abortedByNewSession = isPttSessionActive || (pttGeneration != expectedGen)
        if !abortedByNewSession {
            pendingPttReleaseItem = nil
        }
        pttSessionLock.unlock()
        guard !abortedByNewSession else { return }

        switch driveTarget {
        case .skydive:
            if shouldAutoMute {
                skydiveController?.muteAfterLiveVoice(toggledBySession: toggledSkydive)
            }
        case .gemini:
            if shouldAutoMute {
                geminiVoiceController?.stopListening(
                    toggledBySession: toggledGemini,
                    autoSubmit: shouldAutoSubmit
                )
            }
        case .none:
            break
        }
        blackHoleOutput?.flushSilence()
        micSwitcher?.scheduleRestoreAfterPtt()
        frontmostMonitor?.publishCurrentImmediately()
    }
    pendingPttReleaseItem = workItem
    pttSessionLock.unlock()

    inputQueue.asyncAfter(deadline: .now() + .milliseconds(260), execute: workItem)
}

server.onVoiceTextRequested = { [weak frontmostMonitor, weak skydiveController, weak annotationDetector] target, text, submitReturn in
    inputQueue.async {
        let effectiveTarget: VoiceTargetMode
        if target == .auto, let snapshot = frontmostMonitor?.currentSnapshot() {
            let classified = VoiceTargetClassifier.classify(snapshot: snapshot)
            switch classified.resolvedTarget {
            case "skydive":
                effectiveTarget = .skydive
            case "antigravity":
                effectiveTarget = .antigravity
            case "gemini":
                effectiveTarget = .gemini
            default:
                effectiveTarget = .auto
            }
        } else {
            effectiveTarget = target
        }

        if effectiveTarget == .skydive {
            skydiveController?.injectTextIntoSkydive(text, submitWithReturn: submitReturn) {
                annotationDetector?.notifyShortcut(.toggleSkydive)
            }
            frontmostMonitor?.publishCurrentImmediately()
            return
        }

        let switched = frontmostMonitor?.activateTargetApp(effectiveTarget) ?? false
        if switched {
            usleep(180_000)
        }
        RemoteInputInjector.typeText(text, submitWithReturn: submitReturn)
        print("[TargetRouter] 音声テキスト入力完了 (target=\(effectiveTarget.rawValue), chars=\(text.count), submit=\(submitReturn))")
    }
}

server.onShortcutRequested = { [weak annotationDetector, weak skydiveController, weak frontmostMonitor] action in
    inputQueue.async {
        annotationDetector?.notifyShortcut(action)
        switch action {
        case .toggleVoice:
            skydiveController?.toggleMicrophoneManually {
                annotationDetector?.notifyShortcut(.toggleSkydive)
            }
            frontmostMonitor?.publishCurrentImmediately()
        case .emergencyStop:
            skydiveController?.stopSkydiveSession()
            frontmostMonitor?.publishCurrentImmediately()
        case .toggleSkydive:
            ShortcutInjector.perform(.toggleSkydive)
            usleep(120_000)
            frontmostMonitor?.publishCurrentImmediately()
        }
    }
}

server.onRemoteInputRequested = { [weak capturer] command in
    inputQueue.async {
        let displayID = capturer?.activeDisplay?.displayID ?? CGMainDisplayID()
        switch command {
        case .click(let x, let y, let button, let clicks):
            RemoteInputInjector.click(
                normalizedX: x,
                normalizedY: y,
                displayID: displayID,
                button: button,
                clickCount: clicks
            )
        case .move(let x, let y):
            RemoteInputInjector.move(normalizedX: x, normalizedY: y, displayID: displayID)
        case .scroll(let dx, let dy, let x, let y):
            RemoteInputInjector.scroll(
                deltaX: dx,
                deltaY: dy,
                normalizedX: x,
                normalizedY: y,
                displayID: displayID
            )
        case .text(let text, let submitReturn):
            RemoteInputInjector.typeText(text, submitWithReturn: submitReturn)
        case .key(let keyName):
            RemoteInputInjector.sendKey(name: keyName)
        }
    }
}

server.onPresetRequested = { [weak capturer] preset in
    activePresetName = preset.name
    capturer?.updatePreset(preset)
    refreshMenuBarStatus()
}

server.onZoomDetailChanged = { [weak capturer] boosted in
    capturer?.setZoomDetailBoost(boosted)
}

server.onKeyframeRequested = { [weak capturer] in
    capturer?.requestKeyframe()
}

server.onClientRttReported = { [weak capturer] rttMs in
    capturer?.recordClientRtt(ms: rttMs)
}

server.onBackpressureDrop = { [weak capturer] in
    capturer?.recordBackpressureDrop()
}

server.onClientCountChanged = { count in
    if count == 0 {
        pttSessionLock.lock()
        pendingPttReleaseItem?.cancel()
        pendingPttReleaseItem = nil
        let wasActive = isPttSessionActive
        let shouldMute = currentPttAutoMute
        let toggled = unmutedSkydiveInSession
        isPttSessionActive = false
        unmutedSkydiveInSession = false
        pttGeneration &+= 1
        pttSessionLock.unlock()

        if wasActive && shouldMute {
            inputQueue.async {
                skydiveController.muteAfterLiveVoice(toggledBySession: toggled)
            }
        }
        blackHoleOutput.flushSilence()
        micSwitcher.restoreImmediately()
    } else {
        frontmostMonitor.publishCurrentImmediately()
    }
    refreshMenuBarStatus(clientCount: count)
}

menuBarController.onToggleSkydive = { [weak annotationDetector, weak frontmostMonitor] in
    annotationDetector?.notifyShortcut(.toggleSkydive)
    ShortcutInjector.perform(.toggleSkydive)
    frontmostMonitor?.publishCurrentImmediately()
}

menuBarController.onEmergencyStop = { [weak annotationDetector, weak skydiveController, weak frontmostMonitor] in
    annotationDetector?.notifyShortcut(.emergencyStop)
    inputQueue.async {
        skydiveController?.stopSkydiveSession()
        frontmostMonitor?.publishCurrentImmediately()
    }
}

server.onDisplayListRequested = { [weak capturer] in
    Task {
        _ = try? await capturer?.refreshDisplayCatalog(reason: "refresh")
    }
}

server.onDisplaySelectRequested = { [weak capturer] displayId, index in
    Task {
        do {
            _ = try await capturer?.selectDisplay(displayId: displayId, index: index)
        } catch {
            fputs("[警告] ディスプレイ切替失敗: \(error.localizedDescription)\n", stderr)
        }
    }
}

menuBarController.onSelectDisplay = { [weak capturer] displayId in
    Task {
        do {
            _ = try await capturer?.selectDisplay(displayId: displayId, index: nil)
        } catch {
            fputs("[警告] メニューバーからのディスプレイ切替失敗: \(error.localizedDescription)\n", stderr)
        }
    }
}

menuBarController.onRefreshDisplays = { [weak capturer] in
    Task {
        _ = try? await capturer?.refreshDisplayCatalog(reason: "refresh")
    }
}

menuBarController.onSelectPreset = { [weak capturer] modeKey in
    let preset = StreamPreset.from(mode: modeKey)
    activePresetName = preset.name
    capturer?.updatePreset(preset)
    refreshMenuBarStatus()
}

menuBarController.onOpenSetupWindow = {
    setupWindowController.show(with: makeSetupViewModel())
}

menuBarController.onToggleAutoMicSwitch = { enabled in
    micSwitcher.setEnabled(enabled)
    refreshMenuBarStatus()
}

menuBarController.onQuitRequested = {
    gracefulShutdown()
}

frontmostMonitor.start()

do {
    try server.start(port: options.port)
} catch {
    fputs("[エラー] サーバー起動失敗: \(error.localizedDescription)\n", stderr)
    micSwitcher.restoreImmediately()
    exit(1)
}

do {
    try setupHttpServer.start()
} catch {
    fputs("[警告] セットアップ HTTP サーバー起動失敗: \(error.localizedDescription)\n", stderr)
}

if !ips.isEmpty {
    print("[Network] Android アプリから以下のアドレスに接続できます (ポート \(options.port)):")
    for ip in ips {
        print("   • \(ip)")
    }
}
if let setupURL = setupHttpServer.currentSetupURL() {
    print("[Setup] Android クイックセットアップ URL (QR): \(setupURL)")
}
if micSwitcher.isEnabled {
    print("[MicSwitch] 透過的マイク自動切替: 有効（普段のマイクのまま使用可。Android PTT押下中のみ '\(blackHoleOutput.targetDeviceName)' へ同期切替＋Skydive 自動ミュート解除）")
} else if blackHoleReady {
    print("[Tip] macOS の「システム設定 → サウンド → 入力」を '\(blackHoleOutput.targetDeviceName)' に設定した状態で ChatGPT Skydive を起動してください。")
}
if options.detectAnnotations {
    print("[Annotation] オーバーレイ注釈検出: 有効 (\(options.strictOpenAIOverlays ? "OpenAI系限定" : "OpenAI系優先 + 非システムオーバーレイ"))")
}

let initialSnapshot = MenuBarStatusController.HostStatusSnapshot.withLivePermissions(
    port: options.port,
    endpoints: ips,
    clientCount: 0,
    presetName: activePresetName,
    targetAudioDevice: blackHoleReady ? blackHoleOutput.targetDeviceName : "",
    autoMicSwitchEnabled: micSwitcher.isEnabled,
    isMicSwitchedNow: false
)
let menuBarActive = menuBarController.activateIfPossible(initialStatus: initialSnapshot)
if menuBarActive {
    print("[MenuBar] macOS メニューバー常駐ステータスアイコンを有効化しました。")
    let launchedAsAppBundle = Bundle.main.bundleURL.pathExtension.lowercased() == "app"
    let needsOnboarding = !CGPreflightScreenCaptureAccess() || !AXIsProcessTrusted() || !blackHoleReady
    if !options.suppressSetupWindow && (options.forceShowSetupWindow || launchedAsAppBundle || needsOnboarding) {
        setupWindowController.show(with: makeSetupViewModel(clientCount: 0))
    }
}

Task {
    do {
        let display = try await capturer.start(displayIndex: options.displayIndex, preset: options.initialPreset)
        annotationDetector?.start(display: display)
        refreshMenuBarStatus()
    } catch {
        fputs("[警告] ScreenCaptureKit 開始失敗: \(error.localizedDescription)\n", stderr)
        if !menuBarActive {
            micSwitcher.restoreImmediately()
            exit(1)
        } else {
            refreshMenuBarStatus()
        }
    }
}

signal(SIGINT, SIG_IGN)
let sigIntSource = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
sigIntSource.setEventHandler {
    gracefulShutdown()
}
sigIntSource.resume()

signal(SIGTERM, SIG_IGN)
let sigTermSource = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
sigTermSource.setEventHandler {
    gracefulShutdown()
}
sigTermSource.resume()

if menuBarActive {
    NSApplication.shared.run()
} else {
    dispatchMain()
}
