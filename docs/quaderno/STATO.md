# Quaderno · registro di lavoro

[Piano principale](../../PIANO-QUADERNO.md) · [Decisioni](DECISIONI.md) · [Prova locale](VERIFICA-LOCALE.md) · [Criteri di accettazione](PROVE.md)

**Punto di ripresa · 12/12/2026.** Direzione [1 + 3](ESPERIENZA.md). Alessio ha autorizzato l'integrazione con subagenti Astra dopo Q1a. La variante di sviluppo `dev.pampa.pampanotes.quaderno` apre la biblioteca privata, distinta dall'app della release. Il [contratto PN v2](PN-V2.md) descrive i dati prodotti e i limiti attuali. Le prove su dispositivi fisici, la migrazione della biblioteca personale e la pubblicazione rimangono escluse. C2 resta rinviato.

## Prima variante offline verificata

I sorgenti verificati arrivano a `a39de1e` nel worktree Quaderno. Il ramo remoto conserva la documentazione di piano fino a `5652a1c`. I commit di integrazione sono locali. La [guida alla prova](VERIFICA-LOCALE.md) identifica la coppia di APK tramite SHA-256 e spiega come tornare all'app della release. Usare copie di prova, soprattutto per Samsung e per i documenti con audio.

- **Verifica Gradle.** Superati tutti i 2.606 test JVM, senza esclusioni. Il core è stato verificato su `a084092` (2.077 test, di cui 448 Quaderno). Dopo la correzione del passaggio tastiera–penna la suite dell'app è stata ripetuta integralmente (529 test, di cui 256 Quaderno). Il core è rimasto invariato. Sono 704 le prove specifiche di Quaderno. Incluse le prove sui 21 archivi, il lotto da 300 MiB di trascrizioni, l'[allegato da 1 GiB](PROVA-PN.md) e il server temporaneo su loopback per la compatibilità della release.
- **APK e analisi.** Assemblati Quaderno, i suoi test e il debug ordinario. Lint ha rilevato zero errori, 2 avvisi core e 236 app, inclusi quelli sul codice preesistente. Nei percorsi di Quaderno figurano 11 suggerimenti KTX, 4 sulla stima dello spazio disponibile e 1 su un attributo del manifesto per API 33 e successive. Verificati firma di debug, identificativo distinto, assenza del permesso Internet, integrità ZIP e allineamento a 16 KiB delle 16 librerie native. Il controllo della variante ha respinto il debug ordinario. Engine Doctor conferma R36.
- **Android.** Verificati gli APK installati sui due emulatori AOSP confrontando le impronte di app e test. Android 8.0 ha superato 20 prove su 20. Android 11 ha superato 19 prove su 20 durante l'ottimizzazione del codice e 20 su 20 alla ripetizione integrale. Il [problema di avvio del PDF](#limiti-dellemulazione) resta aperto. Le prove includono eventi simulati di penna e tastiera, ritaglio dopo rotazione, file AAC e ripresa del trasferimento locale. Nessuna prova sulla rete tra dispositivi o su hardware Samsung.
- **Compatibilità.** Su Android 8 la lettura AAC si ferma prima di richiedere un campione oltre la fine della traccia, mantenendo la verifica dei tempi. Il controllo dei rientri di un elenco con scritture da sinistra e da destra è stato ripetuto sul sistema Android. Su API 26 e 27 la simulazione di `AndroidBidi` in Robolectric 4.17 restituisce una direzione costante.
- **Canali locali.** Le prove del [recupero da PC](SYNC.md#8-recupero-da-una-sola-copia-simulata) usano credenziali di prova e una chiave disponibile. La [replica incrementale](SYNC.md#9-quanto-costa-aggiungere-un-punto) confronta invio completo e modifica sulla stessa nota aggiornata, verifica il ripiego davanti a un indice troppo grande e mantiene distinti i media già posseduti da quelli appena aggiunti. L'app non si collega ad Account, al companion, al Worker o a PampAI.

I [riscontri per T01–T25](PROVE.md#risultati-parziali-della-prima-integrazione) distinguono i percorsi già provati dalle condizioni che rimangono da verificare. I prossimi confronti di fedeltà richiedono le cinque zone S18 e la calibrazione S01. Restano aperte la scelta sull'inserimento dei PDF e delle foto (U08) e quella sul punto di riascolto (U10).

## Separazione dalla release

- Worktree dedicato `quaderno`, ramo `t3/notes-quaderno`, base `c831543cad5f0e046609b76ae5a8164311eed908` da `t3/cohere-transcribe`. Riferimento engine R36 `9ef28de4`. Per la ricognizione sono state lette le sorgenti già disponibili alla stessa revisione. Nessun aggiornamento del submodule.
- La grande release segue [il proprio stato](../../STATO.md) e [il piano Cohere](../../PIANO-COHERE.md), non questo registro. Non alterare la sua build, i suoi artefatti, l'identità delle installazioni, il calendario, il companion 1.2.0 o le autorizzazioni per il tablet. Q0 non concede un via su nessun dispositivo.
- Prima di ogni attività verificare che la radice del worktree di lavoro sia quella del progetto Quaderno e che il ramo sia `t3/notes-quaderno`, non quello della release. Prima del passaggio ai dati effettivi riallineare il piano con la release realmente distribuita e ricontrollare i contratti dell'engine. Non integrare nel verso opposto senza decisione esplicita. Preparare dati, identificatori di prova e servizi separati; una firma o un suffisso di prova potrebbero richiedere abilitazioni specifiche per Account e Aria.
- Non conservare in Git note, schermate, file estratti, impronte personali, registrazioni o percorsi agli allegati. I riferimenti privati non sono fixture pubbliche. Le sigle S01–S21 seguono l'ordine originale e si possono ricontrollare con le 21 combinazioni strutturali del registro. I documenti non costituiscono un backup degli allegati.

## Avanzamento

| Fase | Stato | Cosa manca per cambiare stato |
|---|---|---|
| Q0 | Piano consegnato e revisionato | Autorizzato l'avvio dell'integrazione |
| Q1a | Tre tavole mostrate; direzione 1 + 3 | Nessun'altra prova grafica richiesta; dettagli non definitivi |
| Q1b–e | Prove locali eseguite | [Misure sul contenitore](PROVA-PN.md), geometria, 21 archivi e ricezione simulata. Attese verifiche hardware, visive e di interoperabilità |
| Q2 | Primo salvataggio operativo | PN privato, recupero delle generazioni preparate, v1 su copie, gestione dei conflitti e copia corrente. Da verificare gesti ancora in memoria e perdita di alimentazione |
| Q3 | Percorso offline esercitato | Libreria, foglio, testo, grafia, foto, modifica, chiusura, riapertura, copie e gruppi. Manca la prova d'uso quotidiano su hardware reale |
| Q4 | Strumenti collegati | Dock e ruota, filtri, lazo, geometria, laser e tema. Restano comportamento della S Pen reale e misure di latenza |
| Q5 | In sviluppo | Testo dal margine, stili di paragrafo, elenchi, ricerca e sostituzione, carta, copertine, foto, pagine e PDF. Restano confronti di impaginazione fra dispositivi e scelte U08 |
| Q6 | Lettura e conversione parziale | [Campioni](CAMPIONI.md). Riconosciuta la stessa fonte anche dopo modifiche locali. Mancano almeno cinque ritagli S18, calibrazione S01, confronto dell'intera resa e riconciliazione fra versioni diverse |
| Q7 | Cattura e lettore locali integrati | Tempi, segnalibri, bozze, pause, velocità e registro durevole delle richieste con autorizzazioni di prova. Restano microfono e interruzioni su hardware, associazione, motori e notifiche |
| Q8 | Esportatori collegati | PN, PDF, DOCX, anteprima di stampa Android. Sfondi PDF e porzioni di grafia molto dense possono diventare immagini nella resa. Restano verifiche Microsoft Word, provider esterni e stampanti fisiche |
| Q9 | Prove isolate | Replica cifrata senza media, fusione a tre vie, trasferimento per blocchi e [recupero da PC simulato](SYNC.md#8-recupero-da-una-sola-copia-simulata). Mancano rete fra Android, gestione delle chiavi Account, server Notes e companion reali |
| Q10 | Pannello e ricerca locale | Anteprima di testo e zone grafiche su richiesta. Nessun invio, risposta del modello o integrazione reale con gli strumenti di PampAI |
| Q11 | Non avviata | Esiti, migrazione reversibile su copie, approvazione dedicata |

## Registro sintetico

| Data | Fatto | Evidenza e limite |
|---|---|---|
| 11/12 | Analisi del materiale fornito | [21 archivi in sola lettura](CAMPIONI.md). Dati strutturali, non attestazione di fedeltà grafica. Riferimenti visivi di ruota, libreria, copertine e selezione. |
| 11/12 | Ricognizione app ed engine | [Mappa del codice](BASE.md). Due verifiche indipendenti in lettura su archivio/sync e penna/editor/voce. Nessun nuovo test di produzione. |
| 11/12 | Definizione del prodotto | [D01–D31](DECISIONI.md) e scelta delegata sulle trascrizioni. Correzione essenziale: il tasto mostra la ruota **al rilascio senza contatto**, non alla pressione o dopo un tempo prefissato. |
| 11/12 | Tracciamento | Alessio ha autorizzato ramo, commit e push della sola documentazione, senza PR. Non è un via per implementazione, prove fisiche o pubblicazione dell'app. |
| 11/12 | Revisione indipendente di Q0 | Recepiti i rilievi su code preesistenti, protezione delle cartelle, recuperabilità del backup, contratto Aria, impaginazione identica, fonti nascoste, prove di fedeltà e ordine delle verifiche. Si tratta di requisiti di progetto, non di difetti già corretti nell'app. |
| 11/12 | Revisione aggiuntiva D25–D31 | PN corrente senza omissioni; recupero della richiesta dopo arresto; deduplicazione sul PC tra dispositivi; risultati tardivi dopo tagli audio. Requisiti collegati a T19, T20 e T23–T25. |
| 11/12 | Ricontrollo | Confrontati i dati strutturali delle 21 righe con gli archivi (corretta la dimensione di S16), verificati riferimenti interni, tracciabilità delle decisioni e tabelle Markdown. Al termine di Q0 non era ancora iniziato il collaudo dell'app T01–T25. |
| 11/12 | Q1a · [D32](DECISIONI.md) | La 1 è la base, la 3 aggiunge il pannello al bisogno. La 2 è accantonata. Gli artefatti delle tavole non consentono di validare la resa definitiva. |
| 11–12/12 | Prima integrazione su `5652a1c` | Solo worktree Quaderno. Il comando di build della variante è `:app:assembleQuaderno`. Per preparare anche gli strumenti di prova dedicati aggiungere `-PquadernoInstrumented=true :app:assembleQuadernoAndroidTest`. Ogni invocazione passa da gradle-slots. |
| 12/12 | Lettura e riapertura su copie temporanee | Il controllo iniziale degli ZIP ora riconosce i 148 byte finali degli archivi Samsung soltanto se corrispondono al record interno. Ogni originale resta fuori dal repository. |
| 12/12 | Verifica sintetica PDF e Word | PDFium ha verificato due pagine RGB. python-docx ha modificato e risalvato testo formattato e ancoraggio. LibreOffice Writer 24.2.7.2 ha riaperto e risalvato entrambe le versioni e creato PDF con testo leggibile. Nessuna prova Microsoft Word. |
| 12/12 | Prima integrazione verificata in locale | `49609a7` per compatibilità API 26–28 e controllo della disponibilità dei permessi di rete, `78bfce0` per il nucleo e `9aa53ec` per l'app. Gradle ha eseguito 2.010 test del modulo core e 482 dell'app, tutti superati senza esclusioni, inclusi i 21 archivi privati e la prova locale del vecchio relay. I test Quaderno in queste suite sono 381 e 209. Il relay è stato avviato soltanto sul loopback per la suite preesistente. |
| 12/12 | Verifiche dell'APK di sviluppo | Assemblate variante Quaderno, test dedicati e debug ordinario. Lint senza errori, con 2 avvisi core e 242 app, compreso il codice preesistente. Controllati manifesto, firma di debug, allineamento ZIP e librerie native a 16 KiB. Engine Doctor conferma R36 e submodule pulito. |
| 12/12 | Emulatore AOSP API 30, variante separata | 14 prove strumentali superate insieme su `9aa53ec`. Eventi sintetici di stilo e tastiera, appunti riaperti, PDF isolato, esportazione corrente, audio sintetico e trasferimento tra cartelle private. A mano sono state verificate creazione, modifica, copertina, disegno col dito, tema, anteprima di stampa e ricerca Aria in due larghezze. |
| 12/12 | Modifica e importazione su `fe1557c` | Lazo con anteprima e conferma, copia e incolla di testo e foto, import audio, riepilogo PN con voce, controllo dell'originale Samsung. Il passaggio mirato comprende 422 test core e 252 app, inclusi nove controlli sul deposito cifrato allora in sviluppo, integrato in `57075a2`. Tutti superati, senza esclusioni. Superate insieme le 18 prove sull'emulatore, compresi i comandi tardivi della tastiera, la rotazione seguita da ritaglio pulito e l'importazione AAC sintetica. |
| 12/12 | Scrittura quotidiana e lezione lunga | Sette aperture con cartelle, carta, copertine e appunti diversi, ricerca e riapertura di una raccolta in ordine inverso. La cattura di un'ora simulata ha elaborato 180.000 blocchi da 320 campioni esatti, pausa a metà, WAV di 115.200.044 byte. I campioni marcati, il testo, i tratti e i segnalibri riaperti coincidono a 20, 1.800.000 e 3.599.980 ms. Nessuna misura del ritardo acustico o del microfono fisico. |
| 12/12 | Da «Salva come» a «Importa» | Creata la nota sintetica «Ottica» su Android 8. Salvati PN, PDF e Word mediante il selettore di sistema. PDFium ha estratto «Luce e onde» dalla pagina chiara. Verificata la modifica del paragrafo DOCX e la riapertura con LibreOffice. Il PN da 968 byte è stato copiato a mano nel Download dell'emulatore Android 11 e indicizzato dal sistema. Dopo «Importa» e l'aggiunta di «e lenti», la nuova nota ha conservato il testo alla riapertura. Controllati identità distinta, presenza della nota precedente e impronta invariata del file ricevuto. Questa prova non esercita la sincronizzazione. |

## Riscontri delle revisioni

- Il recupero PN verifica base, parte già scritta e registro di pubblicazione prima di completare un salvataggio interrotto. La compattazione controlla i CRC e le impronte. La copia pulita usa file temporanei univoci e controlla la revisione anche dopo l'apertura della destinazione. Gli audio correnti restano obbligatori. Le etichette delle voci con associazioni certe sopravvivono all'esportazione.
- L'editor accorpa l'allungamento del foglio alla scrittura, conferma l'IME prima di un gesto permanente e considera i campioni storici della gomma e del lazo. La ripresa dopo interruzione vocale non ricrea legami orfani. Il ritaglio di foto e stampa usa lo stesso arrotondamento.
- Una conferma tardiva della tastiera viene associata all'identità della pagina di partenza. La selezione di Trova non si estende alle pagine successive. In caso di revisione divergente si può tenere una copia locale. Gli strumenti di Aria rileggono lo stato di accesso e la revisione. Nel nuovo PN privato il testo delle registrazioni risiede in un blocco separato, escluso dalle anteprime testuali di Aria.
- Le prove del trasferimento locale comprendono la revoca durante l'attesa del documento, l'interruzione della preparazione su revisione superata e la riparazione senza sorgente. [Limiti del protocollo di prova](SYNC.md#7-che-cosa-prova-il-codice-locale-del-12-dicembre).
- La logica di coda tratta separatamente consenso del lotto, abilitazione del PC, ricarica, riconciliazione dopo arresto, correzioni dell'utente e versione delle parti. Gli esiti reali di PC e PampAI non sono stati simulati come successi dell'app.
- Le verifiche di ripresa devono distinguere la scrittura completata da un'attività ancora in corso. Il messaggio di errore consente una nuova prova. La prova in VM non garantisce il comportamento durante perdita di alimentazione, blocco di sistema o revoca di un permesso.

### Limiti dell'emulazione

L'emulatore usa la traduzione software della CPU. All'avvio a freddo sono stati osservati riavvii del sistema emulato, scarti di eventi troppo vecchi nella digitazione automatica e superamenti dei 15 secondi per la connessione al servizio PDF isolato. Le sequenze di 36 caratteri in piccoli gruppi e gli eventi di tastiera strumentali sono riusciti. Il motore R36 resta invariato. Notes può effettuare un nuovo tentativo di apertura in un caso di mancata connessione e riusare lo stesso documento per le pagine consecutive. Il successo nelle esecuzioni successive non certifica l'avvio a freddo. La latenza della punta, la consegna del tasto fisico e il microfono reale restano da misurare.

Su Android 11 il servizio di installazione è risultato temporaneamente assente durante un riavvio del sistema emulato. Dopo averne verificato il ritorno, l'installazione è riuscita. Nella prima esecuzione su `a39de1e` è fallito soltanto [il controllo del PDF riaperto dopo la consegna](../../app/src/androidTest/kotlin/dev/pampa/pampanotes/quaderno/NotebookRoundTripTest.kt#L80). La seconda richiesta di connessione è terminata in `PdfSession.connect` prima della lettura della pagina. Era in esecuzione anche `dex2oat32`. Quando quel processo non era più attivo, la suite completa è passata sugli stessi APK. Il singolo test PDF è poi riuscito in due nuove esecuzioni strumentali separate, durate 13,4 e 16,3 secondi complessivi ciascuna. Questi tempi comprendono lettura, due esportazioni e riaperture, mentre il limite di 15 secondi riguarda ogni singola connessione. La concomitanza non basta a dimostrare la causa. Resta necessario controllare la prima apertura di un documento su hardware, senza preriscaldare il servizio.

### Cambio di strumento dopo la digitazione

Nella prova manuale di rientro del PN su Android 11 si poteva tornare alla barra della penna conservando la tastiera aperta. Il sistema indicava ancora la tastiera visibile e collegata al corpo della nota. Compose aveva già tolto il focus e il foglio saltava la richiesta di chiusura. Un'ulteriore prova ha fatto arrivare un carattere fra il tocco sul pulsante e il primo aggiornamento della vista. «Ottica» diventava «OtticaX».

La correzione conferma la parola e disattiva la vecchia connessione al tocco. Al cambio di strumento il foglio richiede la chiusura anche se il focus era già cambiato. Tre prove JVM hanno riprodotto i problemi prima della correzione e sono state rieseguite sulla versione aggiornata. Il controllo strumentale [NotebookInputDeviceTest](../../app/src/androidTest/kotlin/dev/pampa/pampanotes/quaderno/NotebookInputDeviceTest.kt) ripete l'ultima parola in composizione, i comandi tardivi e la ripresa della digitazione.

Su Android 8 sono stati controllati due passaggi dalla tastiera alla penna, entrambi con recupero della superficie disponibile. Negando il permesso del microfono è stato possibile continuare a scrivere nella stessa nota. Il sistema non ha registrato operazioni del microfono. Nella copia privata sono stati verificati testo completo, impronta del contenuto e assenza di bozza o registrazione.

Su Android 11, dopo l'aggiornamento alla variante corretta, è stata riaperta la stessa nota importata. Sia «Torna alla penna» sia Indietro hanno restituito il focus al foglio e nascosto la tastiera secondo il sistema e la geometria della barra. Fra i due passaggi è stata riaperta la tastiera e aggiunta una parola. Il PN privato conteneva il testo aggiornato e il file ricevuto conservava l'impronta di partenza.

## Dipendenze esterne

Fluid Engine R36 rimane fissato. La ricognizione riferita per R37.1 non risolve il legame bidirezionale tra vista, cronologia dei gesti, frammenti e formattazione. Il foglio usa una trasformazione comune e gli strumenti di disegno disponibili senza patch all'engine.

La configurazione Account di Notes espone `notes.sync`, `notes.share`, `notes.relay` e `notes.computer`. Occorre un contratto dedicato per la quantità di dati del quaderno e per autorizzare il primo telefono a partire dal solo PC. Il canale storico R2 non deve essere riutilizzato per la sincronizzazione dei media.

PampAI ha confermato che la proposta P-36b prevede per ora avvio locale da tocco in primo piano e ripresa per punti durevoli. Le modalità automatiche D27 restano una richiesta aperta. Il ponte R36 non consente di scambiare liberamente testo e più zone visive con revisione nella medesima chat con strumenti selettivi. P-45 ed E-124 da soli non promettono questo contratto.

## Regola per i prossimi passaggi

Per ogni lotto registrare data, revisione di partenza e arrivo, decisioni coinvolte, risultato osservabile, prove superate e non eseguite, obiezioni del revisore, problemi rimasti, possibilità di ritorno indietro e prossima autorizzazione. Separare sempre «implementato», «provato sui dati di riferimento», «verificato su dispositivo» e «pubblicato». Una fase ferma in attesa di una decisione non riparte solo perché è cambiata la versione dell'engine.
