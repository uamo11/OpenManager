#!/usr/bin/env bash
# Regenerates web/icons/features.svg, the website's feature icons, from the app's 3D drawables.
cd "$(dirname "$0")/../.." && python3 tools/icons/vd2svg.py web/icons/features.svg \
    i-folder=file3d_directory_icon i-image=file3d_image_icon i-pdf=file3d_pdf_icon \
    i-editor=ui3d_texteditor i-archive=file3d_archive_icon i-video=file3d_video_icon \
    i-dex=file3d_dex_icon i-apk=file3d_apk_icon i-db=file3d_database_icon \
    i-root=ui3d_root i-elf=file3d_elf_icon i-apps=ui3d_installedapps \
    i-running=ui3d_runningapps i-ram=ui3d_internal i-terminal=ui3d_terminal i-pc=ui3d_connections
