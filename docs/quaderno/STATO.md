# Quaderno · registro di lavoro

[Piano principale](../../PIANO-QUADERNO.md) · [Decisioni](DECISIONI.md) · [Collaudo](PROVE.md)

**Punto di ripresa · 11/12/2026:** Q1a, direzione provvisoria [1 + 3](ESPERIENZA.md) registrata. Per ora niente altre prove grafiche. Nessuna implementazione, build, prova hardware o modifica di servizi autorizzata. Q1b–e restano in attesa di un nuovo via.

## Separazione dalla release

- Worktree dedicato `quaderno`, ramo `t3/notes-quaderno`, base `c831543cad5f0e046609b76ae5a8164311eed908` da `t3/cohere-transcribe`. Riferimento engine R36 `9ef28de4`. Per la ricognizione sono state lette le sorgenti già disponibili alla stessa revisione. Nessun aggiornamento del submodule.
- La grande release segue [il proprio stato](../../STATO.md) e [il piano Cohere](../../PIANO-COHERE.md), non questo registro. Non alterare la sua build, i suoi artefatti, l'identità delle installazioni, il calendario, il companion 1.2.0 o le autorizzazioni per il tablet. Q0 non concede un via su nessun dispositivo.
- Prima di ogni attività verificare che la radice del worktree di lavoro sia quella del progetto Quaderno e che il ramo sia `t3/notes-quaderno`, non quello della release. Prima dell'implementazione riallineare il piano con la release realmente distribuita e ricontrollare i contratti dell'engine. Non integrare nel verso opposto senza decisione esplicita. Preparare dati, identificatori di prova e servizi separati; una firma o un suffisso di prova potrebbero richiedere abilitazioni specifiche per Account e Aria.
- Non conservare in Git note, schermate, file estratti, impronte personali, registrazioni o percorsi agli allegati. I riferimenti privati non sono fixture pubbliche. Le sigle S01–S21 seguono l'ordine originale e si possono ricontrollare con le 21 combinazioni strutturali del registro. I documenti non costituiscono un backup degli allegati.

## Avanzamento

| Fase | Stato | Cosa manca per cambiare stato |
|---|---|---|
| Q0 | Piano consegnato e revisionato | Autorizzata soltanto la scelta visiva Q1a |
| Q1a | Tre tavole mostrate; direzione 1 + 3 | Nessun'altra prova grafica richiesta; dettagli non definitivi |
| Q1b–e | Da autorizzare | Prove tecniche isolate, contratti, fattibilità, stima e rischi residui |
| Q2–Q3 | Non avviate | Salvataggio dimostrato e primo quaderno locale |
| Q4–Q8 | Non avviate | Penna, scrittura, media, migrazione Samsung, riascolto ed export |
| Q9–Q10 | Non avviate | Sync fra Android senza PC, backup facoltativo e Aria discreta |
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
| 11/12 | Ricontrollo | Confrontati i dati strutturali delle 21 righe con gli archivi (corretta la dimensione di S16), verificati riferimenti interni, tracciabilità delle decisioni e tabelle Markdown. Le prove dell'app T01–T25 sono **da eseguire**. |
| 11/12 | Q1a · [D32](DECISIONI.md) | La 1 è la base, la 3 aggiunge il pannello al bisogno. La 2 è accantonata. Gli artefatti delle tavole non consentono di validare la resa definitiva. |

## Regola per i prossimi passaggi

Per ogni lotto registrare data, revisione di partenza e arrivo, decisioni coinvolte, risultato osservabile, prove superate e non eseguite, obiezioni del revisore, problemi rimasti, possibilità di ritorno indietro e prossima autorizzazione. Separare sempre «implementato», «provato sui dati di riferimento», «verificato su dispositivo» e «pubblicato». Una fase ferma in attesa di una decisione non riparte solo perché è cambiata la versione dell'engine.
