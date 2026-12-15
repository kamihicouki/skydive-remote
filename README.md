# Skydive Remote MVP（macOS ホスト + Android 縦画面アプリ）

MacBook 上で動作している ChatGPT デスクトップアプリの **Skydive** を、手元の Android スマートフォン（縦画面）からリモート操作・音声対話するための MVP コード一式です。

## ディレクトリ構成

- `mac-host/` — **Swift Package（外部依存ゼロ・macOS 14以降対応）**
  - `ScreenCaptureKit` によるメインディスプレイ（GPUスケーリングJPEG＋マウスカーソル座標）＆システム内部音声のリアルタイム取得
  - `ScreenCaptureKit` (`SCContentFilter(display:including:)`) ＋ `CGWindowListCopyWindowInfo` による **Skydive オーバーレイ注釈（`windowLayer > 0`）の位置・領域検出**
  - `CoreAudio` (`HALOutput`) による `BlackHole 2ch` 仮想マイクへの直接音声注入（システム標準スピーカー出力には影響せずエコーループを防止）
  - `CGEvent` による Skydive 操作ショートカット送出（`Command + D` / `Control + Space` / `Esc × 2`）
  - `Network.framework` (`NWListener` + `NWProtocolWebSocket` + `TCP_NODELAY` + Bonjour `_skydive-remote._tcp`)
- `android-app/` — **Android Studio プロジェクト（Kotlin + Jetpack Compose）**
  - 縦画面固定（Portrait）の上下分割レイアウト
  - **上部（58%）**: MacBook リアルタイム画面表示（ピンチズーム、ドラッグ移動、ダブルタップ拡大、**注釈優先＋カーソル追従 / 注釈のみ追従 / カーソルのみ追従 / 全体表示** の4モード切替対応）
  - **下部（42%）**: Skydive クイック操作バー、大型 **HOLD TO TALK（押している間だけ音声送信）** パッド
  - `VOICE_COMMUNICATION` モードによる Android ハードウェアエコーキャンセラ（`AcousticEchoCanceler`）＋ PTT押下中の受話ダッキング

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
   初回起動時に macOS の権限ダイアログが表示されたら、使用しているターミナル（またはビルド済みバイナリ）に対して以下を許可してください。
   - **システム設定 → プライバシーとセキュリティ → 画面収録とシステムオーディオ録音**
   - **システム設定 → プライバシーとセキュリティ → アクセシビリティ**（`⌘D` / `⌃Space` / `Esc×2` 送出用）

   オーディオデバイス名や注釈検出ログを確認したい場合は以下のオプションを利用できます。
   ```bash
   swift run skydive-mac-host --list-devices
   swift run skydive-mac-host --debug-annotations
   ```

## 2. Android アプリのビルドと接続（フェーズ1：同一 Wi-Fi LAN）

1. Android Studio で `android-app/` フォルダを開き、Gradle Sync 完了後に実機 Android スマートフォンへ実行（Run）します。
2. 初回起動時にマイク録音権限（`RECORD_AUDIO`）を許可します。
3. 同じ Wi-Fi ネットワーク上であれば、画面上部の接続ドロワーに **`自動検出: MacBook (192.168.x.x:8787)`** チップが表示されます。タップするか、Mac ホスト起動時に表示された `IP:8787` を入力して **「接続」** を押します。
4. MacBook で ChatGPT Skydive を起動し（または Android 画面の **`表示 ⌃Space`** をタップ）、下部パネルの **「押している間だけ話す (HOLD TO TALK)」** を押しながら話しかけてください。
5. 左下の追従ボタンをタップすると **`注釈+カーソル` → `注釈のみ` → `カーソルのみ` → `全体表示`** を切り替えられます。注釈検出中は注釈サイズに合わせて全体が収まる倍率へ自動調整し、消去後は滑らかに元の表示へ戻ります。

## 3. モバイル回線での利用（フェーズ2：Tailscale 拡張）

LAN で動作確認できたら、コードを一切変更せずにモバイル回線（4G/LTE/5G）へ移行できます。

1. MacBook と Android スマートフォンの両方に **Tailscale** をインストールし、同じアカウントでログインします。
2. Android の Wi-Fi をオフにしてモバイル回線に切り替えます。
3. Android アプリの接続先に MacBook の Tailscale IPv4 アドレス（例: `100.x.y.z:8787`）を入力して接続します。
4. 画面右上の画質バッジをタップして **`LAN高画質` → `Mobile省帯域`**（`960px / 12fps / JPEG Q=0.50`）に切り替えると、モバイル回線でも遅延を抑えて安定動作します。

## 通信プロトコル仕様（WebSocket `ws://<host>:8787`）

- **バイナリフレーム**
  - `0x01`（Mac → Android）: `[0x01][cursorX_u16_be][cursorY_u16_be][jpeg_bytes...]`
  - `0x02`（Mac → Android）: `[0x02][pcm_s16le_24khz_mono...]`（Mac システム音声）
  - `0x03`（Android → Mac）: `[0x03][pcm_s16le_24khz_mono...]`（PTT 押下中の 20ms 音声フレーム）
  - `0x04`（Android → Mac）: `[0x04]`（PTT 解放時のリングバッファ即時無音フラッシュ）
- **テキストフレーム（JSON）**
  - 接続ハンドシェイク（Mac → Android）: `{"type":"hello","host":"...","audioSampleRate":24000,"capabilities":["annotation_v1"]}`
  - 注釈位置通知（Mac → Android）: `{"type":"annotation","active":true,"x":0.72,"y":0.34,"w":0.10,"h":0.12,"source":"overlay_pixels" | "window_bounds"}`（消去時は `"active":false`）
  - ショートカット操作: `{"type":"shortcut","action":"toggle_voice" | "toggle_skydive" | "emergency_stop"}`
  - 配信プリセット変更: `{"type":"preset","mode":"lan" | "mobile"}`
  - RTT計測: `{"type":"ping","ts":1734230000000}` ↔ `{"type":"pong","ts":1734230000000}`
