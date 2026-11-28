# 硬件与系统兼容性测试矩阵

本矩阵面向 Twilight Echo Android 端发版前真机验收与外设兼容回归，覆盖 **代表性 OEM Android ROM**、**USB-C 小尾巴与桌面解码器（DAC）**、**蓝牙编码链路** 与 **Android Auto 车载场景**。所有测试项均直接锚定当前仓库已实现的音频输出契约、权限租约与焦点防护机制。

- **状态标记约定**：
  - `[PASS]`：按预期路径直出或完整通过（含明确契约内的能力上报）。
  - `[PASS-FALLBACK]`：触发预期回退路径（如 AAudio `EXCLUSIVE` 回退至 `SHARED`、`shared_mixer`、DSD 转 PCM，或启用 `OpenSL ES` 兼容输出）。
  - `[FAIL]`：出现无声、爆音/外放、崩溃、采样率不匹配未拦截、断连未安全暂停或媒体键唤醒失败。
  - `[UNTESTED]`：待对应真机或硬件样本补充实测。

---

## 1. 代码层已实现的硬件契约基线

1. **系统输出（`oboe` / AAudio 与 OpenSL ES 兼容回退）**：
   - `OboeOutputBackend.cpp`（`../Twilight_Echo/audio-engine/output/android/OboeOutputBackend.cpp`）使用 NDK `AAudio` C API：`usbPcmPassthrough` 模式下采用 `AAUDIO_PERFORMANCE_MODE_NONE` 并请求整数/浮点格式，普通模式采用 `AAUDIO_PERFORMANCE_MODE_LOW_LATENCY` + `AAUDIO_FORMAT_PCM_FLOAT`；通过 `dlsym` 动态探测 API 28+ `setUsage`/`setContentType`、API 32+ `setChannelMask` 与 API 34+ `getHardwareSampleRate`/`getHardwareChannelCount`/`getHardwareFormat`。
   - 当请求 `exclusive = true` 时先尝试 `AAUDIO_SHARING_MODE_EXCLUSIVE`，失败后自动回退 `AAUDIO_SHARING_MODE_SHARED` 并上报 `perfectReasonCode = "shared_mixer"`。
   - 遇到 `AAUDIO_ERROR_DISCONNECTED` 或 `AAUDIO_ERROR_NO_SERVICE` 时递增加 `deviceLostCount` 并将 `outputReleased = true`；其余流错误递增 `sessionUnderrunCount` / `lifetimeUnderrunCount` 并写入 `diagnostics.lastError`（经 `NativePlaybackSnapshot.kt` 解析进 `AudioSnapshot`）。
   - 当系统启用 `useOpenSlEsFallback = true`（`UserPreferences.kt`）且非 `usb-direct` / 非 `usbPcmPassthrough` 时，`NativeDspConfig.kt` (`nativeOutputRoute`) 与 `NativeAudioEngineAdapter.kt` 将输出路由至 `bridge-pcm`（`"<rate>/2"`，44.1–192 kHz 立体声），由 `OpenslEsBridgeSink.cpp` 通过 `SLAndroidSimpleBufferQueueItf`（优先 `SL_ANDROID_PCM_REPRESENTATION_FLOAT`，不可用时自动降级 `SL_PCMSAMPLEFORMAT_FIXED_16`）输出。

2. **Android 14+ 系统 USB 原样 PCM（`usbPcmPassthrough`）**：
   - `AndroidUsbPcmPolicy.kt`（API 34+）通过 `AudioManager.getSupportedMixerAttributes` / `setPreferredMixerAttributes` 请求 `AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT`，监听 `OnPreferredMixerAttributesChangedListener` 校验租约有效性。
   - 严格约束：`gain.effective == 1.0`（`NativeAudioEngineAdapter.kt`）、`bitPerfect = true`、`!exclusive`、`!sampleRateFamilySync`、`targetSampleRate == 0`、`playbackRate == 1.0`、`crossfadeSeconds == 0.0`、无修改样本的 DSP 节点且 `dither == "off"`（`NativeDspConfig.kt`）。

3. **USB 直连独占（`usb-direct` via `libusb-1.0.29`）**：
   - `AndroidUsbAudioHost.kt` + `AndroidUsbDirectHost.kt` 通过 `UsbManager.openDevice()` 获取文件描述符；`LibusbOutputBackend.cpp` 使用 `fcntl(F_DUPFD_CLOEXEC)` + `LIBUSB_OPTION_NO_DEVICE_DISCOVERY` + `libusb_wrap_sys_device` 绕过 AudioFlinger 与 Android HAL。
   - 支持 UAC1 端点采样率控制、UAC2 时钟源切换、同步 / 自适应 / 显式异步反馈 / 隐式反馈（相邻 capture alternate `usage == 2` 共享时钟 ID）、UAC1/UAC2 Feature Unit 硬件音量（`1/256 dB` 步进与静音）、显式用户确认 DoP（`dopConfirmedDeviceKey`）及 Native DSD（`UsbDsdDevices.kt`：`XMOS 0x20b1`、`Combo384 0x16d0:0x071a` alt 2）。
   - `ACTION_USB_DEVICE_DETACHED` 或 `LIBUSB_ERROR_NO_DEVICE` 立即安全暂停并保持停在已选设备，绝不外放到手机扬声器；`AndroidAudioDeviceAdapter.kt` 在 `ownsUsbOutput()` 为真时抑制因内核驱动卸载触发的假阳性 `AudioDeviceCallback` 移除事件。

4. **蓝牙与有线外设路由及隐私边界**：
   - `AudioDeviceRouting.kt` 与 `AndroidAudioDeviceAdapter.kt` 将设备分类为 `usb_dac`、`wired_headset`、`bluetooth`（`a2dp` / `le_audio` / `call`）与 `speaker`。
   - Android 不对非系统/非特权应用暴露蓝牙协商编码（SBC/AAC/aptX/LDAC/LC3）及编码列表，`AudioSignalSummary` 仅如实显示链路类型而不伪造编码名称。
   - 物理断开（`shouldPauseForDeviceRemoval` / `ACTION_AUDIO_BECOMING_NOISY`）立即触发 `emergencyBrakePause()`。

5. **Android Auto 车载会话**：
   - `TwilightMediaSessionService.kt` + `CarMediaLibrary.kt` 暴露 `MediaLibraryService`（`car:root` → `car:phone:0` 手机曲库 + 已连接桌面库 `car:desktop:<id>:0`），支持 `SEARCH_SUPPORTED` 搜索、100 条/页分页（超过 100 条追加 `"更多歌曲"` 节点），选曲播放强制调用 `selectPlaybackTarget(phone = true)` 走本机 `FFmpeg -> C++ DSP` 管线，拒绝外部任意 URI 注入（`onAddMediaItems` 仅解析服务端登记的 `car:song:*`）。

---

## 2. 代表性 OEM 设备兼容性测试矩阵

| 设备 / ROM / Android 版本 | AAudio Exclusive → Shared | OpenSL ES 回退 (`useOpenSlEsFallback`) | 系统上报采样率 (44.1 / 48 / 96 / 192 kHz) | API 34+ `usbPcmPassthrough` | `usb-direct` OTG 稳定性 | FGS 媒体键唤醒 / 睡眠定时 | 已知 ROM 特性与测试结论 |
|---|---|---|---|---|---|---|---|
| **小米 / HyperOS** (Android 14/15, Xiaomi 14 / Redmi K 系列) | 验证 `exclusive=true` 是否命中 MMAP Exclusive 或回退 `shared_mixer` | 切换开关无爆音/无崩溃，`outputBackend="opensles"` | 检查 `AudioManager.getDevices` 外放与有线/USB 采样率列表 | 验证 `setPreferredMixerAttributes` 是否返回 `BIT_PERFECT` | 关闭“OTG 自动关闭”与系统省电白名单，验证 `libusb` 长时间续播与拔出安全暂停 | 锁屏按线控/耳机 `KEYCODE_HEADSETHOOK` 验证 `TwilightMediaSessionService` Android 15 FGS 抢占与唤醒 | 留意“小米音效/杜比全景声”在系统通路下的重采样与响度叠加 `[UNTESTED]` |
| **OPPO / ColorOS** (Android 14/15, Find X 系列 / 一加) | 检查 `AAUDIO_SHARING_MODE_EXCLUSIVE` 可用性及回退提示诚实性 | 44.1 / 48 kHz 切换播放、Seek 与暂停恢复无卡死 | 检查 44.1 kHz 整数倍族是否被 HAL 强制 48 kHz 重采样 | 检查 `MIXER_BEHAVIOR_BIT_PERFECT` 偏好接受状态与 `usbPcmFormatMatched` | 重点验证 ColorOS **OTG 10 分钟无交互自动关闭** 对 `UsbManager` 租约及断连保护的影响 | 验证后台切歌与 `SleepTimerCoordinator` 到点暂停（含曲末暂停） | 留意 OReality / Dirac 音效对系统通路增益和动态限制器的影响 `[UNTESTED]` |
| **vivo / OriginOS** (Android 14/15, X100 / X200 系列) | 验证内置 Hi-Fi DAC 机型有线口在 AAudio 下的格式与独占回退 | 验证 `bridge-pcm` Float32 与 PCM16 降级路径兼容 | 核对 `getHardwareSampleRate`（API 34+）与设备申报采样率交集 | 验证 USB DAC 插入后系统原样 PCM 偏好协商 | 验证内核驱动 detach/reattach 后系统通话/铃声恢复正常 | 验证后台 `ACTION_MEDIA_BUTTON` 单击 `HEADSETHOOK` 恢复播放 | 留意 OriginOS 后台高耗电管控对长时本地扫描及播放服务保活影响 `[UNTESTED]` |
| **三星 / OneUI** (Android 14/15, Galaxy S23 / S24) | 验证 AAudio MMAP Exclusive 稳定性及无杂音表现 | 验证在 OneUI 音频路由切换（扬声器 ↔ 有线）下 OpenSL ES 回调连续性 | 验证 Samsung UHQA 96/192 kHz 申报与实际输出对齐 | 重点验证 OneUI API 34+ `PreferredMixerAttributes` 对 24/32-bit USB DAC 的支持 | 验证“Separate App Sound（独立应用声音）”未开启与开启时的 USB 独占行为 | 验证 OneUI 息屏锁屏通知与蓝牙 AVRCP 切歌响应 | 留意杜比全景声开启时对系统路径 `outputPerfect` 的限制 `[UNTESTED]` |
| **Google Pixel** (Android 14/15/16, Pixel 7/8/9, AOSP 参考) | 作为 AOSP MMAP Exclusive / Shared 参考基线 | 验证 `SL_ANDROID_PCM_REPRESENTATION_FLOAT` 直通正常 | 验证 API 34+ `AAudioStream_getHardwareSampleRate/Format` 精确上报 | AOSP `BIT_PERFECT` 标准参考行为验证 | Pixel USB-C 端口 OTG 供电与 `libusb_wrap_sys_device` 稳定性 | 验证 `tools/check_native_alignment.py` 16 KiB ELF 页对齐在 Pixel 16 KiB 内核设备上加载全部 `.so` | 参考基线设备，所有 16 KiB 原生库加载与诊断日志环必须全绿 `[UNTESTED]` |

---

## 3. USB-C 小尾巴与桌面解码器（DAC）测试矩阵

| DAC 类别与代表芯片 / 型号 | UAC 协议与同步方式 | 最大 PCM（采样率 / 位深容器） | DoP (`DSD64/128`) | Native DSD | 硬件音量 (`Feature Unit`) | `usbPcmPassthrough` (API 34+) | 热拔插暂停与内核驱动归还 | 测试结论 |
|---|---|---|---|---|---|---|---|---|
| **UAC1 便携小尾巴 / 传统 DAC**（如 Apple USB-C 转 3.5mm、纯 UAC1 解码器） | UAC1 + 端点采样率控制 (`uac == 1`) | 44.1–96 kHz，16/24-bit（验证 `int24` / `int24-in32`） | N/A（仅 PCM） | N/A | 验证 UAC1 Feature Unit 读写与静音状态绑定租约 | 验证 48/96 kHz 16/24-bit 系统原样握手 | 拔出立即暂停不外放；暂停后归还驱动使其他 App 可发声 | `[UNTESTED]` |
| **UAC2 显式异步反馈小尾巴**（CS43131 / ES9038Q2M / ALC5686 等） | UAC2 + 时钟源选择 + 3/4 字节 ISO IN 异步反馈 | 44.1–384 kHz，16/24/32-bit（容器匹配选择与 `sampleRateFamilySync`） | 首次选择须弹出并确认 `dopConfirmedDeviceKey`；播放 DSD64/128 无白噪 | 视 DAC 固件能力（XMOS/Combo384 走 Native，其余回退 DoP 或 PCM） | `1/256 dB` 步进调节无爆音、重连后状态正确刷新 | 验证 API 34+ 44.1/48/96/192 kHz 原样 PCM 与 `gain == 1.0` 拦截提示 | 拔插 `ACTION_USB_DEVICE_DETACHED` 立刻停止 ISO 传输并暂停 | `[UNTESTED]` |
| **UAC2 隐式反馈 DAC**（含共享时钟 ID 的相邻 capture alt `usage == 2`） | UAC2 + `implicitFeedback` 匹配 | 44.1–192/384 kHz | 若支持 DoP 验证无断流 | 若非白名单设备按策略转 PCM 或 DoP | 验证音量控制不干扰隐式反馈端点状态 | 验证系统原样 PCM 兼容性 | 验证 1 秒帧超时故障保护与安全暂停（`lastError` 记录） | `[UNTESTED]` |
| **桌面级 XMOS / Amanero Combo384 DAC**（VID `0x20b1` / `0x16d0:0x071a`） | UAC2 异步高精度时钟 | PCM 44.1–768 kHz (`int32` / `int24-in32`) | 验证 DoP24 传输与 `dsdRatePolicy`（`pcm-fallback` / `exact` / `downrate`） | 验证 `dsd-u32-be`/`le` Native DSD64/128/256 直出与 DSD→PCM 无缝切歌 | 若 DAC 暴露 Feature Unit 则验证硬件衰减；无音量单元时正常降级仅提示 | 验证高采样率支持列表与独占互斥校验 | 暂停/停止调用 `libusb_attach_kernel_driver` 归还系统，热拔绝不外放 | `[UNTESTED]` |

---

## 4. 蓝牙编码与协议链路测试矩阵

> 注：受 Android 权限模型限制，普通应用无法读取实际协商编码（`AudioDeviceRouting.kt:29-30`）。测试蓝牙编码时需在手机「开发者选项」中手动固定目标编码，并核对 Twilight Echo 状态展示与音频通路表现。

| 蓝牙编码 / 协议 | `bluetoothProfile` 预期标签 | 系统混音器与采样率表现 | 音量与绝对音量交互 | 通话/导航中断与断连防护 | 测试结论 |
|---|---|---|---|---|---|
| **SBC** (A2DP 基线) | `"a2dp"` | AAudio `SHARED` 44.1/48 kHz `PCM_FLOAT` 送入蓝牙编码器；`exclusive` 不可用（预期） | 验证开启/关闭“蓝牙绝对音量”下无突发满音量冲击 | 导航瞬时降音 `PlaybackGain.ducked = 0.25x` 后恢复不篡改用户音量；断开触发 `AUDIO_BECOMING_NOISY` 暂停 | `[UNTESTED]` |
| **AAC** (A2DP) | `"a2dp"` | 44.1 / 48 kHz；`AudioSignalSummary` 诚实标注编码不可读（不伪造“AAC”） | 配合 `AudioPipeline` 浮点 DSP 余量（`headroomEnabled` / `truePeakLimiter`）防止编码前削波 | 微信语音 / 来电 `AUDIOFOCUS_LOSS_TRANSIENT` 暂停，挂断后按焦点策略恢复 | `[UNTESTED]` |
| **aptX / aptX HD / aptX Adaptive** | `"a2dp"` | 44.1 / 48 / 96 kHz（Adaptive/HD）；开启采样率家族同步时不强行升频 | 建议保持系统媒体音量高档位以利用耳机端硬件/DAC 衰减 | 多点连接切换（手机 ↔ 平板）发生设备移除时立即暂停不外放 | `[UNTESTED]` |
| **LDAC** (330/660/990 kbps) | `"a2dp"` | 开发者选项锁定 96 kHz / 990 kbps 时，观察 `actualSampleRate`（通常 48 或 96 kHz 取决于 HAL）与 OpenSL ES 回退模式对比 | 高码率下切换 32 段 PEQ + 卷积混响无 XRUN（检查 `sessionUnderrunCount`） | 切换远距离断连或手动关耳机立即暂停且 `deviceLostCount` 计数正常 | `[UNTESTED]` |
| **LE Audio (LC3)** | `"le_audio"` | `TYPE_BLE_HEADSET` / `TYPE_BLE_SPEAKER` / `TYPE_BLE_BROADCAST` 路由识别正确 | 验证与经典 A2DP 切换时 `AndroidAudioDeviceAdapter` 同耳机多 profile 去重逻辑（`identityOf`） | 验证 LE Audio 单耳摘下/断开及 SCO 通话切换恢复不卡死 AAudio | `[UNTESTED]` |

---

## 5. Android Auto 车载兼容性测试矩阵

| 测试场景 | 测试环境（DHU 桌面仿真器 / 实车有线 / 无线 AA） | 验证步骤与预期行为 | 源码依据 | 测试结论 |
|---|---|---|---|---|
| **根目录与来源浏览** | DHU & 实车车机 | 打开媒体浏览验证 `car:root` 下展示 `"此手机的音乐"` (`car:phone:0`)，连接桌面端后动态出现 `car:desktop:<id>:0` | `CarMediaLibrary.kt:36, 65-74` | `[UNTESTED]` |
| **分页加载（>100 首曲目）** | DHU（注入 >= 120 首本地曲目） | 验证 `pageSize > 100` 时按 99 条截断并追加 `"更多歌曲"` 虚拟目录，翻页无重复/遗漏 | `CarMediaLibrary.kt:79, 95-97` | `[UNTESTED]` |
| **车载搜索** | DHU & 实车语音/键盘 | 验证 `SEARCH_SUPPORTED` 生效，搜索本地曲库与已连接桌面曲库并返回可播条目 | `CarMediaLibrary.kt:37, 101-120` | `[UNTESTED]` |
| **桌面遥控切回本机播放** | 手机先切至桌面遥控模式，再在车机点播 | 选曲调用 `selectPlaybackTarget(phone = true)` 切回手机本机 `FFmpeg -> C++ DSP` 播放，不误控电脑扬声器 | `CarMediaLibrary.kt:138` | `[UNTESTED]` |
| **离线隧道/断网与安全边界** | 断网状态下播放已缓存/本地曲目；尝试传入非登记 `mediaId` | 本地曲目与离线下载可正常解码播放；非法外部 URI 在 `onAddMediaItems` 被拒绝 | `CarMediaLibrary.kt:122-128` | `[UNTESTED]` |

---

## 6. 验收执行与诊断快照采集流程

1. **构建与静态对齐校验**：
   ```powershell
   $env:JAVA_HOME = "C:\Users\XOS\.jdks\jbr-21.0.11"
   $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
   .\gradlew.bat :verifyPortableCore :app:assembleDebug --console=plain
   python tools/check_native_alignment.py app\build\outputs\apk\debug\app-debug.apk
   ```
2. **原生链路与输出基线自动化测试**（连接真机或 Android 模拟器）：
   ```powershell
   .\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.twilightecho.android.app.NativeAudioChainTest
   ```
3. **人工外设验收与诊断快照导出**：
   - 在目标设备上依次测试：`外放 -> 有线/OpenSL ES 回退 -> 蓝牙耳机 -> USB 小尾巴/桌面 DAC (usbPcmPassthrough / usb-direct)`。
   - 若任一设备出现异常，进入「设置 → 音频与 DSP」点击 **导出音频诊断快照**，记录导出的匿名设备型号、Android API 级别、`AudioSnapshot`（含 `outputBackend`、`actualSampleRate`、`actualSampleFormat`、`deviceLostCount`、`sessionUnderrunCount`、`lifetimeUnderrunCount`、`diagnosticLastError`）以及 `TAE_GetDiagnosticLog` 最近 128 条原生事件日志，并将对应行列更新为 `[PASS]` / `[PASS-FALLBACK]` / `[FAIL]` 附于发版报告。
