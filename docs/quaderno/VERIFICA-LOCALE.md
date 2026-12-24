# Quaderno · prova della variante offline

[Stato](STATO.md) · [Piano di collaudo](PROVE.md) · [Formato dei documenti](PN-V2.md)

La prova riguarda il ramo separato `t3/notes-quaderno`. L'applicazione di sviluppo si chiama **Pampa Notes · Quaderno** e ha identificatore `dev.pampa.pampanotes.quaderno`. Può convivere con Notes. Ha una propria biblioteca, non adotta il database di Notes e non richiede un account. La variante non dichiara il permesso Internet. Il dispositivo può comunque offrire destinazioni esterne attraverso il selettore di file e il servizio di stampa, quando vengono scelti esplicitamente.

## Cosa provare per primo

1. Crea una cartella, entra, scegli la carta e crea una nota. Il foglio normale cresce in verticale. La modalità a pagine è separata. Il percorso sopra le note permette di risalire.
2. Scrivi un titolo. Dalla barra inferiore scegli la tastiera per scrivere dal margine. Inserisci un elenco, seleziona alcune parole e cambia stile. Usa Ctrl/Cmd+C, X e V per copiare, tagliare e incollare. Con Maiusc+V insieme a Ctrl o Cmd il testo adotta lo stile di destinazione. Prova **Trova nel testo** e le scorciatoie Ctrl/Cmd+F, Z, Maiusc+Z e Y. Tocca **Torna alla penna** mentre la tastiera suggerisce ancora l'ultima parola. Controlla che il foglio recuperi lo spazio occupato dalla tastiera e che, riaprendola, si possa continuare a scrivere nello stesso punto.
3. Scegli la stilografica. Su uno schermo privo di stilo attiva **Disegna col dito** nelle impostazioni dello strumento. Con le impostazioni iniziali il dito sposta il foglio e il pizzico cambia lo zoom. La barra consente di aprire la ruota anche senza tasto laterale.
4. Su un dispositivo compatibile, premi il tasto della penna e rilascialo sopra la carta per aprire o spostare la ruota. Se la punta tocca il foglio prima del rilascio, il gesto usa la gomma. Prova il filtro per il solo evidenziatore e il lazo. Tieni ferma la punta alla fine di una figura semplice.
5. Con la tastiera attiva metti il cursore fra due parole e incolla una foto. Scrivi una didascalia e traccia una freccia accanto. Aggiungi righe sopra la foto. La foto e la didascalia scendono, la freccia resta al suo posto. Tieni premuta la foto oppure apri **Opzioni della nota → Immagini sulla pagina** e scegli **Fissa sul foglio**. Aggiungi un'altra riga e verifica che la foto resti dov'è. Prova anche Annulla, il salvataggio e la riapertura di una copia PN.
6. Passa alla vista scura e torna alla chiara. Controlla che il testo e l'inchiostro neri e bianchi cambino solo sullo schermo. Le foto e i PDF di fondo conservano la resa normale. Apri **Stampa** e verifica l'anteprima in chiaro.
7. Torna nella biblioteca. Cambia la copertina, cerca una parola del corpo, chiudi l'app e riapri la stessa nota. La copertina non deve diventare una pagina.
8. Seleziona più note e usa **Altro → Salva come**. Di serie si crea un file per nota. Per PDF e PN prova anche **Unisci** e modifica l'ordine. In un PN unito i documenti rimangono distinti. Riapri la copia. In Word verifica che una parola si possa ancora correggere.

## Scrivere e leggere sul tablet

Con la tastiera attiva, nella prima fila restano gli strumenti di scrittura. Sotto trovi formattazione, elenchi e rientri. Lo stesso **Annulla** vale per penna e testo. In una finestra molto bassa la formattazione conserva la precedenza per lasciare visibile il cursore. Scorri ogni fila in orizzontale per raggiungere i comandi oltre il bordo.

- **Inserisci** apre le azioni per foto, immagine dagli appunti e nuova nota da PDF. In un documento a pagine puoi anche inserire una pagina. Le stesse azioni restano in **Opzioni della nota**.
- **Lettura** permette di scorrere e ingrandire senza lasciare tratti. Puoi usare ricerca e riascolto. La ricerca evidenzia la parola senza sostituire la selezione con cui scrivevi. **Torna a scrivere** ripristina lo strumento. Lettura non imposta un blocco di accesso.
- **Schermo intero** nasconde il titolo e le barre di sistema. In alto restano l’ascolto e l’uscita, con i controlli di una registrazione o riproduzione già in corso. Su uno schermo piccolo o sopra un PDF i comandi hanno uno spazio proprio. Puoi anche usare F11 ed Esc.
- Sul telefono **Schermo intero** e **Lettura** sono in **Opzioni della nota**. Nello stesso menu puoi aggiungere la nota ai preferiti e attivare il disegno col dito.

## Ultimi tratti dopo una chiusura imprevista

Con una nota di prova già salvata, traccia alcune righe. In **Diagnostica prestazioni** controlla **Dal tratto al registro** e **Dal comando al salvataggio**. La prima misura riguarda la sola grafia idonea. Attendi **Salvato** per sapere che il file PN è completo. Per una prova controllata di arresto usa il [banco dedicato](PROVA-PN.md#ripetizione-sugli-emulatori-dedicati).

Dopo un'interruzione Quaderno avvisa se ha recuperato gli ultimi tratti. Se la nota è cambiata, **Crea nota** conserva la grafia su fogli bianchi nella stessa cartella, lasciando intatta la nota aperta. **Non ora** rimanda la scelta alla prossima apertura. La protezione aggiuntiva delle singole pennate resta sospesa durante la registrazione, sulle note bloccate e per le modifiche miste in attesa di salvataggio.

## Incollare una tabella

1. Scrivi una voce con una casella spuntata, inserisci una tabella e scrivi una frase sotto. Seleziona le righe con la tabella e scegli **Taglia**. Incolla in fondo a una nota di prova. Riaprila e modifica una cella.
2. Incolla ancora e verifica che le due tabelle siano indipendenti. Con Ctrl o Cmd più Maiusc+V controlla che compaiano le celle come testo.
3. Tocca una tabella e poi una cella. I tasti **Riga** e **Colonna** aggiungono, spostano ed eliminano attorno a quella cella. Gira il tablet prima di **Applica**: la tabella resta aperta con quello che hai scritto.
3. Prova a tagliare un paragrafo con una foto che segue il testo. Il messaggio spiega perché la foto non può seguire il taglio. La frase, la foto e gli appunti precedenti devono restare intatti. Usa il lazo per copiare una foto come oggetto del foglio.

## Blocco della nota e appunti

Usa una nota di prova con testo, una foto e qualche tratto. Per provare l'impronta o il PIN serve un dispositivo su cui il blocco schermo sia già configurato.

1. Copia una frase, poi scegli **Blocca nota**. Dopo la conferma verifica che la frase non si possa più incollare. Torna in biblioteca e cerca una parola del testo. La nota deve restare senza anteprima e la ricerca deve escluderla.
2. Riapri la nota con l'impronta o il PIN. Copia una frase e passa alla schermata Home. Al rientro la nota deve essere coperta. Ripeti copiando nel frattempo un altro testo da un'altra app. Quella nuova copia deve restare disponibile.
3. Nella nota protetta usa il lazo per copiare e incollare un tratto. La selezione rimane nell'app. Dopo la chiusura della nota non deve essere possibile incollarla altrove.
4. In una nota libera seleziona insieme tratti e foto ritagliate. L'immagine per le altre app deve mostrare tutte le foto con i rispettivi ritagli. Se manca una foto, controlla l'avviso e verifica che non esca un'immagine incompleta.
5. Con una foto grande prova **Taglia** e, prima che finisca la copia, cambia selezione, ruota lo schermo oppure copia altro. Se il taglio viene annullato gli oggetti devono restare sulla pagina. Un taglio completato si annulla in un solo passo.

La rimozione riguarda la voce corrente degli appunti di sistema. Se Android ne impedisce l'accesso, Quaderno riprova al ritorno del focus. Le copie già incollate o conservate nella cronologia di altre app restano fuori dal controllo di Quaderno.

## Guida alla scrittura

Scrivi alcune lettere su una pagina bianca. Dopo il primo tratto verticale o la prima curva compare una riga sottile, che nasce dalla punta e si allarga fino ai bordi. Prova a scrivere una parola in corsivo con lettere alte e discendenti, aggiungi un accento e vai a capo. Quando inizi la riga nuova la guida resta dov'era finché non ne trova la base, poi scivola giù senza sparire. Con le animazioni spente nelle opzioni di sistema compare e si sposta di colpo. Il riconoscimento si basa sulla posizione dei tratti e può sbagliare con grafie molto irregolari o formule.

Nella barra in basso scegli **Guida alla scrittura**. Puoi regolare **Intensità**, scegliere **Lasciala visibile nelle pause** o spegnere **Mostra la riga**. La scelta vale sul dispositivo. Quando sollevi la penna, di serie la riga si attenua dopo poco più di tre secondi. Il riferimento si conserva per riprendere la stessa riga. Per verificare che sia un aiuto temporaneo, prova anche lo zoom, Annulla, la riapertura del PN e la stampa.

## Ripasso con il nastro

1. Scegli **Nastro** nella barra della penna e trascina sopra una risposta. Un secondo tocco sullo strumento apre il pannello: anteprima, i tre spessori (**sottile**, **medio**, **spesso**: mezza riga, tre quarti, una riga abbondante), **Raddrizza le righe** e **Adatta spessore al testo**. Acceso, quest'ultimo assottiglia il nastro fino all'altezza del testo digitato o scritto a mano sotto la striscia, centrandolo, senza mai superare lo spessore scelto; dove sotto non c'è testo, o la striscia è inclinata o passa su più righe, resta lo spessore scelto. Nelle schede **Colore** e **Schema** scegli una tinta pastello o un motivo; il primo nastro è giallo pastello. Spegni **Raddrizza le righe** per seguire un contorno a mano libera.
2. Tocca la copertura con un dito per leggere: il nastro sfuma in una velatura chiara con un contorno morbido, sotto il contenuto. Toccala ancora per ricoprire. Con **Nastro** selezionato puoi fare lo stesso con la punta. Se stai usando la tastiera o il disegno col dito, seleziona prima **Nastro**. Se ne hai sovrapposti due, il primo tocco solleva quello sopra e il secondo scopre la risposta.
3. Dal pannello puoi scegliere **Scopri il prossimo**, **Scopri tutti** o **Ricopri tutti**. Lo stato di ripasso vale per la pagina aperta. Al cambio pagina le risposte tornano coperte. Scoprire una risposta lascia invariata la cronologia.
4. **Rimuovi tutto il nastro**, in fondo al pannello, toglie i nastri della pagina dopo una conferma e si annulla con un unico passo. Per togliere un nastro solo, scegli **Gomma → Solo nastro**. Con entrambi i filtri attivi si rimuovono nastri ed evidenziazioni. Il comando in fondo cancella solo dalla pagina corrente, chiede conferma e si annulla con un unico passo. Il lazo ha un filtro separato per i nastri.

**Il nastro è un aiuto allo studio.** Nel PN rimane un oggetto modificabile. La miniatura, il PDF e il documento Word sono prodotti con le risposte coperte anche se le hai scoperte per ripassare. In questi file il testo sottostante può ancora essere letto, copiato o recuperato. In Word, dopo una modifica, il testo può scorrere sotto le coperture ancorate alla pagina. Per escludere davvero un contenuto da una copia occorre rimuoverlo prima di esportare.

## Paragrafi e tag

Con la tastiera attiva seleziona una frase e apri **¶ Paragrafo**. Prova **Citazione** e un'interlinea singola, 1,15, 1,5 o doppia. Puoi usare gli stessi comandi anche con gli elenchi. Aggiungendo una foto fra due righe, lo spazio dell'immagine rimane distinto dall'interlinea del testo. Riprova in PDF e in Word.

In **Opzioni della nota → Tag** inserisci un nome e premi **Aggiungi** o Invio. Ripeti per gli altri tag. Puoi rimuoverli singolarmente e usare **Annulla** e **Ripristina** sul foglio. Chiudendo il pannello si perde solo il tag ancora da confermare. In biblioteca cerca anche una parte del nome, per esempio «elettricita» per «Elettricità».

## Impostazioni provvisorie

La prima penna è la stilografica nera. La gomma inizialmente cancella il tratto intero. Il lazo libero include anche gli elementi che attraversano il bordo. Queste opzioni si possono cambiare.

## Cercare nelle lezioni lunghe

Cerca in biblioteca una frase che compare solo verso la fine della lezione. Riprova senza accento. Verifica sia i risultati scritti sia quelli nelle trascrizioni. Per cercare in una nota fissata, applica il filtro **Preferiti**. La ricerca della grafia resta esclusa.

L'avviso «La ricerca copre solo parte dei contenuti» può comparire durante la lettura dei PDF o quando il testo della nota supera lo spazio previsto dall'indice. I risultati già trovati restano disponibili. Per controllare il testo digitato della nota intera usa **Trova** nell'editor.

Se la parola è in una tabella, tocca il risultato. Il foglio porta in vista la cella e indica riga e colonna. Se il testo risulta tagliato può apparire il solo contorno della cella. In una trascrizione si apre direttamente la sezione del passaggio trovato. Per ascoltarlo tocca un collegamento audio. Se eri in **Lettura** e hai usato **Cerca in tutte le note**, il risultato si apre in Lettura.

Per una dispensa PDF puoi cercare anche nelle ultime pagine. Il risultato apre la pagina nella nota e indica il punto trovato. Se il libro è cambiato, ripeti la ricerca. Un PDF composto di sole scansioni richiede uno strato di testo per trovare le parole.

## Novità nelle pagine e nella biblioteca

- Dopo una ricerca filtrata, **Seleziona tutto** comprende le note dei risultati mostrati. Una nota trovata in più sezioni conta una volta. Per ripartire da una ricerca senza filtri, usa **Cerca in tutte le note** dall’editor.
- Per cambiare nome, posizione o carta di una cartella senza entrarci, tieni premuta la sua tessera. Nell’editor, la scheda **In questa cartella** permette di scorrere tutte le altre note della cartella.
- In Home seleziona un mese per gestire le note in gruppo. **Altro → Recenti** attraversa le cartelle. Alla riapertura di una nota si ritrovano pagina, posizione e zoom. La memoria di lettura locale conserva fino a 48 posizioni.
- Dall'elenco pagine scegli **Duplica questa pagina**. Seleziona un gruppo di tratti o foto col lazo per copiarlo o spostarlo su un'altra pagina. La destinazione si sceglie esplicitamente. La copia non riceve i tempi del gesto originale. Il comando Annulla comprende entrambi i fogli.
- Con la penna attiva, **Opzioni della nota → Incolla immagine** colloca la foto al centro della zona visibile. Una foto trascinata sul foglio resta nel punto di rilascio. Per spostare foto e freccia insieme usa il lazo. Una trasformazione manuale del gruppo fissa la foto. Il comando Annulla riporta entrambi gli elementi alla posizione precedente.
- Da **Opzioni della nota → Nuova nota da PDF** scegli il file. L'app attende il salvataggio del foglio prima di aprire il selettore. La nuova nota nasce nella stessa cartella. Se intanto registri o hai continuato a scrivere, rimani sul foglio corrente. Se il lettore PDF non riesce ad avviarsi, **Riprova** riusa il file selezionato finché la richiesta è aperta.
- **Trova nel testo** legge anche le tabelle e trova le parole con e senza accenti: «papa» mostra anche «papà». Per una cella il pannello dice riga e colonna, e **Mostra sul foglio** la mette in evidenza. **Sostituisci tutti** cambia solo le parole scritte come le hai chieste e lascia le tabelle come sono: una cella si cambia aprendo la tabella.
- Puoi consultare anche una frase che attraversa una tabella o lo spazio riservato a una foto. Per proteggere il contenuto, le sostituzioni restano disponibili sulle altre occorrenze, una alla volta. Restringi la ricerca alle parole prima o dopo il blocco per usare **Sostituisci tutti**. Un solo **Annulla** ripristina le parole su tutte le pagine coinvolte.
- Apri **Trova nel testo** e scegli **PDF**. Con **Mostra sul foglio** puoi raggiungere una corrispondenza. Il testo del PDF è consultabile, senza sostituzione. Usa **Consulta questa pagina PDF** per selezionarlo, copiarlo, sfogliare l'indice e seguire i rimandi interni disponibili. Un PDF composto solo da scansioni può non avere testo selezionabile. Un PN ripulito conserva lo sfondo rasterizzato e le annotazioni, senza il testo nascosto del PDF originale.
- Toccando un tratto o una parola collegati alla voce ascolti anche i due secondi precedenti, entro i limiti della stessa parte. Nel pannello **Registrazioni** regola l'anticipo tra zero e dieci secondi. I segnalibri espliciti mantengono il proprio punto di partenza. Quando più passaggi sovrapposti ricadono nello stesso secondo della stessa parte, il menu mostra anche i millisecondi.
- L’ascolto continua a schermo spento e mentre usi un’altra app. Dalla notifica, dalla schermata di blocco o dalle cuffie metti in pausa, riparti e salti di dieci secondi. Un messaggio o una chiamata lo fermano solo finché durano. La voce di una nota protetta tace appena la nota si copre. Mentre registri non puoi riascoltare: la voce vecchia finirebbe nel microfono.
- **Sposta in un’altra nota** mostra la cartella e la data di ogni nota, e con molte note un campo di ricerca. Gli appunti restano dove sono, ma non sono più collegati alla voce.

## Importazione

Con più file il selettore prepara un gruppo temporaneo. Il riepilogo distingue numero di file, numero di note, conversioni da controllare e file esclusi. La conferma rende disponibili insieme le copie approvate. Annulla scarta il gruppo temporaneo. Una nota già esistente non viene sostituita. Un PN o un'immagine singoli possono essere aperti direttamente come copia. Le conversioni Samsung e dei formati precedenti richiedono una verifica.

Se selezioni di nuovo esattamente lo stesso file Samsung, controlla anche il cestino. La nota già importata rimane com'è, comprese le modifiche locali. Per ottenerne una seconda usa **Duplica**. Se una parte della biblioteca è illeggibile e la verifica non è possibile, il file si può selezionare singolarmente e confermare con **Crea comunque una copia**. Per una nuova esportazione Samsung resta disponibile anche l'importazione come nota distinta.

### Confrontare due esportazioni Samsung

1. Apri la cartella della nota precedente. Da **Importa** scegli solo il nuovo file Samsung. Tocca **Confronta con una nota**, poi indica la copia che avevi già importato.
2. Verifica le modifiche rilevate nel nuovo file e quelle fatte in Pampa. I numeri delle pagine partono da uno. Se, per esempio, hai disegnato in Pampa e poi hai cambiato il testo in Samsung, puoi ritrovare entrambe le modifiche.
3. Quando la combinazione è possibile, **Crea copia aggiornata** crea una seconda nota nella stessa cartella. La precedente resta intatta. Questa operazione non ordina la trascrizione delle registrazioni. Per abbandonare il confronto e tornare alla scelta iniziale usa **Indietro**.

La prova richiede la [stessa sequenza di pagine](CAMPIONI.md#confrontare-una-nuova-esportazione), la fonte privata disponibile e modifiche compatibili. Se non è possibile unire le versioni, conserva le note separate. Prima di scegliere la copia da usare controlla anche la posizione della grafia rispetto alle righe e alle figure.

Per una verifica reale della fedeltà Samsung servono i [riferimenti mancanti](CAMPIONI.md). In particolare, non affidarsi alla conversione di S18 come unica copia delle cinque figure. Il PN di «Salva come» elimina la fonte Samsung privata. L'app non ricostruisce da una copia ripulita le parti che non sono state esportate.

### Verificare che un PN sia una copia autonoma

1. In una biblioteca di prova crea «Ottica» e scrivi «Luce e onde». Con **Salva come** scegli File Pampa Notes e salvalo in Download. Chiudi la nota.
2. Trasferisci il solo file esportato nella cartella Download di un'altra installazione di prova. Per questa verifica i due archivi privati dell'app rimangono separati.
3. Nella seconda biblioteca scegli **Altro → Importa**, apri il PN e aggiungi « e lenti». Torna alla cartella, riapri la nota e controlla che mostri «Luce e onde e lenti».
4. Verifica che il file ricevuto conservi il testo di partenza e che le altre note siano rimaste al loro posto. Il [riscontro del 12 dicembre](STATO.md#registro-sintetico) include anche il controllo dell'impronta.

Durante la prova sull'emulatore Android 11, la copia esterna fatta dal banco di prova era già visibile nel selettore mentre il sistema la considerava ancora in scrittura. La scansione del solo file di prova ha registrato la dimensione corretta e concluso l'operazione. Questa fase riguarda la preparazione del test. L'app legge il file scelto tramite il selettore Android.

## Lezioni

L'icona microfono apre le registrazioni. L'accesso al microfono è richiesto solo per iniziarne una. Durante una cattura alterna parole, penna, pausa e segnalibro. Al termine apri una parte, tocca un passaggio collegato e prova **Segui** e il cambio di velocità. I riferimenti sono ai tempi della parte originale.

Per aggiungere una registrazione esterna puoi scegliere un WAV PCM o un M4A AAC-LC a traccia singola. Si crea una nota con la voce e un foglio libero. In un PN con durata o formato non verificabili si possono conservare gli appunti e i file in privato. Una parte segnalata impedisce la consegna in PN finché rimane nella nota. Il PDF e Word non richiedono quella traccia.

La macchina di prova usa dati sintetici. Nessuna registrazione personale è stata ascoltata o inviata. La variante anonima non ha un PC associato o un motore di trascrizione autorizzato. L'interruttore per il lotto e il comando «Trascrivi tutto» sono condizionati alla disponibilità di una configurazione. Il registro e i comandi sono esercitati con configurazioni di prova, senza lanciare modelli reali.

Nella configurazione di prova autorizzata, **Trascrivi tutto** è nel pannello delle registrazioni e in **Altro** sulla selezione o nella cartella corrente. Selezionare un mese permette di restringere l'operazione. Le sottocartelle restano escluse. Prima di accodare, controlla il numero di registrazioni e la destinazione. Le registrazioni già trascritte e quelle da verificare rimangono distinte. Aggiornare lo stato, riprovare gli errori compatibili o annullare una coda richiede un'azione esplicita. Cambiando nota o preferenze tra riepilogo e conferma occorre verificare di nuovo il lotto.

Quando una replica dichiara che una foto o uno sfondo PDF è ancora in attesa, il foglio e la miniatura possono comunque mostrare il testo e l'inchiostro. La voce in attesa non interrompe la riproduzione di una parte valida. Le prove tra emulatori sono descritte nel [registro dello scambio](SYNC.md#10-ricezione-dopo-una-scrittura-interrotta).

### Controllare il grafico durante il ritaglio

Apri una registrazione M4A di almeno dieci minuti e scegli il ritaglio. Puoi regolare gli estremi anche mentre Quaderno legge l’audio.

- **Anteprima stimata** indica che le barre più chiare derivano da brevi campioni presi in diversi punti. Un suono breve può cadere fra due campioni. Ascolta il punto prima di decidere il taglio.
- **Forma d’onda parziale** indica che la lettura sta proseguendo. Il grafico può cambiare fino a quando scompare l’avviso. Se un tratto è ancora vuoto, non è ancora stato misurato.
- Ripeti la prova chiudendo il ritaglio prima della fine e riaprendolo. Il grafico della registrazione precedente non deve ricomparire e gli estremi già salvati devono restare gli stessi.

### Riascoltare una parola della trascrizione

Tocca il microfono, poi **Trascrizione**. Se la versione corrente contiene tempi utilizzabili, le parole sottolineate portano al passaggio corrispondente. Vale lo stesso anticipo dei tocchi sul foglio, due secondi di serie. Puoi regolarlo da zero a dieci secondi nel pannello delle registrazioni. Se ci sono più punti possibili, scegli quello da ascoltare. Le parti in attesa o da verificare non avviano il lettore.

**Punti di ascolto del brano** offre gli stessi salti con pulsanti navigabili da tastiera. Con **Seleziona testo** puoi leggere senza attivare i collegamenti e usare **Copia brano** per il testo visualizzato. Se i punti sono molto fitti, questo brano da copiare può riunire più schermate di riascolto.

### Correggere una trascrizione esistente

1. Apri una copia di prova con una trascrizione e tocca il microfono. In **Gestisci registrazione** scegli la versione corrente e **Correggi trascrizione**.
2. Cerca una parola, apri il brano e correggila. Con **Crea versione** la correzione diventa corrente. La versione di partenza rimane disponibile. **Annulla** e **Ripristina** funzionano come per la scrittura sul foglio.
3. Se la trascrizione distingue i parlanti, prova **Rinomina voce**. Controlla la parte della registrazione e il numero di interventi prima di confermare. Uno stesso nome in un'altra parte resta invariato.
4. Per tornare alla versione precedente apri **Gestisci registrazione**, selezionala e scegli **Usa questa versione**. Con **Salva come** si consegna la sola versione corrente.

Puoi ruotare lo schermo durante una correzione. La bozza resta nella memoria dell'editor e va confermata prima di chiudere l'app. Android può terminarne il processo e in quel caso il testo della bozza andrebbe perso.

## Come ripetere i controlli in sviluppo

- Su questa VM le build passano per `gradle-slots`. Per la variante usare `:app:assembleQuaderno`. Per l'APK dei test aggiungere `-PquadernoInstrumented=true :app:assembleQuadernoAndroidTest`. Il parametro cambia il bersaglio dei test nella sola invocazione.
- Le suite JVM sono `:core:testDebugUnitTest` e `:app:testDebugUnitTest`. Le classi della nuova app hanno prefisso `dev.pampa.pampanotes.quaderno` e quelle del modello `dev.pampa.pampanotes.core.quaderno`.
- Limitare il runner Android della variante al package `dev.pampa.pampanotes.quaderno`. Il percorso verificato usa due emulatori privati AOSP, Android 8.0 (API 26) e Android 11 (API 30), con contenuti sintetici. Le prove con eventi di stilo simulati non attestano gli eventi prodotti dal tasto fisico o i tempi di uno schermo a 120 Hz.
- Gli archivi privati richiedono un ambiente di verifica autorizzato e le variabili `PAMPA_SDOCX_SAMPLES` e facoltativamente `PAMPA_SDOCX_SAMPLE_GLOB`. Non inserire nella CI dati o percorsi personali. Senza questi parametri le prove private vengono saltate.
- Le misure pesanti sui file sintetici sono attivate con `PAMPA_QUADERNO_STRESS=1`. Comprendono un'ora di campioni audio, un allegato da 1 GiB e un lotto con 300 MiB di trascrizioni. I [risultati sul PN](PROVA-PN.md) distinguono crescita del file e I/O della JVM.
- L'interoperabilità del relay storico è un controllo separato e facoltativo di Notes. Usa solo il server locale di prova già presente nel repository. Non rappresenta il canale media di Quaderno.

## Ripristino

Per tornare a usare Notes basta aprire l'app della release. Nessuna migrazione o importazione è automatica. Prima di rimuovere la variante di prova, tenere presente che la disinstallazione cancella la sua biblioteca privata. «Salva come» permette di recuperare soltanto la versione corrente. La cronologia privata e gli originali esclusi richiedono una vera copia interna di backup. L'[esperimento di recupero](SYNC.md#8-recupero-da-una-sola-copia-simulata) usa archivi sintetici e non attiva alcun backup della variante sul PC. Usa copie per le prove.

## Aria nella prova offline

L'icona di Aria apre il pannello al margine su una finestra orizzontale larga almeno 840 dp, oppure un foglio dal basso regolabile. Dalla biblioteca si può cercare per titolo, tag e parole digitate e aprire il risultato. Dalla selezione di una o più note si può esaminare il contesto proposto.

Le schede «Riassunto» e «Grammatica» mostrano l'anteprima locale del testo digitato. «Domanda» indica le zone visive pertinenti e consente di escluderle. Una selezione di testo restringe gli estratti. Il lazo circoscrive le figure ai soli oggetti selezionati. Le trascrizioni non partecipano alla ricerca o all'anteprima di Aria. Una volta chiuso il pannello si torna alla nota, senza aver inviato il contenuto o applicato modifiche.

## Distinguere gli APK prima del collaudo

Lo [strumento locale di verifica](../../tools/quaderno/check_offline_apk.py) usa gli Android SDK Build Tools. Legge il manifesto compilato, controlla il profilo offline, la firma e l'allineamento ZIP, poi restituisce SHA-256. La firma dimostra l'integrità dell'APK firmato. Per distinguere l'artefatto preciso confrontare l'impronta con quella della build attesa. Lo strumento non usa ADB.

```sh
python3 -I tools/quaderno/check_offline_apk.py app/build/outputs/apk/quaderno/app-quaderno.apk
python3 -I engine/tools/allineamento-16kb.py app/build/outputs/apk/quaderno/app-quaderno.apk
```

Per una cartella diversa da quella definita da `ANDROID_HOME` si può passare `--build-tools` seguito dal percorso della versione installata. Il controllo si riferisce alla variante offline attuale. Se verrà aggiunto un canale di rete, le aspettative sui permessi andranno riviste insieme al protocollo.

Le seguenti impronte SHA-256 identificano soltanto i file verificati il 12 dicembre sul codice `b7eebbf`. Una nuova compilazione può produrre impronte diverse. Per usare l'app serve soltanto il primo APK.

| File | SHA-256 |
|---|---|
| `app-quaderno.apk` | `716fb1ef8cbcdd1956555473276c8a4faa5b51f09d8da5695cd6ae830d86d76b` |
| `app-quaderno-androidTest.apk` | `71acf644334ce27150cd8f0c2f74010596b0af7a0dab20feb959a416f4028c56` |
