"""
Clip e tempi di riferimento per la prova del nano di Cohere sul telefono (P-38a, PampAI/engine).

Due comandi:

  taglia       finestre WAV (16 kHz, mono, PCM16) da registrazioni vere, con `elenco.json`:
               finestre di al piu' 30 s tagliate nelle pause, alcune da 35 s esatti, e alcune che
               cominciano con ~5 s di silenzio vero dentro un file lungo (`silenzio_in_testa`).
  riferimenti  per ogni finestra il testo e i tempi delle parole del modello ufficiale in Python
               (Transformers 5.27, CTC piu' confini a 10 ms), nel formato `p38a-riferimento/1`.

`taglia` basta il Python del companion (numpy e ffmpeg); `riferimenti` va lanciato col Python di
`venv-cohere` (Transformers 5.27). Il modello si carica **dalla cartella** della cache alla revisione
chiesta, mai per nome: col nome e senza rete il tokenizer dei tempi non si trova, Transformers ripiega
in silenzio su quello del testo e i tempi sbagliano di secondi (9/12). Il JSON dice percorso, voci e
tre parole di prova del tokenizer dei tempi, proprio per accorgersene.

Le registrazioni sono personali: le finestre restano sul PC, `registrazione` porta un nome neutro.

    python riferimenti_tempi.py taglia --sorgenti sorgenti.json --out D:\\...\\clip
    venv-cohere\\Scripts\\python.exe riferimenti_tempi.py riferimenti --clip D:\\...\\clip ^
        --modello CohereLabs/cohere-transcribe-2.0-nano --revisione 5c711e69... --clean 10 --out riferimento-nano.json

I file di `silenzi` si decodificano interi in memoria (diciannove ore sono ~4,5 GB e minuti di lavoro):
mettere i piu' lunghi in fondo alla lista, che si ferma appena ha abbastanza finestre.

`sorgenti.json`:
    {"tratti": [{"file": "...m4a", "nome": "lezione-1", "da_s": 600, "a_s": 840}, ...],
     "da_35": 2,
     "silenzi": [{"file": "...m4a", "nome": "lunga-1"}, ...], "quanti_silenzi": 3}
"""

from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
import time
import unicodedata
import wave
from pathlib import Path
from typing import Any

RATE = 16000
FRAME = 1600  # 100 ms
WINDOW_MAX_S = 30.0
WINDOW_MIN_S = 20.0
LONG_S = 35.0
HEAD_SILENCE_S = 5.0
SILENCE_MIN_S = 5.0
PROVA = ("buongiorno", "perché", "trentatré")


# --- puro ------------------------------------------------------------------------------------------


def frame_db(samples: Any) -> Any:
    """Il volume di ogni 100 ms, in dB sul massimo possibile."""
    import numpy as np

    count = len(samples) // FRAME
    if count == 0:
        return np.zeros(0, dtype=np.float32)
    frames = np.asarray(samples[: count * FRAME], dtype=np.float32).reshape(count, FRAME)
    return (10 * np.log10(np.mean(frames * frames, axis=1) + 1e-10)).astype(np.float32)


def pause_cuts(db: Any, total_s: float, max_s: float = WINDOW_MAX_S, min_s: float = WINDOW_MIN_S) -> list[tuple[float, float]]:
    """
    Le finestre di un tratto: ognuna finisce nel punto piu' quieto fra `min_s` e `max_s` dal suo inizio
    (l'ultima si prende il resto se e' lunga almeno 5 s). Pura.
    """
    out: list[tuple[float, float]] = []
    start = 0.0
    while total_s - start > max_s:
        lo = int((start + min_s) * 10)
        hi = min(len(db), int((start + max_s) * 10))
        cut = start + max_s if hi <= lo else (lo + int(min(range(hi - lo), key=lambda i: db[lo + i]))) / 10
        out.append((round(start, 1), round(cut, 1)))
        start = cut
    if total_s - start >= 5.0:
        out.append((round(start, 1), round(total_s, 1)))
    return out


def silence_onsets(db: Any, quiet_below: float, loud_above: float, min_s: float = SILENCE_MIN_S) -> list[float]:
    """
    Dove riprende la voce dopo almeno `min_s` di silenzio vero (sotto `quiet_below` dB), con voce
    (sopra `loud_above`) nel secondo dopo. In secondi. Pura.
    """
    onsets: list[float] = []
    quiet = 0
    for index, level in enumerate(db):
        if level < quiet_below:
            quiet += 1
            continue
        if quiet >= int(min_s * 10) and float(max(db[index : index + 10], default=-200)) > loud_above:
            onsets.append(index / 10)
        quiet = 0
    return onsets


def normalized(word: str) -> str:
    """Come il processore prepara una parola per il tokenizer dei tempi: NFKC e casefold."""
    return unicodedata.normalize("NFKC", word).casefold()


# --- taglia ----------------------------------------------------------------------------------------


def decode(ffmpeg: str, path: str, start_s: float = 0.0, length_s: float | None = None) -> Any:
    import numpy as np

    command = [ffmpeg, "-v", "error", "-nostdin"]
    if start_s:
        command += ["-ss", f"{start_s:.3f}"]
    command += ["-i", path]
    if length_s is not None:
        command += ["-t", f"{length_s:.3f}"]
    command += ["-ac", "1", "-ar", str(RATE), "-f", "f32le", "-"]
    raw = subprocess.run(command, capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype=np.float32)


def write_wav(path: Path, samples: Any) -> str:
    import numpy as np

    pcm = (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2").tobytes()
    with wave.open(str(path), "wb") as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(RATE)
        out.writeframes(pcm)
    return hashlib.sha256(path.read_bytes()).hexdigest()


def taglia(args: argparse.Namespace) -> int:
    import numpy as np

    plan = json.loads(Path(args.sorgenti).read_text(encoding="utf-8"))
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    entries: list[dict] = []

    def add(samples: Any, name: str, start_s: float, head: bool = False) -> None:
        clip_id = f"n{len(entries) + 1:03d}"
        sha = write_wav(out / f"{clip_id}.wav", samples)
        entries.append({
            "id": clip_id, "sha256": sha, "durata_s": round(len(samples) / RATE, 3), "registrazione": name,
            "inizio_s": round(start_s, 3), "silenzio_in_testa": head,
        })

    long_left = int(plan.get("da_35", 0))
    for part in plan.get("tratti", []):
        da, a = float(part["da_s"]), float(part["a_s"])
        audio = decode(args.ffmpeg, part["file"], da, a - da)
        if long_left > 0 and len(audio) >= LONG_S * RATE:
            # Una finestra da 35 s esatti all'inizio del tratto: il resto del tratto si taglia come gli altri.
            add(audio[: int(LONG_S * RATE)], part["nome"], da)
            long_left -= 1
            audio, da = audio[int(LONG_S * RATE):], da + LONG_S
        for start, end in pause_cuts(frame_db(audio), len(audio) / RATE):
            add(audio[int(start * RATE): int(end * RATE)], part["nome"], da + start)

    wanted = int(plan.get("quanti_silenzi", 0))
    for source in plan.get("silenzi", []):
        if wanted <= 0:
            break
        audio = decode(args.ffmpeg, source["file"])
        db = frame_db(audio)
        if len(db) == 0:
            continue
        voice = float(np.percentile(db, 95))
        floor = float(np.percentile(db, 10))
        # Silenzio vero: vicino al fondo e lontano dalla voce; voce: entro 20 dB da quella del file.
        quiet_below = min(floor + 6.0, voice - 30.0)
        onsets = silence_onsets(db, quiet_below, voice - 20.0)
        # Lontani fra loro, e non all'inizio del file (deve essere «dentro» il file lungo).
        chosen: list[float] = []
        total_s = len(audio) / RATE
        for onset in onsets:
            # Dentro il file, e con tutta la finestra: una ripresa a meno di 25 s dalla fine dava una
            # finestra corta segnata lo stesso «silenzio in testa» (terza prova sul PC, 9/12).
            if onset < 60 or onset - HEAD_SILENCE_S + WINDOW_MAX_S > total_s:
                continue
            if any(abs(onset - other) < 600 for other in chosen):
                continue
            chosen.append(onset)
            if len(chosen) >= wanted:
                break
        for onset in chosen:
            start = onset - HEAD_SILENCE_S
            add(audio[int(start * RATE): int((start + WINDOW_MAX_S) * RATE)], source["nome"], start, head=True)
            wanted -= 1
    total = sum(entry["durata_s"] for entry in entries)
    (out / "elenco.json").write_text(json.dumps({"clip": entries, "totale_s": round(total, 1)}, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{len(entries)} finestre, {total / 60:.1f} min, {sum(e['silenzio_in_testa'] for e in entries)} col silenzio in testa", flush=True)
    return 0


# --- riferimenti -----------------------------------------------------------------------------------


def read_wav(path: Path) -> Any:
    import numpy as np

    with wave.open(str(path)) as source:
        if source.getframerate() != RATE or source.getnchannels() != 1 or source.getsampwidth() != 2:
            raise SystemExit(f"{path.name}: serve WAV 16 kHz mono PCM16")
        return np.frombuffer(source.readframes(source.getnframes()), dtype="<i2").astype(np.float32) / 32768.0


def riferimenti(args: argparse.Namespace) -> int:
    import torch
    import transformers
    from huggingface_hub import snapshot_download
    from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

    folder = Path(snapshot_download(
        args.modello, revision=args.revisione,
        allow_patterns=["*.json", "*.jinja", "model.safetensors", "alignment_tokenizer/*"],
    ))
    processor = AutoProcessor.from_pretrained(str(folder))
    model = AutoModelForSpeechSeq2Seq.from_pretrained(str(folder), dtype=torch.float32).eval()
    extractor = processor.feature_extractor
    extractor.dither = 0.0
    # Il processore taglia da se' ogni audio oltre `max_audio_clip_s - overlap_chunk_second` (30 s): le
    # finestre da 35 s devono restare intere, quindi la soglia sale a 35 per tutto il calcolo.
    extractor.max_audio_clip_s = max(float(extractor.max_audio_clip_s), LONG_S + float(extractor.overlap_chunk_second))
    aligner = processor.alignment_tokenizer
    proof = {word: aligner.encode(normalized(word), add_special_tokens=False) for word in PROVA}
    clip_dir = Path(args.clip)
    listing = json.loads((clip_dir / "elenco.json").read_text(encoding="utf-8"))["clip"]
    clean_ids = {entry["id"] for entry in listing[: max(0, args.clean)]}
    results: list[dict] = []
    for entry in listing:
        audio = read_wav(clip_dir / f"{entry['id']}.wav")
        for mode in ("verbatim", "clean") if entry["id"] in clean_ids else ("verbatim",):
            started = time.perf_counter()
            inputs = processor.apply_transcription_request(audio, language="it", transcript_mode=mode)
            if len(inputs["audio_chunk_index"]) != 1:
                raise SystemExit(f"{entry['id']}: il processore l'ha tagliata in {len(inputs['audio_chunk_index'])} pezzi")
            with torch.inference_mode():
                out = model.generate(
                    input_features=inputs["input_features"], attention_mask=inputs["attention_mask"],
                    decoder_input_ids=inputs["decoder_input_ids"], return_alignment_logits=True,
                )
            text = processor.decode(out.sequences, skip_special_tokens=True)
            text = text[0] if isinstance(text, list) else text
            timed = processor.align_word_timestamps(text, out.alignment_logits, inputs["attention_mask"], language="it")
            timed = timed[0] if isinstance(timed, list) else timed
            results.append({
                "id": entry["id"], "sha256": entry["sha256"], "durata_s": entry["durata_s"], "mode": mode,
                "testo": text.strip(),
                "parole": [{"w": w["text"], "inizio": round(w["timestamp"][0], 3), "fine": round(w["timestamp"][1], 3)} for w in timed["chunks"]],
                "non_allineate": [w["text"] for w in timed.get("unaligned_words") or []],
                "errore_allineamento": timed.get("alignment_error"),
                "secondi_di_calcolo": round(time.perf_counter() - started, 2),
            })
            print(f"{entry['id']} {mode}: {len(results[-1]['parole'])} parole in {results[-1]['secondi_di_calcolo']} s", flush=True)
    answer = {
        "schema": "p38a-riferimento/1",
        "modello": args.modello,
        "revisione": args.revisione,
        "cartella": str(folder),
        "transformers": transformers.__version__,
        "torch": torch.__version__,
        "dispositivo": "cpu",
        "dtype": "float32",
        "tokenizer_tempi": {
            "caricato": (folder / "alignment_tokenizer" / "tokenizer.json").is_file(),
            "percorso": str(folder / "alignment_tokenizer"),
            "voci": len(aligner),
            "prova": proof,
            "normalizzazione": "NFKC + casefold",
        },
        "opzioni": {
            "language": "it", "dither": 0.0, "tempi": "ctc+confini",
            "max_audio_clip_s": extractor.max_audio_clip_s, "overlap_chunk_second": extractor.overlap_chunk_second,
        },
        "clip": results,
    }
    Path(args.out).write_text(json.dumps(answer, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    digest = hashlib.sha256(Path(args.out).read_bytes()).hexdigest()
    print(f"scritto {args.out} (sha256 {digest})", flush=True)
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Clip e tempi di riferimento per la prova del nano (P-38a).")
    commands = parser.add_subparsers(dest="comando", required=True)
    cut = commands.add_parser("taglia")
    cut.add_argument("--sorgenti", required=True)
    cut.add_argument("--out", required=True)
    cut.add_argument("--ffmpeg", default="ffmpeg")
    ref = commands.add_parser("riferimenti")
    ref.add_argument("--clip", required=True)
    ref.add_argument("--modello", required=True)
    ref.add_argument("--revisione", required=True)
    ref.add_argument("--clean", type=int, default=10)
    ref.add_argument("--out", required=True)
    args = parser.parse_args(argv)
    return taglia(args) if args.comando == "taglia" else riferimenti(args)


if __name__ == "__main__":
    sys.exit(main())
