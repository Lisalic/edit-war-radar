#!/usr/bin/env python3
"""Cut the window's fonts from the originals in scripts/fonts.

JavaFX cannot use variable fonts, in-between weights or letter spacing, so each weight becomes a family of its own,
with the -0.01em spacing built in. Needs fonttools:

  pip install fonttools && python3 scripts/build_fonts.py
"""
from pathlib import Path

from fontTools import subset
from fontTools.pens.ttGlyphPen import TTGlyphPen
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

# Linux only: Hebrew and Arabic with the Latin letters and marks around them in one font, see Ui.oneFont. JavaFX draws
# the invisible direction marks there as the shape for a missing letter, so that shape is empty.
font = TTFont(SOURCES / "DejaVuSans.ttf")
cut = subset.Subsetter(subset.Options(notdef_outline=True, layout_features=["*"], hinting=False))
cut.populate(unicodes=[*range(0x20, 0x250), *range(0x590, 0x780), *range(0x2000, 0x2070), *range(0x20A0, 0x20C0),
                       *range(0x2190, 0x2200), *range(0xFB1D, 0xFE00), *range(0xFE70, 0xFF00)])
cut.subset(font)
font["glyf"][".notdef"] = TTGlyphPen(None).glyph()
rename(font, "Radar Hebrew Arabic")
font.save(TARGET / "RadarHebrewArabic.ttf")

(TARGET / "JetBrainsMono.ttf").write_bytes((SOURCES / "JetBrainsMono.ttf").read_bytes())
