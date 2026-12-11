#!/usr/bin/env python3
"""OpenManager's icon styles built on Lucide (https://lucide.dev, ISC license, see lucide/LICENSE).

  App icons, style "Linear" (uilucide_*): the side bar and bottom bar icons as Lucide draws them,
      2 dp strokes with round ends on the 24 grid, in white: the app tints them with the theme's
      accent color (side bar) or icon color (bottom bar).
  Folder and file icons, style "Material" (filem3_*) and "Material You" (fileyou_*): flat Material 3
      folders (matte amber, or the Monet accent of Android 12+ in Material You) without shine, and
      every file on the same sheet with its Lucide pictogram in the type's color and a discreet
      badge with the extension for apk, zip, sh, so, dex and the like.

The Lucide icons used are kept in lucide/icons.json (taken from the lucide-static package), so this
runs offline. To refresh them from a newer lucide-static (npm pack lucide-static; tar -xzf ...):

  python3 tools/icons/gen_lucide_styles.py --import path/to/package
  python3 tools/icons/gen_lucide_styles.py            # writes the drawables
  python3 tools/icons/gen_lucide_styles.py --preview DIR
"""
import json
import os
import shutil
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gen_icon_styles as g  # noqa: E402  (geometry helpers, label font, XML and SVG writers)

HERE = os.path.dirname(os.path.abspath(__file__))
VENDOR = os.path.join(HERE, "lucide")
RES = g.RES

# The side bar and bottom bar: key -> Lucide icon (first one that exists).
UI = {
    "root": ["smartphone"], "internal": ["hard-drive"], "downloads": ["download"],
    "androiddata": ["folder-cog"], "addstorage": ["folder-plus"], "apktool": ["package"],
    "installedapps": ["layout-grid"], "runningapps": ["activity"], "texteditor": ["file-pen-line"],
    "terminal": ["square-terminal"], "connections": ["network"], "recyclebin": ["trash-2", "trash"],
    "bar_back": ["chevron-left"], "bar_forward": ["chevron-right"], "bar_add": ["plus"],
    "bar_swap": ["arrow-left-right"], "bar_home": ["house"],
}

# File types: classic name -> (color, Lucide pictogram candidates, badge text or None)
TYPES = {
    "apk": ("#1E9E57", ["smartphone"], "APK"),
    "archive": ("#D9631E", ["archive"], "ZIP"),
    "arsc": ("#C67D0A", ["table"], "ARSC"),
    "audio": ("#A63CC4", ["music", "audio-lines", "headphones"], None),
    "calendar": ("#D93A30", ["calendar"], None),
    "certificate": ("#B08100", ["badge-check"], None),
    "code": ("#4152DE", ["braces"], None),
    "contact": ("#0E95B5", ["contact"], None),
    "database": ("#0B7FA6", ["database"], None),
    "dex": ("#6D33E0", ["binary"], "DEX"),
    "document": ("#2A64D8", ["text-align-start", "align-left", "text"], None),
    "ebook": ("#9A5A2C", ["book-open"], None),
    "email": ("#1A86D8", ["mail"], None),
    "excel": ("#11804A", ["sheet"], "XLS"),
    "font": ("#C98A00", ["type"], None),
    "generic": ("#6B7A8F", [], None),
    "image": ("#0C9C7A", ["image"], None),
    "pdf": ("#CC2329", ["text-align-start", "align-left", "text"], "PDF"),
    "powerpoint": ("#DC4A1A", ["presentation"], "PPT"),
    "presentation": ("#E0860B", ["presentation"], None),
    "sh": ("#2E3A4E", ["terminal"], "SH"),
    "so": ("#46566E", ["cpu"], "SO"),
    "spreadsheet": ("#147A3A", ["sheet"], None),
    "text": ("#5E6E82", ["text-align-start", "align-left", "text"], "TXT"),
    "video": ("#D81F57", ["film", "clapperboard"], None),
    "word": ("#215ED6", ["text-align-start", "align-left", "text"], "DOC"),
    "xml_mt": ("#E07C00", ["code-xml"], "XML"),
    "elf": ("#8A36AA", ["cpu"], "ELF"),
}
FOLDER_GLYPH = ["arrow-up"]

# Extra buttons of the text editor's floating menu (a Valknut_77 request, like MT Manager).
EDITOR = {
    "delete": ["trash-2", "trash"], "share": ["share-2"], "translate": ["languages"],
    "comment": ["hash"], "link": ["link"], "customize": ["settings-2", "sliders-horizontal"],
}

# Letters the label font lacks.
g.FONT.setdefault("I", [[(2, 0), (2, 6)], [(0.9, 0), (3.1, 0)], [(0.9, 6), (3.1, 6)]])

# Folder colors per style: (back, front, glyph). Material You uses color resources that follow the
# Monet palette on Android 12+ (values-v31) and fall back to the amber ones before.
FOLDERS = {
    "filem3_": ("#D39218", "#F2B33D", "#7A4E00"),
    "fileyou_": ("@color/om_icon_you_folder_back", "@color/om_icon_you_folder", "@color/om_icon_you_folder_glyph"),
}
SHEET_COLOR = "@color/om_icon_m3_sheet"
SHEET_EDGE = "@color/om_icon_m3_edge"


def needed_names():
    names = set(FOLDER_GLYPH)
    for cands in EDITOR.values():
        names.update(cands)
    for cands in UI.values():
        names.update(cands)
    for _, cands, _ in TYPES.values():
        names.update(cands)
    return names


def do_import(package):
    with open(os.path.join(package, "icon-nodes.json")) as fh:
        nodes = json.load(fh)
    with open(os.path.join(package, "package.json")) as fh:
        version = json.load(fh)["version"]
    subset = {n: nodes[n] for n in sorted(needed_names()) if n in nodes}
    os.makedirs(VENDOR, exist_ok=True)
    with open(os.path.join(VENDOR, "icons.json"), "w") as fh:
        json.dump({"version": version, "icons": subset}, fh, indent=1, sort_keys=True)
        fh.write("\n")
    shutil.copy(os.path.join(package, "LICENSE"), os.path.join(VENDOR, "LICENSE"))
    print("imported %d Lucide icons from lucide-static %s" % (len(subset), version))


def load():
    with open(os.path.join(VENDOR, "icons.json")) as fh:
        return json.load(fh)["icons"]


def pick(icons, cands):
    for c in cands:
        if c in icons:
            return c
    raise SystemExit("none of %s in lucide/icons.json (run --import)" % cands)


def num(v):
    return float(v)


def node_path(tag, a):
    """An SVG element of a Lucide icon as path data."""
    if tag == "path":
        return a["d"]
    if tag == "circle":
        return g.circle(num(a["cx"]), num(a["cy"]), num(a["r"]))
    if tag == "ellipse":
        return g.ellipse(num(a["cx"]), num(a["cy"]), num(a["rx"]), num(a["ry"]))
    if tag == "rect":
        x, y, w, h = num(a.get("x", 0)), num(a.get("y", 0)), num(a["width"]), num(a["height"])
        r = num(a.get("rx", a.get("ry", 0)))
        return g.rrect(x, y, x + w, y + h, r) if r > 0 else g.rect(x, y, x + w, y + h)
    if tag == "line":
        return "M%s,%s L%s,%s" % (a["x1"], a["y1"], a["x2"], a["y2"])
    if tag in ("polyline", "polygon"):
        vals = a["points"].replace(",", " ").split()
        pts = [(num(vals[i]), num(vals[i + 1])) for i in range(0, len(vals), 2)]
        return g.poly(pts, close=tag == "polygon")
    raise SystemExit("unknown Lucide element " + tag)


def lucide(icons, name, color, width=2.0):
    return [g.stroke(node_path(tag, a), color, width) for tag, a in icons[name]]


# The sheet: a flat page with rounded corners and a folded corner (Material "draft" outline).
SHEET = ("M6.2,2 H14 L19.5,7.5 V20 A2,2 0 0 1 17.5,22 H6.5 A2,2 0 0 1 4.5,20 V4 A2,2 0 0 1 6.5,2 Z")
FOLD = "M14,2 V6 A1.5,1.5 0 0 0 15.5,7.5 H19.5 Z"


def m3_file(icons, color, cands, badge):
    out = [g.fill(SHEET, SHEET_COLOR), g.stroke(SHEET, SHEET_EDGE, 0.5), g.fill(FOLD, color, 0.55)]
    if cands:
        glyph = lucide(icons, pick(icons, cands), color, 2.3)
        # In the sheet's upper part when a badge sits below, else in the middle.
        out.append(g.place(glyph, 0.40 if badge else 0.42, 12, 10.6 if badge else 13.6))
    if badge:
        x1, x2 = (5.8, 18.2) if len(badge) > 3 else (6.6, 17.4)
        out.append(g.fill(g.rrect(x1, 15.4, x2, 20.2, 1.6), color))
        out += g.label(badge, 12, 17.8, 2.6 if len(badge) <= 3 else 2.3, "#FFFFFF", width=0.62)
    return out


def m3_folder(icons, back, front, glyph_color, arrow=False):
    out = [
        # Back with the tab, then the front, flat (no gradient, no shine).
        g.fill("M4,4 H9.2 A1.2,1.2 0 0 1 10.05,4.35 L11.7,6 H20 A2,2 0 0 1 22,8 V18 A2,2 0 0 1 20,20 H4 "
               "A2,2 0 0 1 2,18 V6 A2,2 0 0 1 4,4 Z", back),
        g.fill("M2,9.6 A1.6,1.6 0 0 1 3.6,8 H20.4 A1.6,1.6 0 0 1 22,9.6 V18 A2,2 0 0 1 20,20 H4 A2,2 0 0 1 2,18 Z",
               front),
    ]
    if arrow:
        out.append(g.place(lucide(icons, pick(icons, FOLDER_GLYPH), glyph_color, 2.6), 0.38, 12, 14))
    return out


def build():
    icons = load()
    ui = {"uilucide_" + key: lucide(icons, pick(icons, cands), "#FFFFFFFF") for key, cands in UI.items()}
    ui.update({"omedit_" + key: lucide(icons, pick(icons, cands), "#FFFFFFFF") for key, cands in EDITOR.items()})
    files = {}
    for prefix, (back, front, glyph_color) in FOLDERS.items():
        for name, (color, cands, badge) in TYPES.items():
            files["%s%s_icon" % (prefix, name)] = m3_file(icons, color, cands, badge)
        files[prefix + "directory_icon"] = m3_folder(icons, back, front, glyph_color)
        files[prefix + "parent_directory_icon"] = m3_folder(icons, back, front, glyph_color, arrow=True)
    return ui, files


HEADER = '<!-- Generated by tools/icons/gen_icon_styles.py: edit the generator, not this file. -->'


def write(name, shapes):
    xml = g.android_xml(shapes, flat=True).replace(
        HEADER, '<!-- Generated by tools/icons/gen_lucide_styles.py from Lucide icons (ISC, '
                'tools/icons/lucide/LICENSE): edit the generator, not this file. -->')
    with open(os.path.join(RES, "drawable", name + ".xml"), "w") as out:
        out.write(xml)


PREVIEW_COLORS = {
    "light": {SHEET_COLOR: "#F4F6FA", SHEET_EDGE: "#C3CCD8", "@color/om_icon_you_folder_back": "#5B6BB0",
              "@color/om_icon_you_folder": "#8C9BE0", "@color/om_icon_you_folder_glyph": "#1D2A66"},
    "dark": {SHEET_COLOR: "#DCE3EC", SHEET_EDGE: "#00000000", "@color/om_icon_you_folder_back": "#5B6BB0",
             "@color/om_icon_you_folder": "#8C9BE0", "@color/om_icon_you_folder_glyph": "#1D2A66"},
}


def main():
    if "--import" in sys.argv:
        do_import(sys.argv[sys.argv.index("--import") + 1])
    ui, files = build()
    for name, shapes in list(ui.items()) + list(files.items()):
        write(name, shapes)
    print("wrote %d app icons and %d file icons" % (len(ui), len(files)))
    if "--preview" in sys.argv:
        outdir = sys.argv[sys.argv.index("--preview") + 1]
        os.makedirs(outdir, exist_ok=True)
        for theme, bg in (("dark", "#1E1E1E"), ("light", "#FAFAFA")):
            g.THEME_COLORS[theme].update(PREVIEW_COLORS[theme])
            rows = [sorted(ui), sorted(n for n in files if n.startswith("filem3_")),
                    sorted(n for n in files if n.startswith("fileyou_"))]
            size, pad, cols = 64, 20, 10
            parts, defs, counter, y = [], [], [0], pad
            for row in rows:
                for i, n in enumerate(row):
                    shapes = ui.get(n) or files[n]
                    if n.startswith("uilucide_"):
                        shapes = [dict(s, stroke="#3F7FD9") for s in shapes]
                    parts.append('<svg x="%d" y="%d" width="%d" height="%d" viewBox="0 0 24 24">%s</svg>' % (
                        pad + (i % cols) * (size + pad), y + (i // cols) * (size + pad), size, size,
                        g.svg_body(shapes, theme, defs, counter)))
                y += ((len(row) + cols - 1) // cols) * (size + pad) + pad
            width = cols * (size + pad) + pad
            with open(os.path.join(outdir, "lucide_%s.svg" % theme), "w") as out:
                out.write('<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d"><defs>%s</defs>'
                          '<rect width="100%%" height="100%%" fill="%s"/>%s</svg>'
                          % (width, y, "".join(defs), bg, "".join(parts)))
        print("previews in", outdir)


if __name__ == "__main__":
    main()
