# android-edge-llm-server — Stato

> Foto del presente: riscrivi, non accodare.

## Obiettivo

Server AI edge Android-native sempre attivo (24/7 su AC/Wi-Fi, classe minima target **Galaxy S20 FE 6 GB RAM**), con:
1. API OpenAI e Ollama complete per modelli LLM 1B–4B (`.litertlm` via LiteRT-LM, `arm64-v8a`);
2. UI Android minimale stile appliance (`CONTROL` | `LOGS`, crash diagnostics conservata) + bootstrap HTML minimo (`/ui`) capace di scaricare e installare `webui.zip` protetto da GitHub Releases;
3. Web UI multi-pagina disaccoppiata (`webui/`): Dashboard, Engine LLM, Chat, PII Anonymizer, Embeddings, Reranker, Voice TTS, OCR, Model Hub fidato (Hugging Face), Diagnostica (M1 Prefill + M4 Tool Call 4/4 + Crash Log), Log e Settings/Guides;
4. Micro-servizi "aiutanti" indipendenti su CPU/nativo per altri LLM: Embeddings (`/v1/embeddings` + `/api/embed`), Reranker (`/v1/rerank`), Anonymizer (`/v1/anonymize` + `/v1/deanonymize`), Voice TTS (`/v1/audio/speech` + `/v1/audio/voices`) e OCR (`/v1/ocr`).

**Criterio di riuscita:** APK slim `2.3.0` (`arm64-v8a`) + `webui.zip` + `manifest.json` compilati e verificati in CI su GitHub Actions (`dev-latest`), pronti per collaudo completo e successivo RUN 2 (UI design & Release `v1.0.0`).

## Stato attuale

Branch **`feature/v2-webui-edge-services`** (PR #10 verso `main`, app **`2.3.0`** / `versionCode 5` — **RUN 1 Feature Freeze**):
- **Fix Tool Calling & Coda (`ApiServer` + `LiteRtLmInferenceProvider`):** timeout rigoroso `90s` su `runGeneration` (HTTP 504 + `conversation.cancelProcess()`), sblocco garantito di `RequestQueue`, `ToolSchemaFormatter` che rimuove `"required": []` vuoto e logging callback dettagliato; Diagnostica M4 ora mostra step live, tempi ms e pulsante Stop.
- **Nuovi Edge Helpers (RUN 1):**
  - `OnnxRerankerEngine` (`POST /v1/rerank`, `/admin/onnx/reranker/*`) + `WordPieceTokenizer.tokenizePair` + `ms-marco-MiniLM-L-6-v2` e `bge-reranker-base` in `catalog.json`.
  - `AndroidTtsEngine` (`GET /v1/audio/voices`, `POST /v1/audio/speech` WAV offline, zero RAM extra).
  - `OcrEngine` con ML Kit `text-recognition:16.0.1` (`POST /v1/ocr` raw image o `image_base64`, downsample 2560px).
- **Web UI `2.3.0` & Smoke Test CLI:** nuove pagine Reranker, Voice TTS, OCR, visibilità netta fine download con CTA `Load Now`, visualizzatore `crash_log.txt` (`/admin/crash-log`), e `scripts/test_api_suite.py` eseguibile da PC.
- **Test JVM:** `RequestQueueTest`, `ConversationPlannerTest`, `GenerationPipelineTest`, `ApiMappingTest`, `PiiAnonymizerTest`, `WordPieceTokenizerTest` (con `tokenizePair`), `AdminAuthTest`, `DownloadSecurityTest`, `ZipInstallerTest`, `OnnxRerankerMathTest`, `AndroidTtsLogicTest`, `OcrInputParserTest`, `ToolSchemaFormatterTest`.

## Prossimo passo

1. Collaudare APK `2.3.0` e Web UI `2.3.0` su telefono (inclusi M4 Tool Calling, Voice TTS, OCR, Reranker e `python scripts/test_api_suite.py http://<IP>:8080`).
2. **RUN 2 (UI Design & Release `v1.0.0`):** restyling grafico della Web UI (font 16px+, sidebar raggruppata, card pulite), puntamento default a `webui-latest` su `main`, pulizia README e creazione Release `v1.0.0` su GitHub dopo il merge di PR #10.

## Misure

| Device | Backend | Modello | TTFT ~500 tok | TTFT ~2000 tok | TTFT ~4000 tok | Decode tok/s |
|---|---|---|---|---|---|---|
| — | — | — | da misurare su device | | | |

## Decisioni e vincoli attivi

- Nessun build locale: compilazione, test JVM e APK solo via GitHub Actions CI.
- Target binario minimo `arm64-v8a`; `minSdk 29`, classe hardware minima supportata **Galaxy S20 FE (6 GB RAM)**.
- Pubblicazione `webui-latest` protetta su `main` / `workflow_dispatch`; PR #10 lasciata aperta fino al merge manuale di Luigi.
- Server stateless su API LLM (`RequestQueue` single-worker + timeout `90s` per turno); lock/coda separati per Embedding, Reranker, NER, TTS e OCR.
- Web UI `/ui` e route `/admin/*` protette da PIN LAN (default `1357`); `hf_token` inviato solo a `huggingface.co` / `hf.co`.
- Licenza PolyForm Noncommercial 1.0.0.

## Richieste attive

Nessuna.

## Review

PR #10 aperta per revisione e collaudo su device prima di RUN 2 e merge su `main`.

## Riferimenti

- [Roadmap](docs/roadmap.md) · [Contratto API](docs/api-contract.md) · [Backlog](docs/backlog.md)
- [Decisioni](DECISIONI.md) · [Architettura](docs/architecture.md) · [Indice docs](docs/index.md)
