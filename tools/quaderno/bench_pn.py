#!/usr/bin/env python3
"""Q1c, solo dati sintetici. Prototipo di I/O, non un lettore PN."""

import argparse
from collections import Counter
import hashlib
import io
import json
import math
import os
from pathlib import Path
import shutil
import struct
import sys
from tempfile import TemporaryDirectory
from time import perf_counter
from unittest.mock import patch
from zipfile import BadZipFile, ZipFile, ZipInfo


MIB = 1024 ** 2
COUNT = 100
HEADER = "pampa-note.json"
HISTORY = "private/history"
REMOVED = [b"Q1c/rimosso/" + name for name in (
    b"frase", b"tratto", b"bordo", b"fonte", b"trascrizione", b"taglio", b"registrazione"
)]


def check(condition, message):
    if not condition:
        raise ValueError(message)


def stroke(i):
    # ID + 128 campioni x, y, tempo relativo e pressione.
    return struct.pack("<I", i) + b"".join(
        struct.pack("<4H", x, i + x % 17, 4 * x, 256 + x) for x in range(128)
    )


def ink(i):
    return f"ink/{i:04d}"


def sync(file):
    file.flush()
    os.fsync(file.fileno())


def sync_dir(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


class Meter:
    """Conta i byte fra zipfile e il file, incluse riletture e riscritture."""

    def __init__(self, file, totals):
        self.file = file
        self.totals = totals

    def __getattr__(self, name):
        return getattr(self.file, name)

    def read(self, size=-1):
        data = self.file.read(size)
        self.totals["read"] += len(data)
        return data

    def write(self, data):
        size = self.file.write(data)
        self.totals["written"] += size
        return size


def manifest(z, n, audio, text, private):
    z.writestr(ZipInfo(HEADER), json.dumps(dict(
        format="q1c-experiment", generation=n, audio=audio, text=text, private=private
    ), sort_keys=True))


def seed(path, mib):
    block = hashlib.shake_256(b"Q1c").digest(MIB)
    digest = hashlib.sha256()
    for _ in range(mib):
        digest.update(block)
    audio = digest.hexdigest() if mib else None
    with path.open("wb") as file:
        with ZipFile(file, "w") as z:
            if audio:
                with z.open(ZipInfo("blobs/" + audio), "w", force_zip64=True) as blob:
                    for _ in range(mib):
                        blob.write(block)
            z.writestr(ZipInfo(HISTORY), b"\n".join(REMOVED))
            manifest(z, 0, audio, "pagina corrente", True)
        sync(file)
    sync_dir(path.parent)
    return audio


def inspect(z, full):
    """Legge solo lo ZIP. In verifica completa controlla anche i byte riusati."""
    m = json.loads(z.read(HEADER))
    n = m["generation"]
    check(m["format"] == "q1c-experiment" and 0 <= n <= COUNT, "manifesto")
    names = ["blobs/" + m["audio"]] if m["audio"] else []
    if m["private"]:
        names.append(HISTORY)
    names.extend(ink(i) for i in range(1, n + 1))
    check(z.namelist() == names + [HEADER], "indice incompleto o duplicato")
    for i in range(1 if full else max(1, n), n + 1):
        data = z.read(ink(i))
        check(len(data) == 1028 and struct.unpack_from("<I", data)[0] == i, "tratto")
    if full and m["private"]:
        z.read(HISTORY)  # CRC
    if full and m["audio"]:
        digest = hashlib.sha256()
        with z.open(names[0]) as blob:
            for block in iter(lambda: blob.read(MIB), b""):
                digest.update(block)
        check(digest.hexdigest() == m["audio"], "audio")
    return m


def offline(path, n, audio, private=True):
    totals = Counter()
    start = perf_counter()
    with path.open("rb") as file, ZipFile(Meter(file, totals)) as z:
        m = inspect(z, full=True)
        check((m["generation"], m["audio"], m["private"], m["text"]) ==
              (n, audio, private, "pagina corrente"), "stato inatteso")
        if private:
            check(z.read(HISTORY) == b"\n".join(REMOVED), "storia privata")
        for i in range(1, n + 1):
            check(z.read(ink(i)) == stroke(i), "campioni diversi")
    return totals["read"], (perf_counter() - start) * 1000


def checkpoint(path, mode, totals, delta=None, export=None):
    """A ricrea anche per compattare/esportare. B non tocca il prefisso."""
    append = mode == "B"
    target = export or path
    staged = path if append else target.with_suffix(".tmp")
    before = path.stat().st_size
    with path.open("rb") as src, ZipFile(Meter(src, totals)) as old:
        m = inspect(old, full=False)
        n = m["generation"]
        with staged.open("r+b" if append else "w+b") as file:
            if append:
                file.seek(0, os.SEEK_END)
            with ZipFile(Meter(file, totals), "w") as new:
                active = old.infolist()[:-1]  # il manifesto è sempre l'ultimo
                if append:
                    # Dettaglio interno di CPython, solo per questo esperimento.
                    # Riusa gli offset e pubblica una directory centrale nuova.
                    new.filelist.extend(active)
                else:
                    for info in active:
                        media = info.filename.startswith("blobs/")
                        if export and not (media or info.filename.startswith("ink/")):
                            continue
                        with old.open(info) as inp, new.open(
                            ZipInfo(info.filename), "w", force_zip64=media
                        ) as out:
                            shutil.copyfileobj(inp, out, length=MIB)
                if delta is not None:
                    n += 1
                    new.writestr(ZipInfo(ink(n)), delta)
                manifest(new, n, m["audio"], m["text"], export is None)
            sync(file)
    with staged.open("rb") as file, ZipFile(Meter(file, totals)) as z:
        published = inspect(z, full=not append)
        check(published["generation"] == n, "generazione")
        if delta is not None:
            check(z.read(ink(n)) == delta, "modifica")
    peak = staged.stat().st_size
    if not append:
        peak += before
        os.replace(staged, target)
        sync_dir(target.parent)
    return peak


def journal(base, delta):
    data = struct.pack("<I", base) + delta
    return hashlib.sha256(data).digest() + data


def pending(record, n):
    if len(record) < 32 + 4 + 1028:
        return None
    check(len(record) == 32 + 4 + 1028, "lunghezza journal")
    check(hashlib.sha256(record[32:]).digest() == record[:32], "journal corrotto")
    base, seq = struct.unpack_from("<II", record, 32)
    check(seq == base + 1 and n in (base, seq), "journal fuori sequenza")
    check(record[36:] == stroke(seq), "journal con comando diverso")
    return record[36:] if n == base else None


def run(path, mode, mib, steps, audio):
    totals = Counter()
    log_ms, commit_ms = [], []
    peak = journal_bytes = 0
    log = path.with_suffix(".journal")
    with log.open("wb") as file:
        sync_dir(log.parent)
        begin = perf_counter()
        for i in range(1, steps + 1):
            delta = stroke(i)
            start = perf_counter()
            journal_bytes += file.write(journal(i - 1, delta))
            sync(file)
            log_ms.append((perf_counter() - start) * 1000)
            size = checkpoint(path, mode, totals, delta)
            commit_ms.append((perf_counter() - start) * 1000)
            peak = max(peak, size + file.tell())
            file.seek(0)
            file.truncate()
            sync(file)
        elapsed_loop = (perf_counter() - begin) * 1000
    log.unlink()
    read, elapsed = offline(path, steps, audio)
    p = math.ceil(steps * 0.95) - 1
    print(f"{mode} audio_MiB={mib} n={steps} PN_R={totals['read']} PN_W={totals['written']} "
          f"journal_W={journal_bytes} picco={peak} finale={path.stat().st_size} "
          f"journal_ms_p95={sorted(log_ms)[p]:.3f} PN_ms_p95={sorted(commit_ms)[p]:.3f} "
          f"ciclo_ms={elapsed_loop:.3f} offline_R={read} offline_ms={elapsed:.3f}")


def compact_export(path, audio):
    source = path.read_bytes()
    check(all(token in source for token in REMOVED), "mancano i marcatori di controllo")
    export = path.with_name("export.pn")
    for name, target in (("export", export), ("compattazione", path)):
        totals = Counter()
        start = perf_counter()
        peak = checkpoint(path, "A", totals, export=export if target == export else None)
        elapsed = (perf_counter() - start) * 1000
        offline(target, COUNT, audio, private=target == path)
        final_size = target.stat().st_size
        if target == export:
            raw = export.read_bytes()
            check(not any(token in raw for token in REMOVED), "residui nell'export")
            check(path.read_bytes() == source, "originale modificato dall'export")
            export.unlink()
        print(f"{name} PN_R={totals['read']} PN_W={totals['written']} picco={peak} "
              f"finale={final_size} ms={elapsed:.3f}")


def recover(raw):
    """Solo piccole fixture in memoria, ZIP senza commento, finale di 22 byte."""
    end = len(raw)
    while True:
        pos = raw.rfind(b"PK\x05\x06", 0, end)
        if pos < 0:
            raise ValueError("nessuna generazione integra")
        end = pos
        if pos + 22 > len(raw) or raw[pos + 20:pos + 22] != b"\0\0":
            continue
        try:
            with ZipFile(io.BytesIO(raw[:pos + 22])) as z:
                return inspect(z, full=True)["generation"], pos + 22
        except (BadZipFile, KeyError, ValueError):
            continue


def restart(path, mode, record, expected):
    n, size = recover(path.read_bytes())
    with path.open("r+b") as file:
        file.truncate(size)
    delta = pending(record, n)
    if delta is not None:
        checkpoint(path, mode, Counter(), delta)
    offline(path, expected, None)
    check(pending(record, expected) is None, "ripetizione del comando")


def interruptions(path):
    seed(path, 0)
    checkpoint(path, "B", Counter(), stroke(1))
    first = path.read_bytes()
    checkpoint(path, "B", Counter(), stroke(2))
    second = path.read_bytes()
    check(second.startswith(first), "prefisso alterato")
    for cut in range(len(first), len(second)):
        check(recover(second[:cut]) == (1, len(first)), "taglio B")
    broken = bytearray(second)
    broken[second.index(stroke(2)) + 10] ^= 1
    tail = first + bytes(128 * 1024)
    check(recover(broken) == recover(tail) == (1, len(first)), "recupero B")
    check(recover(second) == (2, len(second)), "indice completo")

    record = journal(1, stroke(2))
    for cut in range(len(record)):
        check(pending(record[:cut], 1) is None, "journal parziale")
    different = stroke(2)[:-1] + bytes([stroke(2)[-1] ^ 1])
    for bad, base in ((record, 0), (record[:-1] + b"!", 1),
                      (journal(1, different), 2), (journal(1, stroke(2) + b"!"), 2)):
        try:
            pending(bad, base)
        except ValueError:
            continue
        raise ValueError("accettato journal estraneo o corrotto")

    # A si interrompe con temporaneo pronto. Simulare anche un temporaneo parziale.
    path.write_bytes(first)
    with patch("os.replace", side_effect=InterruptedError):
        try:
            checkpoint(path, "A", Counter(), stroke(2))
        except InterruptedError:
            pass
    staged = path.with_suffix(".tmp")
    check(path.read_bytes() == first, "A pubblicato in anticipo")
    offline(staged, 2, None)
    staged.write_bytes(staged.read_bytes()[:-10])
    restart(path, "A", record, 2)
    path.write_bytes(tail)
    restart(path, "B", record, 2)

    for mode in ("A", "B"):
        path.write_bytes(first)
        restart(path, mode, record[:-1], 1)  # journal parziale
        restart(path, mode, record, 2)       # prima del checkpoint
        restart(path, mode, record, 2)       # pubblicato, journal ancora presente
        restart(path, mode, b"", 2)          # journal pulito
    print(f"recupero OK tagli_B={len(second)-len(first)} tagli_journal={len(record)} "
          "CRC, coda 128 KiB, replay A/B")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--small", action="store_true", help="salta il caso da 1 GiB")
    args = parser.parse_args()
    print(sys.implementation.name, sys.version.split()[0], sys.platform, "byte logici, tempi in ms")
    with TemporaryDirectory(dir=Path(__file__).resolve().parent) as tmp:
        path = Path(tmp) / "base.pn"
        interruptions(path)
        path.unlink()
        for mib in ([0, 1] if args.small else [0, 1, 1024]):
            if shutil.disk_usage(tmp).free < (2 * mib + 64) * MIB:
                raise SystemExit("Spazio libero insufficiente per la prova.")
            other = path.with_name("a.pn")
            audio = seed(other, mib)
            if mib == 1024:
                os.link(other, path)  # riusa la base fino all'unico replace di A
            run(other, "A", mib, 1 if mib == 1024 else COUNT, audio)
            other.unlink()
            if mib != 1024:
                seed(path, mib)
            run(path, "B", mib, COUNT, audio)
            if mib == 1:
                compact_export(path, audio)
            path.unlink()


if __name__ == "__main__":
    main()
