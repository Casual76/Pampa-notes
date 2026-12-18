# Q1c · Quanto costa salvare un tratto

[Documento e salvataggio](DOCUMENTO.md) · [Criteri di prova](PROVE.md) · [Script](../../tools/quaderno/bench_pn.py)

**Per la variante Android del 12 dicembre** consulta il [formato PN v2](PN-V2.md) e le [misure sull'implementazione Kotlin](#ripetizione-con-registro-di-pubblicazione-e-blocchi-ricontrollati). Il confronto A/B qui sotto riguarda il prototipo Python usato per scegliere la strategia di scrittura.

**Esito locale dell’11 dicembre 2026.** Con 1 GiB di audio immutato, B ha scritto **434.792 byte nel PN e 106.400 nel journal per 100 tratti**. A ha scritto **1.073.743.970 byte nel PN per un solo tratto**. Scarterei A come checkpoint a ogni comando su una nota con media. Terrei la riscrittura atomica per compattare e costruire copie autonome. La scelta del codec resta aperta.

## Ripetere la prova

Dalla radice del progetto, con Python 3 e sola libreria standard, su un filesystem locale che supporti link fisici, sostituzione atomica e `fsync` di directory.

```sh
python3 -B tools/quaderno/bench_pn.py --small
python3 -B tools/quaderno/bench_pn.py
```

Il primo comando esclude il GiB. Il secondo comprende anche i casi piccoli. Ogni esecuzione usa una `TemporaryDirectory` accanto allo script, senza allegati, rete o DB. Servono circa 2,1 GiB liberi per la prova completa. Un link fisico preserva la base da 1 GiB per B mentre A la sostituisce una sola volta. Si scrivono circa 2,11 GiB logici in tutto, compresa la preparazione. Lo script stampa conteggi e tempi e termina con errore se un controllo fallisce.

## Che cosa cambia a ogni checkpoint

Un tratto aggiunge un ID e 128 campioni di posizione, tempo e pressione, in tutto 1.028 byte. Ogni generazione contiene anche tutti i tratti precedenti. L’audio è una sequenza sintetica scritta per intero, ripetendo un blocco deterministico da 1 MiB. Le voci ZIP sono senza compressione, con intestazione locale ZIP64 forzata per il blob. Il manifesto dichiara `q1c-experiment`. Nessun file di prova è un PN v1 o una specifica v2.

1. Entrambi gli scrittori sincronizzano un journal privato con base, comando e SHA-256. Un solo comando può essere in sospeso. Dopo il checkpoint verificato, troncano e sincronizzano il journal.
2. **A** copia in streaming le voci attive in un nuovo ZIP, aggiunge il tratto e il manifesto, sincronizza il file, rilegge e verifica l’intero risultato, poi usa `os.replace` e sincronizza la directory. L’audio viene letto due volte, per copiarlo e per verificare la copia.
3. **B** lascia intatti i segmenti esistenti, compresa la vecchia directory. In coda scrive il tratto, il nuovo manifesto e una directory centrale completa con gli offset delle sole voci attive. Dopo `fsync` ricontrolla indice, manifesto e nuovo tratto. Assume integri i segmenti immutati già acquisiti. Una verifica completa separata controlla anche questi. Il prototipo sfrutta `ZipFile.filelist`, dettaglio interno di CPython. La modalità ZIP `a` rischierebbe di sovrascrivere la directory precedente.

## Misure

Una corsa su Linux x86-64, CPython 3.12.3, cache del sistema libera di intervenire. Tutti i volumi sono in **byte logici**. Le colonne PN contano le chiamate di lettura e scrittura del contenitore durante i checkpoint, incluse verifiche e riscritture di intestazioni. Il journal aggiunge 1.064 byte scritti per comando. Il picco somma i file coesistenti, inclusi temporaneo e journal. Sono esclusi preparazione, verifica offline finale, blocchi allocati, cache e scritture interne del filesystem.

| Audio | Strategia | Tratti misurati | PN letti | PN scritti | Picco | PN finale |
|---|---|---:|---:|---:|---:|---:|
| Assente | A | 100 | 11.512.316 | 5.904.992 | 224.907 | 112.482 |
| Assente | B | 100 | 921.516 | 416.992 | 410.236 | 409.172 |
| 1 MiB | A | 100 | 221.283.116 | 110.804.392 | 2.322.655 | 1.161.356 |
| 1 MiB | B | 100 | 957.116 | 434.792 | 1.476.910 | 1.475.846 |
| 1 GiB | A | **1** | 2.147.487.390 | 1.073.743.970 | 2.147.487.388 | 1.073.743.722 |
| 1 GiB | B | **100** | 957.116 | 434.792 | 1.074.170.158 | 1.074.169.094 |

Tempi in **millisecondi**. I primi due intervalli partono dal comando pronto e finiscono rispettivamente al journal sincronizzato e al PN verificato e pubblicato. Il secondo include il primo. Si riporta il 95° valore ordinato su 100, salvo la riga con un solo campione. Il ciclo comprende anche generazione dei tratti e pulizia del journal.

| Audio | Strategia | Fino al journal | Fino al PN | Ciclo intero | Verifica offline |
|---|---|---:|---:|---:|---:|
| Assente | A | 6,435 | 30,573 | 1.712,535 | 14,350 |
| Assente | B | 4,969 | 11,622 | 880,475 | 9,948 |
| 1 MiB | A | 4,393 | 23,920 | 1.892,577 | 8,855 |
| 1 MiB | B | 3,815 | 9,664 | 799,055 | 9,089 |
| 1 GiB | A, campione unico | 2,188 | 6.046,878 | 6.050,005 | 1.146,375 |
| 1 GiB | B | 4,777 | 11,763 | 950,664 | 1.146,309 |

**Stima di A, 100 tratti con 1 GiB.** Le altre 99 riscritture non sono state eseguite. Al totale misurato con 1 MiB si aggiungono 1.023 MiB per checkpoint in scrittura, il doppio in lettura. A parità di intestazioni risultano circa **100,006 GiB scritti e 200,011 GiB letti** nel PN. Anche eliminando la seconda lettura resterebbe una copia per tratto. Proiettare il singolo ciclo da 6,05 s darebbe circa 605 s, una stima sensibile a cache e carico.

## Recupero e copia autonoma

- **Riapertura.** Tolto il journal, il lettore apre il solo ZIP, controlla l’elenco esatto delle voci senza duplicati attivi, generazione, testo, CRC, campioni di ogni tratto, storia privata e SHA-256 dell’audio. Le attese sintetiche servono solo per il confronto. Con il GiB la verifica separata ha letto 1.073.744.975 byte per A alla generazione 1 e 1.073.961.391 per B alla 100.
- **Arresti simulati.** Sulla nota senza audio, tutti i 1.467 prefissi incompleti dell’aggiunta 1 → 2 di B recuperano la generazione 1. L’aggiunta completa restituisce la 2. Un campione alterato con CRC errato e una coda incompleta di 128 KiB fanno ritrovare la 1. La ricerca procede a ritroso sui finali ZIP senza commento, validando ogni candidato in memoria. Per A un’interruzione iniettata prima di `replace` lascia leggibile la 1 anche con temporaneo pronto. Il recupero ignora anche un temporaneo troncato.
- **Ripetizione del comando.** I 1.064 prefissi incompleti del journal vengono ignorati. Una base incoerente o un record intero corrotto danno errore. Con entrambe le strategie il comando valido pendente ripristina la 2 una volta sola. Dopo la pubblicazione, con o senza journal residuo, restano due tratti.
- **Export da B con 1 MiB.** Su archivio vuoto si copiano solo audio corrente e tratti, ricreando il manifesto con il testo attuale. Sette marcatori presenti nella storia privata rappresentano frase, tratto, bordo ritagliato, fonte, trascrizione, porzione audio e registrazione rimossi. Nessuno compare nei byte dell’intera copia senza compressione. La copia si riapre e il sorgente resta identico byte per byte. Dimensione 1.161.109 byte, picco 2.636.955, tempo 19,613 ms.
- **Compattazione privata dello stesso B.** La riscrittura conserva i sette marcatori e tutti i dati correnti. Il file scende da 1.475.846 a 1.161.356 byte, recuperando 314.490 byte. Picco 2.637.202 byte, tempo 14,480 ms. Compattazione ed export sono stati misurati solo con 1 MiB.

## Decisione suggerita e limiti

Proseguire con segmenti immutabili **dentro un unico PN**, journal temporaneo e pubblicazione verificata prima di indicare «Salvato». I byte letti e scritti da B per i checkpoint restano uguali passando da 1 MiB a 1 GiB, ma l’indice completo per tratto cresce con la nota. Senza audio B finisce a 3,64 volte la dimensione di A. Raggruppare tratti e misurare indici per blocchi e compattazione fuori dal percorso della penna, con spazio sufficiente e lettori ancora attivi. Tenere separata la generazione della copia corrente.

Prima di scegliere il contenitore servono lettori indipendenti, inclusi quelli sequenziali che potrebbero incontrare vecchi manifesti, e un recupero a memoria limitata su archivi grandi con indici danneggiati, falsi finali ZIP e soglie ZIP64 reali. Qui il ripiego su un prefisso integro dimostra solo il recupero dei casi sintetici. Una corruzione di una generazione già confermata va segnalata. Restano da provare interruzioni fisiche, spazio esaurito, concorrenza, code e durabilità su Android. I marcatori verificano la separazione della storia, senza esercitare ritagli, tagli audio, PDF, risorse mancanti o raccolte reali. **T10 e T24 restano parziali.**

## Verifica successiva sullo store Kotlin

Il 12 dicembre ho ripetuto la prova con [NotebookStore](../../core/src/main/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookStore.kt) sulla VM Linux in un processo JUnit isolato con heap massimo 192 MiB. Il [caso ripetibile](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LargeStoreTest.kt) usa nella suite ordinaria un campione ridotto. Per l'esercizio grande impostare `PAMPA_QUADERNO_STRESS=1` nel processo preparato tramite gradle-slots e selezionare `:core:testDebugUnitTest --tests dev.pampa.pampanotes.core.quaderno.storage.LargeStoreTest`. Servono oltre 2 GiB liberi per l'originale e la prima copia. La memoria della normale suite Gradle può differire da quella dell'esecuzione isolata.

La nota ha una risorsa sintetica di 1 GiB di byte pseudocasuali, trattata come audio per la persistenza e mai inviata a un decodificatore. Si parte con 5.500 tratti da 100 punti. Si elimina la sorgente esterna e si aggiungono 100 tratti da 100 punti, ciascuno seguito da una pubblicazione. Si apre un nuovo store e si confrontano tutte le proprietà della nota, poi si rilegge l'intera risorsa controllando lunghezza, CRC e SHA-256.

| Osservazione | Risultato di una corsa |
|---|---:|
| Lunghezza iniziale del PN | 1.076.306.958 byte |
| Aumento della lunghezza dopo 100 operazioni | 2.932.810 byte |
| Intervallo delle 100 pubblicazioni | 3.390 ms |
| Mediana di una pubblicazione | 28,8 ms |
| 95° valore ordinato | 79,2 ms |
| Riapertura della nota prima di leggere la risorsa | 202,4 ms |

Il secondo valore rappresenta la crescita netta del file. Esclude temporanei, sincronizzazioni e scritture fisiche del filesystem. Il tempo misura la persistenza su VM, separata dalla resa del tratto. L'esperimento dimostra il riuso della risorsa in questo caso. Restano da misurare la durata sul tablet, la riscrittura oltre le soglie e il comportamento durante una perdita di alimentazione.

Il prototipo Python ora rifiuta anche un record integro lungo un byte in più e due comandi diversi con identica sequenza. Sono stati rieseguiti i 1.467 prefissi incompleti della seconda generazione e i 1.064 tagli del registro sintetico.

## Ripetizione con registro di pubblicazione e blocchi ricontrollati

Il 12 dicembre è stato ripetuto [LargeStoreTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LargeStoreTest.kt) in un processo JUnit dedicato con heap di 192 MiB e `PAMPA_QUADERNO_STRESS=1`. Il documento partiva da 5.500 tratti di 100 punti e da 1 GiB di byte pseudocasuali usati come risorsa audio. Il test elimina la risorsa esterna dopo il primo salvataggio, aggiunge altri 100 tratti, riapre il documento e ricontrolla l’intera risorsa per impronta.

| Misura nella singola esecuzione | Valore |
|---|---:|
| Lunghezza iniziale | 1.076.306.958 byte |
| Crescita netta del PN | 2.932.933 byte |
| Byte letti dal processo nelle 100 modifiche | 231.389.684 |
| Byte scritti dal processo nelle 100 modifiche | 5.916.166 |
| Mediana inferiore e 95° valore ordinato delle pubblicazioni | 50,8 e 61,2 ms |
| Tempo cumulativo per 100 pubblicazioni | 5.201 ms |
| Riapertura, prima della lettura della risorsa | 143 ms |

I contatori `rchar` e `wchar` di `/proc/self/io` racchiudono il ciclo delle 100 modifiche e comprendono le altre letture e scritture della JVM. La cache del sistema operativo può soddisfare una lettura. Il contatore delle scritture comprende anche la preparazione temporanea del nuovo indice. La crescita del PN da sola sottostima quindi il lavoro. Il costo di lettura comprende ora il controllo dei blocchi di grafia e testo conservati. Una nota con molti più tratti richiederà ancora misure specifiche.

[PreparedSaveTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/PreparedSaveTest.kt) ricrea in cartelle distinte gli stati prima del registro, dopo la preparazione e dopo l’installazione. Prova anche la chiusura del processo simulata durante una ripresa, un indice finale troncato, una generazione divergente e un registro alterato. Sono simulazioni sui file. Restano da verificare il comportamento del filesystem sotto perdita di alimentazione e gli eventi ancora in memoria prima che il registro sia durevole.

Una ripetizione sul modello di `78bfce0`, con blocco vocale separato e lo stesso heap da 192 MiB, è partita da 1.076.307.273 byte. I 100 salvataggi hanno aggiunto 2.929.786 byte al PN. La JVM ha contato 231.500.846 byte letti e 5.909.872 scritti. Il ciclo è durato 4.996 ms, con mediana inferiore di 48,1 ms, 95° valore di 62,7 ms e riapertura in 137,1 ms. Il test ha poi ricontrollato l'intero GiB. La variabilità del carico della VM impedisce di attribuire le differenze di tempo a una singola modifica.

Nella suite completa su `a084092` con heap di 512 MiB la lunghezza iniziale era 1.076.307.269 byte. I 100 salvataggi hanno aggiunto 2.929.515 byte. Il processo ha letto 231.420.609 byte e scritto 5.909.330 byte durante le modifiche. Il ciclo è durato 6.051 ms, con mediana inferiore di 56,0 ms e 95° valore di 85,5 ms. Riapertura in 119,5 ms e verifica integrale della risorsa riuscita.

## Arresto del processo Android durante il salvataggio

Il 12 dicembre il [test Android](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/storage/NotebookProcessDeviceTest.kt) di `6ea87ae` ha superato otto interruzioni su Android 8 (API 26) e otto su Android 11 (API 30), in emulatori AOSP separati con CPU emulata. La prova usa il pacchetto di test `dev.pampa.pampanotes.core.test`. Il documento, una pagina di testo e l'allegato da 4.096 byte sono sintetici.

| Punto di interruzione | Cosa si trova sul disco | Esito dopo la riapertura |
|---|---|---|
| `WRITING` | Archivio temporaneo ancora aperto, senza directory finale | Revisione 1 |
| `STAGED` | Archivio candidato integro, senza autorizzazione alla pubblicazione | Revisione 1 |
| `PREPARED` | Registro di pubblicazione sincronizzato | Revisione 2 |
| `INSTALLED` | Nuova generazione installata, registro ancora presente | Revisione 2 |

Per ciascuna installazione e punto di interruzione si provano sia l'aggiunta in coda sia la sostituzione completa. La prova ordinaria senza argomenti verifica il percorso integro. Per le interruzioni si procede su una sola installazione di prova dedicata, senza altri lavori attivi in quel pacchetto.

1. Eseguire `NotebookProcessDeviceTest#publicationSurvivesWriterExit` con `notebookRun` impostato a un nuovo UUID, `notebookMethod` uguale ad `append` o `compact`, `notebookCut` uguale al punto scelto e `notebookStep=write`.
2. Attendere il file `ready` nella directory privata `no_backup/qn-exit-<uuid>` del test. Controllare che identifichi esattamente quella prova e che il processo sia ancora attivo. Interrompere il solo processo di prova dall'esterno e verificarne l'uscita. Il timeout del test indica un fallimento.
3. Ripetere con gli stessi parametri e `notebookStep=recover`. La verifica legge lo stato lasciato dal processo precedente, controlla il candidato a `STAGED` e la rimozione dei temporanei subito dopo la lettura del catalogo. Confronta per due riaperture il documento, la revisione, l'allegato e l'intero archivio atteso.
4. Eseguire `notebookStep=clean` e verificare per entrambe le ultime invocazioni la conferma `notebookVerified` comprensiva di fase, UUID, metodo e punto. Il solo esito positivo di JUnit non distingue il recupero da una prova ordinaria.

Questi arresti interrompono il processo che scrive. Il sistema operativo dell'emulatore rimane attivo e conserva le proprie cache. Restano da verificare la perdita di alimentazione, lo spazio esaurito sul dispositivo e i gesti non ancora arrivati al registro.

## Comandi conclusi e generazione recuperabile

La prova del Lotto G qui sotto isola il protocollo PN originario. Il registro delle aggiunte di grafia del Lotto L ha una prova separata.

[LongNoteSaveTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LongNoteSaveTest.kt) parte da una nota vuota già pubblicata, revisione 1. Lo scrittore preleva il tratto A e si ferma prima di scrivere. La sessione accetta anche B e C. Il primo tentativo contiene solo A, il secondo contiene A, B e C. La prova copia i file a ogni fase e riapre ciascuna copia due volte con uno store nuovo.

| Punto di interruzione simulato | Revisione attesa | Tratti recuperabili | Comandi conclusi persi su 3 |
|---|---:|---|---:|
| Scrittore sospeso prima della scrittura di A | 1 | Nessuno | 3 |
| A a `STAGED` | 1 | Nessuno | 3 |
| A a `PREPARED` o `INSTALLED` | 2 | A | 2 |
| A, B e C a `STAGED` | 2 | A | 2 |
| A, B e C a `PREPARED` o `INSTALLED` | 3 | A, B e C | 0 |
| Dopo `flush() == true` | 3 | A, B e C | 0 |

La tabella indica gli esiti che le asserzioni richiedono. Il caso sintetico comprende tre comandi. Il numero di comandi in attesa può crescere finché lo scrittore resta occupato. Il registro PN protegge la **generazione preparata**. I comandi che aspettano in memoria restano esposti. La prova tiene fermo lo scrittore anche al secondo `PREPARED` e richiede che `flush()` sia ancora in attesa fino alla pubblicazione. Non simula una perdita fisica di alimentazione.

La diagnostica usa un orologio monotono. Per tentativo rileva sequenza finale, primo e ultimo comando accettati, inizio scrittura, eventuale `PREPARED` e ritorno riuscito. «Dal comando al salvataggio» parte dal comando più vecchio di ogni gruppo pubblicato. «PN preparato» arriva alla sincronizzazione del registro di pubblicazione e della directory, «Salvato» al ritorno dello store. Le due serie conservano fino a 128 durate ciascuna in memoria. Un errore non produce un campione di successo. Una riconciliazione che trova il PN già installato non inventa un nuovo `PREPARED`.

## Recupero dei tratti prima del consolidamento

Il [test di arresto JVM](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/InkWriterExitTest.kt) blocca la pubblicazione del solo primo tratto, attende il centesimo comando sincronizzato nel registro e interrompe la JVM figlia. Il [test Android](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/storage/InkWriterDeviceTest.kt) usa il pacchetto di test dedicato. Il 18 dicembre le tre interruzioni hanno superato le verifiche sia su AOSP API 26 sia su AOSP API 30. Ogni copia contiene un allegato sintetico. La seconda riapertura controlla il documento e l'allegato senza generare una nuova revisione.

| Punto raggiunto dal primo tratto | Tratti dal PN dopo il recupero ZIP | Tratti aggiunti dal registro | Revisione finale |
|---|---:|---:|---:|
| `STAGED` | 0 | 100 | 2 |
| `PREPARED` | 1 | 99 | 3 |
| `INSTALLED` | 1 | 99 | 3 |

La prova JVM interrompe anche la riparazione dopo l'installazione. Il registro è stato sincronizzato prima degli arresti. Le prove lasciano in esecuzione il sistema operativo e le sue cache.

### Ripetizione sugli emulatori dedicati

1. Installare il solo APK strumentale del core `dev.pampa.pampanotes.core.test` su un emulatore di prova isolato. Eseguire `dev.pampa.pampanotes.core.quaderno.storage.InkWriterDeviceTest#journalSurvivesExit` con `inkStep=write`, `inkRun` uguale a un UUID canonico minuscolo inedito e `inkCut` uguale al punto scelto.
2. Attendere il file `no_backup/qn-ink-<UUID>/ready` nell'area del pacchetto. Verificare che contenga la singola riga `T10-L <UUID> <punto>` e che la prova sia ancora in esecuzione. Interrompere esclusivamente quel processo di test e verificarne l'uscita.
3. Sullo stesso APK e con lo stesso UUID e punto, eseguire il metodo con `inkStep=recover`, poi con `inkStep=clean`. Verificare per entrambe le fasi l'esito JUnit, la conferma `inkVerified=<fase> <UUID> <punto>` e infine l'assenza della cartella della prova. Una chiamata priva degli extra viene saltata.

### Misura per comando

La riga **Dal tratto al registro** misura ogni aggiunta effettivamente sincronizzata. Comprende l'attesa nella coda e termina dopo la sincronizzazione della directory. La riga **Dal comando al salvataggio** continua a usare il comando più vecchio per ciascuna pubblicazione. Le due popolazioni possono avere dimensioni diverse. L02 pesa ogni singolo comando anche nelle serie per `PREPARED` e ritorno dallo store. La soglia di 500 ms va verificata su hardware.

### Risultati L01 e L02 sugli emulatori

Il 18 dicembre l'APK di Quaderno con SHA-256 `5b4f361c6d085be8c3933706c3a6dc9eb315070274654f404b4c9efbcd39760b` ha superato L01 e L02 sul banco AOSP. L01 ha recuperato 100 aggiunte nonostante il fallimento del salvataggio PN e ha verificato la seconda riapertura. Per L02 ogni emulatore ha registrato tutte e 103 le aggiunte e ha riletto i 5.533 tratti, 680.481 campioni e 55 immagini della pagina sintetica. La tabella riporta il 95° percentile in millisecondi.

| Android | Comandi | Registro | PN preparato | Pubblicazione conclusa |
|---|---|---:|---:|---:|
| 8 | 3 isolati | 954 | 18.561 | 19.569 |
| 8 | 100 in raffica | 2.977 | 16.178 | 16.522 |
| 11 | 3 isolati | 1.406 | 19.233 | 19.917 |
| 11 | 100 in raffica | 1.212 | 24.689 | 25.782 |

Il banco esegue le istruzioni della CPU in emulazione software, con 400 × 600 pixel. Questi tempi superano i 500 ms e documentano le condizioni della prova. Le soglie sono disattivate sugli emulatori. La misura sul tablet resta aperta.

### Prove con memoria limitata

- Il 18 dicembre la [prova con allegato immutato](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LargeStoreTest.kt) ha completato 100 aggiunte sulla JVM con 192 MiB di heap, 5.500 tratti iniziali e 1 GiB di audio sintetico. Una misura locale durante lo sviluppo ha dato 31,8 ms al 95° percentile per il registro, 164,2 ms per la preparazione del PN e 184,4 ms fino al ritorno di `flush`. L'archivio è cresciuto di 2.930.009 byte. Un lettore indipendente ha riletto e verificato l'allegato fuori dall'intervallo di misura.
- [LargeMetadataTest](../../core/src/test/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LargeMetadataTest.kt) con `PAMPA_QUADERNO_STRESS=1` su JVM con heap di 96 MiB verifica pagine e versioni vocali di 15.200.000 caratteri. Include ideogrammi, escape sui confini dei buffer, ricerca, anteprima, «Fissa», chiusura e riapertura. Le prove su testo troncato o UTF-8 invalido mantengono le stesse verifiche anche con un digest corretto.
- [LongMetadataDeviceTest](../../core/src/androidTest/kotlin/dev/pampa/pampanotes/core/quaderno/storage/LongMetadataDeviceTest.kt) ripete il caso con ritorni a capo periodici e quello con due versioni di una registrazione. Richiede il pacchetto di test del core e `pnLongText=1`. Controllare l'uscita JUnit e la riga `pnTextVerified` con il numero di caratteri e l'heap effettivo del processo Android. Il 18 dicembre la prova è riuscita con l'APK del core `7db565465d2a1d58b4e11b2544dd4bb813999050b4a1bd5d0e6a5a4c3eca1aba` sugli emulatori Android 8 (576 MiB) e Android 11 (192 MiB).

Sono prove del formato e della lettura. La composizione grafica di milioni di caratteri in un unico campo di testo ha costi ulteriori.

## Lettura e primo salvataggio di S07

Il 18 dicembre 2026 abbiamo confrontato il Lotto L e il Lotto M sullo stesso host con heap JVM da 256 MiB e due processori logici disponibili per JVM. La pagina sintetica comprendeva 5.533 tratti e 680.481 punti, senza allegati. Quattro processi nell'ordine L, M, M, L, ciascuno con quattro giri di riscaldamento e venti misurati. A ogni giro si alternava l'ordine di apertura indipendente e riapertura. Dopo il primo salvataggio un lettore indipendente verificava la nota e la pagina veniva ripristinata.

| Operazione | L, intervallo delle due mediane | M, intervallo delle due mediane |
|---|---:|---:|
| Lettura indipendente, CPU del thread | 142,1–143,4 ms | 62,0–62,4 ms |
| Riapertura, CPU del thread | 144,3–144,4 ms | 51,0–51,3 ms |
| Allocazioni del thread alla prima lettura | 125,4 MiB | 34,6 MiB |
| Allocazioni del thread alla riapertura | 125,4 MiB | 5,0 MiB |
| Primo salvataggio, tempo trascorso | 171,4–184,5 ms | 105,8–115,4 ms |

Con M sono rimasti invariati 43 gruppi su 44 al primo salvataggio. La lettura seguente ha riutilizzato 5.504 tratti. Le allocazioni sono cumulative durante l'operazione. I tempi dipendono anche dal carico dell'host. La [prova Android M01](PROVE.md#apertura-e-primo-salvataggio-del-lotto-m) include le foto e misura separatamente le operazioni. Il tempo fino alla prima zona utilizzabile richiede H03.

La lettura in un unico vettore ha risolto anche un esaurimento intermittente dell'heap a 96 MiB su Java 17 durante la ricerca nel testo da 15,2 milioni di caratteri. Sei processi con JDK 17 e sei con JDK 21 hanno completato ciascuno le quindici prove di metadati estesi, comprese quelle di volume. L'esito riguarda le distribuzioni di testo e i lettori esercitati.
