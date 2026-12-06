# Android Edge LLM Server

Turn an Android 10+ phone (tested target class: **Galaxy S20 FE 6 GB RAM** and up, `arm64-v8a`) into a 24/7 LAN edge AI node exposing **OpenAI- & Ollama-compatible LLM endpoints**, **CPU ONNX Embeddings & Reranker**, **Italian PII Anonymizer**, **Offline Voice TTS**, **On-Device ML Kit OCR**, and a **hot-updatable multi-page Web UI** (`webui.zip`).

**Status:** `v2.4.0` release candidate in [PR #10](https://github.com/lpiatti/android-edge-llm-server/pull/10) (`dev-latest` pre-release) — ready for device smoke check before merging to `main` and tagging `v1.0.0`. Roadmap: [docs/roadmap.md](docs/roadmap.md).

## Feature Matrix

| Capability | Endpoint(s) | Engine / Runtime |
|---|---|---|
| **LLM Chat & Streaming** | `POST /v1/chat/completions`, `POST /api/chat`, `/api/generate` | LiteRT-LM `0.18.1` (`.litertlm`, GPU / CPU / NPU, KV reuse, 90s timeout + native cancel) |
| **Native Tool Calling** | OpenAI & Ollama `tools` / `tool_calls` / `role:"tool"` | LiteRT-LM (`automaticToolCalling = false`, client executes tools) |
| **Embeddings** | `POST /v1/embeddings`, `POST /api/embed`, `/api/embeddings` | CPU ONNX Runtime `1.32.0` (`all-MiniLM-L6-v2`, `multilingual-e5-small`, `bge-small`) |
| **Reranker** | `POST /v1/rerank` | CPU ONNX Cross-Encoder (`ms-marco-MiniLM-L-6-v2`, `bge-reranker-base`) |
| **PII Anonymizer** | `POST /v1/anonymize`, `POST /v1/deanonymize` | Deterministic Italian rules (CF, P.IVA, IBAN, Email, Phone, Card, IP) + optional ONNX NER |
| **Voice TTS** | `GET /v1/audio/voices`, `POST /v1/audio/speech` | Android native `TextToSpeech` (offline WAV synthesis, 0 extra RAM) |
| **OCR** | `POST /v1/ocr` | Google ML Kit bundled Latin OCR (raw `image/*` bytes or JSON `image_base64`) |
| **Web Control Panel** | `GET /ui`, `/admin/*` | Minimal embedded bootstrap → downloads decoupled `webui.zip` (PIN-protected, Dark/Light UI) |

## Quick Start

1. **Install the slim `arm64-v8a` APK** (~52 MB debug build on `dev-latest`):
   https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest/edge-llm-server-debug.apk
2. Launch the app, grant Notification + Storage permissions, tap **START SERVER** (default LAN Admin PIN: `1357`).
3. From any browser on your LAN, open `http://<ANDROID_IP>:8080/ui`, unlock with PIN `1357`, and click **Download & Install Web UI** on the bootstrap card (downloads verified `webui.zip` without reinstalling the APK).
4. Use **Model Hub** inside the Web UI to download an embedding/reranker ONNX bundle or a `.litertlm` LLM directly from Hugging Face onto the phone.
5. Run the automated LAN API suite from a PC (Python 3 stdlib only):
   ```bash
   python scripts/test_api_suite.py http://<ANDROID_IP>:8080
   ```

## Hardware & Galaxy S20 FE (6 GB RAM) Guidance

* **App Battery Setting:** Set **App Info → Battery → Unrestricted** so Android One UI / Doze does not freeze background sockets.
* **6 GB RAM Devices:** Start with `1B–1.5B` INT4/Q8 models (`Gemma 3 1B IT`, `Qwen 2.5 1.5B`) and `CTX 1K–2K`. A **1-model persistent GPU shader cache slot** (`cacheDir/litertlm_cache`) avoids multi-GB duplication and keeps restarts fast.
* **Crash Recovery (`crash_log.txt` & `loading.marker`):** Native OOMs or GPU driver init failures during model load are automatically caught and shown on next launch (and exposed read-only in Web UI **Diagnostics → Crash Log**).

## Security & Decoupled Web UI Architecture

* **Protected Web UI Releases:** [.github/workflows/webui-release.yml](.github/workflows/webui-release.yml) publishes `webui-latest` **only** on `push` to `main` or `workflow_dispatch`; external PR contributors cannot push unreviewed Web UI bundles.
* **Integrity & Zip Safety:** `WebUiManager` (`ZipInstaller`) enforces Zip Slip canonical path guards, a 20 MB cap, SHA-256 verification against `manifest.json`, and atomic swap in `filesDir/webui/`.
* **Download Host Allowlist & HF Token Isolation:** `EdgeDownloader` restricts HTTPS downloads to trusted hosts (`huggingface.co`, `hf.co`, `github.com`, `githubusercontent.com`) and attaches optional Hugging Face Read Tokens (`hf_...`) strictly to `huggingface.co` / `hf.co` (never to presigned CDN redirects).
* **LAN Access Controls:** `/ui` and `/admin/*` require `X-Admin-Pin` (default `1357`, changeable in UI/Android); inference endpoints `/v1/*` and `/api/*` support an optional `Authorization: Bearer <key>`.

## Tested Models

* **LLM:** `litert-community/gemma-4-E2B-it-litert-lm` (`2B`, GPU/CPU), `litert-community/Qwen2.5-1.5B-Instruct`, `litert-community/Gemma3-1B-IT`
* **ONNX Embeddings / Reranker / NER:** `Xenova/all-MiniLM-L6-v2`, `Xenova/multilingual-e5-small`, `Xenova/bge-small-en-v1.5`, `Xenova/ms-marco-MiniLM-L-6-v2`, `Xenova/bge-reranker-base`, `Xenova/bert-base-multilingual-cased-ner-hrl`

## Documentation

| Document | Description |
|---|---|
| [STATE.md](STATE.md) | Current state and next step (IT). |
| [docs/roadmap.md](docs/roadmap.md) | Goal and milestones M0–M7 + pre-v1.0 runs (IT). |
| [docs/api-contract.md](docs/api-contract.md) | HTTP contract and **compatibility matrix**. |
| [docs/architecture.md](docs/architecture.md) | Components and boundaries (Foreground Service, queue, provider, Edge helpers, Web UI). |
| [docs/daemon-stability-guidelines.md](docs/daemon-stability-guidelines.md) | Wakelocks, Doze, memory (LMK), self-healing. |
| [DECISIONI.md](DECISIONI.md) | Decision log (IT). |
| [docs/index.md](docs/index.md) | Full documentation index. |
| [AGENTS.md](AGENTS.md) | Operating contract for coding agents. |

## Licensing

This repository is licensed under the **PolyForm Noncommercial License 1.0.0**.
You are free to use, modify, share, and build upon this software for any **noncommercial** purpose — personal projects, research, education, and nonprofit use. Commercial use rights remain reserved to the author. Contributions are welcome: by submitting a contribution you agree it is licensed to the project owner under the same terms. See the [LICENSE](LICENSE) file for the full text.
