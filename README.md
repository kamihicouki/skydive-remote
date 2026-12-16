# Skydive Remote（macOS ホスト + Android / Android Auto リモートアプリ）

MacBook 上で動作している ChatGPT デスクトップアプリの **Skydive** を、手元の Android スマートフォンや車載ディスプレイ（**Android Auto / AARE**）からリアルタイム画面視聴・音声対話するためのリモートクライアント＆ホスト一式です。

## 主な機能（v0.4.0）

- `mac-host/` — **Swift Package（外部依存ゼロ・macOS 14以降対応）**
  - `ScreenCaptureKit` によるメインディスプレイ（GPUスケーリングJPEG＋マウスカーソル座標）＆システム内部音声のリアルタイム取得（ディスプレイ変更やスリープ復帰時の**ストリーム自動復旧**対応）
  - `ScreenCaptureKit` (`SCContentFilter(display:including:)`) ＋ `CGWindowListCopyWindowInfo` による **Skydive オーバーレイ注釈（`windowLayer > 0`）の位置・領域検出**
  - `CoreAudio` (`HALOutput`) による `BlackHole 2ch` 仮想マイクへの直接音声注入（システム標準スピーカー出力には影響せずエコーループを防止）
  - `CGEvent` による Skydive 操作ショートカット送出（`Command + D` / `Control + Space` / `Esc × 2`）
  - `Network.framework` (`NWListener` + `NWProtocolWebSocket` + `TCP_NODELAY` + Bonjour `_skydive-remote._tcp`) ＋ `--token` 指定時の**ハンドシェイク認証（映像・音声・操作の全フレーム保護）**
- `android-app/` — **Android Studio プロジェクト（Kotlin + Jetpack Compose + Car App Library 1.7）**
  - **上部（58%）**: MacBook リアルタイム画面表示（ピンチズーム、ドラッグ移動、ダブルタップ拡大、**注釈優先＋カーソル追従 / 注釈のみ追従 / カーソルのみ追従 / 全体表示** の4モード切替）
  - **下部（42%）**: Skydive クイック操作バー、大型 **HOLD TO TALK（押している間だけ音声送信）** パッド
  - **Android Auto / AARE 車載投影対応**: `NavigationTemplate` + `SurfaceCallback` による車載フルスクリーン画面投影と、ステアリング音声ボタン（`ACTION_VOICE_COMMAND` / `CarAudioRecord` 16kHz→24kHz リサンプラー＋Shizukuフォールバック）によるハンズフリー音声送信
  - **自動再接続 & Foreground Service**: Wi-Fi ⇔ モバイル回線（Tailscale）切替や瞬断時の指数バックオフ自動再接続＋ネットワーク復帰検知、画面オフ・車載運用時もセッションを維持する常駐サービス（通知からのワンタップ切断対応）
  - **上書きアップデート対応**: 共通署名キー（または GitHub Secrets のリリース署名キー）により、v0.4.0 以降は既存アプリをアンインストールせず設定を保持したまま APK 上書き更新が可能

## 1. MacBook 側の事前準備（初回のみ）

1. **仮想オーディオドライバ `BlackHole 2ch` のインストール**
   ```bash
   brew install blackhole-2ch
   ```
   インストール完了後、一度 Mac を再起動してください。

2. **サウンド設定（エコーループを防ぐ重要ポイント）**
   - **システム設定 → サウンド → 入力**: **`BlackHole 2ch`** を選択します（Skydive がこの仮想マイクを聴き取ります）。
   - **システム設定 → サウンド → 出力**: **`MacBook のスピーカー`**（または離れた MacBook 本体から音を出したくない場合は `brew install blackhole-16ch` 等で別系統の仮想出力を選択）にします。
   - **注意**: 出力まで `BlackHole 2ch` にしてしまうと、Skydive の応答音声が再びマイク入力へループします。必ず「入力＝`BlackHole 2ch`」「出力＝別デバイス」に分けてください。

3. **Mac ホストのビルドと起動**
   ```bash
   cd mac-host
   swift run -c release skydive-mac-host --port 8787 --device "BlackHole 2ch"
   ```
   外部ネットワークや共有 LAN で認証を有効にする場合は `--token` を指定します。
   ```bash
   swift run -c release skydive-mac-host --port 8787 --token "your-secret-token"
   ```
   初回起動時に macOS の権限ダイアログが表示されたら、使用しているターミナル（またはビルド済みバイナリ）に対して以下を許可してください。
   - **システム設定 → プライバシーとセキュリティ → 画面収録とシステムオーディオ録音**
   - **システム設定 → プライバシーとセキュリティ → アクセシビリティ**（`⌘D` / `⌃Space` / `Esc×2` 送出用）

   オーディオデバイス名や注釈検出ログを確認したい場合は以下のオプションを利用できます。
   ```bash
   swift run skydive-mac-host --list-devices
   swift run skydive-mac-host --debug-annotations
   ```

## 2. Android アプリの接続（同一 Wi-Fi LAN / Tailscale / 車載 AARE）

1. GitHub Releases の最新 `skydive-remote.apk` をインストール（または Android Studio で `android-app/` をビルド）し、マイク録音権限（`RECORD_AUDIO`）および通知権限を許可します。
   - ※ v0.3.0 以前の毎回鍵が変わる旧 Debug APK が入っている場合のみ、初回だけ旧版をアンインストールしてください。v0.4.0 以降はそのまま上書き更新できます。
2. 同じ Wi-Fi ネットワーク上であれば、接続ドロワーに **`自動検出: MacBook (192.168.x.x:8787)`** チップが表示されます。モバイル回線（4G/LTE/5G）では MacBook の **Tailscale IPv4 アドレス（例: `100.x.y.z:8787`）** を入力します。
3. Mac 側で `--token` を設定している場合は、IP 入力欄右端の鍵アイコンをタップして認証トークンを入力し **「接続」** を押します。
4. **車載（Android Auto / AARE）での利用**:
   - AARE の音声アシスタント設定で **Skydive Remote** を選択すると、車載ディスプレイに MacBook 画面が投影され、ステアリングの音声ボタンまたは画面上の「話す」ボタンで車載マイクから Skydive へ音声送信できます。

## 通信プロトコル仕様（WebSocket `ws://<host>:8787`）

- **バイナリフレーム**
  - `0x01`（Mac → Android）: `[0x01][cursorX_u16_be][cursorY_u16_be][jpeg_bytes...]`
  - `0x02`（Mac → Android）: `[0x02][pcm_s16le_24khz_mono...]`（Mac システム音声）
  - `0x03`（Android → Mac）: `[0x03][pcm_s16le_24khz_mono...]`（PTT / 車載マイク送信中の 20ms 音声フレーム）
  - `0x04`（Android → Mac）: `[0x04]`（PTT 解放時のリングバッファ即時無音フラッシュ）
- **テキストフレーム（JSON）**
  - 接続ハンドシェイク（Mac → Android）: `{"type":"hello","host":"...","audioSampleRate":24000,"authRequired":false,"capabilities":["annotation_v1","auth_v1"]}`
  - 認証（Android ↔ Mac）: `{"type":"auth","token":"..."}` → `{"type":"auth_ok"}` / `{"type":"auth_error","message":"..."}`
  - 注釈位置通知（Mac → Android）: `{"type":"annotation","active":true,"x":0.72,"y":0.34,"w":0.10,"h":0.12,"source":"overlay_pixels" | "window_bounds"}`（消去時は `"active":false`）
  - ショートカット操作: `{"type":"shortcut","action":"toggle_voice" | "toggle_skydive" | "emergency_stop"}`
  - 配信プリセット変更: `{"type":"preset","mode":"lan" | "mobile"}`
  - RTT計測: `{"type":"ping","ts":1734230000000}` ↔ `{"type":"pong","ts":1734230000000}`
