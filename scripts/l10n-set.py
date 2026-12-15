#!/usr/bin/env python3
"""Put translations into the String Catalogs.

Usage: scripts/l10n-set.py <catalog> < translations.json
<catalog> is one of: app, widgets, watch, complications, or a path.
JSON: { "English key": {"da": "...", "es": "...", "it": "..."} , ... }
A language value may be a plural object {"one": "...", "other": "..."}; then the key must hold a
single %lld (or %d) count and the plural goes under variations.plural. Use language "en" to give
the English source its own plural forms (1 day / 2 days).
"""
import json, os, re, sys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
paths = {
    "app": "FiatPreheat/Resources/Localizable.xcstrings",
    "widgets": "VarmeWidgets/Localizable.xcstrings",
    "watch": "VarmeWatch/Localizable.xcstrings",
    "complications": "VarmeWatchComplications/Localizable.xcstrings",
}
target = sys.argv[1]
path = os.path.join(root, paths.get(target, target))
cat = json.load(open(path))
data = json.load(sys.stdin)
missing = []
for key, langs in data.items():
    entry = cat["strings"].get(key)
    if entry is None:
        missing.append(key)
        continue
    locs = entry.setdefault("localizations", {})
    for lang, val in langs.items():
        if isinstance(val, dict):
            locs[lang] = {"variations": {"plural": {
                form: {"stringUnit": {"state": "translated", "value": text}} for form, text in val.items()}}}
        else:
            locs[lang] = {"stringUnit": {"state": "translated", "value": val}}
    # placeholders must match the key
    n = len(re.findall(r"%(?:\d+\$)?(?:lld|@|d|f|\.\d+f)", key))
    for lang, val in langs.items():
        for text in (val.values() if isinstance(val, dict) else [val]):
            m = len(re.findall(r"%(?:\d+\$)?(?:lld|@|d|f|\.\d+f)", text))
            if m != n:
                print(f"WARN placeholder count {key!r} [{lang}] key has {n}, text has {m}: {text!r}")
with open(path, "w") as f:
    json.dump(cat, f, ensure_ascii=False, indent=2, sort_keys=True)
    f.write("\n")
if missing:
    print("NOT IN CATALOG:", *missing, sep="\n  ")
print(f"{target}: updated {len(data) - len(missing)} keys")
