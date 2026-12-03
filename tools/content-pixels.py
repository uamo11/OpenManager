#!/usr/bin/env python3
"""Counts bright pixels (luma > 150) below the toolbar in a raw `screencap` dump (no -p): a page
drawn as text on a dark background has thousands, a blank one almost none. WebView content is not
in the accessibility tree, so uiautomator cannot tell whether a page was painted.
Usage: content-pixels.py <raw dump> [top y] [bottom y]"""
import struct, sys

data = open(sys.argv[1], "rb").read()
w, h, fmt = struct.unpack_from("<III", data, 0)
header = len(data) - w * h * 4
if header not in (12, 16) or fmt not in (1, 2):   # RGBA_8888 / RGBX_8888
    print("unknown screencap format %d (%dx%d, header %d)" % (fmt, w, h, header))
    sys.exit(2)
top = int(sys.argv[2]) if len(sys.argv) > 2 else 260
bottom = int(sys.argv[3]) if len(sys.argv) > 3 else h - 250
bright = 0
for y in range(top, min(bottom, h), 2):
    row = data[header + y * w * 4: header + (y + 1) * w * 4]
    for x in range(0, w * 4, 8):
        r, g, b = row[x], row[x + 1], row[x + 2]
        if r * 3 + g * 6 + b > 1500:
            bright += 1
print(bright)
