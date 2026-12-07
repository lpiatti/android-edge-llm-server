# DECISIONI.md — android-edge-llm-server

Registro append-only delle decisioni durevoli del progetto. Ci va ciò che il
diff non spiega: il problema che ha motivato la scelta e l'alternativa scartata.

Lo storico dettagliato delle decisioni architetturali precedenti (ADR 1–14) è
archiviato in [`docs/archive/decision-log-adr-1-14.md`](docs/archive/decision-log-adr-1-14.md);
quelle ancora vigenti sono riassunte nella voce del 2026-09-26.
Le voci superate non si cancellano: una voce successiva lo dichiara.

---

## 2026-09-05 — Adozione nel Metodo Agorà v3.3
- **Decisione:** adozione del progetto nel Metodo Agorà v3.3 mantenendo il repository Git autonomo esistente, la pipeline remota di compilazione GitHub Actions CI e i vincoli di non build locale.
- **Perché:** integrare la governance della workspace senza alterare la struttura e i file richiesti dal job di verifica bootstrap della CI (`.github/workflows/android-ci.yml`) né forzare ambienti locali non presenti.
- **Alternativa scartata:** riscrittura o rilocazione dei file di documentazione e istruzioni agenti, che avrebbe rotto la verifica vincolante di GitHub Actions CI.

---

## 2026-09-06 — RequestQueue (S2), LiteRT-LM 0.16.1 e Terminal UX
- **Decisione:** Implementazione di `RequestQueue` single-worker FIFO serializzata (capacità 4 slot, timeout 120s) con ritorno di HTTP 429 (`rate_limit_exceeded` / `Retry-After: 30`) sia su overflow che timeout; aggiornamento dell'SDK `litertlm-android` a `0.16.1` con applicazione di `SamplerConfig(temperature, topP)`; introduzione in Tab 3 di Quick Shell Prompt interattiva, preset di collaudo e console SSE; adozione rigorosa dell'estetica TUI/terminale monospazio a contrasto elevato, con rimozione delle console ridondanti da Tab 1 e 2 e centralizzazione nel Tab 4 con strumenti di copia e pulizia.
- **Perché:** L'acceleratore edge non supporta inferenze concorrenti e crasha per LMK; la serializzazione FIFO con backpressure 429 garantisce stabilità operativa 24/7. LiteRT-LM 0.16.1 sblocca il controllo sui parametri di campionamento e ottimizza il rilascio KV-cache C++. L'interfaccia a terminale mantiene la reattività, un APK compatto (<2.5MB) e un'esperienza sviluppatore chiara e priva di sovrastrutture grafiche.
- **Alternativa scartata:** Concorrenza multi-thread a livello motore (insostenibile su SoC mobile per VRAM/RAM), UI a card arrotondate stile web/Bootstrap (rifiutate esplicitamente per incoerenza con l'anima console dell'app).

---

## 2026-09-06 — Stabilizzazione LiteRT-LM 0.16.1, Allineamento Coroutines 1.11.0 e Governance Cache/RAM
- **Decisione:** Mantenimento di `litertlm-android:0.16.1` con forzatura esplicita di `kotlinx-coroutines-core:1.11.0` e `kotlinx-coroutines-android:1.11.0` in `app/build.gradle.kts`; isolamento della compilazione cache MLDrift in cartella privata dedicata (`context.cacheDir/litertlm_cache`); implementazione di `purgeCacheFiles()` con esecuzione automatica sia all'avvio dell'app (`onCreate`) sia alla chiusura (`onDestroy` di Activity e Service) e allo scaricamento del modello (`unloadActiveModel`), con scansione bonificatrice della cartella pubblica `/sdcard/Download/llm-server/models/` dai file orfani `*_mldrift_*`, preservando tassativamente i file `.litertlm`; integrazione di diagnostica RAM fisica reale (`ActivityManager.MemoryInfo`) e azione di trim memory sia nelle schermate di avvio che nel Tab 1 e nella `StatusIsland`.
- **Perché:** Il crash `NoSuchMethodError: SendChannel.close$default` su `onDone()` (Issue #2812 / #3334) era dovuto a una discrepanza ABI tra il bytecode dell'AAR 0.16.1 (compilato contro coroutines 1.11.0) e il POM Maven che dichiarava 1.9.0; l'allineamento a 1.11.0 risolve il crash alla radice senza rinunciare ai `SamplerConfig` e ai vantaggi prestazionali della 0.16.1. La gestione esplicita di `cacheDir` previene l'inquinamento della directory modelli con file temporanei pesanti e ne garantisce la pulizia deterministica all'avvio e alla chiusura.
- **Alternativa scartata:** Rollback a `0.11.0` o `0.13.1` (avrebbe privato il server dei parametri di campionamento dinamico temperatura/topP e del supporto avanzato Gemma 4).

---

## 2026-09-26 — Tag `v1` e riordino documentale (M0)
- **Decisione:** tag `v1` sul commit `2e73844` (merge PR #8) come primo traguardo. Documentazione ridotta a una fonte per tema: stato solo in `STATE.md`, decisioni solo qui, pianificazione in `docs/roadmap.md` + `docs/backlog.md`, contratto API in `docs/api-contract.md`; cartella `fable5/` sciolta, documenti storici in `docs/archive/`. Elenco dei file obbligatori della CI aggiornato di conseguenza.
- **Perché:** tre file di stato, due registri decisioni e tre roadmap si contraddicevano (es. `project-state.md` ancora in fase 0, MediaPipe come primo motore, APK < 2.5 MB); attività risultavano chiuse senza evidenza (benchmark di prefill mai registrato, script che non misurava il TTFT).
- **Alternativa scartata:** ritocchi puntuali ai documenti esistenti mantenendo i file imposti dalla CI. Supera l'"alternativa scartata" della voce 2026-09-05: la CI si adegua alla struttura, non il contrario.

---

## 2026-09-26 — ADR 1–14: sintesi di quelle vigenti
- **Decisione:** restano in vigore: minSdk 29 / targetSdk 34 (ADR 1); profilo server dedicato su AC e Wi-Fi (ADR 2); UI programmatica Kotlin senza XML/Compose (ADR 3); Foreground Service `specialUse` con wakelock, WifiLock, `START_STICKY`, `BootReceiver` (ADR 4); separazione UI/motore (ADR 5); build solo via GitHub Actions (ADR 6); Ktor CIO (ADR 7, 10); selettore interfaccia di bind (ADR 8); crash catcher in-app (ADR 11); LiteRT-LM motore primario (ADR 12); RequestQueue al posto di SessionManager (ADR 13); licenza PolyForm Noncommercial 1.0.0 (ADR 14). ADR 9 (console di dump HTTP) confluisce nel tab TEST di M7.
- **Perché:** rendere leggibile in un punto solo ciò che vincola il codice oggi.
- **Alternativa scartata:** mantenere due registri paralleli (causa delle contraddizioni).

---

## 2026-09-26 — Motivazione di ADR 3 corretta: niente vincolo "APK < 2.5 MB"
- **Decisione:** la UI resta programmatica senza XML/Compose per riproducibilità di build e controllo, non per la dimensione dell'APK. Il limite "< 2.5 MB" non è più un vincolo; la dimensione reale dell'APK va misurata dall'artifact CI e riportata in `STATE.md`.
- **Perché:** l'AAR `litertlm-android` include librerie native; il limite è con ogni probabilità già superato e usarlo come argomento contro altre scelte (es. llama.cpp) era fuorviante.
- **Alternativa scartata:** continuare a citare il limite senza verificarlo.

---

## 2026-09-26 — Motori di inferenza: LiteRT-LM unico, altri solo su bisogno concreto
- **Decisione:** nessuna generalizzazione multi-motore preventiva. GGUF/llama.cpp passa da "escluso" a primo candidato di backlog, da attivare solo davanti a un bisogno che LiteRT-LM non copre. ONNX Runtime ed ExecuTorch restano candidati per NPU/embeddings. Valutazione in `docs/backlog.md` §2.
- **Perché:** il rischio tecnico principale (prefill su contesti lunghi) non migliora cambiando motore: la GPU di LiteRT-LM è la via più rapida disponibile sui device di test; la scelta di modelli non-Gemma è già possibile in `.litertlm` (litert-community). Un'interfaccia progettata su un solo caso reale verrebbe sbagliata.
- **Alternativa scartata:** refactoring del provider per più motori ora; esclusione definitiva di GGUF (motivata da un limite APK non più valido).

---

## 2026-09-26 — Obiettivo e roadmap M0–M7
- **Decisione:** obiettivo: server con API OpenAI e Ollama compatibili al punto che client reali funzionano senza adattamenti, ottimizzato per la latenza, con UI minimale. "Completo" = matrice di `docs/api-contract.md` §0. Le sessioni Fable 5 S3–S8 confluiscono nei milestone M1–M7; la Web UI (ex S7) passa al backlog. Esclusi da "completo": embeddings, `/v1/completions` legacy, input multimodale, gestione modelli Ollama.
- **Perché:** il piano a sessioni era parzialmente eseguito senza evidenze e mescolava API, UI web e release; mancava una definizione verificabile di "finito".
- **Alternativa scartata:** proseguire con S3 così com'era pianificata.

---

## 2026-09-26 — UI Android: cosa si conserva
- **Decisione:** in M7 si conservano lo stile TUI/terminale, il percorso di avvio dopo l'installazione (onboarding permessi), il caricamento diretto del modello con scelta CPU/GPU e la separazione tra tab ENGINE (motore) e DAEMON (server HTTP). Si riordina il tab TEST come unico punto dei test (benchmark, self-test tool, preset) e si spezza `MainActivity.kt` per tab.
- **Perché:** sono le parti che il proprietario usa e apprezza; il resto è diventato rumore.
- **Alternativa scartata:** riprogettazione in 4 tab SERVER/MODELLI/TEST/LOG che fondeva motore e server.

---

## 2026-09-26 — M1–M7 in un'unica PR (#9), un commit per blocco
- **Decisione:** i milestone M1–M7 vengono sviluppati sul branch `claude/llm-edge-devices-onnx-gguf-75v46c` in un'unica PR, invece di "un milestone = una PR".
- **Perché:** l'agente può spingere solo su quel branch e il proprietario vuole collaudare un solo APK finale; i test in-app (tab TEST) rendono il collaudo un'unica sessione su device.
- **Alternativa scartata:** una PR per milestone, con un collaudo su device per ognuna.

---

## 2026-09-26 — Uso dell'API nativa LiteRT-LM 0.16.1 (storico, tool, JSON, riuso KV)
- **Decisione:** il provider passa lo storico come messaggi nativi (`systemInstruction`, `initialMessages`) invece di un prompt pre-formattato; `PromptBuilder` è rimosso. Tool calling nativo con `automaticToolCalling = false` (il server restituisce le chiamate, non le esegue). `max_tokens` → `maxOutputToken`, JSON → `ResponseFormat` con fallback al solo prompt. Riuso della `Conversation` tra richieste con lo stesso prefisso (M5). La modalità benchmark nativa (`ExperimentalFlags.enableBenchmark`) NON è attivata: cambia impostazioni interne dell'esecutore; TTFT e token/s si misurano lato server e nel test in-app.
- **Perché:** l'SDK (verificato sui sorgenti del tag `v0.16.1`) offre già tutto ciò che mancava; il prompt pre-formattato veniva probabilmente ri-templatizzato da `Conversation`, e i `tools` venivano scartati.
- **Alternativa scartata:** parser custom delle chiamate a funzione sull'output testuale (fragile, dipendente dal modello).

---

## 2026-09-26 — Ollama: formato errori e streaming di default
- **Decisione:** gli endpoint `/api/*` rispondono agli errori con il formato Ollama `{"error": "..."}` e trattano `stream` assente come `true`, come Ollama.
- **Perché:** i client Ollama (Open WebUI, librerie `ollama`) si aspettano quel formato e quel default; la versione precedente rispondeva non in streaming se `stream` mancava.
- **Alternativa scartata:** formato errori OpenAI anche su `/api/*` (previsto nella prima stesura del contratto).

---

## 2026-12-05 — v2.1: Fix GPU cache/CTX, UI Android snella + Web UI con PIN, ONNX Embeddings e Anonimizzatore PII
- **Decisione:**
  1. Prosecuzione dalla base `v2` (PR #9) sul branch `feature/v2-webui-edge-services`, aggiornando `litertlm-android` a `0.18.1` (stessa versione di Google AI Edge Gallery; `0.20.1` richiede D8 più recente per bytecode Java 25), Kotlin a `2.3.21`, Ktor a `3.4.3` e aggiungendo `onnxruntime-android:1.32.0`.
  2. Gestione GPU/RAM esplicita: `maxNumTokens` sempre passato a `EngineConfig` (default `2048`, selezionabile `1K/2K/4K/8K`) + slot cache compilata **1-modello** persistente in `cacheDir/litertlm_cache` (svuotata solo al cambio modello o su comando esplicito) + rimozione definitiva del fallback di copia multi-GB in `UriHelper` e rimozione di Deep Sweep / `System.gc()` / `KILL_BACKGROUND_PROCESSES`.
  3. UI Android (`MainActivity.kt`) snellita a 2 tab essenziali (`CONTROL` | `LOGS`) stile appliance, conservando al 100% `crash_log.txt` e `loading.marker`; tutta la gestione avanzata, chat streaming, test e log vivono nella Web UI HTML/JS/CSS embedded (`GET /ui`), protetta su LAN da PIN admin (default `1357`, modificabile).
  4. Micro-servizi "aiutanti" su CPU separati dalla coda LLM: `/v1/embeddings` OpenAI-compatibile con modelli ONNX selezionabili da `/sdcard/Download/llm-server/models/onnx/`, e `/v1/anonymize` + `/v1/deanonymize` con motore ibrido (regole deterministiche italiane CF/P.IVA/IBAN/email/telefono/carta/IP + modello NER ONNX opzionale).
- **Perché:** l'assenza di `maxNumTokens` e la cancellazione continua della cache shader OpenCL causavano picchi di RAM e crash GPU rispetto a Google AI Edge Gallery; mantenere la UI Android essenziale e spostare il cockpit nella Web UI evita di gonfiare `MainActivity.kt` (>3.500 righe); ONNX Runtime su CPU abilita micro-modelli specializzati e intercambiabili senza competere con la GPU dell'LLM.
- **Alternativa scartata:** chiusura del progetto o replicazione dell'app Gallery su Android; uso dell'LLM 2B per embedding/anonimizzazione al posto di regole + ONNX dedicati.

## 2026-12-06 — v2.2.0 (Giro 1): APK slim `arm64-v8a`, Web UI disaccoppiata (`webui.zip`), Model Hub fidato e target Galaxy S20 FE
- **Decisione:**
  1. **Riduzione peso APK:** aggiunti `abiFilters += listOf("arm64-v8a")` e `packaging.jniLibs.useLegacyPackaging = true` in `app/build.gradle.kts` (`versionCode = 4`, `versionName = "2.2.0"`). I modelli 2B–4B + ONNX richiedono device ARM64; escludere `armeabi-v7a`, `x86`, `x86_64` abbatte l'APK da ~220 MB a ~50–65 MB.
  2. **Web UI disaccoppiata e aggiornamenti protetti:** `assets/webui/index.html` resta un bootstrap minimo (~4 KB) che sblocca il PIN LAN e scarica `webui.zip` + `manifest.json` (`filesDir/webui/` con estrazione atomica, protezione Zip Slip, limite 20 MB e verifica SHA-256). Il workflow `.github/workflows/webui-release.yml` pubblica `webui-latest` **solo** su `push` a `main` o `workflow_dispatch` (nessuna PR esterna può pubblicare versioni Web UI); durante il collaudo della PR #10 il bundle viene pubblicato anche su `dev-latest` tramite `android-ci.yml`.
  3. **Multi-pagina Web UI & Diagnostica:** `webui/` introduce Dashboard + pagine dedicate (`LLM Engine`, `Chat`, `PII Anonymizer`, `Embeddings`, `Model Hub`, `Diagnostics`, `Logs`, `Settings & Guides`), ripristinando il Prefill Benchmark (M1) e il Tool Calling Self-Test 4/4 (M4) e includendo guide/snippet `curl`.
  4. **Model Hub & Ollama Embeddings:** `EdgeDownloader` permette download HTTPS verificati (allowlist domini fidati come `huggingface.co`, `hf.co`, `github.com`, `objects.githubusercontent.com`; `hf_token` inviato solo a host Hugging Face) verso la directory esterna dei modelli; `/api/embed` e `/api/embeddings` vengono collegati a `OnnxEmbeddingEngine`.
  5. **Supporto prima classe Galaxy S20 FE (6 GB RAM):** ripristinato `HardwareProfile` in `ModelManager.kt` (`is6GbClass`, `isExynosOrMaliHint`) con avvisi RAM/GPU dedicati; rinviate a **Giro 2** le nuove capability Voice TTS / OCR / Reranker.
- **Perché:** separare l'evoluzione della UI HTML/JS dall'APK nativo consente aggiornamenti istantanei senza ricompilare Android, mantiene il repo sicuro verso contributori esterni su PR e riduce drasticamente la dimensione del binario installabile.
- **Alternativa scartata:** mantenere tutta la Web UI dentro l'APK come fat-APK multi-ABI (>200 MB) o caricare JS da CDN esterne senza verifica SHA-256.

## 2026-12-06 — v2.3.0 (RUN 1 Feature Freeze): Fix deadlock Tool Calling, ONNX Reranker, Voice TTS e ML Kit OCR
- **Decisione:**
  1. **Fix blocco coda & timeout Tool Calling (M4):** introdotto `withTimeout(GENERATION_TIMEOUT_MS = 90_000L)` in `ApiServer.runGeneration(...)` con gestione `TimeoutCancellationException` (HTTP 504 + chiusura chunk SSE/NDJSON), in modo da innescare `awaitClose { conversation.cancelProcess() }` e rilasciare sempre `RequestQueue.workerMutex`. Aggiunto `ToolSchemaFormatter` in `LiteRtLmInferenceProvider` per omettere `"required": []` vuoto negli schemi tool e logging dedicato sui callback.
  2. **ONNX Cross-Encoder Reranker (`POST /v1/rerank`):** esteso `WordPieceTokenizer` con `tokenizePair(...)` (BERT `[CLS]/[SEP]` e RoBERTa `<s>/</s></s>`), creato `OnnxRerankerEngine` su CPU ONNX Runtime già incluso (`0` byte nativi extra) e aggiunti modelli `ms-marco-MiniLM-L-6-v2` e `bge-reranker-base` in `webui/catalog.json`.
  3. **Voice TTS (`POST /v1/audio/speech`, `GET /v1/audio/voices`):** implementato `AndroidTtsEngine` usando `android.speech.tts.TextToSpeech` nativo con sintesi WAV su file temporaneo (`0` RAM permanente e italiano offline pronto).
  4. **OCR on-device (`POST /v1/ocr`):** integrato `com.google.mlkit:text-recognition:16.0.1` (`OcrEngine`) con supporto sia a byte binari `image/*` che a `image_base64` JSON e downsampling di sicurezza a 2560px per dispositivi da 6 GB RAM.
  5. **Web UI 2.3.0 & Smoke Test CLI:** aggiunte pagine dedicate Reranker, Voice TTS, OCR, esito M4 progressivo step-by-step con pulsante Stop, lettore `/admin/crash-log`, banner di completamento download con CTA diretta, e script [`scripts/test_api_suite.py`](scripts/test_api_suite.py) senza dipendenze esterne.
- **Perché:** prevenire deadlock sulla coda LLM in caso di hang nativi LiteRT-LM sui tool e completare tutte le capability "aiutanti" richieste prima del pass di UI Design & pubblicazione `v1.0.0` (RUN 2).
- **Alternativa scartata:** scaricare un modello TTS/OCR neurale separato da centinaia di MB quando Android `TextToSpeech` e ML Kit bundled offrono latenza bassa e compatibilità immediata su Galaxy S20 FE.

## 2026-12-06 — v2.4.0 (RUN 2 UI Design Overhaul & Pre-v1.0): Restyling moderno, QA browser Desktop/Mobile e README pubblico
- **Decisione:**
  1. **Web UI 2.4.0 (`webui/`):** ridisegno basato su `modern-web-guidance` (`dark-mode`, `typography`, `responsive-design`, `form-factor-adaptation`, `persistent-toast-notifications`): font base `1rem` (`16px`), target touch `44px` su schermi `coarse`, temi Dark/Light ad alto contrasto, sidebar raggruppata (*Core / AI Services / System*), drawer mobile a scomparsa `< 860px` con topbar a due righe pulite, bottoni `Copy curl`, badge `Installed ✓` in Model Hub, anteprima immagine OCR e toast persistenti `Download Completed ✓` con CTA `Load Now →`.
  2. **Verifica in browser reale su mock server locale:** eseguiti test interattivi completi su Desktop (`1280×800`) e Mobile (`390×844`), correggendo un difetto reale di wrapping/sovrapposizione delle pillole su viewport `390px` emerso dagli screenshot e bilanciando la griglia KPI a 4 colonne su Desktop (`0` errori console, zero overflow orizzontale).
  3. **`README.md` & versione `2.4.0`:** aggiornato `README.md` per visibilità pubblica GitHub (`app/build.gradle.kts` `versionCode = 6`, `versionName = "2.4.0"`), mantenendo `DEFAULT_BASE_URL` su `dev-latest` finché PR #10 resta aperta (verrà commutato su `webui-latest` al momento del merge su `main` / tag `v1.0.0`).
- **Perché:** garantire che al primo collaudo sul telefono l'utente trovi un'interfaccia già leggibile, reattiva su smartphone e verificata visivamente prima di congelare la distribuzione `v1.0.0`.
- **Alternativa scartata:** puntare `DEFAULT_BASE_URL` a `webui-latest` prima del merge su `main`, cosa che romperebbe il bootstrap sul telefono durante il collaudo della PR #10 perché `webui-release.yml` gira solo su `main`.

---

## 2026-12-07 — v2.4.1: Shell Web UI fissa, auto-load LLM opzionale (default OFF) e firma APK stabile
- **Decisione:**
  1. **Layout Web UI `2.4.1`:** bloccati topbar e sidebar sinistra rispetto allo scroll di `<main>` (`100dvh` shell su desktop e header fisso con pillole scorrevoli su mobile) e rimosse le card di navigazione ridondanti da Overview.
  2. **Auto-load LLM disaccoppiato dall'avvio daemon:** `LlmServerService` non carica automaticamente il modello salvato all'avvio del server HTTP salvo esplicita abilitazione (`auto_load_model_on_start`, default `false`), configurabile da `CONTROL` e da `POST /admin/settings/auto-load` nella Web UI.
  3. **Firma debug stabile + `versionCode` monotono:** introdotto `app/dev-debug.keystore` versionato (con override opzionale via secret CI `SIGNING_KEYSTORE_BASE64`) e `-PversionCode=$((100 + GITHUB_RUN_NUMBER))` in `android-ci.yml`.
- **Perché:** evitare consumi RAM e blocchi di 30–40s non richiesti al solo avvio del server (quando servono solo helper CPU o Web UI) ed eliminare la firma debug effimera dei runner GitHub Actions che impediva l'aggiornamento in-place dell'APK su Android.
- **Alternativa scartata:** lasciare l'auto-load sempre attivo su startup o generare un keystore solo via GitHub Secrets non presenti (avrebbe continuato a rompere gli aggiornamenti sui build standard).
