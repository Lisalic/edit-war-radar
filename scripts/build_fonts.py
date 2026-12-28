#!/usr/bin/env python3
"""Cut the window's fonts from the originals in scripts/fonts.

JavaFX cannot use variable fonts, in-between weights or letter spacing, so each weight becomes a family of its own,
with the -0.01em spacing built in. Needs fonttools:

  pip install fonttools && python3 scripts/build_fonts.py
"""
from pathlib import Path

from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parents[1]
SOURCES, TARGET = ROOT / "scripts/fonts", ROOT / "src/main/resources/fonts"
TRACKING = -0.01


def rename(font, family):
    names = font["name"]
    names.names = [n for n in names.names if n.nameID not in (3, 16, 17, 21, 22, 25)]
    for i, text in {1: family, 2: "Regular", 3: f"{family}; Edit-War Radar", 4: family, 6: family.replace(" ", "") + "-Regular"}.items():
        names.setName(text, i, 3, 1, 0x409)


for family, weight in {"Inter": 400, "Inter Medium": 500, "Inter SemiBold": 600}.items():
    font = instantiateVariableFont(TTFont(SOURCES / "Inter.ttf"), {"opsz": 14, "wght": weight})
    extra = round(TRACKING * font["head"].unitsPerEm)
    widths = font["hmtx"].metrics
    for glyph, (width, bearing) in widths.items():
        if width > 100:         # leave the marks that sit on other letters
            widths[glyph] = (width + extra, bearing)
    rename(font, family)
    font.save(TARGET / f"{family.replace(' ', '')}.ttf")

(TARGET / "JetBrainsMono.ttf").write_bytes((SOURCES / "JetBrainsMono.ttf").read_bytes())
