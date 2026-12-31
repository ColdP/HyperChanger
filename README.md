<p align="center">
  <img src="app/src/main/res/drawable/ic_hyperchanger_full.png" alt="HyperChanger 图标" width="128">
</p>

<h1 align="center"><strong>HyperChanger</strong></h1>

<p align="center">随心塑造你的 HyperOS 4。</p>

<p align="center">
  <strong>简体中文</strong> |
  <a href="README_en.md">English</a> |
  <a href="README_ja.md">日本語</a>
</p>

<p align="center">
  <a href="https://github.com/ColdP/HyperChanger/releases">发布版本</a> |
  <a href="https://t.me/HyperChanger">Telegram 群组</a> |
  <a href="https://qm.qq.com/q/rQhbQbiYLe">QQ 群：429188055</a>
</p>

<p align="center">
  <img src="https://img.shields.io/github/v/release/ColdP/HyperChanger?style=flat-square" alt="发布版本">
  <img src="https://img.shields.io/badge/Platform-Android-green?style=flat-square&logo=android" alt="平台">
  <img src="https://img.shields.io/badge/minSdk-35-blue?style=flat-square" alt="最低 SDK">
  <img src="https://img.shields.io/badge/targetSdk-37-blue?style=flat-square" alt="目标 SDK">
  <img src="https://img.shields.io/badge/License-AGPL--3.0-yellow?style=flat-square" alt="许可证">
</p>

<p align="center">
  <a href="https://trendshift.io/repositories/179010?utm_source=trendshift-badge&amp;utm_medium=badge&amp;utm_campaign=badge-trendshift-179010" target="_blank" rel="noopener noreferrer">
    <img src="https://trendshift.io/api/badge/trendshift/repositories/179010/daily?language=Kotlin" alt="ColdP%2FHyperChanger | Trendshift" width="250" height="55" />
  </a>
</p>

## 项目简介

HyperChanger 是面向小米 HyperOS 4 的现代 Xposed 模块，通过配套应用配置系统界面、通知与控制中心、锁屏、桌面、系统设置、背屏及受支持应用的外观和行为。模块需要 Root 权限，通过 Hook 修改现有组件。

当前源码版本以 [app/build.gradle.kts](app/build.gradle.kts) 中的 `versionName` 为准，README 不重复维护版本号。下载版本与更新说明请查看 [Releases](https://github.com/ColdP/HyperChanger/releases)。

本次更新重点包括内置增强音乐引擎与导航岛、锁屏导航地图、超级岛液态玻璃与横屏左移、隔空投送双通道、桌面图标深色模式，以及控制中心信号栏自定义。完整变更见 [1.2.5 发布说明](RELEASE_NOTES_1.2.5.md)。此前版本请查看 [1.2.4 发布说明](RELEASE_NOTES_1.2.4.md)和 [1.2.3 发布说明](RELEASE_NOTES_1.2.3.md)。

项目仍处于测试阶段，主要适配 **HyperOS 4（Android 17）**。设备、地区、系统构建和应用版本的差异均可能影响功能；最低安装版本并不代表所有功能均受支持。

## 功能

### 通知、控制中心与音量面板

- 沉浸式通知中心可调节面板动画、壁纸压暗和锁屏胶囊，并提供低功耗模式。兼容的 HyperOS 4 版本还可启用多应用音量调节。
- 分别调整通知中心和控制中心背景，以及普通通知、媒体通知、焦点通知等元素的材质、模糊、透明度和圆角。
- 新增清透磨砂材质参数调整：在系统经典清透磨砂模式下可调整浅/深色内置混色预设或自定义三层混色、通知与控制中心分开配置、控制中心明暗外观、元素混色不透明度、高光描边（含多种尺寸、45° 斜射光源、宽光场与高阶自定义）、控制中心表面阴影及背景模糊/缩放/不透明度/自定义取色，且不影响柔光玻璃模式。
- **经典控制中心优化**：面向旧版下拉面板的独立功能，默认关闭。支持柔光玻璃与清透磨砂材质（可跟随全局参数或独立调整），并可自定义磁贴网格、卡片样式、亮度与媒体音量滑块以及顶栏快捷按钮。如需在系统设置中切换回经典样式，需先启用“解锁旧版控制中心样式”，并同时勾选“系统界面”和“设置”两个作用域。
- iOS 风格通知中心：圆角壁纸面板、锁屏时钟与景深效果，可选择锁屏壁纸或不显示壁纸、隐藏清除按钮、调整通知底部偏移；可选显示已启用的锁屏小组件，沿用锁屏布局与样式。暂不支持动态壁纸。
- 优化 iOS 风格通知中心运行性能，缓解展开、收起及手势交互时的卡顿，改善通知中心与控制中心切换时的壁纸模糊过渡。
- 自定义通知中心标题区域的图标、文字、缩放与间距，以及清除按钮的样式和材质；可在通知中心添加锁屏左右快捷按钮，沿用原有操作与拖动手势，并单独保存快捷按钮模式的通知底部偏移。
- 自定义控制中心顶部显示内容（系统默认、大时钟或信号状态栏）、日期间距、红色“1”、运营商文本、信号图标样式、双卡标签（含顶部信号栏双卡文字的镂空与描边样式）、独立电池百分比位置与顶部区域高度。信号状态栏还可分别自定义两张卡的移动网络类型，并在 5GA 时缩小字母「A」。
- 在“状态栏与控制中心 → 控制中心顶部按钮”中调整图标缩放、横屏显示及背景材质，支持纯色、高级材质和柔光玻璃；柔光玻璃可独立调参或跟随全局参数。
- 自定义新式控制中心 WLAN、数据网络、媒体、亮度与音量磁贴的竖屏与横屏独立布局，支持磁贴圆角平滑度调整、小磁贴自动补位、隐藏媒体来源图标、媒体大封面（自动取色，大屏横屏平板可用）、多页垂直分页与侧边指示条、专注模式控制卡片及还原布局。
- 从磁贴目录中选择上部面板项目并记忆磁贴尺寸，新增“快捷连接”卡片，可将 Wi‑Fi、移动数据、蓝牙、热点等集中到同一张卡片并单独调整圆角；编辑页提供系统风格图标与当前媒体封面、标题预览；顶部按钮可移至底部，并分别保存上下位置的图标缩放、圆角与间距。
- 将多枚磁贴组合成可展开的分组，分别配置槽位、激活颜色、展开布局与点按行为。可保存多组配置，并拖入控制中心上部布局。
- 调整音量面板的模糊、玻璃强度、背景透明度、圆角与音量条宽高。
- 使用内置或用户预设，通过 JSON 或二维码分享通知、控制中心、经典控制中心、柔光玻璃与清透磨砂配置。

### 超级岛、状态栏与手势提示条

- 自定义状态栏时钟格式，预览双行字号、行距与对齐方式。第二行可显示估算电池功率（W），净充电时带加号。
- 调整超级岛宽度、大小岛间距、收起状态的平滑轮廓和背景材质。
- 为展开的超级岛单独调整柔光玻璃参数，并可使用全局柔光玻璃设置。展开态还可改用液态玻璃，调节采样、折射与色散，并叠加可自定义的线性渐变。
- 可同时显示两个收起态小岛，长按展开全部超级岛；横屏时可将收起态或展开态超级岛左移，并调节偏移。
- 移除部分焦点通知与超级岛白名单限制，调整通知背景和媒体卡片，支持 Quick Share（快传）接入小米超级岛，并提供普通、焦点与媒体通知模拟。
- 双卡信号可选系统或模块提供的堆叠样式。支持在录屏期间隐藏超级岛。
- 自定义状态栏秒数、双排信号、网络类型文本、图标显示、缩放、位置和间距。
- 支持时钟右侧图标布局：可将勿扰、闹钟、网速、蓝牙等选定图标移至状态栏时钟右侧，并调节与时钟的距离、图标间距、缩放及垂直偏移；专注模式下还可用当前模式的图标替换状态栏勿扰图标。
- 调整全局手势提示条的样式与尺寸。
- 可为系统手势提示条添加模糊效果。

### 锁屏、音乐与壁纸

- 锁屏编辑器支持柔光玻璃与渐变玻璃时钟，以及可调阻力、速度、回弹、模糊和揭示时机的上滑解锁过渡。
- 自定义锁屏时钟外观、水平位置与景深效果。“时钟避让”让大时钟数字随壁纸主体轮廓自适应拉伸，并处理与景深效果的冲突。
- **锁屏时钟字体自定义**：在时钟字体库导入、预览本地 TTF / OTF 字体，或将已导入的字体转换为纯数字字体。导入后可在息屏与锁屏编辑器的「字体」列表中选择。
- 调整充电文本、自定义底部文本、底部快捷方式、底部手势提示线（含材质、宽高缩放、偏移与解锁提示动画）、指纹图标与密码输入外观。
- 自定义锁屏编辑页背景、模板数量限制、锁屏胶囊及人脸解锁超级岛；提供高德地图导航与锁屏胶囊的联动。
- 锁屏小组件：最多支持两行、共 8 格布局（宽版和高版组件占用多格），可自由组合世界时钟、倒计时、便签、活动圆环、手电筒、天气、电量、日出日落、步数、闹钟、日程和签名图片等组件；支持排序、跟随时钟底部、跟随 3D 倾斜时钟、调整缩放与垂直位置、自定义颜色与材质，以及点击切换手电筒或铃声模式。进入音乐封面或歌词锁屏时，小组件会自动隐藏，退出后恢复。
- 音乐锁屏支持封面、迷你播放器、全屏歌词与简略歌词。黑胶唱片封面支持旋转动画、唱臂唱头、自定义颜色与保留壁纸模糊。简略歌词可搭配任意封面样式，本地歌词可在歌词库管理。
- 锁屏媒体可在经典引擎与内置增强音乐引擎之间切换。增强引擎默认关闭，提供平板布局、沉浸歌词、自动打开音乐锁屏和更多封面样式；切换后需重启系统界面。
- 开启增强引擎后，可启用实验性锁屏导航地图：步行或骑行导航时由高德将地图投到锁屏。导航岛设置提供高德导航超级岛、步行与骑行退出及背屏卡片。
- 配置趣味光栅动态壁纸，导出当前桌面与锁屏壁纸。
- 动态壁纸库支持 MP4、MOV、MKV 和 ZIP，可分组同步、自定义封面、导出 ZIP 或批量下载云端壁纸。导入 `.tendies` 后可离线预览息屏、锁屏和桌面效果，按配色控制显示。首次转换 HEIC、HEIF 或 AVIF 图层需联网下载约 5.3 MB 解码库。
- 导入、管理、预览和启用 HyperChanger 景深壁纸包。
- 在应用全局主题后保留柔光玻璃效果，解除息屏时钟玻璃与叠加材质的 OTA 转换限制。

### 桌面与最近任务

- 为兼容的 HyperOS 4 Rust 桌面添加 Dock，支持纯色、高级材质、柔光玻璃与入场动画。
- 调整 Dock 高度、水平与底部边距、圆角、颜色、透明度和模糊。
- 桌面与 Dock 的柔光玻璃可调整玻璃模糊及光学参数，并可跟随全局参数；Dock 还可选择系统默认参数。文件夹、最近任务有各自的材质设置，可自定义文件夹列数、图标行间距及 Dock 图标垂直偏移。
- 桌面 `8.01.02.9239` 和 `8.01.03.1383` 支持调节文件夹全屏模糊。文件夹内容超出一屏时，可让图标和文字在上下边缘逐渐模糊并淡出。
- 可扫描已安装的 ARM64 桌面，检查 Dock、文件夹和小部件的兼容性。同一应用的多个桌面入口可分别设置图标。
- 适配 Rust 桌面 `8.01.03.1383`，并提供将桌面功能与当前配置固化进系统桌面 APK 的选项；固化需要开启 CorePatch。
- 自定义桌面图标，支持图标包（含未适配应用的标准 `iconback`/`iconmask`/`iconupon`/`scale` 蒙版套用）、逐应用换图标和本地图片导入，可调整裁剪形状、圆角、底色与描边，并支持在桌面内按应用移除系统蒙版而不影响系统全局 AdaptiveIcon 蒙版。应用桌面图标需要 Root 权限；勾选“主题壁纸（`com.android.thememanager`）”作用域后可在应用或恢复图标时免重启全系统热刷新（含状态栏、负一屏、系统设置与最近任务）。
- 自定义桌面应用打开与关闭动画，可预览、保存和分享弹簧曲线预设，并调整阻尼、响应时长、过渡倾角和圆角补偿。
- 支持桌面固定快捷方式的桌面侧独立无蒙版图标（无需系统框架作用域或重启）、将兼容的第三方动态图标包转换为 HyperOS MAML 动态图标，以及静态/快捷方式/动态图标随系统深色模式即时切换（优先使用深色图标包或图标包自带深色资源，未匹配时回退自动压暗）。
- 可尝试为桌面时钟图标启用秒针。该选项需要 Root；公开版本未内置第三方 dynamicicons 资源，缺少资源时无法启用。
- 在图标目录中浏览和搜索 SVG、矢量、MIUIX 与 Material 图标。
- 解除 HyperOS 小部件白名单限制，允许安卓小部件参与堆叠并解锁安卓小部件柔光玻璃背景。
- 可去除旧版米家环境卡的黑底，使其透出柔光玻璃背景；需要米家作用域。
- 隐藏最近任务清除按钮，可选择保留或移除按钮功能。
- Dock 需要同时启用系统框架和桌面作用域，初次使用需手动重启设备。

### 系统设置与背屏

- 背屏歌词可使用锁屏歌词源，支持双语、在线翻译回退、罗马音与文字缩放。
- 自定义系统设置主页与“我的设备”页面的背景、设备卡片（含 ColorOS 风格、样式 4、独立设备详情页与莫奈存储进度条）、LOGO、机型图片及显示的设备参数，并添加模块入口。
- 支持开启系统设置首页双栏模式（含左右比例、仅横屏双栏与强制解锁设置横屏）、标题栏渐变模糊以及首页高级材质悬浮搜索框（可自定义尺寸、图标/文本缩放与材质参数）。
- 使用本地与云端设备参数预设库，预览、下载或应用机型参数配置。
- 自定义系统设置入口文案、图标、模块入口及音效徽标，并调整首页入口图标与文字缩放、行间距；解锁更多自动锁屏与刷新率选项，显示 Google 服务入口及已保存 Wi-Fi 的密码。
- 在兼容设备上解锁 BOSE 调音并自定义音效徽标；该功能仅开放系统方案，不保证音质提升。
- 解锁部分背屏 AI 功能，管理导入的自定义背屏应用，选择背屏音乐控件可用的应用。
- 从背屏右侧向左滑动启动所选应用，并可强制允许所有 Activity 在背屏打开；应用本身仍可能需要适配。
- 自定义背屏壁纸数量上限，修复主题修改与背屏主题、壁纸授权流程的冲突；相关选项需要主题壁纸作用域。
- 在背屏启动网易云音乐原生迷你播放器（适配 9.5.37），支持固定的显示屏 1 投放流程；需要网易云音乐和背屏作用域，并在设备解锁后使用。
- 自定义截屏应用的背屏带壳截图聚焦版与完整样式，支持图片或 ZIP 压缩包导入、预览、命名保存与应用，以及 PNG 图片导出。

### 相机、相册、超级小爱与输入法

- 调整相册顶栏胶囊与底部工具栏。照片信息卡片可按需显示 EXIF、拍摄地点、画质徽章、云同步状态和文件路径。
- 配置兼容相机（含 6.8 版本）的 Leica LCC UI、Xiaomi 18 系列相机功能解锁、去除机型限制、“一瞬”模式及按设备预设库或自定义配置原生焦段。
- Leica Essential 可分别调整 M3、M9 和 M10-R 的拍摄参数。相册编辑器提供 Legendary 本地处理，M9 和 M10-R 可进一步调节本地处理参数。
- 自定义相机水印品牌/机型与特殊尾缀、照片与视频水印库（支持 ZIP 导入导出、解锁全部水印与去除前摄限制），以及自定义快门声（支持本地音频导入与在线预设试听下载）。
- 解锁部分相册编辑水印及 Xiaomi 18 系列编辑功能，实际可用性取决于相册与媒体编辑器版本。
- 为超级小爱悬浮输入框添加柔光玻璃效果，并独立调整材质参数。
- 移除超级小爱输入法的部分黑名单、剪贴板、AI 与语音安全限制。
- 搜狗输入法小米版支持外观、设置标题栏、推广内容与统计上报控制。
- 调节输入法玻璃外观、颜色、圆角、透明度与模糊。

### 拨号、传送门与环境检测

- 自定义拨号盘背景模糊、不透明度、边框宽度与透明度，以及圆角偏移；需要“拨号与通话”作用域。
- 调整传送门背景材质、圆角、展开态高度、悬浮态整体与图标大小，可移除全屏半透明遮罩并保持开发者模式开启；柔光玻璃支持独立参数或跟随全局参数。
- 在传送门设置中按需下载或删除中日英 OCR 模型和运行库。首次下载合计约 8.38 MB，已有完整模型时只需补下约 3.16 MB 运行库。未下载时沿用系统识别。
- “其他 → 环境检测”提供实验性总开关，以及小米信任服务、手机管家中的相关检测调整。总开关默认关闭，子开关在其开启后显示；首次启用前需依次确认页面提示。相关选项需要对应作用域，不保证改变所有应用的环境检测结果。
- 实验性预装隐私拦截针对系统助手与系统安全组件，分别控制上报端点、应用清单与使用统计、设备与 SIM 标识及录屏、录音采集；默认关闭，首次使用需确认页面提示。

### 侧边栏、负一屏与系统应用

- 调整侧边栏柔光玻璃参数并统一各卡片材质，可独立调参或使用全局参数；提供视频工具箱温度限制调整。
- 侧边栏支持双列应用图标、自定义图标数量、列间距、卡片圆角及宽高与图标缩放，可将展开全部应用按钮替换为胶囊形状；优化双列展开动画。平板侧边栏支持工具箱玻璃。
- 负一屏可使用默认、桌面或自定义背景，移除或自定义壁纸模糊，并独立配置小部件柔光玻璃。
- 为省电与电池页面显示温度、健康百分比、更多电池信息和完整耗电统计，并开放兼容设备上的无线充电、低温续航及其他充电选项。
- 通过 Joyose 开放游戏 GPU 设置入口。
- “其他 → 云控”提供默认关闭的实验性总开关，分别控制 HTML 查看器与 Joyose 的云端任务同步拦截；首次使用需确认页面提示。

### 应用底部导航

- 自定义底部导航默认关闭。微信还可调节聊天标题栏、头像和输入栏的柔光玻璃效果。
- 支持 QQ、Apple Music、微博、小红书、小米商城、小米钱包、小米运动健康、瑞幸咖啡、腾讯会议、抖省省、美团、美团外卖、招商银行、微信、拼多多、京东、支付宝、Instagram、Pinterest、Reddit、X 和 GitHub，按应用选择样式、标签和颜色；未读提示等选项随适配能力提供。
- 提供液态玻璃、HyperOS 底部导航栏（基于 MIUIX `GlassNavigationBar` 悬浮玻璃胶囊与独立按钮）、HyperOS 悬浮和 HarmonyOS 悬浮样式。
- 三种悬浮样式可逐应用独立缩放宽高（-100.00%～100.00%，精度 0.01%），设置垂直偏移和圆角（-96～0；0 为默认胶囊，-96 为直角）。背景及已有选中胶囊同步调整圆角。
- 导航栏材质支持全局配方与单应用独立调整，包含模糊、不透明度、折射、高光和色散等参数；可预览并选择让模块导航栏同步使用全局配方。支持全局垂直偏移与单应用覆盖，以及小红书独立发布按钮、微信头像圆角和钱包标签筛选等专用选项。
- 应用底部导航页支持列表与 iOS 风格网格视图切换；主列表仅展示已安装应用及其版本名称，未安装应用移至独立展示页，仅显示应用名与包名。
- 支持停用指定应用的导航适配，并在独立列表恢复；提供 Reddit 独立创建按钮，完善 Reddit、拼多多导航栏滑动进出动画。
- 适配分析基于招商银行 14.4.6、美团 12.68.202、美团外卖 8.85.1 等版本；目标应用更新后需重新验证，构建成功不代表所有页面均已通过实机验证。

### 其他应用与系统更新

- 解除国行 GMS 限制并提供 Google 服务扩展选项；需要“Google Play 服务”作用域。
- 移除小米运动健康表盘的 10 分钟试用限制。
- 强制启用小米互传中的隔空投送可用性检查，并可选择自动、小米互传 XOS 或 Google Quick Share 通道。完整无线能力需要配套 KernelSU 模块和用户自备固件；实际传输仍依赖系统组件、硬件及对端支持。
- 增加屏幕录制帧率与码率选项，自定义录制输出目录。
- 提供快速截屏与任意界面截屏，可设置截图时自动隐藏状态栏，并选择同时隐藏超级岛。
- 自定义小米智能卡的交通卡和门禁卡卡面，支持图片或 ZIP 导入、预览和导出。可调节圆角与色彩，并同步应用到智能卡列表及小米钱包的相关入口卡片。
- 提供多小窗、强制小窗、记住小窗状态与位置、贴边小窗后台活动、音量即时调整、移除高音量安全提示、强制深色模式、原生安装器及关闭每 72 小时强制输入锁屏密码等系统框架选项。
- 可在系统电源菜单原滑条两侧添加功能滑条，分别触发 Recovery、Fastboot、Fastbootd 和 EDL。使用前请确认自己了解这些启动模式。
- 禁用系统更新、移除部分 OTA 限制，并自定义显示的系统与 SOTA 版本。
- 为系统更新界面选择 ColorOS、iOS 或 One UI 风格，自定义背景、标识、版本信息、更新说明卡片、按钮和下载进度条。可单独开启标题栏渐变模糊。

### 模块应用、语言与更新

- 模块与导航栏可预览和切换液态玻璃 26、27，分别调整模糊、背景和选中胶囊的不透明度。
- 基于 MIUIX（并结合 COUI 组件）的设置界面，支持 Hyper / Harmony / ColorOS 界面风格切换、Glass / HyperOS Glass 材质切换、浅色/深色/跟随系统、多种底部导航样式、全局无极 3D 倾斜共享过渡动画与预测性返回动画。首页入口可选 Hyper 或 Color 图标风格并启用 Monet 取色，配色可跟随系统、使用 10 种内置主题之一或自定义。首次引导可预览主要特性，并预先选择外观与配色。
- 新增界面元素预览页，可查看常用弹窗、输入框、按钮、偏好项、滑块和导航组件的样式。
- 通过悬浮玻璃搜索入口，按设置项名称、描述、关键词或应用包名搜索（带分类图标展示），直达具体设置页面；可选择是否在结果中包含模块自身设置。
- 内置简体中文、英文和日文，支持语言包导入、导出与编辑。
- 通过 JSON 或包含支持资源的 ZIP 导入、导出模块设置，导入前预览配置与资源，并在应用内管理需要重启的作用域应用。
- 从 GitHub 或 Gitee 检查模块更新，支持下载后手动安装或使用 Root 静默安装。
- 提供模块总开关、按功能分区的安全停用策略，以及模块日志级别、筛选、保留和 ZIP 导出。
- 在“设置 → 模块安全”提供运行中目标进程列表、手动热重载请求与逐进程结果。当前模块侧尚未完成热重载支持，此入口不能替代需要重启才能生效的操作。
- 日志 ZIP 附带 `environment.txt`，记录设备、系统、模块、框架信息及当前已勾选作用域中的应用版本，便于排查问题。

## 兼容性与要求

| 项目 | 说明 |
| --- | --- |
| 主要适配环境 | 小米 HyperOS 4（Android 17） |
| 最低安装版本 | Android 15（API 35）；不等同于完整功能兼容 |
| 编译 / 目标 SDK | API 37 |
| 模块框架 | Root 与支持现代 libxposed API 的 Vector / LSPosed；最低 API 102，目标 API 102 |
| 原生库架构 | 仅构建 `arm64-v8a`；预编译 `libhyperpatch.so` 位于 `jniLibs`，Dock 与文件夹补丁由 `src/main/cpp` 构建 |
| 可选组件 | 对应功能需要设备上存在兼容版本的目标应用或系统组件 |

应用会检测 `ro.mi.os.version.code`：未检测到 HyperOS 时退出，非 HyperOS 4 时提示风险。检测通过不代表所有 Hook 均与当前系统兼容。

框架适配依据为 [Vector canary-3114](https://github.com/JingMatrix/Vector/releases/tag/canary-3114)（API 102）的公开源码。首页、模块安全与日志环境显示实际连接框架的名称和版本；点击框架卡片可打开对应管理器。更旧版本是否兼容取决于其 API 实现，尚未完成 Vector 真机验证。

框架身份来自当前连接的 libxposed 服务；安装了管理器或启用了 Root 模块不代表 HyperChanger 已连接。点击首页框架卡片或模块安全页的框架信息，可打开对应的独立或寄生管理器。断开连接时会尝试识别启用中的框架；无法确定寄生管理器所属框架时只尝试独立管理器。

## 模块作用域

在 Vector / LSPosed 中启用模块，并按功能选择所需作用域。以下列表与 [scope.list](app/src/main/resources/META-INF/xposed/scope.list) 对应：

| 作用域 | 包名 / 标识 |
| --- | --- |
| 系统界面 | `com.android.systemui` |
| 系统框架 | `system` |
| 系统桌面 | `com.miui.home` |
| 壁纸 | `com.miui.miwallpaper` |
| 系统界面插件 | `miui.systemui.plugin` |
| 息屏显示 | `com.miui.aod` |
| 相机 | `com.android.camera` |
| 相册 | `com.miui.gallery` |
| 相册扩展插件 | `com.hyper.gallery.plugin` |
| 小米相册-编辑 | `com.miui.mediaeditor` |
| 屏幕录制 | `com.miui.screenrecorder` |
| 截屏 | `com.miui.screenshot` |
| 超级小爱输入法 | `com.xiaomi.type` |
| 剪切板与常用语 | `com.miui.phrase` |
| 设置 | `com.android.settings` |
| 系统更新 | `com.android.updater` |
| 背屏 | `com.xiaomi.subscreencenter` |
| 智能助理 | `com.miui.personalassistant` |
| 主题壁纸 | `com.android.thememanager` |
| 小米商城 | `com.xiaomi.shop` |
| 小米钱包 | `com.mipay.wallet` |
| 小米智能卡 | `com.miui.tsmclient` |
| 小米运动健康 | `com.mi.health` |
| Apple Music | `com.apple.android.music` |
| 网易云音乐 | `com.netease.cloudmusic` |
| 微博 | `com.sina.weibo` |
| 小红书 | `com.xingin.xhs` |
| 瑞幸咖啡 | `com.lucky.luckyclient` |
| 高德地图 | `com.autonavi.minimap` |
| 小米互传 | `com.miui.mishare.connectivity` |
| 系统分享 | `com.android.intentresolver` |
| Google Play 服务 | `com.google.android.gms` |
| 小米妙享服务 | `com.xiaomi.xmsf` |
| 小爱语音 | `com.miui.voiceassist` |
| 小米声音 | `com.miui.misound` |
| 小米设置 | `com.xiaomi.misettings` |
| 腾讯会议 | `com.tencent.wemeet.app` |
| 抖省省 | `com.ss.android.ugc.lifeservices` |
| 美团 | `com.sankuai.meituan` |
| 美团外卖 | `com.sankuai.meituan.takeoutnew` |
| 招商银行 | `cmb.pb` |
| 搜狗输入法小米版 | `com.sohu.inputmethod.sogou.xiaomi` |
| 微信 | `com.tencent.mm` |
| QQ | `com.tencent.mobileqq` |
| 拼多多 | `com.xunmeng.pinduoduo` |
| 小米信任服务 | `com.xiaomi.trustservice` |
| 手机管家 | `com.miui.securitycenter` |
| Instagram | `com.instagram.android` |
| Pinterest | `com.pinterest` |
| Reddit | `com.reddit.frontpage` |
| 拨号与通话 | `com.android.contacts` |
| 传送门 | `com.miui.contentextension` |
| X | `com.twitter.android` |
| GitHub | `com.github.android` |
| 京东 | `com.jingdong.app.mall` |
| 支付宝 | `com.eg.android.AlipayGphone` |
| HTML 查看器 | `com.android.htmlviewer` |
| Joyose | `com.xiaomi.joyose` |
| 系统助手 | `com.mobiletools.systemhelper` |
| 系统安全组件 | `com.miui.guardprovider` |
| 米家 | `com.xiaomi.smarthome` |

部分包并非每台设备都有。仅选择实际使用的作用域；声明作用域不保证目标应用的所有版本均受支持。

## 安装与使用

1. 从 [Releases](https://github.com/ColdP/HyperChanger/releases) 下载已签名 APK 并安装。
2. 在 Vector / LSPosed 中启用 HyperChanger，选择所需作用域。
3. 打开模块应用，完成环境检查并阅读首次使用说明与协议。
4. 按需开启功能。根据应用提示，手动使用应用内的作用域重启功能使设置生效。
5. 首次启用桌面 Dock 时，确认已选择系统框架与桌面作用域，并手动重启设备。

“设置 → 模块安全”中的“进程热重载”开关默认开启，用于控制手动请求入口。请求需要已连接且支持相应能力的 libxposed API 102 或更高版本框架。当前模块入口尚未实现允许重载与重建 Hook 的回调，因此不能将此功能视为完整可用的模块热重载；请继续按原提示重启相关应用或设备。不支持、失败或超时时请查看逐进程结果，超时后避免重复提交。

## 预设与语言包

- **通知与控制中心预设**：支持内置和用户预设，长按预设可导出 JSON 或二维码，也可从文件或二维码图片导入。
- **经典控制中心预设**：提供四套内置样式，支持保存自定义方案、JSON 导入导出和二维码分享。
- **柔光玻璃预设**：支持内置与自定义参数预设、JSON 和二维码分享；选择跟随全局参数的表面会使用对应的全局柔光玻璃参数。
- **清透磨砂材质预设**：支持内置与自定义参数预设、JSON 和二维码分享，可同时同步混色、高光描边、控制中心表面阴影与背景参数。
- **模块设置预设**：在“设置”中选择“仅导出配置”（JSON）或“导出配置和资源”（ZIP）。ZIP 包含配置及支持的设置外观、桌面图标、小米智能卡卡面、歌词、截图壳、锁屏素材、导入的锁屏时钟字体、负一屏背景和导航栏材质预览图等本地资源；JSON 不包含文件本体。导入前可预览配置组和资源并确认覆盖。外部图片引用、景深壁纸包等不在导出范围内，迁移时需另行准备；旧预设缺少的应用导航设置会保留当前值。
- **语言包**：内置中文、英文、日文及跟随系统选项。可参考 [languages/example.json](languages/example.json) 创建语言包，在应用内导入、编辑和导出。

不同类型预设使用各自的导入入口。导入后请检查配置，并按提示应用需要重启才能生效的选项。

## 故障排除

| 现象 | 建议操作 |
| --- | --- |
| 修改未生效 | 检查功能开关、对应 Vector / LSPosed 作用域与目标应用版本，按应用提示手动重启相关应用。 |
| Dock 未显示 | 检查系统框架和桌面作用域，确认使用兼容的 Rust 桌面，并已在首次启用后手动重启设备。 |
| iOS 风格通知中心无壁纸 | 检查壁纸来源设置；该功能暂不支持动态壁纸。 |
| 框架显示未连接或管理器无法打开 | 确认 Vector / LSPosed 已运行并启用本模块；离线识别寄生管理器可能需要 Root。无法识别时可从框架通知或已有快捷方式打开管理器。 |
| 热重载不可用或未成功 | 当前模块侧尚未完成热重载支持；确认框架连接、API 102 能力及目标进程状态，并查看结果。请按原提示重启，超时后避免重复提交。 |
| 系统界面反复崩溃 | 在 Vector / LSPosed 或 Recovery 中禁用模块，恢复后逐项排查设置及其他模块冲突。 |
| 某项功能不可用 | 系统或应用实现可能不兼容，请提供设备、系统及目标应用版本反馈。 |
| 预设导入失败 | 确认预设类型、导入入口与导出版本匹配，且文件或二维码完整。 |

提交 Issue 时请附上设备型号、Android / HyperOS 版本、模块与 Vector / LSPosed 版本、目标应用版本、作用域和复现步骤。可从“设置 → 模块安全”导出日志 ZIP，附上相关 Logcat 日志；分享前请检查并移除日志及环境信息中的个人信息。

## 从源码构建

环境要求：JDK 21（与 CI 一致）、Android SDK 37、NDK r30（30.0.16248370）、CMake 3.22.1，以及支持 Android Gradle Plugin 9.2.1 的 Android Studio 或项目 Gradle Wrapper（9.6.1）。[app/build.gradle.kts](app/build.gradle.kts) 将 NDK 路径固定为仓库内的 `.build-tmp/android-ndk-r30`；构建前需在该路径准备 NDK，或建立指向已安装 NDK 的目录链接。可参考 [CI 配置](.github/workflows/android.yml)。

```bash
git clone https://github.com/ColdP/HyperChanger.git
cd HyperChanger
./gradlew :app:assembleDebug
```

Windows PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug
```

Debug APK 输出位置：`app/build/outputs/apk/debug/app-debug.apk`。

`docs/`、`tests/` 与逆向分析产物属于本地维护资料，由 Git 忽略，不随仓库提供。APK 构建只能验证编译与打包，系统 Hook、GPU 材质和目标应用交互仍需在对应设备与版本上验证。

Release 签名通过 Gradle 属性 `releaseStoreFile`、`releaseStorePassword`、`releaseKeyAlias`、`releaseKeyPassword` 配置，密钥应存放在仓库外。签名构建输出至 `app/build/outputs/apk/release/`，发布文件命名为 `HyperChanger-v<VersionName>.apk`，将版本号中的空格替换为连字符，例如 `HyperChanger-v1.2.2.apk`。仓库另提供签名 [Release 工作流](.github/workflows/release.yml)，用于产出按版本命名的签名 APK 并上传为 GitHub Actions artifact。不要提交密钥、密码或构建产物。

## 目录结构

```text
HyperChanger/
|-- app/
|   |-- src/main/java/       Kotlin / Java 模块与界面源码
|   |-- src/main/assets/     语言包、应用导航资源、法律文档与第三方声明
|   |-- src/main/cpp/        Dock、文件夹等 ARM64 原生补丁源码
|   |-- src/main/jniLibs/    预编译 ARM64 libhyperpatch.so
|   |-- src/main/res/        Android 资源
|   `-- src/main/resources/  libxposed 入口、元数据与作用域
|-- hmc-enhanced/            内置增强音乐引擎
|-- hyper-transit/           内置导航岛
|-- ksu-airdrop/             隔空投送配套 KernelSU 模块源码
|-- languages/example.json   语言包模板
|-- gradle/                  Gradle Wrapper
|-- README.md                中文主版
|-- README_en.md             英文版
|-- README_ja.md             日文版
|-- CONTRIBUTING_zh.md
|-- NOTICE
`-- LICENSE
```

## 贡献

欢迎提交问题与改进。参与前请阅读 [中文贡献指南](CONTRIBUTING_zh.md) 或 [English contributing guide](CONTRIBUTING.md)。

## 免责声明

HyperChanger 是社区开发的实验性模块，与小米无隶属或官方授权关系。系统级 Hook 可能造成界面异常、应用崩溃或无法正常启动，且兼容性会随系统与应用更新变化。测试前请备份重要数据，保留通过 Vector / LSPosed 或 Recovery 禁用模块的途径。使用风险由用户自行承担，项目不保证兼容任何特定设备或未来版本。

## 许可证与致谢

本组合分发依据 [GNU AGPL 第 3 版](LICENSE) 提供：HyperChanger 原创文件保留 AGPL-3.0-or-later 授权，导入的新版 HyperMusicCover 为 AGPL-3.0-only，组合分发采用第 3 版。历史授权、第三方版权和修改说明见 [NOTICE](NOTICE)。

- 音乐锁屏、歌词与锁屏胶囊更新自 [HyperMusicCover](https://github.com/zyl6932/HyperMusicCover) 2026-10-30 源码快照（AGPL-3.0-only，部分 Apache-2.0 / GPL-3.0）；保留的旧通知中心代码继续适用原 Apache-2.0 授权。授权与修改说明见 [NOTICE](NOTICE)。
- 增强音乐引擎内置自 [HyperMusicCover-Enhanced 1.2.0](https://github.com/Lewewe/HyperMusicCover-Enhanced)（AGPL-3.0-only），提供平板适配、沉浸歌词与锁屏导航地图等能力。
- 导航岛内置自 [HyperTransitIsland 0.2.0](https://github.com/Amadeusssssss/HyperTransitIsland)（AGPL-3.0-only），提供高德导航超级岛、步行/骑行退出与背屏卡片。
- 收起岛平滑轮廓、大小岛间距及人脸解锁岛相关实现适配自 [HyperIsland 3.1.8](https://github.com/1812z/HyperIsland)（Copyright 2026 1812z，MIT）；完整声明见 [HyperIsland-MIT.txt](app/src/main/assets/licenses/HyperIsland-MIT.txt)。
- 省电与电池、视频工具箱温控去除相关代码参考并适配自 [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler)（多个版本 · AGPL-3.0 / MIT，Copyright 2023–2026 HyperCeiler Contributions）。具体文件遵循各自的许可声明，本次电池与视频工具箱适配源文件为 AGPL-3.0-or-later；详见 [NOTICE](NOTICE)，上游 MIT 声明见 [HyperCeiler-MIT.txt](app/src/main/assets/licenses/HyperCeiler-MIT.txt)。
- 系统设置标题栏渐变模糊适配自 [HyperBackground 1.4.5-beta2](https://github.com/Solomonstery/HyperBackground)（MIT）；完整声明见 [HyperBackground-MIT.txt](app/src/main/assets/licenses/HyperBackground-MIT.txt)。
- 小部件白名单、堆叠与玻璃背景兼容性实现适配自 HyperModifier（GPL-3.0）；完整声明见 [HyperModifier-GPL-3.0.txt](app/src/main/assets/licenses/HyperModifier-GPL-3.0.txt) 和 [NOTICE](NOTICE)。
- 模块设置界面基于 [MIUIX 0.9.5-rc06](https://github.com/compose-miuix-ui/miuix)（Apache-2.0）构建，使用其 HyperOS 风格界面组件、偏好设置、可变符号图标、模糊与玻璃材质组件（`miuix-ui`、`miuix-preference`、`miuix-icons-symbol`、`miuix-blur`、`miuix-material`、`miuix-glass`），并集成 COUI 组件支持 ColorOS 界面风格。感谢 MIUIX 作者与贡献者提供的界面基础；详见 [官方文档](https://compose-miuix-ui.github.io/miuix/) 和 [NOTICE](NOTICE)。
- 感谢 AndroidLiquidGlass / Backdrop 及其他依赖项目；更多信息见应用内开源代码声明。

## Star History

<a href="https://www.star-history.com/?repos=ColdP%2FHyperChanger&type=date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date" />
    <img alt="Star History 图表" src="https://api.star-history.com/chart?repos=ColdP/HyperChanger&type=date" />
  </picture>
</a>
