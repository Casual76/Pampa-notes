#!/usr/bin/env python3
"""Compare the sampled memory deltas of Quaderno X02 and X03 from two fresh processes."""

import argparse
import math
import sys
import uuid
from pathlib import Path


COUNTERS = ("heap", "native", "graphics", "process")


def read_run(lines, test):
    rows = {}
    journeys = []
    prefix = "QUADERNO_H test=" + test + " "
    for line in lines:
        if prefix not in line:
            continue
        row = dict(item.split("=", 1) for item in line.split(prefix, 1)[1].split() if "=" in item)
        phase = row.get("phase")
        if phase == "window":
            journeys.append(row)
        elif phase in ("sheet", "memory"):
            if phase in rows:
                raise ValueError(f"{test} contains more than one run")
            rows[phase] = row
    sheet, memory = rows["sheet"], rows["memory"]
    points = 121_000 if test == "X02" else 1_210_000
    if int(sheet["points"]) != points or int(sheet["strokes"]) * 121 != points or int(sheet["images"]):
        raise ValueError(f"{test} has unexpected content")
    emulator = sheet["emulated"]
    if emulator not in ("true", "false") or int(sheet["width"]) <= 0 or int(sheet["height"]) <= 0:
        raise ValueError(f"{test} has an invalid window")
    pair = uuid.UUID(sheet["pair"])
    if pair.version != 4 or int(sheet["api"]) < 26 or int(sheet["density"]) <= 0:
        raise ValueError(f"{test} has incomplete device metadata")
    steps = int(sheet["steps"])
    viewport = int(sheet["height"]) * 1600.0 / int(sheet["width"])
    travel = (38_454 if test == "X02" else 384_540) - viewport
    expected_steps = 3 if emulator == "true" else max(2, math.ceil(travel / (.8 * viewport)))
    if travel <= 0 or steps != expected_steps:
        raise ValueError(f"{test} has unexpected traversal spacing")
    trips = int(sheet["trips"])
    if steps < 2 or trips != (1 if emulator == "true" else 5) or len(journeys) != trips:
        raise ValueError(f"{test} has incomplete journeys")
    for number, row in enumerate(journeys, 1):
        expected = 2 * steps + 2
        if int(row["trip"]) != number or int(row["changes"]) != expected or int(row["changesDrawn"]) != expected:
            raise ValueError(f"{test} missed a requested view")
        measured = int(row["measured"])
        if (not 0 < measured <= expected or int(row["unmeasured"]) != expected - measured
                or row["measuredStatus"] not in ("PASS", "WARN")):
            raise ValueError(f"{test} frame coverage is inconclusive")
    # Initial sample and a separate memory pass, including the bottom view at 3x.
    if int(memory["samples"]) != 2 * steps + 4:
        raise ValueError(f"{test} has incomplete memory samples")
    growth = {}
    for key in COUNTERS:
        start, peak = memory[key + "Base"], memory[key + "Max"]
        if "null" in (start, peak) or (key == "native" and "0" in (start, peak)):
            growth[key] = None
        elif int(start) < 0 or int(peak) < int(start):
            raise ValueError(f"{test} has invalid {key} totals")
        else:
            growth[key] = int(peak) - int(start)
    return (sheet["width"], sheet["height"], emulator, pair, sheet["api"], sheet["density"]), growth


def compare(short, long):
    window, base = read_run(short, "X02")
    other_window, extended = read_run(long, "X03")
    if window != other_window:
        raise ValueError("Use the paired runs on the same display and installation")
    rows = []
    for key in COUNTERS:
        a, b = base[key], extended[key]
        if a is None or b is None or a == 0:
            rows.append((key, a, b, "unknown"))
        elif b >= 10 * a:
            rows.append((key, a, b, "at-least-10x"))
        else:
            rows.append((key, a, b, "below-10x"))
    return window[:3], rows


def ratio_string(a, b):
    # A value below the boundary must not be printed as 10.000.
    milli = b * 1000 // a
    return f"{milli // 1000}.{milli % 1000:03d}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("short", type=Path)
    parser.add_argument("long", type=Path)
    args = parser.parse_args()
    try:
        with args.short.open(encoding="utf-8") as short, args.long.open(encoding="utf-8") as long:
            (width, height, emulator), rows = compare(short, long)
    except (OSError, KeyError, ValueError) as error:
        parser.error(str(error))
    print(f"Sampled increases over the empty window with the document loaded, {width}x{height}, emulated={emulator}")
    for key, a, b, outcome in rows:
        ratio = "unknown" if outcome == "unknown" else ratio_string(a, b)
        print(f"{key} shortBytes={a} longBytes={b} ratio={ratio} sampled={outcome}")
    # Separate counters overlap. Adding Java or graphics to PSS would count memory twice.
    if any(row[-1] == "at-least-10x" for row in rows):
        return 1
    if any(row[-1] == "unknown" for row in rows):
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
