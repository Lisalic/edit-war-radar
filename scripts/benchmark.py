#!/usr/bin/env python3
"""Generate independent synthetic wars for a small, repeatable, one-thread replay benchmark."""
import argparse
import json
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("output", type=Path)
parser.add_argument("--pages", type=int, default=1000)
args = parser.parse_args()
if not 1 <= args.pages <= 10000:
    parser.error("--pages must be 1..10000")
demo = [json.loads(line) for line in (Path(__file__).resolve().parent.parent / "data/demo.jsonl").read_text().splitlines()]
args.output.parent.mkdir(parents=True, exist_ok=True)
with args.output.open("w", encoding="utf8") as writer:
    # Interleave pages by revision time: resetting time per page exceeds the topology's grace.
    for i, template in enumerate(demo):
        for page in range(1, args.pages + 1):
            event = dict(template, page_id=page, page_title=f"Synthetic_benchmark_{page}",
                         rev_id=page * 100 + i, rev_parent_id=page * 100 + i - 1)
            writer.write(json.dumps(event, separators=(",", ":")) + "\n")
print(f"Generated {args.pages * len(demo)} synthetic revisions; expect {args.pages} alerts.")
