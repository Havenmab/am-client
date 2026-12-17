# 接入 sing-for-android（实时人声分离）可行性调研

对象：https://github.com/22cms/sing-for-android （GPL-3.0，40★）
结论先说：**技术上可行，但不要照搬它的 Xposed 形态，也不要一上来做实时。**
建议路线：**离线预处理（整曲跑一次，缓存人声/伴奏）+ 后期再接实时**。

---

## 1. 上游项目是什么

LSPosed/Xposed 模块，给**官方 Apple Music**（com.apple.android.music，7.0.0-beta 1607+）补上 iOS 独占的
Sing 模式：用神经网络把人声与伴奏分离，实时衰减其中一轨。

- 分离模型：MDX-Net 家族（Kim Inst / UVR MDX-NET 1-9703 / Karaoke / Karaoke 2，FP16/FP32/QDQ16）、
  Oppo Band-SCNet（48 kHz 轻量）、VR Arch（SP-UVR-3B-44100）、Apple Vi-NNet（参考引擎）
- 推理后端：ONNX Runtime + Qualcomm QNN（Hexagon HTP/NPU）、MNN（OpenCL/Vulkan GPU、NNAPI）、多线程 CPU 回退
- 变调：Rubber Band R3（保留共振峰），R2 备用
- 模型与运行时**不在 APK 内**：从 HuggingFace（Francasio/sing-android-weights-db）按需下载

关键实现事实（读源码确认）：

| 项 | 事实 |
| --- | --- |
| 接入方式 | 反射挂钩官方包 ExoPlayer 里的 VocalsAudioProcessor（replaceOutputBuffer），不是标准 AudioProcessor 实现 |
| JNI 符号 | Java_org_francasio_sing_audio_StftEngine_* 等，**按类名绑定**（可保留同包名复用） |
| 实时参数 | 分块 261,120 帧（≈5.92 s @44.1 kHz）、交叉淡化 1 s、预滚 ≈10.8 s、环形缓冲 ≈23.7 s；目标 **≥1.4× realtime** |
| 采样率/位深 | 44.1/48/96/192 kHz；16/24/32-bit int 与 float（自带 speex 重采样） |
| 依赖体积 | onnxruntime-android-qnn:1.29.0 + qnn-runtime:2.51.0 + 自编译 MNN（jniLibs）+ 模型（每个数十 MB） |
| SDK/ABI | minSdk 30；armeabi-v7a / arm64-v8a / x86_64 |
| 许可 | **GPL-3.0** |

## 2. 我们客户端的情况（决定可行性的那几点）

| 项 | 我们 | 影响 |
| --- | --- | --- |
| 许可 | AGPL-3.0-only | 与 GPL-3.0 组合可行（组合后整体按 AGPL 分发），需补 THIRD_PARTY_NOTICES 与源码提供 |
| 播放 | Media3 ExoPlayer + 自研解密/落地文件 | 音频到 PCM 后完全由我们控制，**不需要 hook 官方包**（与上游最大的不同） |
| 音频链 | MusicService 里已有 DefaultAudioSink.DefaultAudioProcessorChain(TenBandEqualizerProcessor, SilenceSkipping, Sonic) | 插一个 KaraokeVocalProcessor 即可，**现成插入点** |
| 已有先例 | TenBandEqualizer 就是 BaseAudioProcessor 子类 | 处理器写法有模板，约 200–300 行 |
| minSdk / ABI | 31 / **arm64-v8a only** | 只用编 arm64，省很多体积与适配 |
| 已有 UI 状态 | PlayerStateContainer.karaokeLevel / karaokeResumeLevel（0…1，带持久化） | 滑块与档位已经有了，只差“接上音频” |
| 构建 | 本机跑不了 Gradle，全走 GitHub Actions | native 编译必须进 CI（NDK 27 已在 workflows 里可用） |

## 3. 两条接入路线

### 路线 A：实时处理（照搬上游形态）

    ExoPlayer 解码 → KaraokeVocalProcessor(BaseAudioProcessor)
                     ├─ 分块送 AiStemSeparationEngine（MNN/ORT 后端）
                     ├─ 按档位混音（衰减人声或伴奏）
                     └─ 输出 PCM → AudioTrack

- 优点：拖动档位立即生效，与上游体验一致。
- 硬性要求：推理必须 **≥1.4× realtime**，否则会饿死播放下溢（上游用 250 ms 饿死回退原文兜底）。
- 风险：中低端机 CPU 回退跑不动 MDX-Net；NPU 只有骁龙 Hexagon（+QNN/FastRPC）可用，天玑/其它只能 GPU(MNN)/CPU。
- 内存：环形缓冲 ≈23.7 s × 48 kHz × 2ch × 4B ≈ 9 MB，加模型常驻（数十 MB）。

### 路线 B：离线预处理（推荐先做）

我们本来就把整曲解密落地（CadencePlayback 的 landed .m4a）或整段流缓存，可以在**后台**对整曲 PCM 跑一次分离，
按曲目缓存“人声/伴奏”两轨（或一份已衰减的成品），播放时用处理器读缓存或直接换音源。

- 优点：不要求实时；可单线程慢慢跑（一首 4 分钟歌 CPU 约 1–3 分钟）；失败可回退原音轨；功耗/发热可控。
- 缺点：首次要等（需要进度 UI 与“处理中先播原声”）；缓存体积 ≈ 原曲 2 倍（可只存伴奏轨，进一步压成 AAC）。
- 与我们的工程契合度高：正好落在已有的“整曲准备（preparePlayback）”流程里。

## 4. 可复用 / 需改写清单

| 上游文件 | 行数 | 复用 | 说明 |
| --- | --- | --- | --- |
| audio/AiStemSeparationEngine.kt | 1401 | ✅ 基本直接复用 | 去掉 MediaClockSyncHook 依赖即可 |
| audio/StftEngine.kt + cpp/stft_engine.* | 157 + C++ | ✅ | STFT 前端、重采样 |
| audio/PitchShiftEngine.kt + Rubber Band | 165 | ⚠️ 可选 | 唱歌只需衰减人声，可先不接，省体积 |
| audio/backend/*（ORT/QNN/MNN/CPU） | 多 | ✅ 按需 | POC 只留 CPU 或 MNN 一个后端 |
| audio/SingAudioProcessor.kt | 606 | ❌ 需重写 | 靠反射操作官方包的 VocalsAudioProcessor；我们改成 Media3 BaseAudioProcessor |
| audio/AudioProcessorBridge.kt | 95 | ❌ | Xposed 初始化，删掉 |
| hooks/、ui/、update/ | — | ❌ | 模块自己的壳，不需要 |
| util/ModelLoader.kt / NativeLibDownloader.kt | 数百 | ⚠️ 参考 | 依赖 HuggingFace 可达性；国内建议自建镜像或打包首个模型 |
| cpp/（bandscnet / vr / vinet / fastrpc / ort_plugin_bridge） | C++ | ✅ 按后端取舍 | vinet 需要 Apple Vi-NNet 权重，**不可分发**，排除 |

## 5. 工作量拆解

| 阶段 | 内容 | 预估 |
| --- | --- | --- |
| P0 可行性 POC | 抽 audio/ + cpp/ 成 library module；只留 CPU 后端 + 一个轻量模型（Band-SCNet）；离线把 30 s 音频跑通并导出伴奏 wav | 2–3 天 |
| P1 离线接入 | 在“整曲准备”里串一遍：解码 → 分块分离 → 缓存伴奏轨 → 播放时切换；进度 UI + 失败回退 | 3–4 天 |
| P2 实时档位 | KaraokeVocalProcessor（Media3）+ 接上已有 karaokeLevel 滑块；seek/flush 重置引擎；饿死回退原文 | 3–5 天 |
| P3 后端/模型管理 | 模型下载（镜像/校验/断点）、后端探测（MNN/NPU）、benchmark 页 | 2–3 天 |
| P4 打磨 | 电量/发热策略、缓存清理、机型与模型矩阵验证 | 2–3 天 |

合计约 **2 周**（单人、含验证），P0 就能给出“能不能用”的答案。

## 6. 风险与合规

1. **音量/音质**：分离质量取决于模型；MDX-Net 好但重，Band-SCNet 轻但人声残留更多。需要真机听感验收。
2. **性能**：CPU 回退在低端机上达不到 1.4× realtime → 实时路线必须有“降级到离线/关闭”的开关。
3. **体积**：DSP 核心几 MB；ORT+QNN 运行时数十 MB；模型每个 20–100 MB → **按需下载**，APK 增量控制在 10 MB 内。
4. **网络**：模型/运行时从 HuggingFace 拉取，国内可达性需实测，建议自建镜像或首包内置一个最小模型。
5. **许可**：上游 GPL-3.0 → 组合后我们按 AGPL-3.0 分发（本来就是），需保留版权声明、提供源码、THIRD_PARTY_NOTICES 增补；
   模型权重许可逐个核实（MDX/UVR/VR 条款不同），**Apple Vi-NNet 权重不可分发**，直接排除。
6. **兼容**：只编 arm64-v8a，省掉 v7a/x86 分支；minSdk 31 高于上游 30，无额外限制。
7. **与现有播放链路的关系**：纯 PCM 后处理，和 HLS/m4p 解密、流缓存、AutoMix 都不冲突；
   但 USB BitPerfect 模式会绕过 DefaultAudioSink 的处理器链，那里要么跳过唱歌、要么把处理器搬进 NativeAudioOutputProvider。

## 7. 验证方案（做之前就定好）

- **离线**：同一段 30 s 人声明显的素材，导出“原声 / 衰减后”两版，主观听 + 简单指标（人声频段能量比）对比；
- **性能**：真机 benchmark 记录 ×realtime（CPU/MNN/NPU 三种），低于 1.2× 的机型自动只允许离线；
- **交互**：seek、切歌、暂停恢复、滑块拖动 0→100%、USB 模式、蓝牙、后台播放；
- **回归**：不影响既有 TenBandEqualizer、Sonic 变速（AutoMix 依赖）与无损/Atmos 播放。

## 8. 建议的下一步

1. 先做 **P0**：只验证“我们的 PCM 管线里跑得动、效果能听”；
2. P0 通过后再定实时还是离线为主（建议**离线为主 + 实时为可选**）；
3. 全程在 CI 里编 native（本机内存不够），给 KaraokeVocalProcessor 写单测（用扫频信号验证不崩、不静音）。
