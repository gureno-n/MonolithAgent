# MonolithAgent (`com.guenmaru.monolithagent`)

Android（Kotlin / Jetpack Compose）向けのローカル＆リモート対応 AI エージェントアプリです。  
**LiteRT-LM（オンデバイス LLM 推論）**、**Remote LLM（Ollama / OpenAI 互換 API）**、**sherpa-onnx（VAD + STT + Kokoro/VITS TTS）**、**irodori-cpu（Irodori-TTS 日本語音声合成）** を統合し、テキスト・音声のデュアル対話と端末内ファイル・Web 検索・シェル操作を実行できます。

## 主な機能（v0.10.9）
- **ハイブリッド LLM バックエンド**:
  - **Local（オンデバイス）**: `LiteRT-LM 0.20.1` + 複数 `.litertlm` モデル自動検出・切替（Gemma 4 E4B / Qwen3.5-4B 等、GPU 推論・CPU フォールバック、`4K / 8K / 16K` コンテキスト切替、Vision ON/OFF、Thinking 予算制御・ネイティブ履歴注入対応）
  - **Remote（自宅 PC / サーバー）**: Ollama ネイティブ API / OpenAI 互換エンドポイント対応（モデル自動検出・SSE ストリーミング・Tool Calling・コンテキスト上限指定）
- **モード自動切替 & キュー実行**:
  - **テキストモード**: Thinking + Function Calling（複数ラウンド自律実行・自動 Compaction・入力キュー・セッション切替中バックグラウンド生成）
  - **音声モード**: 短文口語プロンプト＋ノイズ誤爆防止（Silero VAD + RMS ゲート）＋アイドル時自動メモリ解放
- **フルデュプレックス音声パイプライン**: `AudioRecord` (16kHz / `VOICE_COMMUNICATION`) → Silero VAD → SenseVoiceSmall → LLM ストリーミング → 句読点チャンク分割 → **Irodori-TTS** / Kokoro / VITS / Android TTS → `AudioTrack`
- **ライブプロファイラ & リソース制御**: `TTFT` / `tok/s` / 実プロセスメモリ（`RSS` + Adreno `GPU/GFX`）/ 温度・`OFF / AUTO / ECO` 制御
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

## モデル配置先
APK にはモデル本体を同梱していません。`/storage/emulated/0/Documents/MonolithModels/` に配置すれば `adb` 不要で全モデルを自動検出します（従来の `/data/data/com.guenmaru.monolithagent/files/models/` もフォールバックとしてそのまま利用可能）。

```text
/storage/emulated/0/Documents/MonolithModels/
├── llm/
│   └── gemma-4-E4B-it.litertlm
├── vad/
│   └── silero_vad.onnx
├── stt/
│   ├── model.int8.onnx
│   └── tokens.txt
└── tts/
    ├── irodori/
    │   └── Irodori-TTS-1.3B-MF-v5-Q8_0.gguf   # または /storage/emulated/0/Download/ に配置
    └── kokoro/
        ├── model.onnx
        ├── voices.bin
        ├── tokens.txt
        ├── lexicon-us-en.txt
        └── espeak-ng-data/
```

## クレジット / Third-Party Credits
MonolithAgent は以下のオープンソースソフトウェア・エンジン・モデルを利用または連携しています。各ライセンス・著作権表示の詳細は [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。

- **[irodori-android](https://github.com/afjk/irodori-android)** by afjk (Apache-2.0) — ARM64 NEON/SDOT 対応 `libirodori.so` ワーカー・音声プリセット
- **[irodori-cpu](https://github.com/nyosegawa/irodori-cpu)** by Sakasegawa (Apache-2.0) — Irodori-TTS CPU 推論エンジン
- **[Irodori-TTS-v5-Small-MF](https://huggingface.co/Aratako/Irodori-TTS-v5-Small-MF)** by Aratako (GGUF: `sakasegawa` / [speech.cpp](https://github.com/nyosegawa/speech.cpp)) — 外部配置モデル
- **[LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM)** by Google AI Edge (Apache-2.0) — オンデバイス LLM 推論
- **[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)** by Next-gen Kaldi (`k2-fsa`) (Apache-2.0) — オンデバイス VAD / STT / TTS
- **[Silero VAD](https://github.com/snakers4/silero-vad)** (MIT) / **[SenseVoiceSmall](https://github.com/FunAudioLLM/SenseVoice)** / **[Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M)** (Apache-2.0) / **[espeak-ng](https://github.com/espeak-ng/espeak-ng)** (GPL-3.0) — 外部配置モデル・データ
- **Jetpack Compose / AndroidX / WorkManager / Gson / Kotlin Coroutines** (Apache-2.0) / **JUnit 4** (EPL-1.0)
- **Gemma 4 / Qwen 3.5 / Qwen 4 / Ollama / Termux** — 外部モデル・連携ツール

## ライセンス
[MIT License](LICENSE)
