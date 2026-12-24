#!/bin/sh
# Builds proot and its loader for one ABI:  build.sh CC READELF OUT_DIR
# CC is the NDK's clang for that ABI (or plain gcc, to try it on a Linux computer).
# Writes OUT_DIR/libom_proot.so and OUT_DIR/libom_proot_loader.so: named as libraries so Android
# installs them in nativeLibraryDir, the only place an app may run programs from.
set -eu
CC=$1 READELF=$2 OUT=$3
HERE=$(cd "$(dirname "$0")" && pwd)
SRC=$HERE/proot
mkdir -p "$OUT"
OBJ=$(mktemp -d)
trap 'rm -rf "$OBJ"' EXIT

cat > "$OBJ/build.h" <<'H'
#ifndef BUILD_H
#define BUILD_H
#define HAVE_PROCESS_VM
#define HAVE_SECCOMP_FILTER
#endif
H
FLAGS="-O2 -w -std=gnu11 -D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 -DOM_NO_LOADER_32BIT"
FLAGS="$FLAGS -DVERSION=\"5.1.107.105\" -DPROOT_UNBUNDLE_LOADER=\"/nonexistent\""
FLAGS="$FLAGS -I$OBJ -I$SRC -I$HERE/talloc"

arch() { "$CC" -E -dM -DNO_LIBC_HEADER -DOM_NO_LOADER_32BIT "$SRC/arch.h" | sed -n "s/^#define $1 //p"; }
links() { printf 'int main(void){return 0;}\n' | "$CC" -xc - "$1" -o "$OBJ/probe" >/dev/null 2>&1; }

# The loader: a tiny static program at a fixed address that maps the real one.
LOADER_FLAGS="-fPIC -ffreestanding -fno-stack-protector $(arch LOADER_ARCH_CFLAGS)"
"$CC" $FLAGS $LOADER_FLAGS -c "$SRC/loader/loader.c" -o "$OBJ/loader.o"
"$CC" $FLAGS $LOADER_FLAGS -c "$SRC/loader/assembly.S" -o "$OBJ/assembly.o"
LOADER_LD="-static -nostdlib -Wl,-Ttext=$(arch LOADER_ADDRESS),-z,noexecstack,--build-id=none"
if links -Wl,--rosegment; then LOADER_LD="$LOADER_LD -Wl,--rosegment"; fi
"$CC" -o "$OUT/libom_proot_loader.so" "$OBJ/loader.o" "$OBJ/assembly.o" $LOADER_LD

EXTRA=
if [ -n "$(arch HAS_POKEDATA_WORKAROUND)" ]; then
    symbol() { "$READELF" -sW "$OUT/libom_proot_loader.so" | awk -v n="$1" '$8 == n { print $2; exit }'; }
    offset=$((0x$(symbol pokedata_workaround) - 0x$(symbol _start)))
    printf '#include <unistd.h>\nconst ssize_t offset_to_pokedata_workaround=%s;\n' "$offset" > "$OBJ/loader-info.c"
    EXTRA=$OBJ/loader-info.c
fi

i=0
failed=0
for f in $(find "$SRC" -name '*.c' ! -path '*/loader/*' | sort) "$HERE/talloc/talloc.c" $EXTRA; do
    i=$((i + 1))
    # ashmem_memfd.c forgets string.h on Android.
    "$CC" $FLAGS -include string.h -fPIE -ffunction-sections -fdata-sections -c "$f" -o "$OBJ/$i.o" || failed=1
done
[ $failed = 0 ]
PAGES=
if links -Wl,-z,max-page-size=16384; then PAGES=-Wl,-z,max-page-size=16384; fi
"$CC" -pie -s -Wl,--gc-sections,-z,noexecstack $PAGES -o "$OUT/libom_proot.so" "$OBJ"/[0-9]*.o
