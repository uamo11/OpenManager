#!/usr/bin/env python3
"""How many pixels of one screen region changed between two raw `screencap` dumps (no -p), looking
at one of every four.
Usage: pixels-moved.py x0 x1 y0 y1 a.raw b.raw  (x0..y1 as fractions of the screen)"""
import struct, sys

x0, x1, y0, y1 = map(float, sys.argv[1:5])
a, b = (open(path, "rb").read() for path in sys.argv[5:7])
w, h = struct.unpack_from("<II", a, 0)
header = len(a) - w * h * 4
print(sum(a[p:p + 3] != b[p:p + 3]
          for y in range(int(h * y0), int(h * y1), 2)
          for p in range(header + (y * w + int(w * x0)) * 4, header + (y * w + int(w * x1)) * 4, 8)))
