# MonolithAgent (`com.guenmaru.monolithagent`)

Android（Kotlin / Jetpack Compose）向けのローカル＆リモート対応 AI エージェントアプリです。  
**LiteRT-LM（オンデバイス LLM 推論）**、**Remote LLM（Ollama / OpenAI 互換 API）**、**sherpa-onnx（VAD + STT + TTS）** を統合し、テキスト・音声のデュアル対話と端末内ファイル・Web 検索・シェル操作を実行できます。

## 主な機能（v0.10.0）
- **ハイブリッド LLM バックエンド**:
  - **Local（オンデバイス）**: `LiteRT-LM 0.20.1` + Gemma 4 E4B（GPU 推論・CPU フォールバック、`4K / 8K / 16K` コンテキスト切替、Thinking 予算制御・ネイティブ履歴注入対応）
  - **Remote（自宅 PC / サーバー）**: Ollama ネイティブ API / OpenAI 互換エンドポイント対応（SSE ストリーミング・Tool Calling・コンテキスト上限指定）
- **モード自動切替**:
  - **テキストモード**: Thinking + Function Calling（複数ラウンド自律実行・自動 Compaction）
  - **音声モード**: 短文口語プロンプト＋割り込み停止（Barge-in）対応
- **フルデュプレックス音声パイプライン**: `AudioRecord` (16kHz / `VOICE_COMMUNICATION`) → Silero VAD → SenseVoiceSmall → LLM ストリーミング → 句読点チャンク分割 → Kokoro / VITS / Android TTS → `AudioTrack`
- **スケジュール実行 & バックグラウンド動作**: WorkManager + ForegroundService による定期タスク実行・通知
- **永続化セッション履歴 & コンテキスト管理**: JSON 保存・ドロワーからの切替/削除・自動要約 Compaction・Markdown 履歴エクスポート
- **ネイティブツール群**:
  - **Web**: `webSearch`（DuckDuckGo / Google News RSS / Wikipedia）、`fetchWebPage`
  - **内部ストレージ（`/storage/emulated/0`）**: `listFiles`, `createDirectory`, `moveFileOrFolder`, `moveMultiple`, `copyFileOrFolder`, `readTextFile`, `writeTextFile`, `searchFiles`, `deleteFile`
  - **システム連携**: `readClipboard`, `copyToClipboard`, `openUrl`, `runShell`, `runTermuxCommand`

## ビルド準備
`sherpa-onnx` の AAR はサイズが大きいためリポジトリに含めていません。初回ビルド前に `app/libs/` へ配置してください。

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
APK にはモデルを同梱していません。`adb` 等でアプリ内部領域へ配置します。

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

## ライセンス
[MIT License](LICENSE)
