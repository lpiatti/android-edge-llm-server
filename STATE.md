# android-edge-llm-server — Stato

> Foto del presente: riscrivi, non accodare.

## Obiettivo

Server AI edge Android-native sempre attivo (24/7 su AC/Wi-Fi), con:
1. API OpenAI e Ollama complete per modelli LLM 2B–4B (`.litertlm` via LiteRT-LM);
2. UI Android minimale stile appliance (`CONTROL` | `LOGS`, crash diagnostics conservata) + mini Web UI HTML embedded (`/ui`) protetta da PIN LAN (`1357`);
3. Micro-servizi "aiutanti" indipendenti su CPU per altri LLM: `/v1/embeddings` (modelli ONNX selezionabili) e `/v1/anonymize` + `/v1/deanonymize` (regole italiane + NER ONNX opzionale).

**Criterio di riuscita:** APK `2.1.0` compilato e verificato in CI su GitHub Actions (`dev-latest`), stabile su dispositivo fisico in GPU/CPU e utilizzabile via Web UI e API standard.

## Stato attuale

Branch **`feature/v2-webui-edge-services`** (basato sul lavoro `v2` della PR #9, app `2.1.0` / `versionCode 3`):
- **Motore LLM & GPU:** `litertlm-android:0.20.1` + Kotlin `2.3.21` + Ktor `3.4.3`; `maxNumTokens` passato esplicitamente a `EngineConfig` (default `2048`, opzioni `1K/2K/4K/8K`); slot cache compilata GPU 1-modello persistente; zero-copy rigoroso in `UriHelper`; rimossi Deep Sweep e copia multi-GB in cache; conservati `crash_log.txt` e `loading.marker`.
- **UI Android snellita:** `MainActivity.kt` ridotta a 2 tab (`CONTROL` | `LOGS`) con stato daemon, indirizzo `/ui`, PIN LAN (`1357`), selettore modello `.litertlm`, `CPU/GPU/NPU`, `CTX`, audit RAM e pulizia manuale cache GPU.
- **Web UI (`/ui`) & Admin API (`/admin/*`):** pannello HTML/JS/CSS embedded servito da Ktor (PIN `X-Admin-Pin`), controllo modelli LLM/ONNX, chat streaming, tester anonimizzatore/embedding, log live.
- **Edge Helpers (`onnxruntime-android:1.32.0`):**
  - `POST /v1/embeddings` (OpenAI-compatibile, modelli selezionabili in `/sdcard/Download/llm-server/models/onnx/`).
  - `POST /v1/anonymize` e `POST /v1/deanonymize` (regole italiane CF/P.IVA/IBAN/email/telefono/carta/IP + NER ONNX opzionale).
- **Test JVM:** `RequestQueueTest`, `ConversationPlannerTest`, `GenerationPipelineTest`, `ApiMappingTest`, `PiiAnonymizerTest`, `WordPieceTokenizerTest`, `AdminAuthTest`.

## Prossimo passo

1. Verificare CI verde su PR verso `main` e scaricare l'APK dalla pre-release `dev-latest`:
   https://github.com/lpiatti/android-edge-llm-server/releases/download/dev-latest/edge-llm-server-debug.apk
2. Collaudo su telefono:
   - Avviare server e aprire `http://<IP_TELEFONO>:8080/ui` dal browser (PIN default `1357`).
   - Caricare modello `.litertlm` 2B/4B in `GPU` con `CTX 2K`: verificare stabilità e riavvio rapido grazie allo slot cache 1-modello.
   - Testare `Edge Helpers` (anonimizzazione italiana immediata + caricamento di una cartella ONNX in `/sdcard/Download/llm-server/models/onnx/`).

## Misure

| Device | Backend | Modello | TTFT ~500 tok | TTFT ~2000 tok | TTFT ~4000 tok | Decode tok/s |
|---|---|---|---|---|---|---|
| — | — | — | da misurare su device | | | |

## Decisioni e vincoli attivi

- Nessun build locale: compilazione, test JVM e APK solo via GitHub Actions CI.
- LiteRT-LM `0.20.1` per LLM `.litertlm`; ONNX Runtime Mobile `1.32.0` su CPU per micro-modelli helper selezionabili.
- Server stateless su API LLM (`RequestQueue` single-worker); coda separata per embedding/NER.
- Web UI `/ui` e route `/admin/*` protette da PIN LAN (default `1357`); API `/v1/*` e `/api/*` con API key opzionale.
- Licenza PolyForm Noncommercial 1.0.0.

## Richieste attive

Nessuna.

## Review

Nessuna.

## Riferimenti

- [Roadmap](docs/roadmap.md) · [Contratto API](docs/api-contract.md) · [Backlog](docs/backlog.md)
- [Decisioni](DECISIONI.md) · [Architettura](docs/architecture.md) · [Indice docs](docs/index.md)
