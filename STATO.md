# Pampa Notes — Stato Migrazione Fluid Engine 4.0 (R35 → R36)

**Branch:** `t3/fluid-engine-r35-migration`
**Engine submodule:** `9ef28de445ab9ddf9c867226cbbfad3e2a9e6981` (`4.0.0-dev` R36, `origin/t3/liquid-glass-engine`; migrazione fatta su R35 `5616b73c`)
**Ultimo aggiornamento:** 2026-12-09
**Stato finale:** ✅ **Completato, verificato su Tab S9 (`R52X50DKRBW`) e pronto per review/merge**

---

## Stato Avanzamento Fasi e Wave 4.0

| Fase / Wave | Titolo | Commit | Stato | Review indipendente | Note |
|---|---|---|---|---|---|
| **Pre** | Audit completo + Submodule R35 + `PIANO.md` | — | ✅ Completato | — | Piano e perimetro `D-01`–`D-08` approvati da Alessio |
| **Fase 0** | Fondamenta R35, Build Verde, Fix Critici & Robolectric | `ad6f102` | ✅ Completato | ✅ Codex (`xhigh`) | `:app:assembleDebug` + 1583 `:core` (1 skipped) + 89 `:app` verdi |
| **Fase 1** | Design System 4.0 & Salto Estetico R35 | `89259fa` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`xhigh`) | Toolbar/selezione, `FluidIcons`, `FluidSelect`, `FluidGlassTabs`, `FluidGlassButtonGroup`, `FluidCheckbox`, `FluidDropletActionButton` + Sweep, MORPH F8.140, `FluidShareSheet`/`FluidOpenWith`, `FluidNotificationHost`. 1583 `:core` + 100 `:app` |
| **Fase 2** | `engine-transcript`, `engine-playback`, `engine-revisions`, `engine-feedback`/`-diagnostics` | `5d3f67c` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`xhigh`) | `FluidPlaybackService` + `PlaybackCoordinator` + `SleepTimerSheet`, `FluidTranscript`, `FluidVersionChoiceSheet` + `NoteConflictLinks`, diagnostica locale + `FluidFeedbackHost`. 1583 `:core` + 132 `:app` |
| **Fase 3** | `engine-viewer`/`-pdf`/`-office`/`-data`, `engine-ink` (`F8.155`), `engine-scan` | `c8529e6` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`xhigh`) | Rimozione `pdfbox-android` + `FluidPdfTextBackend` isolato (`:fluid_pdf`), `SourceViewerScreen`, `InkAnnotationOverlay`, `DocumentScanOverlay`. 1583 `:core` + 140 `:app` |
| **Fase 4** | `engine-account`/`-ui` (+ JWT `worker/` & rimozione `googleid`), `engine-ai-bridge`/`-ui`, `engine-search`, `engine-share-in` | `e4017ff` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`xhigh`) | Account Pampa EdDSA JWT + rimozione `googleid`, `NotesToolHostProvider` + «Chiedi ad Aria» (`AllScopes`, F9.11), `engine-search` FTS4 IT + «Cerca in Pampa», `ShareInActivity`/`ShareInSaver`. 1583 `:core` + 147 `:app` + 11/11 Worker Node |
| **Fase 5** | `engine-audio`, `engine-qr`, `engine-security` | `a882026` | ✅ Completato | ✅ Claude Opus 5.5 + Codex (`xhigh`) | `FluidZxingQr`, `FluidAppLockHost` + `RecordingsLockState` + `PersonalNoteLockGuard` + `FluidSecureWindowHold`, `VoiceRecorderController`/`VoiceRecorderService` FGS microfono. 1583 `:core` + 173 `:app` |
| **Fase 6** | Filtro ABI release `arm64-v8a` + Polish visivo Tab S9 | `2cc61fc` | ✅ Completato | ✅ Primo giro Tab S9 | Rail 200%, ambient seam, plurali, allineamento 16 KB |
| **Wave A** | Fix critici `B1`–`B6`, dieta del testo 4.0 e menu a strati | `ebab0f0` | ✅ Completato | ✅ Codex (`xhigh` APPROVE) | Share-In `ImportFileKinds`/Direct Share/`splitFromDir` crash-safe (`B1`); `wipeAccountSession()` atomico/idempotente + `sessionMutex` (`B2`); sweep `.fluidwave` (`B3`); server custom + 401 refresh + `SyncErrorKind` + 1-tap Home (`B4`); `?at=`/`?q=`/`exact=1` + stamp v2 + `Flags.Refinement` + `subjectAccentOverride` (`B5`); menu a strati 4.0 + bozza `+` senza note vuote. 1610 `:core` + 218 `:app` |
| **Wave B** | Salto visivo 4.0 R35 | `1ca4243` | ✅ Completato | ✅ Gemini 4 Neon (`xhigh` APPROVE) | Home calma (`FluidHeroBand` + foglio Statistiche + Riprendi con `.fluidwave` locale + Registra), Note/Session visuali (`FluidAudioWaveform`, `FluidFileTile`, `FluidPreviewGrid`), `MoreScreen` piatto a 2 livelli, `StorageScreen` `FluidDonutChart` + Libera X, `CloudCostSheets` `FluidGauge`, `JobsScreen`, `ImportScreen` `FluidDateCapsule`, `EditorScreen` `FluidKeyboardBar`, `OnboardingScreen` 3 pagine `FluidWelcomeContent`. 1610 `:core` + 253 `:app` |
| **Wave C** | Ecosistema Pampa al 100% | `0367f71` | ✅ Completato | ✅ Gemini 4 Neon (`xhigh` APPROVE) | Aria contestuale (`AiAssistPage.lines` + `AriaSelectableRegion` senza toccare clipboard + `FolderScreen`/`SourceViewerScreen`), `NotesBridgeTools` (`leggi_nota` paginato + `leggi_trascrizione` con `[mm:ss]`/`?at=`/capitoli IT/EN), 4 `<activity-alias>` `ICON_SET` + `<monochrome>`, `PampaPeople` (`PampaDeviceHandoff`, `FluidPeopleRow`, «Continua su un altro dispositivo»). 1610 `:core` + 268 `:app` |
| **QA Finale & Polish** | Collaudo reale Tab S9 (`run-final`) + mitigazione `PN-05` + polish visivo/copy | `c281990` | ✅ Completato | ✅ Claude Opus 5.5 (`xhigh` visual/crash audit) + Gemini 4 Neon (`xhigh` APPROVE) | Mitigazione `PN-05` in `PampaGraph.navigateTopLevelRoute`, `StorageScreen` (`Nessuna, per ora`, percorsi `Altro → Computer di casa`, 3 tinte `FluidIdentityColors` 9/5/7 immuni ai preset), `MoreScreen` icona Archiviazione, `ImportCoordinator` filename fallback su `file://` EACCES. **1610/1611 `:core` (1 skipped) + 271/271 `:app` + Release + `lintVitalRelease` + 16 KB 8/8 PASS** |
| **Engine R36** | Submodule `5616b73c` → `9ef28de4` (nessuna voce BREAKING) | _questo commit_ | ✅ Completato | — (solo bump + commenti) | Chiusi upstream PN-01a/b/c, PN-02a/b/c; PN-03 non usato (`D-07`). Commenti `ScopeFile` e mitigazione PN-01 allineati. **1610/1611 `:core` (1 skipped) + 271/271 `:app` + Release R8 + `lintVitalRelease` + 16 KB 8/8 PASS** |

---

## Decisioni Confermate da Alessio

| ID | Tema | Decisione |
|---|---|---|
| `D-01` | Account Pampa Auth in `worker/` + rimozione `googleid` (GPL-3.0) | ✅ Sì (Fase 4B inclusa) |
| `D-02` | `engine-richtext` vs Editor Markdown | ✅ Tenere Markdown (`engine-richtext` escluso) |
| `D-03` | `engine-viewer-ocr` (+16,1 MB arm64) | ✅ Escluso (APK finale `26.03 MiB`) |
| `D-04` | Ricerca semantica | ✅ Solo `engine-search` FTS4 italiano (niente semantica) |
| `D-05` | Moduli opzionali leggeri | ✅ Inclusi `engine-qr` e `engine-security` (esclusi `widget`, `editor`) |
| `D-06` | `engine-audio` (registratore vocale nativo in-app) | ✅ Incluso (Fase 5, con `RECORD_AUDIO` + FGS microfono) |
| `D-07` | `ScopeFile` per Aria/PampAI | ✅ No: Pampa Notes non manda file a PampAI e non ha chiavi lì (solo `AllScopes`), anche con R36 che lo permetterebbe (PN-03) |
| `D-08` | Ordine fasi 0 → 6 | ✅ Confermato |

---

## Verifiche Finali & Collaudo Tab S9 (`R52X50DKRBW`)

- **Verifica su engine R36 (`9ef28de4`, 2026-12-09):**
  - `:core:testDebugUnitTest` **1610/1611** (1 skipped), `:app:testDebugUnitTest` **271/271**, `:app:assembleDebug` PASS (`pampa-notes-r36-debug-tests`)
  - `:app:assembleRelease` + R8 + `:app:lintVitalRelease`: **PASS** (`pampa-notes-r36-release`, 10 min 53 s)
  - Release APK: **`27,311,319` byte (`26.05 MiB`)**, SHA-256 `ff090a6244dc27d0c3c91f8c13bb1ea59bda6f3220b4922ed63aa68197cc1f85`
  - Allineamento 16 KB: **8/8 librerie `arm64-v8a` `.so` `LOAD=16384 zip:allineato`**
  - Nota: una prima corsa (8/12 sera) si e' fermata dentro `minifyReleaseWithR8` senza errori ed e' stata abbandonata da gradle-slots; rilanciata il 9/12 e passata al primo colpo.
  - Il collaudo Tab S9 qui sotto e' stato fatto su R35 (`c281990`); R36 cambia solo engine (fix PN-01/PN-02 a vista), nessun nuovo giro sul tablet.


- **Build & Test Finali (`pampa-notes-qa-polish-final-2`, commit `c281990`, exit 0):**
  - `:core:testDebugUnitTest`: **1610/1611 passati** (`0` falliti, `0` errori, `1` skipped opt-in relay interop)
  - `:app:testDebugUnitTest`: **271/271 passati** (`0` falliti, `0` errori)
  - Worker Node (`pampa-auth.test.mjs`): **11/11 passati**
  - `:app:assembleRelease` + R8 + `:app:lintVitalRelease`: **PASS (0 errori)**
  - Release APK (`app/build/outputs/apk/release/app-release.apk`): **`27,294,935` byte (`26.03 MiB`)**, SHA-256 `eb145febffa76d9e862b9c57e2ad653874d0015c117590456605e8391a00a206`
  - Allineamento 16 KB (`engine/tools/allineamento-16kb.py`): **8/8 librerie `arm64-v8a` `.so` `LOAD=16384 zip:allineato`**
  - Parità XML IT/EN: `strings.xml` **1645/1645**, `recordings_v2.xml` **17/17**
  - `engine/` submodule pulito (`5616b73c29e1872aaee6a30436ce9ab4d1bf52db`), `SECRET_HITS=0`, `manifest.json` e `main` intatti.
- **Collaudo Reale Tab S9 (`R52X50DKRBW`, `D:\pampa-notes-qa\run-final\`, finestra 17:15–17:25 CET):**
  - Verificati tutti i flussi 4.0 su hardware reale: 4 alias `ICON_SET`, Onboarding `FluidWelcomeContent`, Home calma, Materie vivide, Editor bozza `+` + `FluidKeyboardBar`, menu a strati 4.0, Altro piatto a 2 livelli, Archiviazione `FluidDonutChart`, `:fluid_pdf` con 2 processi isolati, Landscape `PampaSidebar`, Dark mode, Font 2.0, Navigazione a 3 tasti.
  - **Nota trasparente RTL:** su One UI `settings put global force_rtl_layout_all_locales` senza `setprop` non ha attivato il mirroring di sistema (`11_rtl_real.png` inconcludente lato OS).
  - **Nota trasparente Video Demo:** il file debug `demo_pampa_notes_4_0.mp4` (7,3 MB VFR) presenta brevi flash JIT cold-start da build debug e notifiche nella status bar; non è stato incorporato nel `README.md` (da rigenerare su build release in Demo Mode).
  - **Post-check Tab S9 indipendente (`Fluid engine v4`):** **100% PASS** (`CLAIMS=NONE`, baseline ripristinata, `.debug` disinstallata, release `1.4.2` intatta).

## Registro Coordinamento Esterno (`Fluid engine v4`)

- Thread: `t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5`
- **`PN-01` (`PN-01a/b/c`):** 3 bug `engine-playback`, **chiusi in R36**; la mitigazione in `PlaybackCoordinator` resta come azzeramento idempotente.
- **`PN-02a/b/c`:** inset di `FluidInkEditor`, alone quadrato dei tasti di vetro spenti su API 31+, «Registrazio / ni» in `FluidTabRail` al 200%: **chiusi in R36**.
- **`PN-03`:** `AiAssistPolicy.DEFAULT` con `ScopeFile` per Pampa Notes, **in R36**; lato app non usato (`D-07`).
- **`PN-04` (R37):** `FluidBackHandler` interno a `FluidWelcomeContent`. **Pubblicata in R37** (`c88891c6`, 10/12).
- **`PN-05` (P0, in testa a R37):** `SaveableStateHolderImpl` (`Key <UUID> was used multiple times`) su `FluidNavHost.kt:214` / `FluidPageHost.kt:479` / `FluidPageHostState.kt:590,605-609` durante `saveState` + `restoreState` immediato; mitigato lato app in `PampaGraph.navigateTopLevelRoute` (`c281990`) con test di regressione Robolectric.
- **`PN-06` (R37):** nota DX su `engine-ai-bridge` per distinguere in debug «firma diversa da PampAI installata» da «PampAI non installata». **Pubblicata in R37** (`c88891c6`, 10/12).
- **R37 (10/12, `t3/liquid-glass-engine` `c88891c6`, sopra R36.1 `e0466b46`):** Notes **non la adotta** e resta su R36 fino all'engine finale (regola di Alessio dell'8/12). Da guardare all'adozione:
  - `E-114`: cambia il costruttore binario di `FluidLabels`. Notes usa `FluidLabels()` e `FluidLabels.english()` (`MainApp.kt`, `ShareInActivity.kt`, tre test): basta ricompilare.
  - `E-115` (`FluidViewerInfoAction`) e `FW-13` (`syncRemoteWipe`): Notes non li usa.
  - `FluidPageHost`: dopo una ricreazione la pila va data intera alla prima composizione, e una pagina tolta e rimessa con la stessa chiave non ritrova lo stato vecchio. Da riprovare con `syncPanes` (rotazione e cambio di regime, `MainApp.kt`), che sposta la nota fra i due host.
