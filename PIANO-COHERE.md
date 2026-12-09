# Pampa Notes — Cohere Transcribe 2

Piano del 9/12/2026. Idea di Alessio arrivata dall'engine; il piano l'ha fatto con lui il thread di
Pampa Notes, con lo strumento delle domande a scelta (due giri). Il servizio di trascrizione sul
dispositivo e nel cloud e' di PampAI; le richieste per l'engine passano dalla loro proposta unica
(P-10, «trascrizione lunga»).

## Decisioni di Alessio (`T-01` – `T-07`)

| | Decisione |
|---|---|
| `T-01` | Il modello **full** gira **nel companion di Notes**, sul PC. PampAI non c'entra col PC. |
| `T-02` | **Cohere di serie da subito** sul PC, senza una prova preliminare. WhisperX resta come ripiego: lingue fuori dalle 14, errore di Cohere, scelta «per questa volta». |
| `T-03` | Il modello Whisper (~3 GB) **si scarica solo quando serve**. Un'installazione nuova scarica solo Cohere; chi ha gia' Whisper lo tiene. |
| `T-04` | Sul dispositivo **solo il nano**, installato e fatto girare da PampAI (PampAI non deve supportare il full). In Notes: «Su questo dispositivo» in «Chi trascrive», e quando il computer non risponde la sessione propone «Trascrivi qui» — parte solo col tocco. |
| `T-05` | **Correzione dei nomi con Aria**, spenta di serie e attivabile. Il Vocabolario resta nel prompt. Il prompt dice che il testo non cambia: non si tolgono frasi, l'incerto resta com'e'. |
| `T-06` | La correzione **tiene i tempi**: Aria restituisce solo sostituzioni (parola sbagliata → giusta), l'app le applica a una copia della grezza. Le parole continuano ad accendersi. |
| `T-07` | **Tutto il cloud passa da PampAI** («tutta la suite OpenRouter e Gemini di modelli di trascrizione»): Groq, OpenRouter e Mistral escono da Notes e diventano `assist_transcribe`. |
| `T-08` | Testo **«pulito»** di serie (Cohere toglie «ehm» e ripetizioni dall'audio stesso, non e' un LLM che riscrive), con la scelta **«fedele»** in «Cosa si sente» e fra le opzioni «per questa volta». |

## Il modello, dalla scheda ufficiale

Fonti: [cohere-transcribe-2.0](https://huggingface.co/CohereLabs/cohere-transcribe-2.0),
[cohere-transcribe-2.0-nano](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano).

- Apache 2.0 (compatibile con la GPL-3.0 del repository). Full 2B, nano 450M.
- 14 lingue, italiano compreso. FLEURS italiano: WER 1,21% (full), 1,73% (nano).
- Taglia da se' l'audio lungo nelle pause (~35 s) e ricuce. Nessun limite di durata dichiarato.
- Dichiara pochissime allucinazioni nei silenzi.
- Tempi per parola: si', ma **provati solo su inglese, francese e olandese**.
- Non ha: vocabolario/prompt, separazione delle voci, streaming. Riconosce la lingua ma non dice quale.
- Gira con Transformers (codice solo nel ramo principale, per ora) e vLLM; GGUF della comunita' per il
  processore. Niente di ufficiale per Android.

### Verificato sulla VM (9/12, sul processore)

- **Transformers 5.27.0** (su PyPI dal 7/12) contiene gia' Cohere: niente ramo principale, versione
  fissata in `requirements-cohere.txt`.
- **WhisperX 3.8.6 vuole `huggingface_hub<1.0`, Transformers 5.27 `>=2.4`**: non stanno nella stessa
  venv. Cohere gira in un processo suo (`cohere_worker.py`, venv `venv-cohere`) che prende torch da
  quella del companion con un `.pth` (una sola copia di torch sul PC). Provato: funziona solo con lo
  stesso Python al minore.
- **Tempi delle parole**: sbagliati di secondi se il modello si carica per nome senza rete (il
  tokenizer dei tempi non si trova e Transformers ripiega in silenzio). Caricato dalla cartella: sulle
  frasi italiane di prova la prima parola cade a 1,34 s con la voce che parte a 1,3 s, anche dopo 10 s
  di silenzio, col full e col nano. Il nano pero' sbaglia le prime parole di un pezzo che comincia
  con 5 s di silenzio; il full no.
- **Velocita' sul processore** (VM molto carica, 4 thread): full ~2x il tempo reale, nano ~5x. La
  scheda va misurata sul PC.
- **Silenzio**: nessun testo inventato su 20–40 s di silenzio digitale.

## Le mancanze, e chi le copre

| Mancanza | Copertura |
|---|---|
| Vocabolario | La correzione con Aria (`T-05`/`T-06`). Whisper, quando fa da ripiego, riceve ancora il Vocabolario come prompt. La riga sotto «Vocabolario» lo dice. |
| Chi parla | pyannote nel companion, com'e' oggi: gira dopo la trascrizione, sull'audio intero. Non cambia niente. |
| Streaming | I pezzi provvisori che gia' esistono (`/v1/jobs/<id>/partial`): il taglio a pezzi lo fa il companion, fuori dal modello, quindi vale anche con Cohere. |
| Lingua non dichiarata | Se l'app la dice, si usa quella. In automatico: voto sulle finestre piu' parlate (il `language_vote` di oggi) con un Whisper minuscolo (`tiny`, ~75 MB, installato di serie) che serve solo a riconoscere la lingua. Fuori dalle 14 si passa a WhisperX **prima** di trascrivere. |
| Tempi sull'italiano non provati | Dopo la prova sulla VM si tengono **i tempi di Cohere** (`cohere_realign` spento): erano precisi, e l'allineatore costa tempo e memoria. `companion/tools/timings.py` (come `holes.py`) li confronta con wav2vec2 su una lezione vera; se perdono, `cohere_realign` si accende. |
| Allucinazioni e buchi | `drop_hallucinations` e `speech_holes` non dipendono dal motore e restano; i buchi si ritrascrivono con Cohere. |

## Fasi

Ramo nuovo da `d22c1c9` (non tocca `t3/fluid-engine-r35-migration`, gia' pronta alla pubblicazione).
L'engine resta su R36 fino all'engine finale (regola di Alessio dell'8/12). Ogni fase ha una revisione
indipendente di un modello diverso dall'autore.

### C1 — Il companion trascrive con Cohere (PC) · fatto e provato sul PC, si pubblica con l'app

Fatto il 9/12 (companion 1.2.0): processo e venv di Cohere, instradamento e ripieghi, `transcript_mode`,
lingua col Whisper `tiny`, piano VRAM, installer, `tools/timings.py`, 39 prove nuove. Resta la
prova vera sul PC di Alessio (scheda video, una lezione lunga, `tools/timings.py`).

- Le dipendenze non convivono: Cohere sta in un processo suo (`cohere_worker.py`, venv
  `venv-cohere`, torch condiviso con un `.pth`), pilotato dal server (`cohere_engine.py`).
- Per il server Cohere e' un modello come gli altri (`cohere-transcribe-2`): pezzi, filtri, buchi,
  voci, pezzi provvisori e archivio non cambiano.
- Modello scaricato dall'installer (`fetch_model.py --cohere`); Whisper solo quando serve, con lo
  stato `downloading_model`.
- Memoria video: 4,3 GB di pesi, lotto stimato a meta' di large (da misurare); se non ci sta,
  Cohere va sul processore (float32, lotto 4).
- `/health`: `features` con `cohere` e `transcript_mode`, `engines`. Il motore «per questa volta»
  passa da `job_model` (`cohere-transcribe-2` o un Whisper), senza un campo nuovo.
- Velocita' misurate per motore e dispositivo.
- **Prova sul PC di Alessio, 9/12** (rapporto in `D:\pampa-notes-qa\cohere-1.2.0\rapporto.md`):
  installazione in 3 min 34 s (Cohere 1 min 54 s); lezione di 44 min in 55 s (48×; WhisperX 40×),
  3 h 20 in 230 s, nessun testo inventato nei silenzi, ripieghi per lingua e per memoria giusti,
  annullamento pulito; tempi delle parole vicini a wav2vec2 (mediana 0,08 s) e piu' giusti dove
  divergono. **Bug bloccante su Windows**: un thread su stdin fermava il caricamento delle DLL nel
  worker (corretto: nessun thread legge stdin, annullamento con un file). Corretti anche: lingua non
  imposta a Cohere (un file misto votava «en»), audio vuoto, prove isolate dove Cohere e' installato,
  punteggio delle parole null, riga del registro con la durata vera.
- **Seconda e terza prova sul PC, 9/12**: Cohere parte su Windows (52 s a freddo), 310 e poi 318 prove
  verdi su Windows, file vuoto/annullamento/server ucciso puliti. Corretti ancora: giri a file di
  segmenti uguali (anche nel rumore col lotto 11: «Calma.» ×116), Cohere al massimo a lotti da 12,
  etichetta della lingua dal testo, file temporanei. Clip e riferimenti per P-38a pronti sul PC
  (76 finestre, 31,5 min; il nano va in giro su una clip rumorosa, il full no).
- **Aggiornamento 1.1.0 → 1.2.0 provato sul PC, 9/12**: `install.py --upgrade` in 80 s (Cohere 63 s,
  Whisper non si riscarica), `config.json` intatto; al primo avvio Cohere adottato una volta sola col
  Whisper di prima come ripiego; archivio intatto; la scelta dell'utente resta dopo un riavvio.
  La cartella di quella prova e' stata cancellata; `D:\pampa-notes-qa\cohere-1.2.0` resta fino alla
  pubblicazione.
- **Pubblicazione (Alessio, 9/12)**: la release `companion-v1.2.0` esce **insieme alla prossima
  release dell'app** (con C2), che a sua volta esce insieme alle altre app della famiglia. Fino ad
  allora niente setup pubblicato: l'icona dei companion installati non offre l'aggiornamento.

### C2 — L'app si accorge del motore (Notes) · insieme a C1
- «Computer di casa, avanzate»: il modello diventa «Cohere Transcribe 2 (di serie)» o Whisper.
- «Imposta per questa volta…»: anche il motore (Cohere fra i modelli) e «pulito»/«fedele».
- Riga sotto «Vocabolario» che dice dove va a finire con Cohere.
- `JobPhase` con `downloading_model` (per ora senza percentuale: la barra si anima). `TranscriptEntity.model` scrive `model_used`, cioe' `cohere-transcribe-2`.
- Fatto il 9/12: «Testo» Pulito/Fedele per dispositivo (anche nel backup) e per questa volta, mandato solo ai computer che dichiarano `transcript_mode`; Cohere fra i modelli solo se il computer lo ha; 1625 prove `:core` e 273 `:app` verdi.
- Nessuna migrazione del database.

### C3 — Correzione dei nomi con Aria · dopo il contratto con PampAI
- Impostazione «Correggi i nomi con Aria» in «Cosa si sente», spenta. Accesa, gira dopo ogni
  trascrizione; c'e' sempre anche nel menu della sessione. Serve PampAI installata.
- Ingresso ad Aria: i segmenti come testo, il Vocabolario, titolo e appunti della nota. Uscita: solo
  un JSON di sostituzioni `{segmento, da, a}`.
- Notes ricontrolla ogni sostituzione: `da` deve esserci esattamente li', al massimo 4 parole per
  lato, mai vuota. Il resto si scarta in silenzio. Togliere o riscrivere frasi e' impossibile per
  costruzione.
- Il risultato e' una versione «Corretta», figlia della grezza, **coi tempi**. Proposta da verificare:
  salvarla come grezza (`RAW`) con `parentId` verso l'originale e `provider = "aria"`, cosi' un'app di
  prima la vede come una versione alternativa coi tempi invece di romperla; la grezza originale resta.
- La vecchia «Ripulisci» (dietro `Flags.Refinement`) non si tocca.

### C4 — Il cloud passa da PampAI · dopo P-10
- Groq, OpenRouter e Mistral diventano un solo `PampAiTranscriptionProvider` su `assist_transcribe`.
- Restano in Notes: le regole per cartella (cloud si'/no, Registrazioni mai nel cloud senza
  conferma), la coda, l'allineamento sul PC dei testi arrivati dal cloud (`forced_alignment_v1`).
- Passano a PampAI: chiavi e registro delle spese (da confermare con loro).
- Chi oggi usa Groq dentro Notes: un avviso che porta a PampAI; la strada vecchia resta finche' la
  nuova non funziona.

### C5 — Il nano sul dispositivo · dopo P-10
- «Su questo dispositivo» in «Chi trascrive»; «Trascrivi qui» nella scheda «In attesa del computer
  di casa» e nella sessione.
- Stesso contratto, `where=device`. Niente «Chi parla» su questa strada.
- Limiti (batteria, temperatura, durata) dopo averlo misurato sul Tab S9, insieme a PampAI.

### C6 — Verifica e documenti
Test JVM di `:core` e `:app`, test del companion, la prova sul PC, il Tab S9 con la sua finestra,
CLAUDE.md (sezioni Trascrizione e companion).

## Cosa abbiamo chiesto a PampAI (9/12)

Per `assist_transcribe`: un file per richiesta anche di ore (taglio e ricucitura loro), segmenti in
ms dall'inizio del file, parole coi tempi se ci sono, lingua, servizio e modello usati, costo vero,
`no_speech` distinto, avanzamento, annullamento vero, risultato recuperabile per id, errori tipizzati
(quota con `retryAfter`, chiave, rete, troppo lungo, rifiutato, non consentito), nessun ripiego da
solo verso un servizio a pagamento, nano col servizio in primo piano. Piu' una richiesta nuova per la
correzione (`assist_correct_transcript`, o un compito di testo con uscita strutturata).

Risposte di Alessio a P-10 (9/12, 14:40, da PampAI; tutte in `docs/piano-4.0/richieste/decisioni-9-12.md`
del repo di PampAI):
- durata massima di un lavoro: 24 ore;
- un pezzo forse pagato senza risposta lo decide Notes: con un tetto di spesa i lavori a pagamento si
  fermano finche' non si chiarisce (la regola di oggi, `cloud_charge_unresolved`), senza tetto si va
  avanti; Notes la passa per lavoro (`on_unknown_charge`) col `budget`;
- prezzo sconosciuto senza tetto: PampAI chiede prima, una volta per lavoro (anche in coda), con
  «Non chiedere piu'»;
- quota finita del servizio coi tempi per parola: una scelta, non un'attesa muta. Aspettare,
  continuare senza tempi (poi li chiede il computer di casa, `forced_alignment_v1`) o, proposta di
  Notes, «Trascrivi qui col nano» se e' installato. Scheda e notifica le proponiamo di Notes;
- l'avanzamento lo mostra Notes; PampAI solo la notifica muta che Android pretende.

Rilievi di Notes sulla proposta R37 (`proposta-r37-ia.md`, `191fb4c`), accettati tutti da PampAI il 9/12:
`mode` di serie `verbatim` solo per le altre app (Notes manda sempre il suo, di serie `clean`);
`detectedLanguage` + `languageSource` (con `TextClassifier.detectLanguage` per il nano); ripresa senza
tocco provata sul Tab S9 con ripiego su `needsChoice`; Cohere cloud primo fra i candidati di
`other_service`; prova del silenzio in testa anche a meta' file; `confidence` delle parole facoltativo.

**Impegno di Notes (P-38):** quando parte la prova del nano, PampAI manda clip italiane e Notes
restituisce un JSON coi tempi di ogni parola del full e del nano ufficiali (Transformers 5.27, caricati
dalla cartella, sulla VM). Mantenuto il 9/12, sul PC invece che sulla VM: le clip non si muovono.

**Esito di P-38a (da PampAI, 9/12): si'.** Il nano sul Tab S9 con encoder 8 bit (calcolo fp32) e
decoder 8 bit, ONNX Runtime 1.32.0, solo processore, 4 fili. Sulle 76 finestre di Notes: mediana 0,128
del tempo reale (massimo 0,150), 1,115 GB di picco, 626 MB, 1,1 s a freddo, errore sulle parole
FLEURS +0,00 e Notes +0,27, tempi delle parole a mediana 0 ms dai nostri riferimenti (76 su 76 coi
tempi identici al controllo incrociato), silenzio in testa 19 su 20. Manca solo la prova della
temperatura col tablet freddo; Alessio ha accettato i due criteri mancati alla lettera. Rapporto sul
PC in `D:\fluid-engine-archivio\p-38a\RAPPORTO.md`. Le avvertenze vanno in `engine-ai-local` (P-38b):
arena di memoria di ONNX spenta, trascrizione in un servizio in primo piano (Android congelava l'app
con un'altra schermata davanti), tetto ai gettoni secondo la durata (nel rumore il nano ripete «no»
fino al limite). **Per C5**: anche sulla strada del dispositivo il risultato passa da
`HallucinationFilter` (giri a vuoto), come seconda difesa dopo il tetto di PampAI.
Calendario: P-38b, poi P-39 e P-36b nella corsia 4 della R38, dopo l'unione della R37; la
trascrizione cloud (P-36a) nella corsia 2.

Nessuna richiesta PN-xx all'engine, per ora.
