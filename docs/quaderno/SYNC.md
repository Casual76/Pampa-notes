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

## 6. Il computer di casa, opzionale

L'archivio [di oggi](../../companion/archive.py#L113) è un punto di partenza per i byte, **non una copia completa del quaderno**. Il nuovo backup facoltativo conserva generazioni recuperabili di note, struttura della raccolta, tratti, testo, stili, fonti, audio e cronologie private. Non usa la copia ripulita di «Salva come». Deduplicare i byte fra generazioni. Un'app senza companion deve superare da sola le prove ordinarie di sync.

**Recupero scelto da Alessio:** entro sul dispositivo nuovo con Account Pampa. Sul PC già associato autorizzo quel dispositivo, riconoscibile e appartenente allo stesso account; il telefono riceve quanto serve per leggere il backup e risincronizzarsi attraverso la rete ammessa. Nessuna password aggiuntiva per ogni nota. Progettare questa capacità **quando si configura il backup**, non dopo aver perso i telefoni. Deve essere possibile rifiutare, interrompere, riprendere e revocare l'autorizzazione. L'accesso a Registrazioni protette richiede il ripristino della protezione locale, non uno sblocco ereditato. Fino a prova reale non dare per scontato che l'attuale Account supporti il recupero dal solo PC.

- Prima copia: riepilogo di note, spazio, dati protetti e destinazione; dichiarare se il PC custodisce solo contenuto cifrato o può anche elaborare contenuto autorizzato. Il permesso di backup non è permesso di trascrizione.
- Una copia diventa «completa verificata» solo se il manifesto e tutti i byte necessari sono stati verificati. Presenza, `HEAD`, data o numero di file non bastano. Mostrare ultima verifica, nota incompleta e causa. Non espellere automaticamente l'unico originale valido.
- **Recuperare un allegato** integra la revisione corrente per impronta. **Risincronizzare** riparte dall'ultima generazione verificata, poi fonde gli aggiornamenti più recenti. **Ripristinare tutto** è un'azione esplicita con anteprima, nuova area di destinazione e possibilità di tornare indietro. Una cancellazione non deve propagarsi subito a tutte le generazioni del backup.
- Simulare la perdita del tablet: telefono nuovo, versione più recente sul server, audio solo sul PC; poi PC non disponibile. Nel secondo caso il telefono ha solo ciò che è arrivato cifrato. Se tutti i possessori dei media sono persi e non c'è backup, quei media non si possono ricreare. Mostrare questa distinzione prima che l'utente si affidi alla sola sync.
- **Prova separata: PC come unica copia.** Perdere entrambi gli Android e le loro chiavi locali. Da un telefono pulito verificare l'intero recupero autorizzato dal backup, non soltanto l'impronta dei file: decrittazione, cartelle, note, tratti, ritagli, sessioni, voci, registrazioni protette e versioni. Un backup di byte integri che dipenda dalla chiave sparita con il vecchio telefono non permette il recupero. Distinguere «dati copiati», «integrità verificata» e «ripristino provato». Se non c'è una strada di recupero valida, segnalarlo durante la configurazione, non al primo disastro.
