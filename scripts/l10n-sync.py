#!/usr/bin/env python3
"""Merge the strings the compiler extracted (.stringsdata) into each target's Localizable.xcstrings.

Usage: scripts/l10n-sync.py <DerivedData dir>
Build first with SWIFT_EMIT_LOC_STRINGS=YES. Existing translations are kept; keys no longer in
the code are marked stale (kept, so nothing is lost silently).
"""
import glob, json, os, sys, collections

dd = sys.argv[1]
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
catalogs = {
    "FiatPreheat": "FiatPreheat/Resources/Localizable.xcstrings",
    "VarmeWidgets": "VarmeWidgets/Localizable.xcstrings",
    "VarmeWatch": "VarmeWatch/Localizable.xcstrings",
    "VarmeWatchComplications": "VarmeWatchComplications/Localizable.xcstrings",
}
found = collections.defaultdict(dict)  # target -> key -> comment
for path in glob.glob(f"{dd}/Build/Intermediates.noindex/**/*.stringsdata", recursive=True):
    target = next((p[:-6] for p in reversed(path.split("/")) if p.endswith(".build") and p[:-6] in catalogs), None)
    if not target:
        continue
    data = json.load(open(path))
    for table, entries in data.get("tables", {}).items():
        if table != "Localizable":
            continue
        for e in entries:
            found[target].setdefault(e["key"], e.get("comment", ""))

for target, rel in catalogs.items():
    p = os.path.join(root, rel)
    cat = json.load(open(p))
    strings = cat["strings"]
    for k, comment in found[target].items():
        entry = strings.setdefault(k, {})
        if comment and "comment" not in entry:
            entry["comment"] = comment
        entry.pop("extractionState", None)
    for k, entry in strings.items():
        if k not in found[target]:
            entry["extractionState"] = "stale"
    with open(p, "w") as f:
        json.dump(cat, f, ensure_ascii=False, indent=2, sort_keys=True)
        f.write("\n")
    print(f"{target}: {len(found[target])} keys")
