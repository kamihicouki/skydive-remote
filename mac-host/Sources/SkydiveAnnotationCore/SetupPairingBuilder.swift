import Foundation

/// Pure helpers for building Android one-scan QR setup URLs, `skydive://pair` deep links,
/// and the mobile-friendly local setup landing page served by Skydive Mac Host.
public enum SetupPairingBuilder {
    public struct EndpointSummary: Equatable {
        public let primaryLanIP: String?
        public let tailscaleIP: String?

        public init(primaryLanIP: String?, tailscaleIP: String?) {
            self.primaryLanIP = primaryLanIP
            self.tailscaleIP = tailscaleIP
        }
    }

    /// Classifies raw `"en0: 192.168.1.10"` or bare `"192.168.1.10"` IPv4 entries into
    /// a preferred LAN IP (Wi-Fi/Ethernet) and an optional Tailscale IP (`100.64.0.0/10`).
    public static func classifyEndpoints(_ rawEndpoints: [String]) -> EndpointSummary {
        var preferredLan: String?
        var fallbackLan: String?
        var tailscale: String?

        for raw in rawEndpoints {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }

            let iface: String
            let ip: String
            if let sep = trimmed.range(of: ": ") {
                iface = String(trimmed[..<sep.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
                ip = String(trimmed[sep.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
            } else {
                iface = ""
                ip = trimmed
            }

            guard isValidIPv4(ip) else { continue }
            if ip.hasPrefix("127.") || ip.hasPrefix("169.254.") { continue }

            if isTailscaleIPv4(ip) {
                if tailscale == nil {
                    tailscale = ip
                }
                continue
            }

            if iface == "en0" || iface == "en1" {
                if preferredLan == nil {
                    preferredLan = ip
                }
            } else if fallbackLan == nil {
                fallbackLan = ip
            }
        }

        return EndpointSummary(
            primaryLanIP: preferredLan ?? fallbackLan,
            tailscaleIP: tailscale
        )
    }

    public static func isTailscaleIPv4(_ ip: String) -> Bool {
        let parts = ip.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4 else { return false }
        // CGNAT 100.64.0.0/10 used by Tailscale
        return parts[0] == 100 && parts[1] >= 64 && parts[1] <= 127
    }

    private static func isValidIPv4(_ ip: String) -> Bool {
        let parts = ip.split(separator: ".")
        guard parts.count == 4 else { return false }
        for part in parts {
            guard let n = Int(part), (0...255).contains(n) else { return false }
        }
        return true
    }

    /// Builds the QR-scannable HTTP setup URL hosted on the Mac.
    public static func makeSetupURL(
        hostIP: String,
        setupPort: UInt16,
        token: String? = nil
    ) -> String {
        var components = URLComponents()
        components.scheme = "http"
        components.host = hostIP
        components.port = Int(setupPort)
        components.path = "/setup"
        if let token = token?.trimmingCharacters(in: .whitespacesAndNewlines), !token.isEmpty {
            components.queryItems = [URLQueryItem(name: "t", value: token)]
        }
        return components.string ?? "http://\(hostIP):\(setupPort)/setup"
    }

    /// Builds the `skydive://pair?...` deep link handled by Android MainActivity.
    public static func makePairingDeepLink(
        lanHost: String?,
        tailscaleHost: String?,
        wsPort: UInt16,
        token: String? = nil,
        hostName: String? = nil
    ) -> String {
        var components = URLComponents()
        components.scheme = "skydive"
        components.host = "pair"

        var items: [URLQueryItem] = []
        if let lan = lanHost?.trimmingCharacters(in: .whitespacesAndNewlines), !lan.isEmpty {
            items.append(URLQueryItem(name: "host", value: lan))
        }
        items.append(URLQueryItem(name: "port", value: String(wsPort)))
        if let ts = tailscaleHost?.trimmingCharacters(in: .whitespacesAndNewlines), !ts.isEmpty {
            items.append(URLQueryItem(name: "ts", value: ts))
        }
        if let token = token?.trimmingCharacters(in: .whitespacesAndNewlines), !token.isEmpty {
            items.append(URLQueryItem(name: "token", value: token))
        }
        if let name = hostName?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty {
            items.append(URLQueryItem(name: "name", value: name))
        }
        components.queryItems = items
        return components.string ?? "skydive://pair?port=\(wsPort)"
    }

    /// Renders a self-contained mobile-friendly HTML landing page for one-QR Android onboarding.
    public static func renderSetupHTML(
        hostName: String,
        lanHost: String?,
        tailscaleHost: String?,
        wsPort: UInt16,
        token: String?,
        hasLocalApk: Bool,
        apkFallbackReleaseURL: String = "https://github.com/kamihicouki/skydive-remote/releases"
    ) -> String {
        let deepLink = makePairingDeepLink(
            lanHost: lanHost,
            tailscaleHost: tailscaleHost,
            wsPort: wsPort,
            token: token,
            hostName: hostName
        )
        let apkHref = hasLocalApk ? "/app.apk" : apkFallbackReleaseURL
        let apkBadge = hasLocalApk
            ? "Macから直接ダウンロード（高速・オフライン可）"
            : "GitHub Releases から最新 APK を取得"
        let escapedHost = htmlEscape(hostName)
        let escapedDeepLink = htmlEscape(deepLink)
        let escapedApkHref = htmlEscape(apkHref)
        let primaryEndpoint = htmlEscape(lanHost.map { "\($0):\(wsPort)" } ?? tailscaleHost.map { "\($0):\(wsPort)" } ?? ":\(wsPort)")
        let tailscaleLine = tailscaleHost.map {
            "<div class=\"meta-row\"><span>Tailscale</span><code>\(htmlEscape($0)):\(wsPort)</code></div>"
        } ?? ""

        return """
        <!DOCTYPE html>
        <html lang="ja">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1.0" />
          <title>Skydive Remote セットアップ</title>
          <style>
            :root { color-scheme: dark; }
            body {
              margin: 0; padding: 24px 18px 40px;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: #0b0f17; color: #f1f5f9;
            }
            .wrap { max-width: 440px; margin: 0 auto; }
            .badge {
              display: inline-block; padding: 4px 10px; border-radius: 999px;
              background: rgba(56, 189, 248, 0.14); color: #7dd3fc;
              font-size: 12px; font-weight: 600; margin-bottom: 10px;
            }
            h1 { font-size: 24px; margin: 0 0 6px; letter-spacing: -0.02em; }
            p.sub { color: #94a3b8; font-size: 14px; margin: 0 0 22px; line-height: 1.5; }
            .card {
              background: #141b29; border: 1px solid #243045; border-radius: 16px;
              padding: 18px; margin-bottom: 14px;
            }
            .step-title { font-size: 15px; font-weight: 700; margin: 0 0 6px; }
            .step-desc { font-size: 13px; color: #94a3b8; margin: 0 0 14px; line-height: 1.5; }
            .btn {
              display: block; text-align: center; text-decoration: none;
              padding: 14px 16px; border-radius: 12px; font-weight: 700; font-size: 15px;
            }
            .btn-primary { background: #38bdf8; color: #082f49; }
            .btn-secondary { background: #22c55e; color: #052e16; }
            .meta {
              margin-top: 18px; padding: 14px 16px; border-radius: 12px;
              background: rgba(15, 23, 42, 0.7); border: 1px solid #1e293b;
              font-size: 13px; color: #cbd5e1;
            }
            .meta-row { display: flex; justify-content: space-between; gap: 12px; padding: 4px 0; }
            code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; color: #7dd3fc; }
          </style>
        </head>
        <body>
          <div class="wrap">
            <div class="badge">Skydive Remote · \(escapedHost)</div>
            <h1>Android クイックセットアップ</h1>
            <p class="sub">アプリをインストールして下の「Mac と自動接続」をタップするだけで、IP やトークンの入力なしでペアリングが完了します。</p>

            <div class="card">
              <div class="step-title">Step 1. Android アプリをインストール</div>
              <p class="step-desc">\(apkBadge)。すでにインストール済みの場合は Step 2 へ進んでください。</p>
              <a class="btn btn-primary" href="\(escapedApkHref)">APK をダウンロード</a>
            </div>

            <div class="card">
              <div class="step-title">Step 2. Mac と自動ペアリング</div>
              <p class="step-desc">インストール後、この画面に戻ってタップするとアプリが起動し、接続先を自動登録します。</p>
              <a class="btn btn-secondary" href="\(escapedDeepLink)">Mac と自動接続する</a>
            </div>

            <div class="meta">
              <div class="meta-row"><span>Mac ホスト</span><code>\(escapedHost)</code></div>
              <div class="meta-row"><span>LAN 接続先</span><code>\(primaryEndpoint)</code></div>
              \(tailscaleLine)
            </div>
          </div>
        </body>
        </html>
        """
    }

    private static func htmlEscape(_ raw: String) -> String {
        raw
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&#39;")
    }
}
