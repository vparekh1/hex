"""Compare two HexDevPlus logcat captures, one cleanup mode per run."""
import math
import re
import statistics
import sys
from pathlib import Path

WAIT = re.compile(r"\b(Smart|Intelligent|Rambler) wait_ms=(\d+) accepted=(true|false)\b")


def timings(path, mode):
    samples = []
    attempts = 0
    pending = None
    for stage, ms, ok in WAIT.findall(Path(path).read_text()):
        if stage == "Smart":
            attempts += 1
            pending = int(ms) if ok == "true" else None
            if mode == "Smart" and pending is not None:
                samples.append(pending)
        elif mode == stage:
            if pending is not None and ok == "true":
                samples.append(pending + int(ms))
            pending = None
        else:
            raise SystemExit(f"Unexpected {stage} result in {path}. Capture only {mode}.")
    if not samples:
        raise SystemExit(f"No accepted {mode} results in {path}")
    median = statistics.median(samples)
    p95 = sorted(samples)[math.ceil(0.95 * len(samples)) - 1]
    print(f"{path}: {len(samples)}/{attempts} accepted, median {median:g} ms, p95 {p95} ms")
    return median


if __name__ == "__main__":
    if len(sys.argv) != 4 or sys.argv[1] not in ("Smart", "Intelligent", "Rambler"):
        raise SystemExit("usage: compare.py Smart|Intelligent|Rambler baseline.log optimized.log")
    before, after = (timings(path, sys.argv[1]) for path in sys.argv[2:])
    if after:
        print(f"Median speedup for accepted results: {before / after:.2f}x")
