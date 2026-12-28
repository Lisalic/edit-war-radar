# Command line, recordings and the Kafka version

For the desktop app see the [README](../README.md). This needs JDK 21 and Maven. The commands run in the project folder;
`scripts/run.sh --help` lists every option.

```bash
scripts/build.sh package
scripts/run.sh replay data/demo.jsonl --out results/demo
open results/demo/report.html
```

Set `JAVA_HOME` if a JDK 21 is not found by itself. Java cannot run from a folder with a colon in its name, so there the
build goes to the temporary folder instead of `target/`; `EW_BUILD_DIR` sets another one.

## Watch live without a window

```bash
scripts/run.sh watch --minutes 10 --state-dir state/watch
```

The engine of the desktop app. It prints a line of figures every minute and keeps its data in the given folder. Close the
app first: both share the 10 requests a minute that Wikipedia allows.

## Record and replay

```bash
scripts/run.sh record data/current.jsonl.gz 600
scripts/run.sh replay data/current.jsonl.gz --out results/current
```

`record` takes 1 to 3600 seconds of the public feed. `replay` runs the real topology over files or folders of recordings,
in the order given and without a broker. A replay sees only what is in the file: an edit war that was already under way
counts from there on. It writes:

| File | Contents |
| --- | --- |
| `alerts.jsonl` | The latest version of each alert, with the revisions and counts behind it |
| `reverts.jsonl` | One line per undoing revision and undone editor |
| `stats.json` | Number of events, undos and alerts, and the time it took |
| `report.html` | The same to read, without scripts or outside requests |

`scripts/benchmark.py` makes a larger invented recording to measure the speed of a replay.

## Detection rules

1. Revert identification uses content SHA1 restoration within the last 15 observed revisions,
   newly added MediaWiki revert tags (`mw-rollback`, `mw-undo`, `mw-manual-revert`), then recognized
   English rollback/undo summaries. It attributes targets from observed history or the summary.
2. A **mutual-revert** alert needs at least three reverts between the same pair on a page within
   24 hours, including at least one in each direction.
3. A **three-revert-rule signal** needs four distinct reverting revisions by one user on a page
   within 24 hours. A revision reverting several users counts once for this rule.
4. Self-reverts and apparent bot participants are excluded from alerts; raw revert records remain
   available. Canary events are excluded. Users are scoped to wiki and page.
5. Sliding windows update on each input event. The alert appears on the threshold-crossing event,
   without waiting for the window to close. Overlapping qualifying windows are deduplicated into
   an episode, with higher versions emitted as the maximum count grows.

These are review signals, not findings of misconduct or policy violations. Normal vandalism
cleanup, collaborative revisions and legitimate exceptions can produce repeated reverting.

Window sizes and thresholds can be changed through environment variables or Java system properties:

```bash
EW_PAIR_WINDOW_H=12 EW_PAIR_MIN=4 scripts/run.sh replay data/demo.jsonl --out results/custom
```

Defaults: `EW_PAIR_WINDOW_H=24`, `EW_PAIR_MIN=3`, `EW_RR_WINDOW_H=24`, `EW_RR_MIN=4`.
Revision timestamps (`rev_timestamp`, falling back to `meta.dt`) drive windows, not the time a
tag-change event was published.

Known limits: an undo that MediaWiki does not tag and that is not an exact copy of an earlier version is not counted.
Wikipedia's own rule treats consecutive edits by one person as one revert; this counts every undoing revision. Bots are
recognised by flag or name only.

## Kafka, ClickHouse and Grafana

```bash
docker compose up -d
scripts/run.sh serve --sse --bootstrap 127.0.0.1:9092 --out results/live-stack \
     --checkpoint results/live-stack/sse.json --include-reverts --duration 3600
open http://127.0.0.1:3000/d/wiki-editwar-radar     # read-only, no login, this machine only
docker compose down -v
```

This path has no look-back or page-history fetch, so it starts empty. Limits are set so that the containers and the
detector stay under 2 CPUs and 1.5 GB together.
