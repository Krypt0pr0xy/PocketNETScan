#!/usr/bin/env python3
"""Builds the README pictures (docs/screens.png, docs/themes.png, docs/icon.png) from the GalleryTest shots.
Run first: ./gradlew :app:testDebugUnitTest --tests '*GalleryTest*' -Proborazzi.test.record=true"""
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
RAW = ROOT / "app/build/readme"
DOCS = ROOT / "docs"


def rounded(im, r):
    m = Image.new("L", im.size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, im.width - 1, im.height - 1), r, fill=255)
    out = im.convert("RGBA"); out.putalpha(m); return out


def sheet(images, cols, w, h, gap, r):
    rows = (len(images) + cols - 1) // cols
    out = Image.new("RGBA", (cols * w + (cols + 1) * gap, rows * h + (rows + 1) * gap), (0, 0, 0, 0))
    for i, im in enumerate(images):
        im = im.resize((w, int(im.height * w / im.width)), Image.LANCZOS).crop((0, 0, w, h))
        out.alpha_composite(rounded(im, r), (gap + (i % cols) * (w + gap), gap + (i // cols) * (h + gap)))
    return out


shots = [DOCS / "screens" / f for f in ("01_wlan.png", "04_karte.png", "02_netzwerk.png", "03_ports.png", "05_werkzeuge.png")]
sheet([Image.open(f) for f in shots], 5, 300, 650, 24, 28).save(DOCS / "screens.png", optimize=True)

styles = ["STANDARD", "KONTRAST", "FEUILLETON", "MAGAZIN", "TERMINAL"]
themes = [Image.open(RAW / f"theme_{s}_{m}.png") for m in ("light", "dark") for s in styles]
sheet(themes, 5, 260, 420, 24, 26).save(DOCS / "themes.png", optimize=True)

icon = Image.open(RAW / "icon_raw.png").convert("RGBA")
c = icon.width // 6   # adaptive icon: outer 1/6 is safe zone
rounded(icon.crop((c, c, icon.width - c, icon.height - c)).resize((160, 160), Image.LANCZOS), 36).save(DOCS / "icon.png", optimize=True)
print("docs/screens.png, docs/themes.png, docs/icon.png")
