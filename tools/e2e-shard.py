#!/usr/bin/env python3
"""Splits tools/remote-terminal-e2e.sh into parts that run on separate emulators at once.

The checks are the same, only spread out: every part gets the script's set-up (install, start),
every helper function and global defined anywhere in the script, one run of consecutive sections,
and the final crash audit. Together the parts hold every section exactly once (checked here).

    python3 tools/e2e-shard.py tools/remote-terminal-e2e.sh 2 > /tmp/part2.sh
    python3 tools/e2e-shard.py tools/remote-terminal-e2e.sh --check
"""
import re
import sys

# The first section of each part, in order (part 1 starts at the first section). Balanced by
# the time each section took on the CI emulator (about 14 minutes each).
PART_STARTS = [
    None,
    '=== Bookmarks: add one, swipe up on the bottom bar',
    '=== File names: 2 lines by default',
]
FINAL = '=== Crash audit'

HEADER = re.compile(r'^log "=== ')
FUNC = re.compile(r'^[A-Za-z_][A-Za-z0-9_]*\(\) *\{')
GLOBAL = re.compile(r'^[A-Z][A-Z_0-9]*=')


def split(lines):
    headers = [i for i, l in enumerate(lines) if HEADER.match(l)]
    if not headers:
        sys.exit('no sections found')
    final = next((i for i in headers if FINAL in lines[i]), None)
    if final is None:
        sys.exit('no crash audit section')
    starts = [headers[0]]
    for title in PART_STARTS[1:]:
        found = [i for i in headers if title in lines[i]]
        if len(found) != 1:
            sys.exit('part start not found exactly once: ' + title)
        starts.append(found[0])
    if starts != sorted(starts) or starts[-1] >= final:
        sys.exit('part starts out of order')
    bounds = starts + [final]
    parts = [lines[bounds[k]:bounds[k + 1]] for k in range(len(starts))]
    return headers, headers[0], final, parts


def helpers(lines, first):
    """Every function and UPPER_CASE global defined after the set-up, in script order."""
    out = []
    i = first
    while i < len(lines):
        line = lines[i]
        if FUNC.match(line):
            if line.rstrip().endswith('}') and line.count('{') == line.count('}'):
                out.append(line)
            else:
                j = i + 1
                while j < len(lines) and lines[j].rstrip() != '}':
                    j += 1
                out.extend(lines[i:j + 1])
                i = j
        elif GLOBAL.match(line):
            out.append(line)
        i += 1
    return out


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    lines = open(sys.argv[1], encoding='utf-8').read().split('\n')
    headers, first, final, parts = split(lines)
    if sys.argv[2] == '--check':
        counted = sum(sum(1 for l in p if HEADER.match(l)) for p in parts) + 1
        if counted != len(headers):
            sys.exit('parts hold %d sections, the script has %d' % (counted, len(headers)))
        for k, p in enumerate(parts, 1):
            print('part %d: %d sections' % (k, sum(1 for l in p if HEADER.match(l))))
        return
    part = int(sys.argv[2])
    if not 1 <= part <= len(parts):
        sys.exit('part must be 1..%d' % len(parts))
    out = lines[:first]
    out.append('# ---- helpers and globals of the whole script (e2e-shard.py) ----')
    out.extend(helpers(lines, first))
    if part > 1:
        # Media the first part leaves on the device for later sections (the gallery and Ultra
        # RAM thumbnails list /sdcard/Movies): the same files, put there before this part.
        out.extend([
            'for f in om_4k_h264.mp4 om_1080p_hevc.mp4 om_gestures_720p.mp4 om_4k_av1.mp4; do',
            '    [ -f "/tmp/$f" ] && adb push "/tmp/$f" "/sdcard/Movies/$f" >/dev/null',
            'done',
            'for f in om_photo_12mp.jpg om_photo_small.jpg; do',
            '    [ -f "/tmp/$f" ] && adb push "/tmp/$f" "/sdcard/Pictures/$f" >/dev/null',
            'done',
        ])
    out.append('log "      E2E part %d of %d"' % (part, len(parts)))
    out.extend(parts[part - 1])
    out.extend(lines[final:])
    sys.stdout.write('\n'.join(out))


if __name__ == '__main__':
    main()
