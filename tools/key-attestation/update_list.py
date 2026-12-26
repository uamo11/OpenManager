#!/usr/bin/env python3
"""Puts today's list of revoked keys of Google in RevokedData.java.

    python3 -I tools/key-attestation/update_list.py

It changes the code of the plugin, so afterwards: a new version of it, and its SHA-256 in OmPluginCode.kt.
"""
import datetime
import json
import pathlib
import re
import sys
import urllib.request

OUT = pathlib.Path(__file__).resolve().parent / "src/me/zhanghai/android/files/keyattestation/RevokedData.java"
DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"


def base36(number):
    text = ""
    while number:
        number, rest = divmod(number, 36)
        text = DIGITS[rest] + text
    return text


with urllib.request.urlopen("https://android.googleapis.com/attestation/status", timeout=60) as response:
    entries = json.load(response)["entries"]
groups = {}
for serial, entry in entries.items():
    if not re.fullmatch("[0-9a-fA-F]{1,64}", serial) or not re.fullmatch("[A-Z_]{1,40}", entry.get("reason", entry["status"])):
        sys.exit(f"Unknown entry: {serial} {entry}")
    # As in Revoked.key: those of 64 bits are in decimal.
    number = int(serial, 10 if re.fullmatch("[0-9]{17,20}", serial) else 16)
    groups.setdefault(entry.get("reason", entry["status"]), set()).add(number)
words = [word for reason, numbers in sorted(groups.items()) for word in ["=" + reason, *map(base36, sorted(numbers))]]
lines, line = [], ""
for word in words:
    if len(line) + len(word) > 140:
        lines.append(line)
        line = ""
    line += (" " if line else "") + word
lines.append(line)
OUT.write_text(f'''package me.zhanghai.android.files.keyattestation;

/** Written by update_list.py: the serial numbers in base 36, after the reason of each group. */
final class RevokedData {{
    static final String DATE = "{datetime.date.today()}";
    static final int COUNT = {sum(map(len, groups.values()))};
    static final String[] SERIALS = {{
''' + "".join(f'            "{line}",\n' for line in lines) + "    };\n}\n", encoding="ascii")
print({reason: len(numbers) for reason, numbers in groups.items()}, OUT.stat().st_size, "bytes")
