<p align="center">
  <img src="art/launcher_icon.png" width="128" height="128" alt="OpenManager icon" />
</p>

<h1 align="center">OpenManager</h1>
<p align="center"><b>Dual-panel file manager and reverse engineering tools for Android</b></p>
<p align="center"><i>A free alternative to MT Manager: open source, no ads and no paid features</i></p>

<p align="center">
  <a href="https://github.com/uamo11/OpenManager/releases/latest"><img src="https://img.shields.io/github/v/release/uamo11/OpenManager?color=green&label=version" alt="Latest version" /></a>
  <a href="https://github.com/uamo11/OpenManager/actions/workflows/android.yml"><img src="https://github.com/uamo11/OpenManager/actions/workflows/android.yml/badge.svg" alt="CI status" /></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B%20(API%2023)-brightgreen.svg?logo=android" alt="Android 6.0 or later" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPLv3-blue.svg" alt="GPLv3 license" /></a>
  <a href="https://t.me/yOpenManager"><img src="https://img.shields.io/badge/Telegram-Channel-26A5E4.svg?logo=telegram&logoColor=white" alt="Telegram channel" /></a>
</p>

<p align="center">
  <a href="https://github.com/uamo11/OpenManager/releases/latest"><b>⬇️ Download</b></a> ·
  <a href="https://uamo11.github.io/OpenManager/"><b>🌐 Website</b></a> ·
  <a href="https://github.com/uamo11/OpenManager-Plugins"><b>🧩 Plugins</b></a> ·
  <a href="RELEASE_NOTES.md"><b>📝 Release notes (Spanish)</b></a><br>
  <b>English</b> · <a href="README.md">Español</a> · <a href="README_zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="https://uamo11.github.io/OpenManager/video/OpenManager-promo-en-16x9.mp4"><img src="art/promo-video-en.jpg" width="720" alt="OpenManager presentation video" /></a><br>
  ▶️ <a href="https://uamo11.github.io/OpenManager/video/OpenManager-promo-en-16x9.mp4"><b>Watch the video</b></a>
</p>

## Contents

- [Screenshots](#screenshots)
- [Install](#install)
- [Getting started](#getting-started)
- [Features](#features)
- [Plugins and themes](#plugins-and-themes)
- [Root and Shizuku: what needs what](#root-and-shizuku-what-needs-what)
- [Supported formats](#supported-formats)
- [Privacy](#privacy)
- [Build](#build)
- [Contribute](#contribute)
- [License](#license)

## Screenshots

<table align="center">
  <tr>
    <td align="center" width="25%"><img src="web/screenshots/01_home_dark.webp" alt="Dual panel" /><br><sub><b>Dual panel</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/12_drawer.webp" alt="Side menu" /><br><sub><b>Side menu</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/13_apk_dialog.webp" alt="APK information" /><br><sub><b>APK information</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/14_editor.webp" alt="Code editor" /><br><sub><b>Code editor</b></sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="web/screenshots/50_store.webp" alt="Plugin store" /><br><sub><b>Plugin store</b></sub></td>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/uamo11/OpenManager-Plugins/main/plugins/linux-ubuntu/screenshots/ubuntu-1-git.png" alt="Ubuntu in the terminal" /><br><sub><b>Ubuntu in the terminal</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/33_sqlite.webp" alt="SQLite editor" /><br><sub><b>SQLite editor</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/32_apps_bloatware.webp" alt="Bloatware" /><br><sub><b>Apps and bloatware</b></sub></td>
  </tr>
</table>

There are more on the [website](https://uamo11.github.io/OpenManager/).

## Install

**You need** Android 6.0 or later. Root is not required.

1. Download `OpenManager-vX.X.X-release.apk` from the [latest version](https://github.com/uamo11/OpenManager/releases/latest). The `debug` APK is only for development.
2. Open it and allow the installation if Android asks.
3. When the app opens, grant access to your files.

**Update:** in **Settings → Check for updates**, or with Obtainium:

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/uamo11/OpenManager"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="54" alt="Get it on Obtainium" /></a>

**Check the download** (optional): every version includes `SHA256SUMS.txt`.

```bash
sha256sum -c SHA256SUMS.txt --ignore-missing
```

## Getting started

| To… | Do this |
| :--- | :--- |
| Copy or move | Open the source in one panel and the destination in the other, select, and tap **Copy** or **Move** |
| Select | Swipe sideways over a file's icon; without lifting your finger, go up or down to select several |
| See everything you can do with a file | Press and hold it |
| Open the side menu | Swipe right on the bottom bar |
| Open the ⋮ menu | Swipe left on the bottom bar |
| Open the bookmarks | Swipe up on the bottom bar |
| Change the width of the panels | Drag the handle between them, above the bottom bar. One tap makes them equal again |
| Connect to a server | Side menu → **Connections** |
| Add features | Side menu → **Plugins & Themes** |

## Features

### 📁 Files
- Two independent panels, each with its own sorting, history and bookmarks.
- Search with wildcards and regular expressions, search for text inside files, and a duplicate finder.
- Batch rename, file compare, split and merge, symbolic links, permissions and checksums.
- Optional recycle bin, a gallery view for each folder, and your files offered to other apps in Android's picker.

### 🗜️ Archives
- Enter a ZIP or an APK like a folder: copy, create, edit and delete inside it, also in an archive that is inside another one.
- Parallel extraction with our own Rust engine, which blocks path traversal (*Zip Slip*).
- Password and compression level when you create a ZIP.
- Extracts partitions from `payload.bin`, also inside the ZIP of an OTA.

### 📦 APK
- Full information, signature and certificates, and installation of normal and split APKs.
- **AntiSplit**: merges a split APK into a single one.
- **Quick edit** of the name, package, version and icon without recompiling.
- V1, V2 and V3 **signing**, zipalign and key creation (JKS, BKS, PK8).
- **Apktool** on the phone to decompile and recompile.

### 🛠️ DEX, Java and resources
- DEX editor for several `classes.dex` at once: packages, classes, methods, strings, deep search and Smali editing.
- Decompiles APK, DEX, JAR and `.class` files to Java (with the Java tools plugin, downloaded the first time; Android 7 or later).
- Edits the bytecode of a `.class`, also inside a JAR, and converts between JAR and DEX (JAR to DEX needs Android 8 or later).
- Editor for `resources.arsc`, with a translation mode and dictionaries, and for binary XML such as `AndroidManifest.xml`.
- Hex editor with a data inspector, and class-by-class compare of DEX and APK files.

### 📝 Code editor
- Colors for 39 languages and formats, suggestions from the language and from the words of the file, and find and replace with regular expressions.
- Several open files, huge files read in parts, and encoding detection.
- Your own colors and font, and a `.bak` copy when saving.

### 💻 Terminal
- A terminal with extra keys, several sessions, and root if you have it.
- **SSH** with keys, tunnels and automatic reconnection, and **Telnet**. The server's files open over SFTP on the same connection.
- Python 3 and our own tools (`grep`, `find`, `tar`, `zstd`, `xxd`…) included, with nothing to install.
- With the [plugins](#plugins-and-themes), Alpine or Ubuntu with git and thousands more programs.

### 🌐 Network and connections
- **SFTP, FTP, SMB and WebDAV** as if they were folders. Videos play while they load.
- **Access from the browser** of a PC on the same Wi-Fi, protected with a code.
- **Share by link or QR** only the files you choose, with nothing to install on the other side.
- **FTP server** with a QR code and temporary credentials.
- **ADB and fastboot over USB**: control another phone with an OTG cable, without a PC.

### 📱 Apps
- Extract the APK, see its components and manifest, and manage permissions.
- **Bloatware** rated by risk with the UAD-ng list.
- **App backups** with data and permissions (root): restored even when the app is no longer installed, ROM-Shifter ones too.
- **Detections**: trackers inside your apps, identity permissions, and folders left behind by uninstalled apps.
- **Running apps** with their real memory use and what is heating up the phone.

### 🎬 Watch, read and listen
- Video up to 4K with AV1, playlists, and a working seek bar also in videos without an index.
- Photos, and music in the background.
- PDF, EPUB, FB2, Word, HTML and MHTML, with read aloud for books, PDF, text and web pages.
- **SQLite** databases: edit cells, rows and tables, and run SQL.

### 🔒 Vault
- Videos encrypted with XChaCha20-Poly1305 and a key derived with Argon2id. It opens with a password, a PIN or your fingerprint.
- It is not in any menu: to set it up, press and hold **About** in Settings for 7 seconds.
- **If you forget the password, there is no way to recover the videos.**

### 🛡️ Protection
- **Dead Man and DFRoot** warn or block before a mass deletion or a write to a system partition, also from the terminal and from scripts.
- **Protected run**: runs a binary or a script under watch in a private folder, with or without internet, and a traffic light tells you what it tried to do.

> [!WARNING]
> These protections reduce the risk, but none of them removes it. Make a backup before you modify the system.

### 🎨 Look
- Light, dark, AMOLED and Material 3 color themes, a background picture and 8 icon styles.
- **Ultra RAM** for phones with little memory.
- In English, Spanish, Simplified Chinese, Russian, Brazilian Portuguese, Indonesian and Vietnamese. Other languages are partly translated.

## Plugins and themes

**Python Runner** and **Text Translator** come with the app, with their settings in **Settings → Plugins**. Install the others from **side menu → Plugins & Themes → Store**. Before installing you see the permissions and, if the plugin brings a program, how much it downloads and takes up. Every package is checked against its SHA-256.

| Plugin | What it adds | Commands |
| :--- | :--- | :--- |
| **Linux (Alpine)** | A very small Linux with bash, git, ssh and `apk` | `linux`, `bash`, `git`, `ssh`, `apk`… |
| **Linux (Ubuntu)** | Ubuntu 26.04 LTS with `apt`. It only sees its own folder unless you give it more access | `ubuntu` |
| **Pip (uv)** | Full Python with its packages | `python3`, `pip`, `uv` |
| **Text from Images (OCR)** | Gets the text of photos and scanned PDFs, or makes a PDF with text | `ocr`, `tesseract` |
| **Document Converter** | `.doc`, `.docx`, `.odt`, `.rtf`, `.xls` and `.xlsx` to PDF, Word, Excel, web page or text | `document` |
| **FFmpeg** | Converts, compresses and cuts video and sound | `media`, `ffmpeg`, `ffprobe` |
| **yt-dlp** | Downloads videos and music into the folder you choose | `download`, `yt-dlp` |
| **Cloud Drives (rclone)** | Dropbox, OneDrive, Google Drive, MEGA, pCloud, Box and Yandex Disk, as folders of the app | `rclone` |
| **Offline Voices** | More than 160 offline voices for the reader and for the whole phone | |
| **Il2Cpp Dumper (Rodroid)** | Classes, fields and methods of games made with Unity | `il2cpp` |
| **Lua 5.4** | `.lua` scripts and Lua's console | `lua`, `luac` |
| **Key Attestation Checker** | Bootloader, security level and certificates of the phone's chip | |
| **Run Python** | Runs a `.py` from the file list | |
| **Translator** | Translates the text you select in the editor, for free or with your own API | |
| **NetVex** | Checks which proxies work and how fast | |
| **OpenCode, Antigravity and Claude Code** | Coding assistants in the terminal | `opencode`, `agy`, `claude` |
| **Cyber Emerald** | A full theme with its icons | |

The ones that bring a program work **without root and without Termux**, on 64-bit phones.

**The verified badge** marks what [our repository](https://github.com/uamo11/OpenManager-Plugins) publishes. In the **Repos** tab you can add other people's: install only from those you trust.

Want to make one? The format is in [OpenManager-Plugins](https://github.com/uamo11/OpenManager-Plugins).

## Root and Shizuku: what needs what

| | No special access | Shizuku | Root |
| :--- | :---: | :---: | :---: |
| Files, archives, editors, APK, network and plugins | ✅ | ✅ | ✅ |
| `Android/data` and `Android/obb` | Up to Android 10 | ✅ | ✅ |
| Remove bloatware and manage other apps' permissions | ❌ | ✅ | ✅ |
| `/data`, `/system` and the rest of the system | ❌ | ❌ | ✅ |
| Backup of apps with their data | ❌ | ❌ | ✅ |

It works with Magisk, KernelSU, KernelSU Next and APatch. [Shizuku](https://shizuku.rikka.app/) gives ADB permissions without root.

## Supported formats

| Type | Formats |
| :--- | :--- |
| Archives (open and extract) | ZIP, 7z, RAR, TAR, GZ, BZ2, XZ, ZST, ISO, CAB |
| Archives (create) | ZIP, 7z, TAR.XZ |
| Android | APK, APKS, XAPK, APKM, DEX, ARSC, binary XML, `payload.bin` |
| Java | JAR, `.class` |
| Documents and books | PDF, EPUB, FB2, DOCX, DOC, RTF, HTML, MHTML, Markdown, TXT |
| Other | SQLite, TTF and OTF fonts, ELF and PE binaries |

## Privacy

- **No ads, no telemetry and no accounts.**
- The app only uses the internet for what you open or turn on: checking for updates on GitHub (you can turn it off), the plugin store, online translation and the servers you add.
- Online translation sends the text you translate to the service you choose.
- Programs that you install with a plugin connect on their own and have their own terms.

## Build

**You need** Linux or macOS with:
- JDK 21.
- Android SDK with platform 37. Gradle installs the NDK if it is missing.
- [Rust](https://rustup.rs) with `cargo` and `rustup`: the native engine is built together with the app.

```bash
git clone https://github.com/uamo11/OpenManager.git
cd OpenManager
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit tests
```

To sign with your own key, copy `signing.properties.example` to `signing.properties` and fill it in before `./gradlew assembleRelease`.

<details>
<summary><b>How the code is organized</b></summary>

| Folder | Content |
| :--- | :--- |
| `app/src/main/java/…/filelist` | The explorer, its panels and the actions on files |
| `app/src/main/java/…/provider` | File systems: local, root, archives, SFTP, FTP, SMB and WebDAV |
| `app/src/main/java/…/viewer` | Editors and viewers: text, DEX, ARSC, hex, SQLite, PDF, video… |
| `app/src/main/java/…/terminal` | Terminal, SSH, Telnet and protected run |
| `app/src/main/java/…/extensions`, `linux` | Store, plugins, themes and the plugins' programs |
| `app/src/main/java/…/appmanager` | Apps, bloatware, backups and detections |
| `app/src/main/java/…/vault` | Vault |
| `native/om-extract` | Rust core: extraction, folder walking and binary XML |
| `native/om-vault` | Encryption of the Vault (Rust) |
| `native/om-sentinel` | The watcher of protected run (Rust) |
| `native/om-box`, `om-py`, `om-proot` | Terminal tools, Python, and Linux without root |
| `tools` | End-to-end tests on the emulator |
| `web` | The [website](https://uamo11.github.io/OpenManager/) |

</details>

Every change is tested on GitHub Actions: unit tests and real use of the app on an Android emulator, with screenshots.

## Contribute

- 🐛 **Something fails?** [Open a report](https://github.com/uamo11/OpenManager/issues/new/choose) with the steps, the version and the log.
- 💡 **Have an idea?** Look first at the [most voted requests](https://github.com/uamo11/OpenManager/issues?q=is%3Aissue+is%3Aopen+label%3Aenhancement+sort%3Areactions-%2B1-desc) and vote with 👍: the most voted ones come first.
- 🔧 **Code?** Fork the repository, create a branch and open a pull request. New texts of the app go in all 7 languages: a test checks it.
- 💬 **Questions?** Write on [Telegram](https://t.me/yOpenManager).

## License

OpenManager is free software under the [GNU GPL v3](LICENSE) or later.

```text
Copyright (C) 2018-2026 Hai Zhang, uamo11 and contributors
```
