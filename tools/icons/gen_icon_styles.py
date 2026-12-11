#!/usr/bin/env python3
"""Generates OpenManager's extra file icon styles (Settings > Appearance > Icon style).

  3D     file3d_*:    a glossy tile (gradient, top gloss, rim light, soft shadow) with a white
                      pictogram; folders are a 3D folder with a sheet inside. Gradients need API 24,
                      so drawable-v24 gets them and drawable/ gets the same icon flat (Android 6).
  Desktop filedesk_*:  (3.0.4) manila folders and white sheets with a folded corner and the type
                      as a colored badge or pictogram; gradients from API 24 as for 3D.
  Paper  filepaper_*: a paper sheet with a folded corner, the type's color on the fold and on a
                      band with the extension, or a pictogram; folders are flat two-tone.

Everything is drawn here from geometry (no icon set is copied). Usage:

  python3 tools/icons/gen_icon_styles.py            # writes the drawables
  python3 tools/icons/gen_icon_styles.py --preview DIR   # also writes preview SVGs (dark, light)
"""
import math
import os
import sys

RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "res")

# Paper style colors that follow the theme (values / values-night colors_icon_styles.xml).
THEME_COLORS = {
    "light": {"@color/om_icon_paper_sheet": "#FFFFFF", "@color/om_icon_paper_edge": "#C3CCD8",
              "@color/om_icon_paper_lines": "#C9D1DC"},
    "dark": {"@color/om_icon_paper_sheet": "#E6EBF1", "@color/om_icon_paper_edge": "#00000000",
             "@color/om_icon_paper_lines": "#B4BECB"},
}

# ---------------------------------------------------------------------------------------------
# Geometry helpers (24x24 viewport, SVG path syntax that Android's PathParser also reads)


def f(v):
    s = ("%.2f" % v).rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def rrect(x1, y1, x2, y2, r):
    r = min(r, (x2 - x1) / 2, (y2 - y1) / 2)
    return ("M%s,%s H%s A%s,%s 0 0 1 %s,%s V%s A%s,%s 0 0 1 %s,%s H%s A%s,%s 0 0 1 %s,%s V%s A%s,%s 0 0 1 %s,%s Z" % (
        f(x1 + r), f(y1), f(x2 - r), f(r), f(r), f(x2), f(y1 + r), f(y2 - r), f(r), f(r), f(x2 - r), f(y2),
        f(x1 + r), f(r), f(r), f(x1), f(y2 - r), f(y1 + r), f(r), f(r), f(x1 + r), f(y1)))


def rect(x1, y1, x2, y2, ccw=False):
    if ccw:
        return "M%s,%s V%s H%s V%s Z" % (f(x1), f(y1), f(y2), f(x2), f(y1))
    return "M%s,%s H%s V%s H%s Z" % (f(x1), f(y1), f(x2), f(y2), f(x1))


def ellipse(cx, cy, rx, ry):
    return "M%s,%s A%s,%s 0 1 0 %s,%s A%s,%s 0 1 0 %s,%s Z" % (
        f(cx - rx), f(cy), f(rx), f(ry), f(cx + rx), f(cy), f(rx), f(ry), f(cx - rx), f(cy))


def circle(cx, cy, r):
    return ellipse(cx, cy, r, r)


def poly(points, close=True):
    d = "M" + " L".join("%s,%s" % (f(x), f(y)) for x, y in points)
    return d + (" Z" if close else "")


# Shapes: dict(d=path, fill=color|gradient|None, stroke=..., sw=width, alpha=..., cap/join)
def fill(d, color, alpha=1.0):
    return {"d": d, "fill": color, "alpha": alpha}


def stroke(d, color, width, alpha=1.0):
    return {"d": d, "stroke": color, "sw": width, "alpha": alpha}


def lin(x1, y1, x2, y2, *stops):
    return {"type": "linear", "x1": x1, "y1": y1, "x2": x2, "y2": y2, "stops": list(stops)}


def mix(c1, c2, t):
    a = [int(c1[i:i + 2], 16) for i in (1, 3, 5)]
    b = [int(c2[i:i + 2], 16) for i in (1, 3, 5)]
    return "#%02X%02X%02X" % tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def solid_of(paint):
    """A gradient's flat stand-in for Android 6 (its middle color)."""
    if not isinstance(paint, dict):
        return paint
    stops = paint["stops"]
    mid = stops[len(stops) // 2]
    return mid[1]


# ---------------------------------------------------------------------------------------------
# A small stroke font for extension labels (cell 4 x 6, scaled when drawn)

FONT = {
    "A": [[(0, 6), (2, 0), (4, 6)], [(0.75, 3.9), (3.25, 3.9)]],
    "C": [[(4, 1), (3, 0), (1, 0), (0, 1), (0, 5), (1, 6), (3, 6), (4, 5)]],
    "D": [[(0, 0), (0, 6), (2.4, 6), (4, 4.4), (4, 1.6), (2.4, 0), (0, 0)]],
    "E": [[(4, 0), (0, 0), (0, 6), (4, 6)], [(0, 3), (3, 3)]],
    "F": [[(4, 0), (0, 0), (0, 6)], [(0, 3), (3, 3)]],
    "H": [[(0, 0), (0, 6)], [(4, 0), (4, 6)], [(0, 3), (4, 3)]],
    "K": [[(0, 0), (0, 6)], [(4, 0), (0, 3.6)], [(1.3, 2.5), (4, 6)]],
    "L": [[(0, 0), (0, 6), (4, 6)]],
    "M": [[(0, 6), (0, 0), (2, 3.6), (4, 0), (4, 6)]],
    "O": [[(1, 0), (3, 0), (4, 1), (4, 5), (3, 6), (1, 6), (0, 5), (0, 1), (1, 0)]],
    "P": [[(0, 6), (0, 0), (3, 0), (4, 1), (4, 2), (3, 3), (0, 3)]],
    "R": [[(0, 6), (0, 0), (3, 0), (4, 1), (4, 2), (3, 3), (0, 3)], [(2, 3), (4, 6)]],
    "S": [[(4, 1), (3, 0), (1, 0), (0, 1), (0, 2), (1, 3), (3, 3), (4, 4), (4, 5), (3, 6), (1, 6), (0, 5)]],
    "T": [[(0, 0), (4, 0)], [(2, 0), (2, 6)]],
    "W": [[(0, 0), (1, 6), (2, 2.4), (3, 6), (4, 0)]],
    "X": [[(0, 0), (4, 6)], [(4, 0), (0, 6)]],
    "Z": [[(0, 0), (4, 0), (0, 6), (4, 6)]],
}


def label(text, cx, cy, height, color, width=None, alpha=1.0):
    s = height / 6.0
    cw, gap = 4 * s, 1.15 * s
    total = len(text) * cw + (len(text) - 1) * gap
    x0, y0 = cx - total / 2, cy - height / 2
    out = []
    for i, ch in enumerate(text):
        ox = x0 + i * (cw + gap)
        for line in FONT[ch]:
            out.append(stroke(poly([(ox + x * s, y0 + y * s) for x, y in line], close=False), color,
                              width or max(0.55, height * 0.21), alpha))
    return out


# ---------------------------------------------------------------------------------------------
# Pictograms, drawn in the box 6..18 (center 12,12) in a given color

ANDROID_HEAD = ("M15.5,8.5 l1.2,-1.4 c0.15,-0.18 0.12,-0.44 -0.06,-0.59 -0.18,-0.15 -0.44,-0.12 -0.59,0.06 "
                "l-1.3,1.5 C14.05,7.71 13.11,7.5 12,7.5 s-2.05,0.21 -2.85,0.57 l-1.3,-1.5 c-0.15,-0.18 "
                "-0.41,-0.21 -0.59,-0.06 -0.18,0.15 -0.21,0.41 -0.06,0.59 l1.2,1.4 C6.9,9.75 5.5,11.8 5.5,14.2 "
                "h13 C18.5,11.8 17.1,9.75 15.5,8.5 z M9,11.8 c-0.41,0 -0.75,-0.34 -0.75,-0.75 s0.34,-0.75 "
                "0.75,-0.75 0.75,0.34 0.75,0.75 -0.34,0.75 -0.75,0.75 z m6,0 c-0.41,0 -0.75,-0.34 "
                "-0.75,-0.75 s0.34,-0.75 0.75,-0.75 0.75,0.34 0.75,0.75 -0.34,0.75 -0.75,0.75 z")


def glyph(kind, c):
    if kind == "android":
        return [fill(ANDROID_HEAD, c), fill(rrect(5.5, 15, 18.5, 18.5, 1.6), c)]
    if kind == "note":
        return [fill(ellipse(9.0, 16.1, 2.1, 1.6), c), fill(ellipse(15.6, 14.6, 2.1, 1.6), c),
                fill(rect(10.35, 8.3, 11.1, 16.1), c), fill(rect(16.95, 6.8, 17.7, 14.6), c),
                fill(poly([(10.35, 8.3), (17.7, 6.4), (17.7, 8.7), (10.35, 10.6)]), c)]
    if kind == "play":
        return [fill("M9.4,7.4 C9.4,6.5 10.3,6 11.1,6.5 L17.5,11 C18.2,11.5 18.2,12.5 17.5,13 L11.1,17.5 "
                     "C10.3,18 9.4,17.5 9.4,16.6 Z", c)]
    if kind == "image":
        return [fill(circle(15.4, 8.8, 1.75), c),
                fill("M5.8,17.6 L10.1,11.3 C10.4,10.9 10.9,10.9 11.2,11.3 L13.4,14.4 L14.5,13.1 "
                     "C14.8,12.7 15.3,12.7 15.6,13.1 L18.2,17.6 Z", c)]
    if kind == "zipper":
        out = []
        for y in (4.2, 6.6, 9.0):
            out.append(fill(rrect(9.6, y, 12.2, y + 1.3, 0.35), c))
            out.append(fill(rrect(11.8, y + 1.2, 14.4, y + 2.5, 0.35), c))
        out.append(fill(rrect(9.0, 12.0, 15.0, 19.6, 1.6) + " " + rect(10.6, 14.0, 13.4, 17.4, ccw=True), c))
        return out
    if kind == "terminal":
        return [stroke(poly([(7.4, 8.2), (11.0, 12.0), (7.4, 15.8)], False), c, 1.9),
                stroke(poly([(12.6, 16.0), (17.0, 16.0)], False), c, 1.9)]
    if kind == "tags":
        return [stroke(poly([(9.4, 8.0), (6.0, 12.0), (9.4, 16.0)], False), c, 1.7),
                stroke(poly([(14.6, 8.0), (18.0, 12.0), (14.6, 16.0)], False), c, 1.7),
                stroke(poly([(13.1, 6.8), (10.9, 17.2)], False), c, 1.5)]
    if kind == "braces":
        left = [(10.2, 6.4), (9.3, 6.4), (8.4, 7.2), (8.4, 10.4), (6.9, 12.0), (8.4, 13.6), (8.4, 16.8),
                (9.3, 17.6), (10.2, 17.6)]
        right = [(24 - x, y) for x, y in left]
        return [stroke(poly(left, False), c, 1.6), stroke(poly(right, False), c, 1.6)]
    if kind == "lines":
        return [stroke(poly([(7, y), (17 if i < 3 else 13, y)], False), c, 1.6)
                for i, y in enumerate((7.6, 10.4, 13.2, 16.0))]
    if kind == "grid":
        return [stroke(rrect(6.6, 6.8, 17.4, 17.2, 1.2), c, 1.4),
                stroke(poly([(6.6, 10.3), (17.4, 10.3)], False), c, 1.2),
                stroke(poly([(6.6, 13.75), (17.4, 13.75)], False), c, 1.2),
                stroke(poly([(10.6, 6.8), (10.6, 17.2)], False), c, 1.2)]
    if kind == "bars":
        return [fill(rrect(6.6, 12.4, 9.2, 17.4, 0.6), c), fill(rrect(10.7, 9.2, 13.3, 17.4, 0.6), c),
                fill(rrect(14.8, 6.4, 17.4, 17.4, 0.6), c)]
    if kind == "book":
        return [fill("M11.4,8.1 C9.9,7.0 8.0,6.6 5.8,6.8 V16.5 C8.0,16.3 9.9,16.7 11.4,17.8 Z", c),
                fill("M12.6,8.1 C14.1,7.0 16.0,6.6 18.2,6.8 V16.5 C16.0,16.3 14.1,16.7 12.6,17.8 Z", c)]
    if kind == "mail":
        return [stroke(rrect(6.0, 7.4, 18.0, 16.6, 1.2), c, 1.5),
                stroke(poly([(6.6, 8.2), (12.0, 12.6), (17.4, 8.2)], False), c, 1.5)]
    if kind == "person":
        return [fill(circle(12, 9.2, 2.8), c),
                fill("M6.6,17.6 C6.6,14.6 9.0,13.1 12,13.1 C15.0,13.1 17.4,14.6 17.4,17.6 Z", c)]
    if kind == "calendar":
        return [stroke(rrect(6.4, 7.6, 17.6, 17.6, 1.4), c, 1.5),
                fill(rect(6.4, 8.2, 17.6, 10.6), c),
                stroke(poly([(9.4, 6.0), (9.4, 8.6)], False), c, 1.5),
                stroke(poly([(14.6, 6.0), (14.6, 8.6)], False), c, 1.5),
                fill(rect(8.6, 12.4, 10.4, 14.2), c), fill(rect(11.1, 12.4, 12.9, 14.2), c),
                fill(rect(13.6, 12.4, 15.4, 14.2), c)]
    if kind == "seal":
        return [fill(poly([(9.6, 12.6), (8.4, 18.2), (10.6, 17.0), (11.8, 18.8), (12.4, 13.4)]), c),
                fill(poly([(14.4, 12.6), (15.6, 18.2), (13.4, 17.0), (12.2, 18.8), (11.6, 13.4)]), c),
                fill(circle(12, 10.0, 4.0) + " " + circle(12, 10.0, 2.2).replace("A2.2,2.2 0 1 0", "A2.2,2.2 0 1 1"), c)]
    if kind == "font":
        return [stroke(poly([(6.8, 17.6), (12, 6.4), (17.2, 17.6)], False), c, 1.9),
                stroke(poly([(8.9, 13.4), (15.1, 13.4)], False), c, 1.7)]
    if kind == "page":
        return [fill("M8.0,5.8 H13.6 L17.0,9.2 V17.0 A1.2,1.2 0 0 1 15.8,18.2 H8.0 A1.2,1.2 0 0 1 6.8,17.0 "
                     "V7.0 A1.2,1.2 0 0 1 8.0,5.8 Z", c)]
    if kind == "cylinder":
        # A database: three stacked discs.
        return [stroke(ellipse(12, 7.6, 5.4, 1.9), c, 1.4),
                stroke("M6.6,7.6 V16.4 A5.4,1.9 0 0 0 17.4,16.4 V7.6", c, 1.4),
                stroke("M6.6,12 A5.4,1.9 0 0 0 17.4,12", c, 1.4)]
    if kind == "gear":
        out = []
        for k in range(8):
            a = k * math.pi / 4
            cx, cy = 12 + 5.0 * math.cos(a), 12 + 5.0 * math.sin(a)
            out.append(fill(circle(cx, cy, 1.25), c))
        out.append(fill(circle(12, 12, 4.6) + " " + circle(12, 12, 1.9).replace("A1.9,1.9 0 1 0", "A1.9,1.9 0 1 1"), c))
        return out
    raise KeyError(kind)


def text_glyph(text, c, height=4.6):
    return label(text, 12, 12, height, c)


# ---------------------------------------------------------------------------------------------
# The file types: classic name -> (3D colors top/bottom, paper color, pictogram, label)

TYPES = {
    #  name                 3D top     3D bottom   paper      pictogram    paper label   3D glyph
    "apk":              ("#9BE7A8", "#1E9E57", "#2BB673", "android", "APK", None),
    "archive":          ("#FFC48A", "#D9631E", "#E8741F", "zipper", None, None),
    "arsc":             ("#F9C46B", "#C67D0A", "#D68910", "grid", "ARSC", "ARSC"),
    "audio":            ("#F3A6F0", "#A63CC4", "#B44FD0", "note", None, None),
    "calendar":         ("#FFA9A0", "#D93A30", "#E0483E", "calendar", None, None),
    "certificate":      ("#FFE48A", "#C99400", "#C99400", "seal", None, None),
    "code":             ("#A9B6FF", "#4152DE", "#5262E8", "braces", None, None),
    "contact":          ("#8FE3F2", "#0E95B5", "#1AA3C2", "person", None, None),
    "database":         ("#8AD7F0", "#0B7FA6", "#1390B8", "cylinder", None, None),
    "dex":              ("#CFA8FF", "#6D33E0", "#8148F0", "gear", "DEX", "DEX"),
    "document":         ("#9CC3FF", "#2A64D8", "#3672E0", "lines", "DOC", None),
    "ebook":            ("#E8BE96", "#9A5A2C", "#A8653A", "book", None, None),
    "email":            ("#9BD8FF", "#1A86D8", "#2490E0", "mail", None, None),
    "excel":            ("#86DDAA", "#11804A", "#16935A", "grid", "XLS", "X"),
    "font":             ("#FFE29A", "#D99A00", "#D9A100", "font", None, None),
    "generic":          ("#D7DEE8", "#7D8A9C", "#8592A4", "page", None, None),
    "image":            ("#7EEACF", "#0C9C7A", "#11A884", "image", None, None),
    "pdf":              ("#FF8C82", "#CC2329", "#D9343A", "lines", "PDF", "PDF"),
    "powerpoint":       ("#FFAE88", "#DC4A1A", "#E45A26", "bars", "PPT", "P"),
    "presentation":     ("#FFCF7A", "#E0860B", "#E8920F", "bars", None, None),
    "sh":               ("#6B7688", "#1D2431", "#2E3A4E", "terminal", "SH", None),
    "so":               ("#B4C0D2", "#46566E", "#56667E", "gear", "SO", "SO"),
    "spreadsheet":      ("#8DDBA0", "#147A3A", "#1B8A45", "grid", None, None),
    "text":             ("#C9D3DF", "#5E6E82", "#6E7E92", "lines", "TXT", None),
    "video":            ("#FF9AAE", "#D81F57", "#E22D62", "play", None, None),
    "word":             ("#96BCFF", "#215ED6", "#2B6BE5", "lines", "DOC", "W"),
    "xml_mt":           ("#FFC879", "#E07C00", "#EA8A0E", "tags", "XML", None),
    "elf":              ("#DDB0EE", "#8A36AA", "#9A44BA", "gear", "ELF", "ELF"),
}

# Folders: 3D (back top/bottom, front top/mid/bottom) and paper (front, back)
FOLDER_3D = {"directory": (("#E39A12", "#B8700A"), "#FFE07A", "#F5A623", True),
             "parent_directory": (("#2F6FD0", "#1D4F9E"), "#8CC4FF", "#3A86E8", False)}
FOLDER_PAPER = {"directory": ("#4A90E2", "#2F6DB5"), "parent_directory": ("#14B8A6", "#0D8577")}


def place(shapes, scale, tx, ty):
    return {"group": shapes, "scale": scale, "tx": tx - 12 * scale, "ty": ty - 12 * scale}


# ---------------------------------------------------------------------------------------------
# 3D

TILE = (2.3, 1.7, 21.7, 20.9, 4.8)


def tile3d(top, bottom, content):
    x1, y1, x2, y2, r = TILE
    tile = rrect(x1, y1, x2, y2, r)
    gloss = ("M%s,%s A%s,%s 0 0 1 %s,%s H%s A%s,%s 0 0 1 %s,%s V9.6 C16.6,11.6 7.4,11.6 %s,9.6 Z" % (
        f(x1), f(y1 + r), f(r), f(r), f(x1 + r), f(y1), f(x2 - r), f(r), f(r), f(x2), f(y1 + r), f(x1)))
    return [
        fill(rrect(x1 + 0.5, y1 + 1.9, x2 - 0.5, y2 + 1.4, r), "#000000", 0.13),
        fill(rrect(x1 + 1.1, y1 + 1.4, x2 - 1.1, y2 + 0.8, r), "#000000", 0.16),
        fill(tile, lin(12, y1, 12, y2, (0, top), (0.55, mix(top, bottom, 0.62)), (1, bottom))),
        fill(gloss, lin(12, y1, 12, 11.2, (0, "#73FFFFFF"), (1, "#0AFFFFFF"))),
        stroke(tile, lin(12, y1, 12, y2, (0, "#99FFFFFF"), (0.45, "#14FFFFFF"), (1, "#26000000")), 0.6),
    ] + content


def glyph3d(shapes):
    shadow = []
    for s in shapes:
        t = dict(s)
        if "fill" in t:
            t["fill"] = "#000000"
        if "stroke" in t:
            t["stroke"] = "#000000"
        t["alpha"] = 0.26
        shadow.append(t)
    return [place(shadow, 0.86, 12, 11.75), place(shapes, 0.86, 12, 11.3)]


def folder3d(back, front_top, front_bottom, paper=True, arrow=False):
    """A deep folder (3.0.4): back panel with its tab, sheets inside, and a front flap that leans
    toward you (wider than the back), with a gloss, a rim light and a soft shadow under it."""
    b_top, b_bot = back
    out = [
        fill(ellipse(12, 21.6, 10.2, 1.5), "#000000", 0.13),
        fill(ellipse(12, 21.3, 8.6, 0.9), "#000000", 0.15),
        fill("M3.6,3.0 H9.2 C9.7,3.0 10.1,3.2 10.4,3.6 L11.7,5.3 H20.4 A1.6,1.6 0 0 1 22.0,6.9 V18.6 "
             "A1.6,1.6 0 0 1 20.4,20.2 H3.6 A1.6,1.6 0 0 1 2.0,18.6 V4.6 A1.6,1.6 0 0 1 3.6,3.0 Z",
             lin(12, 3, 12, 20, (0, b_top), (1, b_bot))),
        stroke("M3.0,4.4 A1.2,1.2 0 0 1 3.9,3.5 H9.1", "#FFFFFF", 0.5, 0.45),
    ]
    if paper:
        out += [
            fill(rrect(4.4, 6.2, 19.0, 15.5, 0.7), lin(12, 6.2, 12, 15.5, (0, "#F2F5F9"), (1, "#C9D2DE"))),
            fill(rrect(5.4, 7.4, 20.0, 15.5, 0.7), lin(12, 7.4, 12, 15.5, (0, "#FFFFFF"), (1, "#DDE4EC"))),
            stroke(poly([(7.2, 9.4), (15.6, 9.4)], False), "#B8C3D1", 0.6),
            stroke(poly([(7.2, 11.0), (17.4, 11.0)], False), "#C8D1DC", 0.6),
        ]
    front = ("M1.3,10.6 A1.5,1.5 0 0 1 2.8,9.1 H21.4 A1.5,1.5 0 0 1 22.8,10.8 L21.6,19.0 "
             "A1.7,1.7 0 0 1 19.9,20.6 H4.1 A1.7,1.7 0 0 1 2.4,19.0 Z")
    out += [
        fill(rect(2.0, 9.2, 22.0, 10.4), "#000000", 0.16),
        fill(front, lin(12, 9.1, 12, 20.6, (0, front_top), (0.55, mix(front_top, front_bottom, 0.55)), (1, front_bottom))),
        fill("M1.3,10.6 A1.5,1.5 0 0 1 2.8,9.1 H21.4 A1.5,1.5 0 0 1 22.8,10.8 L22.5,12.9 "
             "C15.8,13.9 8.2,13.9 1.6,12.9 Z", lin(12, 9.1, 12, 13.6, (0, "#80FFFFFF"), (1, "#05FFFFFF"))),
        stroke(poly([(2.9, 9.55), (21.3, 9.55)], False), "#FFFFFF", 0.55, 0.8),
        stroke("M2.6,19.2 A1.5,1.5 0 0 0 4.1,20.3 H19.9 A1.5,1.5 0 0 0 21.4,19.2", "#000000", 0.5, 0.18),
    ]
    if arrow:
        a = [fill("M12,10.9 L7.8,15.1 H10.5 V19.0 H13.5 V15.1 H16.2 Z", "#FFFFFF")]
        out += [place([dict(a[0], fill="#000000", alpha=0.22)], 1, 12, 12.45), place(a, 1, 12, 12)]
    return out


# ---------------------------------------------------------------------------------------------
# Desktop (3.0.4): manila folders and white sheets with a folded corner, like a desktop's
# file explorer; the type shows as a colored badge with its extension, or a colored pictogram.

DESK_SHEET = ("M5.6,1.6 H14.4 L19.8,7.0 V21.0 A1.4,1.4 0 0 1 18.4,22.4 H5.6 A1.4,1.4 0 0 1 4.2,21.0 "
              "V3.0 A1.4,1.4 0 0 1 5.6,1.6 Z")


def folder_desk(arrow=False):
    out = [
        fill("M3.4,4.0 H8.6 C9.0,4.0 9.4,4.15 9.7,4.45 L11.4,6.0 H20.6 A1.4,1.4 0 0 1 22.0,7.4 V18.6 "
             "A1.4,1.4 0 0 1 20.6,20.0 H3.4 A1.4,1.4 0 0 1 2.0,18.6 V5.4 A1.4,1.4 0 0 1 3.4,4.0 Z",
             lin(12, 4, 12, 20, (0, "#E0A022"), (1, "#C98712"))),
        fill(rrect(4.0, 7.0, 20.0, 13.0, 0.6), "#FFFFFF"),
        fill("M2.0,10.0 A1.4,1.4 0 0 1 3.4,8.6 H9.6 C10.0,8.6 10.4,8.45 10.7,8.2 L12.0,7.3 C12.3,7.1 12.6,7.0 13.0,7.0 "
             "H20.6 A1.4,1.4 0 0 1 22.0,8.4 V18.6 A1.4,1.4 0 0 1 20.6,20.0 H3.4 A1.4,1.4 0 0 1 2.0,18.6 Z",
             lin(12, 7, 12, 20, (0, "#FFD866"), (1, "#F6B928"))),
        stroke("M2.5,9.9 A1.0,1.0 0 0 1 3.4,9.1 H9.6 C10.1,9.1 10.6,8.9 10.9,8.65 L12.2,7.75 C12.5,7.55 12.75,7.5 13.0,7.5 H20.6",
               "#FFFFFF", 0.45, 0.6),
    ]
    if arrow:
        out.append(fill("M12,10.4 L8.2,14.2 H10.7 V17.8 H13.3 V14.2 H15.8 Z", "#8A5A00", 0.85))
    return out


def desk_file(color, pictogram, text):
    out = [
        place([fill(DESK_SHEET, "#000000", 0.14)], 1, 12, 12.45),
        fill(DESK_SHEET, lin(12, 1.6, 12, 22.4, (0, "#FFFFFF"), (1, "#EEF1F5"))),
        stroke(DESK_SHEET, "#A9B2BE", 0.45),
        fill("M14.4,1.6 V5.6 A1.4,1.4 0 0 0 15.8,7.0 H19.8 Z", lin(14.4, 7, 19.8, 1.6, (0, "#FFFFFF"), (1, "#D5DBE3"))),
        stroke("M14.4,1.6 V5.6 A1.4,1.4 0 0 0 15.8,7.0 H19.8", "#A9B2BE", 0.45),
    ]
    if text:
        out += [stroke(poly([(7.0, y), (x2, y)], False), "#C3CAD4", 0.9) for y, x2 in ((5.0, 12.4), (7.6, 12.4), (10.2, 17.0))]
        out.append(fill(rrect(2.6, 13.0, 15.4, 20.4, 1.3),
                        lin(9, 13, 9, 20.4, (0, mix(color, "#FFFFFF", 0.12)), (1, mix(color, "#000000", 0.12)))))
        out += label(text, 9.0, 16.7, 3.4 if len(text) <= 3 else 2.9, "#FFFFFF")
    else:
        out.append(place(glyph(pictogram, color), 0.72, 12, 13.6))
    return out


# ---------------------------------------------------------------------------------------------
# Paper

SHEET = ("M5.7,1.8 H14.6 L19.8,7.0 V20.7 A1.5,1.5 0 0 1 18.3,22.2 H5.7 A1.5,1.5 0 0 1 4.2,20.7 "
         "V3.3 A1.5,1.5 0 0 1 5.7,1.8 Z")


def paper(color, pictogram, text):
    dark = mix(color, "#000000", 0.25)
    out = [
        fill(SHEET, "@color/om_icon_paper_sheet"),
        stroke(SHEET, "@color/om_icon_paper_edge", 0.55),
        fill("M14.6,7.0 H19.8 L19.8,9.0 Z", "#000000", 0.10),
        fill("M14.6,1.8 V5.5 A1.5,1.5 0 0 0 16.1,7.0 H19.8 Z", dark),
    ]
    if text:
        band_top = 13.4
        out.append(fill(rect(4.2, band_top, 19.8, 19.6), color))
        out += label(text, 12, (band_top + 19.6) / 2, 3.3 if len(text) <= 3 else 2.9, "#FFFFFF")
        if pictogram in ("lines", None) or text in ("PDF", "TXT", "DOC"):
            out += [stroke(poly([(6.8, y), (x2, y)], False), "@color/om_icon_paper_lines", 1.1)
                    for y, x2 in ((5.4, 12.6), (8.0, 15.4), (10.6, 15.4))]
        else:
            out.append(place(glyph(pictogram, color), 0.5, 10.6, 7.6))
    else:
        out.append(place(glyph(pictogram, color), 0.78, 12, 12.6))
        out.append(fill("M4.2,19.4 H19.8 V20.7 A1.5,1.5 0 0 1 18.3,22.2 H5.7 A1.5,1.5 0 0 1 4.2,20.7 Z", color))
    return out


def folder_paper(front, back, arrow=False):
    out = [
        fill(rrect(2.6, 19.2, 21.4, 21.0, 0.9), "#000000", 0.10),
        fill("M3.8,4.2 H8.9 C9.25,4.2 9.55,4.35 9.8,4.6 L11.4,6.2 H20.2 A1.3,1.3 0 0 1 21.5,7.5 V18.6 "
             "A1.3,1.3 0 0 1 20.2,19.9 H3.8 A1.3,1.3 0 0 1 2.5,18.6 V5.5 A1.3,1.3 0 0 1 3.8,4.2 Z", back),
        fill(rrect(4.4, 7.0, 19.6, 12.0, 0.6), "#FFFFFF", 0.9),
        fill("M2.5,10.1 A1.3,1.3 0 0 1 3.8,8.8 H20.2 A1.3,1.3 0 0 1 21.5,10.1 V18.6 A1.3,1.3 0 0 1 20.2,19.9 "
             "H3.8 A1.3,1.3 0 0 1 2.5,18.6 Z", front),
        fill(rect(2.5, 8.8, 21.5, 9.5), "#FFFFFF", 0.22),
    ]
    if arrow:
        out.append(fill("M12,10.6 L8.3,14.3 H10.7 V17.9 H13.3 V14.3 H15.7 Z", "#FFFFFF"))
    return out


# ---------------------------------------------------------------------------------------------
# Writers


def color_attr(c):
    return c


def android_xml(shapes, flat=False):
    lines = ['<?xml version="1.0" encoding="utf-8"?>',
             '<!-- Generated by tools/icons/gen_icon_styles.py: edit the generator, not this file. -->',
             '<vector xmlns:android="http://schemas.android.com/apk/res/android"']
    uses_aapt = not flat and any_gradient(shapes)
    if uses_aapt:
        lines.append('    xmlns:aapt="http://schemas.android.com/aapt"')
    lines += ['    android:width="24dp"', '    android:height="24dp"',
              '    android:viewportWidth="24"', '    android:viewportHeight="24">']
    emit(shapes, lines, 1, flat)
    lines.append("</vector>")
    return "\n".join(lines) + "\n"


def any_gradient(shapes):
    for s in shapes:
        if "group" in s:
            if any_gradient(s["group"]):
                return True
        elif isinstance(s.get("fill"), dict) or isinstance(s.get("stroke"), dict):
            return True
    return False


def emit(shapes, lines, depth, flat):
    ind = "    " * depth
    for s in shapes:
        if "group" in s:
            lines.append('%s<group android:scaleX="%s" android:scaleY="%s" android:translateX="%s" android:translateY="%s">'
                         % (ind, f(s["scale"]), f(s["scale"]), f(s["tx"]), f(s["ty"])))
            emit(s["group"], lines, depth + 1, flat)
            lines.append("%s</group>" % ind)
            continue
        attrs = ['android:pathData="%s"' % s["d"]]
        grads = []
        if "fill" in s:
            p = solid_of(s["fill"]) if flat else s["fill"]
            if isinstance(p, dict):
                grads.append(("android:fillColor", p))
            else:
                attrs.append('android:fillColor="%s"' % p)
            if s.get("alpha", 1.0) < 1.0:
                attrs.append('android:fillAlpha="%s"' % f(s["alpha"]))
        if "stroke" in s:
            p = solid_of(s["stroke"]) if flat else s["stroke"]
            if isinstance(p, dict):
                grads.append(("android:strokeColor", p))
            else:
                attrs.append('android:strokeColor="%s"' % p)
            attrs.append('android:strokeWidth="%s"' % f(s["sw"]))
            attrs.append('android:strokeLineCap="round"')
            attrs.append('android:strokeLineJoin="round"')
            if s.get("alpha", 1.0) < 1.0:
                attrs.append('android:strokeAlpha="%s"' % f(s["alpha"]))
        if not grads:
            lines.append("%s<path %s />" % (ind, ("\n" + ind + "    ").join(attrs)))
            continue
        lines.append("%s<path %s>" % (ind, ("\n" + ind + "    ").join(attrs)))
        for name, g in grads:
            lines.append('%s    <aapt:attr name="%s">' % (ind, name))
            lines.append('%s        <gradient android:type="linear" android:startX="%s" android:startY="%s" '
                         'android:endX="%s" android:endY="%s">' % (ind, f(g["x1"]), f(g["y1"]), f(g["x2"]), f(g["y2"])))
            for off, col in g["stops"]:
                lines.append('%s            <item android:offset="%s" android:color="%s" />' % (ind, f(off), col))
            lines.append("%s        </gradient>" % ind)
            lines.append("%s    </aapt:attr>" % ind)
        lines.append("%s</path>" % ind)


def svg_color(c, theme):
    c = THEME_COLORS[theme].get(c, c)
    if len(c) == 9:  # #AARRGGBB
        return "#" + c[3:], int(c[1:3], 16) / 255.0
    return c, 1.0


def svg_body(shapes, theme, defs, counter):
    out = []
    for s in shapes:
        if "group" in s:
            out.append('<g transform="translate(%s,%s) scale(%s)">' % (f(s["tx"]), f(s["ty"]), f(s["scale"])))
            out.append(svg_body(s["group"], theme, defs, counter))
            out.append("</g>")
            continue
        attrs = ['d="%s"' % s["d"]]
        for key, svgk in (("fill", "fill"), ("stroke", "stroke")):
            if key not in s:
                continue
            p = s[key]
            if isinstance(p, dict):
                counter[0] += 1
                gid = "g%d" % counter[0]
                stops = "".join('<stop offset="%s" stop-color="%s" stop-opacity="%s"/>'
                                % ((o,) + svg_color(c, theme)) for o, c in p["stops"])
                defs.append('<linearGradient id="%s" gradientUnits="userSpaceOnUse" x1="%s" y1="%s" x2="%s" y2="%s">%s</linearGradient>'
                            % (gid, p["x1"], p["y1"], p["x2"], p["y2"], stops))
                attrs.append('%s="url(#%s)"' % (svgk, gid))
            else:
                col, op = svg_color(p, theme)
                attrs.append('%s="%s" %s-opacity="%s"' % (svgk, col, svgk, op * s.get("alpha", 1.0)))
        if "fill" not in s:
            attrs.append('fill="none"')
        if "stroke" in s:
            attrs.append('stroke-width="%s" stroke-linecap="round" stroke-linejoin="round"' % s["sw"])
        if isinstance(s.get("fill"), dict) or isinstance(s.get("stroke"), dict):
            attrs.append('opacity="%s"' % s.get("alpha", 1.0))
        out.append("<path %s/>" % " ".join(attrs))
    return "\n".join(out)


def build():
    icons = {}
    for name, (top, bottom, pcolor, pict, text, g3) in TYPES.items():
        if g3 and len(g3) == 1:
            letter = label(g3, 12, 12, 9.0, "#FFFFFF", width=1.9)
        elif g3:
            letter = text_glyph(g3, "#FFFFFF", 4.4 if len(g3) <= 3 else 3.6)
        content = glyph3d(letter if g3 else glyph(pict, "#FFFFFF"))
        icons["file3d_%s_icon" % name] = tile3d(top, bottom, content)
        icons["filepaper_%s_icon" % name] = paper(pcolor, pict, text)
        icons["filedesk_%s_icon" % name] = desk_file(pcolor, pict, text)
    for name, (back, top, bottom, paper_inside) in FOLDER_3D.items():
        icons["file3d_%s_icon" % name] = folder3d(back, top, bottom, paper_inside, arrow=name == "parent_directory")
        icons["filedesk_%s_icon" % name] = folder_desk(arrow=name == "parent_directory")
    for name, cols in FOLDER_PAPER.items():
        icons["filepaper_%s_icon" % name] = folder_paper(*cols, arrow=name == "parent_directory")
    return icons


def main():
    icons = build()
    for name, shapes in icons.items():
        if name.startswith("file3d_") or name.startswith("filedesk_"):
            os.makedirs(os.path.join(RES, "drawable-v24"), exist_ok=True)
            with open(os.path.join(RES, "drawable-v24", name + ".xml"), "w") as out:
                out.write(android_xml(shapes))
            with open(os.path.join(RES, "drawable", name + ".xml"), "w") as out:
                out.write(android_xml(shapes, flat=True))
        else:
            with open(os.path.join(RES, "drawable", name + ".xml"), "w") as out:
                out.write(android_xml(shapes, flat=True))
    print("wrote %d icons" % len(icons))
    if "--preview" in sys.argv:
        outdir = sys.argv[sys.argv.index("--preview") + 1]
        os.makedirs(outdir, exist_ok=True)
        names = sorted(n[len("file3d_"):] for n in icons if n.startswith("file3d_"))
        for theme, bg in (("dark", "#121212"), ("light", "#FAFAFA")):
            for size in (48, 96):
                cols = 10
                pad = size // 3
                cells = []
                defs = []
                counter = [0]
                rows = []
                for prefix in ("file3d_", "filepaper_", "filedesk_"):
                    rows.append([prefix + n for n in names])
                width = cols * (size + pad) + pad
                height = 0
                parts = []
                y = pad
                for row in rows:
                    for i, n in enumerate(row):
                        cx = pad + (i % cols) * (size + pad)
                        cy = y + (i // cols) * (size + pad)
                        parts.append('<svg x="%d" y="%d" width="%d" height="%d" viewBox="0 0 24 24">%s</svg>'
                                     % (cx, cy, size, size, svg_body(icons[n], theme, defs, counter)))
                    y += ((len(row) + cols - 1) // cols) * (size + pad) + pad
                height = y
                svg = ('<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d"><defs>%s</defs>'
                       '<rect width="100%%" height="100%%" fill="%s"/>%s</svg>' % (width, height, "".join(defs), bg, "".join(parts)))
                with open(os.path.join(outdir, "icons_%s_%d.svg" % (theme, size)), "w") as out:
                    out.write(svg)
        print("previews in", outdir)


if __name__ == "__main__":
    main()
