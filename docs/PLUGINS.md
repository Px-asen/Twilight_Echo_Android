# Android 插件仓库与网易云音源

管理电脑或独立 Server 上的 `.tep` 扩展，请进入 **音乐库 → 选择电脑 → 管理 → Server 扩展**。手机插件与 Server 扩展分别安装在各自主机。

首页的 **网易云音乐 → 接入** 会打开音源管理；也可在 **设置 → 插件与音源** 安装并启用“网易云音乐源”。随后直接在首页点 **登录**，登录同一个网易云账号。

## 首页与流媒体音乐库

- **首页**：确认登录后自动加载每日推荐、私人漫游和私人雷达的歌曲与封面，不必先点进列表。推荐分别调用共享 Provider 的 `fetchRecommendSongs`、`fetchPersonalFm`、`fetchPrivateContent`；分区独立显示加载和失败状态。打开列表复用已加载的批次，私人漫游不会因此跳过一批；点“换一批”主动更新。首页歌单支持长按置顶与取消置顶，按音源和账号记住顺序。
- **音乐库 → 流媒体**：我的收藏（网易云“我喜欢的音乐”）、创建的歌单、收藏的歌单、收藏的专辑、收藏的歌手、最近播放和最近一周听歌排行。
- **歌手与专辑**：歌手页先展示铺满宽度的歌手大图，再展示三行简介（可展开全文），下面切换“歌曲／专辑”。头像和完整简介来自共享 Provider 的 `fetchArtistMetadata`，资料请求失败不影响歌曲加载，可单独重试。收藏专辑可进入完整歌曲列表。播放器和详情页从网易云 CDN 请求最高 1024 像素封面；列表与首页拼图使用独立的 256 像素缓存。
- **歌单与喜欢列表**：每页 100 首，默认保留原平台顺序、重复歌曲和不可用条目。网易云因版权或权限只返回部分歌曲 ID 时，仍可浏览、播放已返回的歌曲，页面同时显示平台总数与实际可读取数量；不会把整张歌单报成 0 首。有 ID 但详情缺失的歌曲保留为不可用条目，正常歌曲不受影响。列表上方可搜索歌名、歌手或专辑，并选择默认顺序／歌曲名称／歌手名称／专辑名称的正序或倒序。排序分别按账号和歌单保存在手机上，不改动云端歌单。搜索或非默认排序会先完整读取这张歌单，再处理与分页；条目不完整或读取失败时显示重试，不展示局部搜索结果。点击歌曲或“播放本页”按当前结果和顺序建立本页队列。
- **账号**：首页和流媒体库的账号按钮直接打开登录页，复用插件中的二维码／账号登录。返回后重新检查账号；退出、切换账号或停用音源会清空私人页面数据，旧请求不能写回新账号。
- **喜欢歌曲**：网易云歌曲的播放器收藏按钮读取、更新同一 Provider 的云端喜欢状态，成功后刷新在线音乐库；本机歌曲仍使用原有本地收藏。
- **原有曲库与播放**：歌曲／专辑／艺术家／歌单页面继续浏览本机或电脑。流媒体页不改变曲库来源，也不覆盖电脑的队列；点击网易云歌曲时切到此手机的共享原生音频链路。

## 搜索与个人资料

在底部 **搜索** 选择音乐库或已启用的音源，输入关键词并完成搜索后，结果上方才会出现 **歌曲／歌手／专辑** 选项；清空关键词后隐藏。切换分类或翻页时，选项保持显示。网易云还保留 **歌单** 分类。歌曲可直接播放；歌手、专辑可进入详情，返回后保留关键词、分类与原来的结果位置。

**音乐库** 搜索手机与已记住的电脑曲库。歌手、专辑结果按完整曲库整理，进入详情可查看全部成员歌曲；歌曲分类保留原有的无损、收藏筛选，切到歌手或专辑不会把合集截成筛选后的部分歌曲。

**网易云** 的歌曲、专辑和歌手支持公开搜索；播放、歌单搜索及查看歌手歌曲使用登录账号。每页 30 项，支持上一页、下一页和失败重试。**其他音源** 使用插件声明的 `searchSongs`／`searchArtists`／`searchAlbums` 与分页接口；当前插件缺少某个分类接口时，会显示“暂不支持”而不混入歌曲结果。切换关键词或分类回到第一页，音源停用后不能继续请求。

首页账号按钮、流媒体库与账号页使用网易云返回的头像。点开账号可查看昵称、完整简介、关注数和粉丝数；退出或切换账号会同步清理和更新资料。图片复用已有的网易云 CDN 缩略图缓存。

音源管理中的“打开音源”也提供歌曲／歌手／专辑分类搜索，并保留发现歌单。首页按当前状态提供接入、启用、登录或重试入口。

## 播放通知与锁屏封面

Android 13 及以上首次打开更新后的应用时，会请求系统通知权限。拒绝后不会在每次启动时重复弹窗；可到 **设置 → 播放通知** 重新开启。Android 12 及以下不弹运行时通知授权框。

播放通知使用 Twilight Echo 图标和“音乐播放”通知渠道。当前歌曲封面异步写入 MediaSession，系统通知与锁屏媒体卡片共享同一张图；支持网易云封面、本地内嵌封面／专辑图以及已连接电脑的预览。切换到无封面的歌曲会清除旧图，快速切歌的旧请求不能覆盖新歌。系统隐私设置和设备厂商的锁屏通知设置仍决定锁屏是否展示媒体卡片。

## 仓库和安装

- 默认读取桌面同一个 `https://plugins.aaapi.fun/plugins.json`（Cloudflare R2 + CDN），也可配置 HTTPS 索引。与桌面端一样先显示缓存或随应用分发的目录，启动和打开“插件与音源”时在后台重新获取（每个进程 10 分钟内最多一次，下载不占用音源调用锁）；失败时保留当前列表，“刷新仓库”会报告错误。索引／包下载允许有限次公共 HTTPS CDN 重定向，禁止内网地址。
- 列表显示索引中的全部插件：已安装的在前，其次是可安装的音源。只有带 `androidRuntime` 的音源插件能在手机上安装；其他插件（灵动岛、歌单桥接、主题等）和尚无安卓版本的音源显示“移动端不适配 · 请在桌面端使用”，不显示安装按钮。
- 使用现有 `plugins.json` 和 ZIP 格式的 `.tep`。Android 入口通过 `androidRuntime` 声明；没有入口或依赖桌面能力的插件显示不兼容原因。
- 安装前展示授权：网络主机、图片与音频 CDN（`mediaHosts`，只有这里允许 `*.域名`）、允许 HTTP 明文的精确主机（`cleartextHosts`），以及 `userServer` 音源登录时填写的服务器。下载后验证索引声明的 SHA-256、包内 ID、版本和 Android 权限。不把 `verified: true` 当成签名认证；自定义仓库的信任来自用户选择的 HTTPS 来源。
- 限制压缩包／解压大小、文件数量与路径，拒绝目录穿越。新版本在暂存区校验，激活成功后原子切换；激活失败恢复原版本及原设置。
- 已安装插件固定来源，更换来源需要先卸载。支持停用、启用、更新和卸载；安装状态保存在应用私有目录。
- NCM 随 APK 提供，远程索引不能覆盖这个内置身份。桌面插件仓库原有的“排除内置 NCM”规则保持不变。

## 插件仓库音源（ABI v2）

音源插件可在插件仓库（`Twilight-Echo-plugins`）中同时维护安卓版本：同一个插件 ID、同一个 `.tep`，包内附带由桌面源码构建的 `android.mjs`，`plugin.json` 用 `androidRuntime`（`apiVersion: 2`）声明入口和授权主机。相关插件开发规范见主仓库 [插件系统规范](https://github.com/Px-asen/Twilight_Echo/blob/main/docs/twilight-echo-plugin-spec.md)。

“打开音源”按插件注册的 `ui` 声明生成页面，规则与桌面在线首页相同：

- **栏目**：`ui.streamingSections` 中插件实现了的方法。未登录时只在 `streamingHome.requiresLogin === false` 时显示，且跳过需要登录的栏目；登录后追加“我的歌单”（`fetchUserLibrary`，“我喜欢”排第一）。打开音源、登录和退出后自动加载第一个栏目。
- **搜索**：能力含 `search` 且实现 `searchSongs` 时才显示，按插件返回的 `total` 翻页。歌单优先用 `fetchPlaylistTracksPage` 分页，其次 `readPlaylistImportPage`，都没有时一次读取整张歌单。
- **登录**：`authType: 'qr'` 显示宿主生成的二维码，每 5 秒按插件的 `qrStatusCodes` 自动检查，最长 10 分钟；过期、被拒绝或失败时提示刷新。`oauth`（如 YouTube Music）另有“在浏览器中授权”，只打开 HTTPS 地址。`settings`（如 Navidrome、Jellyfin）填写服务器地址和账号后调用 `loginWithServer`，只授权这一台服务器，局域网和 HTTP 地址也可以。账号输入只留在内存。
- **插件设置**：插件注册的设置面板列在账号页下方。表单规则与桌面一致：最多 40 个字段，支持文本、密码、网址、选择和开关，提示必填项，已保存的密码不回显。保存后重新检查账号。
- **播放**：歌曲以 `provider://<音源 ID>/<歌曲 ID>?t=…` 进入队列，播放时再由插件解析地址；需要登录或会员的歌曲由插件报告原因。`twilight.ui.notify()` 的提示显示在当前页面。
- **QQ 音乐“我喜欢”**：登录后，播放器和 4×2 桌面小组件的爱心对应 QQ 音乐账号里的“我喜欢”。已安装旧版音源的用户请在 **设置 → 插件与音源 → QQ 音乐音源** 更新到 0.4.7 或更高版本，无需卸载。

二维码显示在手机上，需要用另一台设备上的 App 扫描，或截图后在 App 的扫一扫里从相册识别（是否支持取决于该 App），与网易云相同。

### 双语歌词

在歌词页底部打开 **译文**。QQ 音乐等音源插件可在 `getLyrics` 中用 `lyrics` 返回同步原文，用 `translatedLyrics` 返回可选的同步译文。播放器按时间戳对齐两份歌词。译文取决于曲目和音源提供的数据。

- **Subsonic／Navidrome** 会使用服务器返回的第一条有效同步译轨。服务器需支持 OpenSubsonic 的 `getLyricsBySongId` 增强歌词，并将该轨标记为 `translation`。
- **WebDAV** 同目录下的 `曲名.lrc` 对应原文，`曲名.translated.lrc` 对应译文。例如 `Sparkle.flac` 可以搭配 `Sparkle.lrc` 和 `Sparkle.translated.lrc`。

已经安装 Subsonic／Navidrome 或 WebDAV 的用户可以在 **设置 → 插件与音源** 更新对应的内置插件。

## 运行边界

`:plugin-host` 在独立的 **isolated UID** 服务进程中运行 QuickJS，不能直接访问应用文件、账号或网络。主进程只暴露受权限检查的 JSON 能力：独立设置、指定 HTTPS 主机、NCM 网关和少量纯数据工具。

每次调用最多 60 秒，进程 Java／原生分配合计超过 96 MiB 时终止该插件进程；下次调用重新连接和激活。脚本、参数、结果与宿主返回值按最多 64 Ki 字符分块通过 Binder，单次传输最多 12 Mi 字符；HTTP 响应仍限 8 MiB。异常不会重建主播放器或音频引擎。

账户 Cookie 与插件设置使用 Android Keystore AES-GCM 加密，并以插件 ID 绑定；不参与云备份或设备迁移。卸载删除这些设置。账号输入不保存到 Compose 的状态恢复数据。

移动 ABI v1 使用串行宿主 IO：插件预先打包为 ES2015 IIFE，通过 `globalThis.__TWILIGHT_PLUGIN__` 暴露 `activate()`、`call({method,args})`。异步语法由 esbuild 降级，使用随包的 serial Promise 适配；不支持 Node、动态模块下载、Electron UI、原生 DSP 插件或桌面主题注入。

ABI v2（插件仓库音源）通过同一个全局对象的 `invoke()` 处理 `activate`、`call`、`command`、`resolveMedia`、`deactivate` 和 `ping` 请求，返回 `{ok, value, notices}`。`activate` 额外返回 `ui` 声明和设置面板。

## NCM 复用与音频链路

`resources/plugins/ncm-provider/index.mjs` 是桌面与移动端共享的唯一网易云 Provider 实现。主仓构建脚本复用 `@neteasecloudmusicapienhanced/api` 的端点模块，Android 仅提供 HTTP、weapi／eapi／xeapi 加密和安全存储适配。第三方许可证随 `.tep` 分发。

支持二维码、手机验证码、手机密码、邮箱密码登录入口。二维码由本机生成，用户检查扫码状态；真实登录与会员权益由网易云决定。Android 不提供桌面网页登录窗口、第三方灰色音源解锁或云盘上传。

播放队列保存稳定的 `provider://ncm/<songId>` 引用，而不是短期 CDN URL。解码器各自解析地址和建立可取消 Range reader；403 时尝试重新解析，同一文件版本才能续读。

```text
共享 NCM Provider → Android 网易云网关 → 授权 CDN Range
  → JNI seekable input → FFmpeg → 共享 C++ DSP → AAudio
```

支持 Seek、预加载和下一首。歌词通过共享 YRC／LRC 解析器转换后交给现有手机歌词链路；音频不退回 MediaPlayer。

## 更新共享实现

在相邻主仓 `../Twilight_Echo` 运行：

```powershell
node scripts/build-android-plugins.mjs
node --experimental-strip-types --test src/core/plugins/mobileRepository.test.ts
```

在 Android 仓运行：

```powershell
.\gradlew.bat syncAndroidPlugins
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
```

提交 `plugin-host/src/main/assets/plugins/` 下的生成资产。源入口在主仓 `sdk/plugins/`；仓库策略在 `src/core/plugins/mobileRepository.ts`。不手工编辑 `repository.js` 或 `.tep`。
