#!/usr/bin/env python3
"""Turns ART's dumped profile (classes and methods the app ran) into baseline-prof.txt rules.

Usage: baseline-profile-filter.py <dump.prof.txt>... > app/src/main/baseline-prof.txt
Keeps the app, AndroidX, Material, Kotlin, coroutines and the libraries the first screens use, with
ART's own flags (H hot, S run at start-up, P run after it).
"""
import re
import sys

KEEP = ("Lme/zhanghai/", "Landroidx/", "Lcom/google/android/material/", "Lkotlin/", "Lkotlinx/coroutines/",
        "Lio/github/rosemoe/", "Lcoil", "Lokio/")
out = set()
for path in sys.argv[1:]:
    for line in open(path, encoding="utf-8", errors="replace"):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        m = re.match(r"^([HSP]*)(L[^;]+;)(->.*)?$", line)
        if not m:
            continue
        cls = m.group(2)
        if not cls.startswith(KEEP):
            continue
        if m.group(3):
            if m.group(1):
                out.add(m.group(1) + cls + m.group(3))
        else:
            out.add(cls)
for l in sorted(out):
    print(l)
