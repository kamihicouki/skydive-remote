import Foundation
import Network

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
/// - `0x02` (Mac -> Android): `[0x02][pcm_s16le_24khz_mono...]`
/// - `0x03` (Android -> Mac): `[0x03][pcm_s16le_24khz_mono...]` (Push-to-Talk active voice)
/// - `0x04` (Android -> Mac): `[0x04]` (Push-to-Talk released; flush virtual mic buffer immediately)
///
/// Text wire protocol (UTF-8 JSON):
/// - `{"type":"hello","host":"...","audioSampleRate":24000,"authRequired":false,"capabilities":["annotation_v1","auth_v1","remote_input_v1"]}`
/// - `{"type":"auth","token":"..."}` -> replies `{"type":"auth_ok"}` or `{"type":"auth_error","message":"..."}`
/// - `{"type":"annotation","active":true|false,"x":0.5,"y":0.5,"w":0.1,"h":0.1,"source":"overlay_pixels"}`
/// - `{"type":"shortcut","action":"toggle_voice"|"toggle_skydive"|"emergency_stop"}`
/// - `{"type":"input","action":"click"|"move"|"scroll"|"text"|"key", ...}`
/// - `{"type":"preset","mode":"lan"|"mobile"}`
/// - `{"type":"ping","ts":123456789}` -> replies `{"type":"pong","ts":123456789}`
final class WebSocketRelayServer {
    private final class ClientSession {
        let id = UUID()
        let connection: NWConnection
        var isSendingVideo: Bool = false
        var isAuthenticated: Bool

        init(connection: NWConnection, initiallyAuthenticated: Bool) {
            self.connection = connection
            self.isAuthenticated = initiallyAuthenticated
        }
    }

    var onPttAudioPacket: ((Data) -> Void)?
    var onPttReleased: (() -> Void)?
    var onShortcutRequested: ((ShortcutInjector.Action) -> Void)?
    var onRemoteInputRequested: ((RemoteInputCommand) -> Void)?
    var onPresetRequested: ((StreamPreset) -> Void)?
    var onClientCountChanged: ((Int) -> Void)?

    private var listener: NWListener?
    private let serverQueue = DispatchQueue(label: "jp.solutus.skydive.ws", qos: .userInteractive)
    private var clients: [UUID: ClientSession] = [:]
    private let clientsLock = NSLock()
    private let authToken: String?
    private let annotationDetectionEnabled: Bool
    private var latestActiveAnnotationPayload: [String: Any]?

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
        clientsLock.unlock()
        for session in active {
            session.connection.cancel()
        }
        onClientCountChanged?(0)
    }

    // MARK: - Broadcasting

    func broadcastVideoFrame(jpegData: Data, cursorX: UInt16, cursorY: UInt16) {
        let activeSessions = authenticatedSessions()
        guard !activeSessions.isEmpty else { return }

        var packet = Data(capacity: 5 + jpegData.count)
        packet.append(0x01)
        packet.append(UInt8((cursorX >> 8) & 0xFF))
        packet.append(UInt8(cursorX & 0xFF))
        packet.append(UInt8((cursorY >> 8) & 0xFF))
        packet.append(UInt8(cursorY & 0xFF))
        packet.append(jpegData)

        for session in activeSessions {
            serverQueue.async {
                guard !session.isSendingVideo else { return }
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

        var packet = Data(capacity: 1 + pcmData.count)
        packet.append(0x02)
        packet.append(pcmData)

        let meta = NWProtocolWebSocket.Metadata(opcode: .binary)
        let context = NWConnection.ContentContext(identifier: "audio", metadata: [meta])

        for session in activeSessions {
            session.connection.send(
                content: packet,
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
        let remainingAuthCount = clients.values.filter(\.isAuthenticated).count
        clientsLock.unlock()
        if removed != nil {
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
        var capabilities: [String] = ["auth_v1", "remote_input_v1"]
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
                let pcmPayload = data.subdata(in: (data.startIndex + 1)..<data.endIndex)
                onPttAudioPacket?(pcmPayload)
            }
        case 0x04:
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
            let ts = json["ts"] as? Int64 ?? 0
            sendJSON(["type": "pong", "ts": ts], to: session)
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
                        sendLatestActiveAnnotationIfPresent(to: session)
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
                sendLatestActiveAnnotationIfPresent(to: session)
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

        default:
            break
        }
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
