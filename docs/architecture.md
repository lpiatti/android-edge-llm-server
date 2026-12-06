# Architecture

Architecture as it is at tag `v1`, plus the direction set by [roadmap.md](roadmap.md).

## Purpose

Android-native edge server exposing local LLM inference through OpenAI- and
Ollama-compatible HTTP APIs. It stays server-oriented: it must not evolve into a
chat-centric Android app.

## Principles

1. Inference runtime independent from UI and from the HTTP layer.
2. API compatibility independent from the runtime provider.
3. Incremental changes over rewrites.
4. Build reproducibility and CI visibility (no local builds, see `AGENTS.md`).
5. Every architectural shift recorded in `DECISIONI.md`.

## Components

```text
MainActivity (UI, 4 tabs)            LlmServerService (Foreground Service)
  ENGINE  -> ModelManager  <----------  api/ApiServer (Ktor routes, OpenAI + Ollama)
  DAEMON  -> start/stop, API key                 |  api/OpenAiApi, api/OllamaApi (DTO + mapping)
  TEST    -> HTTP calls to localhost            v
  LOGS    <- ServerConsole              RequestQueue (single worker, FIFO, 429)
                                                |
                                                v
                     GenerationRequest -> InferenceProvider.generate() -> Flow<GenerationEvent>
                                          (LiteRtLmInferenceProvider | MockInferenceProvider)
```

### Inference layer (`model/`)

- `ChatTypes.kt`: engine-agnostic request/event types (`ChatTurn`, `ToolDefinition`,
  `GenerationRequest`, `GenerationEvent`).
- `ConversationPlanner.kt`: splits a stateless request into system instruction, history and
  input; decides when the cached conversation can be reused.
- `GenerationPipeline.kt`: server-side `stop` sequences and result aggregation.
- `LiteRtLmInferenceProvider.kt`: LiteRT-LM SDK mapping — native history, native tool calling
  (`automaticToolCalling = false`), `maxOutputToken`, constrained JSON, KV reuse, cancellation.
- `InferenceProvider.kt`: the interface and the mock provider (also simulates tool calls).

All of it except the LiteRT-LM provider is pure Kotlin and covered by JVM tests.

### ModelManager (`model/ModelManager.kt`)

Model lifecycle: selection via system file picker, load/unload, active model, CPU/GPU
choice, context size, hardware profile (SoC, OpenCL), RAM feasibility audit (pre-flight
refusal with "force"), crash marker for loads killed by the OS, cache purge of non-model
files in the dedicated models directory.

### RequestQueue (`model/RequestQueue.kt`)

Single-worker FIFO, depth 4, timeout 120 s, HTTP 429 with `Retry-After` on overflow or
timeout. Streaming holds the worker until completion. Unit-tested.

### Server layer (`service/LlmServerService.kt`, `api/`)

`LlmServerService` hosts Ktor CIO inside a Foreground Service (`specialUse`), `PARTIAL_WAKE_LOCK`, high-performance
`WifiLock`, `START_STICKY`, `BootReceiver`. Bind host selectable (all / Wi-Fi / cellular).
Endpoints and their compatibility status: [api-contract.md](api-contract.md) §0.
Stability rules: [daemon-stability-guidelines.md](daemon-stability-guidelines.md).

### Android UI (`ui/MainActivity.kt`, `ui/UiComponents.kt`) & Decoupled Web UI (`webui/`, `edge/`)

Programmatic Kotlin, no XML, no Compose, minimal appliance TUI style on device:
- Flow: crash report (`crash_log.txt`, if any) → permission onboarding → 2 tabs (`CONTROL` | `LOGS`), model picker, `CPU/GPU/NPU`, `CTX`, RAM/Hardware profile (`HardwareProfile`, including 6 GB Galaxy S20 FE hints), GPU cache clear.
- Embedded `assets/webui/index.html` (~4 KB) acts solely as a PIN-protected bootstrap to download/upload and atomically install `webui.zip` into `filesDir/webui/` via `WebUiManager` (`ZipInstaller`, Zip Slip + SHA-256 verification).
- Multi-page decoupled Web UI (`webui/`) provides Dashboard, LLM Engine, Chat, PII Anonymizer, Embeddings, Reranker, Voice TTS, OCR, Model Hub (`EdgeDownloader` + `catalog.json`), Diagnostics (M1 Prefill Benchmark + live M4 Tool Calling Self-Test + Crash Log viewer), Logs, and Settings & Guides.

### Edge Helpers & Downloads (`edge/`)

- `OnnxEmbeddingEngine` + `WordPieceTokenizer`: CPU ONNX Runtime (`1.32.0`) serving `/v1/embeddings` and Ollama `/api/embed` + `/api/embeddings`.
- `OnnxRerankerEngine` + `WordPieceTokenizer.tokenizePair`: Cross-Encoder ONNX reranker serving `POST /v1/rerank`.
- `PiiAnonymizerEngine` + `OnnxNerEngine`: deterministic Italian PII rules + optional ONNX NER serving `/v1/anonymize` and `/v1/deanonymize`.
- `AndroidTtsEngine`: offline native `TextToSpeech` WAV synthesis serving `GET /v1/audio/voices` and `POST /v1/audio/speech`.
- `OcrEngine`: on-device bundled ML Kit Latin OCR (`com.google.mlkit:text-recognition:16.0.1`) serving `POST /v1/ocr`.
- `EdgeDownloader`: HTTPS-only downloader restricted to trusted hosts (`DownloadSecurity`) with optional `hf_token` sent exclusively to Hugging Face hosts.

## Module boundaries

| Area | Owns | Must not own |
|---|---|---|
| Runtime provider | Engine loading, execution, token generation | UI state, HTTP mapping |
| ModelManager | Model lifecycle, memory checks | HTTP parsing |
| RequestQueue | Serialization and backpressure | Rendering, engine details |
| Server layer | Endpoints, SSE/NDJSON, compatibility mapping, prompt assembly call | Engine internals |
| Android UI | Device controls, model picking, tests via HTTP | Inference pipeline, server lifecycle |

Closing or swiping away the UI must not stop the server nor release locks.
