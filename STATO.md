# Pampa Notes — Stato Migrazione Fluid Engine 4.0 (R35)

**Branch:** `t3/fluid-engine-r35-migration`
**Engine submodule:** `5616b73c29e1872aaee6a30436ce9ab4d1bf52db` (`4.0.0-dev` R35, `origin/t3/liquid-glass-engine`)
**Ultimo aggiornamento:** 2026-12-07

---

## Stato Avanzamento Fasi

| Fase | Titolo | Stato | Review indipendente | Note |
|---|---|---|---|---|
| **Pre** | Audit completo + Submodule R35 + `PIANO.md` | ✅ Completato | — | Piano e perimetro `D-01`–`D-08` approvati da Alessio |
| **Fase 0** | Fondamenta R35, Build Verde, Fix Critici & Robolectric | ✅ Completato | ✅ Codex (`gpt-6.2-sol` xhigh) | `:app:assembleDebug` + 1583 `:core` (1 skipped) + 89 `:app` verdi |
| **Fase 1** | Design System 4.0 & Salto Estetico R35 | ⏳ In coda | — | 1A Icone/Toolbar/Selezione · 1B Controlli R35 & R5 · 1C Modali MORPH/Sweep/Share |
| **Fase 2** | `engine-transcript`, `engine-playback`, `engine-revisions`, `engine-feedback`/`-diagnostics` | ⏳ In coda | — | Fix tap parola-per-parola, MediaSessionService, conflitti `SyncMerge` |
| **Fase 3** | `engine-viewer`/`-pdf`/`-office`/`-data`, `engine-ink` (`F8.155`), `engine-scan` | ⏳ In coda | — | Rimozione `pdfbox-android`; guard `FluidPdfIsolation.isIsolatedProcess()` |
| **Fase 4** | `engine-account`/`-ui` (+ JWT `worker/` & rimozione `googleid`), `engine-ai-bridge`/`-ui` (`AllScopes`), `engine-search` (FTS4 IT), `engine-share-in` (`F8.154`/`F8.156`) | ⏳ In coda | — | Risolve nodo GPL-3.0/LibrePods |
| **Fase 5** | `engine-audio` (registratore nativo + FGS microfono), `engine-qr`, `engine-security` | ⏳ In coda | — | Perimetro confermato da Alessio (`D-05`, `D-06`) |
| **Fase 6** | Collaudo Tab S9 (`R52X50DKRBW`) + Video README + Chiusura | ⏳ In coda | — | Via agente PC locale (GPT-6.2 Sol `xhigh`) previa prenotazione Tab S9 |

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
- **Fluid engine v4** (`t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5`): nessuna modifica engine richiesta finora (prenotazione Tab S9 in Fase 6).
- **Build Gradle eseguite**: 8 run via `gradle-slots` (`pn-f0-red`, `pn-f0-red-2`, `pn-f0-green`, `pn-f0-green-2`, `pn-f0-green-3`, `pn-f0-green-4`, `pn-f0-green-5`, `pn-f0-green-6` PASS in 1m 36s: `:app:assembleDebug` + `:core:testDebugUnitTest` 1583 test [1 skipped] + `:app:testDebugUnitTest` 89 test, 0 fallimenti).
- **Verifiche `SECRET_HITS`**: `SECRET_HITS=0` su diff Fase 0.
