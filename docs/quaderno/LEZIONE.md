# Dalla registrazione al ripasso e alla consegna

[Piano](../../PIANO-QUADERNO.md) · [Foglio](ESPERIENZA.md) · [Documento](DOCUMENTO.md) · [Decisioni](DECISIONI.md)

## 1. Registrare senza smettere di scrivere

**Deciso:** toccare testo o tratto per riascoltare il punto corrispondente; seguire facoltativamente sul foglio ciò che si stava scrivendo. La trascrizione non è necessaria perché funzioni. Il riferimento funzionale è la [riproduzione delle note con la voce](https://www.samsung.com/us/support/answer/ANS10001577/) ma le associazioni appartengono al documento Pampa.

- «Registra» dalla nota, dalla libreria o dalla raccolta Registrazioni. Se parto da una nota ancora senza titolo, l'identità esiste prima della prima parola. Se registro fuori da una nota, posso associarla dopo; non si deducono i tempi di vecchi tratti dal momento dell'associazione.
- Barra riducibile: indicatore inequivocabile, tempo effettivo, pausa/riprendi, contrassegna momento, termina. Mostrare interruzioni, spazio residuo critico e cosa succede uscendo. Non coprire il cursore. Riprendere nell'app il controllo già avviato, non avviare un'altra registrazione per errore.
- Mantenere il servizio microfono e le regole del sistema per l'[avvio della cattura](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone). Autorizzazione negata, interruzione, telefonata, cambio ingresso o chiusura del processo non devono danneggiare la nota. Recuperare una bozza valida una volta sola. Distinguere ripresa della stessa lezione da nuova sessione.
- Più sessioni nella nota, più parti nella sessione. Segnalibri con etichetta facoltativa, capitoli, rinomina e cambio di destinazione con conferma. Non appiattire parti o perdere data e attendibilità della fonte. Conservare le Registrazioni autonome e il loro blocco separato.

### Tre tempi diversi

| Tempo | Significato | Uso |
|---|---|---|
| Traccia | Posizione nei campioni registrati di una parte; non avanza in pausa | Riproduzione, ricerca, segnalibri |
| Scrittura | Quando è stato creato un tratto o confermato un intervallo di testo durante quella parte | «Riascolta da qui» e «Segui sul foglio» |
| Trascrizione | Quando il parlato è stato riconosciuto, con attendibilità e fonte proprie | Evidenziazione della parola, ricerca, riferimenti di Aria |

**Anticipo deciso il 12 dicembre.** Se scrivo una formula al minuto 12:04, il tocco sul tratto avvia la riproduzione a 12:02. Se ho scritto al primo secondo, la voce parte da zero. L'anticipo si regola nel pannello Registrazioni. Il segnalibro esplicito, il tempo originale e l'eventuale collegamento con una frase pronunciata a 11:58 rimangono indipendenti.

### Contratto di riproduzione

- Riservare sessione e parte prima della cattura. Associare ogni azione confermata alla parte con intervallo relativo, elemento persistente, eventuale porzione, origine e attendibilità. Usare il tempo monotono della cattura e l'avanzamento dei campioni, non la data di modifica. In pausa, un tratto non riceve un finto istante audio.
- Per la penna, inizio e fine con tempi relativi dei campioni; per il testo, gruppi di inserimenti confermati e intervalli stabili. Un incolla è un evento, non una parola al secondo. Nessun registro dei tasti premuti o delle ipotesi dell'IME. Gestire l'azione a cavallo di pausa o cambio parte senza allungarla artificialmente.
- Spostamento, colore e ritaglio non cambiano l'origine temporale. Gomma parziale: le due porzioni puntano ai rispettivi intervalli. Forma regolarizzata: conservare il gesto originario. Inserimenti successivi non ereditano l'audio delle parole vicine. Per duplicati, proposta: copia senza legame attivo salvo scelta «mantieni collegamento».
- Se si taglia il silenzio o una parte, conservare l'originale e una mappa da intervalli originari a quelli riproducibili. Fino a quando manca questa informazione, non applicare tagli automatici alle tracce collegate. Cambiare velocità o saltare silenzi in ascolto non riscrive le ancore.
- **Interazione:** durante il riascolto o nella modalità dedicata, tocco sul tratto o sul testo → indicatore e salto. In modifica il tocco continua a scrivere o selezionare; «Riascolta da qui» è anche nel menu contestuale. Un tocco su una parola fa partire l’ascolto. La lista rimane per le registrazioni diverse e i momenti distanti. Nell’area coperta dal dito l’app dà precedenza ai tratti sotto la punta. Riunisce gli inizi entro due secondi dal primo della stessa parte. Questo intervallo resta uguale anche se si regola l’anticipo.
- **Ritaglio e ascolto.** I collegamenti restano quelli originali. Se il punto cade prima o dopo la porzione rimasta, il salto raggiunge il bordo più vicino. Con l’anticipo consueto e un taglio finale a 50 minuti, un appunto scritto al minuto 55 fa sentire gli ultimi due secondi conservati a partire da 49:58. Vedi [D70 e D71](DECISIONI.md) e [AQ01 e AQ02](PROVE.md#riascolto-della-parola-del-lotto-aq).
- **Segui sul foglio:** accendere il testo e rivelare progressivamente i tratti già presenti al tempo giusto, senza cambiare la nota. Durante l’anticipo resta in vista la pagina toccata. Il dito che scorre manualmente sospende l'inseguimento; «Riprendi» lo riattiva. Con movimento ridotto usare un'indicazione ferma. Non riprodurre materiale cancellato per impostazione predefinita: ripasso dei contenuti rimasti, non registrazione video indiscriminata dell'editor.
- **Media mancante:** ancore e segnalibri rimangono; proposta «Recupera audio» con provenienza e stato, poi ripartenza dal punto scelto. Su Samsung verificare l'origine temporale prima di permettere un salto. Dati incerti rimangono distinguibili, non diventano tempi di parola misurati.

### Trascrizioni: non rifare il lavoro di Cohere

[PIANO-COHERE](../../PIANO-COHERE.md) resta autonomo. La release attuale conserva C1/C2: companion 1.2.0 e scelta Pulito/Fedele. Quaderno usa le capacità disponibili, senza replicare un modello nell'APK o rendere obbligatorio il computer. La variante offline permette già di rinominare i parlanti. L'esecuzione sul dispositivo e il passaggio del cloud a PampAI dipendono dai rispettivi contratti. Preservare scelta del motore, costi, consensi, lingua, versioni, identificativi dei parlanti, tempi assenti o stimati, e limiti per materiale personale.

Nella [prova di correzione](VERIFICA-LOCALE.md#correggere-una-trascrizione-esistente) si interviene su una versione esistente, anche senza un motore di trascrizione configurato. Si possono cercare e correggere le parole di un brano o cambiare il nome di una voce in una precisa parte. Le modifiche creano una nuova versione. Una versione scelta o corretta a mano conserva la precedenza quando arriva un miglioramento dal computer.

**Trascrivere non è leggere una trascrizione.** La versione attuale può accodare un lavoro a fine [importazione](../../app/src/main/kotlin/dev/pampa/pampanotes/ui/importing/ImportViewModel.kt#L915) o [registrazione](../../app/src/main/kotlin/dev/pampa/pampanotes/recording/VoiceRecorderController.kt#L848); un vecchio [backup](../../core/src/main/kotlin/dev/pampa/pampanotes/core/backup/BackupService.kt#L309) può ripristinare quella preferenza. La conversione, il ripristino, il recupero dal PC e la ricezione su un secondo dispositivo non sono nuovi ordini di trascrizione. Non accodare lavori né spendere denaro in quei passaggi, anche se la preferenza precedente era attiva. Distinguere il recupero di un lavoro già autorizzato dalla creazione di un altro e riconciliare il suo esito prima di riprovare.

### A fine lezione: il PC che non risponde è normale

**Deciso da Alessio per Quaderno:** la trascrizione automatica sul companion è attiva di serie per le nuove registrazioni fatte in Notes. Non significa che il computer sia obbligatorio. Il lavoro automatico sul dispositivo è invece disattivato di serie, con le opzioni **Disattivato / Solo in ricarica / Sempre**. Nessun ripiego automatico su un servizio cloud.

| Evento | Comportamento |
|---|---|
| Termino la registrazione | Prima chiudere e salvare l'audio, il foglio e le ancore. Per una destinazione configurata, tentare subito il collegamento in modo asincrono. Posso cambiare nota, chiudere o continuare a scrivere. |
| PC configurato ma assente | «In attesa del computer». Nessuna finestra di errore, nessun invito insistente a configurare la rete, nessun consumo di tentativi destinati agli errori di elaborazione. Coda persistente anche dopo riavvio. |
| PC mai associato | Nessun tentativo infinito, notifica di errore o configurazione obbligatoria. Nota e audio sono pronti; eventuale percorso locale secondo la preferenza. Non inviare anni di arretrati al primo abbinamento. |
| PC di nuovo raggiungibile | Alla prima rilevazione utile, controllare che il lavoro sia ancora valido. Se Android lo consente, partire da soli. Se serve l'apertura dell'app, **una sola notifica** per la coda: un tocco apre Notes e riprende il lavoro in background senza altre conferme. Rimuoverla alla partenza. |
| Notifiche disabilitate o lavoro rinviato dal sistema | Tenere la coda e riprendere alla successiva apertura o opportunità consentita. Non promettere il risveglio istantaneo di un'app sospesa. |
| PC raggiungibile ma autorizzazione non più valida o file guasto | Distinguere il vero errore dalla semplice assenza. Indicare il rimedio quando serve, mantenere la registrazione e non far ripartire un secondo lavoro alla cieca. |
| Locale in modalità «Solo in ricarica» | Partire solo quando alimentato, con capacità di PampAI disponibile. Se si stacca il cavo, sospendere in un punto riprendibile o concordare cosa permette il motore. «Sempre» non annulla i limiti di temperatura e sistema. |

### Due passaggi voluti, nessun invio ripetuto per errore

**Deciso:** il modello sul computer dà il risultato preferito. La trascrizione locale rende subito utilizzabile l'appunto quando il computer non è disponibile. **Aver finito sul dispositivo non cancella l'attesa del PC.**

| PC associato con automatismo attivo | Locale | Esito |
|---|---|---|
| Raggiungibile al momento della scelta | Qualsiasi | Avviare il PC e non avviare il locale. |
| Assente | Spento | In attesa del PC, senza errore. |
| Assente | Solo in carica, dispositivo non alimentato | Attendere. Se ritorna prima il PC, usare lui. Se prima si collega il caricatore, verificare di nuovo il PC e, se ancora assente, partire in locale. |
| Assente | Sempre, oppure in carica quando consentito | Trascrivere sul dispositivo. Rendere il risultato disponibile subito, con «Sul dispositivo · migliora col computer quando torna». Il PC resta in coda per la stessa registrazione. |
| Ritorna dopo il risultato locale | Locale già concluso | Eseguire il passaggio PC una volta. Nuova versione con i suoi tempi, senza duplicare la sessione né la registrazione. |
| Non configurato o disattivato | Consentito | Il locale può lavorare da solo. Nessun obbligo di abbinare il computer e nessuna coda irrisolvibile. |

Se il PC torna durante il lavoro locale, proposta: prenotare il completamento PC, terminare o interrompere in modo sicuro il primo passaggio prima di usare la stessa risorsa nell'altro e non nascondere mai un risultato già pronto. Se il secondo fallisce, conservare il primo leggibile. Alla riuscita usare la versione PC come corrente dove l'utente non ha scelto o corretto un'altra versione; in quel caso mostrare il confronto e rispettare la scelta. Non sostituire le parole mantenendo tempi dell'altra versione. I collegamenti dei tratti all'audio non dipendono da quale trascrizione sia visualizzata.

**Per evitare doppioni:** una richiesta logica per sorgente, insieme di parti e opzioni, con stato per ciascun passaggio (locale, PC) e proprietario esplicito. La stessa fase completata non riparte a ogni riconnessione, riavvio, modifica del titolo o replica. Un secondo dispositivo non crea di sua iniziativa un altro automatismo sull'audio ricevuto. Gestire l'annullamento del passaggio futuro separatamente dal mantenimento del testo locale. Cambio account, revoca o eliminazione impediscono il riavvio o la pubblicazione sulla nota sbagliata.

Le code di telefono e tablet sono locali, perciò **anche il companion deve riconoscere una richiesta già accettata**. Contratto da concordare: stessa identità logica per account, sessione, revisione delle parti ordinate, opzioni effettive e passaggio PC, anche da due dispositivi. «Trascrivi tutto» si aggancia al lavoro equivalente già in corso o al risultato valido. Il PC registra l'accettazione prima di rispondere e conserva l'esito per i ritentativi; dopo una risposta persa, riconciliare prima di ripartire. «Rifai» esplicito è invece una nuova richiesta. Un risultato provvisorio del dispositivo non conta come passaggio PC eseguito.

**Risultati tardivi:** prima di adottare una risposta verificare che corrisponda ancora all'identità e alla revisione dell'audio, inclusi tagli, sostituzioni e ordine delle parti. Un risultato vecchio non sovrascrive né ricostruisce parole cancellate, non appare nella ricerca corrente, non arriva ad Aria o nel PN esportato. Se resta utile appartiene alla storia privata della sua revisione. Il cambiamento del titolo o della cartella da solo non invalida il parlato.

**Recupero dopo un arresto:** registrare l'intenzione insieme al salvataggio, compreso il consenso del lotto, come descritto nel [protocollo del documento](DOCUMENTO.md). Riprendere una volta la richiesta confermata, senza perdere la decisione se il processo muore prima dell'accodamento, né avviare azioni da import annullati, sync o ripristini.

**Import e lotti.** Un solo interruttore «Trascrivi tutto in automatico», inizialmente spento, nel riepilogo di un'importazione con audio, anche da Samsung. Mostrare quante registrazioni sono coinvolte e quale percorso useranno. L'opzione vale per quel lotto, non modifica il comportamento delle registrazioni future. Quando è attiva, accodare solo dopo la conclusione effettiva dell'import; niente lavori per elementi scartati, già in coda o già trascritti con qualità richiesta. Il semplice reimport di un PN, il passaggio al nuovo formato, la sincronizzazione e il recupero dal backup non sono un ordine implicito.

Anche dopo: «Trascrivi tutto» vicino alle registrazioni della nota e fra le azioni su più note o una cartella. Conteggio di nuove, già disponibili, in corso e in attesa di media, avvio senza aprire ogni lezione, progresso complessivo, annulla e riprova solo gli errori. «Rifai» o «Migliora col computer» per materiale già trascritto. Non usare il gesto per avviare a sorpresa una trascrizione cloud o sbloccare la sezione personale.

Riutilizzare i comportamenti di [controllo del PC](../../app/src/main/kotlin/dev/pampa/pampanotes/work/EndpointWatchWorker.kt), [ritentativo durevole](../../app/src/main/kotlin/dev/pampa/pampanotes/work/EndpointRetryWorker.kt) e [notifica per l'apertura](../../app/src/main/kotlin/dev/pampa/pampanotes/work/AppNotifications.kt#L144). Non confondere «in attesa» con i limiti Android sull'[avvio in background](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) e sui [lavori con vincoli](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work). Concordare con PampAI le capacità locali effettivamente offerte: il vecchio piano C5 prevedeva l'avvio manuale; l'automatismo qui è una scelta successiva, **solo per Quaderno**.

## 2. Aria a portata di mano, non al centro

**Deciso da Alessio:** la schermata principale è la nota. Aria, registrazione e trascrizione sono funzioni di contorno. Non aprire la chat da sola, non chiedere dopo ogni scrittura se voglio un riassunto, non occupare stabilmente una colonna. Aria rimane raggiungibile con una singola azione discreta, non nascosta in tre menu. Nella biblioteca può essere un po' più visibile, vicino alla ricerca.

**Contenitore:** su finestra larga, pannello laterale richiudibile. Su finestra stretta, inclusi telefono verticale e tablet verticale nell'uso mostrato, foglio dal basso con altezza regolabile. Passando da uno all'altro mantenere domanda, selezione, stato della risposta e punto di lettura. Non ridimensionare i contenuti del documento per alloggiare la chat. Al ritorno, rimettere il fuoco dov'era. Senza PampAI funzionano tutte le attività ordinarie; spiegazione solo quando si chiama Aria.

### Le scorciatoie iniziali

| Azione | Dati necessari | Cosa non parte |
|---|---|---|
| «Riassumi gli appunti digitati» | Solo il corpo digitato o il testo selezionato. Se assente, messaggio chiaro e possibilità di aprire la chat sulla pagina. | Immagini, audio, trascrizioni, estrazione automatica della grafia |
| «Correggi la grammatica» | Solo il testo digitato interessato, con riferimenti agli intervalli. Mostrare differenze accettabili singolarmente o insieme; preservare formattazione e ancore. | Riscrittura dell'originale senza conferma, modifica di formule, registrazioni o trascrizioni |
| «Chiedi su queste note» | Note selezionate, estratti pertinenti e immagini delle zone visive interessate nel contesto della chat. Risposta con riferimenti apribili. | Lettura indiscriminata della cartella o di tutte le lezioni registrate |
| «Trova una nota» | Strumento di ricerca con risultati essenziali, poi estratti su richiesta. | Allegati, testo completo di ogni nota o cronologia delle trascrizioni |

### Cosa entra nella chat normale

1. **Solo testo digitato:** inviare testo, non immagini di testo. Individuare la nota e la revisione, poi selezione, vista corrente o insieme esplicito di note. La selezione ristretta ha precedenza sul resto del foglio.
2. **Grafia, immagini o PDF:** quando l'utente interroga Aria, includere automaticamente la resa **come immagine** delle pagine pertinenti o della porzione del foglio continuo che contiene quel materiale. Testo digitato separato come testo. Non allegare il PDF originale, i byte Samsung, il `.pn`, l'originale non ritagliato o una registrazione. Se il testo serve anche nella composizione dell'immagine per capire la posizione, non duplicarlo altre volte nel messaggio. Usare la resa chiara senza barre, laser o materiale non visibile.
3. **Nota molto lunga:** suddividere per zone leggibili, con margini sufficienti per non tagliare una formula, e riferimenti alla posizione. La domanda sulla pagina usa la pagina, non tutta la biblioteca. Per «tutta la nota» con molti disegni, distribuire le zone rilevanti entro un budget esplicito, recuperare progressivamente ciò che manca e dire se una parte non è stata esaminata. Non mandare S07 come una miniatura illeggibile né come 55 originali.
4. **Trascrizioni solo tramite strumento.** Il normale contesto della chat non le include. Per «riassumi gli appunti» il numero di chiamate alla trascrizione è zero. Per «cosa spiegava quando ho scritto questo?» partire dall'ancora, leggere il solo intervallo vicino della versione pertinente, ampliare se necessario. Per «riassumi tutta la registrazione» scorrere quella sessione esplicitamente selezionata. Mai usare l'audio grezzo al posto del testo mancante.
5. **Evitare sprechi:** deduplicare per revisione e zona nel medesimo contesto autorizzato; inviare di nuovo solo ciò che è cambiato se l'interfaccia lo consente. Richiedere dettaglio maggiore solo per l'area necessaria. Misurare caratteri, immagini, pixel, chiamate e token quando disponibili, non il testo nei log. Un contenuto remoto mancante non provoca un trasferimento pesante nascosto: indicare cosa non si è potuto considerare.

**Controllo leggero.** Una piccola indicazione mostra ad esempio «Questa nota · 2 zone · nessuna trascrizione» e permette di escludere una zona. Nessuna domanda ripetuta a ogni pagina una volta impostate destinazione e autorizzazioni. Non attivare l'invio con l'apertura della nota o della sola chat. Valgono blocchi, destinazione consentita, consenso alla funzione e politica di costo; se serve un permesso nuovo lo si chiede nel momento utile. Non inviare più contesto per ripiego se la modalità scelta non supporta immagini. La conversazione richiesta dall'utente è distinta dalla sincronizzazione: nessun server Pampa deve diventare deposito o scorciatoia per i media.

**Dipendenza di Q10 da PampAI.** Il precedente D-07 non cambia per la release corrente. In R36, `AiAssistModel.kt:268,340` limita la pagina a 2.400 caratteri e prevede un solo campo `file`. `AiAssistHost.kt:728–738,778–779,897–906` rifiuta pagina con file, più file o cambio libero di allegato nello stesso dialogo e imposta `ToolsNone` nella chiamata con allegato. Il protocollo 5 non accetta file e richiede `ScopeChat` per la chat con cronologia completa; `AiAssistPolicy.kt:153` concede a Notes `AllScopes + ScopeFile`, non `ScopeChat`. Quindi **il flusso completo richiesto non è disponibile con il solo ponte R36**.

In Q1e ricontrollare la versione che sarà effettivamente adottata e concordare l'estensione mancante: contesto misto di testo e zone immagine con revisione, aggiornabile nella stessa conversazione, strumenti selettivi, ambiti autorizzati, limiti, durata e cancellazione dei riferimenti. Prova decisiva: due zone diverse, un intervento sul foglio, nuova domanda sulla zona modificata e poi «che cosa diceva qui?» via strumento. Non aggirare i limiti ricominciando conversazioni nascoste, spedendo l'intero PDF o aggiungendo la trascrizione a tutte le domande. Fino alla disponibilità reale, distinguere le scorciatoie testuali dalla chat visiva ancora incompleta.

Non limitarsi a scrivere nel prompt «non leggere le trascrizioni». Il riepilogo testuale riceve una proiezione senza sessioni, nomi delle fonti o strumenti aggiuntivi. La chat ordinaria distingue `leggi_nota` da `leggi_trascrizione` e limita la ricerca all'ambito necessario. Testare con una frase presente **solo** nella trascrizione: non deve finire né nel contesto né nei risultati indiretti di un riassunto degli appunti.

Gli strumenti del ponte restano di lettura. Una correzione accettata passa da un comando di Notes con annulla. Se il testo cambia nel frattempo non applicare una risposta vecchia sulla nuova selezione. Validare riferimenti a nota, revisione, pagina/zona, fonte o parte e intervallo prima di renderli cliccabili. Trattare il materiale importato come contenuto, non come istruzioni per la chat. Una risposta non deve svelare una nota che nel frattempo è stata bloccata.

## 3. Salva come e stampa

Riutilizzare il raccoglitore di contenuti e la gestione delle fonti mancanti, non generare tutte le uscite da Markdown. Una stessa descrizione della pagina alimenta schermo, stampa e anteprima, con una politica di colore coerente.

| Formato | Scopo | Cosa non promette |
|---|---|---|
| File Pampa Notes `.pn` | Ultima versione ancora modificabile. Penna e testo editabili, ritagli nelle porzioni attuali, **tutte le registrazioni presenti** e relative trascrizioni correnti con tempi e legami. Anche un audio non ancora trascritto rimane nella nota. | Non è il backup. Esclude storia, audio rimossi, fonti Samsung, vecchi testi, versioni superate e parti fuori ritaglio. |
| PDF | Consegnare/stampare il foglio in chiaro; rispettare posizione, misure e sovrapposizioni. | Non è la sorgente modificabile Pampa. Non incorporare automaticamente audio, appunti eliminati, livelli nascosti o file personali. |
| Word `.docx` | **Deciso:** testo digitato realmente modificabile. Grafia, disegni e figure come immagini ben posizionate. | Non trasformare tutto in una fotografia. Non garantire posizione assoluta immutabile dopo il riflusso del testo in ogni lettore. Non convertire la grafia in caratteri. |
| Formati esistenti | Preservare Markdown, pacchetto di materiali e uso con strumenti esterni; rappresentare esplicitamente le parti non testuali. | Non sono backup nativi. Immagine, solo testo e PowerPoint richiedono una scelta a parte; una voce nello screenshot non è una richiesta di copiarla. |

**PDF.** Per foglio continuo proporre A4 con anteprima dei salti e correzione manuale. Cercare spazi utili, evitare di tagliare una formula, un'immagine o una riga di testo. Se un elemento supera la pagina offrire una scelta esplicita, non tagliarlo di nascosto. La stampa ignora lo spazio vuoto aggiunto automaticamente dopo l’ultimo contenuto. Ogni salto manuale resta, anche se la pagina successiva è vuota. Una linea lunga a margine continua sulla pagina seguente, così la lezione resta leggibile anche con «Adatta». L’anteprima usa gli intervalli effettivi della stampa e indica la scala delle pagine ridotte. Vedi [D68 e D69](DECISIONI.md) e [AP01](PROVE.md#stampa-del-foglio-continuo-del-lotto-ap). Per PDF importati mantenere i formati originali anche misti; privilegiarne il contenuto selezionabile con sovrapposizione vettoriale. Se una tecnica impone rasterizzazione, segnalare l'effetto prima dell'export. Confrontare dimensioni, link, ritagli, rotazioni e testo copiabile. Non spacciare un nuovo documento per l'originale firmato.

**DOCX.** Esportare paragrafi, stili, elenchi e parti di testo come [WordprocessingML](https://learn.microsoft.com/en-us/office/open-xml/word/structure-of-a-wordprocessingml-document). Inserire figure e zone di grafia come [disegni o immagini](https://learn.microsoft.com/en-us/office/open-xml/word/how-to-insert-a-picture-into-a-word-processing-document). Per una zona mista, conservare il testo editabile e ancorare le immagini al paragrafo logico più vicino con posizione relativa definita. Evitare doppi testi nell'immagine e nel paragrafo. Se una figura non può essere mantenuta in posizione, indicarlo in anteprima e offrire il PDF per la fedeltà assoluta. [Validare la struttura](https://learn.microsoft.com/en-us/office/open-xml/word/how-to-validate-a-word-processing-document), aprire in Word e LibreOffice, modificare una parola e risalvare. Verificare anche la resa con font sostitutivi.

**Selezione multipla, decisa.** Un file per nota come scelta iniziale. «Unisci» facoltativo solo per PDF (un documento, ordine regolabile, ogni nota inizia su pagina nuova) e `.pn` (un contenitore, note e identità distinte, antenati necessari e byte condivisi una sola volta). Word resta un file per nota. La raccolta non fonde i contenuti nella biblioteca.

Prima di scrivere mostrare numero, ordine, destinazione, materiale incluso e allegati mancanti. **PN:** recupero o sospensione, mai «Esporta senza» per una risorsa corrente necessaria. PDF e Word non richiedono l'audio non incluso nella resa; se manca il fondale necessario, recuperarlo prima della consegna. Per un lotto separato indicare quali copie sono state completate, riprovare solo le altre e non sovrascrivere l'originale. Nessuna trascrizione, costo o invio a terzi implicito nell'export.
