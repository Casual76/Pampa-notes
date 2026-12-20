# Quaderno · il nucleo dell'app di note

> **Decisioni prese da Alessio il 12/12 sulle domande della sezione 4** ([D49–D54](DECISIONI.md)): pagine e PDF in verticale continuo, sfoglio a libro più avanti (D49); sul tablet la nota sempre a tutto schermo (D50); l'app vecchia si rivede completamente e Quaderno diventa la normalità di Pampa Notes, con una navigazione rifatta da zero e le registrazioni senza note in una sezione poco invasiva (D51, che sostituisce l'opzione consigliata in 4.3); cestino che si svuota dopo 30 giorni (D52); nessuna ricerca nella grafia (D53); blocco per singola nota con l'impronta (D54). Dove il testo sotto dice altro, valgono le decisioni.


**Audit di prodotto e di codice · 12/12/2026 · sola lettura**
Ramo `t3/notes-quaderno` a `d2eb5e1` (worktree `quaderno`). Letti `PIANO-QUADERNO.md`, `DECISIONI.md` (fino a D47), `ESPERIENZA.md`, `STATO.md`, `VERIFICA-LOCALE.md`, `PROVE.md`, il codice di Quaderno e la shell di Pampa Notes (`ui/`). Nessuna build, nessun dispositivo, nessuna modifica al repository.

**Abbreviazioni nei riferimenti**
- `A/` = `app/src/main/kotlin/dev/pampa/pampanotes/quaderno/`
- `C/` = `core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/`
- `S/` = `app/src/main/kotlin/dev/pampa/pampanotes/ui/` (la shell della release)

**Priorità.** P0 = serve per usarla ogni giorno come app di note principale. P1 = chi viene da Samsung Notes o OneNote se lo aspetta. P2 = utile ma non necessario.
**Sforzo.** S = 1–2 giorni di un agente. M = 3–6 giorni. L = 1–3 settimane, oppure un cambio di struttura.

**Avvertenze.** Quello che scrivo su Samsung Notes, OneNote e le altre app viene dalla conoscenza generale del prodotto e non è stato riverificato. Le voci segnate «da ricontrollare» meritano una prova prima di diventare requisiti. «Quaderno oggi» descrive il codice, non il comportamento su un Tab S9, salvo dove il riscontro di Alessio del 12/12 lo dice. Le voci D40–D45 sono **in corso** su altri worktree e qui non vengono ripianificate.

---

## 0. In breve

**Il giudizio.** Le fondamenta sono più solide di quanto la superficie lasci vedere. Il salvataggio è transazionale e recupera dopo un arresto, la cronologia è una sola per penna, testo e foto, l'indice spaziale regge 12.000 tratti, e il testo dal margine ha stili, elenchi e Trova e sostituisci. Quello che manca per un uso quotidiano «senza pensarci» sono soprattutto le **risposte immediate al dito** e le **strade corte** per muoversi. Il lazo sposta il contenuto solo al sollevamento, lo scorrimento non ha inerzia, le note a pagine si sfogliano con due frecce, le viste Recenti, Preferiti e Cestino stanno in fondo a un menu, e per passare a un'altra nota si torna sempre alla biblioteca.

**I divari P0, oltre a D40–D45:**
1. **Il lazo non segue il dito.** Il contenuto selezionato salta al sollevamento: si muove solo il rettangolo tratteggiato. Ridimensionare e ruotare si fa solo da una finestra con cursori, senza maniglie sul foglio. È lo stesso difetto di D41, ma sul lazo.
2. **Lo scorrimento non ha inerzia.** Non esiste un fling. Su una nota continua lunga non c'è una barra né un salto rapido, e la rotellina del mouse non scorre.
3. **Note a pagine e PDF si leggono una pagina alla volta.** Si passa con due frecce, senza scorrimento continuo né swipe. L'elenco delle pagine è di sole righe di testo, senza miniature, e il riordino sposta di un posto alla volta.
4. **Una cartella non si può eliminare.** E il cestino non si svuota mai.
5. **Mancano le misure sul Tab S9.** Apertura, scorrimento, latenza e ritardo di salvataggio hanno obiettivi in `PROVE.md` ma nessuna misura. Senza, «senza difetti» resta un'impressione.

**La roadmap, in ordine** (dopo D40–D45; N3–N5 possono procedere in parallelo a N1–N2 perché toccano file diversi):
1. **N1** · Scrittura e selezione dal vivo
2. **N2** · Pagine e PDF che scorrono
3. **N3** · Biblioteca in ordine
4. **N4** · Navigazione dell'app intera
5. **N5** · Ritrovare
6. **N6** · Testo, foto e condivisione
7. **N7** · Una settimana vera

---

## 1. Matrice delle capacità

### 1.1 Scrivere con la penna

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Tratto istantaneo | Samsung disegna a bassa latenza con previsione della punta | Il tratto in corso è ridisegnato a ogni `ACTION_MOVE` con `invalidate()` sulla stessa vista della pagina (`A/editor/NotebookSheet.kt:321`, `A/editor/SheetTouch.kt:198-228`). C'è solo `requestUnbufferedDispatch` (`SheetTouch.kt:146`) | **In corso (D40)** | P0 | — |
| Punte | Samsung ha circa sei punte (stilografica, calligrafica, penna, matita, pennello, evidenziatore). OneNote ha penna, matita ed evidenziatore | Stilografica, monolinea, matita, pennello, evidenziatore, nastro, più il laser (`C/model/NotebookDocument.kt:13`, `A/tools/NotebookTools.kt:10`); dettagli visivi vassoio punte (`PenTipStrip`) e cursori hover S Pen specifici per ogni punta (`SheetTouch`, Lotto 3 D46) | **Chiuso in Lotto 3 (D46)** | — | — |
| Pressione e inclinazione | Sì | Campionate e salvate (`SheetTouch.kt:269-272`). Alessio: «pressione corretta», inclinazione non provabile col Tab S9 | Nessuno | — | — |
| Colori e preferiti | Tavolozza, colori recenti, selettore completo, preferiti | Colore dalla barra (`A/tools/NotebookToolDock.kt`), sei preferiti, **8 colori recenti persistiti** condivisi tra capsula, ruota e selezione (`ToolPreferences`, Lotto 2 N6b) e **contagocce dal vivo sul foglio** con lente anulare e cattura pulita senza sovrimpressioni (`NotebookSheet.kt`, `SheetTouch.kt`, Lotto 4) | **Chiuso in Lotto 2 + Lotto 4** | — | — |
| Forme | Tenendo ferma la punta: linee, figure e frecce | Linea, poligono o rettangolo, ellisse e **frecce a tratto singolo** dopo 500 ms fermi (`C/ink/Straighten.kt`) + capsula **«Ripristina tratto»** (`NotebookEditor.kt`, Lotto 2 N6b) | **Chiuso in Lotto 2 (N6b)** | — | — |
| Gomma | A tratto o a zona, «solo evidenziatore», cancella mentre passa | A tratto o a zona, raggio, solo evidenziatore, solo nastro (`C/ink/InkEdits.kt`), segue il profilo a pressione di matita, pennello e stilografica. Cancella dal vivo anche fra pagine visibili. Una passata è un passo di storia ([AM01](PROVE.md#gomma-e-pressione-del-lotto-am), `PageEraser`) | **D41, [D67](PROVE.md#gomma-fra-le-pagine-del-lotto-ao)** | — | — |
| Lazo: selezionare | Libero o rettangolare, filtri | Libero o rettangolare con velatura morbida, contorno a doppio contrasto e tratteggio scorrevole adattato alla polarità della carta (`SheetTouch.kt`, Lotto 3 D41/D46). Filtri per tratti, evidenziazioni, immagini e nastri, più «tocca il contorno» | **Chiuso in Lotto 3 (D41/D46)** | — | — |
| Lazo: spostare | Il contenuto segue il dito, con maniglie | Il contenuto segue il dito a ogni fotogramma con la geometria in cache sotto una matrice, senza salti al sollevamento (`A/editor/SheetSelection.kt`, `Lifted` in `A/ink/NotebookInkRenderer.kt`) | **Chiuso in N1.** Sul Tab S9 resta da sentire il trascinamento a 120 Hz | — | — |
| Lazo: ridimensionare e ruotare | Maniglie sul foglio | Maniglie sul foglio (48 dp) con maniglie angolari circolari, maniglie a pillola sui lati e badge circolare di rotazione (`SheetSelection.kt`, Lotto 3 D46); TalkBack ha «Ingrandisci», «Riduci», «Ruota» | **Chiuso in N1 + Lotto 3 (D46).** Da sentire sul tablet: maniglie contro penna | — | — |
| Lazo: colore, duplica, elimina | Sì, più il cambio di stile | Colore, **spessore e stile punta** dei tratti in 1 passo Annulla (`SelectionDock.kt`, `C/ink/SelectionEdits.kt`, Lotto 2 N6b), duplica, elimina | **Chiuso in Lotto 2 (N6b)** | — | — |
| Lazo: copia, taglia, incolla | Anche fra note diverse | Appunti interni dell'app per tutto il processo, con spessori, colori, punte, nastri, posizioni e foto (`C/ink/InkClip.kt`, `A/InkClipboard.kt`); un'immagine PNG negli appunti di sistema per le altre app. Copia e Taglia nella capsula, Incolla dal menu Inserisci, con Ctrl+C/X/V e tenendo fermo il lazo, in un passo di storia (`NotebookSession.paste`) | **Chiuso in N1** | — | — |
| Lazo: converti in testo | Samsung e OneNote lo fanno | Escluso (D06) | Fuori perimetro per scelta | — | — |
| Annulla e ripristina | Una pila per nota | Una pila sola per penna, testo, foto e pagine, 64 passi + tetto in byte; Ctrl+Z/Y e **gesti rapidi 2 dita = Annulla / 3 dita = Ripeti** (`SheetTouch.kt`, Lotto 2 N6b) | **Chiuso in Lotto 2 (N6b)** | — | — |
| Palmo | Gestito dal sistema e dall’app | La penna mantiene la precedenza. Due dita annullano e tre ripetono anche subito dopo la penna. Gli appoggi larghi e i contatti ritirati da Android non azionano la cronologia (D72, [AS01](PROVE.md#palmo-e-gesti-del-lotto-as)). | Riprovare anche con la mano appoggiata in verticale e in orizzontale. | — | — |
| Zoom | Pizzico, minimo sotto il 100% | Dal 75% all'800% col margine grigio (D43) + **doppio tocco col dito 100% ↔ 175%** (`SheetTouch.kt`, Lotto 2 N6b). Lo spessore resta logico (D23) | **Chiuso (D43 + Lotto 2 N6b)** | — | — |
| Tasto laterale | Gomma temporanea, Air Command | Rilascio senza contatto apre la ruota S Pen animata (`WheelLayout.kt`, Lotto 3 D46), contatto fa la gomma (`C/input/StylusButton.kt`). Alessio: «corretto» | **Chiuso (+ Lotto 3 D46)** | — | — |
| Anteprima al passaggio | Samsung mostra la punta o la gomma sotto la penna sospesa | Cursore live hover S Pen differenziato per ogni punta, evidenziatore, nastro, lazo, laser e gomma (`SheetTouch.kt`, Lotto 2 N6b + Lotto 3 D46) | **Chiuso in Lotto 2 + Lotto 3** | — | — |
| Righello e linee dritte | OneNote ha il righello su Windows e iPad (da ricontrollare su Android). Samsung raddrizza tenendo ferma la punta | Raddrizzamento per pausa + **righello virtuale interattivo Liquid Glass** (`C/input/SheetRuler.kt`, `A/editor/SheetRulerOverlay.kt`, `SheetTouch.kt`, Lotto 4): 1 dito sposta, 2 dita/maniglie ruotano con aggancio magnetico, S Pen aggancia il bordo per linee rette pulite, reiezione palmo/3° dito | **Chiuso in Lotto 4 (U05).** Da sentire sul Tab S9 a 120 Hz | — | — |
| Laser | Sì | Punto o scia, svanisce al sollevamento | **In corso (D42)**, resta 5 s | — | — |
| Guida sotto la grafia | — | Una linea appare dalla punta, rimane ferma sotto la scrittura e scende alla riga successiva. Sono regolabili intensità e permanenza. | [Prove del Lotto N](PROVE.md#guida-sotto-la-grafia-del-lotto-n) per D36 e D44 | Confronto sulla grafia quotidiana con S Pen | — |
| Nastro di ripasso | Samsung | **Chiuso (D45 + D59 + D61, Lotto 3):** 3 spessori, adattamento al testo, 8 motivi geometrici classici + **11 motivi vettoriali originali** in 4 famiglie (`TapeLook.kt`, `TapeOptions.kt`) | **Chiuso (D45/D59/D61)** | — | — |

### 1.2 Testo digitato

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Formattazione del carattere | Grassetto, corsivo, sottolineato, barrato, colore, evidenzia, dimensione | Tutto questo, più apice, pedice, dimensione numerica 8–144 (`res/values/quaderno_typography.xml`, `A/text/TypographyControls.kt`) e **3 famiglie di carattere offline** (`TextFont`: Sans, Serif, Monospace su editor, stampa PDF, appunti e Word DOCX `<w:rFonts>`, Lotto 5) | **Chiuso in Lotto 5** | — | — |
| Titoli | Stili di paragrafo | Titolo (H1), Sottotitolo (H2), **Sezione (H3)** (`TextPreset.HEADING_3`, 32 bold, riconosciuto in `DocumentOutline`, Lotto 5), Corpo | **Chiuso in Lotto 5** | — | — |
| Elenchi e checklist | Puntati, numerati, da spuntare | Tutti e tre, con rientri e Tab (`A/text/NotebookTextView.kt:308`). Un tocco sulla casella la spunta con penna, evidenziatore, gomma e lazo (fermo entro la soglia di sistema, al più 300 ms); un tratto che parte da lì disegna (`SheetTouch.kt`, `NotebookTextView.checkboxAt`) | **Chiuso in N1.** Da provare con la S Pen | — | — |
| Paragrafo | Allineamento, rientro, interlinea | Allineamento, rientro fino a 6, quattro interlinee, citazione | Nessuno | — | — |
| Collegamenti | URL toccabili | **N6 (13/12):** rilevamento sicuro `https://`, `http://`, `mailto:` (`C/text/TextLinks.kt`), apertura con un tocco in modifica/sola lettura/pagine non attive e `<w:hyperlink>` esterno in Word | **Chiuso in N6** | — | — |
| Tabelle | OneNote e Apple Notes sì, Samsung sì | **N6 (13/12):** `TextTable` ancorate su `\n` (`PageTextEditor`, `TableCreateSheet`/`TableEditSheet`, resa condivisa 120 Hz con cache LRU `TextTableRenderer`, stampa/PDF, ricerca N5 e `<w:tbl>` OOXML) | **Chiuso in N6** | — | — |
| Testo e penna insieme | OneNote: inchiostro libero sopra il testo | Il testo scorre sopra l'inchiostro, che non si sposta mai (D04) | È una scelta. Va solo ripetuta nelle prove N7 | — | — |
| Cursore e selezione | Standard | `EditText` nativo con maniglie, Ctrl+A/B/I/U/C/X/V/Z/Y (`NotebookTextView.kt:39,319-321`) | Nessuno | — | — |
| Trova e sostituisci | Samsung trova. OneNote trova (sostituisce su desktop) | Trova e sostituisci nel testo digitato, Trova nel PDF, Ctrl+F (`A/editor/NotebookFindPanel.kt`, `C/editing/NotebookFind.kt`) | Nessuno | — | — |
| Incolla con formato | Sì | Caratteri, paragrafi completi e tabelle modificabili. Ctrl o Cmd più Maiusc+V per incollare come testo semplice. [Prova AJ01](PROVE.md#appunti-di-testo-e-tabelle-del-lotto-aj) | Il taglio si ferma davanti a una foto legata alla riga. | — | — |

### 1.3 Pagine e carta

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Continuo o a pagine | Samsung scorre in verticale (oppure in orizzontale). OneNote ha una pagina infinita | Continuo che si allunga mentre si scrive, oppure nota a pagine (`C/model/NotebookDocument.kt:228`) | Nessuno nel modello | — | — |
| Scorrere fra le pagine | Le pagine scorrono una dopo l'altra, con un gesto solo | **N2a + N2b (13/12) + N6b (14/12, D49):** striscia verticale continua (`C/input/PageStrip.kt`, `A/editor/NotebookSheet.kt`, `SheetBitmaps.kt`) + sfoglio orizzontale «a libro» opzionale (`PageScrollMode.HORIZONTAL`, da Impostazioni e menu `⋯`, con prefetch adiacente e protezione bordi a zoom) | **Chiuso in N2b + N6b.** Da sentire sul Tab S9 con PDF da 60 pagine | — | — |
| Panoramica delle pagine | Griglia di miniature, trascinamento per riordinare, selezione multipla | **N2a (13/12):** griglia di miniature (`A/editor/PageGrid.kt`, `PageThumbnails.kt`: fuori dal thread della UI, cache limitata, annullate fuori schermo, una copia di ogni PDF per griglia), trascinamento con un passo di Annulla (anche di un gruppo scelto), selezione con elimina, duplica (apre la copia, D64) e «Sposta in…»; TalkBack «Sposta prima/dopo», «Vai alla pagina»; tastiera Tab, Invio, Ctrl+frecce | Da provare sul Tab S9 con un PDF di 60 pagine | — | — |
| Formato e orientamento | A4, Letter e altri, verticale o orizzontale | **N2a (13/12) + N6b (14/12):** A4, A5, Letter (verticale e orizzontale) e Quadrata (`C/model/PageFormat.kt`, `referenceShortSide` per PDF e A5 consecutive); nessun campo nuovo, solo `width`/`height` | **Chiuso in N2a + N6b** | — | — |
| Carta | Molti modelli (righe, quadretti, Cornell, pentagramma…) e colore della carta | Bianca, righe, quadretti, puntini, passo in 4 misure (`paper.spacing` + `paper.basis`, N2a), **6 tinte sfondo carta** (`paper.tint`, N6b) e **4 modelli speciali PN v2** (`paper.template`: **Cornell**, **Pentagramma**, **Isometrica**, **Margine ampio**, `PageFormat.kt`, `PaperRenderer.kt`, `PageFormatChoices.kt`, Lotto 4) su schermo, miniature e stampa in chiaro | **Chiuso in N2a + N6b + Lotto 4** | — | — |
| Vista scura | Sì | Reversibile, nero e bianco scambiati, foto e PDF invariati (D09) | Nessuno | — | — |
| Il foglio si allunga | Sì | Si allunga mentre si scrive o si scorre oltre il fondo (`SheetTouch.kt:211-217`) | Nessuno | — | — |

### 1.4 Foto, PDF e altri contenuti

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Foto dalla galleria | Sì | Selettore di sistema, incolla, trascinamento (`A/QuadernoActivity.kt:110`, `A/media/IncomingPhoto.kt`) | Nessuno | — | — |
| Fotocamera e scansione | Fotocamera e scanner di documenti integrati | **N6 (13/12):** `QuadernoScanOverlay` riusa direttamente `FluidDocumentScanner` (`engine-scan`) con `CAMERA`, `FluidScanFileProvider` e CameraX; 1 pagina → foto ritagliata nel punto scelto, multipagina → scelta Foto/PDF | **Chiuso in N6.** Da provare con luce scarsa sul Tab S9 | — | — |
| Ritaglio, rotazione, dimensione | Sì | Pressione lunga per ritagliare e ruotare, Riduci, Ingrandisci, Ripristina (`A/editor/ImageEditorDialog.kt:69-129`). Foto che seguono il testo o fisse (D34) | Nessuno | — | — |
| Annotare un PDF | Sì | Il PDF diventa una nota nuova a pagine (D33) con il testo consultabile (`A/media/NotebookPdfReader.kt`) | Lo sfoglio a pagine singole pesa soprattutto qui: vedi la riga in 1.3 | — | — |
| PDF dalla biblioteca | Importa | Importa accetta tutti i tipi, compreso il PDF (`QuadernoActivity.kt:143`, `A/NotebookFiles.kt:176`) | Nessuno | — | — |
| Audio | Registratore nella nota | Presente (fuori dal nucleo per D47) | — | — | — |
| Adesivi ed emoji grafiche | Samsung sì | No | Non serve per il nucleo | P2 | M |

### 1.5 Organizzazione

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Cartelle annidate | Samsung: cartelle colorate con sottocartelle. OneNote: blocchi, sezioni, pagine | Annidate: crea, rinomina, sposta, elimina nel cestino con conferma e «Annulla» (`A/library/LibraryFolderSheet.kt`, `LibraryNavigation.kt`), albero ripiegabile nel cassetto/barra laterale (N4b) e **scelta colore manuale** (`Auto` + 6 toni `FluidColorDot`, `LibraryFolder.color`, Lotto 4) | **Chiuso in N3 + N4b + Lotto 4** | — | — |
| Preferiti | Fissa in alto o preferiti | Voce fissa nel cassetto e nella barra laterale (N3/N4) | **Chiuso in N3/N4** | — | — |
| Tag | Samsung ha i tag | Tag sulla nota (`A/editor/NotebookTags.kt`) ed elenco Tag nel cassetto/barra laterale con filtro canonico NFC + `Locale.ROOT` (N4b) | **Chiuso in N4b** | — | — |
| Ordinamento e vista | Per modifica, creazione o titolo. Griglia o elenco | Ordinamento per creazione (di serie D55), modifica o titolo ricordato per cartella (`C/library/LibraryOrder.kt`, `LibraryPreferences.kt`); vista griglia o elenco ricordata su dispositivo (`LibraryTiles.kt`, `DevicePreferences.kt`) | **Chiuso in N4b** | — | — |
| Recenti | Sì | «Tutte le note» per ultima apertura (D55) e selettore ⇄ dentro l'editor con schede Recenti e «In questa cartella» (`RecentNotesSheet.kt`) | **Chiuso in N3 + N4b** | — | — |
| Cestino | Samsung lo svuota dopo 30 giorni, si svuota a mano, eliminazione definitiva | Elimina cartelle e note con «Annulla», ripristino cartelle/note, «Elimina definitivamente», «Svuota cestino» e scadenza automatica a 30 giorni su `TrashClock` (N3, D52) | **Chiuso in N3** | — | — |
| Copertine e miniature | Copertine per i quaderni, miniature | Anteprima automatica della prima zona utile oppure **8 illustrazioni vettoriali originali** (`C/model/NotebookDocument.kt`, `A/library/LibraryCovers.kt`) + cornice sottile GPU-safe su tessere ed elenco (`LibraryTiles.kt`, Lotto 3 D46) | **Chiuso in Lotto 3 (D46)** | — | — |
| Selezione multipla | Sì | Sì, anche per mese: sposta, duplica, preferiti, cestino, Salva come (`A/library/LibrarySelection.kt`) | Nessuno | — | — |
| Sposta e copia | Sì | Sposta. Copia = Duplica e poi Sposta | Accettabile | — | — |
| Titolo automatico | Samsung usa la data o la prima riga | `AutoTitle` alla chiusura dalla prima riga del testo digitato per le note nuove (`C/library/LibraryOrder.kt`, sopravvive a morte del processo senza toccare titoli espliciti né note esistenti) | **Chiuso in N4b** | — | — |

### 1.6 Ricerca

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Titoli, testo, tag | Sì, istantanea | L'indice cerca anche in fondo a pagine e trascrizioni lunghe. Gli estratti rispettano accenti ed emoji. Se la copertura è parziale compare un avviso. I filtri agiscono prima del limite di 200 risultati per gruppo. | [Limiti e prove del Lotto Q](PROVE.md#ricerca-nelle-lezioni-lunghe-del-lotto-q) | — | — |
| Dispense PDF | Ricerca nel libro | La cache delle pagine PDF alimenta la ricerca senza sottrarre spazio al testo digitato o alla trascrizione. Il salto ricontrolla l'identità delle pagine e i termini della ricerca. | [Limiti e prove del Lotto W](PROVE.md#dispense-pdf-del-lotto-w) | — | — |
| Risultato in contesto | Estratto evidenziato, apertura nel punto | La biblioteca conserva la pagina, la cella, la versione della trascrizione o il segnalibro di origine. Apre il punto in modo passivo e conserva Lettura nei passaggi dalla ricerca globale. | [Controlli del Lotto R](PROVE.md#apertura-dei-risultati-del-lotto-r) | — | — |
| Testo del PDF | Sì | Indicizzazione progressiva in sottofondo (`pdf-text-v2.bin`) e fast path per singola pagina PDF con ripiego accent-folded (`NotebookPdfReader.findOnPage`) | **Chiuso in N5** | — | — |
| Grafia | Samsung e OneNote cercano anche nello scritto a mano | Esclusa per scelta (D06, D53) | Fuori perimetro per scelta | — | — |
| Dove si cerca | Barra in alto e da qualunque punto | Barra biblioteca + Ctrl+F + filtro «Tutte le note» / «In questa cartella» (inclusa la radice) + «Cerca in tutte le note» dal menu dell'editor e da Trova | **Chiuso in N5** | — | — |

### 1.7 Navigazione dell'app intera

**Come è oggi la release** (`S/`). Quattro schede: Home, Materie, Registrazioni, Altro (`S/nav/Routes.kt:94`). Sul telefono è una pillola in basso. Sul tablet in verticale è un rail. Oltre i 1000 dp c'è una barra laterale con le materie, più il dettaglio (`S/MainApp.kt:409-432`, `S/nav/PampaSidebar.kt`). La Home è un cruscotto («Da fare», «Riprendi ad ascoltare», statistiche). Una nota si apre come pagina a schede (`S/note/NoteScreen.kt`). L'editor Markdown e l'annotazione a penna sono rotte separate (`Routes.EDITOR`, `Routes.INK`).

**Come è oggi Quaderno.** È un'Activity separata (`A/QuadernoActivity.kt`) con due soli livelli, biblioteca → editor (`QuadernoActivity.kt:129-131`). Ha un catalogo suo (DataStore e archivi PN), nessuna scheda, nessun rail, nessuna barra laterale e nessuna pagina di impostazioni. Il tema è fisso (`QuadernoActivity.kt:68`, `PampaTheme(EngineSettings())`).

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Aprire l'app | Samsung: tutte le note o l'ultima cartella. OneNote: le ultime note o l'ultima sezione | Ultima cartella visitata (D19, `C/library/LibraryPreferences.kt:39-49`) | Nessuno in Quaderno. **La Home della release è un cruscotto, e T17 la farebbe fallire** | — | — |
| Percorso e risalita | Samsung: menu laterale. OneNote: riquadro di navigazione | Percorso toccabile (`A/library/LibraryTiles.kt:55`, `NotebookLibrary.kt:361`) | Nessuno | — | — |
| Recenti, Preferiti, Cestino | Sempre visibili nel menu laterale | Righe fisse nel cassetto ☰ sul telefono/verticale e nella `FluidSidebar` sul tablet in orizzontale (D55) | **Chiuso in N3/N4** | — | — |
| Barra laterale sul tablet | Samsung la tiene aperta sul tablet. OneNote ha colonne di blocchi, sezioni e pagine | `fluidPaneLayout` + `FluidSidebar` sul tablet in orizzontale, nota a tutto schermo (D50), albero cartelle ripiegabile e sezione Tag | **Chiuso in N4 + N4b** | — | — |
| Passare a un'altra nota | GoodNotes ha le schede delle note aperte. Samsung usa il multi-finestra. OneNote ha l'elenco delle pagine accanto | Selettore ⇄ dentro l'editor con schede **Recenti** e **In questa cartella** (`RecentNotesSheet.kt`) e ritorno con Indietro | **Chiuso in N4 + N4b** | — | — |
| Indietro | Prevedibile | Regola provata: cassetto → selezione → ricerca → vista → cartella sopra → uscita; dalla nota → nota di prima (⇄) → biblioteca (`QuadernoNavigationTest`) | **Chiuso in N4.** Da provare il gesto di sistema dal bordo sul tablet | — | — |
| Impostazioni | Pagina impostazioni | `QuadernoSettingsPage` su **`FluidSettingsPanes` R38** (Lotto 4): due colonne sul tablet (`>= 840 dp`), navigazione singola sul telefono, 5 sezioni (Scrittura, Carta e aspetto, Riascolto, Biblioteca, Informazioni) con penna, disegna col dito D22, tasto laterale, gomma, guida, gesti, mancini U02, carta/passo D65, sfoglio D49, tema, anticipo riascolto D35, cestino D52, azzera recenti/posizioni | **Chiuso in N4b + Lotto 4 (R38)** | — | — |
| Rotazione e morte del processo | Riprende dov'era | Riprende nota, pagina, punto, zoom, modalità Lettura e cursore del testo (`A/editor/EditorPlace.kt`, `A/QuadernoViewModel.kt`, `A/ReadingPositions.kt`, 48 posizioni) | Nessuno | — | — |
| Creare una nota | Un tocco ovunque, anche da widget e scorciatoia | Un tocco nella cartella + scorciatoia statica `quaderno_new_note` (`shortcuts.xml`) + **widget schermata Home D54-safe** (`QuadernoWidgetProvider`: Nuova, Modelli, Cerca, zero `INTERNET`, Lotto 5) | **Chiuso in N4b + Lotto 5** | — | — |
| Ricevere da altre app | «Condividi → Samsung Notes» | «Condividi» e «Apri con» per testo, link, foto, PDF, `.sdocx`, `.pn`, M4A e WAV; testo trascinato da un'altra finestra. Testo e foto chiedono la nota (`IncomingShareSheet.kt`), i file passano dall'importazione di sempre ([Lotto AZ](PROVE.md#portare-dentro-le-cose-da-altre-app-del-lotto-az)) | **Chiuso in N4b e nel Lotto AZ.** Da provare da app reali sul Tab S9 | — | — |
| Telefono e tablet | Samsung, sul telefono: elenco e nota a tutta pagina | Stesso stack ovunque, adattato a larghezza e caratteri | Il tablet non sfrutta lo spazio (vedi barra laterale) | P1 | — |
| Scaletta della nota | OneNote ha l'elenco delle pagine | **N6b (14/12):** `DocumentOutline` + `OutlineSheet` dal menu `⋯` (estrazione H1/H2/H3 su tutte le pagine con salto diretto) | **Chiuso in N6b** | — | — |
| Due note affiancate | Multi-finestra, pop-up | **Lotto 6:** pannello affiancato in sola lettura da `720 dp` (`ReferenceNotePane`, scambio `⇄`, D54-safe, zero secondo `FrontBufferSurface`) + `resizeableActivity=true`, `FullScreenBars` multi-finestra e reset overlay al resize | **Chiuso in Lotto 6.** Nel Lotto AT un solo punto di lettura per nota, tratto in corso conservato e pannello ripristinato dopo la chiusura dell’app ([AT01](PROVE.md#note-affiancate-del-lotto-at)). Nel Lotto AU nessun tratto perso durante ⇄ ([prove](PROVE.md#scrittura-e-ripresa-del-lotto-au)). Nel Lotto AV ⇄ dice sempre perché non scambia ([prove](PROVE.md#residui-di-scrittura-del-lotto-av)). Da provare in multi-finestra One UI sul Tab S9 | — | — |

### 1.8 Affidabilità e prestazioni

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Salvataggio automatico | Sì | Ogni modifica avvia una scrittura in sottofondo. Ci sono gli stati salvato, in salvataggio, fallito e conflitto (`C/editing/NotebookSession.kt:22,545-583`) | Nessuno | — | — |
| Arresto e recupero | — | 8 arresti JVM e 16 arresti Android verificati (STATO) | Resta la perdita degli eventi ancora in memoria (PN-V2 «Limiti attuali») | — | — |
| Note grandi | — | Indice spaziale, campioni a blocchi, limiti espliciti (`C/model/NotebookDocument.kt:345-350`) | Nessuno nel modello | — | — |
| Tempo di apertura, fluidità, memoria | Apertura immediata, 120 Hz | **Lotto 6:** strumentazione N7 offline in Impostazioni → Informazioni (`PerfMetrics`, `QuadernoMetrics`, `FrameMetrics` LTPO 24–120 Hz, memoria e spazio con copia riepilogo anonimo). Obiettivi `PROVE.md` pronti da raccogliere sul Tab S9 | Misure reali sul Tab S9 in N7 | **P0** | M |
| Disegno della pagina | — | Ogni fotogramma ridisegna carta, tratti visibili e tratto in corso (`NotebookSheet.kt:321-338`). I percorsi sono in cache per finestra (`A/ink/NotebookInkRenderer.kt:29-69`) | Rientra in D40. Rimisurare lo scorrimento di S07 dopo | — | — |
| Inerzia dello scorrimento | Sì | Lancio col dito con `VelocityTracker` e la frenata di `OverScroller` della piattaforma, fino al bordo; un tocco lo ferma (`A/editor/SheetScroll.kt`) | **Chiuso in N1.** Da tarare sul tablet: né troppa né poca, palmo durante il lancio | — | — |
| Barra di scorrimento e salto | Sì | Sulle note oltre due schermate: compare mentre scorre, si prende col dito o col mouse su 48 dp, porta dall'inizio alla fine in un trascinamento; TalkBack scorre avanti e indietro (`SheetScroll.kt`) | **Chiuso in N1** | — | — |

### 1.9 Accessibilità e ingressi

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Scorciatoie da tastiera | Sì | Ctrl+F, Z, Y, B, I, U, C, X, V, A, poi F11 ed Esc (`A/editor/NotebookEditor.kt:322`) | Pag↑/Pag↓, Inizio, Fine e la rotellina (Ctrl per lo zoom, Maiusc in orizzontale) sul foglio dal N1. Nessuno | — | — |
| TalkBack | Parziale | Barre ed elenchi etichettati + **descrizione dinamica del foglio** (tratti, foto, strumento, pagina X di Y) e **annunci live-region cortesi sequenziati** per cambio strumento, sola lettura, righello + aggancio magnetico, contagocce e Annulla/Ripeti (`NotebookEditor.kt`, `NotebookSheet.kt`, Lotto 5) | **Chiuso in Lotto 5** | — | — |
| Mancini | Samsung ha l'opzione | **N6b (14/12, U02):** opzione «Modalità mancini» in Impostazioni (barra di scorrimento a sinistra, ruota e comandi rapidi adattati fisicamente per mano sinistra) | **Chiuso in N6b.** Da verificare con S Pen sul Tab S9 | — | — |
| Caratteri al 200% | — | Provato nei test Compose | Nessuno | — | — |

### 1.10 Extra che ci si aspetta

| Capacità | Samsung Notes / OneNote | Quaderno oggi | Divario | P | Sforzo |
|---|---|---|---|---|---|
| Blocco della nota | Samsung blocca con password o biometria | **D54 (13/12):** blocco per singola nota con impronta/PIN (`FluidSystemAuthenticator`, `FluidLockedContent`, `FLAG_SECURE`), nascosta da miniature, tag, ricerca, Aria, trascrizioni, export, stampa e `InkClipboard` | **Chiuso in D54 + N5.** Da provare con impronta reale sul Tab S9 | — | — |
| Condividi | Come PDF o immagine, direttamente | **N6 (13/12):** `NotebookShare` (`ACTION_SEND` + `FileProvider` `quaderno-share/`): PDF della nota, PNG della pagina o PNG della selezione sempre in chiaro anche dalla vista scura; bloccato su note protette D54 | **Chiuso in N6.** Da provare verso app reali sul Tab S9 | — | — |
| Stampa | Sì | Sì, sempre in chiaro (`A/output/NotebookPrint.kt`) · [AP01](PROVE.md#stampa-del-foglio-continuo-del-lotto-ap) mostra i salti effettivi del PDF, rispetta quelli manuali e lascia le righe a margine alla scala del testo | Nessuno | — | — |
| Modelli di nota | Samsung e OneNote | **Lotto 5:** galleria **6 modelli pronti** (`NoteTemplate.kt`, `NoteTemplateSheet.kt`: Appunti Cornell, Riunione con tabella+checklist, Lista attività, Scheda di studio, Spartito A4, Schizzo isometrico A4 orizzontale) su PN v2 standard, accessibile da biblioteca e widget | **Chiuso in Lotto 5** | — | — |
| Grafia in testo su richiesta | Sì | Escluso (D06) | Fuori perimetro | — | — |

---

## 2. Quaderno e la shell di Pampa Notes

**Oggi convivono due app.** La release ha una navigazione matura (schede, rail, barra laterale, dettaglio, `syncPanes`) costruita intorno a un cruscotto e a note in Markdown. Quaderno ha il modello giusto per D02, D19 e D47 (si apre sull'ultima cartella e la nota è il centro), ma una navigazione minima.

**Raccomandazione: una shell sola, con la biblioteca di Quaderno al centro.**
1. **Adesso, in Quaderno:** costruire la navigazione della biblioteca con le stesse primitive dell'engine che usa la shell (`fluidPaneLayout`, `FluidSidebar`, `FluidTabRail`, `FluidPageHost`), senza importare il grafo della release. Così N4 diventa materiale riutilizzabile e non una terza navigazione.
2. **Al passaggio (Q11):** la biblioteca di Quaderno sostituisce **Home e Materie** della release. La destinazione «Note» si apre sull'ultima cartella. Il cruscotto non è più la prima schermata: «Da fare» e «Riprendi ad ascoltare» diventano una riga in cima a Recenti o vanno dentro Registrazioni. Registrazioni e Altro restano. La barra laterale elenca le cartelle di Quaderno.
3. **L'editor resta a tutta pagina**, sopra la shell, con la pillola nascosta come oggi (`hidesTabBar`), e non nel pannello di dettaglio. La penna vuole larghezza. L'affiancamento elenco + foglio è un'opzione, non la regola (vedi Q2).
4. **Una ricerca sola.** La shell ha già un ingresso Cerca (barra laterale, Altro). Deve interrogare l'indice di Quaderno (N5) e mostrare le trascrizioni come tipo di risultato separato.
5. **Niente fusione dei database ora** (D01). Il ponte è solo di interfaccia, fino a Q11.

---

## 3. Roadmap del nucleo, prima delle aggiunte

D40–D45 sono **in corso** e precedono tutto. Ogni pacchetto finisce con la sua verifica su Tab S9 fatta da Alessio. Le soglie sono quelle di `PROVE.md` («Come misurare»).

### N1 · Scrittura e selezione dal vivo
- **Obiettivo.** Ogni gesto sul foglio mostra subito il risultato, come la gomma dopo D41.
- **Comprende:**
  - lazo con il contenuto che segue il dito;
  - maniglie sul foglio per ridimensionare e ruotare, con la finestra attuale come alternativa accessibile;
  - copia, taglia e incolla di tratti e foto anche fra note diverse (appunti interni dell'app, più una versione immagine per le altre app);
  - inerzia dello scorrimento;
  - barra di scorrimento con trascinamento sulle note lunghe;
  - rotellina del mouse e Pag↑/Pag↓ sul foglio;
  - la spunta delle checklist con un tocco in qualunque strumento.
- **Accettazione:**
  - spostando una selezione di 200 tratti su S07, il contenuto non resta mai indietro di più di un fotogramma rispetto al rettangolo;
  - nessun «salto» al sollevamento;
  - uno schema copiato da una nota e incollato in un'altra conserva spessori, colori e posizione relativa, e si annulla con un passo solo;
  - un lancio col dito su una nota continua di 20 schermate scorre e rallenta da solo;
  - la barra porta in fondo con un trascinamento.
- **Dipende da:** D40 e D41. Toccano `SheetTouch` e `NotebookSheet`: lo strato «in corso» va riusato per la selezione trascinata. Partire dopo il loro merge.
- **Sul tablet:** sensazione del trascinamento a 120 Hz, inerzia (né troppa né poca), conflitto fra maniglie e penna, palmo durante il lancio.
- **Stato (13/12).** Fatto sul ramo `t3/quaderno-n1`, con le prove JVM e la prova sull'emulatore: vedi [STATO](STATO.md). Resta la prova sul Tab S9.

### N2 · Pagine e PDF che scorrono
- **Obiettivo.** Una nota a pagine e un PDF si leggono e si annotano come in Samsung Notes.
- **Comprende:**
  - scorrimento verticale continuo fra le pagine, con uno spazio fra una e l'altra e la vista che carica solo le pagine visibili;
  - indicatore «pagina N di M»;
  - griglia di miniature con trascinamento per riordinare e selezione multipla (elimina, duplica, sposta);
  - formato e orientamento della pagina nuova (A4 verticale e orizzontale come minimo);
  - passo delle righe regolabile.
- **Accettazione:**
  - un PDF di 60 pagine si attraversa con un solo gesto continuo, senza pagine bianche più lunghe di un istante, e si torna alla pagina 1 dalla griglia con un tocco;
  - una pagina trascinata dalla posizione 12 alla 3 ci resta dopo la riapertura;
  - l'annotazione resta legata alla pagina, non all'indice.
- **Dipende da:** N1 (stessa vista del foglio) e D43. È il cambiamento più grande del nucleo, perché oggi la vista disegna una pagina sola.
- **Sul tablet:** scorrimento di S02 e S21 (PDF con una superficie in più), memoria con 60 pagine, lettura del testo PDF dopo lo scorrimento.
- **Stato (13/12).** Fatto e unito su `t3/notes-quaderno` (`N2a` + `N2b` `8fa606a`), con revisione indipendente chiusa, prove JVM (`PageStripTest`, `ContinuousPagesTest`) e prove su Android 8 e Android 11 (`ContinuousPagesDeviceTest`): vedi [STATO](STATO.md). Resta la prova sul Tab S9.

### N3 · Biblioteca in ordine
- **Obiettivo.** Organizzare non lascia vicoli ciechi.
- **Comprende:**
  - eliminare una cartella (il contenuto va nel cestino, con conferma che conta le note);
  - cestino con «Elimina definitivamente», «Svuota» e scadenza (vedi Q5);
  - «Annulla» subito dopo lo spostamento nel cestino;
  - ordinamento per modifica, creazione o titolo, ricordato per cartella;
  - vista a griglia o a elenco;
  - titolo di serie dalla prima riga o dalla data.
- **Accettazione:**
  - una cartella con due sottocartelle e 15 note si elimina, tutte le 15 note compaiono nel cestino e si ripristinano in una cartella esistente;
  - svuotato il cestino, lo spazio occupato dalla biblioteca scende;
  - l'ordinamento scelto sopravvive al riavvio.
- **Dipende da:** niente. Può partire subito in parallelo a N1, perché tocca solo `library/` e `QuadernoViewModel`.
- **Sul tablet:** nessuna prova speciale. Basta un giro di 10 minuti.
- **Stato (13/12).** Fatto e unito su `t3/notes-quaderno` (`N3` `2c7db5c` + completamento `N4b` `bc169b3`): vedi [STATO](STATO.md).

### N4 · Navigazione dell'app intera
- **Obiettivo.** Muoversi fra note e cartelle in uno o due tocchi, sul telefono e sul tablet.
- **Comprende:**
  - barra laterale sul tablet largo (Tutte, Recenti, Preferiti, albero delle cartelle, Cestino, Cerca, Impostazioni) e rail in verticale, con le primitive della shell;
  - sul telefono, Recenti, Preferiti e Cestino come righe fisse in cima alla radice;
  - selettore delle note aperte o recenti dentro l'editor;
  - una regola scritta per Indietro, provata;
  - pagina Impostazioni (penna e carta di serie, disegno col dito, tema, tasto laterale, Recenti e posizioni);
  - scorciatoia «Nuova nota» sull'icona dell'app;
  - ricezione di foto e PDF da «Condividi», poi estesa a testo e file nel [Lotto AZ](PROVE.md#portare-dentro-le-cose-da-altre-app-del-lotto-az).
- **Accettazione:**
  - dal foglio si apre un'altra nota recente in due tocchi, senza passare dalla biblioteca, e Indietro riporta alla nota di prima;
  - sul tablet in orizzontale si passa da una cartella all'altra con un tocco;
  - ruotando il tablet nell'editor si resta sulla stessa nota, pagina e zoom;
  - una foto condivisa dalla Galleria finisce nella nota scelta.
- **Dipende da:** N3 per il cestino nella barra laterale. Decisioni Q2 e Q3.
- **Sul tablet:** gesto Indietro dal bordo mentre si scrive vicino al bordo, multi-finestra, testo al 200% nella barra laterale.
- **Stato (13/12).** Fatto e unito su `t3/notes-quaderno` (`N4` `2c7db5c` + completamento `N4b` `bc169b3`), con revisione indipendente chiusa, prove JVM e prove su Android 8 e Android 11: vedi [STATO](STATO.md). Resta la prova sul Tab S9.

### N5 · Ritrovare
- **Obiettivo.** Una parola scritta a tastiera, in un titolo, in un tag o in un PDF si ritrova subito, e si arriva al punto.
- **Comprende:**
  - indice locale aggiornato al salvataggio (titolo, tag, testo, testo PDF, trascrizione corrente come tipo separato);
  - estratti con la parola evidenziata;
  - apertura sulla pagina e nel punto, con Trova già scritto;
  - ingresso «Cerca in tutte le note» dall'editor;
  - filtro per cartella corrente o tutte.
- **Accettazione:**
  - su 500 note sintetiche il primo risultato compare in meno di 300 ms;
  - toccare un risultato a pagina 7 apre la pagina 7 con la parola evidenziata;
  - una nota nel cestino o in una cartella non classificata non compare mai.
- **Dipende da:** N4 per gli ingressi. Il formato dell'indice va scelto pensando a Q4.
- **Sul tablet:** tempo con la biblioteca di prova più grande disponibile.
- **Stato (13/12).** Fatto e unito su `t3/notes-quaderno` (`a0fe8ec`, insieme a **D54** blocco per singola nota), con revisione indipendente e 2 giri di re-check chiusi (0 bloccanti), benchmark 500 note `< 300 ms` e prove su Android 8 e Android 11 verdi: vedi [STATO](STATO.md). Resta la prova sul Tab S9.

### N6 · Testo, foto e condivisione
- **Obiettivo.** Le cose di tutti i giorni che oggi costringono a uscire dall'app.
- **Comprende:**
  - collegamenti toccabili;
  - tabelle semplici nel testo;
  - fotocamera e scansione riusando `engine-scan` (`S/scan/DocumentScanScreen.kt`);
  - «Condividi» (PDF della nota, immagine della pagina o della selezione) verso le altre app;
  - blocco della nota (se Q6 lo conferma).
- **Accettazione:**
  - un URL incollato si apre con un tocco;
  - una tabella 3×4 sopravvive a riapertura, PDF e Word;
  - una pagina scansionata entra come foto ritagliata nel punto scelto;
  - «Condividi → Telegram» invia un PDF in chiaro dalla vista scura.
- **Dipende da:** N4 (condivisione e impostazioni). Le tabelle toccano `PageTextEditor`: vedi §5.
- **Sul tablet:** scanner con luce scarsa, condivisione verso due app reali.
- **Stato (13/12).** Fatto e unito su `t3/notes-quaderno` (`d4d92b0`), con revisione indipendente + 2 giri di re-check chiusi (0 bloccanti), prove JVM (`N6LinksAndTablesCoreTest`, `N6TextScanShareTest`) e prove su Android 8 e Android 11 verdi (incluso `N6PdfAndShareDeviceTest` su `PdfDocument` + `PdfRenderer` + `FileProvider` reali): vedi [STATO](STATO.md). Resta la prova sul Tab S9 (N7).

### N7 · Una settimana vera
- **Obiettivo.** Dichiarare il nucleo pronto con numeri, non con impressioni.
- **Comprende:**
  - le misure di `PROVE.md` sul Tab S9 (apertura p95 sotto 2 s, almeno il 95% di fotogrammi puntuali su S07, latenza della punta, salvataggio p95 sotto 500 ms, memoria);
  - correzione delle regressioni;
  - una settimana di lezioni vere con sole note, senza audio né Aria (T17 esteso);
  - un registro dei difetti trovati.
- **Accettazione:**
  - tutte le soglie rispettate o una decisione esplicita di Alessio per ciascuna mancata;
  - zero perdite di dati nella settimana;
  - ogni difetto P0 trovato è chiuso.
- **Dipende da:** N1–N6.
- **Sul tablet:** è tutta prova sul tablet, con l'autorizzazione e la copia isolata previste.

---

## 4. Domande aperte per Alessio

1. **Come si scorre una nota a pagine o un PDF?**
   - (a) In verticale continuo, come Samsung di serie e GoodNotes.
   - (b) Una pagina alla volta in orizzontale, come un libro.
   - (c) Tutte e due, con un'impostazione.
   - **Consiglio: (a) subito, (c) più avanti.** È quello che rende leggibile un PDF lungo, e la scelta orizzontale si aggiunge senza rifare il modello.
2. **Sul tablet, l'editor occupa tutto lo schermo?**
   - (a) Sì, e un pannello a scomparsa mostra note recenti e pagine.
   - (b) Elenco a sinistra e foglio a destra sempre, come OneNote.
   - (c) L'affiancamento come opzione, con il foglio a tutta larghezza di serie.
   - **Consiglio: (a) con (c) come opzione.** La penna ha bisogno di larghezza, e Samsung apre la nota a tutto schermo.
3. **La biblioteca di Quaderno sostituirà Home e Materie della release?**
   - (a) Sì, al passaggio Q11: «Note» si apre sull'ultima cartella e il cruscotto diventa una riga in Recenti.
   - (b) Quaderno resta un'app separata.
   - (c) Una shell nuova da zero.
   - **Consiglio: (a), costruendo adesso la navigazione con le primitive della shell.** D19 e T17 sono incompatibili con un cruscotto come prima schermata.
4. **Si vuole poter cercare nella grafia?**
   - (a) No: resta escluso come la conversione (D06).
   - (b) Solo un indice invisibile, riconosciuto sul dispositivo, senza nessuna conversione mostrata.
   - (c) Rimandare dopo il nucleo.
   - **Consiglio: (c), preparando l'indice di N5 ad accogliere un campo «grafia».** Attenzione: un riconoscitore che scarica modelli (es. ML Kit Digital Ink) richiede Internet, e la variante oggi non ha il permesso.
5. **Il cestino si svuota da solo?**
   - (a) Dopo 30 giorni, come Samsung, con «Svuota» manuale.
   - (b) Solo a mano.
   - (c) Mai, ma con «Elimina definitivamente».
   - **Consiglio: (a).** È l'abitudine di chi viene da Samsung, e lo spazio torna senza pensarci.
6. **Serve il blocco per singola nota (U16)?**
   - (a) No.
   - (b) Blocco per cartella, come la sezione protetta di oggi.
   - (c) Blocco per nota con impronta o PIN, anteprima nascosta in biblioteca, ricerca e Aria.
   - **Consiglio: (c) se lo usi davvero oggi in Samsung, altrimenti (b).** Pesa su ricerca, miniature e sync (T13, T21): va deciso prima di N5.

---

## 5. Implicazioni per la struttura (presentazioni e fogli di calcolo)

**Stato (14/12 · Lotto 1, `4157d05`).** Chiusi i pilastri strutturali prima della migrazione: `NoteInfo.kind` (`DocumentKind` + `DocumentRegistry`), lettura forward-compatible del contenitore PN v2/v3+ (`catalog.unsupported`, zero corruzione su disco anche con `.pending`/`.rollback`), rimozione del rapporto `√2` fisso su `insertPage`/`continueText` + livello ordinato `PageObject`, filtro `DocumentTypes` per `kind` e routing `editor:<id>` verso `UnsupportedDocumentPage` (protetta da D54 se bloccata).

Non entrano nella roadmap. Sono le scelte da fare **adesso** perché domani si possano aggiungere presentazioni e fogli di calcolo senza riscrivere, insieme a quelle che oggi lo impedirebbero.

1. **Il tipo di documento nel catalogo e nel contenitore.**
   - `NoteInfo` non ha un tipo (`C/model/NotebookDocument.kt:17-28`).
   - L'archivio rifiuta qualunque versione diversa da 2 (`C/storage/NotebookArchive.kt:32,683`).
   - Va aggiunto un `kind` (`note`, poi `slides`, `sheet`) a `NoteInfo` e all'intestazione.
   - Lettori, biblioteca, sync e fusione devono **conservare e mostrare come «non apribile in questa versione»** un tipo sconosciuto, mai rifiutarlo o riscriverlo.
   - Costa poco adesso. Dopo la migrazione della biblioteca vera costerebbe una conversione.
2. **La pagina come superficie con oggetti in ordine.**
   - `NotePage` ha liste separate (`strokes`, `images`), un corpo di testo a flusso e uno sfondo PDF, con un ordine di disegno fisso (`NotebookDocument.kt:172-180`).
   - Una diapositiva vuole riquadri di testo posizionati, forme e un ordine per oggetto.
   - Conviene introdurre ora un livello di oggetti estendibile con un ordine esplicito, anche se l'editor di note crea solo i tipi attuali.
   - «Niente caselle di testo» (D05) resta una **regola dell'editor di note**, non un limite del modello.
   - Dimensione e orientamento della pagina vanno tenuti per pagina, come già oggi. Va tolto il rapporto verticale scritto nel codice: «Inserisci pagina» calcola l'altezza come larghezza × √2 (`C/editing/NotebookSession.kt:364`), e i valori di serie sono 1080×1528 (`NotebookDocument.kt:174-175`). Una diapositiva 16:9 o una pagina orizzontale non ci starebbero.
3. **Biblioteca, miniature, ricerca ed esportazione per tipo.**
   - Oggi conoscono la nota direttamente: `renderThumbnail` (`A/editor/SheetBitmaps.kt:206`), `NotebookArchive.matches`, che legge `pages.text`, il contesto di Aria e `NotebookFormat` (PN, PDF, DOCX, in `A/NotebookFiles.kt:55-60`).
   - Vanno dietro un'interfaccia per tipo: miniatura, testo da indicizzare, formati di uscita.
   - L'indice di N5 va costruito su questa interfaccia: un foglio di calcolo indicizzerà le celle, una presentazione i riquadri.
4. **L'editor scelto dal tipo, con cornice e penna riusabili.**
   - La rotta `editor:<id>` (`A/QuadernoActivity.kt:129`) deve scegliere l'editor in base al tipo.
   - Titolo, stato del salvataggio, Indietro, Salva come, Condividi e Aria vanno staccati dal foglio.
   - Il sottosistema della penna (`SheetTouch`, `NotebookInkRenderer`, `NotebookTools`) va tenuto come componente: le presentazioni vorranno l'annotazione a penna, i fogli forse no.
   - N4 è il momento giusto, perché crea comunque il selettore delle note e la cornice comune.
5. **Sessione, salvataggio e fusione generici sul documento.**
   - `NotebookSession` fotografa le pagine. La fusione a tre vie (`C/merge/NotebookMerge.kt`) conosce i campi della nota. La replica cifrata trasporta il documento intero.
   - Un foglio di calcolo vuole una fusione per cella.
   - Tenere contenitore, blocchi, replica e media generici, con una funzione di differenza e fusione per tipo e un numero di schema per tipo nel contratto di sync.
   - **Da evitare:** modellare un foglio di calcolo come `NotePage`, o fare delle tabelle delle note (N6) dei mini fogli di calcolo. Le tabelle restano un blocco del testo.

---

## Appendice · cosa non ho verificato

- Nessuna esecuzione dell'app: i comportamenti dei gesti vengono dalla lettura del codice. In particolare la spunta delle checklist in modalità penna, la scelta del colore e l'Indietro dal bordo vanno provati sul dispositivo.
- Le capacità di Samsung Notes e OneNote sono riportate a memoria: righello di OneNote su Android, colori recenti, ordinamenti esatti e minimo dello zoom vanno ricontrollati prima di farne requisiti.
- Non ho misurato prestazioni né memoria: N7 esiste per questo.
