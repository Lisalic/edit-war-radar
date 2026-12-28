#!/usr/bin/env python3
"""Delays, errors and memory of a live run, from its saved state and what it printed. No network.

  scripts/run.sh watch --state-dir RUN --minutes 120 | tee RUN.log
  python3 scripts/evaluation/delays.py RUN/state.json.gz RUN.log FROM TO      (times like 2026-12-23T21:41:30Z)

Delays count from the edit on Wikipedia: to its undo being on the board, and to the alert. Only alerts the program saw
happen are counted, not the ones it found while catching up.
"""
import gzip
import json
import math
import sys

from wikipedia import to_ms


def show(name: str, delays_ms: list[int]) -> None:
    if not delays_ms:
        print(f"{name}: none")
        return
    ordered = sorted(delays_ms)
    median, ninety = (ordered[math.ceil(share * len(ordered)) - 1] / 1000 for share in (0.5, 0.9))
    print(f"{name}: {len(ordered)}, median {median:.1f} s, 90% within {ninety:.1f} s, worst {ordered[-1] / 1000:.1f} s")


def main() -> None:
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    with gzip.open(sys.argv[1]) as f:
        state = json.load(f)
    with open(sys.argv[2]) as f:
        status = [json.loads(line) for line in f if line.startswith('{"t"')]
    start, end = map(to_ms, sys.argv[3:])

    undos = [r for r in state["reverts"] if start <= r["ts"] <= end]
    delays = [r["detectedMs"] - r["ts"] for r in undos]
    show("undos, all languages", delays)
    show("undos, English", [r["detectedMs"] - r["ts"] for r in undos if r["wiki"] == "enwiki"])
    for limit in (10, 60, 600):
        print(f"   later than {limit} s: {sum(d > limit * 1000 for d in delays)} of {len(delays)}")
    alerts = [f for f in state["found"].values() if start <= f["foundMs"] <= end]
    show("live alerts", [a["lagMs"] for a in alerts if a["live"]])
    print("alerts found while catching up:", sum(not a["live"] for a in alerts))

    last = status[-1]
    print(f"{last['up_s'] / 3600:.1f} hours, {last['wikipedia_edits']} edits, {last['reverts']} undos, {last['gaps']} gaps, "
          f"{last['errors']} errors, {last['api_429']} of {last['api_requests']} requests refused")
    print(f"highest heap {max(s['heap_mb'] for s in status)} MB, longest request queue {max(s['api_waiting'] for s in status)}")


if __name__ == "__main__":
    main()
