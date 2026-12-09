"""
I tempi delle parole di Cohere contro quelli dell'allineatore di WhisperX, sulla stessa lezione.

Cohere Transcribe 2 da' i tempi di ogni parola dallo stesso passaggio che trascrive, e il companion
li tiene (`cohere_realign` spento). Cohere li ha provati solo su inglese, francese e olandese; sulla
VM, il 9/12, sull'italiano erano buoni (la prima parola a 1,34 s con la voce che parte a 1,3 s) ma su
due frasi di prova, non su una lezione. Questo programma trascrive una lezione vera con Cohere, poi
riallinea lo stesso testo con wav2vec2 (quello che WhisperX usava per le parole) e confronta parola
per parola: se Cohere sbaglia piu' dell'allineatore, `cohere_realign` va acceso per quella lingua.

Uso, dalla cartella `companion` e **col companion fermo** (dal menu dell'icona, «Esci»), come
`tools/holes.py`:

    .venv\\Scripts\\python.exe tools\\timings.py 3fa2c1d0 --language it --out tempi.json --sample 30

Il primo argomento e' l'inizio dello sha256 di un file dell'archivio o il percorso di un file.
`--sample` stampa N parole a caso coi due tempi, da controllare a orecchio nell'audio: dove i due
dicono cose diverse, l'unico arbitro e' ascoltare.
"""

from __future__ import annotations

import argparse
import json
import random
import statistics
import sys
import time
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
COMPANION = HERE.parent
if str(COMPANION) not in sys.path:
    sys.path.insert(0, str(COMPANION))
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import cohere_engine  # noqa: E402
import config  # noqa: E402
import whisperx_server as server  # noqa: E402
from holes import companion_running, prepare, resolve  # noqa: E402

# Oltre questo scarto (in secondi) una parola si accende nel momento sbagliato abbastanza da vedersi.
VISIBLE_S = 0.25


def pairs(cohere: list[dict], aligned: list[dict]) -> list[tuple[str, float, float, float, float]]:
    """
    Le parole con tutti e due i tempi: (parola, inizio Cohere, fine Cohere, inizio wav2vec2, fine
    wav2vec2). Si confrontano segmento per segmento, e solo dove i due hanno le stesse parole nello
    stesso ordine: una parola che l'allineatore spezza o salta non e' un errore di tempo. Pura.
    """
    out = []
    for mine, theirs in zip(cohere, aligned):
        left = [word for word in mine.get("words") or [] if word.get("start") is not None]
        right = [word for word in theirs.get("words") or [] if word.get("start") is not None and word.get("end") is not None]
        if [w["word"] for w in left] != [w["word"] for w in right]:
            continue
        out.extend(
            (a["word"], float(a["start"]), float(a["end"]), float(b["start"]), float(b["end"])) for a, b in zip(left, right)
        )
    return out


def summary(matched: list[tuple[str, float, float, float, float]]) -> dict[str, Any]:
    """Mediana, 90° percentile e quota oltre [VISIBLE_S] degli scarti di inizio e fine. Pura."""
    if not matched:
        return {"words": 0}
    starts = sorted(abs(a - c) for _, a, _, c, _ in matched)
    ends = sorted(abs(b - d) for _, _, b, _, d in matched)

    def describe(values: list[float]) -> dict[str, float]:
        return {
            "median_s": round(statistics.median(values), 3),
            "p90_s": round(values[min(len(values) - 1, int(len(values) * 0.9))], 3),
            "max_s": round(values[-1], 3),
            "visible_share": round(sum(value > VISIBLE_S for value in values) / len(values), 3),
        }

    return {"words": len(matched), "start": describe(starts), "end": describe(ends)}


def parse_args(argv: list[str] | None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="I tempi delle parole di Cohere contro quelli di wav2vec2.")
    parser.add_argument("target", help="l'inizio dello sha256 di un file dell'archivio, o il percorso di un file")
    parser.add_argument("--language", help="it, en...: senza, la si riconosce come fa il server")
    parser.add_argument("--mode", default=cohere_engine.DEFAULT_MODE, choices=cohere_engine.TRANSCRIPT_MODES)
    parser.add_argument("--sample", type=int, default=20, help="quante parole a caso stampare coi due tempi")
    parser.add_argument("--out", default="timings-report.json", help="dove scrivere il rapporto (JSON)")
    parser.add_argument("--config", help="il config.json da cui leggere dispositivo e archivio")
    parser.add_argument("--archive", help="la cartella dell'archivio, se non e' quella di config.json")
    parser.add_argument(
        "--health-url", default="http://127.0.0.1:8765/health",
        help="il companion che deve essere fermo (di serie quello vero); per una copia di prova, la sua porta",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if companion_running(args.health_url):
        print(
            f"Il companion e' acceso (risponde su {args.health_url}). Fermalo dal menu dell'icona accanto "
            "all'orologio («Esci») e riprova: questa prova carica Cohere sulla scheda come una lezione vera.",
            file=sys.stderr,
        )
        return 3
    settings = config.load(Path(args.config)) if args.config else config.load()
    settings = dict(settings, model=cohere_engine.COHERE_MODEL)
    path, label = resolve(args.target, Path(args.archive or settings["archive_root"]))
    print(f"  {label} ({path})", flush=True)
    prepare(settings)
    server.STATE["cohere_python"] = str(settings.get("cohere_python") or "")
    from whisperx.audio import SAMPLE_RATE

    audio = server.load_audio(path, SAMPLE_RATE, expected_s=server.probe_duration(path))
    total_s = len(audio) / SAMPLE_RATE
    engine = server.Engine(cohere_engine.COHERE_MODEL, transcript_mode=args.mode)
    language = args.language or server.spoken_language(
        server.LoadedAudio(audio, SAMPLE_RATE), server.FRAME_MS / 1000, engine, server.JobProgress()
    )
    if language not in cohere_engine.LANGUAGES:
        print(f"lingua {language!r}: Cohere non la conosce, non c'e' niente da confrontare", file=sys.stderr)
        return 2
    print(f"  {server.clock(total_s)} di audio, lingua {language}", flush=True)

    started = time.time()
    job = server.run_job(audio, language, engine, server.STATE["batch_size"], server.STATE["device"])
    cohere_s = time.time() - started
    segments = job["segments"]
    print(f"  Cohere: {len(segments)} segmenti in {cohere_s:.0f} s", flush=True)
    server.unload_model("tocca all'allineatore")

    started = time.time()
    whisper = server.Engine("large-v3")
    bare = [{"start": s["start"], "end": s["end"], "text": s["text"]} for s in segments]
    aligned = whisper.align(bare, language, audio, server.STATE["device"])
    align_s = time.time() - started
    print(f"  wav2vec2: riallineato in {align_s:.0f} s", flush=True)

    matched = pairs(segments, aligned)
    report = summary(matched)
    for key in ("start", "end"):
        if key in report:
            part = report[key]
            print(
                f"  {key}: mediana {part['median_s']} s, 90% entro {part['p90_s']} s, "
                f"{part['visible_share']:.1%} oltre {VISIBLE_S} s, al peggio {part['max_s']} s",
                flush=True,
            )
    sample = random.Random(0).sample(matched, min(args.sample, len(matched)))
    for word, a, b, c, d in sorted(sample, key=lambda item: item[1]):
        print(f"    {server.clock(a)}  {word:<20} Cohere {a:8.2f}-{b:8.2f}   wav2vec2 {c:8.2f}-{d:8.2f}", flush=True)

    answer = {
        "file": label,
        "audio_s": round(total_s, 1),
        "language": language,
        "mode": args.mode,
        "device": server.STATE["device"],
        "cohere_s": round(cohere_s, 1),
        "align_s": round(align_s, 1),
        "segments": len(segments),
        "compared": report,
        "visible_s": VISIBLE_S,
        "sample": [{"word": w, "cohere": [a, b], "wav2vec2": [c, d]} for w, a, b, c, d in sample],
    }
    out = Path(args.out)
    out.write_text(json.dumps(answer, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"  rapporto in {out.resolve()}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
