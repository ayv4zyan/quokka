#!/usr/bin/env python3
"""Builds the quokka art: art/*.svg -> the app's VectorDrawables, checked and rendered for review.

    mise exec -- python3 art/build.py

The SVGs are the sources; never edit the generated drawables by hand. Each SVG is drawn in the
light palette of values/quokka_colors.xml and may use no other color. The script maps every hex
back to its color resource, so the drawables follow the theme. The launcher icon uses the
quokka_icon_* colors, which stay the same in both themes, and its monochrome layer is plain
white, which the launcher tints.

It fails unless:
- every drawable is under 15 KB;
- the launcher icon layers stay inside the adaptive icon's 66dp safe zone, and the splash icon
  inside the splash screen's 192dp circle;
- each drawable, rendered by the Android build tools' VectorDrawable renderer, matches its SVG
  rendered by rsvg-convert, so what ships is what was reviewed. That needs java and the Android
  build tools in the Gradle cache, which any app build puts there.

Review renders go to art/renders/: each illustration on a light and a dark surface, the splash
screen, and the launcher icon under several masks, as a themed icon, and with its keylines.
"""

import glob
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ART = Path(__file__).resolve().parent
RES = ART.parent / "app/src/main/res"
RENDERS = ART / "renders"
SVG_NS = "{http://www.w3.org/2000/svg}"

# SVG name -> (drawable in res/, width in dp, palette, diameter in dp of the circle it must stay in)
TARGETS = {
    "ic_launcher_foreground": ("drawable/ic_launcher_foreground.xml", 108, "icon", 66),
    "ic_launcher_monochrome": ("drawable/ic_launcher_monochrome.xml", 108, "mono", 66),
    "quokka_splash": ("drawable/quokka_splash.xml", 288, "theme", 192),
    "quokka_empty_library": ("drawable/quokka_empty_library.xml", 200, "theme", None),
    "quokka_finished_book": ("drawable/quokka_finished_book.xml", 200, "theme", None),
    "quokka_puzzled": ("drawable/quokka_puzzled.xml", 200, "theme", None),
}
MAX_BYTES = 15 * 1024
MAX_DIFFERING_PIXELS = 8  # of a 512px render
PHONE_SCALE = 2.625  # 420 dpi, a typical phone
# Material 3 baseline surfaces, and a themed icon's container and glyph colors.
LIGHT_SURFACE, DARK_SURFACE = "#FEF7FF", "#141218"
LIGHT_WALLPAPER, DARK_WALLPAPER = "#E9E2DA", "#23201E"
THEMED_LIGHT, THEMED_DARK = ("#E8DEF8", "#4A4458"), ("#4A4458", "#E8DEF8")

PRESENTATION = {"fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin"}
GEOMETRY = {"g": set(), "path": {"d"}, "circle": {"cx", "cy", "r"}, "ellipse": {"cx", "cy", "rx", "ry"},
            "rect": {"x", "y", "width", "height", "rx", "ry"}}


class ArtError(Exception):
    pass


def read_colors(path):
    return {c.get("name"): c.text.strip().upper() for c in ET.parse(path).getroot().iter("color")}


LIGHT = read_colors(RES / "values/quokka_colors.xml")
NIGHT = read_colors(RES / "values-night/quokka_colors.xml")


def palette(scope):
    """Hex -> color resource name for the colors an SVG in this scope may use."""
    if scope == "mono":
        return {"#FFFFFF": None}
    names = [n for n in LIGHT if n.startswith("quokka_icon_") == (scope == "icon")]
    by_hex = {}
    for name in names:
        if LIGHT[name] in by_hex:
            raise ArtError(f"{name} and {by_hex[LIGHT[name]]} share {LIGHT[name]}; the art can't tell them apart")
        by_hex[LIGHT[name]] = name
    return by_hex


def check_palettes():
    for name in LIGHT:
        if name.startswith("quokka_icon_") and name in NIGHT:
            raise ArtError(f"{name} is the launcher icon's and must not change at night")
        if not name.startswith("quokka_icon_") and name not in NIGHT:
            raise ArtError(f"{name} needs a values-night twin")
    for name in NIGHT:
        if name not in LIGHT:
            raise ArtError(f"values-night has {name}, which values doesn't")


def fmt(x):
    s = f"{x:.2f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def path_data(tag, a):
    def f(key):
        return float(a.get(key, 0))

    if tag == "path":
        return " ".join(a["d"].split())
    if tag in ("circle", "ellipse"):
        rx, ry = (f("r"), f("r")) if tag == "circle" else (f("rx"), f("ry"))
        arc = f"a{fmt(rx)},{fmt(ry)} 0 1,0"
        return f"M{fmt(f('cx') - rx)},{fmt(f('cy'))}{arc} {fmt(2 * rx)},0{arc} {fmt(-2 * rx)},0z"
    x, y, w, h = f("x"), f("y"), f("width"), f("height")
    rx = min(float(a.get("rx", a.get("ry", 0))), w / 2)
    ry = min(float(a.get("ry", a.get("rx", 0))), h / 2)
    if rx == 0 or ry == 0:
        return f"M{fmt(x)},{fmt(y)}h{fmt(w)}v{fmt(h)}h{fmt(-w)}z"
    arc = f"a{fmt(rx)},{fmt(ry)} 0 0,1"
    return (f"M{fmt(x + rx)},{fmt(y)}h{fmt(w - 2 * rx)}{arc} {fmt(rx)},{fmt(ry)}v{fmt(h - 2 * ry)}"
            f"{arc} {fmt(-rx)},{fmt(ry)}h{fmt(2 * rx - w)}{arc} {fmt(-rx)},{fmt(-ry)}v{fmt(2 * ry - h)}"
            f"{arc} {fmt(rx)},{fmt(-ry)}z")


def transform_groups(transform):
    """An SVG transform list as nested VectorDrawable groups, outermost first."""
    if not transform:
        return []
    call = r"(\w+)\s*\(([^)]*)\)"
    if re.sub(call, "", transform).strip(" ,"):
        raise ArtError(f"can't read transform {transform!r}")
    calls = re.findall(call, transform)
    groups = []
    for fn, args in calls:
        v = [float(x) for x in re.split(r"[\s,]+", args.strip())]
        if fn == "translate":
            groups.append({"translateX": v[0], "translateY": v[1] if len(v) > 1 else 0})
        elif fn == "rotate" and len(v) in (1, 3):
            groups.append({"rotation": v[0], **({"pivotX": v[1], "pivotY": v[2]} if len(v) == 3 else {})})
        elif fn == "scale":
            groups.append({"scaleX": v[0], "scaleY": v[1] if len(v) > 1 else v[0]})
        else:
            raise ArtError(f"VectorDrawable groups can't express {fn}({args})")
    return groups


def color(value, scope, where):
    hex_ = value.upper()
    colors = palette(scope)
    if hex_ not in colors:
        allowed = ", ".join(f"{h} {n or ''}".strip() for h, n in colors.items())
        raise ArtError(f"{where}: {value} isn't in the {scope} palette ({allowed})")
    return "#FFFFFFFF" if scope == "mono" else f"@color/{colors[hex_]}"


def attrs(pairs, indent):
    return "".join(f"\n{indent}    android:{k}=\"{v}\"" for k, v in pairs.items())


def convert(svg, width_dp, scope):
    root = ET.parse(svg).getroot()
    _, _, vw, vh = (float(v) for v in root.get("viewBox").split())
    lines = []

    def walk(el, style, indent):
        tag = el.tag.removeprefix(SVG_NS)
        if tag in ("title", "desc"):
            return
        where = f"{svg.name} <{tag} id={el.get('id')}>"
        if tag not in GEOMETRY:
            raise ArtError(f"{where}: <{tag}> isn't supported")
        unknown = set(el.attrib) - GEOMETRY[tag] - PRESENTATION - {"id", "transform"}
        if unknown:
            raise ArtError(f"{where}: unsupported attributes {sorted(unknown)}")
        style = {**style, **{k: v for k, v in el.attrib.items() if k in PRESENTATION}}
        groups = transform_groups(el.get("transform"))
        for i, g in enumerate(groups):
            name = {"name": el.get("id")} if el.get("id") and i == 0 else {}
            lines.append(f"{indent}<group{attrs({**name, **{k: fmt(v) for k, v in g.items()}}, indent)}>")
            indent += "    "
        if tag == "g":
            for child in el:
                walk(child, style, indent)
        else:
            lines.append(f"{indent}<path{attrs(path_attrs(el, tag, style, scope, where), indent)} />")
        for _ in groups:
            indent = indent[:-4]
            lines.append(f"{indent}</group>")

    for child in root:
        walk(child, {}, "    ")
    header = {"width": f"{fmt(width_dp)}dp", "height": f"{fmt(width_dp * vh / vw)}dp",
              "viewportWidth": fmt(vw), "viewportHeight": fmt(vh)}
    return ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            f"<!-- Generated by art/build.py from art/{svg.name}. Edit the SVG and rerun the script. -->\n"
            f"<vector xmlns:android=\"http://schemas.android.com/apk/res/android\"{attrs(header, '')}>\n"
            + "\n".join(lines) + "\n</vector>\n")


def path_attrs(el, tag, style, scope, where):
    a = {"name": el.get("id")} if el.get("id") else {}
    a["pathData"] = path_data(tag, el.attrib)
    if "fill" not in style:
        raise ArtError(f"{where}: set fill explicitly (SVG defaults to black, VectorDrawable to none)")
    if style["fill"] != "none":
        a["fillColor"] = color(style["fill"], scope, where)
        if "fill-opacity" in style:
            a["fillAlpha"] = fmt(float(style["fill-opacity"]))
        if style.get("fill-rule") == "evenodd":
            a["fillType"] = "evenOdd"
    if style.get("stroke", "none") != "none":
        a["strokeColor"] = color(style["stroke"], scope, where)
        a["strokeWidth"] = fmt(float(style.get("stroke-width", 1)))
        if "stroke-linecap" in style:
            a["strokeLineCap"] = style["stroke-linecap"]
        if "stroke-linejoin" in style:
            a["strokeLineJoin"] = style["stroke-linejoin"]
    return a


def night(text):
    by_light = {LIGHT[n]: NIGHT[n] for n in NIGHT}
    return re.sub(r"#[0-9A-Fa-f]{6}\b", lambda m: by_light.get(m.group().upper(), m.group()), text)


def inner(svg_text):
    start = svg_text.index(">", svg_text.index("<svg")) + 1
    return svg_text[start:svg_text.rindex("</svg>")]


def view_box(svg_text):
    return [float(v) for v in re.search(r'viewBox="([^"]+)"', svg_text).group(1).split()]


def rsvg(svg_text, out, width=None, height=None):
    size = (["-w", str(width)] if width else []) + (["-h", str(height)] if height else [])
    subprocess.run(["rsvg-convert", *size, "-o", str(out)], input=svg_text, text=True, check=True)


def magick(*args):
    return subprocess.run(["magick", *args], check=True, capture_output=True, text=True).stdout.strip()


def check_safe_zone(name, svg_text, width_dp, diameter_dp, tmp):
    px_per_dp = 4
    size = width_dp * px_per_dp
    png = tmp / f"{name}-zone.png"
    rsvg(svg_text, png, size, size)
    c, r = size / 2, diameter_dp * px_per_dp / 2 + 1
    outside = magick(str(png), "-alpha", "extract",
                     "(", "-size", f"{size}x{size}", "xc:white", "-fill", "black",
                     "-draw", f"circle {c},{c} {c},{c - r}", ")",
                     "-compose", "multiply", "-composite", "-format", "%[fx:maxima]", "info:")
    if float(outside) > 0.05:
        raise ArtError(f"{name} reaches outside its {diameter_dp}dp circle")


def gradle_jar(group, artifact, pattern):
    cache = Path.home() / ".gradle/caches/modules-2/files-2.1"
    jars = sorted(glob.glob(str(cache / group / artifact / "*" / "*" / pattern)),
                  key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", Path(p).parent.parent.name)])
    jars = [j for j in jars if not j.endswith("-sources.jar")]
    if not jars:
        raise ArtError(f"{group}:{artifact} isn't in the Gradle cache; build the app once first")
    return jars[-1]


def check_drawables_match(built, tmp):
    """Renders each drawable with the Android build tools and compares it with its SVG."""
    classpath = ":".join([
        gradle_jar("com.android.tools", "sdk-common", "sdk-common-*.jar"),
        gradle_jar("com.android.tools", "common", "common-*.jar"),
        gradle_jar("com.google.guava", "guava", "guava-*-jre.jar"),
        gradle_jar("org.jetbrains.kotlin", "kotlin-stdlib", "kotlin-stdlib-[0-9]*[0-9].jar"),
    ])
    args = []
    for name, xml in built.items():
        resolved = tmp / f"{name}-resolved.xml"
        resolved.write_text(re.sub(r"@color/(\w+)", lambda m: "#FF" + LIGHT[m.group(1)][1:], xml))
        args += [str(resolved), str(tmp / f"{name}-vd.png"), "512"]
    subprocess.run(["java", "-Djava.awt.headless=true", "-cp", classpath, str(ART / "VdRender.java"), *args],
                   check=True)
    for name in built:
        vd = tmp / f"{name}-vd.png"
        w, h = (int(v) for v in magick("identify", "-format", "%w %h", str(vd)).split())
        svg = tmp / f"{name}-svg.png"
        rsvg((ART / f"{name}.svg").read_text(), svg, w, h)
        # The blur hides the two renderers' different anti-aliasing. A missing eye highlight, the
        # smallest feature in the art, still leaves about 20 pixels differing; a true match, under 1.
        differing = float(magick("(", str(vd), "-blur", "0x1.5", ")", "(", str(svg), "-blur", "0x1.5", ")",
                                 "-metric", "AE", "-fuzz", "10%", "-compare", "-format", "%[distortion]",
                                 "info:")) * w * h
        if differing > MAX_DIFFERING_PIXELS:
            raise ArtError(f"{name}: {differing:.0f} pixels of the drawable differ from its SVG")
        print(f"  {name}: matches its SVG ({differing:.1f} pixels differ)")


def render_illustration(name, width_dp):
    text = (ART / f"{name}.svg").read_text()
    _, _, vw, vh = view_box(text)
    w, h = round(width_dp * PHONE_SCALE), round(width_dp * PHONE_SCALE * vh / vw)
    for mode, surface, art in (("light", LIGHT_SURFACE, text), ("dark", DARK_SURFACE, night(text))):
        sheet = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {fmt(vw)} {fmt(vh)}">'
                 f'<rect width="{fmt(vw)}" height="{fmt(vh)}" fill="{surface}"/>{inner(art)}</svg>')
        rsvg(sheet, RENDERS / f"{name}-{mode}.png", w, h)


def render_splash():
    """The splash screen on a 412x915dp phone: a 288dp icon box, masked to its 192dp circle."""
    text = (ART / "quokka_splash.svg").read_text()
    _, _, vw, _ = view_box(text)
    for mode, surface, art in (("light", LIGHT_SURFACE, text), ("dark", DARK_SURFACE, night(text))):
        sheet = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 412 915">'
                 f'<defs><clipPath id="m"><circle cx="{vw / 2}" cy="{vw / 2}" r="{vw / 3}"/></clipPath></defs>'
                 f'<rect width="412" height="915" fill="{surface}"/>'
                 f'<svg x="62" y="313.5" width="288" height="288" viewBox="0 0 {vw} {vw}">'
                 f'<g clip-path="url(#m)">{inner(art)}</g></svg></svg>')
        rsvg(sheet, RENDERS / f"quokka_splash-{mode}.png", round(412 * PHONE_SCALE / 2))


MASKS = {
    "circle": '<circle cx="54" cy="54" r="36"/>',
    "squircle": '<path d="M54,18C83,18 90,25 90,54C90,83 83,90 54,90C25,90 18,83 18,54C18,25 25,18 54,18Z"/>',
    "rounded": '<rect x="18" y="18" width="72" height="72" rx="15"/>',
}


def render_launcher():
    fg = inner((ART / "ic_launcher_foreground.svg").read_text())
    mono = inner((ART / "ic_launcher_monochrome.svg").read_text())
    background = LIGHT["quokka_icon_background"]
    clips = "".join(f'<clipPath id="{k}">{v}</clipPath>' for k, v in MASKS.items())

    def icon(x, y, size, mask, layers):
        return (f'<svg x="{x}" y="{y}" width="{size}" height="{size}" viewBox="18 18 72 72">'
                f'<g clip-path="url(#{mask})">{layers}</g></svg>')

    full = f'<rect width="108" height="108" fill="{background}"/>{fg}'
    for mode, wallpaper, (container, glyph) in (("light", LIGHT_WALLPAPER, THEMED_LIGHT),
                                               ("dark", DARK_WALLPAPER, THEMED_DARK)):
        themed = f'<rect width="108" height="108" fill="{container}"/>{re.sub("#FFFFFF", glyph, mono, flags=re.I)}'
        small = 48 * PHONE_SCALE
        row = [icon(24, 24, 288, "circle", full)]
        for i, layers in enumerate([("circle", full), ("squircle", full), ("rounded", full), ("circle", themed)]):
            row.append(icon(336 + (i % 2) * (small + 24), 24 + (i // 2) * (small + 36), small, *layers))
        sheet = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {336 + 2 * small + 48} 336">'
                 f'<defs>{clips}</defs><rect width="100%" height="100%" fill="{wallpaper}"/>{"".join(row)}</svg>')
        rsvg(sheet, RENDERS / f"ic_launcher-{mode}.png")
    keylines = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">{full}'
                '<g fill="none" stroke-width="0.4"><rect x="18" y="18" width="72" height="72" stroke="#1E88E5"/>'
                '<circle cx="54" cy="54" r="36" stroke="#1E88E5"/>'
                '<circle cx="54" cy="54" r="33" stroke="#E53935" stroke-dasharray="1.5 1"/></g></svg>')
    rsvg(keylines, RENDERS / "ic_launcher-keylines.png", 432, 432)


def main():
    check_palettes()
    RENDERS.mkdir(exist_ok=True)
    built = {}
    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp = Path(tmp_dir)
        for name, (drawable, width_dp, scope, safe_dp) in TARGETS.items():
            svg = ART / f"{name}.svg"
            xml = convert(svg, width_dp, scope)
            size = len(xml.encode())
            if size > MAX_BYTES:
                raise ArtError(f"{name} is {size} bytes; keep drawables under {MAX_BYTES}")
            if safe_dp:
                check_safe_zone(name, svg.read_text(), width_dp, safe_dp, tmp)
            (RES / drawable).parent.mkdir(exist_ok=True)
            (RES / drawable).write_text(xml)
            built[name] = xml
            print(f"{drawable}: {size} bytes")
        check_drawables_match(built, tmp)
    for name, (_, width_dp, scope, _) in TARGETS.items():
        if scope == "theme" and name != "quokka_splash":
            render_illustration(name, width_dp)
    render_splash()
    render_launcher()
    print(f"renders in {RENDERS.relative_to(ART.parent)}/")


if __name__ == "__main__":
    try:
        main()
    except ArtError as e:
        sys.exit(f"art/build.py: {e}")
