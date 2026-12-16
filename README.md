# Skydive Remote（macOS ホスト + Android / Android Auto リモートアプリ）

MacBook 上で動作している ChatGPT デスクトップアプリの **Skydive** を、手元の Android スマートフォンや車載ディスプレイ（**Android Auto / AARE**）からリアルタイム画面視聴・リモート操作・音声対話するためのクライアント＆ホスト一式です。

## 主な機能（v0.6.0）

- `mac-host/` — **Swift Package（外部依存ゼロ・macOS 14以降対応）**
  - **macOS メニューバー常駐ステータス UI**: 接続台数、画面収録・アクセシビリティ権限診断、BlackHole 確認、接続先 `IP:Port` のワンクリックコピー、画質プリセット切替、`⌃Space` / `Esc×2` をメニューから即操作（SSH 等では自動で CLI モードへ切替、`--headless` 対応）
  - **高効率アダプティブ映像配信**:
    - `FrameChangeDetector`: 32×20 輝度グリッド差分で画面静止時の不要なエンコードを完全スキップし、カーソル移動のみの場合は **5バイトの軽量パケット (`0x05`)** を送信（待機時通信量を 95% 以上削減）
    - `AdaptiveStreamController`: RTT と送信バックプレッシャーから 4 段階（1440p@24fps ⇔ 1280p@20fps ⇔ 960p@14fps ⇔ 720p@8fps）へ自動制御
    - `H264HardwareEncoder`: `VideoToolbox` ハードウェア H.264 Annex-B リアルタイム低遅延エンコード（Bフレームなし、`0x06`）
  - **4:1 省帯域音声コーデック (`ImaAdpcmCodec`)**: 24 kHz 16-bit PCM を 4-bit IMA-ADPCM へ双方向圧縮（`0x07` / `0x08`、384 kbps → 96 kbps、パケットロス自己同期ヘッダ付き）
  - **Skydive オーバーレイ注釈検出**: `SCContentFilter(display:including:)` ＋ `CGWindowListCopyWindowInfo` で注釈領域をリアルタイム追跡
  - **リモート操作 & 統一認証**: リモートクリック／スクロール／Unicode テキスト・キー入力（`RemoteInputInjector`）、および `--token` 指定時の全フレームハンドシェイク認証
- `android-app/` — **Android Studio プロジェクト（Kotlin + Jetpack Compose + Car App Library 1.7）**
  - **縦画面 & 横画面レスポンシブ UI**: 縦画面の上下分割（58% / 42%）と横画面の左右ワイド分割（62% / 38%）をシームレスに回転切替
  - **4種の追従モード & リモートタッチ / テキスト送信**: 注釈優先＋カーソル／注釈のみ／カーソルのみ／全体表示に加え、ズーム逆投影対応のタップ＝クリック・長押し＝右クリック・ドラッグ＝スクロール、日本語テキスト送信シートを搭載
  - **接続プロファイル & 自動フォールバック再接続**: 自宅 LAN・Tailscale 等を名前付きプロファイル保存し、回線切替時に優先順で自動フォールバック再接続＋Foreground Service 常駐
  - **Android Auto / AARE 車載投影 + 無音自動停止 VAD**: 車載画面へのフルスクリーン投影、ステアリング音声ボタン連動、発話終了後 1.8 秒の無音自動停止＆最大 45 秒安全ガード

## 通信プロトコル仕様（WebSocket `ws://<host>:8787`）

- **バイナリフレーム**
  - `0x01`（Mac → Android）: `[0x01][cursorX_u16_be][cursorY_u16_be][jpeg_bytes...]`
  - `0x02`（Mac → Android）: `[0x02][pcm_s16le_24khz_mono...]`（レガシー非圧縮システム音声）
  - `0x03`（Android → Mac）: `[0x03][pcm_s16le_24khz_mono...]`（レガシー非圧縮 PTT 音声）
  - `0x04`（Android → Mac）: `[0x04]`（PTT 解放時のリングバッファ即時無音フラッシュ）
  - `0x05`（Mac → Android）: `[0x05][cursorX_u16_be][cursorY_u16_be]`（画面静止時の 5 バイトカーソル更新）
  - `0x06`（Mac → Android）: `[0x06][flags_u8 (bit0=keyframe)][cursorX_u16_be][cursorY_u16_be][h264_annexB...]`
  - `0x07`（Mac → Android）: `[0x07][predictor_s16le][stepIdx_u8][oddFlag_u8][ima_adpcm_nibbles...]`（4:1 圧縮システム音声）
  - `0x08`（Android → Mac）: `[0x08][predictor_s16le][stepIdx_u8][oddFlag_u8][ima_adpcm_nibbles...]`（4:1 圧縮 PTT 音声）
- **テキストフレーム（JSON）**
  - `hello`: `{"type":"hello","host":"...","audioSampleRate":24000,"authRequired":false,"capabilities":["annotation_v1","auth_v1","remote_input_v1","cursor_only_v1","adaptive_v1","adpcm_audio_v1","h264_v1"]}`
  - `auth`: `{"type":"auth","token":"..."}` → `{"type":"auth_ok"}` / `{"type":"auth_error","message":"..."}`
  - `stream_config`: `{"type":"stream_config","cursorOnly":true,"adpcmAudio":true,"videoCodec":"jpeg"|"h264","preset":"auto"|"lan"|"mobile"}`
  - `input`: `{"type":"input","action":"click"|"move"|"scroll"|"text"|"key", ...}`
  - `annotation` / `shortcut` / `preset` / `request_keyframe` / `ping` (`rtt` テレメトリ付き) ↔ `pong`
