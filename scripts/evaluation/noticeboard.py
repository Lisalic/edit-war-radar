#!/usr/bin/env python3
"""Measure how many English Wikipedia edit-warring reports (WP:AN3) the detector would have flagged.

fetch: reads recent noticeboard archives, then the 48 hours of page history before each report, and writes
       them as a normal recording. Anonymous, read-only, at most 8 requests a minute; resumable.
score: compares the reports with the alerts of `run.sh replay` over that recording.

  python3 scripts/evaluation/noticeboard.py fetch OUT_DIR --reports 100
  scripts/run.sh replay OUT_DIR/events.jsonl.gz --out OUT_DIR/replay
  python3 scripts/evaluation/noticeboard.py score OUT_DIR
"""
import argparse
import collections
import datetime as dt
import gzip
import json
import pathlib
import re
import statistics

from wikipedia import REVERT_TAGS, base36, query, to_iso, to_ms

HEAD = re.compile(r"^==+\s*\[\[User:([^\]|]+)(?:\|[^\]]*)?\]\].*?\(Result:\s*(.*?)\)\s*==+\s*$", re.M)
PAGE = re.compile(r"'''Page[^:\n]*:?'''\s*:?\s*\{\{\s*(?:pagelinks|la|article links|page links|lx|pagelinks-multi)\s*\|\s*(?:1=)?([^}|\n]+)", re.I)
STAMP = re.compile(r"(\d\d:\d\d, \d{1,2} [A-Z][a-z]+ 20\d\d) \(UTC\)")


def parse(text):
    heads = list(HEAD.finditer(text))
    for i, h in enumerate(heads):
        body = text[h.end():heads[i + 1].start() if i + 1 < len(heads) else len(text)]
        page, stamp = PAGE.search(body), STAMP.search(body)
        if not page:
            continue
        # The reporter's signature: first timestamp outside the diff list, which carries its own dates.
        stamps = [to_ms(dt.datetime.strptime(s, "%H:%M, %d %B %Y").strftime("%Y-%m-%dT%H:%M:00Z")) for s in STAMP.findall(body)
                  ] if stamp else []
        signed = [line for line in body.splitlines() if STAMP.search(line) and re.search(r"\[\[User(?: talk)?:", line)
                  and not re.search(r"[Dd]iff[s=/|]|oldid", line)]
        if signed:
            stamps = [to_ms(dt.datetime.strptime(STAMP.findall(signed[0])[-1], "%H:%M, %d %B %Y").strftime("%Y-%m-%dT%H:%M:00Z"))]
        if not stamps:
            continue
        yield dict(user=h[1].strip().replace("_", " "), result=h[2], page=page[1].strip().replace("_", " "), reported=stamps[0])


def fetch(out, want):
    out.mkdir(parents=True, exist_ok=True)
    rep = out / "reports.json"
    if rep.exists():
        reports = json.loads(rep.read_text())
    else:
        names = []
        for d in "654":
            r = query(list="allpages", apnamespace=4, apprefix=f"Administrators' noticeboard/3RRArchive{d}", aplimit=500)
            names += [p["title"] for p in r["query"]["allpages"] if re.search(r"3RRArchive\d{3}$", p["title"])]
            if names:
                break
        names.sort(key=lambda t: int(re.search(r"(\d+)$", t)[1]), reverse=True)
        reports, seen = [], set()
        for n in ["Wikipedia:Administrators' noticeboard/Edit warring"] + names:
            r = query(prop="revisions", rvprop="content", rvslots="main", titles=n)
            text = r["query"]["pages"][0]["revisions"][0]["slots"]["main"]["content"]
            found = sorted(parse(text), key=lambda x: -x["reported"])
            print(n, len(found), flush=True)
            for x in found:
                k = (x["page"], x["reported"] // 86_400_000)
                if k not in seen:
                    seen.add(k)
                    reports.append(x)
            if len(reports) >= want:
                break
        reports = reports[:want]
        rep.write_text(json.dumps(reports, indent=1, ensure_ascii=False))
    raw = out / "pages.jsonl"
    done = {json.loads(line)["i"] for line in raw.open()} if raw.exists() else set()
    with raw.open("a") as f:
        for i, x in enumerate(reports):
            if i in done:
                continue
            r = query(prop="revisions", titles=x["page"], redirects=1, rvlimit=500, rvstart=to_iso(x["reported"]),
                    rvend=to_iso(x["reported"] - 48 * 3_600_000), rvprop="ids|timestamp|user|comment|tags|sha1")
            p = r["query"]["pages"][0]
            f.write(json.dumps(dict(i=i, title=p.get("title"), id=p.get("pageid"), ns=p.get("ns"), revs=p.get("revisions", [])),
                               ensure_ascii=False) + "\n")
            f.flush()
            if i % 10 == 0:
                print(i, len(reports), flush=True)
    events = []
    for line in raw.open():
        p = json.loads(line)
        for r in p["revs"]:
            if "user" not in r or not p["id"]:
                continue
            events.append((to_ms(r["timestamp"]), r["revid"], {
                "meta": {"stream": "mediawiki.revision-tags-change", "domain": "en.wikipedia.org", "dt": r["timestamp"]},
                "database": "enwiki", "page_id": p["id"] * 1000 + p["i"], "page_title": p["title"], "page_namespace": p["ns"],
                "rev_id": r["revid"], "rev_timestamp": r["timestamp"], "rev_parent_id": r["parentid"],
                "rev_sha1": base36(r["sha1"]) if r.get("sha1") else None, "comment": r.get("comment", ""),
                "performer": {"user_text": r["user"], "user_is_bot": False}, "tags": r.get("tags", []), "prior_state": {"tags": []}}))
    events.sort(key=lambda e: e[:2])
    with gzip.open(out / "events.jsonl.gz", "wt") as f:
        for _, _, e in events:
            f.write(json.dumps(e, ensure_ascii=False) + "\n")
    print("events", len(events))


def score(out):
    reports = json.loads((out / "reports.json").read_text())
    pages = {}
    for line in (out / "pages.jsonl").open():
        p = json.loads(line)
        pages[p["i"]] = p
    alerts = collections.defaultdict(list)
    for line in (out / "replay/alerts.jsonl").open():
        a = json.loads(line)
        alerts[a["pageId"] % 1000].append(a)
    rows = []
    for i, x in enumerate(reports):
        p = pages[i]
        when = {r["revid"]: to_ms(r["timestamp"]) for r in p["revs"]}
        by = {r["revid"]: r.get("user") for r in p["revs"]}
        # Same undo rules as the detector's inputs; used only to describe misses.
        own = [r for r in p["revs"] if r.get("user") == x["user"]]
        tagged = [r for r in own if set(REVERT_TAGS) & set(r.get("tags", []))]
        first, hit_user = None, False
        for a in alerts.get(i, []):
            need = 3 if a["rule"] == "mutual_revert" else 4
            ids = sorted(a["revIds"], key=lambda r: when.get(r, 0))
            t, sides = None, set()
            for n, r in enumerate(ids, 1):
                sides.add(by.get(r))
                if n >= need and (need == 4 or len(sides) > 1):
                    t = when[r]
                    break
            if t is not None:
                first = t if first is None else min(first, t)
                hit_user |= x["user"] in a["users"]
        res = x["result"].lower()
        kind = ("sanctioned" if re.search(r"block|protect|topic.?ban", res) and not re.search(r"not blocked|already blocked", res)
                else "no violation" if "no violation" in res else "other")
        rows.append(dict(i=i, kind=kind, result=x["result"], page=x["page"], user=x["user"], usable=len(own) > 0, edits=len(p["revs"]),
                         own=len(own), tagged=len(tagged), alert=first is not None, user_in_alert=hit_user,
                         lead_min=None if first is None else (x["reported"] - first) / 60000))
    (out / "scored.json").write_text(json.dumps(rows, indent=1, ensure_ascii=False))
    print(f"{len(rows)} reports; {sum(r['usable'] for r in rows)} where the reported user edited the page in the 48 h before")
    for k in ("sanctioned", "no violation", "other", None):
        s = [r for r in rows if r["usable"] and (k is None or r["kind"] == k)]
        hit = [r for r in s if r["user_in_alert"]]
        lead = sorted(r["lead_min"] for r in hit)
        print(f"{k or 'all':13} n={len(s):3} flagged with the reported user={len(hit):3} ({100 * len(hit) / max(1, len(s)):.0f}%)"
              + (f"  median lead before report {statistics.median(lead):.0f} min" if lead else ""))
    print("misses by number of undos the reported user made (MediaWiki tags):",
          dict(sorted(collections.Counter(min(r["tagged"], 5) for r in rows if r["usable"] and not r["user_in_alert"]).items())))


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("what", choices=["fetch", "score"])
    ap.add_argument("out", type=pathlib.Path)
    ap.add_argument("--reports", type=int, default=100)
    a = ap.parse_args()
    fetch(a.out, a.reports) if a.what == "fetch" else score(a.out)
