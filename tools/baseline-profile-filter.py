#!/usr/bin/env python3
"""Turns ART's dumped profile (classes and methods the app ran) into baseline-prof.txt rules.

Usage: baseline-profile-filter.py <dump.prof.txt>... > app/src/main/baseline-prof.txt
Keeps the app, AndroidX, Material, Kotlin and coroutines; every method marked HSP (hot, startup,
post-startup), since a cold start is what the profile is for.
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
            out.add("HSP" + cls + m.group(3))
        else:
            out.add(cls)
for l in sorted(out):
    print(l)
