#!/usr/bin/env python3
"""Builds app/src/main/assets/oui.txt.gz (MAC prefix -> manufacturer) from the IEEE MA-L list.

Usage: scripts/update_oui.py [oui.txt]   (without argument it downloads the list from the IEEE)
Output lines: "AABBCC<TAB>Name", sorted. Run again from time to time for new manufacturers.
"""
import gzip, os, re, sys, urllib.request

URL = "https://standards-oui.ieee.org/oui/oui.txt"
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "oui.txt.gz")

# legal forms that only cost space in a short list
SUFFIX = re.compile(r"[,.]?\s+(co\.?,?\s*ltd\.?|corporation|corp\.?|inc\.?|incorporated|ltd\.?|limited|llc|gmbh(\s*&\s*co\.?\s*kg)?|ag|s\.?a\.?|b\.?v\.?|s\.?r\.?l\.?|oy|ab|a/s|pty|plc|kg|co\.?)\s*$", re.I)

def short(name: str) -> str:
    n = " ".join(name.split())
    for _ in range(3):
        m = SUFFIX.sub("", n).strip().rstrip(",")
        if m == n or not m:
            break
        n = m
    return n[:40]

def main():
    if len(sys.argv) > 1:
        text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
    else:
        req = urllib.request.Request(URL, headers={"User-Agent": "Mozilla/5.0"})
        text = urllib.request.urlopen(req, timeout=120).read().decode("utf-8", "replace")
    rows = {}
    for line in text.splitlines():
        m = re.match(r"^([0-9A-F]{2})-([0-9A-F]{2})-([0-9A-F]{2})\s+\(hex\)\s+(.+)$", line.strip())
        if m:
            rows["".join(m.groups()[:3])] = short(m.group(4))
    if len(rows) < 30000:
        sys.exit(f"only {len(rows)} entries, list looks broken")
    data = "".join(f"{k}\t{v}\n" for k, v in sorted(rows.items())).encode()
    with gzip.GzipFile(OUT, "wb", mtime=0) as f:  # mtime=0: same input gives the same file
        f.write(data)
    print(f"{len(rows)} entries -> {OUT} ({os.path.getsize(OUT)} bytes)")

if __name__ == "__main__":
    main()
