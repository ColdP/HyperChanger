<p align="center">
  <img src="app/src/main/res/drawable/ic_hyperchanger_full.png" alt="HyperChanger Icon" width="128">
</p>

<h1 align="center"><strong>HyperChanger</strong></h1>

<p align="center">Shape HyperOS 4 your way.</p>

<p align="center">
  <a href="README.md">简体中文</a> |
  <strong>English</strong> |
  <a href="README_ja.md">日本語</a>
</p>

<p align="center">
  <a href="https://github.com/ColdP/HyperChanger/releases">Releases</a> |
  <a href="https://t.me/HyperChanger">Telegram group</a> |
  <a href="https://qm.qq.com/q/rQhbQbiYLe">QQ group: 429188055</a>
</p>

<p align="center">
  <img src="https://img.shields.io/github/v/release/ColdP/HyperChanger?style=flat-square" alt="Release">
  <img src="https://img.shields.io/badge/Platform-Android-green?style=flat-square&logo=android" alt="Platform">
  <img src="https://img.shields.io/badge/minSdk-35-blue?style=flat-square" alt="Minimum SDK">
  <img src="https://img.shields.io/badge/targetSdk-37-blue?style=flat-square" alt="Target SDK">
  <img src="https://img.shields.io/badge/License-AGPL--3.0-yellow?style=flat-square" alt="License">
</p>

<p align="center">
  <a href="https://trendshift.io/repositories/179010?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-179010" target="_blank" rel="noopener noreferrer">
    <img src="https://trendshift.io/api/badge/trendshift/repositories/179010/daily?language=Kotlin" alt="ColdP%2FHyperChanger | Trendshift" width="250" height="55" />
  </a>
</p>

## Overview

HyperChanger is a modern Xposed module for Xiaomi HyperOS 4. Its companion app configures the appearance and behavior of System UI, notifications, Control Center, the lock screen, the launcher, Settings, the rear screen, and supported apps. The module requires root and modifies existing components through hooks.

The source version is defined by `versionName` in [app/build.gradle.kts](app/build.gradle.kts); the README does not duplicate the version string. See [Releases](https://github.com/ColdP/HyperChanger/releases) for downloads and release notes.

This update focuses on the bundled enhanced music engine and navigation island, lock-screen navigation maps, Super Island liquid glass and landscape shift, dual-channel AirDrop, launcher icon dark mode, and Control Center signal-bar customization. See the complete [1.2.5 release notes](RELEASE_NOTES_1.2.5.md). Earlier notes are available for [1.2.4](RELEASE_NOTES_1.2.4.md) and [1.2.3](RELEASE_NOTES_1.2.3.md) in Simplified Chinese.

The project is still in testing and primarily targets **HyperOS 4 (Android 17)**. Device, region, system build, and app version differences can affect features. Meeting the minimum installation version does not imply full feature support.

## Features

### Notifications, Control Center, and volume panel

- Tune motion, wallpaper dimming and the lock-screen capsule in the immersive notification center, or switch to low-power mode. Per-app volume controls are available on compatible HyperOS 4 builds.
- Configure notification-shade and Control Center backgrounds independently, plus materials, blur, opacity, and corners for regular, media, and focus notifications.
- Clear Frost material parameter tuning: in Classic Clear Frost mode, configure built-in light/dark blend presets or custom 3-layer blends, separate notification and Control Center presets, Control Center light/dark mode, element blend opacity, highlight strokes (multiple sizes, 45° diagonal light, wide light field, and custom parameters), Control Center surface shadows, and backdrop blur/scale/opacity/custom tint without affecting Soft Glass mode.
- **Classic Control Center optimization:** an independent feature for the legacy pull-down panel, off by default. Supports Soft Glass and Clear Frost (following global parameters or tuned independently), plus customizable tile grids, card styles, brightness and media volume sliders, and top-bar shortcut buttons. To switch back to the classic style in System Settings, enable “Unlock legacy Control Center style” and select both the System UI and Settings scopes.
- iOS-style notification center with a rounded wallpaper panel, lock-screen clock, and depth effects. Choose lock-screen wallpaper or no wallpaper, hide the clear button, and adjust the bottom notification offset; optionally display enabled lock-screen widgets using their existing lock-screen layout and style. Live wallpapers are currently unsupported.
- Improve iOS-style notification center performance to reduce stutter during expansion, collapse, and gestures, with smoother wallpaper blur transitions when switching to and from Control Center.
- Customize header icons, text, scale, and spacing, plus the clear button's style and material. Add the lock screen's left and right shortcuts to the notification center with their existing actions and drag gestures; shortcut mode saves its notification bottom offset separately.
- Customize Control Center header content (system default, large clock, or signal status bar), date spacing, red “1”, carrier text, signal icon style, dual-SIM labels (including hollow and outlined text styles in the top signal bar), independent battery percentage placement, and header height. The signal header can also show a custom mobile network type for each SIM and shrink the letter “A” in 5GA.
- Adjust icon scale, landscape visibility, and backgrounds under “Status bar & Control center → Control center top buttons”. Choose solid color, advanced material, or soft glass, with independent or global soft-glass parameters.
- Customize separate portrait and landscape layouts in the modern Control Center for WLAN, mobile data, media, brightness, and volume tiles, with tile corner smoothing, automatic small-tile filling, media-source icon hiding, large-cover media cards (with adaptive color extraction, including large landscape tablets), vertical multi-page paging with a side indicator, Focus Mode control cards, and layout reset.
- Choose upper-panel items from a tile catalog and retain tile sizes; the catalog adds a “Quick Connect” card combining Wi‑Fi, mobile data, Bluetooth, hotspot, and related toggles into one card with independent corner radius adjustment. The editor previews system-style icons and current media artwork and titles. Move top buttons to the bottom and save separate icon scales, corners, and spacing for each position.
- Combine tiles into expandable groups. Configure each slot, active color, expanded layout, and tap behavior, then drag saved groups into the upper Control Center layout.
- Adjust volume-panel blur, glass strength, background opacity, corners, and volume-slider width and height.
- Use built-in or user presets and share notification-shade, Control Center, Classic Control Center, soft-glass, and clear-frost settings through JSON or QR codes.

### Super Island, status bar, and gesture handle

- Preview custom clock formats, size each line independently and adjust spacing and alignment. The second line can show estimated battery power in watts, with a plus sign for net charging.
- Adjust Super Island width, spacing between large and small islands, collapsed contour smoothing, and background materials.
- Tune expanded-island soft-glass parameters independently or follow the global soft-glass settings. The expanded island can also use liquid glass with sampling, refraction, and dispersion controls, plus an optional linear gradient overlay.
- Show two collapsed small islands at once, long-press to expand every Super Island, and shift the collapsed or expanded island left in landscape with adjustable offsets.
- Remove selected focus-notification and Super Island whitelist restrictions, customize notification backgrounds and media cards, integrate Quick Share with Xiaomi Super Island, and simulate regular, focus, and media notifications.
- Choose the system or module layout for stacked dual-SIM signals. Hide Super Island during screen recording.
- Customize status-bar seconds, stacked mobile signal indicators, network-type labels, icon visibility, scale, position, and spacing.
- Right-of-clock status-bar icon layout: move selected icons (such as DND, alarm, network speed, and Bluetooth) to the right of the status-bar clock, with adjustable distance from the clock, icon spacing, scale, and vertical offset. Focus Mode can also replace the status-bar DND icon with the active mode's icon.
- Adjust the global gesture handle's style and dimensions.
- Add a blur effect to the system gesture handle.

### Lock screen, music, and wallpapers

- The lock-screen editor supports Glass and Gradient Glass clocks, plus an adjustable swipe-up unlock transition with resistance, velocity, spring return, blur, and reveal timing.
- Customize the lock-screen clock appearance, horizontal position, and depth effects. “Clock Avoidance” adaptively stretches large clock digits around the wallpaper subject's contour and resolves depth conflicts.
- **Custom lock-screen clock fonts.** Import and preview local TTF or OTF fonts in the clock font library, or convert imported fonts to digits-only fonts. Select them from the font list in the always-on display and lock-screen editors.
- Customize charging text, custom bottom text, bottom shortcuts, bottom gesture line (with material, width/height scaling, vertical offset, and unlock hint animation), fingerprint icon, and PIN entry appearance.
- Configure the lock-screen editor background, template-count limit, lock-screen capsule, and face-unlock island; integrate AMap navigation with the lock-screen capsule.
- Lock-screen widgets: arrange up to 2 rows and 8 slots (wide and tall variants span multiple slots), combining world clock, countdown, notes, activity rings, flashlight, weather, battery, sunrise/sunset, steps, alarms, schedules, and signature images. Reorder widgets, follow the clock bottom or the 3D tilted clock, adjust scale and vertical position, tune colors and materials, and tap to toggle the flashlight or ringer mode. Widgets automatically hide when entering the music-cover or lyrics lock screen and restore upon exit.
- Use music covers, a mini player, and full or compact lyrics on the lock screen. The vinyl cover supports record rotation, a tonearm, custom colors, and keeping the wallpaper with blur. Compact lyrics work with any cover style. Manage local lyrics in the lyrics library.
- Switch lock-screen media between the classic engine and the bundled enhanced music engine. The enhanced engine is off by default and adds tablet layouts, immersive lyrics, automatic music lock-screen entry, and extra cover styles. Restart System UI after switching.
- After enabling the enhanced engine, turn on the experimental lock-screen navigation map so AMap can cast walking or cycling maps onto the lock screen. Navigation-island settings cover the AMap Super Island, walking and cycling exit, and rear-screen cards.
- Configure raster-effect live wallpapers and export the current home and lock-screen wallpapers.
- Import MP4, MOV, MKV or ZIP wallpapers, sync by group, set covers, export ZIP files and batch-download cloud wallpapers. Preview sleep, lock and home states offline and select color variants for imported `.tendies` scenes. HEIC, HEIF and AVIF layers require a 5.3 MB decoder download on first conversion.
- Import, manage, preview, and activate HyperChanger depth-wallpaper packs.
- Preserve soft-glass effects after applying global themes and remove OTA conversion restrictions on glass and overlay AOD clock materials.

### Launcher and recent apps

- Add a Dock to compatible HyperOS 4 Rust launchers, with solid-color, advanced-material, or soft-glass backgrounds and an entrance animation.
- Adjust Dock height, horizontal and bottom margins, corners, colors, opacity, and blur.
- Adjust glass blur and optical parameters independently for the launcher and Dock, or use global parameters; Dock also offers system defaults. Folders and recents have their own material settings. Customize folder columns, icon row spacing, and Dock icon vertical offset.
- Launcher versions `8.01.02.9239` and `8.01.03.1383` support adjustable full-screen folder blur and a gradual blur and fade at the top and bottom of scrollable folders. The module also adapts to Rust launcher `8.01.03.1383` and can solidify launcher features and current settings into the system launcher APK. Solidification requires CorePatch.
- Scan the installed ARM64 launcher for Dock, folder and widget compatibility. Assign separate icons to different launcher entries for the same app. Rust Launcher `8.01.03.1383` is supported. Embedding settings into the launcher APK requires CorePatch.
- Customize launcher icons with icon packs (including standard `iconback`/`iconmask`/`iconupon`/`scale` masking for unmatched apps), per-app replacements, and imported images. Adjust the crop shape, corner radius, background color, and outline, and remove launcher masks per app without altering system-wide AdaptiveIcon masks. Applying the icons requires Root access; enabling the optional Themes (`com.android.thememanager`) scope hot-refreshes icons system-wide (including Status Bar, App Vault, Settings, and Recents) without rebooting.
- Customize launcher app opening and closing animations. Preview, save, and share spring curve presets and adjust damping, response time, transition tilt, and corner compensation.
- Use independent maskless icons for pinned launcher shortcuts directly inside the launcher (no System Framework scope or reboot required), translate compatible third-party dynamic icon packs into HyperOS MAML icons, and switch static, shortcut, and dynamic icons live with Dark Mode (sourcing dedicated dark icon packs or built-in dark resources first, falling back to auto-dimming).
- Optionally enable a second hand on the launcher clock icon. This requires Root. Public builds do not include the third-party dynamicicons resource, so the option cannot be enabled without it.
- Browse and search SVG, vector, MIUIX, and Material icons in the icon catalog.
- Remove HyperOS widget whitelist restrictions, allow Android widgets in widget stacks, and unlock soft-glass backgrounds for Android widgets.
- Remove the opaque background from older Mi Home environment widgets so the soft-glass backdrop shows through. This requires the Mi Home scope.
- Hide the recent-apps clear button while either retaining or disabling its action.
- The Dock requires both System Framework and launcher scopes, plus a manual device restart on first use.

### Settings and rear screen

- Use lock-screen lyric sources on the rear display, with bilingual lyrics, online translation fallback, romanization and text scaling.
- Customize Settings home and My Device pages with backgrounds, device cards (including ColorOS style, Style 4, separated device details, and Monet storage progress bars), logos, device images, and displayed specifications; add a module shortcut.
- Enable dual-pane mode on the Settings home page (with adjustable split ratio, landscape-only dual pane, and forced landscape unlock), gradient title-bar blur, and an advanced-material floating search bar (with customizable dimensions, icon/text scaling, and material parameters).
- Browse local and cloud device-profile presets to preview, download, or apply device specifications.
- Customize Settings entry labels, icons, module entries, and sound-effect badges; adjust home-page entry icon and text scaling and row spacing; add more auto-lock and refresh-rate options and show Google services entries and saved Wi-Fi passwords.
- Unlock BOSE tuning and customize sound-effect badges on compatible devices. This exposes existing system profiles and does not guarantee improved sound quality.
- Unlock selected rear-screen AI features, manage imported rear-screen apps, and choose apps for the rear-screen music widget.
- Swipe left from the rear screen's right edge to launch a selected app, and optionally allow all Activities to open on the rear screen. Apps may still need their own adaptations.
- Customize the rear-screen wallpaper count limit and fix conflicts between theme modifications and rear-screen theme/wallpaper authorization. These options require the Themes scope.
- Launch the native NetEase Cloud Music mini player on rear display 1 (supported baseline 9.5.37). Select both NetEase Cloud Music and Rear-screen scopes and unlock the device before casting.
- Customize focus and full rear-screen screenshot shells in the Screenshot app. Import images or ZIP archives, preview, name, save, and apply styles, and export PNG images.

### Camera, Gallery, Super XiaoAi, and input method

- Customize the Gallery header and bottom toolbar. Choose whether photo cards show EXIF data, location, quality badges, cloud sync status and file paths.
- Configure Leica LCC UI, Xiaomi 18-series camera feature unlocks, model-restriction removal, instant modes, and native focal lengths (via auto detection, preset catalog, or custom values) in compatible Camera versions (including 6.8).
- Adjust Leica Essential capture settings for M3, M9 and M10-R. Gallery Editor offers local Legendary processing with additional tuning for M9 and M10-R.
- Customize camera watermark brand/model and special suffixes, photo/video watermark libraries (ZIP import/export, unlock all watermarks, and remove front-camera limits), and custom shutter sounds (local audio import and online preset preview/download).
- Unlock selected Gallery editing watermarks and Xiaomi 18-series editing features, subject to Gallery and media-editor version compatibility.
- Add soft glass to the Super XiaoAi floating input box and adjust its material parameters independently.
- Remove selected blacklist, clipboard, AI, and voice safety restrictions in Super XiaoAi input method.
- Customize the Xiaomi edition of Sogou IME, including its appearance, settings header, promotions and telemetry.
- Adjust keyboard glass appearance, colors, corners, opacity, and blur.

### Dialer, content extension, and environment detection

- Customize dialpad background blur, opacity, border width and opacity, and corner offset; requires the Dialer and calls scope.
- Adjust the content extension (Portal) background material, corners, expanded height, floating panel size, and icon size. Remove its full-screen scrim or keep developer mode enabled. Soft glass can use independent or global parameters.
- Download or delete the Chinese, Japanese and English OCR models and runtime in Portal settings. The first download is about 8.38 MB, or 3.16 MB if the models are already installed. System recognition remains available without them.
- Other → Environment detection provides an experimental master switch and related detection adjustments for Xiaomi Trust Service and Security. The master switch defaults to off and reveals the individual options when enabled; confirm the on-screen notices before first enabling it. Select the required scopes. These options do not guarantee changes to every app's environment checks.
- Experimental preinstalled privacy blocking targets System Helper and system security components, with separate controls for report endpoints, app inventory and usage statistics, device and SIM identifiers, and screen and audio capture. It is off by default and requires confirming the on-screen notices before first use.

### Sidebar, App Vault, and system apps

- Tune Sidebar soft glass independently or use global parameters, unify card materials, and adjust the video toolbox temperature restriction.
- Use two columns of app icons, set the icon count, column spacing, card corners, panel dimensions, and icon scale, and replace the all-apps expand button with a capsule. Two-column expansion animations are also improved. Tablet sidebars support toolbox glass.
- Use the default, home-screen, or a custom App Vault background; remove or customize wallpaper blur and configure widget soft glass independently.
- Show battery temperature, health percentage, additional information, and full consumption statistics. Expose wireless charging, low-temperature endurance, and other charging options on compatible devices.
- Expose game GPU settings through Joyose.
- Other → Cloud control offers an experimental master switch, off by default, with separate controls to block cloud-task synchronization in HTML Viewer and Joyose. Confirm the on-screen notices before first use.

### App bottom navigation

- Custom bottom navigation is off by default. WeChat also offers glass effects for the chat header, avatar and input bar.
- Supports QQ, Apple Music, Weibo, Xiaohongshu, Xiaomi Store, Mi Wallet, Mi Fitness, Luckin Coffee, Tencent Meeting, DouShengSheng, Meituan, Meituan Waimai, China Merchants Bank, WeChat, Pinduoduo, JD.com, Alipay, Instagram, Pinterest, Reddit, X, and GitHub. Choose styles, labels, and colors per app; unread indicators and other options depend on each adaptation.
- Choose Liquid Glass, HyperOS bottom navigation (powered by MIUIX `GlassNavigationBar` floating glass capsule and trailing button), floating HyperOS, or floating HarmonyOS navigation.
- For the three floating styles, adjust width and height independently per app (-100.00% to 100.00%, in 0.01% steps), vertical offset, and corners (-96 to 0; 0 retains the default capsule, -96 gives square corners). Backgrounds and existing selection capsules share the corner adjustment.
- Use global or per-app material recipes for blur, opacity, refraction, highlights, and dispersion, with previews and optional global-recipe synchronization to the module's navigation. Set a global vertical offset or per-app overrides. App-specific options include a separate Xiaohongshu publish button, WeChat avatar corners, and Mi Wallet tab filtering.
- Switch between list view and an iOS-style app grid view; the main list shows installed apps and their version names, while uninstalled apps appear on a separate display-only page with names and package IDs.
- Disable navigation adaptation for selected apps and restore it from a separate list. Use a separate Reddit create button and sliding navigation entry and exit animations in Reddit and Pinduoduo.
- Adaptation baselines include China Merchants Bank 14.4.6, Meituan 12.68.202, and Meituan Waimai 8.85.1. App updates require renewed verification; a successful build does not establish device coverage for every page.

### Other apps and system updates

- Remove China-region GMS restrictions and expose additional Google services options; requires the Google Play services scope.
- Remove the 10-minute watch-face trial limit in Mi Fitness.
- Override MiShare's AirDrop availability checks and choose automatic, Xiaomi MiShare XOS, or Google Quick Share routing. Full radio support requires the companion KernelSU module and user-supplied firmware. Actual transfers still depend on system components, hardware, and the receiving device.
- Add screen-recording frame-rate and bitrate options and configure a custom output directory.
- Add quick and anywhere-screenshot options. Automatically hide the status bar, with an option to hide Super Island as well, when taking a screenshot.
- Customize transit and access card artwork in Xiaomi Smart Card. Import images or ZIP archives, preview and export designs, adjust corners and colors, and apply the artwork to card lists and related Mi Wallet entries.
- Configure System Framework options for multiple or forced freeform windows, remembered window state and position, background activity for edge-docked windows, immediate volume adjustment, removal of high-volume warnings, forced dark mode, the native installer, and disabling the mandatory PIN entry every 72 hours.
- Add function sliders beside the stock power-menu slider for Recovery, Fastboot, Fastbootd, and EDL. Use these boot-mode actions only if you understand their effects.
- Disable system updates, remove selected OTA restrictions, and customize displayed system and SOTA versions.
- Choose a ColorOS, iOS, or One UI style for System Updater. Customize the background, logo, version information, release notes card, buttons, and download progress bar. Title-bar gradient blur can be enabled separately.

### Module app, languages, and updates

- Preview Liquid Glass 26 and 27 for the module and navigation bars. Adjust blur, background opacity and selected pill opacity.
- A MIUIX-based settings interface (with COUI components) supporting Hyper, Harmony, and ColorOS interface styles, Glass / HyperOS Glass material switching, light/dark/system themes, multiple bottom navigation styles, global seamless 3D tilt shared transitions, and predictive back animations. Choose Hyper or Color icons for the home page and enable Monet colors. Use system colors, one of 10 built-in themes, or a custom color. First-run setup previews the main features and lets you choose appearance and colors before finishing.
- Preview common dialogs, text fields, buttons, preferences, sliders, and navigation components in the interface-elements page.
- Open floating glass search to find specific settings by name, description, keyword, or app package ID (displayed with category icons) and jump directly to their pages. Choose whether results include the module's own settings.
- Built-in Simplified Chinese, English, and Japanese, with language-pack import, export, and editing.
- Import and export module settings as JSON or ZIP with supported resources, preview settings and assets before import, and manage scoped app restarts from the app.
- Check for module updates through GitHub or Gitee, download them, and install manually or silently with root.
- Provide a module master switch, per-section safety disable policy, and module log levels, filters, retention, and ZIP export.
- Settings → Module safety lists running targets, sends manual hot reload requests, and reports per-process results. Module-side hot reload support is not complete, so this interface does not replace required restarts.
- Log ZIP archives include `environment.txt` with device, system, module, and framework information and app versions for currently selected scopes.

## Compatibility and requirements

| Item | Details |
| --- | --- |
| Primary target | Xiaomi HyperOS 4 (Android 17) |
| Minimum installation version | Android 15 (API 35); does not imply full feature compatibility |
| Compile / target SDK | API 37 |
| Module framework | Root and Vector / LSPosed with modern libxposed API support; minimum API 102, target API 102 |
| Native library architecture | Builds target `arm64-v8a` only; prebuilt `libhyperpatch.so` is in `jniLibs`, while Dock and folder patches are built from `src/main/cpp` |
| Optional components | Each feature requires a compatible target app or system component to be installed |

The app checks `ro.mi.os.version.code`: it exits when HyperOS is not detected and shows a warning on non-HyperOS 4 versions. Passing this check does not guarantee hook compatibility with the current system.

Framework integration is based on the public source of [Vector canary-3114](https://github.com/JingMatrix/Vector/releases/tag/canary-3114) (API 102). Home, Module safety, and log environment reports show the connected framework name and version; tapping the framework card opens its manager. Older builds depend on their API implementation. Vector device testing is still pending.

Framework identity comes from the connected libxposed service. An installed manager or enabled root module does not mean HyperChanger is connected. Tap the Home framework card or the framework information in Module safety to open its standalone or parasitic manager. When disconnected, the app tries to identify the enabled framework; if it cannot identify the correct parasitic manager, it only tries standalone managers.

## Module scopes

Enable the module in Vector / LSPosed and select the scopes required by your features. This list matches [scope.list](app/src/main/resources/META-INF/xposed/scope.list):

| Scope | Package / identifier |
| --- | --- |
| System UI | `com.android.systemui` |
| System Framework | `system` |
| System launcher | `com.miui.home` |
| Wallpaper | `com.miui.miwallpaper` |
| System UI plugin | `miui.systemui.plugin` |
| Always-on display | `com.miui.aod` |
| Xiaomi Camera | `com.android.camera` |
| Xiaomi Gallery | `com.miui.gallery` |
| Hyper Gallery plugin | `com.hyper.gallery.plugin` |
| Media editor | `com.miui.mediaeditor` |
| Screen recorder | `com.miui.screenrecorder` |
| Screenshot | `com.miui.screenshot` |
| Super XiaoAi input method | `com.xiaomi.type` |
| XiaoAi phrases | `com.miui.phrase` |
| Settings | `com.android.settings` |
| System updater | `com.android.updater` |
| Rear-screen center | `com.xiaomi.subscreencenter` |
| Personal assistant | `com.miui.personalassistant` |
| Themes | `com.android.thememanager` |
| Xiaomi Shop | `com.xiaomi.shop` |
| Mi Wallet | `com.mipay.wallet` |
| Xiaomi Smart Card | `com.miui.tsmclient` |
| Mi Fitness | `com.mi.health` |
| Apple Music | `com.apple.android.music` |
| NetEase Cloud Music | `com.netease.cloudmusic` |
| Weibo | `com.sina.weibo` |
| Xiaohongshu | `com.xingin.xhs` |
| Luckin Coffee | `com.lucky.luckyclient` |
| AMap | `com.autonavi.minimap` |
| MiShare | `com.miui.mishare.connectivity` |
| System share sheet | `com.android.intentresolver` |
| Google Play services | `com.google.android.gms` |
| Xiaomi interconnect service | `com.xiaomi.xmsf` |
| XiaoAi voice | `com.miui.voiceassist` |
| Xiaomi sound | `com.miui.misound` |
| Xiaomi Settings | `com.xiaomi.misettings` |
| Tencent Meeting | `com.tencent.wemeet.app` |
| DouShengSheng | `com.ss.android.ugc.lifeservices` |
| Meituan | `com.sankuai.meituan` |
| Meituan Waimai | `com.sankuai.meituan.takeoutnew` |
| China Merchants Bank | `cmb.pb` |
| Sogou IME (Xiaomi Edition) | `com.sohu.inputmethod.sogou.xiaomi` |
| WeChat | `com.tencent.mm` |
| QQ | `com.tencent.mobileqq` |
| Pinduoduo | `com.xunmeng.pinduoduo` |
| Xiaomi Trust Service | `com.xiaomi.trustservice` |
| Security | `com.miui.securitycenter` |
| Instagram | `com.instagram.android` |
| Pinterest | `com.pinterest` |
| Reddit | `com.reddit.frontpage` |
| Dialer and calls | `com.android.contacts` |
| Content extension (Portal) | `com.miui.contentextension` |
| X | `com.twitter.android` |
| GitHub | `com.github.android` |
| JD.com | `com.jingdong.app.mall` |
| Alipay | `com.eg.android.AlipayGphone` |
| HTML Viewer | `com.android.htmlviewer` |
| Joyose | `com.xiaomi.joyose` |
| System Helper | `com.mobiletools.systemhelper` |
| System security component | `com.miui.guardprovider` |
| Mi Home | `com.xiaomi.smarthome` |

Some packages are absent on certain devices. Select only the scopes you use. A declared scope does not guarantee support for every version of that app.

## Installation and usage

1. Download a signed APK from [Releases](https://github.com/ColdP/HyperChanger/releases) and install it.
2. Enable HyperChanger in Vector / LSPosed and select the required scopes.
3. Open the companion app, complete its environment checks, and read the first-use instructions and agreements.
4. Enable the features you need. Follow the app's prompts and manually use its scope restart controls to apply settings.
5. When enabling the launcher Dock for the first time, confirm that System Framework and launcher scopes are selected, then manually restart the device.

The Process hot reload switch under Settings → Module safety defaults to on and controls access to manual requests. Requests require a connected framework with libxposed API 102 or later and the relevant capabilities. The current module entries do not implement callbacks to accept a reload and rebuild their hooks, so this is not complete module hot reload support. Continue following the existing app or device restart instructions. Inspect per-process results for unsupported, failed, or timed-out requests, and avoid resubmitting after a timeout.

## Presets and language packs

- **Notification-shade and Control Center presets:** use built-in or user presets. Long-press to export JSON or a QR code; import from a file or QR-code image.
- **Classic Control Center presets:** includes four built-in styles, with support for saving custom setups, JSON import/export, and QR-code sharing.
- **Soft-glass presets:** use built-in or custom parameter presets and share them through JSON or QR codes. Surfaces configured to follow global parameters use the corresponding global soft-glass values.
- **Clear-frost presets:** use built-in or custom parameter presets and share them through JSON or QR codes to synchronize blend colors, highlight strokes, Control Center shadows, and backdrop parameters together.
- **Module settings presets:** choose configuration only (JSON) or configuration and resources (ZIP) in Settings. ZIP includes supported local Settings appearance assets, launcher icons, Xiaomi Smart Card artwork, lyrics, screenshot shells, lock-screen assets, imported lock-screen clock fonts, App Vault backgrounds, and navigation material preview images. JSON contains no file payloads. Preview groups and resources before confirming an import that overwrites settings. External image references and depth-wallpaper packs are excluded and must be transferred separately. App-navigation fields absent from older presets retain their current values.
- **Language packs:** choose Chinese, English, Japanese, or the system language. Use [languages/example.json](languages/example.json) as a template and import, edit, or export packs in the app.

Use the matching import entry for each preset type. Review imported settings and follow the prompts for options that require a restart.

## Troubleshooting

| Symptom | Recommended action |
| --- | --- |
| A change does not take effect | Check the feature toggle, required Vector / LSPosed scopes, and target app version; manually restart the affected app as prompted. |
| Dock does not appear | Check System Framework and launcher scopes, confirm a compatible Rust launcher, and ensure you manually restarted the device after first enabling it. |
| iOS-style notification center has no wallpaper | Check the wallpaper source setting; live wallpapers are currently unsupported. |
| Framework disconnected or manager does not open | Confirm Vector / LSPosed is running and HyperChanger is enabled. Offline parasitic manager detection may require root; if detection fails, open the manager from its notification or an existing shortcut. |
| Hot reload is unavailable or unsuccessful | Module-side support is not complete. Check the framework connection, API 102 capabilities, target process, and reported result. Follow the existing restart instructions and avoid resubmitting after a timeout. |
| System UI repeatedly crashes | Disable the module through Vector / LSPosed or recovery. After restoring normal operation, check individual settings and conflicts with other modules. |
| A feature is unavailable | The system or app implementation may be incompatible. Report device, system, and target app versions. |
| Preset import fails | Check that the preset type, import entry, and exporting version match, and that the file or QR code is intact. |

When opening an issue, include the device model, Android / HyperOS versions, module and Vector / LSPosed versions, target app versions, scopes, and reproduction steps. Export a log ZIP from Settings → Module safety and attach relevant Logcat output. Review logs and environment information and remove personal information before sharing.

## Build from source

Requirements: JDK 21 (matching CI), Android SDK 37, NDK r30 (30.0.16248370), CMake 3.22.1, and Android Studio with Android Gradle Plugin 9.2.1 support or the project Gradle Wrapper (9.6.1). [app/build.gradle.kts](app/build.gradle.kts) fixes the NDK path to `.build-tmp/android-ndk-r30` inside the repository. Place the NDK there or create a directory link to an installed copy before building; see the [CI configuration](.github/workflows/android.yml).

```bash
git clone https://github.com/ColdP/HyperChanger.git
cd HyperChanger
./gradlew :app:assembleDebug
```

Windows PowerShell:

```powershell
.\gradlew.bat :app:assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

`docs/`, `tests/`, and reverse-engineering outputs are local maintenance material, ignored by Git and absent from repository checkouts. APK builds verify compilation and packaging; system hooks, GPU materials, and target-app interactions still require testing on the relevant devices and versions.

Configure release signing with the Gradle properties `releaseStoreFile`, `releaseStorePassword`, `releaseKeyAlias`, and `releaseKeyPassword`, keeping the keystore outside the repository. Signed builds are output to `app/build/outputs/apk/release/`. Name the published file `HyperChanger-v<VersionName>.apk`, replacing spaces in the version with hyphens, for example `HyperChanger-v1.2.2.apk`. The repository also includes a signed [Release workflow](.github/workflows/release.yml) that produces version-named APKs and uploads them as GitHub Actions artifacts. Do not commit keystores, passwords, or build outputs.

## Project structure

```text
HyperChanger/
|-- app/
|   |-- src/main/java/       Kotlin / Java module and UI sources
|   |-- src/main/assets/     Language packs, app-navigation assets, legal documents, and third-party notices
|   |-- src/main/cpp/        ARM64 native sources for Dock, folder, and related patches
|   |-- src/main/jniLibs/    Prebuilt ARM64 libhyperpatch.so
|   |-- src/main/res/        Android resources
|   `-- src/main/resources/  libxposed entries, metadata, and scopes
|-- hmc-enhanced/            Bundled enhanced music engine
|-- hyper-transit/           Bundled navigation island
|-- ksu-airdrop/             Companion KernelSU module sources for AirDrop
|-- languages/example.json   Language-pack template
|-- gradle/                  Gradle Wrapper
|-- README.md                Primary Chinese README
|-- README_en.md             English README
|-- README_ja.md             Japanese README
|-- CONTRIBUTING_zh.md
|-- NOTICE
`-- LICENSE
```

## Contributing

Issues and improvements are welcome. Read the [English contributing guide](CONTRIBUTING.md) or [Chinese contributing guide](CONTRIBUTING_zh.md) before contributing.

## Disclaimer

HyperChanger is an experimental community module with no affiliation with or official authorization from Xiaomi. System hooks can cause visual issues, app crashes, or boot failures, and compatibility can change with system and app updates. Back up important data and keep a way to disable the module through Vector / LSPosed or recovery before testing. Use it at your own risk; the project does not guarantee compatibility with any particular device or future version.

## License and acknowledgments

This combined distribution is provided under [GNU AGPL version 3](LICENSE). Original HyperChanger files retain AGPL-3.0-or-later; the newer HyperMusicCover snapshot is AGPL-3.0-only, so the combined distribution uses version 3. See [NOTICE](NOTICE) for historical grants, third-party notices and modifications.

- Music lockscreen, lyrics and lockscreen capsules are adapted from the 2026-10-30 source snapshot of [HyperMusicCover](https://github.com/zyl6932/HyperMusicCover) (AGPL-3.0-only, with Apache-2.0 / GPL-3.0 portions). Retained legacy notification-center code keeps its original Apache-2.0 grant. See [NOTICE](NOTICE) for licensing and modification details.
- The enhanced music engine is bundled from [HyperMusicCover-Enhanced 1.2.0](https://github.com/Lewewe/HyperMusicCover-Enhanced) (AGPL-3.0-only) and provides tablet adaptation, immersive lyrics, and the lock-screen navigation map.
- The navigation island is bundled from [HyperTransitIsland 0.2.0](https://github.com/Amadeusssssss/HyperTransitIsland) (AGPL-3.0-only) and provides the AMap Super Island, walking and cycling exit, and rear-screen cards.
- Collapsed-island smoothing, large/small island spacing, and face-unlock island implementations are adapted from [HyperIsland 3.1.8](https://github.com/1812z/HyperIsland) (Copyright 2026 1812z, MIT). The full notice is in [HyperIsland-MIT.txt](app/src/main/assets/licenses/HyperIsland-MIT.txt).
- Power saving and battery features, and video toolbox temperature-limit removal, are adapted with reference to [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler) (multiple versions · AGPL-3.0 / MIT, Copyright 2023–2026 HyperCeiler Contributions). Individual files retain their respective licenses; the battery and video toolbox source files adapted here are AGPL-3.0-or-later. See [NOTICE](NOTICE) and the upstream MIT notice in [HyperCeiler-MIT.txt](app/src/main/assets/licenses/HyperCeiler-MIT.txt).
- Settings title-bar gradient background blur is adapted from [HyperBackground 1.4.5-beta2](https://github.com/Solomonstery/HyperBackground) (MIT); full notice in [HyperBackground-MIT.txt](app/src/main/assets/licenses/HyperBackground-MIT.txt).
- Widget whitelist, stacking, and glass-background compatibility adaptations are derived from HyperModifier (GPL-3.0); see [HyperModifier-GPL-3.0.txt](app/src/main/assets/licenses/HyperModifier-GPL-3.0.txt) and [NOTICE](NOTICE).
- The module's settings interface is built on [MIUIX 0.9.5-rc06](https://github.com/compose-miuix-ui/miuix) (Apache-2.0), using its HyperOS-style UI components, preferences, variable symbol icons, blur, material, and glass components (`miuix-ui`, `miuix-preference`, `miuix-icons-symbol`, `miuix-blur`, `miuix-material`, and `miuix-glass`), alongside COUI components for the ColorOS interface style. Thanks to the MIUIX authors and contributors for this UI foundation. See the [official documentation](https://compose-miuix-ui.github.io/miuix/) and [NOTICE](NOTICE).
- Thanks to AndroidLiquidGlass / Backdrop and other dependencies. See the app's open-source notices for more information.

## Star History

<a href="https://www.star-history.com/?repos=ColdP%2FHyperChanger&type=date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date" />
    <img alt="Star History chart" src="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date" />
  </picture>
</a>
