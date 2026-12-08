# Pampa Notes — Stato Migrazione Fluid Engine 4.0 (R35)

**Branch:** `t3/fluid-engine-r35-migration`
**Engine submodule:** `5616b73c29e1872aaee6a30436ce9ab4d1bf52db` (`4.0.0-dev` R35, `origin/t3/liquid-glass-engine`)
**Ultimo aggiornamento:** 2026-12-08

---

## Stato Avanzamento Fasi

| Fase | Titolo | Stato | Review indipendente | Note |
|---|---|---|---|---|
| **Pre** | Audit completo + Submodule R35 + `PIANO.md` | ✅ Completato | — | Piano e perimetro `D-01`–`D-08` approvati da Alessio |
| **Fase 0** | Fondamenta R35, Build Verde, Fix Critici & Robolectric | ✅ Completato | ✅ Codex (`gpt-6.2-sol` xhigh) | `:app:assembleDebug` + 1583 `:core` (1 skipped) + 89 `:app` verdi |
| **Fase 1** | Design System 4.0 & Salto Estetico R35 | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`gpt-6.2-sol` xhigh) | 1A/1B/1C completi: toolbar/selezione, `FluidIcons`, `FluidSelect`, `FluidGlassTabs`, `FluidGlassButtonGroup`, `FluidCheckbox`, `FluidDropletActionButton` + Sweep, MORPH F8.140, `FluidShareSheet`/`FluidOpenWith`, `FluidNotificationHost`. `:app:assembleDebug` + 1583 `:core` + 100 `:app` verdi |
| **Fase 2** | `engine-transcript`, `engine-playback`, `engine-revisions`, `engine-feedback`/`-diagnostics` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`gpt-6.2-sol` xhigh) | `FluidPlaybackService` + `PlaybackCoordinator` + `SleepTimerSheet`, `FluidTranscript` tap parola misurata + follower + TalkBack unificato, `FluidVersionChoiceSheet` transazionale + `NoteConflictLinks` write-ahead, diagnostica locale + `FluidFeedbackHost` + licenze. `:app:assembleDebug` + 1583 `:core` + 132 `:app` verdi |
| **Fase 3** | `engine-viewer`/`-pdf`/`-office`/`-data`, `engine-ink` (`F8.155`), `engine-scan` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`gpt-6.2-sol` xhigh) | Rimozione `pdfbox-android` + `FluidPdfTextBackend` isolato, `FluidPdfIsolation.isIsolatedProcess()` prima di `super.onCreate()`, `SourceViewerScreen` (PDF/Office/Data + handoff/lease PDFium), `InkAnnotationOverlay` (schizzi + annotazioni + sidecar `.ink`/`.base` atomici + bozze serializzate), `DocumentScanOverlay` (PDF/Immagini + batch atomico transazionale + creazione nuova nota). `:app:assembleDebug` + 1583 `:core` + 140 `:app` verdi |
| **Fase 4** | `engine-account`/`-ui` (+ JWT `worker/` & rimozione `googleid`), `engine-ai-bridge`/`-ui` (`AllScopes`), `engine-search` (FTS4 IT), `engine-share-in` (`F8.154`/`F8.156`) | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`gpt-6.2-sol` xhigh) | Account Pampa EdDSA/Ed25519 JWT (`aud="notes"`, `ACCOUNT_KEYS` RPC + JWKS fallback, `owner_aliases`, `deleted_owners`, `NotesAdmin` RPC) + rimozione definitiva `googleid`/`credentials-play-services-auth` (GPL-3.0 ok), `PampaAccountRow`/`PampaPeople`/tema condiviso; `NotesToolHostProvider` + «Chiedi ad Aria» (`AllScopes`, F9.11, no `ScopeFile` `D-07`); `engine-search` FTS4 IT + «Cerca in Pampa» (`embedder = null` `D-04`, auto-refresh `indexVersion`); `ShareInActivity`/`ShareInSaver` (`F8.154`/`F8.156`, `copiesToReview`, `PROCESS_TEXT`, Direct Share shortcuts, handoff wizard). `:app:assembleDebug` + 1583 `:core` (1 skipped) + 147 `:app` + 11/11 Worker Node tests verdi |
| **Fase 5** | `engine-audio` (registratore nativo + FGS microfono), `engine-qr`, `engine-security` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`gpt-6.2-sol` xhigh) | `engine-qr` (`FluidZxingQr` + `ProvideFluidQr` + licenze IT/EN); `engine-security` (`FluidAppLockHost`, `FluidAppLockSettingsGroup`, `RecordingsLockState` + `PersonalNoteLockGuard` con `FluidGlassModalHost` locale e `FluidBackHandler`, `FluidSecureWindowHold`, isolamento ponte Aria / «Cerca in Pampa» / ricerca locale / Share-In & Direct Share / wizard import & bundle / coda lavori & recupero cloud / backup / riproduzione Media3 con purga sincrona a freddo su `allowed_school_session_id`); `engine-audio` (`VoiceRecorderController` + `VoiceRecorderService` FGS microfono con handshake confermato, `VoiceRecorderOverlay` + pillola, sidecar `.fluidwave`/`.target.json`, recupero bozze WAV/M4A crash-safe anti-duplicazione). `:app:assembleDebug` + 1582/1583 `:core` (1 skipped) + 173/173 `:app` (25/25 `Fase5AudioQrSecurityTest`) verdi |
| **Fase 6** | Collaudo Tab S9 (`R52X50DKRBW`) + Video README + Chiusura | 🔄 In corso | — | Release APK + allineamento 16 KB + `engine-doctor` + verifica Tab S9 via agente PC locale (GPT-6.2 Sol `xhigh`) previa prenotazione |

---

## Decisioni Confermate da Alessio

| ID | Tema | Decisione |
|---|---|---|
| `D-01` | Account Pampa Auth in `worker/` + rimozione `googleid` (GPL-3.0) | ✅ Sì (Fase 4B inclusa) |
| `D-02` | `engine-richtext` vs Editor Markdown | ✅ Tenere Markdown (`engine-richtext` escluso) |
| `D-03` | `engine-viewer-ocr` (+16,1 MB arm64) | ✅ Escluso (APK ~18–19 MB) |
| `D-04` | Ricerca semantica | ✅ Solo `engine-search` FTS4 italiano (niente semantica) |
| `D-05` | Moduli opzionali leggeri | ✅ Inclusi `engine-qr` e `engine-security` (esclusi `widget`, `editor`) |
| `D-06` | `engine-audio` (registratore vocale nativo in-app) | ✅ Incluso (Fase 5, con `RECORD_AUDIO` + FGS microfono) |
| `D-07` | `ScopeFile` per Aria/PampAI | ✅ No per ora (`AllScopes` attuale) |
| `D-08` | Ordine fasi 0 → 6 | ✅ Confermato |

---

## Registro Coordinamento Esterno & Verifiche
- **Fluid engine v4** (`t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5`): segnalati e confermati in R36 come `PN-01` (`PN-01a`, `PN-01b`, `PN-01c`) 3 bug su `engine-playback` (già mitigati lato app); ricevuto contratto JWT esatto di `Pampa-account` (`EdDSA`/`Ed25519`, `at+jwt`, `AccountKeys` RPC + `/.well-known/jwks.json`, `owner_aliases`, `NotesAdmin`); prenotazione Tab S9 prevista in Fase 6.
- **Build Gradle eseguite**: Fase 0 (`pn-f0-green-6` PASS, 1583 `:core` + 89 `:app`); Fase 1 (`pn-f1-green-11` PASS, 1583 `:core` + 100 `:app`); Fase 2 (`pn-f2-fix-12` PASS in 1m 28s: `:app:assembleDebug` + `:core:testDebugUnitTest` 1583 test [1 skipped] + `:app:testDebugUnitTest` 132 test); Fase 3 (`pn-f3-fix-8` PASS: `:app:assembleDebug` + `:core:testDebugUnitTest` 1583 test [1 skipped] + `:app:testDebugUnitTest` 140 test, `aapt2` camera features `not-required`, 0 fallimenti); Fase 4 (`pn-f4-r10` PASS: `:app:assembleDebug` + `:core:testDebugUnitTest` 1582/1583 [0 fail, 0 error, 1 skipped] + `:app:testDebugUnitTest` 147/147 + Worker Node `pampa-auth.test.mjs` 11/11 + Companion `py_compile` OK); Fase 5 (`pn-f5-26` PASS: `:app:assembleDebug` + `:core:testDebugUnitTest` 1582/1583 [0 fail, 0 error, 1 skipped] + `:app:testDebugUnitTest` 173/173 [25/25 `Fase5AudioQrSecurityTest`], `aapt2` manifest `RECORD_AUDIO` + `FOREGROUND_SERVICE_MICROPHONE` + `camera`/`microphone` `not-required` + `VoiceRecorderService` `exported=false`).
- **Verifiche `SECRET_HITS`**: `SECRET_HITS=0` e `UNTRACKED_SECRET_HITS=0` su Fasi 0, 1, 2, 3, 4 e 5.
