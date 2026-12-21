import Foundation
import Network
import SkydiveAnnotationCore

/// Remote pointer, scroll, text, and key actions dispatched over JSON text frames (`"type": "input"`).
enum RemoteInputCommand {
    case click(x: Double, y: Double, button: RemoteInputInjector.MouseButton, clicks: Int)
    case move(x: Double, y: Double)
    case scroll(dx: Int32, dy: Int32, x: Double?, y: Double?)
    case text(String, submitReturn: Bool)
    case key(String)
}

/// Low-latency WebSocket relay server built on macOS Network.framework (TCP_NODELAY + Bonjour).
///
/// Binary wire protocol:
/// - `0x01` (Mac -> Android): `[0x01][cursorX_u16_be][cursorY_u16_be][jpeg_bytes...]`
/// - `0x02` (Mac -> Android): `[0x02][pcm_s16le_24khz_mono...]` (Legacy raw PCM system audio)
/// - `0x03` (Android -> Mac): `[0x03][pcm_s16le_24khz_mono...]` (Legacy raw PCM PTT voice)
/// - `0x04` (Android -> Mac): `[0x04]` (Push-to-Talk released; flush virtual mic buffer)
/// - `0x05` (Mac -> Android): `[0x05][cursorX_u16_be][cursorY_u16_be]` (Static-screen 5-byte cursor update)
/// - `0x06` (Mac -> Android): `[0x06][flags_u8][cursorX_u16_be][cursorY_u16_be][h264_annexB...]`
/// - `0x07` (Mac -> Android): `[0x07][ima_adpcm_4byte_header][packed_nibbles...]` (4:1 compressed system audio)
/// - `0x08` (Android -> Mac): `[0x08][ima_adpcm_4byte_header][packed_nibbles...]` (4:1 compressed PTT voice)
final class WebSocketRelayServer {
    private final class ClientSession {
        let id = UUID()
        let connection: NWConnection
        var isSendingVideo: Bool = false
        var isAuthenticated: Bool
        var supportsCursorOnly: Bool = false
        var prefersH264: Bool = false
        var prefersAdpcmAudio: Bool = false
        var wantsZoomDetail: Bool = false

        init(connection: NWConnection, initiallyAuthenticated: Bool) {
            self.connection = connection
            self.isAuthenticated = initiallyAuthenticated
        }
    }

    var onPttStarted: ((VoiceTargetMode, Bool, Bool) -> Void)?
    var onPttAudioPacket: ((Data) -> Void)?
    var onPttReleased: (() -> Void)?
    var onVoiceTextRequested: ((VoiceTargetMode, String, Bool) -> Void)?
    var onShortcutRequested: ((ShortcutInjector.Action) -> Void)?
    var onRemoteInputRequested: ((RemoteInputCommand) -> Void)?
    var onPresetRequested: ((StreamPreset) -> Void)?
    var onZoomDetailChanged: ((Bool) -> Void)?
    var onKeyframeRequested: (() -> Void)?
    var onClientRttReported: ((Int) -> Void)?
    var onBackpressureDrop: (() -> Void)?
    var onClientCountChanged: ((Int) -> Void)?
    var onDisplayListRequested: (() -> Void)?
    var onDisplaySelectRequested: ((_ displayId: UInt32?, _ index: Int?) -> Void)?

    private var listener: NWListener?
    private let serverQueue = DispatchQueue(label: "jp.solutus.skydive.ws", qos: .userInteractive)
    private var clients: [UUID: ClientSession] = [:]
    private let clientsLock = NSLock()
    private let authToken: String?
    private let annotationDetectionEnabled: Bool
    private var latestActiveAnnotationPayload: [String: Any]?
    private var latestActiveTargetPayload: [String: Any]?
    private var latestDisplayCatalogPayload: [String: Any]?

    private let audioCodecLock = NSLock()
    private let systemAdpcmEncoder = ImaAdpcmCodec.Encoder()
    private let pttAdpcmDecoder = ImaAdpcmCodec.Decoder()

    private var requiresAuth: Bool {
        if let token = authToken, !token.isEmpty {
            return true
        }
        return false
    }

    var connectedClientCount: Int {
        clientsLock.lock()
        defer { clientsLock.unlock() }
        return clients.values.filter(\.isAuthenticated).count
    }

    init(authToken: String? = nil, annotationDetectionEnabled: Bool = true) {
        self.authToken = authToken?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.annotationDetectionEnabled = annotationDetectionEnabled
    }

    /// Reports current authenticated client codec preferences so capturer only runs needed encoders.
    func activeCodecDemands() -> (hasClients: Bool, needsJpeg: Bool, needsH264: Bool) {
        clientsLock.lock()
        defer { clientsLock.unlock() }
        var hasClients = false
        var needsJpeg = false
        var needsH264 = false
        for session in clients.values where session.isAuthenticated {
            hasClients = true
            if session.prefersH264 {
                needsH264 = true
            } else {
                needsJpeg = true
            }
        }
        return (hasClients, needsJpeg, needsH264)
    }

    func start(port: UInt16) throws {
        let params = NWParameters.tcp
        if let tcpOptions = params.defaultProtocolStack.transportProtocol as? NWProtocolTCP.Options {
            tcpOptions.noDelay = true
            tcpOptions.enableKeepalive = true
            tcpOptions.keepaliveIdle = 15
        }

        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.autoReplyPing = true
        wsOptions.maximumMessageSize = 4 * 1024 * 1024
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw NSError(domain: "WebSocketRelayServer", code: -1, userInfo: [
                NSLocalizedDescriptionKey: "無効なポート番号です: \(port)"
            ])
        }

        let nwListener = try NWListener(using: params, on: nwPort)
        let hostLabel = Host.current().localizedName ?? "MacBook-Skydive"
        nwListener.service = NWListener.Service(name: hostLabel, type: "_skydive-remote._tcp")

        nwListener.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                let authLabel = (self?.requiresAuth == true) ? "トークン認証必須" : "LAN信頼モード"
                print("[Server] WebSocket 待受開始: ws://0.0.0.0:\(port) (Bonjour: \(hostLabel)._skydive-remote._tcp, \(authLabel))")
            case .failed(let error):
                print("[Server] リスナー失敗: \(error.localizedDescription)")
            default:
                break
            }
        }

        nwListener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection)
        }

        nwListener.start(queue: serverQueue)
        self.listener = nwListener
    }

    func stop() {
        listener?.cancel()
        listener = nil
        clientsLock.lock()
        let active = Array(clients.values)
        clients.removeAll()
        latestActiveAnnotationPayload = nil
        latestActiveTargetPayload = nil
        clientsLock.unlock()
        for session in active {
            session.connection.cancel()
        }
        onZoomDetailChanged?(false)
        onClientCountChanged?(0)
    }

    // MARK: - Broadcasting

    func broadcastVideoFrame(jpegData: Data, cursorX: UInt16, cursorY: UInt16) {
        let jpegSessions = authenticatedSessions().filter { !$0.prefersH264 }
        guard !jpegSessions.isEmpty else { return }

        var packet = Data(capacity: 5 + jpegData.count)
        packet.append(0x01)
        packet.append(UInt8((cursorX >> 8) & 0xFF))
        packet.append(UInt8(cursorX & 0xFF))
        packet.append(UInt8((cursorY >> 8) & 0xFF))
        packet.append(UInt8(cursorY & 0xFF))
        packet.append(jpegData)

        sendBinaryVideoPacket(packet, to: jpegSessions, requestKeyframeOnDrop: false)
    }

    func broadcastH264Frame(annexBData: Data, isKeyframe: Bool, cursorX: UInt16, cursorY: UInt16) {
        let h264Sessions = authenticatedSessions().filter { $0.prefersH264 }
        guard !h264Sessions.isEmpty else { return }

        let packet = H264HardwareEncoder.makeWirePacket(
            annexBData: annexBData,
            isKeyframe: isKeyframe,
            cursorX: cursorX,
            cursorY: cursorY
        )
        sendBinaryVideoPacket(packet, to: h264Sessions, requestKeyframeOnDrop: true)
    }

    func broadcastCursorOnly(cursorX: UInt16, cursorY: UInt16) {
        let cursorSessions = authenticatedSessions().filter { $0.supportsCursorOnly }
        guard !cursorSessions.isEmpty else { return }

        let packet = FrameChangeDetector.makeCursorOnlyPacket(cursorX: cursorX, cursorY: cursorY)
        let meta = NWProtocolWebSocket.Metadata(opcode: .binary)
        let context = NWConnection.ContentContext(identifier: "cursor", metadata: [meta])
        for session in cursorSessions {
            session.connection.send(
                content: packet,
                contentContext: context,
                isComplete: true,
                completion: .idempotent
            )
        }
    }

    private func sendBinaryVideoPacket(_ packet: Data, to sessions: [ClientSession], requestKeyframeOnDrop: Bool) {
        for session in sessions {
            serverQueue.async { [weak self] in
                if session.isSendingVideo {
                    self?.onBackpressureDrop?()
                    if requestKeyframeOnDrop {
                        self?.onKeyframeRequested?()
                    }
                    return
                }
                session.isSendingVideo = true
                let meta = NWProtocolWebSocket.Metadata(opcode: .binary)
                let context = NWConnection.ContentContext(identifier: "video", metadata: [meta])
                session.connection.send(
                    content: packet,
                    contentContext: context,
                    isComplete: true,
                    completion: .contentProcessed { _ in
                        session.isSendingVideo = false
                    }
                )
            }
        }
    }

    func broadcastSystemAudio(pcmData: Data) {
        let activeSessions = authenticatedSessions()
        guard !activeSessions.isEmpty else { return }

        let adpcmSessions = activeSessions.filter { $0.prefersAdpcmAudio }
        let rawSessions = activeSessions.filter { !$0.prefersAdpcmAudio }

        let meta = NWProtocolWebSocket.Metadata(opcode: .binary)
        let context = NWConnection.ContentContext(identifier: "audio", metadata: [meta])

        if !adpcmSessions.isEmpty {
            audioCodecLock.lock()
            let adpcmPacket = systemAdpcmEncoder.encodeToWirePacket(
                pcmS16LE: pcmData,
                packetType: ImaAdpcmCodec.systemAudioPacketType
            )
            audioCodecLock.unlock()

            if !adpcmPacket.isEmpty {
                for session in adpcmSessions {
                    session.connection.send(
                        content: adpcmPacket,
                        contentContext: context,
                        isComplete: true,
                        completion: .idempotent
                    )
                }
            }
        }

        if !rawSessions.isEmpty {
            var rawPacket = Data(capacity: 1 + pcmData.count)
            rawPacket.append(0x02)
            rawPacket.append(pcmData)
            for session in rawSessions {
                session.connection.send(
                    content: rawPacket,
                    contentContext: context,
                    isComplete: true,
                    completion: .idempotent
                )
            }
        }
    }

    func broadcastDisplayCatalog(payload: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        clientsLock.lock()
        latestDisplayCatalogPayload = payload
        let activeSessions = clients.values.filter(\.isAuthenticated)
        clientsLock.unlock()
        guard !activeSessions.isEmpty else { return }

        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "json", metadata: [meta])
        for session in activeSessions {
            session.connection.send(
                content: data,
                contentContext: context,
                isComplete: true,
                completion: .idempotent
            )
        }
    }

    func broadcastActiveTarget(payload: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        clientsLock.lock()
        latestActiveTargetPayload = payload
        let activeSessions = clients.values.filter(\.isAuthenticated)
        clientsLock.unlock()
        guard !activeSessions.isEmpty else { return }

        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "json", metadata: [meta])
        for session in activeSessions {
            session.connection.send(
                content: data,
                contentContext: context,
                isComplete: true,
                completion: .idempotent
            )
        }
    }

    func broadcastAnnotation(payload: [String: Any], isActive: Bool) {
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        clientsLock.lock()
        latestActiveAnnotationPayload = isActive ? payload : nil
        let activeSessions = clients.values.filter(\.isAuthenticated)
        clientsLock.unlock()
        guard !activeSessions.isEmpty else { return }

        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "json", metadata: [meta])
        for session in activeSessions {
            session.connection.send(
                content: data,
                contentContext: context,
                isComplete: true,
                completion: .idempotent
            )
        }
    }

    private func authenticatedSessions() -> [ClientSession] {
        clientsLock.lock()
        defer { clientsLock.unlock() }
        return clients.values.filter(\.isAuthenticated)
    }

    // MARK: - Client Handling

    private func accept(_ connection: NWConnection) {
        let session = ClientSession(connection: connection, initiallyAuthenticated: !requiresAuth)
        clientsLock.lock()
        clients[session.id] = session
        clientsLock.unlock()

        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                print("[Server] Android クライアント接続: \(connection.endpoint)")
                self?.sendHello(to: session)
                if session.isAuthenticated {
                    self?.onKeyframeRequested?()
                    self?.notifyAuthenticatedClientCount()
                }
                self?.receiveNext(from: session)
            case .failed(let err):
                print("[Server] クライアント切断 (\(err.localizedDescription))")
                self?.removeSession(session.id)
            case .cancelled:
                self?.removeSession(session.id)
            default:
                break
            }
        }
        connection.start(queue: serverQueue)
    }

    private func removeSession(_ id: UUID) {
        clientsLock.lock()
        let removed = clients.removeValue(forKey: id)
        let authSessions = clients.values.filter(\.isAuthenticated)
        let remainingAuthCount = authSessions.count
        let anyZoomBoost = authSessions.contains(where: \.wantsZoomDetail)
        clientsLock.unlock()
        if removed != nil {
            onZoomDetailChanged?(anyZoomBoost)
            if remainingAuthCount == 0 {
                onPttReleased?()
            }
            onClientCountChanged?(remainingAuthCount)
            print("[Server] クライアント終了 (残り認証済接続数: \(remainingAuthCount))")
        }
    }

    private func notifyAuthenticatedClientCount() {
        onClientCountChanged?(connectedClientCount)
    }

    private func sendHello(to session: ClientSession) {
        var capabilities: [String] = [
            "auth_v1",
            "remote_input_v1",
            "cursor_only_v1",
            "adaptive_v1",
            "adpcm_audio_v1",
            "h264_v1",
            "dynamic_mic_v1",
            "voice_targets_v1",
            "skydive_mic_ctrl_v1",
            "zoom_detail_v1",
            "display_select_v1"
        ]
        if annotationDetectionEnabled {
            capabilities.insert("annotation_v1", at: 0)
        }
        let payload: [String: Any] = [
            "type": "hello",
            "host": Host.current().localizedName ?? "MacBook",
            "audioSampleRate": 24000,
            "authRequired": requiresAuth,
            "capabilities": capabilities
        ]
        sendJSON(payload, to: session)

        if session.isAuthenticated {
            sendLatestActiveAnnotationIfPresent(to: session)
            sendLatestActiveTargetIfPresent(to: session)
            sendLatestDisplayCatalogIfPresent(to: session)
        }
    }

    private func sendLatestActiveAnnotationIfPresent(to session: ClientSession) {
        clientsLock.lock()
        let activeAnnotation = latestActiveAnnotationPayload
        clientsLock.unlock()
        if let activeAnnotation = activeAnnotation {
            sendJSON(activeAnnotation, to: session)
        }
    }

    private func sendLatestActiveTargetIfPresent(to session: ClientSession) {
        clientsLock.lock()
        let activeTarget = latestActiveTargetPayload
        clientsLock.unlock()
        if let activeTarget = activeTarget {
            sendJSON(activeTarget, to: session)
        }
    }

    private func sendLatestDisplayCatalogIfPresent(to session: ClientSession) {
        clientsLock.lock()
        let catalog = latestDisplayCatalogPayload
        clientsLock.unlock()
        if let catalog = catalog {
            sendJSON(catalog, to: session)
        }
    }

    private func sendJSON(_ object: [String: Any], to session: ClientSession, completion: (() -> Void)? = nil) {
        guard let data = try? JSONSerialization.data(withJSONObject: object) else {
            completion?()
            return
        }
        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "json", metadata: [meta])
        if let completion = completion {
            session.connection.send(
                content: data,
                contentContext: context,
                isComplete: true,
                completion: .contentProcessed { _ in completion() }
            )
        } else {
            session.connection.send(content: data, contentContext: context, isComplete: true, completion: .idempotent)
        }
    }

    private func rejectUnauthenticated(_ session: ClientSession, message: String) {
        print("[Server] 認証失敗のためクライアントを切断: \(session.connection.endpoint)")
        sendJSON(["type": "auth_error", "message": message], to: session) { [weak self] in
            session.connection.cancel()
            self?.removeSession(session.id)
        }
    }

    private func receiveNext(from session: ClientSession) {
        session.connection.receiveMessage { [weak self] content, context, _, error in
            guard let self = self else { return }

            if let error = error {
                print("[Server] 受信エラー: \(error.localizedDescription)")
                session.connection.cancel()
                self.removeSession(session.id)
                return
            }

            if let data = content, !data.isEmpty,
               let wsMeta = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata {
                switch wsMeta.opcode {
                case .binary:
                    self.handleBinaryFrame(data, from: session)
                case .text:
                    self.handleTextFrame(data, from: session)
                case .close:
                    session.connection.cancel()
                    self.removeSession(session.id)
                    return
                default:
                    break
                }
            }

            self.receiveNext(from: session)
        }
    }

    private func handleBinaryFrame(_ data: Data, from session: ClientSession) {
        guard session.isAuthenticated else { return }
        let packetType = data[data.startIndex]
        switch packetType {
        case 0x03:
            if data.count > 1 {
                onPttStarted?(.skydive, true, true)
                let pcmPayload = data.subdata(in: (data.startIndex + 1)..<data.endIndex)
                onPttAudioPacket?(pcmPayload)
            }

        case ImaAdpcmCodec.pttAudioPacketType: // 0x08
            if data.count > 1 + ImaAdpcmCodec.blockHeaderSize {
                let adpcmPayload = data.subdata(in: (data.startIndex + 1)..<data.endIndex)
                audioCodecLock.lock()
                let decodedPcm = pttAdpcmDecoder.decodeToPcmS16LE(adpcmPayload: adpcmPayload)
                audioCodecLock.unlock()
                if !decodedPcm.isEmpty {
                    onPttStarted?(.skydive, true, true)
                    onPttAudioPacket?(decodedPcm)
                }
            }

        case 0x04:
            audioCodecLock.lock()
            pttAdpcmDecoder.reset()
            audioCodecLock.unlock()
            onPttReleased?()

        default:
            break
        }
    }

    private func handleTextFrame(_ data: Data, from session: ClientSession) {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = json["type"] as? String else {
            return
        }

        if type == "ping" {
            let ts = (json["ts"] as? NSNumber)?.int64Value ?? 0
            sendJSON(["type": "pong", "ts": ts], to: session)
            if session.isAuthenticated, let rtt = (json["rtt"] as? NSNumber)?.intValue, rtt > 0 {
                onClientRttReported?(rtt)
            }
            return
        }

        if type == "auth" {
            if let requiredToken = authToken, !requiredToken.isEmpty {
                let provided = (json["token"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                if provided == requiredToken {
                    let wasAuthenticated = session.isAuthenticated
                    session.isAuthenticated = true
                    sendJSON(["type": "auth_ok"], to: session)
                    if !wasAuthenticated {
                        onKeyframeRequested?()
                        sendLatestActiveAnnotationIfPresent(to: session)
                        sendLatestActiveTargetIfPresent(to: session)
                        sendLatestDisplayCatalogIfPresent(to: session)
                        notifyAuthenticatedClientCount()
                        print("[Server] クライアント認証成功: \(session.connection.endpoint)")
                    }
                } else {
                    rejectUnauthenticated(session, message: "認証トークンが一致しません")
                }
            } else {
                session.isAuthenticated = true
                sendJSON(["type": "auth_ok"], to: session)
            }
            return
        }

        if let requiredToken = authToken, !requiredToken.isEmpty, !session.isAuthenticated {
            let inlineToken = (json["token"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            if inlineToken == requiredToken {
                session.isAuthenticated = true
                onKeyframeRequested?()
                sendLatestActiveAnnotationIfPresent(to: session)
                sendLatestActiveTargetIfPresent(to: session)
                sendLatestDisplayCatalogIfPresent(to: session)
                notifyAuthenticatedClientCount()
            } else {
                rejectUnauthenticated(session, message: "認証トークンが必要です")
                return
            }
        }

        switch type {
        case "shortcut":
            if let actionStr = json["action"] as? String,
               let action = ShortcutInjector.Action(rawValue: actionStr) {
                onShortcutRequested?(action)
            }

        case "input":
            handleRemoteInputJSON(json)

        case "preset":
            if let mode = json["mode"] as? String {
                onPresetRequested?(StreamPreset.from(mode: mode))
            }

        case "stream_config":
            applyClientStreamConfig(json, to: session)

        case "request_keyframe":
            onKeyframeRequested?()

        case "list_displays":
            onDisplayListRequested?()

        case "select_display":
            let rawDisplayId = (json["displayId"] as? NSNumber)?.uint32Value
            let rawIndex = (json["index"] as? NSNumber)?.intValue
            onDisplaySelectRequested?(rawDisplayId, rawIndex)

        case "ptt_start":
            let target = VoiceTargetMode.from(wireValue: json["target"] as? String)
            let autoMute = (json["autoMute"] as? Bool) ?? true
            let autoSubmit = (json["autoSubmit"] as? Bool) ?? true
            onPttStarted?(target, autoMute, autoSubmit)

        case "voice_text":
            if let text = json["text"] as? String, !text.isEmpty {
                let target = VoiceTargetMode.from(wireValue: json["target"] as? String)
                let submit = (json["submit"] as? Bool) ?? true
                onVoiceTextRequested?(target, text, submit)
            }

        default:
            break
        }
    }

    private func applyClientStreamConfig(_ json: [String: Any], to session: ClientSession) {
        clientsLock.lock()
        if let cursorOnly = json["cursorOnly"] as? Bool {
            session.supportsCursorOnly = cursorOnly
        }
        if let adpcm = json["adpcmAudio"] as? Bool {
            session.prefersAdpcmAudio = adpcm
        }
        if let codec = (json["videoCodec"] as? String)?.lowercased() {
            session.prefersH264 = (codec == "h264")
        }
        if let zoomDetail = json["zoomDetail"] as? Bool {
            session.wantsZoomDetail = zoomDetail
        }
        let anyZoomBoost = clients.values.contains(where: { $0.isAuthenticated && $0.wantsZoomDetail })
        clientsLock.unlock()

        if let mode = json["preset"] as? String {
            onPresetRequested?(StreamPreset.from(mode: mode))
        }
        onZoomDetailChanged?(anyZoomBoost)
        onKeyframeRequested?()
    }

    private func handleRemoteInputJSON(_ json: [String: Any]) {
        guard let action = json["action"] as? String else { return }
        switch action {
        case "click":
            guard let x = (json["x"] as? NSNumber)?.doubleValue,
                  let y = (json["y"] as? NSNumber)?.doubleValue else { return }
            let btnStr = (json["button"] as? String) ?? "left"
            let btn = RemoteInputInjector.MouseButton(rawValue: btnStr) ?? .left
            let clicks = (json["clicks"] as? NSNumber)?.intValue ?? 1
            onRemoteInputRequested?(.click(x: x, y: y, button: btn, clicks: clicks))

        case "move":
            guard let x = (json["x"] as? NSNumber)?.doubleValue,
                  let y = (json["y"] as? NSNumber)?.doubleValue else { return }
            onRemoteInputRequested?(.move(x: x, y: y))

        case "scroll":
            let dx = Int32(clamping: (json["dx"] as? NSNumber)?.intValue ?? 0)
            let dy = Int32(clamping: (json["dy"] as? NSNumber)?.intValue ?? 0)
            let x = (json["x"] as? NSNumber)?.doubleValue
            let y = (json["y"] as? NSNumber)?.doubleValue
            onRemoteInputRequested?(.scroll(dx: dx, dy: dy, x: x, y: y))

        case "text":
            guard let text = json["text"] as? String, !text.isEmpty else { return }
            let submit = (json["submit"] as? Bool) ?? false
            onRemoteInputRequested?(.text(text, submitReturn: submit))

        case "key":
            guard let key = json["key"] as? String, !key.isEmpty else { return }
            onRemoteInputRequested?(.key(key))

        default:
            break
        }
    }
}
