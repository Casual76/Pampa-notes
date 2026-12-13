# PN v2 nella variante Quaderno

[Stato](STATO.md) · [Decisioni sul documento](DOCUMENTO.md) · [Misure](PROVA-PN.md) · [Formato v1 della release](../../PN_FORMAT.md)

Questo documento descrive la prima implementazione sul ramo `t3/notes-quaderno`. Il formato rimane sperimentale. La release resta sul suo percorso attuale. I file prodotti dai due lettori non sono intercambiabili in entrambe le direzioni.

## Un documento, due profili

| Profilo | Scopo | Contenuto |
|---|---|---|
| `PRIVATE` | Un documento interno all'app in `filesDir/quaderno/<id>.pn` | Stato modificabile, oggetti multimediali, versioni delle trascrizioni, originali privati e riferimenti a eventuale registrazione in corso |
| `CURRENT` | Copia autonoma di «Salva come» | Una nota o una raccolta, revisione iniziale zero, stato corrente, materiali ripuliti e legami audio validi |

[NotebookArchive](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookArchive.kt) scrive un contenitore ZIP. La directory centrale più recente è l'indice dell'archivio. Nel profilo privato un lettore sequenziale può incontrare una versione superata. Una copia condivisibile si costruisce da zero. Non distribuire mai la copia interna, nemmeno quando la nota sembra semplice.

- `pampa-note.json` contiene `format = pampa-notes`, `version = 2`, profilo, conteggio note e numero di blocchi.
- `records/00000000.jsonl` e indici successivi contengono una riga JSON UTF-8 per nota. La riga riporta i metadati della nota, una revisione locale e l'impronta del contenuto. L'indice privato può indicare una parte in registrazione e la durata totale. Le letture di catalogo evitano la decodifica di tutti i campioni.
- `blobs/<sha256>` raccoglie il corpo JSON, i blocchi di grafia e gli allegati. L'impronta si calcola sui dati logici, prima della compressione ZIP. La verifica impone l'insieme atteso delle voci. Una versione sconosciuta, un blocco mancante o un allegato dichiarato con lunghezza discordante fermano il percorso interessato.
- Il corpo include modalità a pagine, geometria, carta, testo, intervalli di stile e di tempo, ordinamento dei tratti, immagini, sfondi e fonti. Le nuove scritture private separano il grafo delle registrazioni e le trascrizioni in un blocco identificato da `voiceBlock`. L'indice controlla l'impronta del corpo e il corpo quella del blocco vocale. Ricerca degli appunti e contesto visivo di Aria possono ignorare interamente il blocco vocale. Restano leggibili le prime scritture sperimentali con le registrazioni nel corpo. Il profilo corrente mantiene il solo grafo vocale attivo direttamente nel corpo. Gli indici del testo sono in unità UTF-16. L'estremo finale è escluso. Una parte audio ha il proprio asse temporale in millisecondi.
- I [blocchi di grafia](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/InkBlocks.kt) usano un'intestazione binaria versione 1 e un conteggio. Le primitive sono quelle di `DataOutputStream`. Ogni tratto registra identità, punta, ARGB, spessore, eventuale legame audio e campioni. Ogni campione misura sei valori a 32 bit, nell'ordine x, y, tempo relativo, pressione, inclinazione e orientamento. Per i tre canali facoltativi l'assenza ha un valore distinto da zero. Lo zoom appartiene alla vista.
- Le preferenze di navigazione e le definizioni delle cartelle stanno nel DataStore della biblioteca. Il PN mantiene il riferimento alla cartella. Perdere quelle preferenze consente di ricostruire le note e identificare le cartelle mancanti, ma i nomi e la gerarchia di queste ultime richiedono un backup anche della biblioteca.

## Attributi dei tratti e nastro

I blocchi di grafia possono avere la **versione 2**: dopo i campioni di ogni tratto c'è un `short` senza segno col numero di attributi (al massimo 32), poi le coppie «chiave, valore» scritte con `writeUTF`. Un blocco di riferimento della versione 1, prodotto senza l'encoder, sta in `core/src/test/resources/quaderno/ink-block-v1.bin`. Un blocco passa alla versione 2 solo se almeno uno dei suoi tratti ha un attributo. Altrimenti resta versione 1, identico byte per byte a prima, e la sua impronta non cambia: le note già salvate non vengono riscritte. Il [lettore](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/InkBlocks.kt) accetta le due versioni.

Oggi questa versione scrive un solo attributo, e solo per il nastro (`TAPE`): `tape.pattern`, con valori `DOTS`, `CROSSES`, `STRIPES`, `CHECKS`, `WAVES`, `GRID`, `ZIGZAG`, `CONFETTI`. Se manca, il nastro è in tinta unita (`PLAIN`). L'adattamento al testo non si salva: centra la striscia sul testo e la assottiglia fino alla sua altezza, mai oltre lo spessore scelto fra i tre del pannello (D59), e posizione e spessore sono già nei campioni e in `width`. Un nastro adattato in tinta unita resta quindi in un blocco versione 1.

Una chiave o un valore che questo lettore non conosce non ferma niente: la nota si apre, il nastro in tinta unita, e il tratto conserva gli attributi così come li ha letti, nell'ordine. Un tratto che non cambia li riscrive identici, anche se nel frattempo si è modificato soltanto il testo della pagina: il blocco mantiene la stessa impronta. Se il motivo cambia, si scrive la forma di questa versione seguita dalle chiavi sconosciute. Un lettore sperimentale precedente, che accetta solo la versione 1, rifiuta i blocchi con un nastro decorato.

La sagoma del nastro appartiene alla resa, non al formato: giunzioni tonde, estremità con gli angoli arrotondati e un bordo leggermente irregolare ricavato dall'identità del tratto, quindi uguale a schermo, nelle miniature, nel PDF e in Word. I nastri scritti prima e i nove `TapePen` importati da Samsung (campione S03) non hanno attributi e si disegnano con la stessa sagoma in tinta unita. Il colore resta un ARGB di cui si ignora l'alfa: un nastro coperto è sempre opaco. Lo stato «scoperto» rimane fuori dal documento (D37).

## Foto che seguono il testo

Nel corpo di una pagina, `PageText.figures` è facoltativo. Ogni blocco riserva spazio sotto il paragrafo che termina al ritorno a capo indicato da `offset` (posizione UTF-16 del carattere LF). `height` è la misura aggiuntiva in unità foglio con il margine della foto. L'eventuale `imageId` deve riferirsi a un'immagine della stessa pagina. Sono univoci sia il ritorno a capo sia il riferimento. La [modifica](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/editing/TextPhotos.kt) aggiorna la posizione verticale della foto con le [metriche di stampa](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/text/PhotoLines.kt). La penna conserva le sue coordinate.

Fissare la foto toglie il riferimento e mantiene la spaziatura per lasciare la didascalia al suo posto. Eliminare il ritorno a capo libera lo spazio e lascia la foto sul foglio. Passando alla pagina successiva si spostano le immagini ancora associate alla parte di testo trasferita. La duplicazione assegna nuovi identificatori. Il PN corrente conserva i collegamenti con le immagini ripulite. I documenti senza blocchi mantengono la rappresentazione precedente. Un lettore sperimentale precedente con schema rigido può rifiutare i documenti che contengono il campo nuovo.

## Ricevuta della replica

L'indice privato può contenere `received`, un'impronta di 64 cifre esadecimali che identifica la generazione ricevuta, l'ambito e la proiezione logica elaborata. Le modifiche locali la preservano fino alla ricezione seguente. Il campo è distinto dal marcatore delle richieste di trascrizione. Rimane escluso dalla duplicazione, dal profilo corrente, dalle generazioni di backup ricostruite e dai pacchetti di replica. I [test di riapertura](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/ReplicaReceiptTest.kt) controllano anche la consegna divergente con contenuto identico.

## Pubblicazione e recupero

[NotebookSession](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/editing/NotebookSession.kt) serializza i salvataggi fuori dal thread grafico. Più eventi in arrivo durante una scrittura vengono raccolti nel successivo salvataggio. La chiusura ricontrolla la revisione dopo aver aggiornato il catalogo. Se un salvataggio fallisce l'editor continua a mostrare le modifiche e consente di riprovare. In caso di conflitto «Conserva copia locale» crea un documento indipendente dalla versione sul disco e comprende gli allegati inseriti nella sessione. Se l'utente scrive ancora durante la copia, il foglio resta aperto con le modifiche successive. Gli allegati mancanti restano esplicitamente indisponibili.

[NotebookStore](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookStore.kt) confronta la revisione attesa con quella presente, verifica i blocchi riutilizzabili e pubblica il nuovo indice. Una ripetizione della stessa pubblicazione può essere riconosciuta dopo un errore di sincronizzazione della directory. Una modifica divergente non sovrascrive una versione più recente.

[PrivateZip](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/PrivateZip.kt) prepara gli esatti byte da aggiungere in un file temporaneo privato. Gli indirizzi della directory finale sono già calcolati rispetto al PN. Quando serve la sostituzione completa, il temporaneo contiene invece tutta la nuova revisione. La riscrittura controlla dimensioni, CRC e impronta degli oggetti conservati.

[PreparedSave](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/PreparedSave.kt) registra il metodo, le lunghezze e le impronte della base e dei dati preparati in un record da 120 byte legato al nome della destinazione. Il file e la directory vengono sincronizzati prima di modificare il documento. Se il processo si ferma, il catalogo riconosce anche la prima creazione ancora priva di destinazione. Verifica una pubblicazione già conclusa oppure prosegue dall'esatto prefisso presente. Una versione divergente o un registro danneggiato interrompono il recupero di quella nota. Restano leggibili le altre.

L'editor riconcilia una conferma incerta prima di pubblicare le modifiche seguenti. Le verifiche di recupero controllano il contenuto logico e la dimensione delle risorse, evitando la rilettura di ore di audio se cambia solo il titolo. I media sono verificati integralmente durante la copia o l'utilizzo. I temporanei dell'importazione vengono pubblicati come gruppo dopo preparazione e verifica.

**Limiti attuali.** Il registro riguarda le generazioni già preparate. Gli eventi ancora in memoria prima della scrittura del registro non sono recuperabili in caso di morte del processo. La cronologia di «Annulla» vive nella sessione e i vecchi blocchi fisici non sono una cronologia utente. Restano da chiudere il registro dei comandi, la storia durevole e la gestione delle capacità future. L'append richiede ZIP32, meno di 65.535 membri, directory fino a 16 MiB e spazio non riutilizzato sotto 64 MiB. Oltre le soglie può scattare la riscrittura completa. Vanno misurate le note vicine a questi limiti prima di introdurre la biblioteca reale.

## Una lezione aperta

La sessione riserva le identità della registrazione e della parte prima di aprire il microfono. La cattura di prova usa WAV mono PCM16 a 16 kHz, senza tagliare il silenzio. Solo i tratti e il testo confermati durante la cattura ricevono un riferimento. In pausa l'orologio non avanza. La [bozza privata](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/voice/WaveDrafts.kt) risiede nei dati dell'app fino alla pubblicazione del PN con la parte incorporata. Un riavvio può correggere le lunghezze del WAV sulla base dei campioni interi presenti. Il recupero conserva i file irriconoscibili. L'assenza di campioni non elimina gli appunti. Il pulsante di esportazione attende la fine della registrazione.

La registrazione usa il [servizio microfono Android](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone) avviato dall'app visibile con il permesso dedicato. L'accesso alle notifiche resta una scelta distinta secondo le [regole Android](https://developer.android.com/develop/ui/views/notifications/notification-permission). L'emulatore e i test con un microfono simulato non dimostrano continuità con schermo spento o dopo un'interruzione telefonica.

La [correzione delle parole](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/voice/TranscriptCorrections.kt) crea una versione indipendente. Sul testo circostante si spostano gli intervalli in unità UTF-16. La parte sostituita conserva un riferimento solo se l'attribuzione è univoca. Tempi e parlanti sono valutati separatamente. Una rinomina riguarda la coppia formata da identificatore della parte ed etichetta originale. La sessione controlla il peso della cronologia e la capienza del PN prima di accettare la correzione. Una modifica accettata si può annullare in un solo passo.

Lo stile di paragrafo può indicare una citazione e l'interlinea in percentuale (100, 115, 150 o 200). I valori di serie non aggiungono campi alle note precedenti. Il bordo di citazione è una decorazione del paragrafo. Non si aggiungono caratteri al testo per disegnarlo. Nella variante di sviluppo bisogna usare un lettore aggiornato per i paragrafi con questi nuovi attributi.

## Come si consegna

La [proiezione corrente](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/CurrentCopy.kt) ricostruisce le immagini in PNG con i soli pixel interni, genera un PDF di sole pagine visibili rasterizzate e rimappa le pagine ripetute. Nel PN le annotazioni restano vettoriali e distinte dallo sfondo. Il ritaglio viene applicato prima del ridimensionamento. Il WAV viene ricostruito e l'AAC supportato viene rimontato nel contenitore corrente. L'esportatore si ferma se manca una parte o se il formato non permette una copia pulita. Le versioni superate, le fonti originali Samsung, gli allegati rimossi e le code di lavoro restano fuori dalla consegna.

Per una selezione multipla, un file per nota è il comportamento di serie. Si può unire in PDF o PN. Nel secondo caso le note conservano identità distinte. L'app prepara una copia privata, ricontrolla le revisioni alla consegna e protegge da cambiamenti concorrenti sul documento. Un provider Android remoto può interrompersi durante l'ultima scrittura e non garantisce sostituzioni atomiche. Un risultato parziale rende riconoscibili le note da riprovare. La biblioteca interna rimane disponibile.

Una nota incompleta perché la conversione Samsung ha escluso un oggetto mantiene l'avviso. Il PN corrente non porta con sé il file Samsung. Conservare il file di partenza finché il confronto visivo non è terminato. Il messaggio di importazione deve restare comprensibile anche nella copia reimportata.

## Limiti di interoperabilità

- Il lettore v1 della release accetta solo v1. Quaderno importa v1 e gli ZIP storici su copie. Gli archivi incoerenti e gli audio dichiarati ma assenti richiedono recupero alla fonte. Una trascrizione rimasta senza parti dopo la loro eliminazione intenzionale può essere conservata.
- La ricerca locale legge titolo, tag, corpo, segnalibri e trascrizione in uso. L'indicizzazione di grandi biblioteche, OCR e ricerca nel testo PDF restano separate.
- La chiave di revisione è locale. La sincronizzazione tra dispositivi deve ancora distinguere revisioni indipendenti, cartelle protette e copie incomplete. Questo formato non cambia il server o il protocollo della release.
- Nessuna modifica della firma di rilascio, delle notifiche del companion di produzione o della posizione dei file esistenti è necessaria per provare la variante.

## Transazioni locali della voce

Quando il chiamante fornisce un proprietario e una configurazione, [NotebookTranscriptions](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookTranscriptions.kt) separa l'area della biblioteca per account e dispositivo. La biblioteca anonima della variante offline rimane indipendente. Questo isolamento non effettua l'accesso a un account e non trasferisce note esistenti.

Il [registro delle richieste](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/transcription/TranscriptionLedger.kt) conserva nel proprio percorso privato le operazioni preparate e gli stati della coda. La chiusura di una registrazione richiede la corrispondenza con la prenotazione precedente. Gli import rifiutano le bozze e richiedono un consenso per il lotto. Ogni registrazione importata ha un'identità indipendente. La scelta «Trascrivi tutto» su note già presenti rappresenta un'operazione esplicita separata.

Una generazione che conferma un lotto porta un identificatore casuale nell'indice privato. La ripresa verifica identificatore del lotto, nota, revisione, parte audio e autorizzazione. Il solo numero di revisione non prova che l'utente abbia chiesto una trascrizione. Un salvataggio successivo consuma la prova prima di sostituirla. La copia corrente e la replica omettono il marcatore. La coda locale non deve entrare nei backup. Il danneggiamento della coda lascia accessibili le note estranee e impedisce di sovrascrivere una prova ancora necessaria.

### Ripresa di una risposta locale o del PC

L'[integrazione della coda](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/TranscriptionWork.kt) registra il passaggio richiesto prima di restituirlo al chiamante. L'[accesso alla parte audio](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/TranscriptionPart.kt) verifica la risorsa per intero e ne consente una seconda lettura dallo stesso archivio. Questa soluzione legge due volte la parte ed evita una copia temporanea su disco. Le letture sono limitate alla parte richiesta e alla durata della chiamata. Il controllo di una risposta già accettata non dà accesso all'audio. Serve un solo processo responsabile dei lavori per biblioteca, con autorizzazioni e condizioni di esecuzione aggiornate.

Un risultato nuovo diventa una versione della registrazione. Se l'editor è aperto il chiamante deve trattenerlo e riprovare al termine. La pubblicazione ricontrolla la revisione del suono e la versione scelta dall'utente. La nota privata scrive insieme il testo e l'impronta di conferma, che lega proprietario, nota, generazione, passaggio, tentativo e contenuto. Solo dopo si conferma la coda. Se il processo si chiude fra le due scritture, la ripresa riconosce l'ultima versione già presente e lascia intatte le altre. La prova privata ha la stessa durata del marcatore di lotto e rimane esclusa dalla consegna.

La prova copre l'ordine delle operazioni su disco. La variante anonima non dispone ancora di associazione al PC, esecuzione dei modelli, notifiche di ripresa o conferma di ricezione dal companion. Non viene dichiarata una trascrizione in esecuzione quando il trasporto non esiste.

## Stampa

La nota prepara una copia temporanea nella cache privata con la resa chiara di [NotebookPrint](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/output/NotebookPrint.kt). L'app verifica la revisione in memoria e sul disco prima di mostrare l'anteprima. Per una conversione parziale richiede prima conferma. La scelta della destinazione avviene nell'interfaccia di Android tramite Fluid. La gestione del temporaneo segue il [ciclo di consegna di Android](https://developer.android.com/reference/android/print/PrintManager) e lo [stato del lavoro](https://developer.android.com/reference/android/print/PrintJobInfo).

La [pianificazione della memoria](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/output/PrintBudget.kt) esamina tutte le strisce prima del PDF. Con grafia troppo densa può riprodurre la sola parte grafica come immagine, mantenendo il testo digitato in un passaggio separato. La stampa e il PDF condividono la resa chiara. Il documento originale non viene modificato. Per Word le regioni successive dello stesso foglio riusano l'indice dell'inchiostro. Una sessione di esportazione riutilizza lo stesso PDF isolato finché nota e risorsa coincidono.

Le verifiche statiche hanno portato a tre accorgimenti di compatibilità. La stampa mantiene la [strategia semplice predefinita di StaticLayout](https://developer.android.com/reference/android/text/StaticLayout.Builder#setBreakStrategy(int)). I pacchetti audio usano i [flag del codec](https://developer.android.com/reference/android/media/MediaCodec#BUFFER_FLAG_KEY_FRAME) per la destinazione. La lettura dei metadati condivisa con le vecchie importazioni rilascia il lettore mediante [MediaMetadataRetriever.release](https://developer.android.com/reference/android/media/MediaMetadataRetriever#release()) anche sulle API precedenti a 29.

## Modifiche sul foglio

Il [trasferimento tramite appunti](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/text/NotebookClipboard.kt) avviene solo su comando. Il testo selezionato può conservare stili di carattere, colori, dimensione e posizione di apice o pedice. Non trasferisce gli identificatori di registrazione. Incolla assegna l’eventuale tempo della lezione in corso. Il taglio si ferma se la copia perderebbe gli stili di carattere. La lettura di contenuto misto segue le interfacce di [Android per gli appunti](https://developer.android.com/develop/ui/views/touch-and-input/copy-paste), [le immagini dalla tastiera](https://developer.android.com/reference/android/view/inputmethod/InputContentInfo) e [i permessi di trascinamento](https://developer.android.com/reference/android/view/DragAndDropPermissions).

La destinazione di una foto è la pagina attiva al comando. L'app rilascia il permesso temporaneo dopo la copia locale e conserva il temporaneo necessario fino alla conferma del salvataggio, anche al secondo tentativo. Cambiando pagina, le vecchie connessioni della tastiera vengono scollegate dalla vista riutilizzata. Un comando tardivo non può leggere la nuova selezione per tagliarla. Il [contratto Android del collegamento](https://developer.android.com/reference/android/view/inputmethod/InputConnectionWrapper#setTarget(android.view.inputmethod.InputConnection)) richiede una destinazione valida anche per la connessione ormai inattiva.

La [trasformazione del lazo](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/ink/SelectionEdits.kt) usa il centro comune delle figure ritagliate e dei tratti selezionati. Un ridimensionamento esplicito modifica anche gli spessori. Lo zoom lascia intatti i valori salvati. Il cambio di colore mantiene l'opacità. Una trasformazione che non entra nel foglio viene respinta. Durante il calcolo, Annulla cancella soltanto il lavoro in corso. Il cambio di selezione invalida la richiesta precedente.

## Controlli all'importazione

Un [PN corrente in ingresso](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/PreparedCurrent.kt) viene letto e verificato prima della pubblicazione. Se è presente una registrazione, il percorso Android confronta i dati del contenitore con la durata attesa. Una parte non confermata viene marcata con `needsReview`. Questa indicazione rimane privata, impedisce la riproduzione della parte, esclude l'intera registrazione da nuove richieste di trascrizione e sospende l'uscita in PN. Il resto della nota rimane recuperabile.

La [preparazione di audio autonomo](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/voiceexport/VoiceImport.kt) accetta i formati PCM WAV e AAC-LC M4A supportati dal proiettore. Rifiuta video, tracce multiple e montaggi ambigui. Il controllo della famiglia ISO BMFF considera anche marchi compatibili e intestazioni estese. Gli appunti del singolo lotto vengono pubblicati solo con la scelta di trascrizione pertinente. Anche un PN singolo con voce presenta la scelta quando è disponibile un motore autorizzato.

Una revoca di accesso dopo la pubblicazione può rinviare la conferma della coda. La biblioteca espone le note già pubblicate e conserva la prova privata della richiesta. L'interfaccia chiude la vecchia anteprima per evitare una seconda importazione.

### Compatibilità della riproduzione

Nei test AOSP API 26, il ritorno di `advance()` alla fine dell'AAC sintetico lasciava eseguire un'altra lettura dopo l'ultimo pacchetto. Il percorso [AAC](../../app/src/main/kotlin/dev/pampa/pampanotes/quaderno/voiceexport/AacMp4.kt) controlla anche la presenza della traccia indicata da [MediaExtractor](https://developer.android.com/reference/android/media/MediaExtractor#getSampleTrackIndex()) prima di leggere ogni pacchetto e confronta sempre conteggio, durata e tempi effettivi col contenitore. Il test di importazione confronta il segnale decodificato prima e dopo il passaggio in Notes e verifica che posizione e tracce accessorie restino fuori dalla consegna.
