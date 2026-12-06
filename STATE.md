# android-edge-llm-server — Stato

> Foto del presente: riscrivi, non accodare.

## Obiettivo

Server AI edge Android-native sempre attivo (24/7 su AC/Wi-Fi, classe minima target **Galaxy S20 FE 6 GB RAM**), con:
1. API OpenAI e Ollama complete per modelli LLM 1B–4B (`.litertlm` via LiteRT-LM, `arm64-v8a`);
2. UI Android minimale stile appliance (`CONTROL` | `LOGS`, crash diagnostics conservata) + bootstrap HTML minimo (`/ui`) capace di scaricare e installare `webui.zip` protetto da GitHub Releases;
3. Web UI multi-pagina disaccoppiata (`webui/`) con design moderno Dark/Light, leggibilità `16px+` (`rem`), drawer mobile a scomparsa e notifiche toast persistenti;
4. Micro-servizi "aiutanti" indipendenti su CPU/nativo per altri LLM: Embeddings (`/v1/embeddings` + `/api/embed`), Reranker (`/v1/rerank`), Anonymizer (`/v1/anonymize` + `/v1/deanonymize`), Voice TTS (`/v1/audio/speech` + `/v1/audio/voices`) e OCR (`/v1/ocr`).

**Criterio di riuscita:** APK slim `2.4.0` (`arm64-v8a`) + `webui.zip` + `manifest.json` compilati e verificati in CI su GitHub Actions (`dev-latest`), Web UI verificata con QA interattiva su browser desktop e mobile, pronti per rapido collaudo su telefono e successiva Release `v1.0.0` su `main`.

## Stato attuale

Branch **`feature/v2-webui-edge-services`** (PR #10 verso `main`, app **`2.4.0`** / `versionCode 6` — **RUN 2 completato**):
- **Web UI `2.4.0` (UI Design Overhaul):** tipografia fluida `rem` (`16px` base), temi **Dark / Light** commutabili, sidebar raggruppata (*Core / AI Services / System*), drawer mobile a scomparsa (`< 860px`) con header a due righe pulite e zero sovrapposizioni, toast accessibili a completamento download con CTA `Load Now →`, bottoni `Copy curl`, badge `Installed ✓` su Model Hub e anteprima immagine su OCR.
- **Bootstrap HTML aggiornato:** [`app/src/main/assets/webui/index.html`](app/src/main/assets/webui/index.html) allineato allo stile moderno con selettore rapido `Dev Latest` / `Stable Main`.
- **Verifica visiva & funzionale in browser reale:** superata su `127.0.0.1:8787/ui` sia su Desktop (`1280×800`, 4 KPI allineate) che su Mobile (`390×844`, topbar e drawer puliti, overflow orizzontale zero, `0` errori console), M4 Tool Calling `4/4 PASSED`, Voice TTS e Reranker.
- **`README.md` pronto per pubblicazione:** aggiornato con matrice endpoint completa, Quick Start, guida Galaxy S20 FE e architettura di sicurezza.

## Prossimo passo

1. Breve collaudo di Luigi sul telefono fisico con APK `2.4.0` (`dev-latest`), aggiornamento Web UI `2.4.0` e `python scripts/test_api_suite.py http://<IP>:8080`.
2. Quando Luigi approva il merge su `main`: cambiare `WebUiManager.DEFAULT_BASE_URL` su `webui-latest`, chiudere/unire PR #10 su `main` e creare la **Release `v1.0.0`** su GitHub.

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
