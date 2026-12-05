#!/usr/bin/env python3
"""Mean color of the icon column of a file list (left 16% of the screen, below the toolbar) in a
raw `screencap` dump (no -p), as "r g b": the three icon styles must look different there.
Usage: icon-column.py <raw dump> [top y] [bottom y]"""
import struct, sys

data = open(sys.argv[1], "rb").read()
w, h, fmt = struct.unpack_from("<III", data, 0)
header = len(data) - w * h * 4
if header not in (12, 16) or fmt not in (1, 2):
    print("0 0 0")
    sys.exit(2)
top = int(sys.argv[2]) if len(sys.argv) > 2 else 300
bottom = int(sys.argv[3]) if len(sys.argv) > 3 else h - 300
n = r = g = b = 0
for y in range(top, min(bottom, h), 3):
    base = header + y * w * 4
    for x in range(0, int(w * 0.16), 3):
        p = base + x * 4
        r += data[p]; g += data[p + 1]; b += data[p + 2]; n += 1
print("%d %d %d" % (r // max(n, 1), g // max(n, 1), b // max(n, 1)))
