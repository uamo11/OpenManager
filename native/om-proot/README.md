# om-proot

[PRoot](https://github.com/termux/proot) as maintained by Termux, tag `v5.1.107.105`, and
[talloc](https://talloc.samba.org) 2.6.0, which it needs. They run the Linux tools that plugins
install (opencode, uv, Claude Code...) without root and without Termux.

- `proot/`: its `src/` folder as published, licensed GPL-2.0-or-later (`COPYING`). Three changes:
  - `arch.h` leaves out the 32-bit loader when `OM_NO_LOADER_32BIT` is defined, because every tool
    is 64-bit.
  - `tracee/event.c`: on kernels older than 4.8, which evaluate seccomp before the sysenter stop,
    PRoot stopped with an assertion at the first syscall after a `clone()`.
  - `syscall/seccomp.c` and `syscall/exit.c`: PRoot answers `getrandom()` where the kernel does not
    have it (older than 3.17); git needs it.
- `talloc/`: `talloc.c` and `talloc.h` as published, LGPL-3.0-or-later. `replace.h` is ours and
  stands in for Samba's portability library.
- Built for Android 7 (API 24) or later: it needs `getifaddrs()`.
- `build.sh`: builds `libom_proot.so` and `libom_proot_loader.so` for one ABI with a single compiler
  call per file. `./build.sh gcc readelf /tmp/out` works on any Linux computer.

The names end in `.so` because Android 10+ only lets an app run programs from its
`nativeLibraryDir`, and only files called `lib*.so` are installed there.
