# Android 平台 DVC（直接音量控制）可行性评估

> **评估结论（Executive Verdict）：现阶段不建议将基于 `DynamicsProcessing` / `AudioTrack` 的模拟 DVC 作为默认功能或 M1 实验开关上线。**
>
> 原因在于 Twilight Echo 现有音频架构已经通过 **C++ 64/32-bit 浮点高精度 DSP 余量管线**、**USB 直连（`libusb`）真硬件音量** 以及 **Android 14+ 位元完美直通（`usbPcmPassthrough`）** 从源头覆盖了 DVC 试图解决的音质痛点；强行引入 `DynamicsProcessing` 会破坏 AAudio `EXCLUSIVE` / MMAP 低延迟通路、违反 `usbPcmPassthrough` 契约，且在国产 OEM ROM 的蓝牙 Offload / 厂商音效链路下存在严重的音量跳变与被覆盖风险。现阶段推荐采用 **“C++ 浮点余量 + ReplayGain / Loudnorm 标准化 + 蓝牙绝对音量 / 系统高音量使用指引 + USB 独占硬件音量”** 的零风险方案，并在此保留未来针对 `AAUDIO_SHARING_MODE_SHARED`（有线/蓝牙）的可选原型设计规范。

---

## 1. Poweramp 式 DVC 的原理与它试图解决的问题

在传统 Android 音频播放路径中，第三方播放器（如 Poweramp）引入 DVC（Direct Volume Control）主要针对两个系统级限制：

1. **AudioFlinger 混音器压缩（DRC）与截断失真**：部分早期或定制 Android ROM 在 AudioFlinger 混音阶段启用了防削波软限幅器（Limiter/MBC）或对低系统音量下的 16-bit PCM 做数字衰减；当用户开启正向 EQ 增益或音量未拉满时，信号在进入蓝牙编码器或板载 DAC 前就会被系统动态压暗或损失有效位深。
2. **系统音量步进粗糙**：默认 Android 媒体音量通常只有 15 级（蓝牙 AVRCP 也常为 15–16 级），难以做精细电平微调。

典型 DVC 实现方式是：
- 依赖 `android.media.audiofx.DynamicsProcessing`（API 28+）或自建 `AudioTrack` 绑定有效的 `audioSessionId`，在应用层接管增益并尝试抑制系统默认 Limiter / MBC；
- 在蓝牙场景下往往要求用户在系统开发者选项中关闭「蓝牙绝对音量（Disable Absolute Volume）」，将蓝牙耳机端放大倍率固定后完全由手机端 `DynamicsProcessing` 控制音量。

---

## 2. Twilight Echo 现有音频栈逐路径代码级对比分析

基于当前仓库源码检查，Twilight Echo 在 Android 上共有三条实质输出路径，每条路径与 DVC 的关系截然不同：

### 路径 A：`usb-direct`（`libusb` UAC1 / UAC2 独占直连）
- **源码依据**：`../Twilight_Echo/audio-engine/output/usb/LibusbOutputBackend.cpp`（`fcntl(..., F_DUPFD_CLOEXEC)` + `libusb_wrap_sys_device`）、`native-integration/.../usb/AndroidUsbDirectHost.kt`、`native-integration/.../usb/UsbDirectProfiles.kt`。
- **分析**：此路径完全绕过 Android AudioFlinger 与系统 Audio HAL，PCM/DoP/Native DSD 帧直接由 `libusb` 等时传输写入 DAC 端点。`android.media.audiofx.DynamicsProcessing` 对该路径 **完全无效（零作用）**。
- **既有替代**：Twilight Echo 已实现 UAC1 / UAC2 Feature Unit **真硬件音量与静音控制**（`AndroidUsbDirectHost.readHardwareVolume` / `setHardwareVolume`，以 `1/256 dB` 步进直接调节 DAC 芯片或模拟级衰减），在不损失数字动态范围的前提下实现了比软件 DVC 更彻底的硬件级音量控制。

### 路径 B：`usbPcmPassthrough`（Android 14+ `MIXER_BEHAVIOR_BIT_PERFECT`）
- **源码依据**：`native-integration/.../AndroidUsbPcmPolicy.kt`、`native-integration/.../NativeAudioEngineAdapter.kt`（`gain.effective == 1.0` 强校验）、`native-integration/.../NativeDspConfig.kt`（禁用了改变样本的 DSP、抖动与前置余量）、`../Twilight_Echo/audio-engine/core/AudioPipeline.cpp`（`!processingRequiresPcm`）。
- **分析**：Bit-Perfect 旁路混音器模式明确要求音轨数字样本零修改且应用增益严格等于 `1.0`。向该流挂载任何 `AudioEffect`（包括 `DynamicsProcessing`）都会破坏位元精确性，直接导致系统拒绝或失效 `MIXER_BEHAVIOR_BIT_PERFECT`。

### 路径 C：`oboe` / AAudio 系统输出与 OpenSL ES 回退（有线耳机 / 蓝牙 / 扬声器）
- **源码依据**：
  - `../Twilight_Echo/audio-engine/output/android/OboeOutputBackend.cpp`：当前使用 NDK `AAudio` C API（非 `oboe::AudioStream` 包装），在 `openAAudioStreamWithMode()` 中以 `AAUDIO_FORMAT_PCM_FLOAT`（32-bit 浮点）打开音频流，且 **全程未调用 `AAudioStreamBuilder_setSessionId`**，因此 C++ 引擎和 Kotlin 层均不持有系统的 `audioSessionId`（全工程仅面向废弃开发调试的 `MediaPlayer` 回退路径在 `NativeAudioEngineAdapter.kt` 绑定过 `Equalizer(0, mp.audioSessionId)`）。
  - `../Twilight_Echo/audio-engine/core/AudioPipeline.cpp`（`AudioPipeline::render`）：所有用户 DSP（`headroomEnabled` / `headroomGainDb`、10/32 段均衡器、卷积校正、动态 EQ、多段压缩、`truePeakLimiter`、`safetyClamp`）均在高精度浮点域完成，随后在 WSOLA/pull 之后执行带平滑斜坡的 `volume` 缩放与 `std::clamp(..., -1.0, 1.0)`，最后才输出至 `AAudio` `PCM_FLOAT`（或 `OpenSL ES` `bridge-pcm`）。
- **分析**：由于进入 AudioFlinger 之前已经过 `truePeakLimiter` 与 `headroom` 余量保护且采用 32-bit `PCM_FLOAT` 提交，Twilight Echo 在内部 DSP 阶段 **不存在 16-bit 截断或未保护削波**；剩下的差异仅来自系统音量未拉满时的 AudioFlinger 混音器行为及蓝牙端绝对音量设置。

---

## 3. 强行引入 `DynamicsProcessing` DVC 的技术代价与兼容性风险

若在当前架构上强行实现 Poweramp 式 DVC，必须承担以下高代价与不可控风险：

1. **破坏 AAudio `EXCLUSIVE` 与 MMAP 低延迟fast-track 通路**：
   - Android AudioFlinger 架构规定，凡挂载了 `AudioEffect`（包括 `DynamicsProcessing`）的会话流无法走 `AAUDIO_SHARING_MODE_EXCLUSIVE` 或硬件 MMAP 低延迟直通路径，系统会强制降级到普通 `SHARED` Mixer 线程，反而增加缓冲延迟和混音重采样开销。
2. **原生 C++ / JNI 侵入式改造**：
   - 必须修改 `OboeOutputBackend.cpp` 通过 `dlsym` 动态加载 API 28+ `AAudioStreamBuilder_setSessionId(builder, AAUDIO_SESSION_ID_ALLOCATE)` 与 `AAudioStream_getSessionId`，并将 `sessionId` 贯穿 `OutputBackend -> AudioPipeline -> TwilightAudioEngine -> TAE_GetPlaybackInfo -> NativeAudioEngineAdapter -> android.media.audiofx.DynamicsProcessing(0, sessionId, config)`。对于仅解决系统 `SHARED` 通路音量余量而言，跨层复杂度与维护面过高。
3. **国产 OEM ROM 碎片化与蓝牙 Offload 冲突**：
   - 小米 HyperOS、OPPO ColorOS、vivo OriginOS 与三星 OneUI 的蓝牙 A2DP Offload 与厂商级音效（杜比全景声 / OReality / Dirac / 听觉保护 DRC）经常绕过、忽略或覆盖应用级 `DynamicsProcessing` 的全局增益配置。
   - 蓝牙设备连接/断开或切回外放时，若未能同步撤销 `DynamicsProcessing` 的补偿增益，极易引发 **突发满音量爆音**；且绝大多数普通用户默认开启了「蓝牙绝对音量」，直接按 DVC 假定操作反而会导致音量过小或失效。
4. **焦点衰减与语义冲突**：
   - `PlaybackGain.ducked`（导航语音播报时瞬时降至 `0.25x`）与 `TwilightMediaSessionService` 来电恢复均通过 `AudioPipeline::setVolume` 实现；若叠加 `DynamicsProcessing` 全局增益，必须额外处理两条增益曲线的并发原子性与恢复时序。

---

## 4. 现阶段推荐方案与未来可选原型边界

### 4.1 现阶段推荐方案（M1–M3 落地策略）
1. **源头余量与响度一致**：继续发挥 `AudioPipeline` 浮点 DSP 前置余量（`headroomEnabled`、`truePeakLimiter`、`safetyClamp`）和 M1 新增的 `libebur128` `loudnorm` / ReplayGain（`DspModuleCatalog.kt` + `TAE_AnalyzeLoudness`）能力，确保各曲目在离开应用前保持一致的无削波数字电平。
2. **明确的用户诊断与设置指引**：在「设置 → 音频与 DSP」的蓝牙/系统输出说明中给出可操作建议：
   - **蓝牙听歌**：建议保持系统「蓝牙绝对音量」开启（让手机端输出满幅浮点 PCM，由蓝牙耳机内部的模拟/数字功放分级衰减），从而获得最佳信噪比；仅在个别耳机步进过大时才考虑调整系统选项。
   - **有线直推**：建议将手机媒体音量置于较高档位（70%–100%）并用耳机线控/耳放旋钮调音，或直接使用「USB 直连独占 (`usb-direct`)」的 UAC1/UAC2 硬件音量面板。
3. **保留真硬件音量**：继续以 `usb-direct` Feature Unit（`1/256 dB` 硬件步进）作为追求无损硬件音量控制用户的首选路径。

### 4.2 未来可选实验原型规范（仅当实测明确需要时再立项）
如果后续针对特定有线耳机或非绝对音量蓝牙设备立项实验性 `DvcSessionBridge`，必须严格遵守以下前置门禁条件：
1. **严格限定生效路径**：仅在 `API >= 28`、非 `usb-direct`、非 `usbPcmPassthrough`、非 `bridge-pcm`（OpenSL ES 回退）且实际运行于 `AAUDIO_SHARING_MODE_SHARED` 的有线/蓝牙链路下才允许激活；一旦协商为 `EXCLUSIVE` 或 USB 独占则自动旁路释放 `DynamicsProcessing`。
2. **Session ID 显式隔离**：在 `OboeOutputBackend` 通过 `dlsym` 申请 `AAUDIO_SESSION_ID_ALLOCATE`，流重建或设备变化（`deviceLostCount` 递增）时必须先释放旧 `DynamicsProcessing` 实例再按新 `sessionId` 重建。
3. **默认关闭与异常熔断**：开关默认 `false`；检测到 `DynamicsProcessing.setEnabled(true)` 抛出异常、HAL 返回错误码或蓝牙切歌后会话失效时，立即自动关闭开关并平滑回落至 `AudioPipeline` 软件音量，防止任何满音量冲击事故。
