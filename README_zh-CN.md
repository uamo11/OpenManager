<p align="center">
  <img src="art/launcher_icon.png" width="128" height="128" alt="OpenManager 图标" />
</p>

<h1 align="center">OpenManager</h1>
<p align="center"><b>Android 双面板文件管理器与逆向工程工具</b></p>
<p align="center"><i>MT 管理器的自由替代品：开源、无广告、没有付费功能</i></p>

<p align="center">
  <a href="https://github.com/uamo11/OpenManager/releases/latest"><img src="https://img.shields.io/github/v/release/uamo11/OpenManager?color=green&label=%E7%89%88%E6%9C%AC" alt="最新版本" /></a>
  <a href="https://github.com/uamo11/OpenManager/actions/workflows/android.yml"><img src="https://github.com/uamo11/OpenManager/actions/workflows/android.yml/badge.svg" alt="CI 状态" /></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B%20(API%2023)-brightgreen.svg?logo=android" alt="Android 6.0 或更高版本" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/许可证-GPLv3-blue.svg" alt="GPLv3 许可证" /></a>
  <a href="https://t.me/yOpenManager"><img src="https://img.shields.io/badge/Telegram-频道-26A5E4.svg?logo=telegram&logoColor=white" alt="Telegram 频道" /></a>
</p>

<p align="center">
  <a href="https://github.com/uamo11/OpenManager/releases/latest"><b>⬇️ 下载</b></a> ·
  <a href="https://uamo11.github.io/OpenManager/"><b>🌐 官方网站</b></a> ·
  <a href="https://github.com/uamo11/OpenManager-Plugins"><b>🧩 插件</b></a> ·
  <a href="RELEASE_NOTES.md"><b>📝 更新日志（西班牙语）</b></a><br>
  <a href="README_en.md">English</a> · <a href="README.md">Español</a> · <b>简体中文</b>
</p>

<p align="center">
  <a href="https://uamo11.github.io/OpenManager/video/OpenManager-promo-en-16x9.mp4"><img src="art/promo-video-en.jpg" width="720" alt="OpenManager 介绍视频" /></a><br>
  ▶️ <a href="https://uamo11.github.io/OpenManager/video/OpenManager-promo-en-16x9.mp4"><b>观看视频</b></a>（英语）
</p>

## 目录

- [截图](#截图)
- [安装](#安装)
- [快速上手](#快速上手)
- [功能](#功能)
- [插件与主题](#插件与主题)
- [Root 与 Shizuku：各功能的要求](#root-与-shizuku各功能的要求)
- [支持的格式](#支持的格式)
- [隐私](#隐私)
- [编译](#编译)
- [参与贡献](#参与贡献)
- [许可证](#许可证)

## 截图

<table align="center">
  <tr>
    <td align="center" width="25%"><img src="web/screenshots/01_home_dark.webp" alt="双面板" /><br><sub><b>双面板</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/20_lang_zh.webp" alt="侧边菜单" /><br><sub><b>侧边菜单</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/13_apk_dialog.webp" alt="APK 信息" /><br><sub><b>APK 信息</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/14_editor.webp" alt="代码编辑器" /><br><sub><b>代码编辑器</b></sub></td>
  </tr>
  <tr>
    <td align="center" width="25%"><img src="web/screenshots/50_store.webp" alt="插件商店" /><br><sub><b>插件商店</b></sub></td>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/uamo11/OpenManager-Plugins/main/plugins/linux-ubuntu/screenshots/ubuntu-1-git.png" alt="终端里的 Ubuntu" /><br><sub><b>终端里的 Ubuntu</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/33_sqlite.webp" alt="SQLite 编辑器" /><br><sub><b>SQLite 编辑器</b></sub></td>
    <td align="center" width="25%"><img src="web/screenshots/32_apps_bloatware.webp" alt="预装软件" /><br><sub><b>应用与预装软件</b></sub></td>
  </tr>
</table>

更多截图请见[官方网站](https://uamo11.github.io/OpenManager/)。

## 安装

**需要** Android 6.0 或更高版本，无需 Root。

1. 从[最新版本](https://github.com/uamo11/OpenManager/releases/latest)下载 `OpenManager-vX.X.X-release.apk`。`debug` APK 仅供开发使用。
2. 打开它；如果 Android 询问，请允许安装。
3. 打开应用后，授予文件访问权限。

**更新：**在**设置 → 检查更新**中进行，或使用 Obtainium：

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/uamo11/OpenManager"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="54" alt="通过 Obtainium 获取" /></a>

**校验下载文件**（可选）：每个版本都附带 `SHA256SUMS.txt`。

```bash
sha256sum -c SHA256SUMS.txt --ignore-missing
```

## 快速上手

| 想要… | 这样做 |
| :--- | :--- |
| 复制或移动 | 在一个面板打开来源，在另一个面板打开目标，选中文件后点按**复制**或**移动** |
| 选择文件 | 在文件图标上横向滑动；手指不抬起，继续上下移动可选择多个 |
| 查看文件的所有操作 | 长按文件 |
| 打开侧边菜单 | 在底栏上向右滑动 |
| 打开 ⋮ 菜单 | 在底栏上向左滑动 |
| 打开书签 | 在底栏上向上滑动 |
| 调整面板宽度 | 拖动两个面板之间、底栏上方的手柄；点按一次即恢复等宽 |
| 连接服务器 | 侧边菜单 → **连接** |
| 添加功能 | 侧边菜单 → **插件与主题** |

## 功能

### 📁 文件
- 两个独立面板，各有自己的排序、历史记录和书签。
- 支持通配符和正则表达式搜索、文件内文本搜索以及重复文件查找。
- 批量重命名、文件比较、分割与合并、符号链接、权限和校验和。
- 可选的回收站、按文件夹设置的图库视图；其他应用可通过 Android 文件选择器打开你的文件。

### 🗜️ 压缩包
- 像文件夹一样进入 ZIP 或 APK：在其中复制、新建、编辑和删除，压缩包里的压缩包也可以。
- 自研 Rust 引擎并行解压，并拦截路径穿越（*Zip Slip*）。
- 创建 ZIP 时可设置密码和压缩级别。
- 从 `payload.bin` 提取分区，也支持直接读取 OTA 的 ZIP。

### 📦 APK
- 完整信息、签名与证书；安装普通 APK 和拆分 APK。
- **AntiSplit**：把拆分 APK 合并为一个。
- **快速编辑**名称、包名、版本和图标，无需重新编译。
- V1、V2、V3 **签名**，zipalign，创建密钥（JKS、BKS、PK8）。
- 在手机上用 **Apktool** 反编译和回编译。

### 🛠️ DEX、Java 与资源
- DEX 编辑器可同时打开多个 `classes.dex`：包、类、方法、字符串、深度搜索和 Smali 编辑。
- 将 APK、DEX、JAR 和 `.class` 反编译为 Java（使用 Java tools 插件，首次使用时下载；需 Android 7 或更高版本）。
- 编辑 `.class` 的字节码（包括 JAR 内的），并在 JAR 与 DEX 之间转换（JAR 转 DEX 需要 Android 8 或更高版本）。
- `resources.arsc` 编辑器带翻译模式和词典；也可编辑 `AndroidManifest.xml` 等二进制 XML。
- 带数据检查器的十六进制编辑器；按类比较 DEX 和 APK。

### 📝 代码编辑器
- 39 种语言和格式的语法高亮、根据语言和文件内单词的输入建议、正则查找与替换。
- 同时打开多个文件，超大文件分段读取，自动识别编码。
- 自定义颜色和字体，保存时生成 `.bak` 备份。

### 💻 终端
- 带扩展按键和多个会话的终端；如有 Root 也可使用。
- **SSH** 支持密钥、隧道和自动重连；另有 **Telnet**。服务器文件通过同一连接以 SFTP 打开。
- 内置 Python 3 和自带工具（`grep`、`find`、`tar`、`zstd`、`xxd`…），无需安装。
- 借助[插件](#插件与主题)，可使用带 git 和数千个程序的 Alpine 或 Ubuntu。

### 🌐 网络与连接
- **SFTP、FTP、SMB 和 WebDAV** 像文件夹一样使用，视频可边加载边播放。
- 同一 Wi-Fi 下的电脑可**通过浏览器访问**，由访问码保护。
- **通过链接或二维码分享**：只分享你选择的文件，对方无需安装任何应用。
- **FTP 服务器**，支持二维码和临时凭据。
- **USB 上的 ADB 与 fastboot**：用 OTG 线控制另一部手机，无需电脑。

### 📱 应用
- 提取 APK、查看组件和清单、管理权限。
- 使用 UAD-ng 列表按风险分级的**预装软件**清理。
- **应用备份**，包含数据和权限（需 Root）：应用已卸载也能恢复，还支持 ROM-Shifter 的备份。
- **检测**：应用内的跟踪器、身份相关权限以及已卸载应用的残留文件夹。
- **正在运行的应用**：真实内存占用以及手机发热的原因。

### 🎬 观看、阅读与收听
- 最高 4K 的视频（含 AV1）、播放列表；没有索引的视频也能拖动进度条。
- 查看照片，后台播放音乐。
- PDF、EPUB、FB2、Word、HTML 和 MHTML；图书、PDF、文本和网页可朗读。
- **SQLite** 数据库：编辑单元格、行和表，并执行 SQL。

### 🔒 保险库
- 视频使用 XChaCha20-Poly1305 加密，密钥由 Argon2id 派生。可用密码、PIN 或指纹打开。
- 它不出现在任何菜单中：在设置里长按**关于** 7 秒即可进行配置。
- **如果忘记密码，视频将无法恢复。**

### 🛡️ 防护
- **Dead Man 与 DFRoot** 会在大量删除或写入系统分区之前发出警告或直接拦截，终端和脚本中同样有效。
- **受保护运行**：在私有文件夹中监控运行二进制文件或脚本，可选择是否联网，结束后用红绿灯告诉你它试图做什么。

> [!WARNING]
> 这些防护能降低风险，但不能完全消除风险。修改系统之前请先备份。

### 🎨 外观
- 浅色、深色、AMOLED 和 Material 3 配色主题，背景图片和 8 种图标风格。
- 面向小内存手机的 **Ultra RAM** 模式。
- 支持简体中文、英语、西班牙语、俄语、巴西葡萄牙语、印尼语和越南语；其他语言仅部分翻译。

## 插件与主题

**Python Runner** 和 **Text Translator** 已随应用内置，可在**设置 → 插件**中调整。其他插件：在**侧边菜单 → 插件与主题 → 商店**中安装。安装前会显示权限；如果插件附带程序，还会显示下载大小和占用空间。每个安装包都会用 SHA-256 校验。

| 插件 | 作用 | 命令 |
| :--- | :--- | :--- |
| **Linux (Alpine)** | 非常小巧的 Linux，带 bash、git、ssh 和 `apk` | `linux`、`bash`、`git`、`ssh`、`apk`… |
| **Linux (Ubuntu)** | 带 `apt` 的 Ubuntu 26.04 LTS。除非你授予更多访问权限，否则只能看到自己的文件夹 | `ubuntu` |
| **Pip (uv)** | 完整的 Python 及其软件包 | `python3`、`pip`、`uv` |
| **Text from Images (OCR)** | 识别照片和扫描 PDF 中的文字，或生成可搜索的 PDF | `ocr`、`tesseract` |
| **Document Converter** | 将 `.doc`、`.docx`、`.odt`、`.rtf`、`.xls`、`.xlsx` 转换为 PDF、Word、Excel、网页或文本 | `document` |
| **FFmpeg** | 转换、压缩和剪辑视频与音频 | `media`、`ffmpeg`、`ffprobe` |
| **yt-dlp** | 将视频和音乐下载到你选择的文件夹 | `download`、`yt-dlp` |
| **Cloud Drives (rclone)** | 将 Dropbox、OneDrive、Google Drive、MEGA、pCloud、Box 和 Yandex Disk 作为应用内的文件夹 | `rclone` |
| **Offline Voices** | 160 多种离线语音，可用于阅读器和整部手机 | |
| **Il2Cpp Dumper (Rodroid)** | 查看 Unity 游戏的类、字段和方法 | `il2cpp` |
| **Lua 5.4** | 运行 `.lua` 脚本和 Lua 控制台 | `lua`, `luac` |
| **Key Attestation Checker** | 查看手机安全芯片的 Bootloader 状态、安全级别和证书 | |
| **Run Python** | 从文件列表运行 `.py` | |
| **翻译** | 翻译编辑器中选中的文本，可免费使用或使用自己的 API | |
| **NetVex** | 检测哪些代理可用及其速度 | |
| **OpenCode、Antigravity 和 Claude Code** | 终端里的编程助手 | `opencode`、`agy`、`claude` |
| **Cyber Emerald** | 带图标的完整主题 | |

附带程序的插件**无需 Root，也无需 Termux**，适用于 64 位手机。

**已验证标志**表示内容由[我们的仓库](https://github.com/uamo11/OpenManager-Plugins)发布。你可以在**仓库**标签页添加他人的仓库：请只安装你信任的来源。

想自己制作插件？格式说明见 [OpenManager-Plugins](https://github.com/uamo11/OpenManager-Plugins)。

## Root 与 Shizuku：各功能的要求

| | 无特殊权限 | Shizuku | Root |
| :--- | :---: | :---: | :---: |
| 文件、压缩包、编辑器、APK、网络和插件 | ✅ | ✅ | ✅ |
| `Android/data` 和 `Android/obb` | Android 10 及以下 | ✅ | ✅ |
| 移除预装软件、管理其他应用的权限 | ❌ | ✅ | ✅ |
| `/data`、`/system` 等系统目录 | ❌ | ❌ | ✅ |
| 备份应用及其数据 | ❌ | ❌ | ✅ |

支持 Magisk、KernelSU、KernelSU Next 和 APatch。[Shizuku](https://shizuku.rikka.app/) 无需 Root 即可提供 ADB 权限。

## 支持的格式

| 类型 | 格式 |
| :--- | :--- |
| 压缩包（打开和解压） | ZIP、7z、RAR、TAR、GZ、BZ2、XZ、ZST、ISO、CAB |
| 压缩包（创建） | ZIP、7z、TAR.XZ |
| Android | APK、APKS、XAPK、APKM、DEX、ARSC、二进制 XML、`payload.bin` |
| Java | JAR、`.class` |
| 文档和图书 | PDF、EPUB、FB2、DOCX、DOC、RTF、HTML、MHTML、Markdown、TXT |
| 其他 | SQLite、TTF 和 OTF 字体、ELF 和 PE 二进制文件 |

## 隐私

- **无广告、无遥测、无需账号。**
- 应用只在你打开或启用相关功能时联网：在 GitHub 上检查更新（可关闭）、插件商店、在线翻译以及你添加的服务器。
- 在线翻译会把要翻译的文本发送给所选服务。
- 通过插件安装的程序会自行联网，并适用其各自的条款。

## 编译

**需要** Linux 或 macOS，并安装：
- JDK 21。
- 带平台 37 的 Android SDK。缺少 NDK 时 Gradle 会自动安装。
- 带 `cargo` 和 `rustup` 的 [Rust](https://rustup.rs)：原生引擎会与应用一起编译。

```bash
git clone https://github.com/uamo11/OpenManager.git
cd OpenManager
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # 单元测试
```

如需用自己的密钥签名，请在运行 `./gradlew assembleRelease` 之前将 `signing.properties.example` 复制为 `signing.properties` 并填写。

<details>
<summary><b>代码结构</b></summary>

| 文件夹 | 内容 |
| :--- | :--- |
| `app/src/main/java/…/filelist` | 文件浏览器、面板和文件操作 |
| `app/src/main/java/…/provider` | 文件系统：本地、Root、压缩包、SFTP、FTP、SMB 和 WebDAV |
| `app/src/main/java/…/viewer` | 编辑器和查看器：文本、DEX、ARSC、十六进制、SQLite、PDF、视频… |
| `app/src/main/java/…/terminal` | 终端、SSH、Telnet 和受保护运行 |
| `app/src/main/java/…/extensions`、`linux` | 商店、插件、主题以及插件附带的程序 |
| `app/src/main/java/…/appmanager` | 应用、预装软件、备份和检测 |
| `app/src/main/java/…/vault` | 保险库 |
| `native/om-extract` | Rust 核心：解压、文件夹遍历和二进制 XML |
| `native/om-vault` | 保险库加密（Rust） |
| `native/om-sentinel` | 受保护运行的监控程序（Rust） |
| `native/om-box`、`om-py`、`om-proot` | 终端工具、Python 和免 Root 的 Linux |
| `tools` | 模拟器上的端到端测试 |
| `web` | [官方网站](https://uamo11.github.io/OpenManager/) |

</details>

每次改动都会在 GitHub Actions 上测试：单元测试，以及在 Android 模拟器上实际操作应用并截图。

## 参与贡献

- 🐛 **遇到问题？** [提交报告](https://github.com/uamo11/OpenManager/issues/new/choose)，并附上步骤、版本和日志。
- 💡 **有想法？** 请先查看[得票最多的请求](https://github.com/uamo11/OpenManager/issues?q=is%3Aissue+is%3Aopen+label%3Aenhancement+sort%3Areactions-%2B1-desc)并用 👍 投票：得票最多的优先实现。
- 🔧 **想写代码？** Fork 仓库、创建分支并提交 Pull Request。应用的新文本需提供全部 7 种语言，有测试会检查。
- 💬 **有疑问？** 欢迎在 [Telegram](https://t.me/yOpenManager) 联系我们。

## 许可证

OpenManager 是自由软件，采用 [GNU GPL v3](LICENSE) 或更高版本授权。

```text
Copyright (C) 2018-2026 Hai Zhang、uamo11 与贡献者
```
