#!/usr/bin/env python3
"""How many undos did a live run find? Compares its saved state with Wikipedia's own list of tagged undos.

  python3 scripts/evaluation/recall.py STATE.json.gz FROM TO      (times like 2026-12-22T17:19:15Z)

STATE is in the folder given to "scripts/run.sh watch --state-dir". English Wikipedia only, the last 24 hours before
the state was saved. Takes a few minutes: about 20 requests, at the pace anonymous programs are allowed. Do not run it
beside the app, they share that allowance.

Undoing only one's own edits is not a dispute, and the program does not record it. Such undos are left out of the
result: "shown" where the summary or the text proves it, "inferred" where only the edit before it was looked at.
"""
import gzip
import json
import re
import sys

from wikipedia import REVERT_TAGS, base36, query, to_iso, to_ms

DAY_MS = 86_400_000
CONTRIBUTIONS_LINK = re.compile(r"\[\[[^:\]|]+:(?:Contributions|Contribs)/([^|\]]+)[|\]]", re.I)


def fetch_undos(since: int, until: int) -> list[dict]:
    undos = []
    for tag in REVERT_TAGS:
        more = {}
        while more is not None:
            answer = query(list="recentchanges", rctag=tag, rctype="edit", rclimit=500, rcstart=to_iso(until), rcend=to_iso(since),
                           rcprop="title|ids|user|timestamp|flags|comment|sha1", **more)
            undos += answer["query"]["recentchanges"]
            more = answer.get("continue")
    return undos


def fetch_authors(revisions: list[int]) -> dict[int, str]:
    authors = {}
    for i in range(0, len(revisions), 50):
        answer = query(prop="revisions", rvprop="ids|user", revids="|".join(map(str, revisions[i:i + 50])))
        for page in answer["query"].get("pages", []):
            authors |= {r["revid"]: r.get("user") for r in page.get("revisions", [])}
    return authors


def own_edits_only(undo: dict, author_before: str | None, history: dict | None) -> str | None:
    """"shown" or "inferred" if the editor undid nobody else, None if somebody else's edit was undone."""
    me, comment = undo.get("user"), undo.get("comment", "")
    if author_before != me:
        return None
    if history and undo.get("sha1"):
        same_text = [r["id"] for r in history["revs"] if r["id"] < undo["old_revid"] and r.get("sha1") == base36(undo["sha1"])]
        if same_text:
            between = {r["user"] for r in history["revs"] if same_text[-1] < r["id"] < undo["revid"]}
            return "shown" if between <= {me} else None
    named = CONTRIBUTIONS_LINK.search(comment)
    if named and named[1].replace("_", " ").strip() == me and comment.lower().startswith("undid"):
        return "shown"
    return "inferred"


def report(state: dict, undos: dict[int, dict], authors: dict[int, str]) -> None:
    found = {r["revId"] for r in state["reverts"] if r["wiki"] == "enwiki"}
    for name, articles in (("articles", True), ("other pages", False)):
        part = {i: u for i, u in undos.items() if (u["ns"] == 0) == articles}
        missing = [i for i in part if i not in found]
        own = [own_edits_only(part[i], authors.get(part[i]["old_revid"]), state["histories"].get(f"enwiki|{part[i]['pageid']}"))
               for i in missing]
        shown, inferred = own.count("shown"), own.count("inferred")
        print(f"{name}: found {len(part) - len(missing)} of {len(part) - shown - inferred} undos of somebody else's edit; "
              f"left out {shown + inferred} of the editor's own ({shown} shown, {inferred} inferred)")
        for revision, reason in zip(missing, own):
            if reason is None:
                print(f"   missing: {part[revision]['timestamp']}  {part[revision]['title']}  revision {revision}")


def main() -> None:
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    with gzip.open(sys.argv[1]) as f:
        state = json.load(f)
    start, end = map(to_ms, sys.argv[2:])
    if start < state["savedMs"] - DAY_MS:
        sys.exit("FROM is more than 24 hours before the state was saved; the program has forgotten that part.")
    undos = {u["revid"]: u for u in fetch_undos(start, end) if not u.get("bot")}
    found = {r["revId"] for r in state["reverts"] if r["wiki"] == "enwiki"}
    report(state, undos, fetch_authors(sorted({u["old_revid"] for i, u in undos.items() if i not in found})))


if __name__ == "__main__":
    main()
