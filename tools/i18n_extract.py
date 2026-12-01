#!/usr/bin/env python3
"""Lists every German UI text of the app (the translation keys) one per line.

Sources: tr("…") literals, and texts that reach tr() through a variable: enum labels, status and
step texts. JUnit I18nTest checks that assets/i18n_en.txt has a line for each of them.
Usage: tools/i18n_extract.py [--missing]   (with --missing: only keys without translation)
"""
import os, re, sys
ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "java")
LIT = r'"((?:[^"\\$\n]|\\.)*)"'
patterns = [
    re.compile(r'\btr\(\s*' + LIT),                                        # tr("…")
    re.compile(r'\b[A-Z][A-Z0-9_]+\(\s*' + LIT),                            # enum entries: NAME("Label", …), several per line
    re.compile(r'^\s*[A-Z0-9_]+\(\s*' + LIT + r'\s*,\s*' + LIT, re.M),    # second literal (Tool description)
    re.compile(r'Step\(\s*' + LIT + r'\s*,\s*State\.\w+\s*,\s*' + LIT),    # internet check
    re.compile(r'(?:status|msg|info|error|note) = ' + LIT),                 # status texts
    re.compile(r'Exception\(\s*' + LIT + r'\s*\)'),                         # messages shown to the user
    re.compile(r'-> ' + LIT + r'\s*$', re.M),                               # when branches returning text
    re.compile(r'\bto ' + LIT + r'\s*[,)]'),                                # map entries "_ipp._tcp" to "Drucker (IPP)"
    re.compile(r'(?:if \([^)]*\)|else) ' + LIT),                            # if (…) "Text" else "Text"
    re.compile(r'"((?:[^"\\$\n]|\\.)*[äöüÄÖÜß„“–…](?:[^"\\$\n]|\\.)*)"'),    # any text with German letters or typography
]
keys = []
for dp, _, fs in os.walk(ROOT):
    for f in fs:
        if not f.endswith(".kt"): continue
        src = open(os.path.join(dp, f), encoding="utf-8").read()
        for p in patterns:
            for m in p.finditer(src):
                for g in m.groups():
                    if g is None: continue
                    k = g.encode().decode("unicode_escape").encode("latin-1").decode("utf-8") if "\\" in g else g
                    # only texts with letters, not ids, units or technical tokens
                    if not re.search(r"[A-Za-zÄÖÜäöüß]{3}", k) or re.fullmatch(r"[_a-z0-9.\-]+", k) or "[^" in k: continue
                    if k not in keys: keys.append(k)
if "--missing" in sys.argv:
    have = set()
    path = os.path.join(ROOT, "..", "assets", "i18n_en.txt")
    if os.path.exists(path):
        have = {l.split("\t")[0] for l in open(path, encoding="utf-8") if "\t" in l}
    keys = [k for k in keys if k.replace("\n", "\\n") not in have]
for k in keys: print(k.replace("\n", "\\n"))
