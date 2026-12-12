#!/usr/bin/env python3
"""Builds the reading typefaces Quokka bundles: pinned upstream fonts -> app/src/main/res/font/,
and each family's license -> app/src/main/assets/licenses/ofl_<face>.txt.

    mise exec -- python3 fonts/build.py

The sources are files of the google/fonts repository at one pinned commit, each checked against
its SHA-256. Variable fonts become static instances, one per style the reader uses (regular,
italic, bold, bold italic), at the text optical size. Every glyph, character and OpenType
feature stays, so no script or small capital is lost; the TrueType hinting goes, which changes
almost nothing at phone densities: at 18 sp on a 420 dpi screen, hinted and unhinted Fira Sans
differ in 0.02% of the page's pixels by more than 30% of their value.

A face whose license reserves its name (Andika) is copied exactly as published, because the
SIL Open Font License lets only the unmodified font keep a reserved name.

The license wants its full text to travel with the fonts, so each family's OFL.txt, from the same
commit and checked the same way, is copied byte for byte into the app's assets. Assets ship
whether or not code reads them, unlike resources, so release shrinking never drops a license.

It fails unless every face covers Latin and Cyrillic, Greek too when its source has it, and has
small capitals for Latin and Cyrillic. The script needs fontTools; it installs the pinned
version into build/fonts-venv when it is missing.
"""

import hashlib
import os
import subprocess
import sys
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/res/font"
LICENSES = ROOT / "app/src/main/assets/licenses"
CACHE = ROOT / "build/fonts-src"
VENV = ROOT / "build/fonts-venv"
FONTTOOLS = "fonttools==4.69.1"

# google/fonts at this commit; every source file below is read from it.
COMMIT = "0e6dc32c88ce651753b8b22e253376c7576c01bf"

STYLES = ("regular", "italic", "bold", "bold_italic")
WEIGHTS = {"regular": 400, "italic": 400, "bold": 700, "bold_italic": 700}

# Each face: its google/fonts directory, its "license" file there, and either a variable
# "upright" and "italic" file with the axes to pin besides weight, or one "static" file per style
# in STYLES order. Files map to their SHA-256.
FACES = {
    # A warm book serif, made for reading on screens (Google Play Books). The default.
    "literata": {
        "dir": "ofl/literata",
        "license": ("OFL.txt", "8742963604cd89dc81437811a850018fc03b2bfad686d7422c8235967c87614e"),
        "upright": ("Literata[opsz,wght].ttf", "b41138c9373112f32abb589cc22e8674b06ed4048b0c513be922bdd26f274440"),
        "italic": ("Literata-Italic[opsz,wght].ttf", "d483dfaeba9cbf4ce71d32a52ee65df82f7e35b15fff8d1011cdb242d1fcd465"),
        # Literata's own named instances sit at 12 pt, its text size.
        "axes": {"opsz": 12},
    },
    # A clean humanist sans, drawn for small screens.
    "firasans": {
        "dir": "ofl/firasans",
        "license": ("OFL.txt", "8f24842e9174beda18a556c2ae7d54f5dc444340c19a3a9ef77e23bca366adbd"),
        "static": [
            ("FiraSans-Regular.ttf", "c29556a2719bf613ef3d5e070e40d903a8965d9c081beca1375dc1e6e0f93c23"),
            ("FiraSans-Italic.ttf", "a4204f9a8029c1c55daa5385ac95936f74abea3e232770f1fb2862a19d1dfa13"),
            ("FiraSans-Bold.ttf", "a4d8e149ecdd4874a0726eb0af894488b3b31c423d6b0017c8f415ed1b795b45"),
            ("FiraSans-BoldItalic.ttf", "1b96c16db9819bcaa9d588068bb397bb6e977c4874965d3d50d789a1943757eb"),
        ],
    },
    # Highly legible: letters that can't be mistaken for each other, made by SIL for new readers.
    "andika": {
        "dir": "ofl/andika",
        "license": ("OFL.txt", "43ee152fcd7be0c6eb3468f3012e776cb75bf88f5dec548be0aa4619bf438f9e"),
        "static": [
            ("Andika-Regular.ttf", "202b96b1f174a4a43baefe885b40dacacb81786755efd08ed4b7704e79c45515"),
            ("Andika-Italic.ttf", "6a4a0dd26d28f577b51dd6afb5acf6fd91ab21694e25649c270a32179bb52a62"),
            ("Andika-Bold.ttf", "4361126189a2d0e0da66999352db58aaf1b4ca940faf8a8239d725f8303d890d"),
            ("Andika-BoldItalic.ttf", "2d000f8791a1827c0c4d411e9f4593c4fc2db0fdbb868bb1f863593b3d3968e6"),
        ],
        # "Andika" and "SIL" are reserved font names.
        "reserved": True,
    },
}

LATIN = [*range(0x41, 0x5B), *range(0x61, 0x7B), *range(0xC0, 0x100)]
CYRILLIC = [*range(0x410, 0x450), 0x401, 0x451]
GREEK = [*range(0x391, 0x3A2), *range(0x3A3, 0x3AA), *range(0x3B1, 0x3CA)]
LATIN_LOWER = range(0x61, 0x7B)
CYRILLIC_LOWER = range(0x430, 0x450)


def ensure_fonttools():
    try:
        import fontTools  # noqa: F401
    except ImportError:
        python = VENV / "bin/python"
        if not python.exists():
            subprocess.run([sys.executable, "-m", "venv", str(VENV)], check=True)
            subprocess.run([str(python), "-m", "pip", "install", "-q", FONTTOOLS], check=True)
        os.execv(str(python), [str(python), *sys.argv])


def fetch(directory, source):
    """The source file, downloaded once into the cache and checked against its hash."""
    name, sha256 = source
    path = CACHE / COMMIT / directory / name
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://raw.githubusercontent.com/google/fonts/{COMMIT}/{directory}/{urllib.parse.quote(name)}"
        with urllib.request.urlopen(url) as response:
            part = path.with_suffix(".part")
            part.write_bytes(response.read())
            part.rename(path)
    actual = hashlib.sha256(path.read_bytes()).hexdigest()
    if actual != sha256:
        sys.exit(f"{name} has SHA-256 {actual}, expected {sha256}")
    return path


def instance(source, weight, axes):
    from fontTools.ttLib import TTFont
    from fontTools.varLib import instancer

    font = TTFont(source, recalcTimestamp=False)
    pins = {"wght": weight, **axes}
    for axis in font["fvar"].axes:
        pins.setdefault(axis.axisTag, axis.defaultValue)
    return instancer.instantiateVariableFont(font, pins, updateFontNames=True)


def strip(font):
    """Keeps every glyph, character and feature; drops the hinting."""
    from fontTools import subset

    options = subset.Options()
    options.layout_features = ["*"]
    options.layout_scripts = ["*"]
    options.name_IDs = ["*"]
    options.name_languages = ["*"]
    options.notdef_outline = True
    options.glyph_names = False
    options.hinting = False
    options.legacy_kern = True
    options.symbol_cmap = True
    options.prune_unicode_ranges = False
    subsetter = subset.Subsetter(options)
    subsetter.populate(unicodes=font.getBestCmap().keys())
    subsetter.subset(font)
    return font


def small_caps(font):
    """The characters the font's 'smcp' feature turns into small capitals."""
    mapped = set()
    if "GSUB" in font:
        gsub = font["GSUB"].table
        for record in gsub.FeatureList.FeatureRecord:
            if record.FeatureTag != "smcp":
                continue
            for index in record.Feature.LookupListIndex:
                for table in gsub.LookupList.Lookup[index].SubTable:
                    table = table.ExtSubTable if table.LookupType == 7 else table
                    mapped.update(getattr(table, "mapping", {}).keys())
    return {code for code, glyph in font.getBestCmap().items() if glyph in mapped}


def check(target, source):
    """What [target] lacks of what a face must have: problems, as sentences."""
    from fontTools.ttLib import TTFont

    font = TTFont(target)
    cmap = font.getBestCmap()
    problems = []
    for script, codes in (("Latin", LATIN), ("Cyrillic", CYRILLIC)):
        if not all(c in cmap for c in codes):
            problems.append(f"{target.name} lacks {script}")
    if all(c in TTFont(source).getBestCmap() for c in GREEK) and not all(c in cmap for c in GREEK):
        problems.append(f"{target.name} lost the Greek of its source")
    capitals = small_caps(font)
    for script, codes in (("Latin", LATIN_LOWER), ("Cyrillic", CYRILLIC_LOWER)):
        if not all(c in capitals for c in codes):
            problems.append(f"{target.name} has no {script} small capitals")
    return problems


def build(face, spec):
    from fontTools.ttLib import TTFont

    outputs = []
    if "static" in spec:
        sources = [fetch(spec["dir"], source) for source in spec["static"]]
        for style, source in zip(STYLES, sources):
            target = OUT / f"{face}_{style}.ttf"
            if spec.get("reserved"):
                target.write_bytes(source.read_bytes())
            else:
                strip(TTFont(source, recalcTimestamp=False)).save(target)
            outputs.append((target, source))
    else:
        upright = fetch(spec["dir"], spec["upright"])
        italic = fetch(spec["dir"], spec["italic"])
        for style in STYLES:
            source = italic if "italic" in style else upright
            target = OUT / f"{face}_{style}.ttf"
            strip(instance(source, WEIGHTS[style], spec["axes"])).save(target)
            outputs.append((target, source))
    return outputs


def main():
    ensure_fonttools()
    OUT.mkdir(parents=True, exist_ok=True)
    LICENSES.mkdir(parents=True, exist_ok=True)
    # The directories hold exactly the faces above and their licenses.
    for stale in [*OUT.glob("*.ttf"), *LICENSES.glob("ofl_*.txt")]:
        stale.unlink()
    problems = []
    total = 0
    for face, spec in FACES.items():
        outputs = build(face, spec)
        license = fetch(spec["dir"], spec["license"])
        (LICENSES / f"ofl_{face}.txt").write_bytes(license.read_bytes())
        for target, source in outputs:
            problems += check(target, source)
        size = sum(target.stat().st_size for target, _ in outputs)
        total += size
        print(f"{face:10} {size // 1024:5} KB")
    print(f"{'all':10} {total // 1024:5} KB")
    if problems:
        sys.exit("\n".join(problems))


if __name__ == "__main__":
    main()
