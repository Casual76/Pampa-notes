# Pampa Notes — Piano di Migrazione a Fluid Engine 4.0 (R35) e Rinnovamento Ecosistema

**Target Engine:** Fluid Engine `4.0.0-dev` **R35** — commit `5616b73c29e1872aaee6a30436ce9ab4d1bf52db` (`origin/t3/liquid-glass-engine`)
**Stato attuale app:** Pampa Notes `1.4.2` (`versionCode 25`, APK ~13,5 MB), attualmente agganciata a Engine `3.0.5` (`a055257f`).
**Branch di lavoro:** `t3/fluid-engine-r35-migration`
**Ultimo aggiornamento:** 2026-12-07

> **Stato corrente:** Piano **approvato da Alessio** (2026-12-07). **Fase 0 in corso.**

### Decisioni confermate da Alessio (`D-01` – `D-08`)
- **`D-01` (Account Pampa & GPL-3.0):** **Sì** — Fase 4 include migrazione auth in `worker/src/auth.ts` (JWT `aud="notes"` + migrazione `google:<sub>`) e rimozione definitiva di `googleid` / `credentials-play-services-auth`.
- **`D-02` (Editor note):** **Markdown confermato** (`FluidTextField` + `FluidTextEdit` + `FluidMarkdown`). `engine-richtext` escluso.
- **`D-03` (`engine-viewer-ocr`):** **Escluso** per mantenere l'APK leggero (~18–19 MB).
- **`D-04` (Ricerca):** **Solo `engine-search` testuale FTS4 italiano** (+ «Cerca in Pampa»); nessuna ricerca semantica né `engine-search-semantic`.
- **`D-05` (Moduli opzionali leggeri):** **Inclusi `engine-qr` e `engine-security`**; esclusi `engine-widget` e `engine-editor`.
- **`D-06` (`engine-audio`):** **Incluso** — registratore vocale nativo in-app (con `RECORD_AUDIO` + FGS microfono) in Fase 5.
- **`D-07` (`ScopeFile` Aria):** **No per ora** — «Chiedi ad Aria» su testo, note e trascrizioni (`AllScopes` attuale, nessuna modifica richiesta all'engine).
- **`D-08` (Ordine fasi):** **Confermato** — Fase 0 → 1 → 2 → 3 → 4 → 5 → 6.

---

## 1. Sintesi dell'Audit

### 1.1 Base di codice attuale
- **`:app`**: 130 file Kotlin (26.936 righe), 20+ schermate `FluidScreen`, 14+ `FluidGlassModalPortal`, ~20 `FluidAlert`, 20 test unitari JVM (0 test Compose/Robolectric), 3 `androidTest` (solo 2 file Compose).
- **`:core`**: 202 file Kotlin (35.117 righe), Room v15 (18 entità, 14 AutoMigration, trigger SQLite FTS4 + `sync_outbox`), import `.pn` / `.sdocx` / `.docx` / `.pdf` (via `pdfbox-android`) / audio, trascrizione Groq/Mistral/OpenRouter/WhisperX, forced alignment, relay R2 10 min, archivio companion PC, export bundle Markdown/PDF/`.pn`. Suite ampia di test JVM + 28 `androidTest` Room.
- **`worker/`** (Cloudflare Worker + D1 + R2) e **`companion/`** (server Python WhisperX + alignment + archivio file).
- **Qualità base UI**: ottima disciplina sul design system 3.0 (0 `RoundedCornerShape`, 0 `fontSize=` hardcoded, 0 `tween`/`spring` raw, 0 `Scaffold`, 0 `.shadow()`, bilingue IT/EN, licenza GPL-3.0 già in `LICENSE` + `fluidLicensesSection()`).

### 1.2 Blocker immediati su R35 e bug attivi trovati dall'audit

| # | Severità | Area | File / Riga | Descrizione e rimedio |
|---|---|---|---|---|
| **B-01** | **Blocker build** | Gradle | `settings.gradle:25-33`, `engine.properties:2-5` | In 4.0 `engine-ai` dipende da `:engine-vault`, oggi assente in `settings.gradle`. Aggiornare `settings.gradle` e `engine.properties` (`4.0.0-dev` + `engine.commit=5616b73c`). |
| **B-02** | **Crash runtime** | UI | `app/.../ui/common/CloudRecoveryReader.kt:34-45` | `SheetBody(scrollable = true)` dentro `FluidGlassModalPresentation.FullScreen` (già scrollabile) → `IllegalStateException` (vincoli infiniti). Fix: `SheetBody(scrollable = false)`. |
| **B-03** | **Bug runtime** | Vault / Crypto | `core/.../settings/PampaSettingsStore.kt:237,405,501,512`, `core/.../transcription/CloudCredentials.kt:24,37` | `KeystoreCipher` in 4.0 delega a `engine-vault` e propaga `VaultException.Unavailable` / `NeedsAuthentication` su `decrypt`/`encrypt`. Wrappare con `runCatching` (o migrare a `FluidVault`) su `Dispatchers.IO`. |
| **B-04** | **Bug accessibilità** | Movimento | `app/.../ui/MainApp.kt:398` | `FluidMotionPolicyProvider {}` interno sovrascrive `LocalFluidMotionPolicy` di `FluidTheme`, annullando `EngineSettings.reducedMotion`. Rimuovere il wrapper ridondante. |
| **B-05** | **Regola 4.0** | Edge-to-edge | `app/.../MainActivity.kt:35` | `enableEdgeToEdge()` reimposta `isNavigationBarContrastEnforced = true` su API 29+, creando la banda scura sotto fogli/modali con nav bar a 3 tasti. Aggiungere `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false`. |
| **B-06** | **Bug tema** | Palette materie | `app/.../ui/common/FolderStyle.kt:120` | `folderVividColors()` usa `isSystemInDarkTheme()` invece di `GlassDefaults.isDarkSurface()`: sbaglia tavolozza quando l'app forza tema scuro su sistema chiaro (o viceversa). |
| **B-07** | **Bug animazioni** | Modali & Alert | 14+ `FluidGlassModalPortal` e ~20 `FluidAlert` | Passano `visible = true` dentro `if (show)` / `?.let`: l'uscita viene troncata, rompendo il ritorno `MORPH` (F8.140) su `RefineSheet`, `SessionRenameSheet`, `VoiceRenameSheet` e l'uscita `FluidAlert` (F8.136). Migrare a `visible = ...` / `FluidAlert(item = ...)`. |
| **B-08** | **Regola R5 (grave)** | `FluidSegmentedControl` | `SettingsScreen.kt:271,555,662,789,1107`, `OnboardingScreen.kt:434`, `RefineSheet.kt:95`, `ImportScreen.kt:780` | 7 lingue in un segmentato (`:662`), 4 provider lunghi (`"Computer di casa"` 16 car.), 3 preset lunghi (`"Personalizzata"` 14 car.), 2 voci >20 car. in `ImportScreen.kt:780`. Migrare a `FluidSelect`, `FluidGlassTabs` o `FluidChoiceRow`. |
| **B-09** | **Regola pressione / UI** | Gesti & Timer | `FolderEditorSheet.kt:148-154`, `PlayerBar.kt:152-153,199,246,253,274`, `SessionScreen.kt:540` | `fluidPressable` dopo `clip`/`background`, manca `YieldsToScroll` in scroll orizzontale, shrink su tasti piccoli invece di `Expand`/`ExpandRound`, timer non tabulare (`FluidTextStyles.numeric`), manca `fluidNotificationAvoidance()`. |
| **B-10** | **Localizzazione EN** | `EngineStrings` | `EngineStrings.kt:24,46,110`, `MarkdownText.kt:33`, `MainApp.kt:126` | Mancano i nuovi campi 4.0 (`glassPreference*`, `fromShared`, `costlyNetwork`, `FluidSearchLabels` F6B.6) → leak di stringhe italiane in locale inglese. |
| **B-11** | **Debito UI 4.0** | Icone / Deprecati / Toast / Back | 86× `Icons.Rounded.*`, 23+ `FluidHeroMotif`, 10× `Toast.makeText`, 7× `BackHandler`, `RefinementService.kt:185` (`llama-3.1-8b-instant` dismesso), `CoreModule.kt:94-111` (binding inutilizzati), `AndroidManifest.xml:11` (`RECORD_AUDIO remove` ora obsoleto) | Migrare a `FluidIcons` (peso 500 + `Filled`), rimuovere `FluidHeroMotif`, sostituire `Toast` con `FluidNotificationHost`, `BackHandler` con `FluidBackHandler`, pulire codice morto. |
| **B-12** | **Nota legale GPL-3.0** | Dipendenze Google | `app/build.gradle:159-160`, `engine/LICENSES/Permesso-librerie-Google.md:95-97` | Pampa Notes combina oggi `engine-ui` (LibrePods GPL-3.0) con librerie Google proprietarie (`googleid`, `credentials-play-services-auth`). Migrare l'auth ad **Account Pampa (`engine-account`)** elimina entrambe le dipendenze proprietarie. |

---

## 2. Valutazione Moduli Ecosistema Fluid Engine 4.0

### 2.1 Verifica contratti già esistenti nell'Engine
- **Account Pampa (`engine/engine-account-host/.../AppPolicy.kt:93`)**: `dev.pampa.pampanotes` è **già censita** con audience `"notes"` e ambiti `notes.sync`, `notes.share`, `notes.relay`, `notes.computer` (nessun `sync.data` né `sync.backup` — conferma di `revisions.md:11` che il sync custom su Worker resta).
- **PampAI / Aria (`engine/engine-ai-bridge/.../AiAssistPolicy.kt:146`)**: `dev.pampa.pampanotes` è **già censita** con `AllScopes` (`answer`, `rewrite`, `summarize`, `tools`, `page`), ma **senza `ScopeFile`** (verificato in `F8p122AssistTest.kt:114`). Per inviare file PDF/immagini ad Aria dal visore occorre coordinare l'aggiunta di `+ ScopeFile` col thread `Fluid engine v4` (e PampAI).

### 2.2 Matrice di adozione proposta

| Fascia | Modulo | Impatto APK (arm64) | Permessi | Ruolo in Pampa Notes |
|---|---|---|---|---|
| **Obbligatorio** | `engine-vault` | ~0 | Nessuno | Richiesto da `engine-ai`; hardening segreti (`PampaSettingsStore`, `CloudCredentials`). |
| **Core UX (Consigliati)** | `engine-transcript` | ~0 | Nessuno | Sostituisce il salto frase di `SessionScreen.kt:1343` con salto parola-per-parola (`FluidTranscriptSeek`), auto-follow intelligente e «Torna alla voce». |
| **Core UX (Consigliati)** | `engine-revisions` | ~0 | Nessuno | Foglio `FluidVersionChoiceSheet` per risolvere i conflitti `"… (conflitto)"` di `SyncMerge` senza toccare il protocollo Worker. |
| **Core UX (Consigliati)** | `engine-playback` | +`media3-session:1.11.1` | `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Sostituisce `SessionPlayer` con `MediaSessionService`: notifica, lockscreen, ±15s, Bluetooth/cuffie, sleep timer, coda ricordata (+ adapter multi-parte). |
| **Core UX (Consigliati)** | `engine-viewer` + `engine-viewer-pdf` (+ `-office`, `-data`) | +7,2 MB PDFium (+0,9 MB Office/Data) **−4–5 MB rimuovendo `pdfbox-android` → netto ~+3–4 MB** | Nessuno | Visore in-app di PDF (PDFium isolato, selezione testo, ricerca, indice, password), immagini/pagine `.sdocx`, DOCX, Markdown/dati. Richiede guard `FluidPdfIsolation.isIsolatedProcess()` in `PampaNotesApp.onCreate()`. |
| **Core UX (Consigliati)** | `engine-ink` (`F8.155`) | +1,3 MB (`libink.so`) | Nessuno | Annotazione diretta del PDF già aperto nel visore (`rememberFluidInkPdfSheet(FluidPageSource)`), markup su foto/slide e fogli a mano libera salvabili (`.ink` + PNG). |
| **Core UX (Consigliati)** | `engine-scan` (+ `-scan-core`) | +935 KB DEX, 0 `.so` | `CAMERA` (`camera.any required=false`) | Scanner documenti stile Note iOS (lavagne, quaderni, dispense → PDF/immagini nella nota). Richiede allineamento `kotlinx-coroutines-test` a `1.9.0`. |
| **Core UX (Consigliati)** | `engine-feedback` + `engine-diagnostics` | Leggero (`metrics-performance`) | Nessuno | «Segnala un problema» in Informazioni (screenshot annotato, ZIP WhatsApp, issue su `Casual76/Pampa-notes`) + sezione diagnostica app (stato coda/sync/relay sanitizzato), 100% locale (`endpoint = null`). |
| **Ecosistema (Consigliati)** | `engine-account` + `engine-account-ui` | `bcprov` tree-shaken da R8 (F8.55) | Nessuno (IPC Store) | **Step A (solo client):** tema condiviso Pampa Store (F10.8 + `updateFromApp` F8.78), `PampaAccountRow`, icone adattive, `PampaPeople`. **Step B (client + `worker/`):** auth sync via JWT Account Pampa (`aud="notes"`), rimozione `googleid`/`credentials-play-services-auth` (chiude nodo GPL-3.0). |
| **Ecosistema (Consigliati)** | `engine-ai-bridge` + `engine-ai-ui` | Leggero | Nessuno | **Host:** `NotesToolHostProvider` espone note/ricerca/trascrizioni ad Aria. **Client:** «Chiedi ad Aria» (`FluidAskAria`) in `NoteScreen`, `SessionScreen` e visore (con `ScopeFile` da richiedere a `Fluid engine v4`). |
| **Ecosistema (Consigliati)** | `engine-search` | 0 `.so` | Nessuno | Indice FTS4 con italiano (stemming, accenti, apostrofi), typo tolerance, BM25F, filtri pre-limit, «Cerca in Pampa» (`FluidSearchBridge`) + `remoteEmbedder` da PampAI/Gallery (senza appesantire l'APK). |
| **Ecosistema (Consigliati)** | `engine-share-in` (`F8.154`/`F8.156`) | ~0 | Nessuno | Share Extension traslucida sopra l'app sorgente, sicurezza `ComponentCaller`/SEC-33, copie atomiche crash-safe + recovery `copiesToReview`, `PROCESS_TEXT`, Direct Share shortcuts verso materie recenti, handoff al wizard completo per `.pn`/`.sdocx`/audio. |
| **Opzionali da confermare** | `engine-editor` | ~0 | Nessuno | Ritaglio/raddrizza/regola foto di lavagne e slide nel visore, con handoff verso `engine-ink`. |
| **Opzionali da confermare** | `engine-widget` | `androidx.glance:1.1.1` | Nessuno | Widget Glance Liquid Glass («Riprendi ascolto», «Ultime note / Da fare», «Scansiona / Importa») + `FluidWidgetShowcase` in Impostazioni. |
| **Opzionali da confermare** | `engine-qr` | `zxing:core` | Nessuno | «Mostra come QR» nel foglio di condivisione (`/s/:token` e inviti ospiti). |
| **Opzionali da confermare** | `engine-viewer-ocr` | **+16,1 MB arm64** (solo 64-bit) | Nessuno | «Leggi testo» (Tesseract) su PDF stampati scansionati e foto; **non** affidabile su calligrafia `.sdocx`. |
| **Opzionali da confermare** | `engine-security` | ~0 | `USE_BIOMETRIC` | Blocco app o protezione biometrica per la sezione «Registrazioni» personali. |
| **Opzionali da confermare** | `engine-audio` | ~0 | `RECORD_AUDIO` + `FGS_MICROPHONE` | Solo se si vuole aggiungere la **registrazione audio nativa in-app** (oggi Pampa Notes raccoglie registrazioni esterne). |
| **Sconsigliati / Conflitto** | `engine-richtext` | ~0 | Nessuno | HTML ristretto privo di titoli `#`, codice e tabelle → incompatibile con `NoteEntity.body` Markdown (perdita strutturale). Consigliato tenere Markdown (`FluidTextField` + `FluidTextEdit` + `FluidMarkdown`), salvo esplicita scelta diversa (`D-02`). |
| **Sconsigliati / Conflitto** | `engine-search-semantic` (embedded) | **+22,2 MB + 157 MiB modello** | Nessuno | Eccessivo per l'APK; usare invece `FluidSearchBridge.remoteEmbedder` via PampAI/Gallery. |
| **Sconsigliati / Conflitto** | `engine-sync` | — | — | Incompatibile con architettura Room triggers + Worker D1/R2 + `segment_chunks` + relay + companion; confermato escluso da `AppPolicy.kt` e `revisions.md`. |

---

## 3. Piano Dettagliato a Fasi

Ogni fase segue il ciclo rigoroso: **TDD (test rossi → implementazione → test verdi)** → **verifica gradle-slots (`assembleDebug`, `testDebugUnitTest`, verifica w360dp / 200% / RTL / IT+EN / chiaro+scuro)** → **review indipendente cross-modello** → **commit atomico (con `SECRET_HITS=0`)**.

### Fase 0 — Fondamenta R35, Build Verde, Fix Critici & Infrastruttura Test
**Obiettivo:** compilare e far passare tutti i test esistenti su Engine 4.0 R35 (`5616b73c`), chiudere tutti i bug critici trovati nell'audit e predisporre Robolectric per test UI veloci.
- Normalizzare `gradlew` LF e aggiungere `gradlew text eol=lf` in `.gitattributes`.
- Aggiungere `:engine-vault` in `settings.gradle`, aggiornare `engine.properties` (`engine.version=4.0.0-dev`, `engine.commit=5616b73c`, moduli aggiornati).
- Aggiungere Robolectric `4.17` in `app/build.gradle` (`testImplementation`) per test Compose JVM (regola R5, accessibilità 200%, RTL, IT/EN, contrasto, modali).
- Fix bug critici audit:
  - `B-02` (`CloudRecoveryReader.kt` doppio scroll + test contratto `hasScrollAction().assertCountEquals(1)`).
  - `B-03` (`PampaSettingsStore.kt` & `CloudCredentials.kt` gestione `VaultException.Unavailable` + `Dispatchers.IO`).
  - `B-04` (`MainApp.kt:398` rimozione `FluidMotionPolicyProvider` duplicato + test `reducedMotion`).
  - `B-05` (`MainActivity.kt:35` `window.isNavigationBarContrastEnforced = false`).
  - `B-06` (`FolderStyle.kt:120` `GlassDefaults.isDarkSurface()` + test tema forzato).
  - `B-10` (`EngineStrings.kt` e `MarkdownText.kt` allineati a 4.0 IT/EN + test assenza stringhe IT in locale EN).
  - Pulizia `AndroidManifest.xml:11` (`RECORD_AUDIO remove`), `RefinementService.kt:185` (rimozione `llama-3.1-8b-instant`), `CoreModule.kt:94-111` (binding inutilizzati).
- **Gate di uscita:** `:app:assembleDebug`, `:core:testDebugUnitTest`, `:app:testDebugUnitTest` tutti verdi; review indipendente cross-modello.

### Fase 1 — Rinnovamento Design System 4.0 & Salto Estetico R35 (UI)
**Obiettivo:** portare tutte le 20+ schermate e i 14+ fogli/modali sul design system Liquid Glass 4.0 completo e sul Salto Estetico R35, risolvendo tutte le violazioni di regole 4.0 e R5.
- **Pacchetto 1A — Icone, Navigazione, Toolbar & Selezione:**
  - Migrazione completa delle 86 occorrenze Material Icons → `FluidIcons` peso 500 (`FluidIcons.Filled` su tab bar/player/stati attivi); unificazione icone Esporta/Importa.
  - Rimozione `FluidHeroMotif` deprecati (23+ siti) e `BackHandler` raw → `FluidBackHandler` (7 siti).
  - Migrazione delle schermate a `FluidScreen(toolbar = { ... })` dichiarativa (eliminando `OverflowMenu` custom) e selezione multipla su `FluidSelectionToolbar` + `FluidSelectionState` (`FolderScreen`, `RecordingsScreen`, `NoteScreen`).
  - Allineamento navigazione top-level (`navigateToPeer` / `pages.fractionToward` / `FluidTabPages` se applicabile) e `FluidScreen(metrics)` + `fluidGridItems` su `FoldersScreen`.
  - Sostituzione dei 10 `Toast.makeText` con `LocalFluidNotificationHostState`.
- **Pacchetto 1B — Controlli Salto Estetico R35 & Fix Regola R5:**
  - `FluidSelectHost` alla radice + `FluidSelect` GOOEY per le 7 lingue Whisper, 4 provider trascrizione (`SettingsScreen`, `OnboardingScreen`), separazione voci e preset raffinamento (`RefineSheet`) — 0 violazioni R5 a 360dp / 130% e 200%.
  - `FluidGlassTabs` su `NoteScreen` (Nota/Sessioni/Fonti), `SessionScreen` (Origine/Raffinata) e selettori adattivi; `FluidChoiceRow` in `ImportScreen.kt:780` (al posto del segmentato >20 car.) + `FluidListDivider()` mancanti.
  - `FluidCheckbox` su `ImportScreen`, `ExportChoices`, `TranscribeOptionsSheet`, `CloudCostSheets`.
  - `FluidTextField` vetro + goccia `×` + `FluidInputErrorPill` (`errorStyle = Pill`, `shakeOnError = true`) su chiavi API, URL companion/sync, nomi cartella/sessione/voce/ospite.
  - `FluidExpandableSearch` su `SearchScreen` (con chip filtro Note/Sessioni/Fonti), `FolderScreen`, `RecordingsScreen`, `TranscriptSearchBar`.
  - `FluidGlassButtonGroup` 0-lag su `PlayerBar` (+ fix `fluidPressable`, timer `FluidTextStyles.numeric`, `fluidNotificationAvoidance()`) e `EditorScreen`; fix `FolderEditorSheet` (`fluidPressable` prima di `clip`, `YieldsToScroll`).
  - `FluidDropletActionButton` su azioni asincrone chiave (verifica chiavi/connessione, sync ora, esporta/importa, backup/ripristina, avvia trascrizione/raffinamento).
  - `FluidGlassBadge` per contatori/stati su Home, Lavori, Note, Registrazioni.
- **Pacchetto 1C — Modali MORPH, Conferme Concentriche, Sweep & Condivisione:**
  - Refactor dei 14+ `FluidGlassModalPortal` e ~20 `FluidAlert` per non troncare l'animazione d'uscita (`visible = ...` / `FluidAlert(item = ...)` / `FluidConfirmationDialog(source = ...)`).
  - Popover `MORPH` (F8.140) funzionante in apertura/chiusura su `RefineSheet`, `SessionRenameSheet`, `VoiceRenameSheet`.
  - `FluidSweepHost` + `FluidFullScreenConfirmation` sui momenti chiave di successo (completamento Onboarding, Backup/Ripristino, Import `.pn`, Export, collegamento Sync).
  - `FluidShareSheet` (+ `engine-qr` se confermato) su `ShareSheet` ed `ExportSheet`; `FluidOpenWith` in sostituzione di `OpenFile.kt`.
- **Gate di uscita:** suite Robolectric su tutte le schermate chiave (w360dp, 200%, RTL, IT/EN, chiaro/scuro, `reducedMotion`); review indipendente cross-modello.

### Fase 2 — Esperienza Audio, Trascrizioni & Conflitti (`engine-transcript`, `engine-playback`, `engine-revisions`, `engine-feedback`/`-diagnostics`)
- **`engine-transcript`**: adozione di `FluidTranscriptSeek` e `FluidTranscriptView` (o adattamento che preserva `VoiceTimeLabel`, `searchHighlights` e `silenceBeforeMs`) → fix definitivo del tap parola-per-parola in `SessionScreen`.
- **`engine-playback`**: sostituzione di `SessionPlayer.kt` con `FluidPlaybackService` + `SessionPlaybackAdapter` per sessioni multi-`AudioPartEntity`, portando notifica Media3, lockscreen ±15s, Bluetooth, sleep timer, velocità e skip-silence (+ conservazione `SilenceSkipper` su trascrizione).
- **`engine-revisions`**: risoluzione interattiva `FluidVersionChoiceSheet` per le note `"… (conflitto)"` generate da `SyncMerge`.
- **`engine-feedback` + `engine-diagnostics`**: «Segnala un problema» in Informazioni con `FluidFeedbackGitHub("Casual76", "Pampa-notes")` e sezione diagnostica sanitizzata (code STT, outbox sync, relay), 100% locale.
- **Gate di uscita:** test unitari + UI Robolectric su seek parola/frase/paragrafo, adapter multi-parte, risoluzione conflitti e report diagnostico; review indipendente cross-modello.

### Fase 3 — Documenti, Disegno & Acquisizione (`engine-viewer`/`-pdf`/`-office`/`-data`, `engine-ink` F8.155, `engine-scan`, opz. `engine-editor` / `engine-viewer-ocr`)
- **Guardia processo isolato**: `if (FluidPdfIsolation.isIsolatedProcess()) return` in testa a `PampaNotesApp.onCreate()`.
- **`engine-viewer` + `engine-viewer-pdf` (+ `-office`, `-data`)**: apertura in-app Liquid Glass di PDF (testo selezionabile, ricerca, indice, password), pagine `.sdocx`, immagini, DOCX, Markdown/dati. Rimozione di `pdfbox-android` da `:core` (estrazione testo PDF via `FluidPdfDocument.readText`), recuperando ~4–5 MB di APK.
- **`engine-ink` (`F8.155`)**:
  - «Annota PDF» direttamente dal visore PDF condividendo la sessione PDFium (`rememberFluidInkPdfSheet(FluidPageSource)`), preservando il PDF originale + salvando tratti `.ink` / copia annotata come `SourceEntity`.
  - Annotazione immagini/slide e fogli di appunti a mano libera (`FluidInkCodec` + anteprima PNG).
- **`engine-scan`**: acquisizione multi-pagina di quaderni/lavagne/dispense direttamente in una nota o nuova nota (PDF o immagini), con allineamento `kotlinx-coroutines-test` a `1.9.0`.
- **Opzionali (se approvati):** `engine-editor` (ritaglio/raddrizza lavagne nel visore con handoff a `engine-ink`) e `engine-viewer-ocr` («Leggi testo» su PDF scansionati).
- **Aggiornamento licenze**: aggiungere `FluidPdfLicenses`, `FluidOfficeLicenses`, `FluidInkLicenses`, `FluidScanLicenses`, `FluidPlaybackLicenses` (+ varianti `English`) a `fluidLicensesSection()`.
- **Gate di uscita:** test estrazione PDF senza PDFBox, test codec `.ink` + salvataggio `SourceEntity`, test scanner con `FluidStillScanCamera`; review indipendente cross-modello.

### Fase 4 — Ecosistema Pampa (`engine-account`/`-ui`, `engine-ai-bridge`/`-ui`, `engine-search`, `engine-share-in` F8.154/F8.156)
- **`engine-account` + `engine-account-ui`**:
  - **Step 4A (client):** `EngineSettingsStore.updateFromApp` + `appearanceOrigin` / `followShared()` in `SettingsScreen`, `PampaAccountRow`, cold-start `lastKnown()`, icone adattive `ICON_SET`, condivisione `PampaPeople`.
  - **Step 4B (client + `worker/` se approvato in `D-01`):** token `PampaAccount.token(context, "notes", setOf("notes.sync", ...))` + supporto JWT Account Pampa in `worker/src/auth.ts` con migrazione identità `google:<sub>` → Account Pampa senza perdita dati; rimozione `googleid` e `credentials-play-services-auth` (risoluzione nodo GPL-3.0).
- **`engine-ai-bridge` + `engine-ai-ui` (Aria / PampAI)**:
  - Coordinamento con thread `Fluid engine v4` per aggiungere `ScopeFile` a `dev.pampa.pampanotes` in `AiAssistPolicy.kt:146`.
  - `NotesToolHostProvider` (`AiToolHostProvider`, senza `android:permission`, con `<cache-path name="ai-bridge"/>` in `file_paths.xml`) che espone ricerca note, lettura note/trascrizioni e azioni confermate ad Aria.
  - «Chiedi ad Aria» (`FluidAskAria`) in `NoteScreen`, `SessionScreen` e visore file, rispettando rigorosamente la regola F9.11 (Aria = assistente, PampAI = app).
- **`engine-search`**: indice complementare FTS4 italiano + typo tolerance + BM25F + `FluidSearchBridge.searchTool` («Cerca in Pampa») + `remoteEmbedder` (ricerca semantica delegata a PampAI/Gallery senza gonfiare l'APK). Mantiene `SearchRepository.momentOf()` per salto preciso ai timestamp audio.
- **`engine-share-in` (`F8.154`/`F8.156`)**: Activity Share Extension traslucida con `FluidShareInSheet`, sicurezza `ComponentCaller`/SEC-33, `copiesIn = File(filesDir, "arrivals")`, recovery `copiesToReview`, `PROCESS_TEXT`, Direct Share shortcuts verso materie recenti, handoff al wizard completo per `.pn`/`.sdocx`/audio.
- **Gate di uscita:** test protocollo bridge, test `EngineSettingsStore` shared appearance, test `FluidShareIn` (intent concessi/rifiutati + recovery), test `FluidSearchIndex` + `momentOf`; review indipendente cross-modello.

### Fase 5 — Nuove Capacità Approvate (`engine-audio`, `engine-qr`, `engine-security`)
- **`engine-audio`**: registratore vocale nativo in-app con onda dal vivo, pausa/ripresa in un file unico (AAC/M4A), taglio silenzi opzionale, servizio in primo piano `FOREGROUND_SERVICE_MICROPHONE` e salvataggio diretto come sessione/parte audio in una nota o in «Registrazioni» (dichiara `RECORD_AUDIO` + `FOREGROUND_SERVICE_MICROPHONE`).
- **`engine-qr`**: «Mostra come QR» nel foglio di condivisione (`ShareSheet` `/s/:token`) e negli inviti ospiti (`GuestsScreen`).
- **`engine-security`**: blocco app / protezione biometrica della sezione «Registrazioni» (`FluidAppLockHost` / `FluidVaultContent` + `rememberFluidLockSafeLauncher` attorno ai launcher SAF/condivisione).
- **Aggiornamento licenze**: aggiungere crediti ZXing (`engine-qr`) e crediti audio/security se applicabili.
- **Gate di uscita:** test unitari/Robolectric su flussi registrazione/stato FGS, generazione QR, lock/unlock e launcher protetti; review indipendente cross-modello.

### Fase 6 — Verifica Finale su Dispositivo Reale (Tab S9), Video README & Chiusura
- Build release (o verificabile con firma corretta), check `allineamento-16kb.py` su tutte le `.so`, check `engine-doctor`, check `SECRET_HITS=0`.
- Prenotazione finestra Tab S9 (`R52X50DKRBW`) dal thread `Fluid engine v4`.
- Delega al PC locale (`environmentId: "0c1f503b-15df-4bc4-b7b1-2a6da10718fe"`, GPT-6.2 Sol `xhigh`) per:
  - Test reali su Tab S9 (chiaro/scuro, 200%, RTL, nav bar a 3 tasti, 120Hz `framestats`, popover `MORPH`, `FluidGlassTabs`, `FluidSelect`, `FluidInkEditor` con S Pen, PDF isolato, Share-in, Aria/PampAI).
  - Registrazione video demo per il `README.md` + ispezione video tramite `google/gemini-4-neon` su OpenRouter.
- Aggiornamento `README.md`, `CLAUDE.md`, `STATO.md`, `manifest.json` (solo se richiesto rilascio).

---

## 4. Decisioni richieste ad Alessio prima di partire

1. **`D-01` — Account Pampa & rimozione `googleid` (GPL-3.0):** vuoi includere **anche Fase 4B** (supporto JWT Account Pampa in `worker/src/auth.ts` + migrazione da Google Sign-In diretto + rimozione definitiva di `googleid` e `credentials-play-services-auth` per risolvere il nodo GPL-3.0/LibrePods), oppure fermarci a **Fase 4A** (solo tema condiviso + `PampaAccountRow` + `PampaPeople`) mantenendo temporaneamente l'auth Google attuale?
2. **`D-02` — `engine-richtext` vs Markdown:** confermi di **tenere l'editor Markdown** (`FluidTextField` + `FluidTextEdit` + `FluidMarkdown`) per non perdere titoli `#`, blocchi codice e tabelle di `NoteEntity.body`, oppure vuoi introdurre una modalità opzionale `engine-richtext` per note semplici?
3. **`D-03` — `engine-viewer-ocr` (+16,1 MB arm64):** l'APK oggi pesa 13,5 MB; con `engine-viewer-pdf` + `engine-ink` + `engine-scan` + `-office` (togliendo `pdfbox-android`) salirà a ~18–19 MB. Aggiungere anche `engine-viewer-ocr` porterebbe l'APK a **~35 MB** (solo 64-bit, ottimo per PDF stampati scansionati ma scarso sulla calligrafia `.sdocx`). Lo includiamo o lo lasciamo fuori?
4. **`D-04` — Ricerca semantica (`engine-search-semantic`):** confermi di **non** includere i +22 MB di LiteRT-LM / 157 MiB di modello nell'APK, e adottare invece **`engine-search` + `FluidSearchBridge.remoteEmbedder`** (delegato a PampAI / MyCloud Gallery 2)?
5. **`D-05` — Moduli opzionali leggeri (`engine-widget`, `engine-editor`, `engine-qr`, `engine-security`):** quali di questi 4 vuoi inclusi in questa migrazione? *(Raccomandazione: `engine-widget`, `engine-editor` e `engine-qr` subito — leggerissimi e ad altissimo impatto; `engine-security` opzionale se vuoi la protezione biometrica su «Registrazioni»).*
6. **`D-06` — `engine-audio` (registrazione nativa in-app):** Pampa Notes oggi importa registrazioni fatte altrove; vuoi **aggiungere anche un registratore vocale nativo in-app** con `engine-audio` (richiede permesso `RECORD_AUDIO` + FGS microfono) o restare sull'importazione da registratori esterni?
7. **`D-07` — `ScopeFile` per Aria/PampAI:** posso aprire subito la richiesta sul thread `Fluid engine v4` per aggiungere `ScopeFile` a `dev.pampa.pampanotes` in `AiAssistPolicy` così «Chiedi ad Aria» potrà leggere anche PDF e immagini aperti nel visore?
8. **`D-08` — Priorità e ordine di marcia:** ti torna l'ordine **Fase 0 → Fase 1 (Salto Estetico R35) → Fase 2 (Audio/Transcript/Revisions/Feedback) → Fase 3 (Viewer/PDF/Ink F8.155/Scan) → Fase 4 (Account/Aria/Search/Share-in) → Fase 5 (Opzionali) → Fase 6 (Tab S9 + Video)**?
