# Samsung Notes: che cosa deve sopravvivere all’importazione

[Piano](../../PIANO-QUADERNO.md) · [Decisioni](DECISIONI.md) · [Collaudo](PROVE.md)

**Scelta di Alessio, 11/12/2026:** se non riusciamo ad avere insieme fedeltà visiva e oggetti modificabili, viene prima la fedeltà. Una formula fotografata bene è meglio di una formula modificabile a cui manca un esponente. Non è però accettabile sostituire tutto il foglio con un'immagine se si possono recuperare testo, tratti e collegamenti. Samsung è solo un ingresso: dopo la conversione si lavora in `.pn`, senza Samsung Notes installato.

## Cosa ho verificato, e cosa no

Ho esaminato in sola lettura **21 archivi** nell'ordine degli allegati del primo messaggio su Quaderno. Le sigle S01–S21 seguono quell'ordine, non l'ordine alfabetico. Le successive schermate di penna, selezione, libreria e copertine sono riferimenti d'interazione, non prove di come ogni file debba essere reso. Nessun allegato copiato nel progetto, inviato a servizi di conversione, trascritto o pubblicato. Per i futuri test automatici si costruiscono equivalenti sintetici. Gli originali restano un insieme di prova privato, da usare solo dove autorizzato.

| Riscontro locale | Conseguenza |
|---|---|
| 93.004.379 byte su disco, 134.388.425 dichiarati dopo decompressione. 21 ZIP leggibili, nomi univoci per archivio, CRC validi. | Non basta verificare che uno ZIP si apra. Inventariare prima di scrivere e controllare i byte durante la lettura. |
| 19 intestazioni `note.note` riportano 4000, 2 riportano 5500; gli indici `mediaInfo.dat` osservati riportano 5500. | Non scegliere una versione unica per tutti i membri. S03 e S07 obbligatori, non eccezioni da saltare. |
| 71 membri `.page` in ordine di indice, un livello ciascuno. 19 fogli singoli alti, 2 documenti con più pagine. | Un membro non è una pagina di stampa. Non spezzare il foglio continuo durante l'import. Servono altri esempi per più livelli. |
| 17 note con **33.645 tratti**, **4.307.218 campioni**; 10 tratti di un punto, il più lungo di 6.456 punti. | Conservare anche puntini, segni isolati e tratti lunghi senza scartarli o suddividerli visivamente. |
| Riferimenti a `FountainPen` 33.279, `Marker4` 201, `BrushPen` 149, `TapePen` 9, `Marker3` 7. | Prima la stilografica. Non classificare soltanto in base alla trasparenza. I nove nastri di S03 rimangono distinguibili [al tocco dopo riapertura](STATO.md#nastro-di-ripasso). Resta da confrontare la resa coperta e scoperta con Samsung. |
| 113 media: 66 PNG, 7 JPG, 37 SPI, 2 PDF e 1 M4A. 72 oggetti immagine sulla pagina e altri 3 nel corpo del testo. | **Un file non è un posizionamento.** Tenere separati i byte, il ritaglio, l'occorrenza e la sua posizione. |
| 2 corpi con testo alfabetico esteso; anche i corpi senza parole possono contenere a capo, stili e oggetti. | Leggere le strutture del testo, non estrarre solo le frasi plausibili. Non eliminare spazi, righe o caratteri segnaposto. |

Questi sono conteggi strutturali, **non** l'esito di un'importazione nell'app. I significati dei campi proprietari sono ipotesi controllate sui campioni. Non ho confrontato ogni pagina con l'originale a schermo, verificato la resa dei pennelli o ascoltato l'audio. Non è dimostrata la compatibilità con ogni versione di Samsung Notes.

## Registro dei casi

Dimensioni in unità della pagina sorgente, non dp o pixel dello schermo. `P` = PNG, `J` = JPEG, `S` = SPI. Il numero di immagini si riferisce ai file, non agli usi. «Controllo» è ciò che dovremo verificare, non una promessa già mantenuta.

Per ritrovare un caso sul PC anche se l'ordine degli allegati è diverso, le colonne formato, pagine e dimensioni, tratti, campioni e media formano **21 combinazioni distinte** in questa raccolta. Confrontarle localmente prima della prova; per una corrispondenza esatta usare un eventuale indice privato delle impronte, separato da Git e autorizzato appositamente. Le combinazioni non sono un'identità universale e non vanno usate per deduplicare note.

| ID | Formato | Pagine × dimensioni | Tratti | Campioni | Media | Controllo distintivo |
|---|---:|---|---:|---:|---|---|
| S01 | 4000 | 1 × 1600×6786 | 0 | 0 | 1 M4A | Testo, corsivo, collegamenti temporali e voce |
| S02 | 4000 | 36 × 720×1018 | 0 | 0 | 1 PDF | 35 fondali in ordine, ultima superficie distinta |
| S03 | 5500 | 1 × 1600×13572 | 3.247 | 493.716 | 4 S | Nastro, evidenziatore, stilografica; comportamento delle coperture |
| S04 | 4000 | 1 × 1600×15834 | 2.471 | 354.554 | 3 S | Due tipi di penna, ordine, estremità della striscia |
| S05 | 4000 | 1 × 1600×6786 | 408 | 103.245 | 2 J, 1 S | Tratto di 6.456 punti, foto e tratti sovrapposti |
| S06 | 4000 | 1 × 1600×15834 | 2.363 | 271.101 | 7 P, 5 S | Trasparenza, interlinee vuote, secondo tipo di marcatore |
| S07 | 5500 | 1 × 1600×38454 | 5.533 | 680.481 | 55 P, 1 S | Caricamento per zona, incollaggi, pressione, zoom e memoria |
| S08 | 4000 | 1 × 1600×4524 | 338 | 48.814 | 1 P | Un solo tratto di marcatore tra gli altri |
| S09 | 4000 | 1 × 1600×4524 | 148 | 19.158 | — | Penna pura; nessuna immagine di riserva |
| S10 | 4000 | 1 × 1600×9048 | 3.862 | 466.473 | 2 P, 4 S | Inchiostro denso attorno a due immagini |
| S11 | 4000 | 1 × 1600×4524 | 1.501 | 173.636 | — | Ricostruzione senza SPI né corpo digitato |
| S12 | 4000 | 1 × 1600×6786 | 1.411 | 152.369 | 1 S | 96 tratti di pennello, spaziatura intenzionale |
| S13 | 4000 | 1 × 1600×6786 | 2.579 | 309.008 | 2 S | Non disegnare due volte i tratti e la loro eventuale anteprima |
| S14 | 4000 | 1 × 1600×4524 | 1.064 | 120.713 | — | Penna pura, modifica e riapertura |
| S15 | 4000 | 1 × 1600×4524 | 1.313 | 158.696 | 1 P, 1 J | Tre usi per due file: spostarne uno senza toccare gli altri |
| S16 | 4000 | 1 × 1600×4524 | 1.486 | 181.143 | 1 S | Persistenza dei tratti senza dipendere dalla cache sorgente |
| S17 | 4000 | 1 × 1080×6107 | 4.681 | 542.118 | 4 S | Larghezza diversa e tre pennelli; non scalare come 1600 |
| S18 | 4000 | 1 × 1600×13572 | 562 | 149.796 | 4 J, 10 S | Cinque ritagli candidati, due liberi e tre nel testo |
| S19 | 4000 | 1 × 1600×4524 | 678 | 82.197 | 1 S | Salvataggio e selezione dopo import |
| S20 | 4000 | 1 × 1600×9048 | 0 | 0 | — | 3.163 unità UTF-16, 22 a capo, dimensioni, colore e grassetto |
| S21 | 4000 | 16 × 720×1018 | 0 | 0 | 1 PDF | 15 fondali, ultima superficie, corpo con 431 a capo |

### I quattro punti in cui è più facile perdere informazioni

**S18 · Figure ritagliate.** Le due immagini di pagina e i tre oggetti nel testo puntano a cinque SPI distinti, tutti con dimensioni di 2.133 × 1.600 pixel. Il corpo contiene tre U+FFFC. Restano cinque SPI da 1.600 × 3.393 e quattro JPEG. Nei cinque oggetti ci sono quaterne compatibili con rettangoli di ritaglio entro le dimensioni dei JPEG e riferimenti finali compatibili con quei quattro originali, di cui uno usato due volte. È una pista, non una decodifica dei pixel. Provare nell'ordine: ricostruire da originale + trasformazione + maschera; verificare la resa SPI se diversa; usare un riferimento visuale della zona o della pagina se disponibile. Una foto non ritagliata potrebbe mostrare parti che l'utente aveva escluso: **non** usarla in sostituzione automatica. Per la copia da condividere eliminare i pixel esterni al ritaglio. Non assumere che gli altri 32 SPI siano tutti superflui.

**S02 e S21 · PDF.** Ho seguito l'albero delle pagine dei due PDF 1.4: 35 e 15 pagine. Nel rispettivo indice Samsung risultano 36 e 16 superfici. Le prime 35 e 15 hanno indici di fondale consecutivi da zero; l'ultima non ha quel riferimento. Non cancellarla e non inventare una pagina PDF. Conservare la superficie e verificare se Samsung la mostra o la usa come coda tecnica. I due esempi non provano il caso «PDF già annotato a penna»: nessun tratto di pagina rilevato nei due. Serve un esempio controllato. In S21 i ritorni a capo non giustificano da soli altre pagine.

**S01 · Scrittura e voce.** Il contenitore audio dichiara 2.233,608 s (37 min 13,6 s). Nel corpo ci sono 2.166 unità UTF-16 e 423 intervalli di tipo 19 con 417 valori temporali distinti, non decrescenti in questo esempio. Non sono 423 parole trascritte. Due valori candidati nei metadati delimitano circa 2.233,857 s; usandoli come ipotesi, gli intervalli cadrebbero tra 4,075 e 1.302,062 s dall'inizio. La differenza fra le durate è circa 249 ms; l'istante iniziale candidato e quello ricavabile dal nome del media differiscono di circa 1,13 s. **Non** adattare artificialmente l'ultimo intervallo alla fine della lezione. Confrontare salti in punti noti, pause e riprese con Samsung prima di abilitare il collegamento importato. Se è dubbio, conservare audio, testo e dati grezzi, senza sincronismo inventato.

**S07 · Scala.** Un solo foglio 1600×38454 a quattro byte per pixel peserebbe circa 234,7 MiB a scala 1:1, oltre a circa 84,7 MiB per i 55 PNG decodificati integralmente, prima di pennelli, zoom o copia GPU. È un calcolo, non memoria misurata dell'app. Indicizzare per zona, decodificare solo ciò che è visibile e riusare i risultati. Un tratto che attraversa due zone rimane un solo oggetto. Provare l'ultima formula oltre la prima schermata, la selezione fra zone e la riapertura senza immagini residenti.

## Metodo ripetibile e limiti della prova

1. Verificare l'archivio senza estrarlo su disco. Leggere `note.note` e `pageIdInfo.dat`; verificare che il numero di identificativi corrisponda ai membri, seguire l'ordine dell'indice. I 21 digest del corpo principale corrispondono al calcolo sui byte precedenti il digest e all'indice. Per le 71 pagine l'impronta nell'indice coincide con quella nel finale della pagina; **non** coincide con un semplice SHA-256 di tutti i byte che la precedono. Non confondere le due verifiche né scartare pagine valide per una formula non dimostrata.
2. Leggere le misure e i riferimenti di fondale per pagina, poi livelli e oggetti a lunghezza dichiarata. Verificare fine di ogni cornice e fine del livello, non cercare sequenze arbitrarie di coordinate. Contare i tipi 1 (tratti) e 3 (immagini); percorrere separatamente i record del titolo e del corpo, compresi stili, intervalli temporali, paragrafi, sezioni e oggetti incorporati.
3. Incrociare ciascun riferimento di penna col registro di stringhe della propria nota; ciascun riempimento immagine con l'ID nell'indice media, non con l'ordine nello ZIP. Su 113/113 media l'impronta SHA-256 calcolata sui byte corrisponde al campo in indice. I nomi e le impronte individuali non fanno parte di questo documento.
4. Nei tratti osservati il conteggio e le dimensioni sono coerenti con coordinate, pressione, tempo, inclinazione e orientamento compressi **per canale**. L'ipotesi che tutto il primo campione preceda gli scarti darebbe solo 14 inclinazioni iniziali fra 0,02 e 1,6 radianti; la lettura per canale ne dà 33.645 nello stesso intervallo. Con quest'ultima variano pressione in 33.632 tratti e inclinazione in 29.639. Alcuni valori vicino ai limiti e coordinate oltre il margine richiedono tolleranze di resa, non la perdita del tratto. Unità temporali, assi, rotazioni e curve di resa vanno calibrati. Nessun dato di penna è una prova di un collegamento con l'audio.
5. Le descrizioni pubbliche sono indizi, non un contratto di Samsung. Confronti: [inkterop, pagine e campioni](https://cable729.github.io/inkterop/docs/formats/sdocx/), [Dietrich, testo e stili](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/note_format_specification.md), [pagine e riempimenti](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/page_format_specification.md) e [pacchetti SPI e limiti noti](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/spi_format_specification.md). L'interpretazione iniziale dei valori 6 e 8 è stata corretta dopo il confronto tra le due dimensioni SPI e i file JPEG. Non abbiamo incorporato codice di terzi.

## Contratto dell'importatore proposto

- **Prima di convertire:** indicare note, pagine, media, eventuali limiti e spazio richiesto. Riconoscimento da contenuto, non dal solo suffisso. Budget su conteggi, profondità, tempi, memoria e byte effettivi. Lettura locale, annullabile; un file bloccato richiede una copia accessibile fornita dal proprietario, non viene aggirato.
- **Separazione:** decodifica Samsung → inventario con riferimenti e incertezze → oggetti neutri del quaderno → verifica → nuova generazione `.pn`. I nomi Samsung restano nella provenienza facoltativa, non sono il vocabolario necessario per leggere una nuova nota Pampa. Nessun originale cancellato o modificato.
- **Ordine di preferenza per zona:** (1) modificabile e fedele, (2) resa consultabile fedele verificata con testo, audio e ancore mantenuti dove possibile, (3) elemento irrisolto esplicitamente segnalato. Per (2) disattivare la corrispondente copia ridisegnata; si può comunque scrivere sopra. Non mettere segni due volte né nascondere la perdita di una pagina dietro «Importato». Per (3) permettere di allegare un'esportazione visiva Samsung corrispondente, riprovare, annullare o confermare una copia parziale chiaramente distinta. Se manca qualunque resa affidabile, non prometterla.
- **Resoconto per nota:** pagine e risorse lette/attese; quantità modificabili, solo visibili, non risolte; tempi accertati/incerti; posizione dei problemi; «Vedi», «Conserva una copia», «Riprova». Un avviso non trasforma un'importazione parziale in completa. L'originale Samsung eventualmente conservato nella nota privata o nel backup non viaggia sul canale dei testi e non esce nel PN ripulito di «Salva come».
- **Nuova versione:** lo stesso file non duplica la nota. Per un file cambiato valutare identità originaria, collegamenti, hash e versione importata; data o titolo da soli non autorizzano sostituzioni. Anteprima differenze, aggiornamento solo delle parti rimaste intatte, conflitti a scelta o copia. Non togliere tratti, ritagli, registrazioni o testo aggiunti in Pampa. Rivalutare una zona consultabile in una futura conversione senza spostare ciò che ci è stato scritto sopra.

## Quando il caso è superato

Per ciascun Sxx compilare separatamente: (A) integrità della lettura e conteggio di ogni elemento; (B) confronto visivo con riferimento della stessa revisione; (C) oggetti rimasti modificabili, consultabili o irrisolti; (D) audio, legami e comportamento dopo la riapertura del solo PN. Conservare nel registro tecnico solo i risultati anonimi, non le schermate private.

**A non implica B.** Per superare il confronto visivo devono essere presenti tutti gli elementi essenziali della riga, col giusto ordine, ritaglio, stile, carta e posizione. Una resa consultabile fedele supera B ma si registra come tale in C. Un elemento essenziale mancante, il ritaglio sbagliato o una formula alterata bloccano quel caso. Se manca il riferimento, B resta «da verificare». Le ancore audio non confermate non superano D. Una deroga esplicita di Alessio autorizza eventualmente un rilascio limitato, non l'etichetta «import completo».

## Cosa ancora serve, non adesso

Per un confronto significativo basterebbero inizialmente una vista Samsung dei cinque ritagli S18, un PDF esportato da S07 e una vista della coda di S02/S21. Poi piccole note di prova non personali: penna sopra PDF ruotato, testo e penna insieme durante due registrazioni con pausa, sole 1–3 sottolineature, nastro chiuso/aperto, oggetti ruotati e ritaglio libero, testo in casella con elenchi e stili, nota senza titolo, contenuto incollato e foto con orientamento. Per i tempi meglio una prova di dieci eventi marcati che un'altra lezione intera. Non occorre caricare adesso altri dati per approvare il piano.

## Risultato della prima conversione locale del 12 dicembre

La [prova di lettura](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/samsung/SdocxSamplesTest.kt) e la [prova di conversione](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/conversion/SamsungImportSamplesTest.kt) sono distinte. La seconda salva una nota privata, elimina la cartella di preparazione, la riapre in un nuovo store e verifica gli allegati. Per ripeterla usare una cartella privata con i 21 file autorizzati, indicata da `PAMPA_SDOCX_SAMPLES`, e un eventuale filtro `PAMPA_SDOCX_SAMPLE_GLOB`. Le prove restano disattivate quando la cartella manca. Le build autorizzate con campioni evitano il riuso dei risultati del test dalla cache.

| Elemento | Osservazione | Prova ancora necessaria |
|---|---|---|
| Archivi | 21 letti, convertiti e riaperti | Confronto della resa nelle due applicazioni |
| Superfici | 71, incluse due code senza sfondo | Verificare che le code siano visibili anche in Samsung Notes |
| Inchiostro | 33.645 tratti modificabili, 4.307.218 campioni, 10 punti singoli | 7.425 pressioni ricondotte al limite del modello. Verificare pennelli, spessore e ordine di sovrapposizione |
| Immagini | 70 posizionate su 75 occorrenze, inclusi due ritagli rettangolari diretti | Mancano due oggetti di pagina e tre nel testo di S18. Nessuna sostituzione con fotografie intere |
| PDF | 50 riferimenti a sfondi | Confermare la resa di ciascuna pagina, annotazioni e rotazioni |
| Registrazione | Una parte M4A. Il controllo della struttura legge 2.233.607.770 µs e 104.702 campioni AAC del contenitore | Ascolto e calibrazione S01. Conservati nella fonte privata 423 intervalli candidati, senza attribuzione automatica al testo |

I 21 file hanno una coda di 148 byte uguale al membro `end_tag.bin`. Il controllo preliminare mantiene i limiti sulla directory ZIP e ammette questa coda soltanto dopo aver confrontato i byte e riconosciuto `note.note`. Per i due ritagli diretti si verificano anche le dimensioni in pixel e la coerenza con il rettangolo proiettato. La [descrizione pubblica dei pacchetti SPI](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/spi_format_specification.md) aiuta a distinguere i metadati dai pixel. S18 richiede ancora un confronto con la resa effettiva.

**T07 resta aperto.** Il resoconto di conversione mantiene un avviso anche alla riapertura. Il conteggio delle immagini posizionate non misura la fedeltà delle maschere, della composizione del testo o della resa visiva.

### Verifica geometrica aggiuntiva di S18

Il controllo locale del 12 dicembre sui soli metadati ha confrontato i cinque rettangoli candidati con la posizione dichiarata sul foglio. Tutti puntano a sorgenti JPEG di 2.133 × 1.600 pixel. I rapporti fra i lati dei rettangoli differiscono da quelli dei rispettivi oggetti di meno dello 0,14%. Questo riscontro da solo non determina la trasformazione da usare. In particolare, per il terzo oggetto nel testo il rettangolo proiettato dai dati dell'originale è circa 1.160 unità più in alto della posizione dichiarata. I due oggetti liberi e i tre nel testo usano combinazioni di proprietà diverse dai due ritagli diretti già supportati.

### Riscontro indipendente sulla geometria degli SPI

La [specifica esplorativa di Dietrich](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/spi_format_specification.md) è stata utile per riconoscere l'involucro. Il [lettore di Quaderno](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/samsung/SamsungSpi.kt) usa le misure riscontrate nei nostri campioni. In precedenza avevamo letto i valori 4, 6 e 8 come identificatori di famiglia. Il byte all'offset 15 è invece compatibile con la parte alta della larghezza. Nei 37 casi due interi a 16 bit in ordine big endian a partire dagli offset 15 e 17 danno dimensioni coerenti. La misura all'offset 20 coincide sempre con l'altezza divisa per 64 e arrotondata per eccesso.

| Larghezza × altezza | Risorse | Pacchetti |
|---|---:|---:|
| 1.080 × 2.290 | 4 | 16 |
| 1.600 × 3.393 | 28 | 112 |
| 2.133 × 1.600 | 5 | 20 |

La lunghezza complessiva all'offset 24 è un intero little endian. Dal byte 28 si susseguono quattro record `AA02` numerati da 0 a 3. In ogni record i quattro byte dopo il marcatore, letti in ordine big endian, misurano il record completo. I 148 record coprono esattamente i rispettivi contenitori. L'analisi si limita ai campi numerici e conserva il controllo sui byte originali anche nei profili sconosciuti.

La [prova sui campioni](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/samsung/SdocxSamplesTest.kt) legge le dimensioni dai segmenti SOF delle quattro sorgenti JPEG collegate e verifica la corrispondenza per tutte e cinque le occorrenze. Manca una miniatura di pagina separata utilizzabile come riferimento. Restano aperte la maschera dei pixel e la posizione della terza figura nel testo. Fino al confronto con Samsung, l'import mantiene l'avviso e la fonte privata.

### Prova del lotto in memoria limitata

Il 12 dicembre sono state eseguite in un processo JUnit con heap di 128 MiB la lettura strutturale, la conversione con riapertura di ogni singolo file e la [verifica del gruppo completo](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/conversion/SamsungImportSamplesTest.kt). La raccolta di prova risultava vuota mentre le copie venivano preparate. Dopo una sola conferma la riapertura ha ritrovato 21 note, 71 superfici e 4.307.218 campioni. Le directory di lavoro temporanee sono state eliminate. La prova non include il selettore di Android, i costi della GPU o il confronto di fedeltà visiva.

### Stili di testo e rientri

Nelle 21 note si contano 64 proprietà di allineamento e una di rientro. Il [convertitore](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/conversion/SamsungParagraphs.kt) tratta gli estremi delle proprietà di paragrafo come indici di paragrafi, poi ricava le posizioni UTF-16 dal testo originale. In S01 il rientro di livello 1 ricade sul secondo paragrafo. La direzione non è stata calibrata, perciò l'importatore mantiene il livello, lascia la direzione al testo e riporta l'incertezza. L'allineamento giustificato rimane escluso. I 13 intervalli di stile del corpo privi di contenuto sono quattro impostazioni di colore e nove di dimensione.

I tipi di carattere e paragrafo sono stati confrontati con le [tabelle esplorative di Dietrich](https://github.com/Downhillghost/Dietrich/blob/main/sdocx_specification/note_format_specification.md). In aggiunta a grassetto e corsivo, i [test sintetici](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/conversion/SamsungTextStylesImportTest.kt) verificano la sottolineatura, il barrato e lo sfondo, incluse sovrapposizioni e disattivazioni locali. Il tipo di sfondo trovato nei campioni è trasparente. Il nome di font proprietario e l'eventuale colore separato della sottolineatura rimangono nella fonte. Non si può certificare l'aspetto dei tipi di record presenti solo nelle prove sintetiche.

### Reimportazione dello stesso archivio

L'[importazione privata](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookStore.kt) confronta l'impronta dell'originale Samsung con le fonti delle conversioni già presenti, compreso il cestino. In caso di corrispondenza ricontrolla i byte della fonte. Un lotto scarta le ripetizioni durante il riepilogo. La verifica riparte anche prima della pubblicazione, per intercettare un import concorrente. Un conflitto tardivo sospende l'intero gruppo prima di pubblicare note o ordinare trascrizioni.

Un archivio che non si riesce a confrontare per errore di lettura richiede una decisione sulla copia singola. La presenza di un PN ripulito, senza la fonte Samsung, lascia possibile l'importazione vera. [I test sintetici](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/OriginalImportTest.kt) distinguono corrispondenza esatta, modifiche del titolo, duplicazione deliberata, cestino e origine illeggibile.

### Confrontare una nuova esportazione

Le 71 pagine dei 21 archivi hanno 71 UUID distinti. Questo dato identifica le pagine all'interno del campione. Manca una seconda esportazione reale di una stessa nota modificata per misurare quanto siano stabili gli UUID tra due esportazioni.

Il [confronto facoltativo](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/SamsungRevision.kt) riguarda il singolo file. Si sceglie una nota della stessa cartella con la fonte privata disponibile. Il lettore verifica di nuovo l'originale e lo riconverte in una cartella temporanea. Le due fonti devono fornire UUID di pagina validi, distinti, nello stesso ordine e nello stesso numero. Il titolo e la data servono solo per la scelta. Le nuove importazioni derivano l'identità della pagina PN dall'impronta della specifica esportazione e dall'UUID di pagina. Così un riordino locale non passa inosservato. Per le vecchie importazioni senza questo legame il confronto è possibile solo sul foglio continuo singolo.

Il [confronto a tre versioni](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/conversion/SamsungChanges.kt) distingue titolo, carta, dimensioni, testo, grafia, immagini, fondali e audio. Un cambiamento locale e uno nella nuova fonte possono convivere se riguardano componenti indipendenti. Il controllo segnala le modifiche divergenti della stessa componente sulla stessa pagina, gli spostamenti ambigui e il cambio del PDF sotto annotazioni conservate. Una figura mancante o un oggetto saltato rendono incerto il confronto anche se il conteggio complessivo è identico. Un'immagine nel corpo ancora omessa è conteggiata anche se il riempimento è noto. In particolare S18 rimane esclusa dalla combinazione.

Solo su conferma si crea una nota distinta. Le identità degli oggetti e i riferimenti vengono rimappati insieme. Il nuovo originale è nella copia aggiornata e il vecchio rimane nella nota precedente. Il controllo finale comprende la revisione della nota e la classificazione della cartella. Il flusso non avvia automaticamente trascrizioni. Per la prova si possono usare le [due revisioni sintetiche](../../app/src/testDebug/kotlin/dev/pampa/pampanotes/quaderno/SamsungUpdateFlowTest.kt).
