#!/usr/bin/env python3
"""Compares the icon column of a file list (left 12% of the screen, below the toolbar) in raw
`screencap` dumps (no -p) of the three icon styles: the mean per-pixel difference of each pair.
Prints "yes a b c" when every pair differs by at least 12 (0-765 scale), else "no a b c".
Usage: icon-column.py <classic.raw> <3d.raw> <paper.raw>"""
import struct, sys


def load(path):
    data = open(path, "rb").read()
    w, h, fmt = struct.unpack_from("<III", data, 0)
    header = len(data) - w * h * 4
    if header not in (12, 16) or fmt not in (1, 2):
        sys.exit("unknown screencap format")
    return data, w, h, header


def column(dump, top=260, bottom_margin=320):
    data, w, h, header = dump
    out = []
    for y in range(top, h - bottom_margin, 2):
        base = header + y * w * 4
        for x in range(0, int(w * 0.12), 2):
            p = base + x * 4
            out.append((data[p], data[p + 1], data[p + 2]))
    return out


cols = [column(load(p)) for p in sys.argv[1:4]]


def diff(a, b):
    n = min(len(a), len(b))
    return sum(abs(a[i][0] - b[i][0]) + abs(a[i][1] - b[i][1]) + abs(a[i][2] - b[i][2]) for i in range(n)) / max(n, 1)


d = [diff(cols[0], cols[1]), diff(cols[0], cols[2]), diff(cols[1], cols[2])]
print(("yes" if min(d) >= 12 else "no") + " classic-3D %.0f classic-paper %.0f 3D-paper %.0f" % tuple(d))
