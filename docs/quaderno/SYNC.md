# Sincronizzare il quaderno senza mandare i media al server

[Piano](../../PIANO-QUADERNO.md) · [Documento](DOCUMENTO.md) · [Scelte aperte](DECISIONI.md) · [Prove](PROVE.md)

**Deciso da Alessio:** il server Pampa sincronizza indice, testo e tratti cifrati. Audio, immagini e PDF si scambiano **anche direttamente fra telefono e tablet**, prima in LAN, poi su Tailscale, compresi i suoi ripetitori cifrati. Mai attraverso il server Pampa. Il companion è facoltativo: può fare una copia completa delle note e restituire ciò che serve se la sorgente non c'è. Non è un requisito per aprire il quaderno, trasferire un PDF tra due Android o riconciliare il testo.

## 1. Cosa vedo

- **Tablet a scuola, telefono altrove.** Sul telefono compaiono titolo, testo e penna. Nello spazio della foto vedo «Immagine sul tablet · in attesa di collegamento». Sul PDF manca il fondale, non la geometria. Posso leggere o aggiungere tratti e testo; nessun tentativo di mostrare un PDF bianco come se fosse l'originale. Prima di disegnare su un fondale mancante si avverte del rischio di scrivere al posto sbagliato.
- **Stessa rete.** Quando c'è una sorgente autorizzata raggiungibile, i media necessari arrivano senza chiedere indirizzi ad ogni cambio di rete. Una foto che arriva in ritardo riempie la propria area; non reimpagina né annulla il lavoro fatto in sua assenza.
- **Fuori casa con Tailscale.** La via privata continua a funzionare anche su reti diverse, se la sorgente è disponibile e il traffico è consentito. Se la rete è a consumo, mostrare il costo in byte e applicare la preferenza scelta. Non asserire «diretto» quando è verificata solo la raggiungibilità sulla rete Tailscale.
- **Sorgente spenta.** Se il PC ha la versione verificata, il telefono può completare la nota da lì. Se nessuno la possiede online, non inventiamo una terza strada. Mostrare quale dispositivo è noto come copia e quando è stato visto, distinguendo «non raggiungibile» da «non trovato».
- **Nessun account o nessuna rete.** Scrittura, registrazione, riproduzione dei media locali, ricerca locale, importazione ed esportazione locale restano utilizzabili. Senza account non si scoprono automaticamente gli altri dispositivi dell'account. Il trasferimento manuale tramite `.pn` resta possibile.

## 2. Contratto dei dati

| Dato | Server di sincronizzazione Pampa | Dispositivi / backup facoltativo |
|---|---|---|
| ID di instradamento opachi, cursori, revisioni di trasporto, dimensioni dei pacchetti | Solo il necessario per recapito, quota e ripresa | Correlazione con il contenuto solo dopo autorizzazione |
| Titolo, cartella, tag, indice logico, testo, stili, tratti, tempi di scrittura, ordine, ancore e geometria | Cifrati prima dell'invio; l'obiettivo è che il servizio non li legga | Disponibili alle repliche autorizzate; eventuale copia completa sul PC |
| Presenza, ingombro, tipo e impronta delle fonti | Riferimenti cifrati. ID di trasporto non ricavati da nomi leggibili o impronte pubbliche | Verifica locale di dimensione e integrità |
| Audio, immagini, scansioni, PDF, DOCX originali, archivi Samsung, `.pn` completi e allegati binari | **Mai**, nemmeno per dieci minuti | LAN o Tailscale fra repliche autorizzate, companion compreso |
| Miniature, pagine appiattite, estrazioni integrali di PDF, cache visive, forme d'onda, file di recupero | Non aggirare il divieto travestendoli da testo o da anteprima | Generare localmente quando possibile; trasferire solo come contenuto privato necessario |
| Trascrizioni, versioni e tempi | Scelta delegata: cifrati con lo stesso canale dei testi. Rendere subito disponibili versione scelta, legami e tempi; recuperare le versioni precedenti su richiesta. Mai allegare l'audio | La storia completa è privata e nel backup. «Salva come» è separato. Non confondere «in sync» con «inviato ad Aria». |
| Laser, posizione del palmo, dati predetti, appunti di sistema, testo non confermato dall'IME | Mai | Non fanno parte della nota |
| Chiavi private, stato di sblocco, credenziali, indirizzi di file sul dispositivo | Non fanno parte del contenuto sincronizzabile | Trattamento separato per dispositivo e per account |

Una foto rimane un media anche se è di 2 KiB; una pagina di penna resta scrittura anche se pesa diversi MiB. Il criterio è **che cosa rappresenta il dato**, non il peso o l'estensione. Coprire anche anteprime negli errori, diagnostica, backup cloud dell'OS, vecchie condivisioni e lavori pianificati. Il consenso a trascrivere o interrogare Aria è separato dalla sincronizzazione e non la autorizza ad allegare file.

## 3. Due percorsi indipendenti

**Percorso contenuto.** Identità e dispositivi dall'Account Pampa. Il client pubblica revisioni di oggetti scritte sul dispositivo, compresse e cifrate, con un manifesto finale che elenca le dipendenze. Il ricevente conserva i pezzi parziali senza promuovere una revisione incoerente. Una volta verificate tutte le parti del contenuto leggero, può mostrare il foglio anche con media mancanti. Il nuovo cursore è durevole insieme al lavoro ricevuto; una risposta persa non duplica un tratto. Riconciliare la generazione locale, non rimpiazzare l'intero documento con l'ultimo ZIP arrivato.

**Percorso media.** Indice privato delle copie e delle versioni disponibili. I dispositivi abilitati possono sia richiedere sia fornire i byte. Non usare il PC come registro obbligatorio. Un'identità di sorgente stabilita per l'account va confermata sul canale effettivo; scoprire un indirizzo IP o un nome non equivale a riconoscere il proprietario. La configurazione dello scambio deve essere ripetibile anche dopo cambio Wi-Fi, indirizzo o reinstallazione.

**Quando manca Internet ma la LAN funziona:** progettare il trasferimento di una nota completa fra due dispositivi già associati, comprese le revisioni non ancora recapitate. Le modifiche ricevute per questa via hanno gli stessi ID di quelle che arriveranno dal server. Testare la revoca offline e definire una validità limitata dell'autorizzazione; se non verificabile si accoda, senza far perdere il lavoro locale. Nessun requisito di un nuovo login per aprire una nota locale.

### Selezione della via

1. Verificare che i byte non siano già disponibili e integri o in download. Cercare per identità di risorsa e versione, non per nome.
2. Considerare solo repliche dello stesso account abilitate, includendo il PC **se** configurato e se ha la versione richiesta. Verificare disponibilità e politica di rete.
3. Provare la LAN; a parità di rete preferire una replica diretta e già pronta. Se irraggiungibile provare Tailscale. Una copia verificata del companion sulla LAN può evitare un download remoto. Non trattare un URL pubblico personalizzato come rete privata.
4. Scegliere una sorgente per intervallo, non scaricare in parallelo l'intero file due volte. In caso di perdita di rete conservare blocchi verificati, rivalutare il percorso e riprendere da un'altra copia solo se identità e impronta coincidono. Evitare continui cambi di sorgente durante un trasferimento sano.
5. Se nessuna via è ammessa, indicare «In attesa di un dispositivo» con «Riprova», «Rendi disponibile offline» e «Vedi copie». Priorità al media aperto dall'utente, poi a ciò che ha fissato offline, infine al recupero automatico secondo le preferenze.

Per la scoperta locale valutare [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd) con identificatori non descrittivi e alternativa esplicita se il multicast non passa. Non assumere che la stessa scoperta funzioni su reti Tailscale: servono coordinate private autorizzate e aggiornabili, senza imporre che l'app amministri la rete. [Tailscale distingue collegamento diretto, Peer Relay e DERP](https://tailscale.com/docs/reference/connection-types). Tutti sono ammessi nella scelta di Alessio; nessuno è il relay di Pampa.

### Trasferimenti durevoli

- Manifesto risorsa con versione, lunghezza totale, impronta, porzioni numerate, integrità e riferimenti alla nota. Registro di avanzamento locale, annullamento, ripresa dopo terminazione e limite per disco, batteria e memoria. Dimensione dei blocchi da misurare: non ereditare come limite di file il vecchio limite del relay.
- Scrittura provvisoria in area privata. Verifica delle porzioni e poi dell'intero originale. Il cambio di stato a «disponibile qui» avviene solo dopo pubblicazione completa; **mai** promuovere una copia interrotta o una semplice presenza di file. Riapertura dello stesso contenuto senza duplicare i byte.
- Nessuna rete sul percorso critico del tratto. Ridurre i lavori pesanti mentre si registra o disegna. Nessun server Android permanentemente attivo per ipotesi: dichiarare quando un dispositivo è in grado di fornire media. Quando il sistema sospende un peer, prova da altro peer o mostra attesa e ripresa.
- In prima battuta: scambio reale telefono ↔ tablet con le app visibili, poi schermo spento, sospensione e risveglio nei limiti del sistema. [Android: lavori di trasferimento avviati dall'utente](https://developer.android.com/develop/background-work/background-tasks/uidt) per richieste lunghe compatibili; lavoro differibile interrompibile separato. Rivalutare il [permesso di rete locale](https://developer.android.com/privacy-and-security/local-network-permission) quando cambia il target (oggi 36): non richiedere indiscriminatamente permessi futuri.
- Provare rete di scuola con isolamento fra client, Wi-Fi domestico, passaggio al cellulare, Tailscale non installato, presente ma scollegato e blocco dei dati a consumo. L'assenza del companion non è un errore, e non deve causare attese inutili all'avvio.

## 4. Cifratura e confini dell'account

**Per chi usa l'app:** accesso con Account Pampa e sincronizzazione normale, senza nuove password per ogni nota, conferme a ogni trasferimento o pannelli tecnici sempre visibili. Intervenire solo per una nuova autorizzazione, un conflitto reale o un recupero. L'utente deve capire se una nota è salvata qui, se i testi sono sincronizzati e se esiste una copia completa dei media.

**Non è lo stato attuale.** Il Worker di Notes [legge campi del JSON](../../worker/src/sync.ts#L198) per conciliare informazioni; anche [le pagine web](../../worker/src/shares.ts#L337) ricostruiscono contenuto lato server. Cifrare prima dell'invio implica trasferire logica sul client, non solo proteggere il trasporto. Obiettivo: nessun server di sincronizzazione deve poter ricavare il contenuto della nota dalle normali operazioni del servizio.

- Usare un contratto di cifratura autenticata e gestione delle chiavi verificato con Account Pampa. Verificare isolamento per account, app e raccolta, associazione delle revisioni, prima associazione, disponibilità e rotazione delle chiavi, revoca, perdita dell'ultimo dispositivo e ripristino. Nessun algoritmo artigianale. Il [Keystore Android](https://developer.android.com/privacy-and-security/keystore) protegge chiavi locali, non trasferisce da solo l'accesso a un secondo dispositivo.
- Se il materiale necessario non è disponibile, sospendere quel trasferimento: niente ripiego in chiaro e nessuna perdita della copia locale. Il passaggio di account o di server annulla lavori del vecchio contesto e invalida anteprime e invii in volo. Una nota personale resta soggetta ai vincoli di blocco anche quando si indicizza, passa di dispositivo o si propone ad Aria.
- Prima della migrazione censire righe e copie preesistenti in chiaro, versioni del Worker, backup, finestre del vecchio relay e condivisioni pubbliche. Stabilire consenso, ritiro e scadenza verificabile delle vecchie copie. Non chiamare l'intera biblioteca «cifrata da sempre». Dichiarare cosa resta osservabile: traffico, tempi, dimensioni, identificativi opachi e ricevute.
- Il vecchio trasferimento temporaneo R2 e i percorsi pubblici di media non vanno richiamati per le note migrate, neanche da backup, import, export, errori o compatibilità. La condivisione di file scelta dall'utente verso una destinazione esterna è un'azione separata. I link web di v1 richiedono un progetto esplicito o un limite visibile; non togliere la cifratura per farli funzionare.

### Quando la cartella di una nota non è ancora arrivata

Oggi [PersonalScope](../../core/src/main/kotlin/dev/pampa/pampanotes/core/repo/PersonalScope.kt#L27) risale alle cartelle radice: un collegamento assente o ciclico può dare lo stesso risultato di una cartella normale. In v2 distinguere tre stati: **ordinario, protetto, non ancora classificabile**. Nel terzo stato sospendere esposizione in biblioteca, anteprime, ricerca, suggerimenti, Aria, condivisione ed export. Una nota legittimamente senza cartella va distinta da una con genitore non ricevuto. Dopo una riclassificazione invalidare anche risultati già preparati, anteprime e richieste in corso. Se due dispositivi spostano una nota in ambiti diversi, mantenere la protezione più restrittiva finché il conflitto non è risolto.

### Quale servizio usare

**Ipotesi di partenza:** protocollo v2 separato sul servizio Notes, con autorizzazione Account Pampa e componenti di sincronizzazione riusabili dell'engine, se rispettano il contratto. Confrontarlo con una raccolta condivisa dell'Account solo dopo aver verificato accesso, volume annuale e costi. Nessun intervento di backend autorizzato in questa fase.

- Il [Worker attuale](../../worker/src/sync.ts#L104) ha un limite di 1.900.000 byte per riga. L'[API del relay media](../../worker/RELAY_API.md) non è la soluzione per il nuovo canale dei tratti.
- Nell'engine R36 `engine-account-host/.../AppPolicy.kt:93` assegna a Notes gli ambiti `notes.*`, **non** automaticamente `sync.data`. `engine/docs/riferimento/moduli/account-host.md:77` documenta per la via generica 20 MB complessivi per app e 50 MB per account, righe normali da 64 KB e supporto distinto per quelle grandi. Non sono quote accertate del Worker specifico di Notes. Ricontrollare policy e limiti con i responsabili prima di scegliere.
- Prova di dimensionamento locale, **non stima definitiva di PN v2**: concatenando per pagina le sole cornici specifiche del tratto, senza base né impronta finale, e comprimendo con zlib livello 6, S07 richiede 2.320.159 byte e l'intero insieme 12.339.070 byte. Mancano ancora testo, identità, revisioni e cifratura. Non pianificare una riga per pagina o quote da piccola app di preferenze.
- Provare dimensioni diverse per blocchi di scrittura e operazioni incrementali, con ricostruzione da un punto consistente dopo mesi offline. Misurare traffico per parola o tratto aggiunto, costo di una prima replica, crescita con revisioni, soglia e avviso di quota. In caso di quota esaurita: lavoro salvato localmente, sincronizzazione in sospeso, mai ripiego che carichi media o scarti tratti.

## 5. Concorrenza: esempi vincolanti

| Due azioni offline | Esito desiderato |
|---|---|
| Due tratti nuovi nella stessa zona | Entrambi conservati, ordine riproducibile, nessun duplicato dopo reinvio |
| Cambio colore e spostamento dello stesso tratto | Comporre campi indipendenti quando è dimostrabile; due spostamenti divergenti richiedono una scelta recuperabile |
| Una gomma spezza un tratto che altrove è stato spostato | Usare identità e origine dei frammenti. Se ambiguo conservare entrambi gli stati, non ricostruire per somiglianza |
| Testo aggiunto sopra una formula e formula spostata da un altro device | Nuovo testo e spostamento esplicito convivono, nessun movimento causato dal testo |
| Modifiche diverse allo stesso intervallo o allo stile | Fusione su base comune con stili e ancore; anteprima delle due varianti se contese. Mai usare solo l'ultimo orario |
| Riordino o eliminazione di pagina mentre altrove si annota | Recuperare la pagina annotata e la sua fonte, anche se il conflitto riguarda il cestino |
| Voce appena registrata mentre altrove si cambia cartella | Sessione e collegamenti restano nella nota; spostare non riavvia la registrazione |
| Cancellazione e telefono assente per mesi | Nessuna resurrezione da backup vecchio, nessuna perdita del lavoro locale non ancora visto. Separare cestino, eliminazione confermata e ritiro dei byte |
| Manca una pagina di risposta o un blob | Ricezione incompleta, non cancellazione. Riprovare senza far sparire le dipendenze |
| Arriva il client v1 | Protocollo, cursori e scritture separati. Impedire che vecchi client sovrascrivano note o cartelle migrate; non nascondere semplicemente le righe durante una rilettura v1 |

L'unità è l'operazione su un oggetto con base nota. Una scelta di conflitto crea una revisione verificabile; «tieni entrambe» conserva tutte le dipendenze e rimappa le identità dove occorre. Una decisione remota non entra come ultimo gesto di annulla sul tablet. Non serve imporre subito un algoritmo di collaborazione simultanea fra persone diverse.

### Cestino, eliminazione definitiva e lapidi

La variante di oggi è senza rete: il cestino delle cartelle e le eliminazioni definitive sono solo di questo dispositivo, e la replica non li trasporta ancora. Quello che serve per collegarli senza resurrezioni è già scritto:

- **Lapidi.** `NotebookStore.purge` scrive prima una riga durevole in `purged.jsonl`, accanto agli archivi (`PurgedNote`: identificativo, revisione, momento), e solo dopo toglie il file. `NotebookStore.purged()` le rilegge; una riga rovinata si salta. Quando la replica arriverà, una lapide va propagata come eliminazione confermata di **quella** revisione: una revisione più nuova arrivata da un altro dispositivo (la nota ripristinata e cambiata là) non si cancella, si mostra come conflitto. Il file oggi cresce senza compattazione (tetto 8 MiB).
- **Cartelle nel cestino.** `LibraryFolder.trashedAt` vive in `quaderno_library.json`, che non è sincronizzato. Va portato nel contratto delle cartelle insieme alla classificazione, con la stessa regola: la protezione più restrittiva vince finché il conflitto non è risolto.
- **Trenta giorni.** Si contano sul tempo del cestino di ogni dispositivo (`TrashClock`): avanza al massimo di tre giorni fra due letture del catalogo, non torna mai indietro, e un elemento comincia a contare quando quel dispositivo lo vede nel cestino. Una nota arrivata già nel cestino con un momento vecchio non scade al primo avvio; un orologio spostato avanti di un mese non svuota il cestino.
- **Compatibilità dell'albero.** Da questa versione `LibrarySerializer` ignora i campi che non conosce. Le versioni precedenti leggono in modo rigido: un albero con una cartella nel cestino le fa ripartire con le cartelle non classificate (note nascoste, nessuna perdita). Tornare a una versione precedente dopo aver eliminato una cartella non è supportato.

## 6. Il computer di casa, opzionale

L'archivio [di oggi](../../companion/archive.py#L113) è un punto di partenza per i byte, **non una copia completa del quaderno**. Il nuovo backup facoltativo conserva generazioni recuperabili di note, struttura della raccolta, tratti, testo, stili, fonti, audio e cronologie private. Non usa la copia ripulita di «Salva come». Deduplicare i byte fra generazioni. Un'app senza companion deve superare da sola le prove ordinarie di sync.

**Recupero scelto da Alessio:** entro sul dispositivo nuovo con Account Pampa. Sul PC già associato autorizzo quel dispositivo, riconoscibile e appartenente allo stesso account; il telefono riceve quanto serve per leggere il backup e risincronizzarsi attraverso la rete ammessa. Nessuna password aggiuntiva per ogni nota. Progettare questa capacità **quando si configura il backup**, non dopo aver perso i telefoni. Deve essere possibile rifiutare, interrompere, riprendere e revocare l'autorizzazione. L'accesso a Registrazioni protette richiede il ripristino della protezione locale, non uno sblocco ereditato. Fino a prova reale non dare per scontato che l'attuale Account supporti il recupero dal solo PC.

- Prima copia: riepilogo di note, spazio, dati protetti e destinazione; dichiarare se il PC custodisce solo contenuto cifrato o può anche elaborare contenuto autorizzato. Il permesso di backup non è permesso di trascrizione.
- Una copia diventa «completa verificata» solo se il manifesto e tutti i byte necessari sono stati verificati. Presenza, `HEAD`, data o numero di file non bastano. Mostrare ultima verifica, nota incompleta e causa. Non espellere automaticamente l'unico originale valido.
- **Recuperare un allegato** integra la revisione corrente per impronta. **Risincronizzare** riparte dall'ultima generazione verificata, poi fonde gli aggiornamenti più recenti. **Ripristinare tutto** è un'azione esplicita con anteprima, nuova area di destinazione e possibilità di tornare indietro. Una cancellazione non deve propagarsi subito a tutte le generazioni del backup.
- Simulare la perdita del tablet: telefono nuovo, versione più recente sul server, audio solo sul PC; poi PC non disponibile. Nel secondo caso il telefono ha solo ciò che è arrivato cifrato. Se tutti i possessori dei media sono persi e non c'è backup, quei media non si possono ricreare. Mostrare questa distinzione prima che l'utente si affidi alla sola sync.
- **Prova separata: PC come unica copia.** Perdere entrambi gli Android e le loro chiavi locali. Da un telefono pulito verificare l'intero recupero autorizzato dal backup, non soltanto l'impronta dei file: decrittazione, cartelle, note, tratti, ritagli, sessioni, voci, registrazioni protette e versioni. Un backup di byte integri che dipenda dalla chiave sparita con il vecchio telefono non permette il recupero. Distinguere «dati copiati», «integrità verificata» e «ripristino provato». Se non c'è una strada di recupero valida, segnalarlo durante la configurazione, non al primo disastro.

## 7. Che cosa prova il codice locale del 12 dicembre

La variante Android Quaderno rimane offline. Le prove usano due archivi privati in cartelle temporanee, dati sintetici e flussi in memoria o su file. Il lettore esistente della release, il Worker, Account Pampa e il companion non partecipano a queste prove.

- [NotebookReplica](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/replica/NotebookReplica.kt) ricostruisce da capo il contenuto da inviare. Il flusso porta testo, metadati, blocchi di grafia, versione corrente delle trascrizioni e riferimenti alle altre versioni. Per foto, PDF, audio e originali porta solo riferimenti. Una replica può essere aperta e modificata anche quando tutti i media sono in attesa.
- La prova divide i record in parti da 256 KiB. Ogni parte usa AES-GCM con un vettore iniziale generato dal provider e un codice di autenticazione da 128 bit. I dati autenticati includono account, raccolta, nota, generazione, eventuale genitore, epoca della chiave, trasferimento, ordine e misure della parte. Riferimenti per le primitive usate sono le [indicazioni di Android](https://developer.android.com/privacy-and-security/cryptography) e il [contratto di Cipher](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/javax/crypto/Cipher.html). Le prove esercitano anche chiave diversa, dati troncati e revoca in corso. Il chiamante fornisce la chiave e decide a quale raccolta è autorizzato l'accesso. Rimangono da realizzare associazione, rinnovo, revoca effettiva e recupero.
- [NotebookMerge](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/merge/NotebookMerge.kt) riceve una base comune e due modifiche. Un risultato conciliato resta senza revisione locale finché la pubblicazione verifica la versione su disco. Le versioni vocali rinviate si risolvono soltanto con contenuti corrispondenti. L'assenza dei byte di un allegato non annulla il riferimento. Un conflitto conserva i due rami. Lo scambio locale descritto sotto conserva una generazione comune e una sola operazione in sospeso. I cursori remoti e la storia di più dispositivi dipendono ancora dal servizio effettivo.
- [PrivateMediaSender](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/transfer/PrivateMediaSender.kt) estrae dal PN un allegato corrente, verifica i byte e prepara una copia temporanea privata con blocchi da 1 MiB. Il limite della prova è di 65.536 blocchi per risorsa, con un tetto ulteriore stabilito dal chiamante per lo spazio temporaneo. Nessun originale conservato esclusivamente per la storia può essere scelto come allegato corrente. Il salvataggio dell'editor può interrompere una preparazione superata. Durante la lettura la sorgente ricontrolla revisione e autorizzazioni dopo l'attesa per il documento. La singola lettura arriva a 64 KiB. Per verificare la revisione usa lo stato dello scrittore nello stesso processo e i metadati del file, senza riaprire l'indice ZIP per ciascuna lettura.
- [PrivateMediaReceiver](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/transfer/PrivateMediaReceiver.kt) riprende blocchi verificati anche dopo interruzione e cambio di sorgente. Può recuperare i blocchi buoni di una copia danneggiata e ricostruire offline una copia integra con byte in eccesso alla fine. Le sorgenti simulano LAN e Tailscale, compresa la via con ripetitore. Il programma che apre il canale resta responsabile della rete effettiva, dell'identità del dispositivo, dell'autorizzazione e dell'interruzione di una lettura bloccata. La variante offline non effettua alcuna scoperta o connessione.
- Nella [prova su Android](../../app/src/androidTest/kotlin/dev/pampa/pampanotes/quaderno/NotebookMediaTransferTest.kt) un emulatore AOSP API 30 ha ospitato due biblioteche private. La sorgente è stata interrotta dopo il primo MiB. Alla riapertura, la seconda via ha ricevuto la richiesta dei soli tre byte rimanenti. Entrambi gli archivi sono stati ricontrollati per impronta e il titolo modificato offline è rimasto al suo posto. Il test usa un contenuto sintetico e il filesystem Android reale dell'emulatore.

Queste verifiche coprono parte di T11, T12 e T13. Rimangono aperti il comportamento con due Android effettivi, la classificazione delle cartelle protette sull'intero percorso, il volume ammesso dal servizio, il recapito dei documenti senza media e il ripristino dal solo PC.

## 8. Recupero da una sola copia simulata

**Che cosa è stato provato.** [NotebookBackupTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/backup/NotebookBackupTest.kt) costruisce una biblioteca temporanea, due versioni sul computer simulato e un telefono di destinazione vuoto. Elimina dal laboratorio la biblioteca di partenza e i suoi allegati sintetici. Il telefono nuovo riparte dall'elenco delle generazioni custodito sul PC, con identità dell'account e della biblioteca, autorizzazione e chiave fornite dal banco di prova. Il ripristino riapre testo, formattazione, grafia, copertina, tag, cartelle anche vuote, carta, cestino, originali, tempi, segnalibri, nomi delle voci e trascrizioni corrente e precedente. La coda locale non riparte sul dispositivo di destinazione.

**Che cosa resta da realizzare.** L'associazione con Account Pampa, la custodia e il trasferimento autorizzato delle chiavi dopo la perdita dell'ultimo Android, il consenso mostrato sul PC, il trasporto e l'integrazione con il blocco reale delle Registrazioni sono ancora aperti. Il programma non ha configurato un computer né copiato una nota personale. Il controllo della protezione al ripristino è una condizione simulata. I dati ricostruiti richiedono un'area privata e, per la parte protetta, un archivio locale protetto predisposto dal chiamante. Il test non dimostra l'efficacia di un blocco Android.

### Struttura dell'esperimento

1. Il [catalogo delle generazioni](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/backup/NotebookBackup.kt) include anche le note nel cestino. Si ferma davanti a una bozza attiva, e dal Lotto AW dice in quale nota si trova. Si ferma anche davanti ad allegati o versioni mancanti, audio da verificare, note illeggibili, cartelle ricostruite o cicliche e identificatori che si confonderebbero su un disco che ignora le maiuscole. Lo scrittore delle cartelle deve usare una sola istanza di `BackupFolders` e segnalarle ogni cambio di albero o protezione.
2. Il piano PN privato ricostruisce le voci logiche correnti, incluse le fonti e la storia vocale disponibili. Esclude il marcatore di trascrizione e gli scarti fisici delle revisioni passate. I contenuti già presenti sono riutilizzati per impronta. Nel caso provato, la modifica del solo titolo ha richiesto un unico nuovo oggetto di contenuto oltre al manifesto della generazione.
3. [BackupObjects](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/backup/BackupObjects.kt) scrive oggetti con nomi casuali. La cifratura usa AES-GCM in blocchi da 256 KiB, con vettore iniziale nuovo per ogni blocco, autenticazione di contesto, misure e posizione. La decifratura verifica ogni blocco prima di consegnarlo alla destinazione temporanea. Si applicano i requisiti documentati per [AES-GCM su Android](https://developer.android.com/privacy-and-security/cryptography) e per [inizializzazione, dati associati e verifica del tag](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/javax/crypto/Cipher.html). Sul disco restano osservabili numero, dimensione e tempi degli oggetti e delle generazioni.
4. Si rileggono manifesto e oggetti, si decodifica il documento logico e si confrontano identità, cartella e revisione. La pubblicazione avviene solo dopo una seconda verifica delle revisioni e della classificazione. Una generazione incompleta non compare nell'elenco. Il catalogo conta le generazioni con indice illeggibile e continua a offrire le altre. La verifica del contenuto resta distinta dall'apertura dell'indice.
5. [BackupStage](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/backup/BackupStage.kt) riserva aree provvisorie private. Le nuove generazioni non spostano i contenuti precedenti. Il ripristino crea ciascun PN in modo esclusivo, riapre le note prima di pubblicarle e separa le sezioni ordinaria e protetta. Se dopo la rinomina manca la conferma del filesystem, il chiamante può riconciliare l'operazione mediante il suo identificativo. Alla ripresa, la pulizia riconosce le aree interrotte dal nome e dalla marcatura interna. Una cartella estranea con nome simile viene lasciata intatta.

**Limiti della prova.** Un solo scrittore per area, fino a 1.000 note, 2.000 cartelle, 24.000 riferimenti e manifesto di 12 MiB. Il riuso dei contenuti lega la disponibilità di più generazioni allo stesso oggetto. La cancellazione o la rotazione di vecchie generazioni deve considerare tutti i riferimenti ancora attivi. Non sono implementate espulsione, cancellazione programmata o ripresa del trasferimento fisico del backup. Sono aperti T20 e T21 con identità, chiavi e dispositivi reali.

## 9. Quanto costa aggiungere un punto

Il 12 dicembre [ReplicaVolumeTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/replica/ReplicaVolumeTest.kt) ha misurato i byte di 21 note convertite. La prova elimina le copie temporanee della sorgente prima della serializzazione. Usa chiavi effimere e un contatore o un flusso in memoria, senza destinazioni di rete. Rilegge le note, confronta le pagine e controlla che gli allegati siano tutti in attesa. Le misure includono i dati di controllo e i messaggi cifrati della prova. Sono esclusi HTTP, eventuale codifica JSON del servizio e traffico di scoperta, conferma o ritrasmissione.

| Misura di una singola esecuzione | Byte |
|---|---:|
| Prima replica delle 21 note, percorso iniziale | 105.533.548 |
| Prima replica delle 21 note, percorso compatto | 34.788.787 |
| Massimo compatto misurato indipendentemente | 6.585.665 |
| Nota più grande nel percorso iniziale, dopo un punto, invio compatto completo | 6.585.729 |
| Stessa nota, stesso punto, modifica su base già posseduta | 541 |
| Stessa base, modifica del solo titolo | 350 |

I valori possono variare di qualche byte con identificativi e orari diversi. Nell'invio iniziale 15 note superano il valore di 1.900.000 byte della riga del Worker storico. Nel percorso compatto ne rimangono sette. Anche in quest'ultimo caso serve un contratto di trasporto per parti, con conferma dell'intera generazione. I pacchetti interni da 256 KiB non equivalgono a righe già accettate dal servizio. I due numeri di versione di questa prova si riferiscono al flusso della replica, separato sia dal formato PN sia dal protocollo del Worker.

### Quando si possono riusare i byte

Per il percorso compatto il chiamante conserva una base immutabile e autorizzata del documento. [NotebookReplica](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/replica/NotebookReplica.kt) normalizza il contatore locale e l'ordine degli insiemi, associa al messaggio l'impronta dell'indice della base e ricontrolla l'accesso a entrambe le generazioni. Si mantengono le disponibilità dei media verificate nella biblioteca ricevente. La presenza dei dati su un altro dispositivo non rende disponibile un file qui.

Il ricevitore riutilizza i gruppi di grafia riconosciuti per impronta. Punti, tempi, pressione e legami vocali appartengono al gruppo. I tratti lunghi vengono isolati per evitare che un solo punto o il suo annullamento richiedano il rinvio di migliaia di campioni. Se conservare un confine aggiuntivo porta l'indice oltre il limite, il piano riprova con il raggruppamento ordinario. Per il corpo UTF-8 vengono riusati prefisso e suffisso comuni. [ReplicaCompression](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/replica/ReplicaCompression.kt) comprime ogni pacchetto quando conviene. Prima di decodificare il testo si ricostruiscono i byte e si verifica l'impronta del corpo.

In assenza della base prevista, o con una serializzazione incompatibile, il destinatario deve richiedere una generazione completa e mantenere il lavoro locale. La ricostruzione e la fusione sono due operazioni distinte. [CompactReplicaTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/replica/CompactReplicaTest.kt) esercita riaperture, sostituzione del titolo, grafia, ancore, aggiunta di un audio dopo la ricezione del primo, annullamento e modifica all'inizio di una nota con testo e trascrizione lunghi.

Questa prova verifica due istanze dello stesso codice. Il calcolo della prima base richiede ancora la lettura del documento. Due cambi lontani nel corpo possono richiedere il tratto intermedio e, in alcuni casi, il corpo quasi intero. Restano da misurare la compatibilità fra versioni diverse dei serializzatori, il costo delle basi su biblioteche estese, l'uso di CPU su Android, le richieste effettive e la capacità del servizio.

## 10. Ricezione dopo una scrittura interrotta

[ReplicaExchange](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/replica/ReplicaExchange.kt) mette in relazione una biblioteca locale e un flusso ordinato per nota. La prova richiede che il chiamante verifichi identità, autorizzazione, appartenenza alle cartelle e conferme del destinatario. Il server reale dovrà accettare una nuova generazione una sola volta e soltanto sul genitore concordato.

1. Il [registro privato](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/replica/ReplicaJournal.kt) mantiene la base confermata e al massimo un'operazione in attesa. Ogni file contiene una proiezione cifrata completa, senza byte di foto, PDF o audio. Se manca la risposta a un invio si mantiene la stessa identità fino a verifica dell'esito.
2. Una ricezione integra viene preparata su disco. La fusione confronta il lavoro locale con la base e la copia ricevuta. Una registrazione in corso permette di rinviare la pubblicazione. Un genitore sconosciuto o una revisione locale cambiata fermano il passaggio.
3. Il PN privato conserva una ricevuta con la modifica. Se il processo si interrompe prima di aggiornare il registro, la riapertura riconosce il risultato anche quando l'utente ha modificato di nuovo il foglio. La ricevuta è locale e rimane fuori dalle copie condivise.
4. Si possono [unire due correzioni indipendenti](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/merge/IndependentTextEdits.kt) quando le due modifiche sono riproducibili esattamente e l'ordine di applicazione non cambia il risultato. Rimangono da confrontare le ambiguità, le modifiche adiacenti e i riflussi che richiedono un ricalcolo tipografico della posizione di una foto.
5. Le due varianti di un conflitto restano consultabili dal chiamante. La scelta di un titolo preserva una registrazione aggiunta nell'altro ramo. Scegliere una versione intera richiede una decisione distinta, anche quando la fusione supererebbe i limiti del PN. Restano da collegare il confronto visivo, la gestione di più rami e il comando per conservare entrambe le versioni.

### Prova sui due emulatori

La [prova Android](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/replica/ReplicaExchangeDeviceTest.kt) è stata eseguita sul codice `843fba0`. Due emulatori AOSP separati hanno eseguito lo stesso APK di test del modulo core. Il primo (Android 11) ha prodotto una nota sintetica con immagine e testo. Il secondo (Android 8) ha proseguito la scrittura in assenza della foto. Sul primo, nel frattempo, erano cambiati la cartella e un tratto. L'interruzione è stata iniettata dopo la pubblicazione del PN. Una rinomina successiva è sopravvissuta alla conferma nel processo seguente. La copia finale, ricevuta due volte, conteneva il titolo, il testo, entrambi i tratti e il riferimento all'immagine. La foto è stata verificata e reinserita separatamente.

Per ripetere la prova servono installazioni di test isolate. Senza argomenti lo stesso test usa due biblioteche temporanee su un solo Android. Fra due emulatori si usa un UUID casuale comune come `notebookRun` e un passaggio per invocazione nel parametro `notebookStep`.

| Emulatore | Passaggio | File sintetici da passare all'altro emulatore |
|---|---|---|
| Android 11 | `create` | `first` |
| Android 8 | `phone` | `reply` |
| Android 11 | `merge`, poi `resume` in un nuovo processo | `merged` e, a parte, `separate` |
| Android 8 | `finish` | Conferma della prova riuscita |
| Android 11 | `confirm` | Nessuno |
| Entrambi | `clean` | Elimina la sola cartella della prova |

Il banco di prova ha copiato i file fra le directory private dell'APK di test `no_backup/qn-test-<UUID>` verificandone le impronte. I parametri descrivono dati sintetici e una chiave pubblicamente riproducibile, adatta esclusivamente alla prova. Restano da verificare la consegna di rete effettiva, l'autorizzazione Account, la revoca sul servizio, la gestione delle chiavi e la sospensione Android. L'APK utente di Quaderno continua a funzionare offline.

## 11. Riapertura del collegamento fra Android 8 e 11

Il 12 dicembre il [test tra due installazioni Android](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/transfer/PeerMediaDeviceTest.kt) di `873f0f3` ha completato una trasmissione per verso. Durante la prima connessione il destinatario ha ottenuto la nota modificabile con un riferimento all'audio in attesa. Il mittente ha interrotto la consegna durante il secondo blocco del WAV sintetico di 66 secondi. Il destinatario ha aggiunto testo alla nota e ha riaperto il lavoro in un processo nuovo.

| Controllo sulla registrazione | Risultato in entrambe le direzioni |
|---|---|
| Dimensione della sorgente | 2.112.044 byte, con intestazione WAV |
| Intervalli richiesti alla prima connessione | Inizi a 0 e 1.048.576 byte |
| Stato alla chiusura | Un solo file parziale di 1.048.576 byte. Nessuna copia completa disponibile |
| Intervalli richiesti alla seconda connessione | Inizi a 1.048.576 e 2.097.152 byte |
| Riapertura finale | Impronta SHA-256 corretta, testo aggiunto conservato, collegamento di parola e tratto alla stessa parte a 3.650 ms |

La variante di prova del modulo core usa due [identità AndroidKeyStore](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/transfer/PeerTestIdentity.kt) generate per l'esecuzione e due connessioni TLS 1.2 con verifica reciproca. Il banco consegna i certificati pubblici e collega i due indirizzi di loopback degli emulatori tramite ADB. Il nuovo [flusso a blocchi](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/transfer/MediaBlockStream.kt) riceve un canale già autorizzato dal chiamante. Il protocollo della nota sintetica usa materiale di prova riproducibile, separato dalle identità TLS. I byte della registrazione vengono letti sul canale privato. La prova non avvia il companion o il servizio Pampa.

### Ripetizione in laboratorio

Usare due emulatori isolati con l'APK di test `dev.pampa.pampanotes.core.test`. L'app Quaderno installabile conserva il proprio manifesto senza permesso Internet. In assenza di parametri il metodo `PeerMediaDeviceTest#resumeAfterAnInterruptedConnection` esegue un controllo sullo stesso Android. Per l'esperimento tra due emulatori si usano `notebookRun` con un UUID nuovo, `notebookSide` con il lato `a` o `b`, e `notebookStep` con la fase.

1. Eseguire `create` su entrambi i lati. Passare all'altra installazione il solo certificato pubblico `local.der` come `peer.der`, verificando i byte. Ogni lato usa la propria sottocartella privata `no_backup/qn-peer-<UUID>-<lato>`.
2. Avviare `serve` su `a`. Leggere la porta temporanea da `listening` e predisporre un unico collegamento ADB locale con porte riservate alla prova. Non pubblicare un servizio sulla rete.
3. Sul lato `b` eseguire `fetchCut`, poi `fetchRest` in una seconda invocazione, con `notebookPort` impostato alla porta locale di destinazione. Attendere anche il completamento di `serve`. Verificare che ogni esito `notebookVerified` riporti fase, UUID e lato corretti.
4. Anche dopo errori, rimuovere soltanto il collegamento predisposto per il test e invocare `clean` sui due lati prima di reinstallare l'APK. Verificare entrambe le conferme. Per invertire le parti usare un altro UUID.

Nella prima prova il riavvio del collegamento ADB fra le due fasi ha interrotto il servizio ADB privato. Dopo aver ripristinato il banco, la pulizia è stata verificata su entrambi i lati. Tenendo attivo il collegamento di laboratorio per la durata del test sono riuscite le due connessioni separate in ciascuna direzione. La disponibilità su LAN senza computer, la scoperta locale, Tailscale, la gestione delle chiavi Account e il comportamento con schermo spento vanno ancora verificati.
