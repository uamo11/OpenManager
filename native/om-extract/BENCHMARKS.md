# om-extract: benchmarks y pruebas de estrés

Comparación del extractor nativo (om-extract, Rust) con el anterior de OpenManager (libarchive
vía JNI, recorriendo el archivo entrada por entrada en Kotlin) y con herramientas de referencia.

## Escenarios

Los genera `tools/extract-fixtures.py`:

| Archivo | Contenido | Qué mide |
|---|---|---|
| `small5000.zip` | 5.000 archivos de 1–4 KB en 50 carpetas, deflate | coste por archivo: syscalls, mkdir, capa FUSE |
| `small5000.tar.gz` | los mismos, en tar.gz | ruta streaming |
| `big.zip` | un archivo de 320 MB, mitad aleatorio y mitad repetitivo (~2:1) | throughput (MB/s) y pico de RAM |
| `evil.zip` | `../../x`, `/x`, `a/../../../x`, `..\..\x`, symlinks a `../../../..` y `/data/data`, y un archivo bueno | anti Zip Slip |
| `cut.zip` | `small5000.zip` cortado a la mitad | archivo corrupto/truncado |

## Linux (antes de llegar a Android)

Máquina de desarrollo: 1 núcleo y 1 GB de RAM. Con un solo núcleo no se ve la ganancia del pool
paralelo, solo la del motor. El pico de RAM es el RSS máximo del proceso (`/usr/bin/time -f %M`).

| Escenario | om-extract | Referencia | |
|---|---|---|---|
| 5.000 archivos (zip) | **0,99 s**, 5,9 MB | Python `zipfile` (zlib de C): 1,84 s, 16 MB | 1,9× |
| 5.000 archivos (tar.gz) | **0,67 s**, 4,2 MB | GNU tar: 0,73 s, 2,7 MB | 1,1× |
| 320 MB (zip) | **2,92 s ≈ 110 MB/s**, 3,7 MB | Python `zipfile`: 6,19 s ≈ 52 MB/s, 13 MB | 2,1× |

El contenido extraído es idéntico (md5 de `big/payload.bin`: `f8de1e4cc37a…` en ambos). La RAM no
crece con el tamaño del archivo: los datos pasan por búferes de 256 KB (ZIP) y 512 KB de lectura
anticipada (formatos de flujo).

## Android (emulador de CI, API 29, x86_64)

La sección «Native extractor» de `tools/remote-terminal-e2e.sh` ejecuta cada escenario dos veces
sobre `/sdcard`: con «Extracción rápida (nativa)» activada (después) y desactivada (antes, el
extractor clásico). En cada caso compara el tiempo del trabajo (log `OMExtract … ms=`), el pico de
VmRSS de la app mientras extrae y el md5 de todos los archivos de las dos salidas. Los resultados
quedan en `extract_bench.txt` del artefacto de la E2E.

Resultados del emulador de CI (2 núcleos, API 29, `/sdcard`):

| Escenario | om-extract (después) | Extractor clásico (antes) | Mejora |
|---|---|---|---|
| 5.000 archivos (zip) | **0,21 s**, +8,7 MB de RAM | más de 120 s (se cortó con 1.686 archivos) | más de 560× |
| 5.000 archivos (tar.gz) | **0,31 s**, +6,8 MB | más de 120 s (se cortó con 1.437 archivos) | más de 390× |
| 320 MB (zip) | **0,48 s ≈ 660 MB/s**, +3,8 MB | 4,03 s ≈ 80 MB/s, +4,4 MB | 8,3× |

En los tres casos, el md5 de todos los archivos extraídos por om-extract coincide con el que
calcula el host desde el propio archivo (`tools/extract-fixtures.py`, `tree …`). El extractor
clásico vuelve a abrir el archivo para cada entrada, por eso con miles de archivos pequeños el
coste crece con el número de entradas.

Modo root en el mismo emulador (Android 10 usa sdcardfs, no FUSE): 5.000 archivos en 323 ms por
`/sdcard` y 300 ms como root en `/data/media`, con propietario `media_rw` (1023:1023) y etiqueta
`media_rw_data_file` iguales a los de la carpeta, visibles desde `/sdcard` y legibles por la app.
En teléfonos con Android 11 o superior (FUSE) la diferencia debería ser mayor; falta medirlo en un
dispositivo real.

## Pruebas de seguridad y estabilidad

`cargo test` (Linux) en `tests/extract.rs` y `tests/cancel.rs`:

- **Zip Slip**: `../../evil.txt`, `/abs.txt`, `ok/../../../up.txt` y `..\..\win.txt` se rechazan y
  solo se escribe `good/file.txt`; fuera del destino no aparece nada.
- **Symlinks**: se rechaza un enlace absoluto o que sale con `..`. Se elimina después de crearlo un
  enlace que solo escapa a través de otro enlace (`chain -> s1/s2/../..` con `sub/s2 -> ..`). Un
  archivo nunca se escribe a través de un enlace del archivo: los enlaces se crean al final y los
  archivos se abren con `O_NOFOLLOW`.
- **Corruptos**: un ZIP cortado a la mitad, un byte cambiado (falla el CRC), un tar.gz truncado y
  basura con extensión `.zip` devuelven error (`Corrupt` / `Unsupported`) sin pánico.
- **Cancelación**: se cancela a mitad de 40 archivos de 3 MB con 1 y 4 hilos. Devuelve `Cancelled`,
  borra la carpeta a medio hacer y deja el número de descriptores en `/proc/self/fd` igual que antes.
- **Espacio libre**: un ZIP cuyo directorio central declara unos 8 TB falla con `NoSpace` antes de
  crear nada.
- **Contraseñas**: AES-256 sin contraseña da `PasswordRequired` (sin crear nada) y con contraseña
  incorrecta `WrongPassword`. Con la correcta se extrae.
- **Formatos**: ida y vuelta de zip (1 y 4 hilos), tar, tar.gz, tar.bz2, tar.xz, tar.zst y 7z.

En el emulador, la E2E repite lo mismo dentro de la app: `evil.zip` (nada fuera de la carpeta,
`unsafe≥4`), `cut.zip` (código 4, sin cierre de la app) y cancelar con el botón del diálogo a
mitad de los 320 MB. Esta última comprueba que la carpeta desaparece y que la app no tiene ningún
descriptor abierto sobre `om_x` (`/proc/<pid>/fd`).

## Modo root (FUSE)

Desde Android 11, `/storage/emulated/<u>` es una capa FUSE sobre `/data/media/<u>` y cada
operación de archivo da un viaje de ida y vuelta al proceso de MediaProvider. Con root, la app
ejecuta el mismo motor (`libomextractbin.so`, un lanzador que carga `libomextract.so`) sobre
`/data/media/<u>`. Después, `--owner-like <carpeta>` copia a cada entrada nueva el propietario, el
grupo, el modo y la etiqueta SELinux de la carpeta donde se extrajo, y la app pide un único
escaneo multimedia de la carpeta nueva. Si root no puede escribir allí, se repite sin root.

La E2E lo mide con 5.000 archivos (por `/sdcard` frente a root en `/data/media`). También
comprueba propietario y etiqueta, que se vean los 5.000 archivos desde `/sdcard` y que la app pueda
leerlos. El emulador de CI es Android 10 (sdcardfs, no FUSE): ahí la diferencia es menor que en
un teléfono con Android 11–16.
