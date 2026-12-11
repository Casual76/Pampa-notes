# Il documento Pampa e il salvataggio

[Piano](../../PIANO-QUADERNO.md) · [Base verificata](BASE.md) · [Formato v1](../../PN_FORMAT.md) · [Sync](SYNC.md)

**Decisione di prodotto:** tutto resta nei dati dell'app. L'utente non deve scegliere una cartella, gestire allegati o ricordarsi di esportare. Da una o più note selezionate, «Salva come → File Pampa Notes (.pn)» produce una copia. Samsung è una fonte, mai il formato delle nuove note.

**Due prove distinte.** Da «Salva come» apro il solo `.pn` su un'installazione pulita senza rete. Modifico un tratto e una parola, ma non posso recuperare testo cancellato, versioni superate o pixel precedentemente ritagliati. Invece dal backup ripristino anche la storia conservata, le alternative di trascrizione e gli originali necessari per rifare il ritaglio. Entrambe le prove devono funzionare senza il vecchio database o Samsung Notes. Un solo formato, due scopi espliciti, nessuna dipendenza dagli archivi Samsung per aprire il foglio.

Il nome **PN v2** indica una proposta di estensione del formato 1, non una nuova versione dell'app già deliberata. La specifica binaria va fissata solo dopo le prove di scrittura, recupero e dimensione.

## 1. Un contenuto, più usi

| Parte | Responsabilità | Regola |
|---|---|---|
| Documento nativo | Stato della nota, identità, ordine, geometria, stili, fonti, audio e legami temporali | Una sola fonte di verità. Niente copie autorevoli in Markdown, HTML, stato Compose o cache. |
| File privato per nota | Un `.pn` corrente nei dati dell'app; ultima generazione leggibile e nuove operazioni protette fino al consolidamento | Mai obbligare l'utente a fare «Salva come» per non perdere le modifiche. |
| Biblioteca locale | Ricerca, percorsi, ordine, miniature, note recenti, posizione di lettura | Le viste derivate dalle note si ricostruiscono; preservare a parte anche cartelle vuote, preferenze e operazioni che riguardano più note. |
| Lavori del dispositivo | Registrazione in corso, trasferimenti, trascrizioni pendenti, ricevute, politiche dell'account | Stato durevole separato, non esportato come contenuto. Non ripetere una spesa o un invio dopo il ripristino. |
| Copia esportata | Nuovo documento autonomo dell'ultima versione modificabile; una o più note, solo riferimenti necessari | Generare da ciò che serve oggi. Non copiare il file di lavoro e tentare di cancellare qualcosa alla fine. |
| Sincronizzazione | Revisioni e oggetti necessari per ricostruire la stessa nota su un altro dispositivo | Non trasferisce lo ZIP intero al server: conterrebbe anche audio e immagini. |

Gli effetti visibili di una modifica devono coincidere in editor, anteprima, «Salva come», ricerca, Aria e sincronizzazione. Una parola non vive due volte perché ha una rappresentazione testuale e una resa su pagina. Un file può essere referenziato cinque volte senza occupare cinque volte lo spazio nel pacchetto.

## 2. Modello indipendente dalle librerie Android

| Elemento | Dati minimi proposti | Perché servono |
|---|---|---|
| Nota | ID stabile, titolo, date, lingua, cartella e antenati, tag, preferito, copertina di catalogo (ID e versione) o anteprima automatica, revisione, genitori e capacità richieste | Rinomina e spostamento non cambiano l'identità. Una copia indipendente rimappa anche i riferimenti interni. |
| Sezione | ID, ordine, tipo continuo o a pagine, carta, larghezza, margini, regole di flusso | Una nota continua può contenere pagine PDF senza convertirle in foto o riscalare la parte già scritta. |
| Superficie | ID, misure logiche, estensione, eventuale fonte e indice PDF, area utile, rotazione e trasformazione | Il numero di pagina è una conseguenza dell'ordine. Un segno rimane sulla sua pagina dopo inserimento o riordino. |
| Testo | Sequenza di paragrafi con ID, testo esatto, stili carattere/paragrafo, elementi in linea, interruzioni e collegamenti | Corpo dal margine, non caselle libere. Stili multipli sullo stesso intervallo. Bianco, a capo e segnaposto hanno valore. |
| Oggetto | ID globale stabile, superficie, posizione, geometria locale, trasformazione, ordine di disegno, gruppo, blocco e provenienza | Lazo, ridimensionamento, rotazione, copia, modifica concorrente. Ordine deterministico anche quando due oggetti compaiono offline. |
| Tratto | ID, famiglia/parametri/versione del pennello, spessore in unità foglio, colore reale, opacità, strumento, campioni, eventuale forma e origine | Riprodurre il segno con uno stile preciso. I profili futuri non devono cambiare le note già scritte. |
| Campioni | X e Y, tempo relativo, pressione, inclinazione, orientamento, presenza dei canali e loro convenzione | Zero reale ≠ dato assente. Distinguere input misurato, sintetico e importato. I punti predetti per la latenza non vengono registrati. |
| Occorrenza immagine | Asset, rettangolo sorgente, orientamento, maschera/ritaglio, trasformazione, eventuale ancora nel testo | Lo stesso originale con due ritagli ha due identità di visualizzazione. L'originale non cambia. |
| Audio e trascrizioni | Sessioni, parti, origine e precisione, durata del contenuto, versioni e relazioni, voci, segnalibri, segmenti, parole e provenienza | Conservare il grafo v1, non soltanto il testo mostrato o l'ultima trascrizione. |
| Collegamento nel tempo | ID della parte, intervallo locale, elemento o intervallo di testo persistente, origine e affidabilità | Si può riascoltare anche dopo uno spostamento. L'ora della nota non è un tempo audio. |
| Risorsa | Tipo, byte e impronta, MIME, originale o derivato, stato di inclusione, dimensioni intrinseche e riferimenti | L'oggetto sul foglio sopravvive quando i byte non sono su questo dispositivo. Un'anteprima non sostituisce un originale. |
| Importazione | ID della fonte, revisione, corrispondenze con elementi sorgente, parte recuperata o resa consultabile, avvisi | Riprova e aggiornamento senza duplicare immagini, coprire note locali o dipendere dal parser Samsung a ogni apertura. |

**Coordinate.** Adottare unità logiche stabili e una trasformazione esplicita da ogni sorgente. Per i PDF preservare origine, box di pagina, scala e rotazione; per Samsung tenere distinte le misure di documento e di pagina. Vista e hit test usano la stessa matrice e la sua inversa. **La larghezza del tratto in unità del foglio è indipendente dallo zoom e dalla densità del dispositivo**: convertire punti e spessore dal documento verso lo schermo, non ricavare lo spessore della penna dividendo un numero fisso di pixel per lo zoom. Una superficie continua si indicizza per fasce, ma un tratto non appartiene alla fascia in cui capita la sua punta iniziale.

**Testo.** Conservare caratteri e stili strutturati, non una stringa arricchita con marcatori. Definire unità degli offset, verso agli estremi di una selezione, regole d'inserimento e gestione di coppie surrogate, segni combinanti, emoji e scritture RTL. Proposta: offset UTF-16 locali per interoperare con Android e Samsung, con operazioni ai confini dei grafemi e identità stabili di paragrafo/intervallo per i legami persistenti. Un indice numerico da solo non è un'ancora durevole. Eventuali sostituzioni di font non autorizzano lo spostamento dei tratti.

**Impaginazione riproducibile.** Il testo deve partire e andare a capo allo stesso modo tra tablet, telefono e PDF a parità di contenuto. Non basta fissare la penna: basta una riga di testo in più per coprire un'espressione. Definire per versione del documento larghezza utile, unità tipografiche, metriche dei caratteri disponibili, interlinee, rientri, tabulazioni, sillabazione, regole di fine riga e passaggio di pagina. Preferire famiglie distribuibili con metriche note e ripiego dichiarato per glifi assenti. Verificare le licenze prima di distribuire o incorporare font. Non affidare il layout della carta alle preferenze del sistema; ingrandire interfaccia e lettura accessibile senza cambiare la pagina salvata.

Su una stessa revisione confrontare interruzioni, linee di base e posizioni di controllo. Valutare la conservazione di interruzioni e geometrie di riferimento per i passaggi non modificati. Se un carattere manca, renderlo esplicito, non riscrivere gli stili per effetto della sostituzione. Per una zona Samsung non riproducibile con affidabilità preferire la resa verificata. Dopo una modifica intenzionale il testo può rifluire, mai trascinare l'inchiostro.

**Penna.** Mantenere distinte la geometria acquisita e la trasformazione della selezione. Una forma regolarizzata conserva il tratto sorgente e la relazione temporale. Per una gomma a zona servono legami tra ogni frammento superstite e il tratto di origine, compresa la porzione temporale corrispondente. Non duplicare la geometria per ogni fotogramma. Le estensioni al formato FINK sono una possibilità di implementazione, non un vincolo imposto al dominio.

## 3. Evoluzione del contenitore

Ripartire dal contratto ZIP/ZIP64 esistente: identificazione dal contenuto, MIME `application/vnd.pampa.notes`, `pampa-note.json`, blocchi `records/…jsonl` e oggetti `blobs/<sha256>`. V1 è rigoroso: non aggiungere campi, record o file fuori specifica a un documento che dichiara versione 1.

**Candidato da misurare:**

- Manifesto piccolo con versione, scopo (privato o copia corrente), generazione, riferimenti ai gruppi e relativi conteggi, capacità obbligatorie/opzionali, integrità e dichiarazione del contenuto mancante. Nella copia esportata aggiungere lo scopo della selezione, non l'identità dell'account.
- Estendere i tipi v1 con sezioni, superfici, blocchi di testo, stili, posizionamenti, tratti a gruppi, ancore e risorse. Ordinamento e regole delle dipendenze documentati. Niente array dell'intero semestre deserializzato per trovare una riga.
- Geometria in blocchi binari versionati, indipendenti dalla classe di runtime del renderer. Coordinate relative alla zona con precisione verificata, indici spaziali derivabili, stili condivisi, canali facoltativi. Evitare sia un file ZIP per ogni punto sia un blocco unico di milioni di campioni. Misurare lettura casuale e costo di modifica di un solo tratto. Un tratto segmentato per trasporto resta un'entità sola.
- Nel documento privato: audio, PDF, immagini, originali importati e dati testuali grandi in oggetti per contenuto. Non ricodificare gli originali privati. Considerare memorizzazione senza ricompressione per media già compressi per consentire lettura per intervallo; provare player e PDFium con accesso casuale e ripiego su copia privata temporanea verificata. Non assumere che un flusso ZIP compresso sia ricercabile.
- Distinguere byte presenti e verificati, attesi ma non disponibili, fonte nata senza file (es. incolla), derivato rigenerabile e contenuto irrisolto. Uno stato di download in corso non fa parte della semantica trasferita. Nessun contenuto sconosciuto viene reinterpretato come penna normale.
- Versione obbligatoria ignota: non sovrascrivere. Sola lettura se esiste una resa dichiarata e fidata, altrimenti messaggio di aggiornamento. Conservazione di estensioni facoltative solo se previste dalla specifica, delimitate e verificabili; mai copiare alla cieca voci estranee.
- Riprendere gli attuali vincoli di percorsi, conflitti tra nomi, CRC, byte effettivi, impronte, conteggi, riferimenti, cicli, tempi, cancellazione e quote. Il limite v1 di 1 MiB per record non è un invito ad aumentare il limite globale per un foglio lungo. Fissare i limiti v2 dopo prove su dispositivo e su file sintetici, compresa la memoria cumulativa.

### Due scopi sotto la stessa estensione, non due formati divergenti

**Deciso da Alessio:** il documento completo serve solo all'app e al backup. «Salva come → File Pampa Notes» e la condivisione PN producono **soltanto l'ultima versione modificabile, ripulita**. Nessuna opzione «includi tutto» nascosta tra le esportazioni. Dichiarare lo scopo nel manifesto e usare lo stesso lettore, gli stessi tipi e le stesse regole geometriche. Un nuovo client non tratta automaticamente un file esterno come backup affidabile.

| Contenuto | Dati privati e backup completo | Salva come / condivisione PN |
|---|---|---|
| Testo, stili, tratti e forme | Stato corrente, storia conservata, provenienza e legami necessari | Solo ciò che è rimasto, modificabile. Per gomma parziale, soltanto i frammenti visibili, senza punti cancellati o tratto di provenienza nascosto. |
| Foto ritagliate o riutilizzate | Originale e trasformazioni reversibili | Nuovo asset ridotto alla porzione scelta, posizione e qualità conservate; eliminare anche dati sotto la trasparenza, miniature e metadati superflui. Si può spostare o ritagliare ancora, non recuperare la parte esclusa. |
| Samsung e vecchio Markdown | Originale privato se conservato per reimport o recupero | Niente `.sdocx` di provenienza né vecchio corpo Markdown. Includere solo oggetti correnti o resa fedele necessaria. |
| PDF e altri fondali | Fonte completa e pagine collegate | Solo contenuto necessario alle pagine rimaste. Ricostruire senza revisioni PDF precedenti, pagine escluse o allegati estranei; se non è possibile offrirne una resa sicura dichiarata, fermare l'export e spiegare. |
| Voce e tempi | Sessioni, registrazioni, tutte le versioni conservate e relative dipendenze | Tutte le registrazioni presenti, anche non trascritte, versione corrente di ogni trascrizione, tempi propri, voci, capitoli, segnalibri e rapporti col foglio. Nessuna registrazione rimossa, parte tagliata o versione superata. |
| Cronologia e conflitti | Versioni recuperabili e alternative dell'utente; risolvere i conflitti esplicitamente | La revisione scelta, non rami nascosti. Se la scelta manca, chiederla. Nessun comando di annulla, bozza, log, stato di sync o vecchio contenuto recuperabile dalla copia. |

Partire da un archivio vuoto, calcolare la chiusura dei soli riferimenti della revisione scelta, riscrivere gli ID interni dove serve e ricostruire manifesti e miniature da zero. Eliminare dati di riconciliazione, metadati di account, indirizzi, nomi di percorsi privati, credenziali e code di lavoro. **Mai** rinominare lo ZIP interno, copiare il suo fondo non più referenziato o includere blocchi binari condivisi con parti cancellate. Fare deduplicazione solo dopo la pulizia. Gli stessi controlli valgono per «Unisci».

Per il testo corretto o rifinito, creare una versione autonoma senza il vecchio testo grezzo nascosto nel genitore, nella provenienza o nei pacchetti di risposta del fornitore. Conservare solo i tempi attribuibili con certezza, con la loro precisione: nessuna parola o voce inventata per ricostruire riferimenti mancanti. Se un taglio audio è reversibile internamente, in uscita materializzare la parte attuale e riallineare le ancore secondo la mappa effettiva. Rimuovere anche parole, segmenti, indici e riepiloghi provenienti dalle parti escluse. Se non è possibile separare con certezza il testo attuale da quello tagliato, non dichiararlo corrente: chiedere il riesame o una nuova trascrizione, mai inviare di nascosto l'audio.

**Nessun PN esportato a metà.** Una replica privata può aspettare media; la copia di «Salva come» deve invece essere autonoma. Se manca un audio ancora appartenente alla nota, un'immagine necessaria o una pagina, recuperare i byte attraverso le vie ammesse o sospendere la consegna con «Riprova» e «Annulla». Un avviso non basta ad autorizzare l'omissione. Con più file separati possono riuscire le altre note; «Unisci» attende l'intero insieme. Alla ripresa, se la nota è cambiata, ricontrollare la selezione prima di pubblicare, senza reintrodurre un allegato nel frattempo rimosso.

Una copia corrente reimportata non autorizza la rimozione della storia privata o il recupero di originali esclusi dal mittente. I dati eliminati intenzionalmente non hanno riferimenti da scaricare. L'originale privato resta intatto anche dopo un export fallito. Le dichiarazioni di omissione delle vecchie v1 rimangono leggibili: non trasformano una vecchia nota incompleta in una consegna v2 completa.

Il nastro di ripasso, una tinta opaca o un oggetto posato sopra un altro sono oggetti attuali e non equivalgono a una cancellazione sicura: una copia modificabile può permettere di spostarli. Se si deve nascondere qualcosa, serve una copia di sola resa, verificata anche nei contenuti interni, non una semplice copertura grafica.

## 4. Salvare mentre si scrive

**Problema:** scrivere cento tratti su una lezione con ore di audio non deve ricopiare cento volte l'audio. Nemmeno «salvare tutto alla chiusura» è accettabile. Non aggiungere semplicemente dati dopo il fondo di uno ZIP sperando che qualunque lettore recuperi la vecchia directory dopo un arresto.

### Un percorso di scrittura

1. Il comando produce una nuova revisione locale con identificatore idempotente: una parola confermata dall'IME, un tratto, una cancellazione, un ritaglio, una parte registrata, un risultato Aria accettato. Il disegno visivo non aspetta la compressione o la rete.
2. Uno scrittore per documento ordina i comandi e registra la modifica in modo durevole. Un registro privato temporaneo protegge ciò che non è ancora consolidato; non vive nella cache eliminabile. Riavvio: controllare revisione di base e sequenza, ripetere solo i comandi completi non ancora applicati.
3. Scrivere i nuovi dati necessari, verificarli e pubblicare una generazione valida. Dichiarare **«Salvato»** solo quando quella generazione del `.pn` è leggibile da sola, con le sole omissioni già dichiarate. Con un registro pendente distinguere «Salvataggio in corso» da «Salvato». Un guasto non cancella la precedente generazione.
4. Aggiornare in maniera ripetibile la proiezione Room, ricerca e coda di sync con la stessa revisione. Se manca questo passaggio il successivo avvio lo completa dal documento; il contrario non deve pubblicare dati che il file non possiede. Lettori e lavori già avviati tengono ferma la propria generazione. **Prima di pubblicare** predisporre nello stesso registro di recupero anche l'eventuale richiesta di trascrizione autorizzata, con origine, opzioni e scelta del singolo lotto. La coda la può eseguire solo sulla generazione confermata. Se l'app si interrompe tra conferma e accodamento, ricreare una volta la richiesta; se la generazione non è stata pubblicata, non avviarla. Non ricavare mai l'intenzione dalla presenza di un file audio, non esportarla e non recuperarla da un backup come lavoro nuovo.
5. Concludere il registro solo dopo verifica della pubblicazione e recuperabilità della coda. La pulizia non tocca file in uso, bozze vive, trasferimenti o revisioni indispensabili. In caso di spazio insufficiente: fermare lavori non essenziali, indicare ciò che è al sicuro, offrire riprova e copia di recupero. Mai chiudere mostrando un successo inesistente.

### Due prototipi tecnici, una decisione

| Candidato | Vantaggio | Prova che può scartarlo |
|---|---|---|
| A. ZIP v2 per nota e consolidamento per generazioni su file nuovo, con registro rapido tra i consolidamenti | Semplice da verificare e da esportare. Prima base di correttezza. | Se la cadenza richiesta impone di rileggere audio/immagini immutati, troppo spazio doppio o una lunga attesa prima di «Salvato», non basta per l'uso quotidiano. |
| B. Generazioni incrementali private: nuovi blocchi e indice della generazione, ultimo punto valido recuperabile, compattazione controllata | Scrittura proporzionale alla modifica. «Salva come» rigenera da zero il profilo corrente v2. | Vietare nomi duplicati attivi, dati obsoleti esposti e pubblicazioni ambigue. Dimostrare lettura e recupero dopo taglio in ogni punto, anche oltre i limiti di ricerca del finale ZIP, e compatibilità tra lettori. |

Non fissare B per intuizione. Se la variante incrementale richiede un contenitore di lavoro diverso, **non** introdurre due formati divergenti sotto lo stesso suffisso: tornare con misure e decisione esplicita. Per generazioni su file nuovo usare strumenti di scrittura atomica; [AtomicFile di Android](https://developer.android.com/reference/android/util/AtomicFile) riguarda un singolo file e non offre il blocco concorrente. Serve un protocollo anche fra documento, indice e lavoro pendente. Per operazioni su più note (sposta una sessione, importa una raccolta, duplica): preparare tutte le nuove versioni, pubblicare un esito comune recuperabile, poi liberare le precedenti.

**Salva come non è il salvataggio interno.** Fotografare una revisione, prevedere nomi doppi, spazio ed eventuali risorse da recuperare. Non cancellare l'omonimo prima di aver completato e verificato il nuovo. I provider dello [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) non sono il filesystem privato: scrittura interrotta o rinomina non supportata devono dare un esito preciso, senza modificare la nota.

## 5. Migrazione e ritorno indietro

**Prima dell'inventario fermare chi può cambiare i dati.** All'avvio attuale [PampaNotesApp](../../app/src/main/kotlin/dev/pampa/pampanotes/PampaNotesApp.kt#L169) riattiva trasferimenti, trascrizioni, allineamento, backup dei file sul computer, sync, pulizia, recupero bozze e riparazioni Samsung. [ArchiveWorker](../../app/src/main/kotlin/dev/pampa/pampanotes/work/ArchiveWorker.kt#L80) può anche togliere copie locali. Non basta fermare l'interfaccia o disattivare una coda una volta.

1. Se si sta registrando o scrivendo, concludere e mettere al sicuro il lavoro oppure rinviare la conversione. Prima di fare un inventario stabile, impostare un indicatore durevole di migrazione per biblioteca, letto sia all'avvio sia da ogni lavoro già programmato, compresi quelli che partono senza schermate aperte. Impedire nuovi lavori e aspettare l'uscita in sicurezza di quelli in corso.
2. Sospendere invii al vecchio relay, espulsioni «solo sul computer», riparazioni, recuperi automatici, pulizie, condivisioni in arrivo e scritture sull'insieme da convertire. Conservare richieste e bozze in ordine; non perderle né ritrasmettere operazioni a pagamento di esito incerto. Gli altri dispositivi richiedono anche la separazione dei protocolli lato servizio.
3. Tenere traccia delle fasi «in preparazione → copia protetta → conversione → verifica → passaggio → completata» oppure «ritorno alla copia». Dopo un riavvio riprendere da un confine verificato, mai avviare insieme il vecchio riparatore e il nuovo convertitore. Pubblicare il cambio di biblioteca una volta sola.
4. Riabilitare soltanto i lavori compatibili, ricalcolati sull'account e sulla generazione corrente, dopo esito positivo o rollback. Nessuna riattivazione automatica di ordini di trasferimento R2 per contenuti passati a Quaderno. Non confondere «annulla migrazione» con «cancella le note migrate».

| Ingresso | Regola proposta |
|---|---|
| Note nell'installazione attuale | Inventario di DB, fonti, audio, bozze, sessioni e file ausiliari. Copia di sicurezza verificata; conversione a piccoli lotti ripetibili su copie. Una nota è migrata solo dopo confronto indipendente e riapertura. |
| Markdown vecchio | Conservare esattamente il sorgente, importare le strutture rappresentabili, segnalare quelle ambigue. Non interpretare automaticamente una formula piena di asterischi o una riga di codice come un cambio di stile. Niente «conversione a ogni apertura». |
| `.ink` + `.base` con fonte corretta | Ripristinare geometrie e tratti nativi. Se mancano dati, resa esistente consultabile, originale e spiegazione. Non mostrare insieme copia rasterizzata e tratti duplicati. |
| Samsung già importato | Aggiornamento volontario dalla fonte locale o recuperata. Salvare una copia precedente, distinguere contenuto derivato e scritto dopo; mai rigenerare automaticamente sopra gli appunti. |
| `.pn` v1, più note, ZIP 1–3 e vecchi backup | Conservare i lettori dedicati e i loro limiti documentati, poi convertire nel modello nuovo. Non confondere gli schemi ZIP con le versioni PN. Mantenere «Aggiorna» e «Crea copia» con nuova mappa delle identità. |
| Import incompleto su copia completa | L'assenza di un blob non cancella l'originale valido. Verificare identità, impronta, lunghezza e provenienza prima di fondere. |
| V2 verso client vecchio | Rifiuto chiaro di formato non supportato. Nessuna riscrittura v1 con perdita implicita di pagina e stili. Eventuali copie semplificate solo come azione distinta con avviso. |

**Prima del passaggio reale:** verificare lettura v1 anche in assenza di account, blocco delle registrazioni personali, ripristino di sole note e di raccolta completa, cartelle vuote, deduplicazione dei file identici senza fondere entità, aggiornamento interrotto e spazio insufficiente. Preservare genitori delle trascrizioni, origine e precisione delle date, nomi anche cancellati, tempi stimati, relativi e assoluti. Non «correggere» tempi reali in base alla durata indicata dal contenitore. Per una replica parziale il test di ricostruzione deve distinguere con precisione cosa ancora manca.

**Ritorno indietro:** nelle prove usare una biblioteca e servizi isolati. In migrazione conservare la vecchia biblioteca intatta finché non è verificata la nuova e non esiste una copia recuperabile. Dopo nuove modifiche v2, rimettere soltanto il vecchio APK non costituisce un ripristino: congelare le scritture, mettere al sicuro anche le revisioni v2, ripristinare la base compatibile in un'area separata e riconciliare prima di riattivare la sync.
