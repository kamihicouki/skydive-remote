import Foundation
import Network
import SkydiveAnnotationCore

/// Lightweight local HTTP server (TCP via Network.framework) serving the one-scan QR
/// Android setup landing page (`/setup`) and direct local APK download (`/app.apk`).
final class SetupHttpServer {
    struct Configuration {
        let setupPort: UInt16
        let wsPort: UInt16
        let authToken: String?
        let explicitApkPath: String?
        let apkFallbackReleaseURL: String
    }

    private let config: Configuration
    private let queue = DispatchQueue(label: "jp.solutus.skydive.setup-http", qos: .utility)
    private var listener: NWListener?
    private let endpointsProvider: () -> [String]

    init(config: Configuration, endpointsProvider: @escaping () -> [String]) {
        self.config = config
        self.endpointsProvider = endpointsProvider
    }

    var resolvedLocalApkURL: URL? {
        Self.findLocalApkURL(explicitPath: config.explicitApkPath)
    }

    var hasLocalApk: Bool {
        resolvedLocalApkURL != nil
    }

    func currentSetupURL() -> String? {
        let summary = SetupPairingBuilder.classifyEndpoints(endpointsProvider())
        guard let host = summary.primaryLanIP ?? summary.tailscaleIP else { return nil }
        return SetupPairingBuilder.makeSetupURL(
            hostIP: host,
            setupPort: config.setupPort,
            token: config.authToken
        )
    }

    func start() throws {
        guard let nwPort = NWEndpoint.Port(rawValue: config.setupPort) else {
            throw NSError(domain: "SetupHttpServer", code: -1, userInfo: [
                NSLocalizedDescriptionKey: "無効なセットアップHTTPポート: \(config.setupPort)"
            ])
        }
        let params = NWParameters.tcp
        let nwListener = try NWListener(using: params, on: nwPort)
        nwListener.stateUpdateHandler = { [weak self] state in
            guard let self = self else { return }
            switch state {
            case .ready:
                let apkLabel = self.hasLocalApk ? "ローカルAPK配信有効" : "GitHub Releases 経由"
                if let url = self.currentSetupURL() {
                    print("[SetupHTTP] Android QR セットアップ待機中: \(url) (\(apkLabel))")
                } else {
                    print("[SetupHTTP] セットアップサーバー起動: http://0.0.0.0:\(self.config.setupPort)/setup (\(apkLabel))")
                }
            case .failed(let error):
                print("[SetupHTTP] リスナー失敗: \(error.localizedDescription)")
            default:
                break
            }
        }
        nwListener.newConnectionHandler = { [weak self] connection in
            self?.handleConnection(connection)
        }
        nwListener.start(queue: queue)
        self.listener = nwListener
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { [weak self] data, _, _, error in
            guard let self = self else {
                connection.cancel()
                return
            }
            if error != nil || data == nil {
                connection.cancel()
                return
            }
            let rawRequest = String(data: data!, encoding: .utf8) ?? ""
            let firstLine = rawRequest.split(separator: "\r\n", maxSplits: 1).first.map(String.init) ?? ""
            let parts = firstLine.split(separator: " ")
            let method = parts.count > 0 ? String(parts[0]).uppercased() : "GET"
            let rawTarget = parts.count > 1 ? String(parts[1]) : "/"
            let pathOnly = rawTarget.split(separator: "?", maxSplits: 1).first.map(String.init) ?? "/"

            if method != "GET" && method != "HEAD" {
                self.sendResponse(
                    connection: connection,
                    statusLine: "405 Method Not Allowed",
                    contentType: "text/plain; charset=utf-8",
                    body: Data("Method Not Allowed".utf8)
                )
                return
            }

            switch pathOnly {
            case "/", "/setup":
                let hostName = Host.current().localizedName ?? "MacBook"
                let summary = SetupPairingBuilder.classifyEndpoints(self.endpointsProvider())
                let html = SetupPairingBuilder.renderSetupHTML(
                    hostName: hostName,
                    lanHost: summary.primaryLanIP,
                    tailscaleHost: summary.tailscaleIP,
                    wsPort: self.config.wsPort,
                    token: self.config.authToken,
                    hasLocalApk: self.hasLocalApk,
                    apkFallbackReleaseURL: self.config.apkFallbackReleaseURL
                )
                self.sendResponse(
                    connection: connection,
                    statusLine: "200 OK",
                    contentType: "text/html; charset=utf-8",
                    body: method == "HEAD" ? Data() : Data(html.utf8),
                    explicitContentLength: html.utf8.count
                )

            case "/app.apk":
                if let apkURL = self.resolvedLocalApkURL, let apkData = try? Data(contentsOf: apkURL) {
                    self.sendResponse(
                        connection: connection,
                        statusLine: "200 OK",
                        contentType: "application/vnd.android.package-archive",
                        extraHeaders: [
                            "Content-Disposition": "attachment; filename=\"skydive-remote.apk\"",
                            "Cache-Control": "no-store"
                        ],
                        body: method == "HEAD" ? Data() : apkData,
                        explicitContentLength: apkData.count
                    )
                } else {
                    self.sendResponse(
                        connection: connection,
                        statusLine: "302 Found",
                        contentType: "text/plain; charset=utf-8",
                        extraHeaders: ["Location": self.config.apkFallbackReleaseURL],
                        body: Data("Redirecting to latest APK release...".utf8)
                    )
                }

            case "/health":
                let json = "{\"status\":\"ok\",\"hasLocalApk\":\(self.hasLocalApk ? "true" : "false")}"
                self.sendResponse(
                    connection: connection,
                    statusLine: "200 OK",
                    contentType: "application/json; charset=utf-8",
                    body: Data(json.utf8)
                )

            default:
                self.sendResponse(
                    connection: connection,
                    statusLine: "404 Not Found",
                    contentType: "text/plain; charset=utf-8",
                    body: Data("Not Found".utf8)
                )
            }
        }
    }

    private func sendResponse(
        connection: NWConnection,
        statusLine: String,
        contentType: String,
        extraHeaders: [String: String] = [:],
        body: Data,
        explicitContentLength: Int? = nil
    ) {
        let length = explicitContentLength ?? body.count
        var headerLines = [
            "HTTP/1.1 \(statusLine)",
            "Content-Type: \(contentType)",
            "Content-Length: \(length)",
            "Connection: close"
        ]
        for (key, value) in extraHeaders {
            headerLines.append("\(key): \(value)")
        }
        var payload = Data((headerLines.joined(separator: "\r\n") + "\r\n\r\n").utf8)
        payload.append(body)

        connection.send(content: payload, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    static func findLocalApkURL(explicitPath: String?) -> URL? {
        let fm = FileManager.default
        var candidates: [URL] = []

        if let explicit = explicitPath?.trimmingCharacters(in: .whitespacesAndNewlines), !explicit.isEmpty {
            candidates.append(URL(fileURLWithPath: (explicit as NSString).expandingTildeInPath))
        }
        if let bundleRes = Bundle.main.resourceURL {
            candidates.append(bundleRes.appendingPathComponent("skydive-remote.apk"))
        }

        let cwd = URL(fileURLWithPath: fm.currentDirectoryPath)
        candidates.append(cwd.appendingPathComponent("dist/skydive-remote.apk"))
        candidates.append(cwd.appendingPathComponent("../dist/skydive-remote.apk"))
        candidates.append(cwd.appendingPathComponent("android-app/app/build/outputs/apk/release/app-release.apk"))
        candidates.append(cwd.appendingPathComponent("android-app/app/build/outputs/apk/debug/app-debug.apk"))
        candidates.append(cwd.appendingPathComponent("../android-app/app/build/outputs/apk/release/app-release.apk"))
        candidates.append(cwd.appendingPathComponent("../android-app/app/build/outputs/apk/debug/app-debug.apk"))

        for url in candidates {
            if fm.fileExists(atPath: url.path) {
                return url
            }
        }
        return nil
    }
}
