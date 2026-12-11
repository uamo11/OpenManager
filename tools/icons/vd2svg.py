#!/usr/bin/env python3
"""Turns the app's own vector drawables (paths and groups only, as gen_icon_styles.py writes
them) into SVG <symbol>s for the website, so the site shows the real 3D icons of OpenManager.

Usage: vd2svg.py out.svg id=drawable_name [id=drawable_name ...]
The website's sprite: tools/icons/web-icons.sh
"""
import re
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
RES = "app/src/main/res/drawable/"


def color(value, alpha=None):
    """#RGB, #ARGB, #RRGGBB or #AARRGGBB -> (css color, opacity)."""
    v = value.lstrip("#")
    if len(v) in (3, 4):
        v = "".join(c * 2 for c in v)
    a = 1.0
    if len(v) == 8:
        a = int(v[:2], 16) / 255
        v = v[2:]
    if alpha is not None:
        a *= float(alpha)
    return "#" + v.lower(), round(a, 3)


def fmt(x):
    return ("%.3f" % float(x)).rstrip("0").rstrip(".")


def convert(node, out, indent):
    for child in node:
        tag = child.tag
        if tag == "group":
            sx = float(child.get(A + "scaleX", 1)); sy = float(child.get(A + "scaleY", 1))
            tx = float(child.get(A + "translateX", 0)); ty = float(child.get(A + "translateY", 0))
            rot = float(child.get(A + "rotation", 0))
            px = float(child.get(A + "pivotX", 0)); py = float(child.get(A + "pivotY", 0))
            # Android: translate, then rotate and scale around the pivot.
            t = []
            if tx or ty: t.append("translate(%s %s)" % (fmt(tx), fmt(ty)))
            if px or py: t.append("translate(%s %s)" % (fmt(px), fmt(py)))
            if rot: t.append("rotate(%s)" % fmt(rot))
            if sx != 1 or sy != 1: t.append("scale(%s %s)" % (fmt(sx), fmt(sy)))
            if px or py: t.append("translate(%s %s)" % (fmt(-px), fmt(-py)))
            out.append('%s<g%s>' % (indent, ' transform="%s"' % " ".join(t) if t else ""))
            convert(child, out, indent + " ")
            out.append(indent + "</g>")
        elif tag == "path":
            d = re.sub(r"\s+", " ", child.get(A + "pathData")).strip()
            attrs = ['d="%s"' % d]
            fill = child.get(A + "fillColor")
            if fill:
                c, a = color(fill, child.get(A + "fillAlpha"))
                attrs.append('fill="%s"' % c)
                if a < 1: attrs.append('fill-opacity="%s"' % a)
            else:
                attrs.append('fill="none"')
            if child.get(A + "fillType") == "evenOdd":
                attrs.append('fill-rule="evenodd"')
            stroke = child.get(A + "strokeColor")
            if stroke:
                c, a = color(stroke, child.get(A + "strokeAlpha"))
                attrs.append('stroke="%s"' % c)
                if a < 1: attrs.append('stroke-opacity="%s"' % a)
                attrs.append('stroke-width="%s"' % fmt(child.get(A + "strokeWidth", 1)))
                for k, css in (("strokeLineCap", "stroke-linecap"), ("strokeLineJoin", "stroke-linejoin")):
                    if child.get(A + k): attrs.append('%s="%s"' % (css, child.get(A + k)))
            out.append("%s<path %s/>" % (indent, " ".join(attrs)))
        else:
            raise SystemExit("unsupported element %s" % tag)


def main():
    out_path, specs = sys.argv[1], sys.argv[2:]
    lines = []
    for spec in specs:
        sid, name = spec.split("=", 1)
        root = ET.parse(RES + name + ".xml").getroot()
        vw, vh = root.get(A + "viewportWidth"), root.get(A + "viewportHeight")
        lines.append('<symbol id="%s" viewBox="0 0 %s %s">' % (sid, fmt(vw), fmt(vh)))
        convert(root, lines, " ")
        lines.append("</symbol>")
    # A standalone sprite: the page uses it as <use href="icons/features.svg#id">.
    doc = ['<svg xmlns="http://www.w3.org/2000/svg">'] + lines + ["</svg>"]
    open(out_path, "w").write("\n".join(doc) + "\n")


if __name__ == "__main__":
    main()
