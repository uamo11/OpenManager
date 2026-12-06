#!/usr/bin/env python3
"""Archives for the native extractor E2E (tools/remote-terminal-e2e.sh): extract-fixtures.py OUT_DIR

small5000.zip     5,000 small files in 50 folders (syscall and storage-layer overhead)
small5000.tar.gz  the same files as a gzip tar (streaming path)
big.zip           one 320 MB file, half compressible (throughput, peak memory)
evil.zip          ../ names, an absolute name, symlinks leaving the folder, and one good file
cut.zip           small5000.zip cut in half (corrupt archive)
"""
import io
import os
import random
import sys
import tarfile
import zipfile

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
rnd = random.Random(7)


def small_files():
    for i in range(5000):
        body = (f"file {i}\n" + "".join(rnd.choice("abcdefghij \n") for _ in range(rnd.randint(800, 3800)))).encode()
        yield f"d{i % 50:02d}/f{i:04d}.txt", body


files = list(small_files())
with zipfile.ZipFile(os.path.join(out, "small5000.zip"), "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for name, body in files:
        z.writestr(name, body)

with tarfile.open(os.path.join(out, "small5000.tar.gz"), "w:gz", compresslevel=6) as t:
    for name, body in files:
        info = tarfile.TarInfo(name)
        info.size = len(body)
        info.mtime = 1_700_000_000
        t.addfile(info, io.BytesIO(body))

# 320 MB: 64 KB random blocks alternating with 64 KB of a repeated pattern (~2:1 with deflate).
block = 64 * 1024
with zipfile.ZipFile(os.path.join(out, "big.zip"), "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:
    info = zipfile.ZipInfo("big/payload.bin")
    info.compress_type = zipfile.ZIP_DEFLATED
    with z.open(info, "w", force_zip64=True) as w:
        pattern = (b"OpenManager-om-extract-" * 3000)[:block]
        for i in range(320 * 1024 * 1024 // block):
            w.write(rnd.randbytes(block) if i % 2 == 0 else pattern)

with zipfile.ZipFile(os.path.join(out, "evil.zip"), "w", zipfile.ZIP_DEFLATED) as z:
    for name in ["../../om_evil_up.txt", "/om_evil_abs.txt", "ok/../../../om_evil_mid.txt", "..\\..\\om_evil_win.txt"]:
        z.writestr(name, b"should never be written")
    for name, target in [("link_out", "../../../.."), ("link_abs", "/data/data")]:
        info = zipfile.ZipInfo(name)
        info.create_system = 3
        info.external_attr = (0o120777 << 16)
        z.writestr(info, target)
    z.writestr("good/readme.txt", b"the only file that belongs here")

data = open(os.path.join(out, "small5000.zip"), "rb").read()
open(os.path.join(out, "cut.zip"), "wb").write(data[: len(data) // 2])
for f in sorted(os.listdir(out)):
    print(f, os.path.getsize(os.path.join(out, f)))


# What `cd <out> && find . -type f -exec md5sum {} + | sort -k2 | md5sum` prints on the device for
# the extracted tree (first 12 hex digits), to check the extractors against the archive itself.
def tree_sum(entries):
    import hashlib
    lines = sorted(f"{hashlib.md5(b).hexdigest()}  ./{n}\n" for n, b in entries)
    lines.sort(key=lambda l: l.split("  ", 1)[1])
    return hashlib.md5("".join(lines).encode()).hexdigest()[:12]


print("tree small5000.zip", tree_sum(files))
print("tree small5000.tar.gz", tree_sum(files))
big = io.BytesIO()
with zipfile.ZipFile(os.path.join(out, "big.zip")) as z:
    big_entries = [(n, z.read(n)) for n in z.namelist()]
print("tree big.zip", tree_sum(big_entries))
