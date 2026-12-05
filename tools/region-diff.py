#!/usr/bin/env python3
"""Mean per-pixel difference (0-765) of one screen region between raw `screencap` dumps (no -p).
Usage: region-diff.py x0 x1 y0 y1 a.raw b.raw [c.raw ...]  (x0..y1 as fractions of the screen)
Prints "yes d1 d2 ..." when every pair differs by at least 12, else "no d1 d2 ..."."""
import itertools, struct, sys


def region(path, x0, x1, y0, y1):
    data = open(path, "rb").read()
    w, h = struct.unpack_from("<II", data, 0)
    header = len(data) - w * h * 4
    out = []
    for y in range(int(h * y0), int(h * y1), 2):
        base = header + y * w * 4
        for x in range(int(w * x0), int(w * x1), 2):
            p = base + x * 4
            out.append((data[p], data[p + 1], data[p + 2]))
    return out


x0, x1, y0, y1 = map(float, sys.argv[1:5])
shots = [region(p, x0, x1, y0, y1) for p in sys.argv[5:]]
diffs = []
for a, b in itertools.combinations(shots, 2):
    n = min(len(a), len(b))
    diffs.append(sum(abs(a[i][0] - b[i][0]) + abs(a[i][1] - b[i][1]) + abs(a[i][2] - b[i][2]) for i in range(n)) / max(n, 1))
print(("yes" if diffs and min(diffs) >= 12 else "no") + " " + " ".join("%.0f" % d for d in diffs))
