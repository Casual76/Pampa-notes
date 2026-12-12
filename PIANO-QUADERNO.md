# Pampa Notes · Quaderno

**Piano di prodotto e di sviluppo · 12 dicembre 2026 · Direzione 1 + 3**

La [prima variante offline](docs/quaderno/VERIFICA-LOCALE.md) si può già provare in una biblioteca separata. Il [registro](docs/quaderno/STATO.md) distingue ciò che è stato verificato su Android dalle prove simulate e dai passaggi ancora aperti.

Apri Pampa Notes e ritrovi l'ultima cartella, con le copertine e le anteprime dei tuoi appunti. Tocchi «Nuova nota» e scrivi subito. Se durante un esercizio devi cambiare colore, cancellare soltanto l'evidenziatore o ritagliare un'immagine, lo fai sul foglio. **Una nota senza registrazioni, trascrizioni o Aria è già una nota completa.**

Quaderno è il nome di lavoro del progetto, non una seconda app. L'obiettivo è sostituire Samsung Notes negli usi quotidiani di Alessio, con un'interfaccia Pampa e un formato nativo indipendente. Non serve replicarne ogni comando.

> **Confine della release.** Il lavoro è in un nuovo worktree sul ramo `t3/notes-quaderno`, basato su `c831543`. La prossima uscita coordinata resta sul piano attuale di Notes e companion. Nessuna modifica di produzione, adozione engine, richiesta di pubblicazione o prova su dispositivo fa parte di questo piano. Anche un anticipo dei lavori richiederebbe una decisione nuova, non un'unione automatica.

> **Priorità (D47, 12/12/2026).** Prima di tutto un'app di note eccellente da usare ogni giorno, al livello di Samsung Notes e OneNote: scrittura, testo, pagine, organizzazione, ricerca, velocità, affidabilità. Le funzioni più di nicchia (conversione Samsung, voce, esportazioni, più dispositivi, Aria) si integrano dopo, come aggiunte. Ordine (D46): le correzioni dalla prova sul Tab S9, poi l'app di note completa e senza difetti, poi le aggiunte, e per ultima una fase grafica dedicata per renderla premium.
> Il nucleo comprende la navigazione di tutta l'app (D48). Visione a lungo termine: dopo le note, anche presentazioni e fogli di calcolo, molto meno prioritari; oggi conta solo non precluderli.

## Per leggerlo senza affrontare tutto insieme

| Se vuoi… | Apri |
|---|---|
| Controllare che le tue risposte siano state capite | [Decisioni già prese e domande ancora aperte](docs/quaderno/DECISIONI.md) |
| Immaginare la Home, la ruota della S Pen e il foglio | [Esperienza, gesti e direzione 1 + 3](docs/quaderno/ESPERIENZA.md) |
| Vedere cosa c'è nei 21 file e cosa rischiamo di perdere | [Inventario Samsung e casi difficili da importare](docs/quaderno/CAMPIONI.md) |
| Capire cosa si può riutilizzare | [Mappa di Pampa Notes e Fluid Engine](docs/quaderno/BASE.md) |
| Capire come si salva, si migra e si recupera una nota | [Obiettivi del documento](docs/quaderno/DOCUMENTO.md) · [PN v2 implementato](docs/quaderno/PN-V2.md) |
| Capire cosa passa da Internet, cosa no e come recuperare dal PC | [Sincronizzazione e backup](docs/quaderno/SYNC.md) |
| Verificare riascolto, contesto di Aria, PDF e Word | [Dalla lezione alla consegna](docs/quaderno/LEZIONE.md) |
| Decidere se una versione è pronta e ritrovare il punto di lavoro | [Prova della variante offline](docs/quaderno/VERIFICA-LOCALE.md) · [Criteri di accettazione](docs/quaderno/PROVE.md) · [Registro del progetto](docs/quaderno/STATO.md) |

## 1. Il prodotto che stiamo progettando

**Biblioteca.** Ultima cartella, percorso in alto per risalire subito, sottocartelle distinguibili, anteprime vere e copertine selezionabili da una raccolta Pampa. Creazione e ricerca a portata di mano. Niente pagina iniziale dedicata alle trascrizioni.

**Foglio.** Continuo verticale a larghezza fissa, bianco di serie, con righe, quadretti o puntini ricordati per cartella. Pagine separate per PDF o quando richieste. Testo dal margine con cursore, dimensioni e stili reali. Niente caselle libere. La penna resta ferma sul foglio, anche se il testo sopra si allunga. Si muove solo se la selezioni.

**S Pen.** Una stilografica che scrive bene prima di tutto. Pressione, inclinazione, altre punte, evidenziatore, gomma filtrabile, lazo configurabile, forme tenendo ferma la punta, laser temporaneo. **Guida visiva** sotto la grafia, stabile fino al ritorno a capo. **Nastro** per ripassare coprendo e scoprendo le risposte, anche sulle note importate. Lo zoom è una lente: a parità di gesto rimane lo stesso spessore. Tasto premuto e contatto → gomma. Rilascio senza contatto → ruota nel punto sotto la penna, oppure spostamento della ruota già aperta. Dito per scorrere, due dita per ingrandire, disegno col dito su richiesta.

**Materiali.** Incollare, posizionare e ritagliare una foto tenendola premuta. Usare un PDF come pagine senza perdere il documento di partenza. Trasformare i file Samsung in note native: prima l'aspetto fedele, poi la modificabilità più ampia possibile. Nessuna scomparsa silenziosa e nessuna dipendenza da Samsung per l'uso successivo.

**Salvataggio.** Nei dati dell'app e nei backup il `.pn` esteso conserva il documento completo. «Altro → Salva come» crea invece **solo l'ultima versione modificabile** con tutte le registrazioni ancora presenti e le trascrizioni correnti, senza versioni superate né originali inutili. Un file per nota, con «Unisci» facoltativo per PDF e PN. Word conserva vero testo editabile e colloca la grafia come immagini. La vista scura scambia nero e bianco della penna, non ricolora le foto. Stampa ed esportazioni grafiche sempre in chiaro.

**Altri dispositivi.** Account Pampa per titolo, testo, tratti e collegamenti cifrati. Telefono e tablet si passano i media senza PC, prima in LAN e poi su Tailscale. Nessun media sul server Pampa. Il computer di casa può custodire una copia completa e fornire i contenuti quando manca il dispositivo di origine. Se rimane solo il PC, autorizzo da lì il telefono nuovo con il mio account, senza una password per nota.

**Voce.** Tocco un tratto o una frase per riascoltare; posso seguire la scrittura sul foglio. Finita una nuova registrazione, Notes prova subito a farla trascrivere dal PC associato. Se non risponde è normale: si aspetta la prossima connessione, con una notifica di apertura solo se necessaria. Sul PC attivo di serie. Sul dispositivo: spento, «Solo in ricarica» o «Sempre». Se il PC manca e il locale è abilitato, ricevo una prima trascrizione locale **e poi** quella migliore del PC quando ritorna. All'import decido con un interruttore; «Trascrivi tutto» è disponibile anche dopo.

**Aria.** Pannello laterale o dal basso a seconda dello spazio disponibile. Riassunto e grammatica lavorano sul testo digitato; la chat vede anche immagini delle zone visive pertinenti. Le trascrizioni si consultano per strumento, non si leggono a ogni domanda.

## 2. Perché partire da queste prove

L'app attuale registra, importa, sincronizza e annota già. Però il corpo è Markdown, una pagina Samsung viene oggi resa in immagini e i tratti di un'annotazione nativa possono dipendere da file ausiliari locali. Il `.pn` è una consegna, non ancora il documento di lavoro. **Cambiare solo l'editor non risolverebbe la portabilità.**

L'ispezione dei 21 archivi ha trovato 71 superfici, 33.645 tratti e oltre 4,3 milioni di campioni. Non è un collaudo di import riuscito. Quattro casi guidano il progetto:

- **S07:** una sola superficie alta 38.454 unità con 55 immagini e 5.533 tratti. Serve caricare per zona, non tenere un'immagine dell'intero foglio.
- **S18:** cinque immagini fanno riferimento a dati Samsung particolari, tre addirittura dentro il testo. Ignorarli o usare gli originali interi al posto dei ritagli potrebbe cambiare la nota.
- **S01:** circa 37 minuti di voce e 423 intervalli di testo con dati temporali candidati. Va verificata la corrispondenza, non inventata.
- **S02 e S21:** ciascun indice ha una superficie in più rispetto alle pagine del PDF. Prima di eliminarla o stamparla serve un confronto con Samsung.

Ci sono anche tre verifiche di piattaforma precoci: consegna del tasto S Pen all'app, spessore indipendente dallo zoom e scambio Android ↔ Android senza companion. Affrontarle alla fine esporrebbe tutto il progetto a una riscrittura.

## 3. Sequenza e punti di decisione

Ogni fase ha un risultato osservabile. «Dipende da» indica quando si può consolidare il lavoro, non impedisce una verifica isolata precedente. Nel [protocollo di collaudo](docs/quaderno/PROVE.md) ogni test descrive il caso **completo**: durante lo sviluppo si registra la parte eseguita, quella non ancora applicabile resta aperta fino alla fase indicata. Non si anticipa un successo finale.

| Fase | Dipende da | Cosa si consegna e quando si passa oltre |
|---|---|---|
| **Q0 · Piano** | — | Requisiti, campioni, mappa tecnica, decisioni e prove. Piano consegnato. |
| **Q1 · Scelte e prove difficili** | Q0 | Direzione provvisoria scelta. Verifiche tecniche isolate e individuazione dei limiti che richiedono un intervento esterno. |
| **Q2 · Documento e salvataggio** | Q1, esito positivo su geometria e persistenza | Modello neutro, lettore/scrittore PN v2, recupero, lettura v1 e conversione su copie. T09–T10 limitati al documento locale, T19 con code simulate. Se il salvataggio non è affidabile, non espandere l'editor. |
| **Q3 · Primo quaderno utilizzabile** | Q2 e interfaccia scelta | Ultima cartella, percorso, creazione, foglio continuo, stilografica, gomma, testo dal margine, foto, annulla, riapertura e «Salva come PN». Prima dimostrazione offline: geometria e storia base T01/T04, navigazione T17, riapertura T09. |
| **Q4 · Penna quotidiana** | Q3 | Ruota, preferiti, penne, pressione e inclinazione, evidenziatore, lazo, gomma configurabile, forme, laser, guida alla scrittura, nastro, gesti, zoom, tema. T02–T03, parte penna di T01/T04/T14/T16 e prova reale autorizzata. |
| **Q5 · Tastiera, carta e fonti** | Q3, coordinata con Q4 | Formattazione diretta, immagini rapide, ritagli, copertine, modelli e pagine PDF. T04–T06, T16–T17, controllo di sovrapposizione con la penna e confronto tablet/telefono di T01. |
| **Q6 · Da Samsung a Pampa** | Q2, Q4 e Q5 | Conversione, resoconto, riesame delle eccezioni e aggiornamento senza perdere aggiunte locali. T06–T07. Non basta il conteggio degli ZIP leggibili. Le ancore audio si validano con Q7. |
| **Q7 · Voce sul foglio** | Q2 e Q3, poi integrazione Q4–Q6 | Registrazione discreta, ancore, salto, segui, recupero, versioni, trascrizione locale seguita dal PC e azioni di gruppo. T08–T10, T19, T23, T25; nessun audio necessario per usare il resto. |
| **Q8 · Consegna** | Q4–Q6; verifica della voce con Q7 | PDF selezionabile dove possibile, paginazione della striscia, Word modificabile, PN ripulito, selezione multipla, stampa e formati preesistenti. Chiudere T01 con PDF, T14, T18 e T24. |
| **Q9 · Più dispositivi** | Prove Q1, contratto Q2, completamento con Q4–Q7 | 9a testo e penna cifrati, 9b media Android ↔ Android, 9c backup e recupero facoltativi dal PC. T10–T13, T20–T21. **9c non compensa un fallimento di 9b.** |
| **Q10 · Aria discreta** | Q5, Q7 e contratto PampAI | Pannello, scorciatoie testuali, conversazione visiva, selezione multipla e ricerca. T15–T16, T21–T22 e prova di contesto minimo. |
| **Q11 · Passaggio controllato** | Q2–Q10 | Tutte le prove T01–T25 su copie, migrazione e ritorno indietro inclusi lavori preesistenti, compatibilità, accessibilità, durata e dispositivi. Nessun caso rinviato può risultare superato per omissione. Pubblicazione solo dopo una decisione dedicata. |

**Ordine consigliato:** Q1 → Q2 → Q3, prima di moltiplicare le funzionalità. Dopo Q3, Q4 e Q5 possono procedere in parallelo se condividono la stessa geometria e la stessa cronologia. Anticipare in Q1 i rischi di Q6 e Q9; il protocollo di Q9 può maturare dopo Q2 anche mentre si perfeziona l'editor. Le ancore audio vanno previste in Q2, non aggiunte quando i tratti hanno già perso il tempo. Aria non blocca la prima prova del quaderno.

## 4. Q1: direzione scelta e verifiche tecniche

1. **Q1a · Direzione 1 + 3.** Un solo foglio con barra sottile in basso e ruota richiamabile. Il pannello della terza proposta compare solo su richiesta, senza spostare la barra in alto. Accantonata la striscia fissa di preferiti della seconda proposta. È un orientamento, non l'approvazione dei dettagli grafici.
2. **Q1b · Un gesto e una pagina.** Penna e cursore sullo stesso foglio, cambio di zoom, interazione col tasto, rotazione e gomma. Confrontare lo stesso testo su due schermi e in stampa; un font diverso può spostare una riga rispetto alla formula anche se la penna è ferma. Se serve un'estensione dell'engine, specificarla prima dell'editor completo. La prova fisica richiede un via separato.
3. **Q1c · Salvare e recuperare.** Confrontare le due strategie PN su una nota sintetica grande, verificare arresto e riscritture. Dimostrare indipendenza dal DB e dagli originali esterni. Scegliere il contenitore solo a quel punto.
4. **Q1d · Fedeltà.** Ritagli S18, striscia S07, ancore S01 e coda PDF. Per ogni dubbio produrre un riscontro o un limite chiaro; decidere dove occorrono riferimenti visivi aggiuntivi.
5. **Q1e · Canali e dipendenze.** Provare due client isolati, rete che cade e file parziale. Verificare con Account il recupero a partire dal solo PC, con il companion il riconoscimento di uno stesso lavoro richiesto da due dispositivi, con PampAI le modalità di trascrizione automatica locale. Il ponte Aria R36 non basta per Q10: ricontrollare con engine e PampAI la conversazione con due zone, modifica e successiva domanda sulla voce (T22). Nessun cambio al server di produzione. Stimare tempi, ingombro, costi e dipendenze **dopo** queste prove, non da una lista di funzionalità.

**Non in questo perimetro:** conversione automatica grafia-testo, editor desktop autonomo, collaborazione simultanea fra persone diverse, esportazione Samsung, sostituzione del piano Cohere o copia integrale dell'interfaccia Samsung. Eventuali aggiunte passano dal registro delle decisioni.

**Dopo Q1a** Alessio ha autorizzato l'avvio dell'implementazione e delle verifiche locali con subagenti, senza nuove tavole grafiche. Tenere separati dati, app e servizi della release. Prove su dispositivi fisici, produzione e passaggio della biblioteca reale richiedono un via specifico. Seguire il [registro](docs/quaderno/STATO.md) per i risultati effettivi.
