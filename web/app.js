// OpenManager website: language, pickers that swap a screenshot, menu, reveal on scroll and the
// screenshot viewer. No scroll handlers, no animation loops: after load, nothing runs unless you
// tap something or a section comes into view.
(() => {
  const html = document.documentElement;
  html.classList.add("js");
  const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  const i18n = {
    en: {
      skip: "Skip to content",
      nav_features: "Features", nav_themes: "Themes", nav_new: "What's new", nav_zones: "Tour",
      nav_languages: "Languages", nav_download: "Download",
      hero_tag: "Free · No ads · GPLv3",
      hero_title: "Your files, your VPS and your APKs in one app",
      hero_lead: "A dual-panel file manager for Android and a free alternative to MT Manager: an SSH terminal with your server's files, a PDF reader, a gallery, APK tools, DEX/Smali editing and full control with root or Shizuku.",
      btn_download: "Download APK", btn_apk: "APK", btn_source: "Source code on GitHub", prev: "Previous", next: "Next", btn_issue: "Report",
      fact_size: "APK", fact_langs: "languages", fact_icons: "icon styles", fact_ads: "ads", badge_new: "New",
      themes_title: "Themes: dark, AMOLED, light and Material 3",
      themes_sub: "Change the look with one tap in Settings → Appearance. AMOLED uses pure black to save battery on OLED screens.",
      t_dark: "Dark", t_light: "Light", md3_title: "Material 3 in your color",
      icons_title: "Six icon styles",
      icons_sub: "Every file type has its own icon drawn for OpenManager: APK, DEX, .so, databases, fonts, books, spreadsheets… Pick a style and the bottom bar and side menu follow it.",
      is_classic: "Classic", is_paper: "Paper", is_desktop: "Desktop",
      feat_title: "Everything you need, for free",
      feat_sub: "The main features are checked on a real emulator before every release.",
      f1_t: "Dual panels and bookmarks", f1_d: "Two folders at once, copy and move between them, ‹ › history and a bookmarks panel when you swipe up on the bottom bar, with home-screen shortcuts.",
      f4_t: "Photos, 4K video and gallery", f4_d: "12 MP photos in tiles with their EXIF rotation, 4K and AV1 video that adapts to your phone, and a per-folder gallery view with the resolution (4K, 2K, 1080p).",
      f3_t: "PDF reader", f3_d: "Whole-document zoom with sharp text, remembers the last page of every PDF, night and sepia modes, and keep-screen-on.",
      fe_t: "Code editor", fe_d: "Syntax highlighting, several open files with a side list and Minimize like MT Manager, your own font and colors, and a .bak copy on save.",
      fz_t: "Native archives", fz_d: "ZIP (AES too), 7z, tar, gz, bz2, xz and zst with a Rust engine: parallel extraction, .zip creation and trap paths (Zip Slip) blocked.",
      fv_t: "Private vault", fv_d: "Videos encrypted as .om4 behind a secret gesture and your password, large thumbnails with their quality (4K, FHD), and screenshots blocked.",
      f5_t: "Reverse engineering", f5_d: "DEX/Smali editor, JADX decompiler, HEX editor with data inspector, ARSC and AXML, Apktool and file comparison.",
      f6_t: "APK tools", f6_d: "Install APKs and splits, AntiSplit, sign with V1/V2/V3, generate keys, quick edit of name, icon and package. 1 GB APKs open at once.",
      fs_t: "SQLite databases", fs_d: "Edit the cells of any .db, other apps' too with root: saving keeps the -wal, the owner, the permissions and the SELinux context.",
      f7_t: "Root and Shizuku, with a safety net", f7_d: "Magisk, KernelSU, APatch and Shizuku. Dead Man and DFRoot protection stops mass deletions and writes to partitions before they happen.",
      fp_t: "Protected run", fp_d: "Run binaries and scripts watched by om-sentinel in a private folder and get a clear traffic light: all good, attention or threat blocked.",
      fb_t: "Apps and bloatware", fb_d: "Finds your brand's bloatware with the UAD-ng list and its level (recommended, advanced, expert, unsafe), and removes it with root or Shizuku.",
      f9_t: "Running apps", f9_d: "Real RAM (PSS) of the app and your scripts without root; with root, every process and what is heating the phone: CPU, brightness, charging and GPU.",
      f8_t: "Ultra RAM mode", f8_d: "For phones with little memory: minimal caches, no animations, and light cached thumbnails only if you want them.",
      f2_t: "SSH terminal and your VPS files", f2_d: "SSH and Telnet with keys, and the server's files over SFTP on the same session: no second login, and it recovers by itself from network drops.",
      f10_t: "Access from your PC", f10_d: "Manage the phone's files from the computer's browser with a code, or share over FTP. SMB, WebDAV and SFTP too.",
      new_title: "What's new", new_sub: "What the latest releases brought, as it looks in the app.",
      n_vault: "Vault with large thumbnails and their quality", n_prun: "Protected run: threat blocked", n_bloat: "Bloatware with its risk level",
      n_sqlite: "SQLite viewer and editor", n_drawer: "Side menu with 3D icons",
      zones_title: "Take the tour", zones_sub: "Swipe to see each part. Tap a screenshot to see it large.",
      z_gallery: "Gallery view with resolution", z_bookmarks: "Bookmarks panel", z_drawer: "Side menu", z_terminal: "Terminal",
      z_apk: "APK information", z_editor: "Code editor", z_pdf: "PDF reader", z_running: "Running apps and temperature", z_settings: "Settings",
      lang_title: "In your language, for real",
      lang_sub: "Every new text arrives in all 7 languages at once, and a test blocks a release if one is missing. Pick one to see the app:",
      s3: "Settings search in every language.",
      s7: "Warnings, errors and notifications are translated too, not just the menus.",
      dl_title: "Download and install",
      d1: "Open the latest release page and download <b>OpenManager-…-release.apk</b>.",
      d2: "Install it (allow installs from your browser if Android asks).",
      d3: "Next versions are offered inside the app: Settings → Check for updates.",
      build_title: "Build from source",
      foot: "OpenManager is free software (GPLv3). It collects no data."
    },
    zh: {
      skip: "跳到内容",
      nav_features: "功能", nav_themes: "主题", nav_new: "新功能", nav_zones: "浏览", nav_languages: "语言", nav_download: "下载",
      hero_tag: "免费 · 无广告 · GPLv3",
      hero_title: "文件、VPS 和 APK，一个应用全搞定",
      hero_lead: "适用于 Android 的双窗口文件管理器，MT 管理器的免费替代品：带服务器文件的 SSH 终端、PDF 阅读器、图库、APK 工具、DEX/Smali 编辑，并可通过 Root 或 Shizuku 全面掌控。",
      btn_download: "下载 APK", btn_apk: "APK", btn_source: "GitHub 上的源代码", prev: "上一张", next: "下一张", btn_issue: "反馈",
      fact_size: "APK", fact_langs: "种语言", fact_icons: "种图标风格", fact_ads: "广告", badge_new: "新",
      themes_title: "主题：深色、AMOLED、浅色与 Material 3",
      themes_sub: "在 设置 → 外观 中一键切换。AMOLED 使用纯黑，在 OLED 屏幕上更省电。",
      t_dark: "深色", t_light: "浅色", md3_title: "使用你喜欢颜色的 Material 3",
      icons_title: "六种图标风格",
      icons_sub: "每种文件类型都有为 OpenManager 绘制的专属图标：APK、DEX、.so、数据库、字体、电子书、表格……选择一种风格，底部栏和侧边菜单也会随之改变。",
      is_classic: "经典", is_paper: "纸张", is_desktop: "桌面",
      feat_title: "所需功能一应俱全，全部免费",
      feat_sub: "每个版本发布前，主要功能都会在真实模拟器上检查。",
      f1_t: "双窗口与书签", f1_d: "同时打开两个文件夹，在其间复制和移动，‹ › 历史记录，在底部栏上滑打开书签面板，还可添加到主屏幕。",
      f4_t: "照片、4K 视频与图库", f4_d: "1200 万像素照片分块显示并保留 EXIF 旋转，4K 与 AV1 视频自适应手机，按文件夹的图库视图并标注分辨率（4K、2K、1080p）。",
      f3_t: "PDF 阅读器", f3_d: "整篇文档缩放且文字清晰，记住每个 PDF 的最后一页，夜间和护眼模式，可保持屏幕常亮。",
      fe_t: "代码编辑器", fe_d: "语法高亮，像 MT 管理器一样用侧边列表打开多个文件并可最小化，自定义字体和颜色，保存时生成 .bak 备份。",
      fz_t: "原生压缩包", fz_d: "使用 Rust 引擎处理 ZIP（含 AES）、7z、tar、gz、bz2、xz 和 zst：并行解压、创建 .zip，并拦截恶意路径（Zip Slip）。",
      fv_t: "私密保险箱", fv_d: "视频加密为 .om4，通过秘密手势和密码进入，大缩略图标注画质（4K、FHD），并禁止截屏。",
      f5_t: "逆向工程", f5_d: "DEX/Smali 编辑器、JADX 反编译器、带数据检查器的 HEX 编辑器、ARSC 与 AXML、Apktool 及文件比较。",
      f6_t: "APK 工具", f6_d: "安装 APK 与拆分包、AntiSplit、V1/V2/V3 签名、生成密钥、快速修改名称、图标和包名。1 GB 的 APK 也能瞬间打开。",
      fs_t: "SQLite 数据库", fs_d: "编辑任意 .db 的单元格，有 Root 时也可编辑其他应用的数据库：保存时保留 -wal、所有者、权限和 SELinux 上下文。",
      f7_t: "Root 与 Shizuku，并有安全保护", f7_d: "支持 Magisk、KernelSU、APatch 和 Shizuku。Dead Man 与 DFRoot 保护会在批量删除和写入分区之前将其拦截。",
      fp_t: "受保护运行", fp_d: "在私有文件夹中由 om-sentinel 监控运行二进制文件和脚本，并给出清晰的红绿灯结果：一切正常、需注意或已拦截威胁。",
      fb_t: "应用与预装软件", fb_d: "使用 UAD-ng 列表找出你品牌的预装软件及其级别（推荐、进阶、专家、不安全），并通过 Root 或 Shizuku 移除。",
      f9_t: "运行中的应用", f9_d: "无需 Root 即可查看本应用及脚本的真实内存（PSS）；有 Root 时显示所有进程，以及让手机发热的原因：CPU、亮度、充电和 GPU。",
      f8_t: "Ultra RAM 模式", f8_d: "适合内存较小的手机：最小缓存、无动画，仅在需要时显示轻量并缓存的缩略图。",
      f2_t: "SSH 终端与 VPS 文件", f2_d: "支持密钥的 SSH 和 Telnet，并在同一会话上通过 SFTP 访问服务器文件：无需再次登录，网络中断后自动恢复。",
      f10_t: "从电脑访问", f10_d: "在电脑浏览器中凭代码管理手机文件，或通过 FTP 共享。也支持 SMB、WebDAV 和 SFTP。",
      new_title: "最新功能", new_sub: "最近几个版本带来的新功能，与应用中的实际效果一致。",
      n_vault: "保险箱大缩略图及画质", n_prun: "受保护运行：已拦截威胁", n_bloat: "预装软件及其风险级别",
      n_sqlite: "SQLite 查看器与编辑器", n_drawer: "带 3D 图标的侧边菜单",
      zones_title: "浏览应用", zones_sub: "滑动查看各个部分。点按截图可放大查看。",
      z_gallery: "带分辨率的图库视图", z_bookmarks: "书签面板", z_drawer: "侧边菜单", z_terminal: "终端",
      z_apk: "APK 信息", z_editor: "代码编辑器", z_pdf: "PDF 阅读器", z_running: "运行中的应用与温度", z_settings: "设置",
      lang_title: "真正使用你的语言",
      lang_sub: "每条新文本都会同时提供 7 种语言，缺少任何一种都会被测试阻止发布。选择一种语言查看应用：",
      s3: "支持所有语言的设置搜索。",
      s7: "提示、错误和通知也都已翻译，而不仅仅是菜单。",
      dl_title: "下载与安装",
      d1: "打开最新版本页面，下载 <b>OpenManager-…-release.apk</b>。",
      d2: "安装（如 Android 提示，请允许从浏览器安装）。",
      d3: "之后的版本会在应用内提示：设置 → 检查更新。",
      build_title: "从源代码编译",
      foot: "OpenManager 是自由软件（GPLv3），不收集任何数据。"
    }
  };

  // Segmented pickers: the pill follows the selected button (set before any language change,
  // which changes the widths, re-measures it).
  const segs = [...document.querySelectorAll(".seg")];
  function placePill(seg) {
    const sel = seg.querySelector('[aria-selected="true"]');
    const pill = seg.querySelector(".pill");
    if (!sel || !pill) return;
    seg.style.setProperty("--x", sel.offsetLeft + "px");
    seg.style.setProperty("--w", sel.offsetWidth + "px");
  }
  const placeAll = () => segs.forEach(placePill);

  const nodes = [...document.querySelectorAll("[data-i18n]")];
  const spanish = new Map(nodes.map((n) => [n, n.innerHTML]));
  // Accessible names (icon-only buttons) translate too.
  const labelled = [...document.querySelectorAll("[data-i18n-label]")];
  const spanishLabels = new Map(labelled.map((n) => [n, n.getAttribute("aria-label")]));
  const flags = { es: "#flag-mx", en: "#flag-us", zh: "#flag-cn" };
  const langBtn = document.getElementById("langBtn");
  const langMenu = document.getElementById("langMenu");
  const langItems = [...langMenu.querySelectorAll("[data-lang]")];

  function setLang(lang) {
    const dict = i18n[lang];
    for (const n of nodes) {
      const key = n.dataset.i18n;
      n.innerHTML = dict && dict[key] ? dict[key] : spanish.get(n);
    }
    for (const n of labelled) {
      const key = n.dataset.i18nLabel;
      const text = dict && dict[key] ? dict[key] : spanishLabels.get(n);
      n.setAttribute("aria-label", text);
      if (n.hasAttribute("title")) n.title = text;
    }
    html.lang = lang === "zh" ? "zh-CN" : lang;
    langBtn.querySelector(".flag use").setAttribute("href", flags[lang] || flags.es);
    for (const item of langItems) item.setAttribute("aria-checked", String(item.dataset.lang === lang));
    placeAll();
    try { localStorage.setItem("om_lang", lang); } catch (_) {}
  }
  let lang = null;
  try { lang = localStorage.getItem("om_lang"); } catch (_) {}
  if (!lang) {
    const nav = (navigator.language || "es").toLowerCase();
    lang = nav.startsWith("zh") ? "zh" : nav.startsWith("es") ? "es" : "en";
  }
  if (lang !== "es") setLang(lang);

  // Language menu: flag button, fades in; closes on a choice, outside tap or Escape; arrows move.
  const langOpen = () => langMenu.classList.contains("open");
  function openLang(open) {
    langMenu.classList.toggle("open", open);
    langBtn.setAttribute("aria-expanded", String(open));
    for (const i of langItems) i.tabIndex = open ? 0 : -1;
    if (open) (langItems.find((i) => i.getAttribute("aria-checked") === "true") || langItems[0]).focus();
  }
  langBtn.addEventListener("click", () => openLang(!langOpen()));
  langMenu.addEventListener("click", (e) => {
    const item = e.target.closest("[data-lang]");
    if (!item) return;
    setLang(item.dataset.lang);
    openLang(false);
    langBtn.focus();
  });
  langMenu.addEventListener("keydown", (e) => {
    const i = langItems.indexOf(document.activeElement);
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      const n = langItems.length;
      langItems[(i + (e.key === "ArrowDown" ? 1 : n - 1)) % n].focus();
    }
  });

  // Mobile menu: the hamburger turns into an X and the links slide down.
  const menu = document.getElementById("menu");
  const links = document.getElementById("links");
  function openMenu(open) {
    links.classList.toggle("open", open);
    menu.setAttribute("aria-expanded", String(open));
  }
  menu.addEventListener("click", () => openMenu(!links.classList.contains("open")));
  links.addEventListener("click", (e) => { if (e.target.closest("a")) openMenu(false); });

  document.addEventListener("click", (e) => {
    if (langOpen() && !e.target.closest(".langpick")) openLang(false);
    if (links.classList.contains("open") && !e.target.closest(".nav")) openMenu(false);
  });
  document.addEventListener("keydown", (e) => {
    if (e.key !== "Escape") return;
    if (langOpen()) { openLang(false); langBtn.focus(); }
    if (links.classList.contains("open")) { openMenu(false); menu.focus(); }
  });

  // Swap a phone screenshot without a blank or a stutter: load and decode the new one first,
  // fade it in over the old one, then put it in place.
  function swapShot(img, src) {
    if (img.getAttribute("src") === src) return;
    const token = (img._swap = (img._swap || 0) + 1);
    const next = new Image();
    next.src = src;
    (next.decode ? next.decode() : Promise.resolve()).catch(() => {}).then(() => {
      if (img._swap !== token) return;
      if (reduceMotion) { img.src = src; return; }
      for (const old of img.parentNode.querySelectorAll(".shot-top")) old.remove();
      next.className = "shot-top";
      next.alt = "";
      img.parentNode.appendChild(next);
      void next.offsetWidth;
      next.classList.add("on");
      setTimeout(() => {
        if (img._swap !== token) return;
        img.src = src;
        const done = () => { if (img._swap === token) next.remove(); };
        (img.decode ? img.decode() : Promise.resolve()).then(done, done);
      }, 170);
    });
  }
  // Screenshots behind a picker are fetched when it comes near, so a tap shows them at once.
  const prefetched = new Set();
  function prefetch(group) {
    for (const b of group.querySelectorAll("[data-src]")) {
      if (prefetched.has(b.dataset.src)) continue;
      prefetched.add(b.dataset.src);
      new Image().src = b.dataset.src;
    }
  }

  // Pickers (segments and Material 3 swatches) that share a target act as one group.
  const pickers = [...document.querySelectorAll("[data-target]")];
  for (const group of pickers) {
    group.addEventListener("click", (e) => {
      const button = e.target.closest("button[data-src]");
      if (!button) return;
      const target = group.dataset.target;
      swapShot(document.getElementById(target), button.dataset.src);
      for (const g of pickers) {
        if (g.dataset.target !== target) continue;
        for (const b of g.querySelectorAll("button[data-src]")) b.setAttribute("aria-selected", String(b === button));
        if (g.classList.contains("seg")) placePill(g);
      }
      if (group.classList.contains("seg")) button.scrollIntoView({ block: "nearest", inline: "nearest", behavior: reduceMotion ? "auto" : "smooth" });
    });
    // Arrow keys move between the choices of a picker.
    group.addEventListener("keydown", (e) => {
      if (e.key !== "ArrowRight" && e.key !== "ArrowLeft") return;
      const buttons = [...group.querySelectorAll("button[data-src]")];
      const i = buttons.indexOf(document.activeElement);
      if (i < 0) return;
      e.preventDefault();
      const n = buttons.length;
      const b = buttons[(i + (e.key === "ArrowRight" ? 1 : n - 1)) % n];
      b.focus();
      b.click();
    });
    group.addEventListener("pointerenter", () => prefetch(group), { once: true });
    group.addEventListener("focusin", () => prefetch(group), { once: true });
  }

  // The pill is placed without animating the first time, then it slides.
  placeAll();
  requestAnimationFrame(() => segs.forEach((s) => s.classList.add("ready")));
  if (window.ResizeObserver) {
    const ro = new ResizeObserver(placeAll);
    segs.forEach((s) => ro.observe(s));
  } else {
    window.addEventListener("resize", placeAll);
  }
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(placeAll);

  // Reveal below the fold: what is on screen at load is never hidden (no flash, no LCP cost).
  const reveal = [...document.querySelectorAll(".rv")];
  if ("IntersectionObserver" in window && !reduceMotion) {
    const io = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        entry.target.classList.add("in");
        io.unobserve(entry.target);
      }
    }, { rootMargin: "0px 0px -8% 0px" });
    // Cards and strip screenshots of one row come in one after another (40 ms apart).
    for (const parent of new Set(reveal.map((n) => n.parentNode))) {
      let i = 0;
      for (const n of parent.children) if (n.classList.contains("rv")) n.style.setProperty("--d", Math.min(i++ % 4, 3) * 40 + "ms");
    }
    for (const n of reveal) {
      if (n.getBoundingClientRect().top < window.innerHeight) n.classList.add("in");
      else io.observe(n);
    }
    // Fetch the pickers' screenshots when their section comes near.
    const near = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        prefetch(entry.target);
        near.unobserve(entry.target);
      }
    }, { rootMargin: "200px 0px" });
    pickers.forEach((p) => near.observe(p));
  } else {
    reveal.forEach((n) => n.classList.add("in"));
  }

  // Arrows for the screenshot strips on computers (shown only with a mouse).
  for (const ctl of document.querySelectorAll(".strip-ctl")) {
    const strip = document.getElementById(ctl.dataset.strip);
    ctl.addEventListener("click", (e) => {
      const b = e.target.closest("button[data-dir]");
      if (!b || !strip) return;
      strip.scrollBy({ left: Number(b.dataset.dir) * strip.clientWidth * 0.8, behavior: reduceMotion ? "auto" : "smooth" });
    });
  }

  // Tap a screenshot to see it large.
  const viewer = document.getElementById("viewer");
  if (viewer && viewer.showModal) {
    const big = viewer.querySelector("img");
    document.addEventListener("click", (e) => {
      const img = e.target.closest(".strip img, .phone img");
      if (!img) return;
      big.src = img.currentSrc || img.src;
      big.alt = img.alt;
      viewer.showModal();
    });
    viewer.addEventListener("click", () => viewer.close());
  }

  // Latest version tag, cached for a day so the GitHub API is not asked on every visit.
  const ver = document.getElementById("ver");
  try {
    const cached = JSON.parse(localStorage.getItem("om_latest") || "null");
    if (cached && Date.now() - cached.t < 86400000) {
      ver.textContent = cached.v;
    } else {
      fetch("https://api.github.com/repos/uamo11/OpenManager/releases/latest")
        .then((r) => (r.ok ? r.json() : null))
        .then((j) => {
          if (j && j.tag_name) {
            ver.textContent = j.tag_name;
            localStorage.setItem("om_latest", JSON.stringify({ v: j.tag_name, t: Date.now() }));
          }
        })
        .catch(() => {});
    }
  } catch (_) {}
})();
