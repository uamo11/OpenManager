#!/usr/bin/env python3
"""Generates OpenManager's app icons in the 3D and Modern styles (Settings > Appearance > App icons):
the side bar entries and the bottom bar buttons, drawn as real objects (a phone, an SD card, a
trash can, a terminal window...) instead of the plain glyph on a tile (3.0.4).

Each icon is one geometry made of layers with a role; the style paints the roles:

  body    the object      3D: gradient light->deep + shadow + top shine   Modern: tonal fill + outline
  inner   a surface on it 3D: light gradient (paper, label)                Modern: outline only
  glass   a screen        3D: dark glass gradient                          Modern: outline only
  mark    small details   3D: white with a soft shadow                     Modern: solid color
  line    thin strokes    3D: the given 3D color                           Modern: the color
  dot     eyes on a mark  3D: the deep color                               Modern: white

Usage:
  python3 tools/icons/gen_ui_icons.py                 # writes the drawables (drawable + drawable-v24)
  python3 tools/icons/gen_ui_icons.py --preview DIR   # also writes a preview PNG sheet (needs resvg_py)
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_icon_styles import (RES, android_xml, circle, ellipse, f, fill, lin, mix, place, poly,  # noqa: E402
                             rect, rrect, stroke, svg_body)


def L(role, d, color=None, width=None, **extra):
    out = {"role": role, "d": d, "color": color, "width": width}
    out.update(extra)
    return out


def gear_path(cx, cy, r_out, r_in, teeth, hole):
    pts = []
    for k in range(teeth * 4):
        a = (k / (teeth * 4.0)) * 2 * math.pi - math.pi / 2
        r = r_out if k % 4 in (1, 2) else r_in
        pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    d = poly(pts)
    return d + " " + circle(cx, cy, hole).replace("A%s,%s 0 1 0" % (f(hole), f(hole)), "A%s,%s 0 1 1" % (f(hole), f(hole)))


FOLDER = ("M3.6,4.2 H8.8 C9.2,4.2 9.6,4.35 9.9,4.65 L11.5,6.2 H20.4 A1.6,1.6 0 0 1 22.0,7.8 V18.4 "
          "A1.6,1.6 0 0 1 20.4,20.0 H3.6 A1.6,1.6 0 0 1 2.0,18.4 V5.8 A1.6,1.6 0 0 1 3.6,4.2 Z")

ROBOT_HEAD = "M5.2,13.4 A6.8,6.4 0 0 1 18.8,13.4 Z"

# name: (color, layers)
ICONS = {
    # Side bar
    "root": ("#E5533D", [
        L("body", rrect(6.2, 2.0, 17.8, 22.0, 2.6)),
        L("glass", rrect(7.7, 4.4, 16.3, 17.8, 0.9)),
        L("mark", rrect(10.4, 19.4, 13.6, 20.4, 0.5)),
    ]),
    "internal": ("#2F80ED", [
        L("body", "M8.6,2.2 H17.2 A1.8,1.8 0 0 1 19.0,4.0 V20.0 A1.8,1.8 0 0 1 17.2,21.8 H6.8 "
                  "A1.8,1.8 0 0 1 5.0,20.0 V5.8 Z"),
        L("inner", rrect(7.0, 12.4, 17.0, 19.6, 1.0)),
        L("mark", rrect(8.6, 4.4, 10.0, 8.8, 0.4)),
        L("mark", rrect(11.3, 4.4, 12.7, 8.8, 0.4)),
        L("mark", rrect(14.0, 4.4, 15.4, 8.8, 0.4)),
        L("line", poly([(9.0, 15.0), (15.0, 15.0)], False), color="#9DB8DC", width=1.0),
        L("line", poly([(9.0, 17.2), (13.4, 17.2)], False), color="#9DB8DC", width=1.0),
    ]),
    "downloads": ("#27AE60", [
        L("body", "M2.8,13.2 H7.6 L9.3,15.6 H14.7 L16.4,13.2 H21.2 V18.9 A2.1,2.1 0 0 1 19.1,21.0 "
                  "H4.9 A2.1,2.1 0 0 1 2.8,18.9 Z"),
        L("body", "M10.3,2.4 H13.7 V8.6 H17.0 L12.0,14.2 L7.0,8.6 H10.3 Z", color="#1F8FE5"),
    ]),
    "androiddata": ("#4A90E2", [
        L("body", FOLDER),
        L("mark", "M7.8,17.2 A4.2,4.0 0 0 1 16.2,17.2 Z"),
        L("mark", poly([(9.5, 13.9), (8.7, 12.7)], False), width=0.9),
        L("mark", poly([(14.5, 13.9), (15.3, 12.7)], False), width=0.9),
        L("dot", circle(10.3, 15.6, 0.55)),
        L("dot", circle(13.7, 15.6, 0.55)),
    ]),
    "addstorage": ("#42A5F5", [
        L("body", circle(12, 12, 9.4)),
        L("mark", rrect(10.6, 6.6, 13.4, 17.4, 1.2)),
        L("mark", rrect(6.6, 10.6, 17.4, 13.4, 1.2)),
    ]),
    "apktool": ("#43A047", [
        L("line", poly([(8.4, 6.0), (6.9, 3.6)], False), width=1.2),
        L("line", poly([(15.6, 6.0), (17.1, 3.6)], False), width=1.2),
        L("body", ROBOT_HEAD),
        L("body", rrect(5.2, 14.4, 18.8, 21.4, 2.0)),
        L("mark", circle(9.4, 10.4, 0.95)),
        L("mark", circle(14.6, 10.4, 0.95)),
        L("mark", "M9.6,16.8 L8.2,17.9 L9.6,19.0", width=0.9),
        L("mark", "M14.4,16.8 L15.8,17.9 L14.4,19.0", width=0.9),
    ]),
    "installedapps": ("#8E44AD", [
        L("body", rrect(3.0, 3.0, 10.9, 10.9, 2.4), color="#F05A4F"),
        L("body", rrect(13.1, 3.0, 21.0, 10.9, 2.4), color="#F7B32B"),
        L("body", rrect(3.0, 13.1, 10.9, 21.0, 2.4), color="#2FB36B"),
        L("body", rrect(13.1, 13.1, 21.0, 21.0, 2.4), color="#3B82F6"),
    ]),
    "runningapps": ("#00A99D", [
        L("line", "M8.5,2.6 V5.4 M12,2.6 V5.4 M15.5,2.6 V5.4 M8.5,18.6 V21.4 M12,18.6 V21.4 M15.5,18.6 V21.4 "
                  "M2.6,8.5 H5.4 M2.6,12 H5.4 M2.6,15.5 H5.4 M18.6,8.5 H21.4 M18.6,12 H21.4 M18.6,15.5 H21.4",
          width=1.3),
        L("body", rrect(4.8, 4.8, 19.2, 19.2, 2.8)),
        L("mark", "M10.2,8.6 C10.2,8.0 10.8,7.7 11.3,8.0 L15.6,11.0 C16.0,11.4 16.0,12.0 15.6,12.3 L11.3,15.6 "
                  "C10.8,15.9 10.2,15.6 10.2,15.0 Z"),
    ]),
    "texteditor": ("#F2994A", [
        L("inner", rrect(4.0, 2.6, 17.2, 21.4, 1.8)),
        L("body", "M4.0,4.4 A1.8,1.8 0 0 1 5.8,2.6 H15.4 A1.8,1.8 0 0 1 17.2,4.4 V6.4 H4.0 Z"),
        L("line", poly([(6.6, 10.0), (14.6, 10.0)], False), width=1.1),
        L("line", poly([(6.6, 13.0), (14.6, 13.0)], False), width=1.1),
        L("line", poly([(6.6, 16.0), (11.2, 16.0)], False), width=1.1),
        L("body", "M19.3,9.0 L21.3,11.0 L14.2,18.1 L11.4,18.9 L12.2,16.1 Z", color="#3B82F6"),
    ]),
    "terminal": ("#455A64", [
        L("body", rrect(2.2, 3.6, 21.8, 20.4, 2.6)),
        L("glass", rrect(3.8, 7.2, 20.2, 18.8, 1.2)),
        L("mark", circle(5.0, 5.4, 0.6)),
        L("mark", circle(6.9, 5.4, 0.6)),
        L("mark", circle(8.8, 5.4, 0.6)),
        L("line", poly([(6.6, 10.2), (9.6, 13.0), (6.6, 15.8)], False), color="#7CF29A", width=1.6),
        L("line", poly([(11.2, 15.8), (15.8, 15.8)], False), color="#7CF29A", width=1.6),
    ]),
    "connections": ("#0FA3B1", [
        L("body", circle(12, 12, 9.4)),
        L("mark", ellipse(12, 12, 3.9, 9.0), width=1.1),
        L("mark", poly([(3.2, 12.0), (20.8, 12.0)], False), width=1.1),
        L("mark", "M4.6,7.6 C9.0,9.2 15.0,9.2 19.4,7.6 M4.6,16.4 C9.0,14.8 15.0,14.8 19.4,16.4", width=1.0),
    ]),
    "recyclebin": ("#D64541", [
        L("body", "M6.0,7.6 H18.0 L17.0,19.9 A1.9,1.9 0 0 1 15.1,21.6 H8.9 A1.9,1.9 0 0 1 7.0,19.9 Z"),
        L("body", rrect(3.8, 4.4, 20.2, 7.4, 1.3)),
        L("line", rrect(9.4, 2.2, 14.6, 4.6, 0.9), width=1.2),
        L("mark", poly([(9.6, 10.4), (10.0, 18.6)], False), width=1.2),
        L("mark", poly([(12.0, 10.4), (12.0, 18.6)], False), width=1.2),
        L("mark", poly([(14.4, 10.4), (14.0, 18.6)], False), width=1.2),
    ]),
    # Bottom bar
    "bar_back": ("#3B82F6", [
        L("body", "M14.9,3.6 A1.9,1.9 0 0 1 17.6,6.3 L11.9,12.0 L17.6,17.7 A1.9,1.9 0 0 1 14.9,20.4 "
                  "L7.9,13.4 A2.0,2.0 0 0 1 7.9,10.6 Z"),
    ]),
    "bar_forward": ("#3B82F6", [
        L("body", "M9.1,3.6 A1.9,1.9 0 0 0 6.4,6.3 L12.1,12.0 L6.4,17.7 A1.9,1.9 0 0 0 9.1,20.4 "
                  "L16.1,13.4 A2.0,2.0 0 0 0 16.1,10.6 Z"),
    ]),
    "bar_add": ("#22A55A", [
        L("body", circle(12, 12, 9.4)),
        L("mark", rrect(10.6, 6.6, 13.4, 17.4, 1.2)),
        L("mark", rrect(6.6, 10.6, 17.4, 13.4, 1.2)),
    ]),
    "bar_swap": ("#8B5CF6", [
        L("body", "M3.0,8.0 A1.6,1.6 0 0 1 4.6,6.4 H15.2 V3.6 L20.8,7.9 L15.2,12.2 V9.6 H4.6 A1.6,1.6 0 0 1 3.0,8.0 Z"),
        L("body", "M21.0,16.0 A1.6,1.6 0 0 0 19.4,14.4 H8.8 V11.8 L3.2,16.1 L8.8,20.4 V17.6 H19.4 A1.6,1.6 0 0 0 21.0,16.0 Z",
          color="#EC4899"),
    ]),
    "bar_home": ("#F59E0B", [
        L("body", "M12.0,2.6 L21.6,10.8 A1.2,1.2 0 0 1 20.8,12.9 H19.4 V19.6 A1.8,1.8 0 0 1 17.6,21.4 H6.4 "
                  "A1.8,1.8 0 0 1 4.6,19.6 V12.9 H3.2 A1.2,1.2 0 0 1 2.4,10.8 Z"),
        L("inner", "M10.0,21.4 V16.2 A1.2,1.2 0 0 1 11.2,15.0 H12.8 A1.2,1.2 0 0 1 14.0,16.2 V21.4 Z",
          color="#8A4B00"),
    ]),
}


def bbox(d):
    """Rough vertical extent of a path (numbers after letters, y = every second number)."""
    import re
    nums = [float(n) for n in re.findall(r"-?\d+(?:\.\d+)?", d)]
    ys = nums[1::2] if nums else [0, 24]
    return min(ys), max(ys)


def style_3d(base, layers):
    out = []
    # One soft shadow under the whole object.
    shadow = []
    for l in layers:
        if l["role"] == "body" or l["role"] == "inner":
            shadow.append(fill(l["d"], "#000000", 0.22))
    out.append(place(shadow, 1, 12, 12.9))
    for l in layers:
        role, d, c = l["role"], l["d"], l["color"] or base
        if role == "body":
            y1, y2 = bbox(d)
            out.append(fill(d, lin(12, y1, 12, y2, (0, mix(c, "#FFFFFF", 0.38)), (0.5, c), (1, mix(c, "#000000", 0.28)))))
            out.append(stroke(d, lin(12, y1, 12, y2, (0, "#B3FFFFFF"), (0.4, "#1FFFFFFF"), (1, "#33000000")), 0.55))
        elif role == "inner":
            y1, y2 = bbox(d)
            if l["color"]:
                out.append(fill(d, lin(12, y1, 12, y2, (0, mix(c, "#FFFFFF", 0.2)), (1, mix(c, "#000000", 0.15)))))
            else:
                out.append(fill(d, lin(12, y1, 12, y2, (0, "#FFFFFF"), (1, "#DCE3EC"))))
                out.append(stroke(d, "#000000", 0.4, 0.12))
        elif role == "glass":
            y1, y2 = bbox(d)
            out.append(fill(d, lin(12, y1, 12, y2, (0, "#2C3E55"), (1, "#121A26"))))
            out.append(fill(d, lin(12, y1, 12, (y1 + y2) / 2, (0, "#40FFFFFF"), (1, "#00FFFFFF"))))
        elif role == "mark":
            if l["width"]:
                out.append(place([stroke(d, "#000000", l["width"], 0.25)], 1, 12, 12.35))
                out.append(stroke(d, "#FFFFFF", l["width"]))
            else:
                out.append(place([fill(d, "#000000", 0.25)], 1, 12, 12.35))
                out.append(fill(d, "#FFFFFF"))
        elif role == "dot":
            out.append(fill(d, mix(c, "#000000", 0.3)))
        elif role == "line":
            col = l["color"] or mix(c, "#000000", 0.1)
            out.append(stroke(d, col, l["width"] or 1.2))
    return out


def style_modern(base, layers):
    # A dark color (the terminal's slate) would vanish on a dark theme: lift it a little.
    r, g, b = (int(base[i:i + 2], 16) for i in (1, 3, 5))
    if (0.299 * r + 0.587 * g + 0.114 * b) / 255 < 0.4:
        base = mix(base, "#FFFFFF", 0.3)
    out = []
    for l in layers:
        role, d = l["role"], l["d"]
        # A second object keeps its own color (the pencil, the four app tiles); details use the base.
        c = l["color"] if (l["color"] and role == "body") else base
        if role == "body":
            out.append(fill(d, c, 0.26))
            out.append(stroke(d, c, 1.5))
        elif role in ("inner", "glass"):
            out.append(fill(d, c, 0.12))
            out.append(stroke(d, c, 1.2))
        elif role == "mark":
            if l["width"]:
                out.append(stroke(d, c, l["width"]))
            else:
                out.append(fill(d, c))
        elif role == "dot":
            out.append(fill(d, "#FFFFFF"))
        elif role == "line":
            out.append(stroke(d, c, l["width"] or 1.2))
    return out


def build():
    icons = {}
    for name, (color, layers) in ICONS.items():
        icons["ui3d_%s" % name] = style_3d(color, layers)
        icons["uimodern_%s" % name] = style_modern(color, layers)
    return icons


def main():
    icons = build()
    for name, shapes in icons.items():
        os.makedirs(os.path.join(RES, "drawable-v24"), exist_ok=True)
        for folder, flat in (("drawable-v24", False), ("drawable", True)):
            text = android_xml(shapes, flat=flat)
            if "_bar_" in name:
                # The bottom bar shows its icons at their own size: a bit bigger than the 24 dp glyphs.
                text = text.replace('android:width="24dp"', 'android:width="28dp"').replace(
                    'android:height="24dp"', 'android:height="28dp"')
            with open(os.path.join(RES, folder, name + ".xml"), "w") as out:
                out.write(text)
    print("wrote %d icons" % len(icons))
    if "--preview" in sys.argv:
        import resvg_py
        outdir = sys.argv[sys.argv.index("--preview") + 1]
        os.makedirs(outdir, exist_ok=True)
        names = list(ICONS)
        for theme, bg in (("dark", "#2B2D30"), ("light", "#F4F5F7")):
            for size in (36, 72):
                pad = size // 3
                cols = len(names)
                parts, defs, counter = [], [], [0]
                for row, prefix in enumerate(("ui3d_", "uimodern_")):
                    for i, n in enumerate(names):
                        parts.append('<svg x="%d" y="%d" width="%d" height="%d" viewBox="0 0 24 24">%s</svg>' % (
                            pad + i * (size + pad), pad + row * (size + pad), size, size,
                            svg_body(icons[prefix + n], theme, defs, counter)))
                w = pad + cols * (size + pad)
                h = pad + 2 * (size + pad)
                svg = ('<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d"><defs>%s</defs>'
                       '<rect width="100%%" height="100%%" fill="%s"/>%s</svg>' % (w, h, "".join(defs), bg, "".join(parts)))
                png = resvg_py.svg_to_bytes(svg_string=svg)
                open(os.path.join(outdir, "ui_%s_%d.png" % (theme, size)), "wb").write(bytes(png))
        print("previews in", outdir)


if __name__ == "__main__":
    main()
