> **后续（2026-12-22）**：本评估的结论已落地到 `experimental/and-mix-integration`：26/27 双核心、Smart 层、核心切换设置均已实现；实现记录见 `docs/automix-core-integration.md`。以下保留评估时的原始判断。
>
> **后续（2026-12-24）**：BeatNet 与两个 ONNX 模型（StructuralFeatures / InstrumentActivity）已从仓库彻底移除，AutoMix 分析仅使用 Apple 服务器 `audio-analysis` / `flexml-analysis`；下文涉及本地 ONNX/BeatNet 的描述作为评估时的历史记录保留，移除记录见 `docs/automix-core-integration.md` 第 13 节。

# AutoMix 切换到 And-Mix 的可行性评估

评估基线：

- am-client main：`bf39baa`（2026-12-22 19:14，已从远端拉取最新提交）
- And-Mix：`609425f`（2026-12-22 13:50，`0.6.0-beta33`，仅 `main` 分支）
- 方法：阅读两个仓库的源码与构建配置；am-client 侧尝试跑 `:automix` 单测，但本机没有 Android SDK，Gradle 在配置阶段停止，因此**本次没有独立复跑测试**。

结论先说：**不要把 And-Mix 当作可替换的库或模块直接接进来；我们在 main 上已经完成了对它算法层的 in-tree 移植，并且已经默认启用。接下来是“继续收口”而不是“切换”。**

| 目标 | 可行性 | 结论 |
| --- | --- | --- |
| 把 And-Mix 作为依赖/模块直接替换现有 AutoMix | ❌ 不可行 | 它是只作用于官方 Apple Music 的 Xposed 模块，不是库；构建也不自包含 |
| 继续使用 main 上的 Cupertino 引擎（And-Mix 路线的 Kotlin 移植） | ✅ 有条件可行 | 已默认启用；条件见第 5 节 |
| 做到与 And-Mix 听感/行为逐样本等价 | ⚠️ 成本高，短期不建议承诺 | 关键时钟、变速、分析数据和 Android 输出链不同 |
| 回退到旧 MeloX AutoMix | ✅ 可行但能力倒退 | 代码与兜底链路仍在，适合作为灰度回滚 |

---

## 1. 拉取后的现状：main 其实已经切了

这次拉取后确认，main 已经不是“旧的 MeloX 双 deck 淡入淡出”：

- 默认过渡方式已是自动过渡（And-Mix/Cupertino 决策链）：`AutoMixRuntimeConfiguration.mode` 默认 `AutoMixMode.Smart`，设置页对应“歌曲过渡 → 过渡方式 → 自动过渡”；`AutoMixEngine`/Legacy 引擎已移除（2026-12-24）。
- 从 `46c896d`（接入 cupertino-mix 决策层骨架）到 `692b337`（用 iOS 27.2.1 决策链接管智能过渡，2026-12-15），再到当前 HEAD，自动混音相关路径已有 **40 个提交**。
- 当前代码规模：`:automix` 模块 24 个文件、3,709 行；app 内 AutoMix 相关生产代码约 7,900 行；AutoMix 相关测试 21 个文件、6,076 行、230 个 `@Test`。
- 已移植/接入：
  - 24 个 iOS 27.2.1 过渡样式（`app/src/main/assets/automix/TransitionStyles.json`，287 KB）。
  - 样式选择、门控、候选评分、fallback/dead-air/gapless，以及 rate schedule（`:automix` + `CupertinoAutoMixBridge`）。
  - 增益包络、低通/高通、AURemixFX、AUReverb2、AUX_REVERB 等效果的 Kotlin DSP，并作为 `AutoMixEffectProcessor` 接入 Media3 音频链（`MusicService.kt:1961`）。
  - 用 Apple audio-analysis 补齐 Apple 原生分析数据（评估时还包含 BeatNet 与两个 ONNX 模型 StructuralFeatures 31 MB / InstrumentActivity 33 MB；BeatNet 与 ONNX 模型已于 2026-12-24 移除，分析现仅来自 Apple 服务器）。
- 旧 MeloX `AutoMixTransitionPlanner` 与 Legacy 引擎已于 2026-12-24 移除；自动过渡无 plan 时不启动过渡（由用户选择交叉淡入淡出走固定时长+曲线），不再有旧 planner 兜底。

也就是说，问题已经从“要不要切”变成“**当前这套 Cupertino 移植是否够格作为最终方案、还差什么**”。

## 2. And-Mix 到底是什么

And-Mix 是为 **官方 Apple Music** 提供混音/重采样/USB DAC 独享的 LSPosed 模块，不是通用音频库：

| 项 | 事实 |
| --- | --- |
| 包/作用域 | 应用包 `dev.amautomix.experimental`；Xposed `scope.list` 只有 `com.apple.android.music` |
| 入口 | `dev.amautomix.diagnostics.TransitionDiagnostics extends XposedModule`；Xposed API 版本 101/102 |
| 关键 hook | 官方 Apple Music 的 `SVAudioRendererV2`、`com.google.android.exoplayer2` 的 `AudioProcessor`、`AudioTrack`、设置页 `SettingsFragment`、Apple 的分析接口等 |
| 集成条件 | 需要 LSPosed/Xposed 环境；Manifest 还声明了 `WRITE_SECURE_SETTINGS` |
| 形态 | 单个 `com.android.application` 模块，没有 `com.android.library` 或可发布的 Maven 产物 |
| 源码构成 | 约 23.6k 行 Java（其中 `TransitionDiagnostics.java` 近 7.9k 行）+ C/JNI 调度与重采样 |
| 许可 | **仓库没有 LICENSE/COPYING/NOTICE 文件**，README 也没有许可条款 |
| 构建 | **不自包含**：`stage2/build/deps/xposed*.jar`、`stage2/build/apple-schedule/libam_apple_schedule.so`、`hq-resample/libam_hq_resample.so`、签名 keystore 都不在仓库；`build.py` 还依赖未随仓库提供的 Python 模块和本机提取的 Apple Tahoe 镜像 |

所以它无法作为依赖被 am-client 引用，也无法把它的 `TahoeAudioProcessor` 原样拷进我们的 Media3 链路：它面向的是 Apple 官方包的 ExoPlayer2 接口和内部类，我们用的是 `androidx.media3`，而且没有那些 Apple 内部渲染器/分析对象可 hook。直接接入在架构上就不成立。

## 3. 与 And-Mix 的能力差距

目前“决策层 + 样式 + 多数效果”已经移植，但离完整等价还有几处实质差距：

| 维度 | 当前 am-client | And-Mix | 影响 |
| --- | --- | --- | --- |
| 过渡决策/样式 | 24 个样式、planner、fallback；保留旧 planner 最终兜底 | 原生 `TahoePlanner27` 等 | 主要流程接近，但桥接中存在明确标注的 approximation/deviation |
| 数据来源 | 需 Apple 分析里的 genre；缺 genre 直接不进 beat-matched，改用 A1 fallback；本地曲目/缺分析的一侧基本只能走 fallback | 直接复用官方 Apple Music 的内部分析和已解码曲目数据 | **覆盖率和听感上限受数据源影响**；本地曲库无法达到官方曲库的命中率 |
| 分析成本 | 仅使用 Apple 服务器 audio-analysis/flexml；本地 33 MB + 31 MB ONNX 全曲扫描与 BeatNet 已于 2026-12-24 移除（评估时为预取超时 120 s、规划超时 15 s） | 依赖官方 App 已有分析结果 | 包体/内存成本已消除；本地曲目或缺少 Apple 分析的曲目没有节拍/结构/响度数据，只能走 A1 fallback，覆盖率和听感上限仍受数据源影响 |
| 变速/重采样 | Media3 的 `PlaybackParameters`/Sonic/AudioTrack 路径；`AutoMixTimePitch.kt` 已移植但**生产代码零引用，仅有单测** | 原生 `AUNewTimePitch` 调度 + 高精度重采样 | 最关键的听感差距；目前还不是 Apple 的原生变速算法在跑 |
| 时钟/对拍 | 两个独立 ExoPlayer deck，20 ms 控制循环，增益靠 deck volume，按写入游标近似对齐 | 原生 clock / smart crossfade / rate schedule 的采样级控制 | 节拍对齐、变速曲线、过渡端点可能只是“接近”，不能承诺逐样本等价 |
| 位深/格式 | `AutoMixEffectProcessor` 只接受 `PCM_16BIT` 或 `PCM_FLOAT`；24-bit 源要先被 Media3 转成这两者才能过这条链，DSP 本身不保留 24-bit | 16/24/32-bit 与多采样率原生链路 | 24-bit 无损源的透明度会受损 |
| 输出/HD | 我们自己的 USB BitPerfect/AAudio/OpenSLES 链路；USB 模式下 AutoMix 仍被禁用 | 自带高精度重采样和 USB DAC 独占，可与混音配合 | 若目标是“整套 And-Mix 体验”，这部分完全不在当前移植范围内 |
| 验证 | 230 个 JVM 单测；**没有 Cupertino 的 instrumentation/真机回归测试** | 也没有完整自动化；主要是手工验证/日志 | 单元测试通过不等于真机切歌、seek、后台、蓝牙/USB 可靠 |
| 运维开关 | 引擎 key 只在 DataStore，设置页没有入口；默认值直接硬切 Cupertino | 有模块设置页 | 一旦线上音质/兼容性出问题，**没有用户可见或远程的快速退回开关** |

最值得注意的是变速：`AutoMixTimePitch.kt`（713 行）是从 And-Mix 的 `new_time_pitch_*` 路径移植的，但全仓库只有测试引用它，`AutoMixController.updateTempo()` 仍只是给 ExoPlayer 设 `PlaybackParameters(speed)`。**也就是说，最影响“像不像 Apple AutoMix”的变速核心目前没有接上。** 如果要对齐 And-Mix，这应当是 P1 的第一项，而不是再继续移植外围样式。

## 4. 真正的发布阻塞：许可

这是当前最硬的可行性问题，与技术实现无关：

- And-Mix 仓库没有许可证文本；按通常的开源/版权规则，默认是保留所有权利，不能因为 README 写了“开源地址”就视为获得了复制、修改、再分发授权。
- am-client 里已经有大量代码注释明确写着“ported from And-Mix”（`AppleAutomationRamp.kt`、`AutoMixTimePitch.kt`、`AutoMixReverb2.kt`、`AutoMixSmartReverbReturn.kt`、`AutoMixRhythm.kt` 等），并且目前没有 `THIRD_PARTY_NOTICES` 条目。
- am-client 以 AGPL-3.0-only 分发。若没有 And-Mix 作者的明确许可，这部分衍生代码的再分发存在版权合规风险；反向工程 Apple 私有实现是否还有额外风险，也应做一次法务判断。

建议把 **“取得 And-Mix 作者书面授权（或由作者补上兼容许可证）”** 设为 P0；在明确前，至少不要把含移植代码的构建作为正式公开版本发布。若拿不到授权，只能做 clean-room 重写或替换为有明确许可的实现。

## 5. 建议

### 决策

**有条件 GO：继续维持当前 in-tree Cupertino 方案，不引入 And-Mix 作为依赖，也不做全量重写。**

理由：

1. 直接接入 And-Mix 在架构、运行环境、构建和许可四方面都不成立。
2. 当前 main 已经完成了最昂贵的一步——决策层与大部分 DSP 的 Kotlin 移植，并保留了旧 planner 兜底。
3. 剩余差距主要是“收口和验证”，而不是“从零切换”。

### 条件与优先级

- **P0（阻塞发布）**：解决 And-Mix 源码授权，补 `THIRD_PARTY_NOTICES`/源码提供说明；在此之前避免公开发布含该移植的版本。
- **P0（阻塞默认启用）**：
  - 在真机上跑矩阵验证：本地/Apple 曲库、有无 Apple analysis、44.1/48/96/192 kHz、16-bit/24-bit、蓝牙/有线/USB、seek/暂停/切歌/单曲循环/后台。
  - 在 Cupertino 与 Legacy 之间做 A/B，并把 **fallback 命中率、planner 拒绝原因、structure 超时率、崩溃/卡顿** 上报或落日志；现在的诊断日志已经有 `cupertino decline` 等信息，适合先做成指标。
  - 增加可回滚方式（至少开发者设置，最好远程开关），不要让默认值成为唯一开关。
- **P1**：决定 `AutoMixTimePitch` 是否接线；若继续用 Media3 Sonic，则在文档与验收标准里明确“非原生变速”，避免把它当成 And-Mix 等价。
- **P1**：补 Cupertino 的端到端/仪器测试，至少覆盖“双 deck 交接、写入游标、rate schedule、style effects 停止和复原”。
- **P2（已关闭，2026-12-24）**：评估 64 MB ONNX 模型量化/按需下载/按设备能力禁用结构分析；当时 65 MB assets 是明确的包体与内存成本。两个 ONNX 模型与 BeatNet 已移除，该风险不再存在。
- **P2**：固定 And-Mix 参考 commit，不跟随其 beta 版本；记录每次移植对应的上游文件和版本。

### 不建议做的事

- 不要把 And-Mix 的 Xposed 入口、诊断 UI（7.9k 行）或 `WRITE_SECURE_SETTINGS` 机制搬进来。
- 不要承诺“与 And-Mix 听感一致”；可承诺的是“采用其样式/决策逻辑，并在我们的 Media3/输出链上实现”。
- 不要在未解决许可前把移植代码作为开源发行物继续扩散。

## 6. 工作量粗判

| 路线 | 规模 | 说明 |
| --- | --- | --- |
| 直接依赖替换 | 不可行 | 需要 LSPosed 与官方 Apple Music，且没有库接口 |
| 保持当前 Cupertino + 完成验证/回滚 | S–M | 主要是真机矩阵、观测、回滚开关和少量接线，不含法务时间 |
| 接上原生变速/时钟，追求接近 And-Mix | M–L | 涉及 Media3 音频链、PlaybackParameters/Sonic 与样式调度的重新设计 |
| 逐样本/彻底等价 | L，不建议 | 还依赖 Apple 私有分析数据与官方 App 内置能力，且许可不清 |

## 7. 本次验证记录

- `git fetch` / `git pull --ff-only`：已从远端拉到 `bf39baa`，工作树干净。
- 对照阅读：am-client 的 `AutoMixController`、`AutoMixEffects`、`AutoMixTimePitch`、`CupertinoAutoMixBridge`、`:automix`、`MusicService` 渲染链；And-Mix 的 Xposed 入口、`TahoeAudioProcessor`、`TahoeSmartPcm`、`TahoePlanner27`、构建脚本和资源。
- 尝试执行 `:automix:testDebugUnitTest`：本机无 Android SDK（`ANDROID_HOME` 未设置、无 `local.properties`），Gradle 在 `:app` 配置阶段失败；默认构建还需要同级 `../Glasmio` 源码。**本报告未把单测通过当作已验证事实。**
