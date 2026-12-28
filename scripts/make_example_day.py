"""Writes a made-up day of edits, for the pictures in the README. Articles, people and edits are all invented.

  python3 scripts/make_example_day.py OUT.jsonl
"""
import datetime
import json
import sys

END = datetime.datetime(2026, 12, 24, 12, 0, tzinfo=datetime.timezone.utc)
rows, rev = [], 900_000


def edit(page, title, wiki, minutes_before_end, user, text, comment, tags=()):
    global rev
    rev += 1
    t = (END - datetime.timedelta(minutes=minutes_before_end)).strftime("%Y-%m-%dT%H:%M:%SZ")
    prev = last.get(page)
    last[page] = rev
    rows.append((t, {"meta": {"stream": "mediawiki.revision-create", "dt": t, "domain": wiki.replace("wiki", ".wikipedia.org"), "id": f"made-up-{rev}"},
                     "database": wiki, "page_id": page, "page_title": title.replace(" ", "_"), "page_namespace": 0,
                     "rev_id": rev, "rev_parent_id": prev or rev - 1, "rev_timestamp": t, "rev_sha1": f"{page}-{text}", "comment": comment,
                     "performer": {"user_text": user, "user_is_bot": False, "user_groups": ["user"]}}))


last = {}


def war(page, title, wiki, a, b, times, why_a, why_b, first="Start"):
    """a and b keep restoring their own version at the given minutes before the end."""
    edit(page, title, wiki, times[0] + 40, "Page Starter", "A", first)
    edit(page, title, wiki, times[0] + 20, b, "B", why_b[0])
    for i, m in enumerate(times):
        edit(page, title, wiki, m, *((a, "A", why_a[i // 2 % len(why_a)]) if i % 2 == 0 else (b, "B", why_b[i // 2 % len(why_b)])))


war(1, "Lantern Bridge", "enwiki", "Maple Reader", "Harbour Notes", [148, 131, 96, 71, 44, 23, 9],
    ["Undo: the opening year has a source, please see the talk page", "Undo: still no source for 1911", "Undo: please discuss first"],
    ["Opening year is 1911", "Restoring 1911, it is on the plaque", "Restoring, see the plaque"])
war(2, "Marrow Valley Railway", "enwiki", "Old Timetable", "Signal Box 9", [88, 52, 31, 14],
    ["Undo: the line closed in stages"], ["The line closed in 1964", "Back to 1964"])
war(3, "Turm am Nordufer", "dewiki", "Kartenfreund", "Uferweg", [57, 39, 18],
    ["Höhe laut Bauplan"], ["Höhe korrigiert", "Höhe wie im Buch"])
war(4, "Faro de Punta Clara", "eswiki", "Brújula Lenta", "Marea Alta", [33, 12], ["Deshacer: falta la fuente"], ["Nueva altura"])
war(5, "Paper Moon Festival", "enwiki", "Quiet Archivist", "Festival Fan", [47, 26], ["Undo: attendance needs a source"], ["New attendance figure"])
war(6, "Glass Orchard (novel)", "enwiki", "Plot Summary", "Third Chapter", [610, 580, 544, 507, 470],
    ["Undo: summary was too long", "Undo: keep it short"], ["Longer summary", "The details matter"])
war(7, "Pont des Aubes", "frwiki", "Rive Gauche 12", "Atlas Bleu", [800, 760, 700], ["Annulation : source manquante"], ["Longueur corrigée"])
with open(sys.argv[1], "w", encoding="utf-8") as f:
    for _, r in sorted(rows, key=lambda x: x[0]):
        f.write(json.dumps(r, ensure_ascii=False) + "\n")
print(len(rows), "made-up edits")
