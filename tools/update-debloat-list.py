#!/usr/bin/env python3
"""Refreshes app/src/main/assets/debloat/uad_lists.json from Universal Android Debloater Next
Generation (GPL-3.0, https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation).

    python3 tools/update-debloat-list.py [path/to/uad_lists.json]

Without an argument it downloads the list from the project's main branch. Only the fields the app
reads are kept (list, removal, description, dependencies, neededBy) and the JSON is minified.
"""
import json, os, sys, urllib.request

URL = ("https://raw.githubusercontent.com/Universal-Debloater-Alliance/"
       "universal-android-debloater-next-generation/main/resources/assets/uad_lists.json")
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "debloat", "uad_lists.json")
REMOVALS = {"Recommended", "Advanced", "Expert", "Unsafe"}

if len(sys.argv) > 1:
    data = json.load(open(sys.argv[1], encoding="utf-8"))
else:
    with urllib.request.urlopen(URL, timeout=60) as r:
        data = json.load(r)

out = {}
for pkg, e in sorted(data.items()):
    if e.get("removal") not in REMOVALS:
        continue
    item = {"list": e.get("list", ""), "removal": e["removal"], "description": e.get("description", "").strip()}
    for key in ("dependencies", "neededBy"):
        values = [v for v in e.get(key) or [] if v]
        if values:
            item[key] = values
    out[pkg] = item

os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
print(len(out), "entries,", os.path.getsize(OUT), "bytes ->", os.path.normpath(OUT))
