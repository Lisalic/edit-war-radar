# How it was measured

All runs used live, public Wikipedia data and the engine as it was on the given day.

## 24 hours without a break

27 December 2026 09:46 to 28 December 09:51 UTC, on a Linux server (Core i7-8750H, Java 21, two cores), engine only,
starting from an empty state:

```bash
scripts/run.sh watch --minutes 1445 --state-dir RUN | tee RUN.log
python3 scripts/evaluation/delays.py RUN/state.json.gz RUN.log FROM TO
python3 scripts/evaluation/recall.py RUN/state.json.gz FROM TO
```

| | |
| --- | --- |
| Received | 3,720,179 events, 522,217 Wikipedia edits, 12,225 undos |
| Live alerts | 149: median 2.9 s after the edit, 90% within 8.2 s, worst 1,117 s |
| Undos on the board | 10,451: median 3.3 s, 90% within 131 s, 587 later than 10 minutes |
| API requests | 9,205, none refused |
| Memory of the process | highest 367 MB; most of the rise in the first 12 hours, still rising slowly at the end |
| Restart from the saved state | 0 of 10,418 undos lost |

**Recall** compares the undos found with every edit in English articles that Wikipedia itself tagged as an undo, rollback
or manual revert. 328 undos by people who only undid themselves are left out. An undo without such a tag is in neither number, so
this is recall against Wikipedia's tags, not against all undos.

## Two hours on a laptop

24 December 2026, MacBook Air M4: 215 of 215 undos of somebody else's edit found in English articles. 11 live alerts,
median 3.0 s, worst 14.7 s.

## Cases from the noticeboard

On 22 December 2026, the 120 latest reports from English Wikipedia's
[edit-warring noticeboard](https://en.wikipedia.org/wiki/Wikipedia:Administrators%27_noticeboard/Edit_warring) were
replayed with the 48 hours of page history before each:

```bash
python3 scripts/evaluation/noticeboard.py fetch OUT --reports 120
scripts/run.sh replay OUT/events.jsonl.gz --out OUT/replay
python3 scripts/evaluation/noticeboard.py score OUT
```

In 112 the reported person had edited the page in that time. 80 of those ended in a block, a ban or a protected page; the
detector flagged the reported person in 53 of them (66%), the median 143 minutes before the report. Of the 40 misses among
all 112, 34 were by people with fewer than two tagged undos.
