"""
Cohere Transcribe 2 visto dal server: dove sta, come si lancia, e come le sue righe diventano segmenti.

Il modello gira in un processo suo ([cohere_worker], con una venv sua: vedi la sua intestazione).
Questo file sta nella venv del companion e non importa ne' torch ne' transformers: lancia il processo,
gli parla una riga JSON alla volta, e trasforma quello che torna nella forma dei segmenti di WhisperX,
cosi' tutto il resto del server — pezzi, buchi, allucinazioni, voci, pezzi provvisori — non sa con
quale motore si e' trascritto.

Il modello si presenta al server come un modello di WhisperX: un oggetto con `transcribe(audio,
batch_size=, language=, progress_callback=)` che torna `{"segments", "language"}`. [run_job] lo
chiama come chiama WhisperX, e i ripieghi (lotto dimezzato, processore) valgono anche per lui.
"""

from __future__ import annotations

import json
import logging
import os
import queue
import re
import signal
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from collections import deque
from pathlib import Path
from typing import Any, Callable

log = logging.getLogger("pampa")

# Il nome del modello per il companion e per l'app (`model`, `job_model`), e da dove si scarica.
COHERE_MODEL = "cohere-transcribe-2"
REPOS = {COHERE_MODEL: "CohereLabs/cohere-transcribe-2.0"}
# Le lingue che Cohere conosce (`prompt_slots.language` di `processor_config.json`). Le altre vanno a
# WhisperX: Cohere le trascriverebbe lo stesso, ma in una delle sue.
LANGUAGES = frozenset({"ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh"})
# «clean» toglie «ehm» e le parole ripetute dall'audio stesso (non e' un modello che riscrive il
# testo); «verbatim» li tiene. Di serie pulito, come sceglie Alessio il 9/12: Whisper dava un testo
# piu' simile a questo, e chi vuole tutto lo sceglie.
TRANSCRIPT_MODES = ("clean", "verbatim")
DEFAULT_MODE = "clean"
WORKER = Path(__file__).with_name("cohere_worker.py")
_NO_WINDOW = 0x08000000 if sys.platform == "win32" else 0  # CREATE_NO_WINDOW

# Un processo che non dice niente per tanto e' fermo: un lotto sul processore non dura mezz'ora.
READY_TIMEOUT_S = 180.0
LOAD_TIMEOUT_S = 15 * 60.0
EVENT_TIMEOUT_S = 30 * 60.0
DRAIN_TIMEOUT_S = 120.0
CLOSE_WAIT_S = 5.0
# I file dell'audio che il server passa al processo, uno per lavoro. Se il processo o il server muoiono
# a meta' restano in %TEMP% (anche gigabyte): al lancio si tolgono quelli vecchi.
TEMP_PREFIX = "pampa-cohere-"
# Due minuti bastano: su Windows un file ancora aperto dal worker non si cancella (l'errore si ignora),
# e su Linux il worker che l'ha gia' aperto continua a leggerlo. Un server morto a meta' lasciava
# 162 MiB per 44 minuti di lezione, 4,4 GB per diciannove ore (prova sul PC del 9/12).
TEMP_STALE_S = 120.0

# --- come le righe di Cohere diventano segmenti --------------------------------------------------
#
# Cohere da' un testo per ogni pezzo da trenta secondi e i tempi di ogni parola; WhisperX dava frasi.
# L'app costruisce i paragrafi sui segmenti (a capo dopo due secondi di pausa, `TranscriptParagraphs`)
# e la ricerca, l'export e i capitoli li usano: quindi i segmenti si rifanno come frasi. Una frase
# finisce col suo punto; si spezza prima se in mezzo c'e' una pausa (cosi' le pause lunghe restano fra
# un segmento e l'altro, dove l'app le vede) o se diventa troppo lunga.
SPLIT_PAUSE_S = 1.0
SEGMENT_MAX_S = 30.0
SEGMENT_MAX_WORDS = 80
_SENTENCE_END = re.compile(r"[.?!…。？！]['\"»”’)\]]*$")
_SOFT_END = re.compile(r"[,;:，；：]['\"»”’)\]]*$")
NO_SPACE = frozenset({"zh", "ja"})


def _mostly_cjk(text: str) -> bool:
    letters = [char for char in text if char.isalpha()]
    if not letters:
        return False
    cjk = sum(1 for char in letters if "\u3040" <= char <= "\u30ff" or "\u3400" <= char <= "\u9fff")
    return cjk * 2 > len(letters)


def sweep_temp(folder: Path | None = None, now: float | None = None) -> int:
    """Toglie i file dell'audio rimasti da lavori morti (piu' vecchi di [TEMP_STALE_S]). Torna quanti."""
    folder = folder or Path(tempfile.gettempdir())
    now = time.time() if now is None else now
    removed = 0
    for path in folder.glob(f"{TEMP_PREFIX}*"):
        if path.suffix not in (".f32", ".cancel"):
            continue
        try:
            if now - path.stat().st_mtime > TEMP_STALE_S:
                path.unlink()
                removed += 1
        except OSError:
            pass
    return removed


def is_cohere(name: str | None) -> bool:
    return (name or "").strip().lower().startswith("cohere")


def python_path(configured: str | None = None) -> Path | None:
    """
    Il Python della venv di Cohere: quello scritto in config.json, `PAMPA_COHERE_PYTHON`, o la venv
    accanto al companion (l'installer la crea li', `venv-cohere`).
    """
    here = Path(__file__).resolve().parent
    candidates: list[Any] = [configured, os.environ.get("PAMPA_COHERE_PYTHON")]
    for venv in (here / "venv-cohere", here.parent / "venv-cohere"):
        candidates += [venv / "Scripts" / "python.exe", venv / "bin" / "python"]
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return Path(candidate)
    return None


def snapshot_path(model: str = COHERE_MODEL) -> Path | None:
    """La cartella del modello nella cache di Hugging Face, completa, o None. Mai dalla rete."""
    repo = REPOS.get(model)
    if repo is None:
        return None
    try:
        from huggingface_hub import snapshot_download

        path = Path(snapshot_download(repo, local_files_only=True))
    except Exception:  # noqa: BLE001 — non scaricato, cache rotta, hub mancante: in ogni caso «non c'e'»
        return None
    needed = ("config.json", "model.safetensors", "processor_config.json", "alignment_tokenizer/tokenizer.json")
    return path if all((path / name).is_file() for name in needed) else None


def installed(configured_python: str | None = None, model: str = COHERE_MODEL) -> bool:
    return python_path(configured_python) is not None and snapshot_path(model) is not None


def _tokens(row: dict) -> list[tuple[str, float | None, float | None]]:
    """
    Le parole di una riga in ordine, con i tempi quando ci sono.

    Cohere mette da parte le parole che non riesce a cronometrare (`unaligned`, con la loro posizione
    fra tutte); le altre sono in `words`, in ordine. Se la riga non ha nessun tempo (l'allineamento
    e' fallito) le parole del testo si distribuiscono sulla riga in proporzione ai caratteri, come
    `WordTimings.interpolate` dell'app: una frase che si accende per stima e' meglio di una che non si
    accende.
    """
    timed = [(str(word[0]), float(word[1]), float(word[2])) for word in row.get("words") or [] if str(word[0]).strip()]
    loose = sorted(((int(index), str(text)) for text, index in row.get("unaligned") or []), key=lambda item: item[0])
    if not timed:
        words = (row.get("text") or "").split()
        if not words:
            return []
        start = float(row.get("offset") or 0.0)
        span = max(0.0, float(row.get("duration") or 0.0))
        total = sum(len(word) for word in words) or 1
        out, at = [], 0
        for word in words:
            begin = start + span * at / total
            at += len(word)
            out.append((word, None, None) if span <= 0 else (word, round(begin, 3), round(start + span * at / total, 3)))
        return out
    out: list[tuple[str, float | None, float | None]] = []
    pending = iter(timed)
    size = len(timed) + len(loose)
    loose_at = dict(loose)
    for position in range(size):
        if position in loose_at:
            if loose_at[position].strip():
                out.append((loose_at[position], None, None))
        else:
            item = next(pending, None)
            if item is not None:
                out.append(item)
    out.extend(pending)
    return out


def segments_from_rows(rows: list[dict], language: str | None = None) -> list[dict]:
    """Le righe di [cohere_worker] come segmenti di WhisperX: frasi con le loro parole. Pura."""
    # Senza lingua (Cohere l'ha riconosciuta da se') si guarda il testo, come fa `decode` di Cohere.
    joiner = "" if language in NO_SPACE or (language is None and _mostly_cjk(" ".join(r.get("text") or "" for r in rows))) else " "
    segments: list[dict] = []
    words: list[dict] = []

    def flush() -> None:
        if not words:
            return
        starts = [word["start"] for word in words if word["start"] is not None]
        ends = [word["end"] for word in words if word["end"] is not None]
        text = joiner.join(word["word"] for word in words).strip()
        if text:
            start = starts[0] if starts else (segments[-1]["end"] if segments else 0.0)
            segments.append(
                {"start": start, "end": max(ends[-1] if ends else start, start), "text": text, "words": list(words)}
            )
        words.clear()

    for row in rows:
        for text, start, end in _tokens(row):
            last_end = next((word["end"] for word in reversed(words) if word["end"] is not None), None)
            if words and start is not None and last_end is not None and start - last_end >= SPLIT_PAUSE_S:
                flush()
            words.append({"word": text, "start": start, "end": end, "score": None})
            first = next((word["start"] for word in words if word["start"] is not None), None)
            long = (first is not None and end is not None and end - first >= SEGMENT_MAX_S) or len(words) >= SEGMENT_MAX_WORDS
            very_long = (first is not None and end is not None and end - first >= SEGMENT_MAX_S * 1.5) or len(words) >= SEGMENT_MAX_WORDS * 1.5
            if _SENTENCE_END.search(text) or (long and _SOFT_END.search(text)) or very_long:
                flush()
    flush()
    return segments


# --- il processo ---------------------------------------------------------------------------------


class CohereError(RuntimeError):
    """Cohere non ha trascritto: il server ripiega su WhisperX per questa lezione."""


class CohereWorkerDied(CohereError):
    pass


class CohereOutOfMemory(RuntimeError):
    """La scheda e' piena. Il testo contiene «out of memory», cosi' `is_oom` del server la riconosce."""


class CohereProcess:
    """[cohere_worker] lanciato e tenuto in mano: una riga JSON per messaggio, in tutti e due i versi."""

    def __init__(self, python: Path, env: dict[str, str] | None = None) -> None:
        environment = dict(os.environ if env is None else env)
        environment.setdefault("PYTHONIOENCODING", "utf-8")
        environment.setdefault("HF_HUB_DISABLE_TELEMETRY", "1")
        environment.setdefault("TRANSFORMERS_NO_ADVISORY_WARNINGS", "1")
        # Il modello si carica dalla cartella: la rete non serve, e senza non si aspetta un timeout.
        environment.setdefault("HF_HUB_OFFLINE", "1")
        self.stderr: deque[str] = deque(maxlen=40)
        self.events: queue.Queue[dict | None] = queue.Queue()
        self.worker_pid: int | None = None
        sweep_temp()
        self.proc = subprocess.Popen(
            [str(python), "-I", str(WORKER)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            cwd=str(WORKER.parent),
            env=environment,
            creationflags=_NO_WINDOW,
        )
        threading.Thread(target=self._read_events, daemon=True, name="cohere-out").start()
        threading.Thread(target=self._read_log, daemon=True, name="cohere-err").start()
        ready = self.next(READY_TIMEOUT_S)
        if ready.get("event") != "ready":
            self.close()
            raise CohereError(f"il processo di Cohere non e' partito: {ready.get('message') or ready}")
        self.versions = ready.get("versions") or {}
        # Su Windows `venv\Scripts\python.exe` e' un lanciatore che avvia l'interprete vero come figlio:
        # il pid del lanciatore non e' quello che lavora. Il worker dice il suo, per chiuderlo davvero.
        self.worker_pid = int(ready.get("pid") or 0) or None

    def _read_events(self) -> None:
        assert self.proc.stdout is not None
        for raw in self.proc.stdout:
            line = raw.decode("utf-8", "replace").strip()
            if not line:
                continue
            try:
                self.events.put(json.loads(line))
            except ValueError:
                self.stderr.append(line)
        self.events.put(None)

    def _read_log(self) -> None:
        assert self.proc.stderr is not None
        for raw in self.proc.stderr:
            line = raw.decode("utf-8", "replace").rstrip()
            if line:
                self.stderr.append(line)
                log.debug("cohere: %s", line)

    def tail(self) -> str:
        return " | ".join(list(self.stderr)[-5:])

    def send(self, message: dict[str, Any]) -> None:
        try:
            assert self.proc.stdin is not None
            self.proc.stdin.write((json.dumps(message, ensure_ascii=False) + "\n").encode("utf-8"))
            self.proc.stdin.flush()
        except (BrokenPipeError, OSError, ValueError) as error:
            raise CohereWorkerDied(f"il processo di Cohere non c'e' piu' ({error}): {self.tail()}") from error

    def next(self, timeout: float | None) -> dict:
        try:
            event = self.events.get(timeout=timeout)
        except queue.Empty:
            self.close()
            raise CohereWorkerDied(f"il processo di Cohere non risponde da {timeout:.0f} s: {self.tail()}") from None
        if event is None:
            code = self.proc.poll()
            raise CohereWorkerDied(f"il processo di Cohere e' uscito (codice {code}): {self.tail()}")
        return event

    def alive(self) -> bool:
        return self.proc.poll() is None

    def close(self) -> None:
        """
        Chiude il processo, al piu' in [CLOSE_WAIT_S] secondi piu' l'uccisione: chi chiama puo' essere
        lo sfratto per inattivita'. Chiudere stdin basta di solito (il worker esce appena se ne accorge,
        anche a meta' di un lotto); se no si uccide il lanciatore e, se e' un altro, l'interprete vero.
        """
        if self.proc.poll() is not None:
            return
        try:
            self.send({"op": "quit"})
        except CohereError:
            pass
        try:
            if self.proc.stdin is not None:
                self.proc.stdin.close()
        except OSError:
            pass
        try:
            self.proc.wait(timeout=CLOSE_WAIT_S)
            return
        except subprocess.TimeoutExpired:
            pass
        self.proc.kill()
        if self.worker_pid and self.worker_pid != self.proc.pid:
            try:
                os.kill(self.worker_pid, signal.SIGTERM)
            except OSError:
                pass
        try:
            self.proc.wait(timeout=CLOSE_WAIT_S)
        except subprocess.TimeoutExpired:
            log.warning("il processo di Cohere non si chiude: lo lascio al sistema")


class CohereModel:
    """
    Il modello caricato nel suo processo. Per il server e' un modello come quelli di WhisperX.

    Chiuderlo ([close]) chiude il processo: e' il modo piu' sicuro di restituire la scheda, perche'
    con il processo se ne vanno anche la riserva di torch e il contesto CUDA.
    """

    def __init__(self, python: Path, snapshot: Path, device: str, dtype: str = "auto", process: Any = None) -> None:
        self.device = device
        self.process = process or CohereProcess(python)
        self.process.send({"op": "load", "path": str(snapshot), "device": device, "dtype": dtype})
        event = self.process.next(LOAD_TIMEOUT_S)
        if event.get("event") != "loaded":
            message = str(event.get("message") or event)
            self.close()
            if event.get("kind") == "oom":
                raise CohereOutOfMemory(f"CUDA out of memory (Cohere, caricamento): {message}")
            raise CohereError(f"Cohere non si carica: {message}")
        self.info = event
        log.info(
            "Cohere pronto su %s (%s) in %.0f s%s", device, event.get("dtype"), float(event.get("load_s") or 0),
            f", {event['vram_gb']:.1f} GB" if event.get("vram_gb") else "",
        )

    def transcribe(
        self,
        audio: Any,
        batch_size: int = 8,
        language: str | None = None,
        progress_callback: Callable[[float], None] | None = None,
        mode: str = DEFAULT_MODE,
        **_ignored: Any,
    ) -> dict[str, Any]:
        """
        Come `transcribe` di WhisperX. Gli argomenti che solo WhisperX capisce (`chunk_size` dei buchi)
        si ignorano. Una lingua che Cohere non conosce non si passa: la riconosce da solo.
        """
        import numpy as np

        job = uuid.uuid4().hex
        spoken = language if language in LANGUAGES else None
        sweep_temp()
        handle, name = tempfile.mkstemp(prefix=TEMP_PREFIX, suffix=".f32")
        os.close(handle)
        path = Path(name)
        # Il file segnale dell'annullamento: il worker non legge stdin mentre lavora (vedi
        # `cohere_worker`), quindi un «basta» glielo si dice cosi'.
        cancel = path.with_suffix(".cancel")
        try:
            np.ascontiguousarray(audio, dtype="<f4").tofile(path)
            self.process.send(
                {
                    "op": "transcribe", "id": job, "audio": str(path), "language": spoken,
                    "mode": mode if mode in TRANSCRIPT_MODES else DEFAULT_MODE, "batch_size": max(1, int(batch_size)),
                    "cancel": str(cancel),
                }
            )
            while True:
                event = self.process.next(EVENT_TIMEOUT_S)
                if event.get("id") not in (None, job):
                    continue
                kind = event.get("event")
                if kind == "progress":
                    if progress_callback is not None:
                        total = max(1, int(event.get("total") or 1))
                        try:
                            progress_callback(100.0 * min(1.0, int(event.get("done") or 0) / total))
                        except BaseException:
                            # Annullata (o un altro guasto del server): Cohere si ferma al lotto dopo,
                            # e le sue ultime righe per questo lavoro si leggono e si buttano, o la
                            # prossima lezione se le troverebbe davanti.
                            self._abandon(job, cancel)
                            raise
                elif kind == "result":
                    rows = event.get("rows") or []
                    return {"segments": segments_from_rows(rows, spoken), "language": spoken}
                elif kind == "error":
                    message = str(event.get("message") or "errore")
                    if event.get("kind") == "oom":
                        raise CohereOutOfMemory(f"CUDA out of memory (Cohere): {message}")
                    raise CohereError(f"Cohere: {message}")
        finally:
            for leftover in (path, cancel):
                try:
                    leftover.unlink(missing_ok=True)
                except OSError:
                    pass

    def _abandon(self, job: str, cancel: Path) -> None:
        try:
            cancel.touch()
            while True:
                event = self.process.next(DRAIN_TIMEOUT_S)
                if event.get("id") == job and event.get("event") in ("result", "error"):
                    return
        except CohereError:
            # Non risponde nemmeno all'annullamento: il processo se ne va, e il prossimo lavoro ne
            # lancia uno nuovo.
            self.close()

    def alive(self) -> bool:
        return self.process.alive()

    def close(self) -> None:
        self.process.close()


class Bound:
    """[CohereModel] con il modo della trascrizione fissato per un lavoro: [run_job] non lo passa."""

    def __init__(self, model: CohereModel, mode: str) -> None:
        self.model = model
        self.mode = mode

    def transcribe(self, audio: Any, **kwargs: Any) -> dict[str, Any]:
        return self.model.transcribe(audio, mode=self.mode, **kwargs)

    def close(self) -> None:
        self.model.close()
