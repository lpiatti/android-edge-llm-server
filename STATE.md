# android-edge-llm-server — Stato

> Foto del presente: riscrivi, non accodare.

## Obiettivo

Server AI edge Android-native sempre attivo (24/7 su AC/Wi-Fi, classe minima target **Galaxy S20 FE 6 GB RAM**), con:
1. API OpenAI e Ollama complete per modelli LLM 1B–4B (`.litertlm` via LiteRT-LM, `arm64-v8a`);
2. UI Android minimale stile appliance (`CONTROL` | `LOGS`, crash diagnostics conservata) + bootstrap HTML minimo (`/ui`) capace di scaricare e installare `webui.zip` protetto da GitHub Releases;
3. Web UI multi-pagina disaccoppiata (`webui/`): Dashboard, Engine LLM, Chat, Anonymizer, Embeddings, Model Hub fidato (Hugging Face), Diagnostica (M1 Prefill + M4 Tool Call 4/4), Log e Guide/Impostazioni;
4. Micro-servizi "aiutanti" indipendenti su CPU per altri LLM: `/v1/embeddings` + `/api/embed` + `/api/embeddings` (modelli ONNX selezionabili) e `/v1/anonymize` + `/v1/deanonymize` (regole italiane + NER ONNX opzionale).

**Criterio di riuscita:** APK slim `2.2.0` (`arm64-v8a`) + `webui.zip` + `manifest.json` compilati e verificati in CI su GitHub Actions (`dev-latest`), stabili su dispositivo fisico (inclusa classe 6 GB RAM) e aggiornabili lato Web UI senza ricompilare l'APK.

## Stato attuale

Branch **`feature/v2-webui-edge-services`** (PR #10 verso `main`, app **`2.2.0`** / `versionCode 4`):
- **APK Slim ARM64:** `abiFilters += listOf("arm64-v8a")` e `useLegacyPackaging = true` in `app/build.gradle.kts` (elimina JNI x86/x86_64/armeabi-v7a da ~220 MB verso ~50–65 MB).
- **Motore LLM, GPU & Profilo S20 FE:** `litertlm-android:0.18.1` + Kotlin `2.3.21` + Ktor `3.4.3`; `maxNumTokens` esplicito (`1K/2K/4K/8K`); slot cache compilata GPU 1-modello persistente; `HardwareProfile` ripristinato in `ModelManager.kt` con rilevamento classe `<= 6 GB RAM` (`is6GbClass`) ed Exynos/Mali (`isExynosOrMaliHint`).
- **Bootstrap & Web UI disaccoppiata (`WebUiManager` + `webui/`):** `assets/webui/index.html` (~4 KB) gestisce login PIN LAN (`1357`) e download/upload di `webui.zip` in `filesDir/webui/` (Zip Slip check, limite 20 MB, SHA-256). Workflow `.github/workflows/webui-release.yml` limitato ai `push` su `main` / `workflow_dispatch`; `android-ci.yml` pubblica `edge-llm-server-debug.apk`, `webui.zip` e `manifest.json` su `dev-latest` per il collaudo della PR #10.
- **Model Hub (`EdgeDownloader`) & Edge Helpers (`onnxruntime-android:1.32.0`):**
  - Catalogo curato in `webui/catalog.json` con URL Hugging Face verificati (LLM + ONNX Embeddings + NER), `hf_token` opzionale inviato solo a host Hugging Face, e URL HTTPS personalizzati su domini fidati.
  - Embeddings: `POST /v1/embeddings` (OpenAI) + `POST /api/embed` e `POST /api/embeddings` (Ollama) collegati a `OnnxEmbeddingEngine`.
  - Anonymizer: `POST /v1/anonymize` e `POST /v1/deanonymize`.
- **Diagnostica recuperata:** Benchmark Prefill M1 e Tool Calling Self-Test 4/4 (M4) nella pagina `Diagnostics` della Web UI.
- **Test JVM:** `RequestQueueTest`, `ConversationPlannerTest`, `GenerationPipelineTest`, `ApiMappingTest`, `PiiAnonymizerTest`, `WordPieceTokenizerTest`, `AdminAuthTest`, `DownloadSecurityTest`, `ZipInstallerTest`.

## Prossimo passo

1. Verificare CI verde su PR #10 e scaricare da `dev-latest`:
   https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest/edge-llm-server-debug.apk
2. Collaudo su telefono (incluso **Galaxy S20 FE**):
   - Installare APK `2.2.0`, avviare il server e aprire `http://<IP_TELEFONO>:8080/ui` (PIN `1357`).
   - Dal bootstrap scaricare e installare `webui.zip`.
   - Scaricare un modello ONNX embedding (es. `all-MiniLM-L6-v2`) e/o LLM 1B–2B dal **Model Hub**.
   - Verificare in **Diagnostics** M1 Prefill Benchmark e M4 Tool Call 4/4 (su 6 GB RAM preferire modelli INT4 `1B–2B` e `CTX 2K`).
3. **Giro 2 (dopo il merge di PR #10 da parte del proprietario):** nuovi Edge Helpers modulari (Voice TTS Android / OCR / Reranker).

## Misure

| Device | Backend | Modello | TTFT ~500 tok | TTFT ~2000 tok | TTFT ~4000 tok | Decode tok/s |
|---|---|---|---|---|---|---|
| — | — | — | da misurare su device | | | |

## Decisioni e vincoli attivi

- Nessun build locale: compilazione, test JVM e APK solo via GitHub Actions CI.
- Target binario minimo `arm64-v8a`; `minSdk 29`, classe hardware minima supportata **Galaxy S20 FE (6 GB RAM)**.
- Pubblicazione `webui-latest` protetta su `main` / `workflow_dispatch`; PR #10 lasciata aperta fino al merge manuale di Luigi.
- Server stateless su API LLM (`RequestQueue` single-worker); coda separata per embedding/NER.
- Web UI `/ui` e route `/admin/*` protette da PIN LAN (default `1357`); `hf_token` inviato solo a `huggingface.co` / `hf.co`.
- Licenza PolyForm Noncommercial 1.0.0.

## Richieste attive

Nessuna.

## Review

PR #10 aperta per revisione e collaudo su device prima del merge su `main`.

## Riferimenti

- [Roadmap](docs/roadmap.md) · [Contratto API](docs/api-contract.md) · [Backlog](docs/backlog.md)
- [Decisioni](DECISIONI.md) · [Architettura](docs/architecture.md) · [Indice docs](docs/index.md)
