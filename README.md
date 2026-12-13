# Monolith Agent (`com.guenmaru.monolithagent`)

Galaxy S26 Ultra 単体完結型のオンデバイス AI エージェント（Kotlin / Jetpack Compose）。
**LiteRT-LM（LLM推論）** と **sherpa-onnx（VAD + STT + TTS）** の 2 ライブラリ構成で、クラウド非依存のローカルテキスト・音声対話と内部ストレージ操作を実現します。

## 主な機能（v0.3.0）
- **オンデバイス LLM**: `LiteRT-LM 0.20.1` + Gemma 4 E4B（GPU 推論・CPU フォールバック）
- **コンテキスト上限切替**: `4K / 8K / 16K`（`maxNumTokens`）を設定画面・ヘッダーチップから即時切替
- **モード自動切替**:
  - **テキストモード**: `Thinking ON` + Function Calling（`ToolChoice.Auto`）
  - **音声モード**: `Thinking OFF` + 短文口語プロンプト（`ToolChoice.None`）
- **フルデュプレックス音声パイプライン**: `AudioRecord` (16kHz / `VOICE_COMMUNICATION`) → Silero VAD → SenseVoiceSmall → Gemma 4 ストリーミング → 句読点チャンク分割 → Kokoro / VITS TTS → `AudioTrack` + 割り込み停止（Barge-in）
- **永続化セッション履歴**: JSON 保存・ドロワーからの切替/削除・コンテキスト復元
- **デバッグ支援**: メッセージ単位コピー、Thinking コピー、ツール実行ログ表示、Markdown 履歴出力（`Documents/MonolithLogs/` 保存＋共有シート）
- **ネイティブツール群**:
  - 内部ストレージ（`/storage/emulated/0`）: `listFiles`, `createDirectory`, `moveFileOrFolder`, `copyFileOrFolder`, `readTextFile`, `writeTextFile`, `searchFiles`, `deleteFile`
  - システム連携: `readClipboard`, `copyToClipboard`, `openUrl`, `runTermuxCommand`

## ビルド準備
`sherpa-onnx` の AAR はリポジトリに含めていないため、初回ビルド前に取得してください。

```bash
mkdir -p app/libs
curl -L -o app/libs/sherpa-onnx-1.13.8.aar \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar
```

Android Studio で開くか、CLI からビルドします（JDK 17 / Android SDK 35 / AGP 8.13.2 / Kotlin 2.3.0）。

```bash
gradle assembleDebug
```

## モデル配置先（端末内 `filesDir/models/`）
APK にはモデルを同梱していません。ワイヤレスデバッグ（`adb`）または PC の ADB 経由でアプリ内部領域へ配置します。

```text
/data/data/com.guenmaru.monolithagent/files/models/
├── llm/
│   └── gemma-4-E4B-it.litertlm
├── vad/
│   └── silero_vad.onnx
├── stt/
│   ├── model.int8.onnx
│   └── tokens.txt
└── tts/
    └── kokoro/
        ├── model.onnx
        ├── voices.bin
        ├── tokens.txt
        ├── lexicon-us-en.txt
        └── espeak-ng-data/
```
