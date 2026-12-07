# android-edge-llm-server — Stato

> Foto del presente: riscrivi, non accodare.

## Obiettivo

Server AI edge Android-native sempre attivo (24/7 su AC/Wi-Fi, classe minima target **Galaxy S20 FE 6 GB RAM**), con:
1. API OpenAI e Ollama complete per modelli LLM 1B–4B (`.litertlm` via LiteRT-LM, `arm64-v8a`);
2. UI Android minimale stile appliance (`CONTROL` | `LOGS`, crash diagnostics conservata) + bootstrap HTML minimo (`/ui`) capace di scaricare e installare `webui.zip` protetto da GitHub Releases;
3. Web UI multi-pagina disaccoppiata (`webui/`) con design moderno Dark/Light, leggibilità `16px+` (`rem`), drawer mobile a scomparsa e notifiche toast persistenti;
4. Micro-servizi "aiutanti" indipendenti su CPU/nativo per altri LLM: Embeddings (`/v1/embeddings` + `/api/embed`), Reranker (`/v1/rerank`), Anonymizer (`/v1/anonymize` + `/v1/deanonymize`), Voice TTS (`/v1/audio/speech` + `/v1/audio/voices`) e OCR (`/v1/ocr`).

**Criterio di riuscita:** APK slim `2.4.1` (`arm64-v8a`) + `webui.zip` + `manifest.json` compilati e verificati in CI su GitHub Actions (`dev-latest`), Web UI verificata con QA interattiva su browser desktop e mobile, collaudati su dispositivo reale e pronti per successiva Release `v1.0.0` su `main`.

## Stato attuale

Branch **`feature/v2-webui-edge-services`** (PR #10 verso `main`, app **`2.4.1`** / `versionCode 7` locale, `100 + GITHUB_RUN_NUMBER` in CI):
- **Web UI `2.4.1`:** topbar e sidebar sinistra fisse al viewport (`100dvh`, scroll isolato in `<main>` anche su mobile), Overview ripulita dalle card ridondanti di navigazione, selettore **Auto-load LLM on Server Start** (default `OFF`) in pagina `LLM Engine`.
- **Auto-load LLM opzionale (default OFF):** `LlmServerService` avvia il server HTTP senza caricare automaticamente l'LLM finché non viene abilitato esplicitamente da UI Android (`CONTROL`) o Web UI (`POST /admin/settings/auto-load`).
- **Aggiornamenti APK in-place:** `app/dev-debug.keystore` stabile nel repo (con supporto opzionale ai secret CI) e `versionCode` monotono (`100 + GITHUB_RUN_NUMBER`), così i build CI successivi aggiornano l'app senza disinstallare.
- **Collaudo live su Google Pixel 9 (`192.168.1.140:8080`, v2.4.0):** `test_api_suite.py` (corretto placeholder `[CF_`) superato con **11 PASS, 3 SKIP, 0 FAIL** (`/health`, `/api/version`, `/v1/models`, `/admin/status`, `/v1/anonymize` + `/v1/deanonymize`, `/v1/audio/voices` 634 voci, `/v1/audio/speech` WAV 91 KB, `/v1/ocr` ML Kit 541 ms, `/v1/chat/completions` anche SSE, `/api/chat`); 3 SKIP solo perché ONNX Embedding/Reranker non erano caricati (`all-MiniLM-L6-v2` già presente su disco).

## Prossimo passo

1. Eseguire `git push origin feature/v2-webui-edge-services` per avviare la CI su PR #10 e generare APK + Web UI `2.4.1` (`dev-latest`).
2. Sul telefono fisico: eseguire un'ultima disinstallazione/reinstallazione per passare dalla vecchia chiave CI effimera al nuovo keystore stabile (`dev-debug.keystore`), poi aggiornare la Web UI a `2.4.1` da *Settings & Guides* (da `2.4.1` in poi gli APK si aggiorneranno direttamente sopra i precedenti).
3. Quando Luigi approva il merge su `main`: cambiare `WebUiManager.DEFAULT_BASE_URL` su `webui-latest`, chiudere/unire PR #10 su `main` e creare la **Release `v1.0.0`** su GitHub.

## Misure

| Device | Backend | Modello | TTFT ~500 tok | TTFT ~2000 tok | TTFT ~4000 tok | Decode tok/s |
|---|---|---|---|---|---|---|
| — | — | — | da misurare su device | | | |

## Decisioni e vincoli attivi

- Nessun build locale: compilazione, test JVM e APK solo via GitHub Actions CI.
- Target binario minimo `arm64-v8a`; `minSdk 29`, classe hardware minima supportata **Galaxy S20 FE (6 GB RAM)**.
- Pubblicazione `webui-latest` protetta su `main` / `workflow_dispatch`; PR #10 lasciata aperta fino al merge manuale di Luigi (per questo `DEFAULT_BASE_URL` resta `dev-latest` fino al merge).
- Server stateless su API LLM (`RequestQueue` single-worker + timeout `90s` per turno); lock/coda separati per Embedding, Reranker, NER, TTS e OCR.
- Web UI `/ui` e route `/admin/*` protette da PIN LAN (default `1357`); `hf_token` inviato solo a `huggingface.co` / `hf.co`.
- Licenza PolyForm Noncommercial 1.0.0.

## Richieste attive

Nessuna.

## Review

PR #10 aperta per collaudo rapido su telefono reale prima di merge su `main` e tag `v1.0.0`.

## Riferimenti

- [Roadmap](docs/roadmap.md) · [Contratto API](docs/api-contract.md) · [Backlog](docs/backlog.md)
- [Decisioni](DECISIONI.md) · [Architettura](docs/architecture.md) · [Indice docs](docs/index.md)
