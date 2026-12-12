#!/usr/bin/env python3
"""Counts the colored (saturated) pixels of a raw screen capture by hue, so an E2E can tell code
shown in syntax colors from code shown all in the text color (white or black, grey comments).
    adb exec-out screencap > shot.raw
    python3 tools/screen-colors.py shot.raw 0.18 0.80
prints "colored=<pixels> hues=<hue groups with enough pixels> buckets=[...]" for the rows from
18% to 80% of the height, past the line numbers on the left (the current one is in the accent).
Raw captures (no PNG) need no image library: a header of 12 or 16 bytes, then RGBA pixels.
"""
import struct
import sys


def main():
    data = open(sys.argv[1], 'rb').read()
    top = float(sys.argv[2]) if len(sys.argv) > 2 else 0.18
    bottom = float(sys.argv[3]) if len(sys.argv) > 3 else 0.80
    width, height = struct.unpack_from('<II', data, 0)
    header = len(data) - width * height * 4
    if header not in (12, 16):
        sys.exit('not a raw screencap: %d bytes for %dx%d' % (len(data), width, height))
    buckets = [0] * 12
    colored = 0
    # Every other pixel both ways: counts are a quarter of the pixels.
    for y in range(int(height * top), int(height * bottom), 2):
        row = header + y * width * 4
        for x in range(int(width * 0.12), width, 2):
            i = row + x * 4
            r, g, b = data[i], data[i + 1], data[i + 2]
            high = max(r, g, b)
            low = min(r, g, b)
            # Text, background, grey comments and the faint current-line tint are not colors.
            if high < 90 or high - low < 0.35 * high:
                continue
            span = high - low
            if high == r:
                hue = (60 * (g - b) / span) % 360
            elif high == g:
                hue = 60 * (b - r) / span + 120
            else:
                hue = 60 * (r - g) / span + 240
            buckets[int(hue // 30) % 12] += 1
            colored += 1
    hues = sum(1 for count in buckets if count >= 20)
    print('colored=%d hues=%d buckets=%s' % (colored, hues, buckets))


if __name__ == '__main__':
    main()
