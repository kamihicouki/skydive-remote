# Skydive Remote（macOS ホスト + Android / Android Auto リモートアプリ）

MacBook 上で動作している **OpenAI Skydive (`com.openai.sky.dive`)**・**Google Antigravity**・**Gemini** を、手元の Android スマートフォンや車載ディスプレイ（**Android Auto / AARE**）からリアルタイム画面視聴・リモート操作・音声対話するためのクライアント＆ホスト一式です。

## 主な機能（v0.9.0）

- `mac-host/` — **Swift Package（外部依存ゼロ・macOS 14以降対応）**
  - **Skydive 精密マイク制御 & マルチターゲット音声ルーティング (`SkydiveController` / `FrontmostAppMonitor`)**:
    - `com.openai.sky.dive` (`Skydive Launcher` ピル / 展開コンポーザー) の Accessibility (`AXUIElement`) ツリーをリアルタイム検査し、`Unmute microphone · ⌘D` / `Mute microphone · ⌘D` / `Stop Skydive · ⇧⌘.` を正確に制御（`Skydive Remote` 自身の誤検出防止、および Antigravity 前面時の `⌘D` ペイン分割誤爆ガード付き）
    - PTT 開始時に `BlackHole 2ch` へ**同期切替**＋冒頭音声バッファゲートを行ったうえで Skydive を自動 Unmute し、終了時は 260 ms の末尾ドレイン後に自動 Mute＋元のマイクへ復元（利用枠の無駄なバックグラウンド消費を防止）
    - Skydive `Control computer` 入力欄・Antigravity・Gemini への音声認識テキスト直接注入（`Enter` 自動送信切替対応）
  - **1920px 拡大ディテールブースト & アダプティブ映像配信**:
    - Android 側で拡大表示中（`zoomDetail: true`）は自動的に 1920px 高精細キャプチャへブーストし、通常時は `FrameChangeDetector`（静止時 5バイト `0x05` 更新）＋ `AdaptiveStreamController`（RTT / バックプレッシャー連動 4段階画質）＋ `H264HardwareEncoder` (`VideoToolbox`) で省帯域配信
  - **4:1 省帯域音声コーデック (`ImaAdpcmCodec`)** & **ワンQR Android セットアップ (`SetupHttpServer`)**
  - **Skydive オーバーレイ注釈検出**: `Skydive Launcher` バー自体を除外し、画面上の注釈領域のみを高精度追跡
- `android-app/` — **Android Studio プロジェクト（Kotlin + Jetpack Compose + Car App Library 1.7）**
  - **4ターゲット切替 (`Auto` / `Skydive` / `Antigravity` / `Gemini`) & Skydive 入力モード切替**:
    - Skydive 選択時は **ライブ音声直結（BlackHole + `⌘D` 自動制御）** と **テキスト認識（`Control computer` 欄入力）** をワンタップ切替可能、手動 `⌘D` ボタン・`⇧⌘.` 緊急停止ボタンも搭載
  - **マイク方式切替（ホールド方式 ⇔ トグル方式）**:
    - 押している間だけ話す **ホールド方式** と、タップで開始・再タップで停止/送信する **トグル方式** をワンタップ切替（トグル時は息継ぎや思考ポーズを挟んでも途切れずテキストを自動連結する `TranscriptAccumulator` 搭載）
  - **最大 6.0x 常時ピンチ拡大 & 全画面拡大表示モード**:
    - どの追従モード中でも 2本指ピンチ・1本指パン・ダブルタップ拡大・`[-][倍率][+]` バーで最大 **6.0倍** まで拡大可能（タッチ操作オン時も 1本指＝クリック/スクロール、2本指＝ピンチ拡大を同時両立）
    - **`[⛶ 拡大]` 全画面モード**: 下部パネルを折りたたんで Mac 画面を画面いっぱいに表示し、右下のフローティング小型マイク HUD から拡大したまま音声入力が可能
  - **接続プロファイル & 自動フォールバック再接続** / **Android Auto / AARE 車載投影 + 無音自動停止 VAD**

## 通信プロトコル仕様（WebSocket `ws://<host>:8787`）

- **バイナリフレーム**
  - `0x01`（Mac → Android）: `[0x01][cursorX_u16_be][cursorY_u16_be][jpeg_bytes...]`
  - `0x02`（Mac → Android）: `[0x02][pcm_s16le_24khz_mono...]`（レガシー非圧縮システム音声）
  - `0x03`（Android → Mac）: `[0x03][pcm_s16le_24khz_mono...]`（レガシー非圧縮 PTT 音声）
  - `0x04`（Android → Mac）: `[0x04]`（PTT 解放通知）
  - `0x05`（Mac → Android）: `[0x05][cursorX_u16_be][cursorY_u16_be]`（画面静止時の 5 バイトカーソル更新）
  - `0x06`（Mac → Android）: `[0x06][flags_u8 (bit0=keyframe)][cursorX_u16_be][cursorY_u16_be][h264_annexB...]`
  - `0x07`（Mac → Android）: `[0x07][predictor_s16le][stepIdx_u8][oddFlag_u8][ima_adpcm_nibbles...]`（4:1 圧縮システム音声）
  - `0x08`（Android → Mac）: `[0x08][predictor_s16le][stepIdx_u8][oddFlag_u8][ima_adpcm_nibbles...]`（4:1 圧縮 PTT 音声）
- **テキストフレーム（JSON）**
  - `hello`: `capabilities` (`annotation_v1`, `auth_v1`, `remote_input_v1`, `cursor_only_v1`, `adaptive_v1`, `adpcm_audio_v1`, `h264_v1`, `dynamic_mic_v1`, `voice_targets_v1`, `skydive_mic_ctrl_v1`, `zoom_detail_v1`, `display_select_v1`)
  - `active_target`: `resolved`, `route`, `appName`, `skydiveVisible`, `skydiveOverlayState` (`hidden`|`passive_pill`|`active_composer`), `skydiveMicState` (`muted`|`unmuted`|`unknown`)
  - `ptt_start`: `{"type":"ptt_start","target":"skydive"|"auto","autoSubmit":true,"autoMute":true}`
  - `voice_text`: `{"type":"voice_text","target":"skydive"|"antigravity"|"gemini"|"auto","text":"...","submit":true}`
  - `stream_config`: `{"type":"stream_config","cursorOnly":true,"adpcmAudio":true,"videoCodec":"jpeg"|"h264","preset":"auto"|"lan"|"mobile","zoomDetail":false}`
  - `displays`: `{"type":"displays","activeDisplayId":1,"revision":1,"reason":"initial","displays":[{"id":1,"index":0,"name":"Built-in Retina Display","width":3024,"height":1964,"isMain":true,"isBuiltin":true,"isVirtual":false,"kind":"builtin"}]}`
  - `select_display` / `list_displays`: `{"type":"select_display","displayId":1}` / `{"type":"list_displays"}`（Mac 側は `--display` 未指定時に物理/メイン画面を自動優先し、メニューバー・Android 両方から動的切替可能）
  - `input` / `annotation` / `shortcut` (`toggle_skydive`, `toggle_voice`, `emergency_stop`) / `ping` ↔ `pong`
