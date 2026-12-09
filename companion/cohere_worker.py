"""
Cohere Transcribe 2 in un processo suo, con una venv sua.

Perche' un processo a parte: WhisperX 3.8.6 vuole `huggingface_hub<1.0`, e la versione di
Transformers che conosce Cohere (5.27, la prima) vuole `huggingface_hub>=2.4`. Nella stessa venv non
stanno. Torch invece e' lo stesso: la venv di Cohere non ne ha uno suo, lo prende da quella del
companion con un file `.pth` messo dall'installer dopo i suoi pacchetti. Cosi' sul PC c'e' una sola
copia di torch per la scheda (circa tre gigabyte), e la variante CUDA scelta dall'installer vale per
tutti e due.

Il server lo lancia e gli parla su stdin/stdout, una riga JSON per messaggio. Questo file importa
solo la libreria standard, numpy, torch e transformers: non conosce niente del companion. Tutto quello
che e' lezione (pezzi, buchi, allucinazioni, voci, archivio) resta nel server; qui si trascrive.

Domande (una riga ciascuna):
    {"op": "load", "path": <cartella del modello>, "device": "cuda"|"cpu", "dtype": "auto"|...}
    {"op": "transcribe", "id": ..., "audio": <file float32 16 kHz mono>, "language": "it"|null,
     "mode": "clean"|"verbatim", "batch_size": 8, "cancel": <file segnale>}
    {"op": "quit"}
Un lavoro si annulla creando il file `cancel`: il worker lo guarda fra un lotto e l'altro.

**Nessun thread legge stdin** (trovato sul PC di Alessio, 9/12): su Windows, mentre un thread aspetta
una riga su stdin, il caricamento di una libreria nativa in un altro thread si ferma — l'avvio della
runtime C di ogni DLL chiede `GetFileType` sugli handle standard, e su una pipe con una lettura in
corso quella chiamata aspetta la lettura. Cosi' `import torch` (numpy) e il caricamento del modello
(scipy) restavano fermi per sempre. Le domande si leggono solo dal thread principale e solo quando il
worker e' fermo; l'annullamento passa da un file. Se il server muore, la prima risposta che il
worker prova a scrivere (l'avanzamento, a ogni lotto) fallisce e il worker esce.
Risposte:
    {"event": "ready", ...}            all'avvio
    {"event": "loaded", ...}           o {"event": "error", "op": "load", ...}
    {"event": "progress", "id": ..., "done": 3, "total": 12}
    {"event": "result", "id": ..., "rows": [...]}
    {"event": "error", "id": ..., "kind": "oom"|"cancelled"|"error", "message": ...}

Due cose imparate provando (9/12):
  * il modello si carica **dalla cartella**, non dal nome: col nome e senza rete (`HF_HUB_OFFLINE`)
    il tokenizer dei tempi (`alignment_tokenizer/`) non si trova, Transformers ripiega in silenzio su
    quello del testo, e i tempi delle parole vengono sbagliati di secondi senza nessun errore;
  * con il tokenizer giusto i tempi sull'italiano sono buoni anche col silenzio intorno (la prima
    parola a 1,34 s con la voce che parte a 1,3 s), col full e col nano.
"""

from __future__ import annotations

import io
import json
import os
import sys
import time
import traceback
from typing import Any

SAMPLE_RATE = 16000
# L'audio si prepara a finestre di dieci minuti: le caratteristiche di un'ora intera sono qualche
# centinaio di megabyte, di diciannove ore qualche gigabyte. Ogni finestra si taglia nel punto piu'
# quieto degli ultimi [SEARCH_S] secondi, come fa Cohere coi suoi pezzi da 35.
WINDOW_S = 600.0
SEARCH_S = 5.0
QUIET_WINDOW = 1600  # 100 ms

# Il canale delle risposte. stdout vero e' solo nostro: qualunque libreria che stampa (una barra di
# avanzamento, un avviso) finisce su stderr, che il server copia nel registro. Lo usa solo il thread
# principale.
_OUT = None


def send(message: dict[str, Any]) -> None:
    line = json.dumps(message, ensure_ascii=False, separators=(",", ":"))
    try:
        _OUT.write(line + "\n")
        _OUT.flush()
    except (BrokenPipeError, OSError, ValueError):
        # Il server non c'e' piu' (chiuso, riavviato, ucciso): nessuno aspetta questo lavoro, e
        # finirlo terrebbe la scheda occupata magari per un'ora.
        os._exit(0)


def log(text: str) -> None:
    print(text, file=sys.stderr, flush=True)


# --- puro: si prova senza torch ------------------------------------------------------------------


def split_points(samples: Any, window: int, search: int, quiet: int = QUIET_WINDOW) -> list[int]:
    """
    Dove tagliare [samples] in finestre lunghe al massimo [window] campioni.

    Ogni taglio cade nella finestra da [quiet] campioni piu' quieta fra `window - search` e `window`
    dal taglio precedente. Torna i confini, il primo 0 e l'ultimo la lunghezza.
    """
    import numpy as np

    total = len(samples)
    bounds = [0]
    start = 0
    while total - start > window:
        lo = start + max(quiet, window - search)
        hi = start + window
        best, best_energy = hi, float("inf")
        for at in range(lo, hi - quiet + 1, quiet):
            chunk = np.asarray(samples[at : at + quiet], dtype=np.float32)
            energy = float(np.mean(chunk * chunk))
            if energy < best_energy:
                best, best_energy = at, energy
        start = max(best, start + 1)
        bounds.append(start)
    bounds.append(total)
    return bounds


def window_durations(durations: list[float], window_s: float) -> list[float]:
    """
    La durata di ogni riga, che sommate fanno la finestra. Dalla maschera, ogni riga perde fino a
    10 ms (l'estrattore arrotonda per difetto ai fotogrammi) e l'offset li accumulava: fino a 170 ms
    di anticipo in fondo a una finestra da dieci minuti. Si ridistribuisce lo scarto. Pura.
    """
    total = sum(durations)
    if total <= 0 or window_s <= 0:
        return list(durations)
    scale = window_s / total
    return [duration * scale for duration in durations]


def pick_dtype(requested: str, device: str, bf16_supported: bool) -> str:
    """
    Il tipo dei pesi. «auto»: bfloat16 sulle schede che lo sanno fare (i pesi sono in bfloat16),
    float16 su quelle di prima (Turing e precedenti), float32 sul processore, dove bfloat16 senza le
    istruzioni apposta e' lento e float32 e' sempre giusto.
    """
    if requested and requested != "auto":
        return requested
    if device == "cuda":
        return "bfloat16" if bf16_supported else "float16"
    return "float32"


def is_oom(error: BaseException) -> bool:
    text = f"{type(error).__name__}: {error}".lower()
    return "outofmemory" in text.replace(" ", "") or "out of memory" in text or "alloc_failed" in text


# --- il modello ----------------------------------------------------------------------------------


class Cancelled(Exception):
    pass


class Worker:
    def __init__(self) -> None:
        self.model = None
        self.processor = None
        self.device = "cpu"
        self.dtype = None
        # Il file segnale del lavoro in corso: se esiste, il lavoro e' annullato.
        self.cancel_path: str | None = None

    def load(self, path: str, device: str, dtype: str) -> dict[str, Any]:
        import torch
        from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

        started = time.time()
        if device == "cuda" and not torch.cuda.is_available():
            raise RuntimeError("la scheda non si vede da questo processo")
        bf16 = False
        if device == "cuda":
            # Senza l'emulazione: Turing e Pascal la «sostengono» emulata, cioe' lenta. Li' float16.
            try:
                bf16 = bool(torch.cuda.is_bf16_supported(including_emulation=False))
            except TypeError:
                bf16 = bool(torch.cuda.is_bf16_supported())
        chosen = pick_dtype(dtype, device, bf16)
        self.processor = AutoProcessor.from_pretrained(path)
        model = AutoModelForSpeechSeq2Seq.from_pretrained(path, dtype=getattr(torch, chosen))
        self.model = model.to(device).eval()
        self.device, self.dtype = device, chosen
        vram = None
        if device == "cuda":
            vram = round(torch.cuda.memory_reserved() / 2**30, 2)
        return {"device": device, "dtype": chosen, "load_s": round(time.time() - started, 1), "vram_gb": vram}

    def release(self) -> None:
        import gc

        gc.collect()
        if self.device == "cuda":
            try:
                import torch

                torch.cuda.empty_cache()
            except Exception:  # noqa: BLE001
                pass

    def check(self, job: str) -> None:
        if self.cancel_path and os.path.exists(self.cancel_path):
            raise Cancelled()

    def transcribe(self, job: str, audio_path: str, language: str | None, mode: str, batch_size: int) -> list[dict]:
        import numpy as np
        import torch

        if self.model is None:
            raise RuntimeError("modello non caricato")
        # Un file vuoto (zero campioni) e' una registrazione senza niente da dire, non un errore.
        if os.path.getsize(audio_path) < 4:
            return []
        # Letto dal disco a finestre: diciannove ore in RAM sarebbero 4,4 GB.
        samples = np.memmap(audio_path, dtype="<f4", mode="r")
        bounds = split_points(samples, int(WINDOW_S * SAMPLE_RATE), int(SEARCH_S * SAMPLE_RATE))
        windows = list(zip(bounds[:-1], bounds[1:]))
        # Quante righe da 35 s in tutto, per l'avanzamento: una stima dalla durata, poi quella vera.
        total = max(1, int(np.ceil(len(samples) / (30 * SAMPLE_RATE))))
        done = 0
        rows: list[dict] = []
        fe = self.processor.feature_extractor
        hop = fe.hop_length / fe.sampling_rate
        size = max(1, int(batch_size))
        for begin, end in windows:
            self.check(job)
            window = np.array(samples[begin:end], dtype=np.float32)
            if len(window) < SAMPLE_RATE // 10:
                continue
            inputs = self.processor.apply_transcription_request(window, language=language, transcript_mode=mode)
            count = len(inputs["audio_chunk_index"])
            durations = window_durations((inputs["attention_mask"].sum(-1) * hop).tolist(), len(window) / SAMPLE_RATE)
            offset = begin / SAMPLE_RATE
            for first in range(0, count, size):
                self.check(job)
                part = slice(first, first + size)
                features = inputs["input_features"][part].to(self.device, dtype=self.model.dtype)
                mask = inputs["attention_mask"][part].to(self.device)
                prompt = inputs["decoder_input_ids"][part].to(self.device)
                with torch.inference_mode():
                    out = self.model.generate(
                        input_features=features, attention_mask=mask, decoder_input_ids=prompt,
                        return_alignment_logits=True,
                    )
                texts = self.processor.decode(out.sequences, skip_special_tokens=True)
                texts = [texts] if isinstance(texts, str) else list(texts)
                try:
                    aligned = self.processor.align_word_timestamps(texts, out.alignment_logits, mask, language=language)
                    aligned = [aligned] if isinstance(aligned, dict) else list(aligned)
                except Exception as error:  # noqa: BLE001 — il testo vale anche senza tempi
                    log(f"tempi non calcolati per {len(texts)} righe: {type(error).__name__}: {error}")
                    aligned = [{"chunks": [], "unaligned_words": [], "alignment_error": str(error)} for _ in texts]
                for index, (text, timed) in enumerate(zip(texts, aligned)):
                    row = first + index
                    rows.append(
                        {
                            "offset": round(offset, 3),
                            "duration": round(durations[row], 3),
                            "text": text.strip(),
                            "words": [
                                [word["text"], round(offset + word["timestamp"][0], 3), round(offset + word["timestamp"][1], 3)]
                                for word in timed.get("chunks") or []
                            ],
                            "unaligned": [[word["text"], int(word["index"])] for word in timed.get("unaligned_words") or []],
                            "error": timed.get("alignment_error"),
                        }
                    )
                    offset += durations[row]
                done += min(size, count - first)
                total = max(total, done)
                send({"event": "progress", "id": job, "done": done, "total": total})
                del out, features, mask, prompt
            del inputs
        return rows


def main() -> int:
    global _OUT
    _OUT = io.TextIOWrapper(os.fdopen(os.dup(sys.stdout.fileno()), "wb"), encoding="utf-8", newline="\n")
    # Da qui in poi chi stampa su stdout scrive nel registro, non nel canale delle risposte: anche una
    # libreria nativa che scrive sul descrittore 1 senza passare da Python, e che a meta' di una riga
    # JSON ne rovinerebbe una (magari il risultato).
    os.dup2(sys.stderr.fileno(), sys.stdout.fileno())
    sys.stdout = sys.stderr
    worker = Worker()
    versions: dict[str, str] = {}
    try:
        import torch
        import transformers

        versions = {"torch": torch.__version__, "transformers": transformers.__version__}
    except Exception as error:  # noqa: BLE001
        send({"event": "error", "op": "start", "kind": "error", "message": f"{type(error).__name__}: {error}"})
        return 2
    send({"event": "ready", "pid": os.getpid(), "versions": versions})
    # Le domande si leggono qui, nel thread principale, e solo fra un lavoro e l'altro (vedi in cima).
    for raw in io.TextIOWrapper(sys.stdin.buffer, encoding="utf-8"):
        line = raw.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except ValueError:
            log(f"riga non valida: {line[:200]}")
            continue
        if message.get("op") == "quit":
            return 0
        op = message.get("op")
        job = str(message.get("id") or "")
        failure: dict[str, Any] | None = None
        try:
            if op == "load":
                info = worker.load(str(message["path"]), str(message.get("device") or "cpu"), str(message.get("dtype") or "auto"))
                send({"event": "loaded", **info})
            elif op == "transcribe":
                worker.cancel_path = str(message.get("cancel") or "") or None
                rows = worker.transcribe(
                    job, str(message["audio"]), message.get("language") or None,
                    str(message.get("mode") or "clean"), int(message.get("batch_size") or 8),
                )
                send({"event": "result", "id": job, "rows": rows})
            else:
                send({"event": "error", "id": job, "op": op, "kind": "error", "message": f"operazione sconosciuta: {op!r}"})
        except Cancelled:
            failure = {"kind": "cancelled", "message": "annullata"}
        except Exception as error:  # noqa: BLE001 — una lezione andata male non chiude il processo
            kind = "oom" if is_oom(error) else "error"
            if kind == "error":
                log(traceback.format_exc())
            failure = {"kind": kind, "message": f"{type(error).__name__}: {error}"[:500]}
        # Fuori dall'`except`: dentro, il traceback tiene vivi i tensori del lavoro (attivazioni,
        # caratteristiche) e la riserva di torch non si svuota. Anche dopo un lavoro riuscito: quello
        # che resta in riserva il server lo conterebbe come memoria «degli altri programmi».
        worker.cancel_path = None
        worker.release()
        if failure is not None:
            send({"event": "error", "id": job, "op": op, **failure})
    # stdin chiuso: il server se n'e' andato.
    return 0


if __name__ == "__main__":
    sys.exit(main())
