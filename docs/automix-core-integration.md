# AutoMix 26 / 27 双核心接入记录

分支：`experimental/and-mix-integration`（基于 upstream main `bf39baa`）
参考实现：[And-Mix](https://github.com/yuanxiaona09/And-Mix) commit `609425f`（`0.6.0-beta33`）；另以用户提供的 `And-Mix-0.6.0-beta34.apk` 反编译 DEX 与原生 `libam_apple_schedule.so` 做行为/表对照
范围：只接入 AutoMix 相关能力；不引入 USB 独占、高精度重采样或 Xposed 形态。

## 1. 接入结果

| 能力 | 状态 |
| --- | --- |
| 26 核心（25G83） | 已接入，默认核心 |
| 27 核心（26B131 / iOS 27.2.1） | 已接入，设置中标记为实验性 |
| 设置切换 | 设置 → 播放 → 歌曲过渡 → 过渡方式（自动过渡 / 交叉淡入淡出）；自动过渡仅开放 26 / 27 核心，交叉淡入淡出仅开放时长与曲线，即时生效并持久化 |
| 决策顺序 | Beat → Smart → DeadAir → Fallback，与 And-Mix 一致 |
| Smart 过渡（3/33/4/44） | 已接入决策、区域、增益与 reverb 效果 |
| 旧 MeloX 兜底 | 已移除（含 Legacy 引擎与旧 planner）；自动过渡无 plan 时不启动过渡，交叉淡入淡出为固定时长+曲线 |
| 分析来源 | 仅 Apple 服务器 audio-analysis + flexml-analysis；BeatNet 与两个 ONNX 音乐理解模型已移除；缺失时按 And-Mix 降级（bar fallback / fallback-only） |
| USB 独占 / 高精度重采样 | 未接入（不在本次范围） |

## 2. 架构与代码落点

- `AutoMixCore` / `AutoMixCoreKey`：`app/src/main/java/com/ljyh/mei/constants/PreferenceKeys.kt`；默认 `Core26`。
- 设置项：`app/src/main/java/com/ljyh/mei/ui/screen/setting/PlaySetting.kt`，复用 `SettingsChoice`；文案在四个 locale 的 `strings.xml`。
- 控制器：`AutoMixController` 读取核心、传给桥接层，并在切换核心时取消/重建规划；Cupertino 下只剩 Beat → Smart → DeadAir → Fallback。
- 规划核心：`automix/src/main/kotlin/dev/amautomix/automix/planner/PlannerCore.kt`。
  - `CORE26`：只跑 filtered crossfade（styles 8/9/12），25G83 评分与 recipe bars；25G83 不做 genre gate，候选按最高分选择（不是 DJB2 加权）。
  - `CORE27`：四个 family、26B131 `scoreStyle27` 评分表；Pop 16/20 与其余非 8/9/12 风格走 100 基准，17/19 走专门公式，9/17 受调性门控。
- Smart 规划：`automix/src/main/kotlin/dev/amautomix/automix/planner/SmartCrossFadePlanner.kt`.
  - 最后一段 outgoing section + stable tail；首段 incoming section 的 non-silent / rhythmic start；trend tag、区域截断、时机检查、`3 + 0.001*(outEnd-inEnd)` 评分与 3/33/4/44 选择。
  - 按 target 代码行为处理强一致上升 tag（返回 consistencyBit，因此可选中 3/33）。
- 桥接：`CupertinoAutoMixBridge` 增加 `core`、`currentOutgoingPositionMs`、Smart 层与 Smart 专用增益；fallback 顺序不变。
- Smart 实时增益：outgoing 保持 1.0；3/33 incoming 保持 1.0，4/44 incoming 前 2 s 线性 0 到 1；不再落回通用等功率淡入淡出。
- 第三方声明：`THIRD_PARTY_NOTICES` 增补 And-Mix 来源与授权提示。

## 3. 关键文件

- `app/src/main/java/com/ljyh/mei/playback/AutoMixController.kt`
- `app/src/main/java/com/ljyh/mei/playback/automix/CupertinoAutoMixBridge.kt`
- `automix/src/main/kotlin/dev/amautomix/automix/planner/PlannerCore.kt`
- `automix/src/main/kotlin/dev/amautomix/automix/planner/Scorer.kt`
- `automix/src/main/kotlin/dev/amautomix/automix/planner/AutoMixPlanner.kt`
- `automix/src/main/kotlin/dev/amautomix/automix/planner/SmartCrossFadePlanner.kt`
- `app/src/test/java/com/ljyh/mei/playback/automix/CupertinoAutoMixCoreTest.kt`

## 4. 替代路径说明

- And-Mix 的 Xposed/hook 层、宿主 Apple Music 私有 analysis 和预编译 `libam_apple_schedule.so` / `libam_hq_resample.so` 不可直接带入；26/27 的决策与评分在纯 Kotlin 中实现。
- 变速仍由现有 Media3 / 播放参数路径承担，不使用 And-Mix 的 `AUNewTimePitch` 原生实现；这是本客户端宿主链路上可复用的替代路径。
- 26 核心与 27 核心共享现有 `TransitionStyles.json` 中的 8/9/12 与 3/4/33/44 定义；USB 独占、HQ 重采样未接入。
- And-Mix 仓库在参考 revision 无 LICENSE 文件，详见 `THIRD_PARTY_NOTICES` 与 `docs/automix-and-mix-feasibility.md`；发布前需确认授权。

## 5. 2026-12-22 对照 beta34 / 实机结果的修正

用户实机结果与旧单测不一致后，按 `beta34` APK 与 target 源码逐条修正了以下“测试集自己成立、目标实际不成立”的假设：

- **Core26 无 genre gate**：`TahoeBeatRecipeScoring` 不接收 genres，25G83 的 8/9/12 recipe 对所有曲目都可运行；旧实现的 `StrategyFamily.matches` + bridge `genres.isEmpty()` 会把本地曲目/未知 genre 全部拒掉。bridge、controller、planner 现已放开，只有 Core27 保留 genres 门槛。
- **Core26 用最高分**：旧实现 `TahoeBeatRanking.select()` 错用了 26B131 的 DJB2 加权抽签；Core26 改为最高分、同分按 8→9→12 顺序。
- **Core26 无 matched-bars 准入门**：旧实现先要求 `matched >= 4`，而 25G83 的 style 9/12 在评分内部以 `< =7` 归零，style 8 可由 bar 因子得分；已移除 Core26 前置门。
- **Core26 候选/响度/时长门**：outgoing 响度门改为按原始候选；placement 改用 25G83 的 `fitsOutgoing` / `fitsPreferred` / `fitsIncoming` 三个 span 上限，而不是 26B131 的 `SongTimingBounds`。
- **Core26 tempo 门在缩放之后**：style 8/9 用缩放后 incoming 的 tight tag，style 12 用原始 tight-before + 缩放后 expanded-after；不再对原始 BPM 提前一刀切。
- **Core26 style8 bar count 只缩一次**：原生 `style8BarCount(executed, multiplier)` 基于 prepare 后的 incoming；旧实现又做一次 `scaledCandidate`，在 0.5/2 倍关系下会双倍缩放。
- **均值/候选 BPM**：新增按 bar span 求 span BPM：gate 用候选起点 BPM，`meanTempoMultiplier` 用 candidateMeanBpm（完全包含在候选内的 span 的等权平均，回退首 BPM）；不再用整段重叠加权均值。
- **Core27 当前播放位置**：最小 outgoing start = max(0, current) + 10.5 s（旧实现只有 0）；Core26 只要求 start >= current。
- **Core27 tempo**：先用候选起点 BPM 计算 tight/expanded 关系标签，再用候选均值 BPM 的唯一最近倍率；旧实现循环 0.5/1/2 三个倍率并通过 `isCompatible` 判定。
- **Core27 选择**：`selectWeighted` 的 `score*1000` 是 Java `(long)` 截断，旧实现用了 `Math.round`；已经改截断。
- **Core27 Pop 基准**：16/20 的 base 是 100（旧实现误为 50），已修正。
- **Core27 响度门/未知 genre**：响度门检查原始 outCand；去掉“families=[] 时绕过 genre gate 重跑 filtered”的旧救援逻辑，目标会按顺序落到 Smart/DeadAir/Fallback。
- **Smart 与本地曲目**：结构/乐器扫描对所有曲目都运行（不再因缺少 Apple genres 跳过），否则 Smart 只能用 bar 近似 sections；Cupertino 不再用固定时长的定时 fallback 顶替尚未到达/已全部拒绝的决策，统一等 Beat→Smart→DeadAir→Fallback。（2026-12-24 更新：结构/乐器 ONNX 扫描与 BeatNet 已移除；本地/缺 Apple 分析的曲目没有节拍、flex、响度或 vocal map，只能走 A1 fallback，见第 13 节。）
- **beta34 Smart**：incoming trend 的 falling 分界为 -6 dB（与 beta34 DEX 对照）；强一致上升返回 consistency bit，允许选 3/33。
- **25G83 效果表对照**：从 beta34 的 `libam_apple_schedule.so` 表读出 8/9/12 的 effect 行，确认与 `TransitionStyles.json` 的 LP/HP/gain/rate 定义一致；当前 26 核心复用这些 JSON 表有原生对照依据。

## 6. AUNewTimePitch 接入尝试（2026-12-23）

本轮把之前未接线的 `AutoMixTimePitch.kt`（AUNewTimePitch 的 Kotlin 直译）接入了 Media3 的音频处理器链：

- 新增 `AutoMixTimePitchAudioProcessor`：支持 PCM 16-bit / Float、单声道 / 立体声；按 target `TahoePcmStream.windowFrames` 的采样率档位（512/1024/2048/4096/8192）选择窗长；用当前 `PlaybackParameters.speed` 驱动 `AutoMixTimePitch`，并实现 `getMediaDuration` / `getDurationAfterProcessorApplied` 的倍率映射。
- 新增 `AutoMixAudioProcessorChain`：按 `DefaultAudioSink.DefaultAudioProcessorChain` 的顺序保留 EQ、`AutoMixEffectProcessor`、karaoke、silence skipping，把最后的 Sonic 换成 Apple pitch；`applyPlaybackParameters` 只把 rate 交给这条链。
- `MusicService` 在普通输出路径关闭 AudioTrack playback parameters，改用该链，避免 AudioTrack/Sonic 与 Apple pitch 双重变速；USB bit-perfect 保持原来的 Media3/Sonic 链不变。
- 按 target `TahoePcmProcessor` / `TahoePitchWarmup` 补了 7/8 窗口历史预热、预热 replay 丢弃、首次非 1 倍速才启动、启动后在 rate=1 继续走透明 overlap-add 而不是直接旁路（避免交接时跳过约 40 ms 音频）。
- 不支持的多声道/非 16-bit/float 格式直接旁路，不会因为音频格式让播放失败。

### 6.1 Smart 33/44 与尾音（纯 Kotlin）

- Smart 33/44 始终由 `AutoMixSmartPcmProcessor` 处理 outgoing 33/44 reverb 与尾音，实现为 `KotlinSmartPcm`：使用从 beta34 `.so` 表提取的参数（high decay 6 s、low decay 5 s、min delay 0.9 s、max 0.05 s、wet 100%、send 0→0.75/2 s、return 1，尾音 6.5 s），不依赖任何运行时 `.so`。
- `AutoMixController` 在 Smart 33/44 时把 outgoing 的 style/regions 交给该 processor；`finishTransition` 不立即停掉 outgoing deck，而是保留它直到 `tailFinished`（最多 8 s 兜底），期间不准备下一首；尾音结束后再 stop/clear/prepare。
- bridge 对 33/44 返回 `styleEffects=null`，JSON AUX_REVERB 不再重复执行。

**不再携带/加载 native `.so`**：`libam_apple_schedule.so` 仅作为仓库外的研究 oracle；`TahoeSmartPcm` JNI 包装、`ANDMIX_NATIVE_B64` CI staging 和 `scripts/stage-andmix-native.sh` 已移除，`app/src/main/jniLibs/` 仍保持 ignore。公开构建和 Release-test 都只使用 KotlinSmartPcm。

### 6.2 incoming 预滚与 512-frame tempo

- incoming 预滚：按 target `TahoePreRoll` 把 incoming 提前一个窗长 seek，静音起播；预滚时长 = 窗长 / `incomingStartRate`，由独立的 1–20 ms 定时器在 outgoing 计划起点前触发，避免 40 ms 主监控的误差。
- tempo：`AutoMixTimePitchAudioProcessor` 现在读取每 deck 的 `AutoMixRateLane`（controller 在 transition 开始时发布，20 ms 更新 fallback），以 512-frame hop 计算每个输入块的 song-time rate；输出位于 rate plan 窗口内时按 `autoMixTempoRate` 取样，否则回退到控制器算出的 rate。

仍保留的近似：预滚使用 48 kHz 窗长（4096），44.1 kHz 时目标窗长同为 4096 但也按 48 kHz 秒数计算，可能有 <8 ms 偏差；Smart 尾音停止兜底为 8 s；incoming 预滚不改变目标计划起点，而依赖定时器和 target 的因果补偿思路近似。

## 7. 构建与验证

- `:automix:testDebugUnitTest`（`-Pglasmio.source=false`）：225 tests, 0 failures；包含 25G83/26B131 评分、bar-span BPM、PlannerCore 选择、Smart 用例、Flex event/section-snapping 用例、TempoMap event-span 用例、ScheduleAdmission 用例，以及 `NativeTempoMath` 的 26 个 C-oracle 对照用例。
- App 侧新增/更新 `CupertinoAutoMixCoreTest`（无 genre 的 26 核心、26 最高分、27 的 current+10.5 门、Smart 决策与增益）、`CupertinoAutoMixBridgeTest`（未知 genre 不再造 family）、`AutoMixDecisionTest`（Cupertino 不再用定时 fallback）。本机 1.8 GiB 内存上 App 全量 Kotlin 编译 30 分钟未完成，故 App 编译与 release-test APK 由 GitHub Actions 验证。
- 环境：本机补装 Android SDK 37.2 / NDK 27.1 / CMake 3.22.1；Gradle 冷启动首次约十余分钟。App 级测试结果见最终提交说明。

## 8. 2026-12-23 成对移植与反编译表（当前进展）

这一轮按“Java 规划层 + native 数值层成对移植”的顺序推进，`.so` 只作为仓库外的 oracle，不在仓库中分发。

### 8.1 已完成的 oracle/数据恢复

- 原生 `.so`（beta34，sha256 `6c050fd1…`）中的生成表已静态提取，见 `agent-notes/andmix-tables.md`（不提交）和可复用脚本 `scripts/extract-andmix-tables.py`：
  - `beat_effects`：style 6/8/9/12 的行数 2/5/6/5；
  - `style8_effects`：5 行，与 beat_effects style 8 字节一致；
  - `smart_reverb_defaults`：7 个 float 默认值；
  - `smart_automations`：14 行，style 33/4/44 的 automation 表；
  - `rate_styles`：style 6–12 的 rate/effect 窗口；
  - fallback/gapless 的 gain 默认值（由访问函数反汇编重建，中等置信度）。
- 生成表的数值可由 ELF 的 `.rodata` / `.data.rel.ro` 与 `R_AARCH64_RELATIVE` relocation 恢复；生成代码（Apple 派生汇编、缺失的 build 脚本）不能还原成原 header，但可按函数反汇编重写、用 `.so` 做对照。
- 25G83 的 style 8/9/12 effect 表与 `TransitionStyles.json` 的 LP/HP/gain/rate 定义一致；Smart 尾音长度公式 `max(decay)+0.5 s`（上限 8 s）也已从 native 函数确认。

### 8.2 规划层已落地（2026-12-23）

- **native 纯 Kotlin 参考实现**：新增 `automix/src/main/kotlin/dev/amautomix/automix/native/NativeTempoMath.kt`，逐函数移植 `tempo_relationship.c` 的 candidate/candidate-mean/tempo relationship/nearest multiplier/candidate range/stable suffix/interval check/style score；26 个 oracle 测试通过（C 探针输出对照：`120/90` tight/expanded=252，`120/60` nearest=2，候选 `[24..40]…[44..60]`、incoming `[0..8]/[0..16]`）。
- **event ordinal 模型**：新增 `events/FlexEvents.kt`，把 beat/downbeat 流还原成 target 的 scale-0/1/3 事件、`eventOrdinal`、`nonShortOrdinal`、bar index、`firstPhraseDownbeat` 与 stable range；这是 style 12 的 32/16/8 事件位移、`prepareBeatPair` 的 event span、leading vocal 的 `firstBeat-4` 的基础。
- **移除旧网格救援**：native 候选为空时不再用 `fallbackCandidates` 补；target 会跳过该 family。
- **稳定范围 fail-closed**：`beatStabilityMap` 为空时不再保留 nominal window；桥接层对本地/BeatNet 曲目合成整首稳定段，Apple grid 仍按素材的 tempo segments。（2026-12-24：本地 BeatNet 已移除，非 Apple 曲目不再有本地 tempo/稳定段。）
- **25G83 style 12**：`baseIncoming` 改为 prepared/truncated incoming，再按 32/16/8 个完整事件位移；`prepareBeatPair` 的 incoming trim 改为完整事件 ordinal，并保留“落到 scale-0 就拒绝”的语义。
- **25G83 tempo tags**：style 8/9/12 的 `leadBpm/baseBpm/followBpm` 改为 trimmed outgoing / prepared incoming / executed incoming 三个真正锚点，缺失按 target 拒绝，不再用 mean fallback。
- **style 9 eligibility**：新增 `leadMelodicness/followMelodicness`、music/vocal map resolved 标志；`eligibleWith = 兼容 key 或 melodicness 在 [0.25,1.0] 之外`；bridge 传入 Apple melodicness 并区分 Apple/instrument map。（2026-12-24：本地 instrument map 已随 InstrumentActivity 模型移除，仅保留 Apple vocalActivity。）
- **leading vocals**：目标最强票语义（strength 5 是否决）、`followVocals` 为空时不再用 pair-level 回退、候选起点改为事件流 `firstBeat-4` 且要求非 scale 0。
- **loudness**：`buildLoudnessMap` 有任意非有限样本时整张 map 视为 null；空 region 在非空 map 上不再通过；`trailingLoudnessRatio` 只在 target 的 vocal-map 前提下计算（core26：vocal map known；core27：followVocals 非空）。
- **26B131 schedule admission**：新增 beta34 的 `scheduleRecipe` 数值门（relationship、out/in bar 数、scaledIn/out ratio、非 HipHop/Pop 要求相等），不满足的候选不再替换 `bestForStyle`。
- **26B131 Smart placement**：`SmartCrossFadePlanner.plan` 增加 `observedOutgoingDurationSeconds`；区域构建/裁剪仍用 catalog duration，placement 用 observed asset duration；asset 已知而当前位置未知时按 UNKNOWN→拒绝，asset 未知时不检查 placement。`CupertinoTrack.observedAssetDurationMs` 由 controller 的解析媒体时长填入。
- **26B131 其他**：core27 tone gate 改用 raw `tonalityTag <= 0`；候选/placement 比较去除多余 epsilon；mean multiplier 在 mean 不可用时回退 candidate start BPM。

### 8.3 仍待完成/已知边界

- **SmartPcm Kotlin 实现**：`KotlinSmartPcm`（`app/src/main/java/com/ljyh/mei/playback/automix/KotlinSmartPcm.kt`）是唯一运行时实现；参数来自 beta34 表提取（33/44 的 high/low decay、delay、wet、send 2 s ramp、return），活动窗 + 6.5 s 自然尾音。它不等同于 native delay-line 存储的逐字节移植；native `.so` 仅保留为研究对照，不再加载。
- **native candidate 路径已接线**：`AutoMixPlanner.genericCandidates` 直接调用 `NativeTempoMath` 的 outgoing/incoming end downbeat 与 `buildCandidateRanges`（完整事件 ordinal + stable suffix + interval gate）；lastSection 仍走 26B131 的自有 grid。
- **TempoMap event-span 已接线**：`candidateMeanBpm` 在有真实 `flexEvents` 时按连续非短事件的 full event ordinal span 构造 `NativeBeatSpan`，调用 `NativeTempo.candidateMeanBpm`；`candidateBpm`/`firstBpm` 在无稳定段时也回退到真实 flex span；无 flex 时保留 bar/segment 回退。
- **tempoSegments 从真实事件推导**：`flexTempoSegments` 逐项移植 `am_apple_build_tempo_segments`（连续非短 span、0.040000001 s 均值阈值、至少 5 span、半 BPM 量化、容量 spans/5），bridge 在存在真实 flex 时用它替代 bpmBeginning/bpmEnding 近似，并据此重建 `beatStabilityMap`；spans 不足 5 时得到空 stable（target 会无候选）。
- **F10 已确认**：beta34 `TransitionDiagnostics.probeLoudnessRegions` 的 JADX fallback 反编译显示，policy 路径在 nonSilent 与 rhythmic 都有限时取 `max(nonSilent, rhythmic)`，当前实现正确；`stylingRegionsAt` 的 nonSilent-only 只是 timeline/diagnostic 路径，不是 policy 输入。
- **F11 已从近似升级为真实输入（可用时）**：`flexml-analysis` 的真实 `videoEvents` 现在由 `AppleMusicAudioAnalysisSource` 单独抓取并解析，`AppleFlexEvent` → `FlexMarker` → `TransitionInfo.flexEvents`；`FlexEvents` 和 `SmartCrossFadePlanner.structureEvents` 优先使用真实 scale 0/1/2/3 事件，`TransitionInfo.downbeatList` 也以真实非短事件为 bar 域。只有歌曲/网络没有 flexml 数据时才退回 scale-2 的 tempoSegments 近似。
- **完整 schedule/ramp admission 已实现**：`ScheduleAdmission` 现在包含 target numeric gate、`resolveLaneRamps`（使用与 target 逐字节一致的 `TransitionStyles.json` 和 `LaneExpander`）、`TIME_STRETCHING/ts_rate` 端点/曲线/窗口兼容性，以及 `alignedBeatSchedule27` 的 step grid/capacity/positive-rate 检查；`StyleCatalog.EMPTY` 或事件 span 不可得时保持 UNDECIDED 以兼容旧 fixture。
- **真实 flex section 已 snap**：`FlexSectionSnapping` 实现 target `snapSectionsToPhraseGrid`（1e-9 tie 取舍、严格递增去重），`FlexEvents`/`TransitionInfo.downbeatList`/bridge 都使用同一 snapped 视图；`sections` 使用 raw scale-3 区间（target songStructure，无尾段），Smart 仍用 raw scale-3 做 rhythmic-start。
- **tempoSegments/stableRanges 已改为事件推导**：`flexTempoSegments` 从真实 flex 的连续非短 span 构建 target 分段（含 0.040000001 s 阈值、≥5 span、半 BPM rint 量化、容量 spans/5）；bridge 据此生成 `tempoSegments` 与 `beatStabilityMap`，没有 flex 时才退回 bpmBeginning/bpmEnding 两段近似。
- **剩余近似**：尚未在物理设备上跑；KotlinSmartPcm 仍是行为级；`entryPoints/exitPoints` 未进入 planner；flexml 是无文档接口，失败时回退旧重建。

## 9. Apple Music `flexml-analysis` 研究（2026-12-23）

### 9.1 官方 APK 里有什么

- 检查 `/home/havenmab/DSH-Workspace/applemusic/Apple-Music-7.0.3-1626.apks` 的 `base.apk`：
  - 有 `com.apple.android.music.mediaapi.models.AudioAnalysis`、`audioanalysis.attributes.Beats` 等模型和 `audio-analysis` 资源；
  - 没有 `flexml`/`videoEvents` 字符串，`AudioAnalysis` 模型也没有事件分数。
- 这与 target 的注释一致：Android 官方 app 的 `AudioAnalysis` 只携带 beats/bars 等字段，flexml 的 `videoEvents` 是另一个 catalog 资源；target 通过 hook 官方 app 的 OkHttp 客户端、复用请求头与 storefront 参数，主动发出 flexml 请求。

### 9.2 端点与 payload

- 官方 app 的音频分析 URL 形如 `/v1/catalog/{storefront}/songs/{id}/audio-analysis`。
- flexml 资源可直接请求：
  - 单曲：`/v1/catalog/{storefront}/songs/{id}/flexml-analysis`
  - 或集合请求 `include=flexml-analysis`（target 还带 `extend=supportsSmartTransitions`、`ids=...`）。
- 可复现探针：`scripts/probe-apple-flexml.py 1685653199`（运行时从 music.apple.com 页面 JS 取 developer JWT，不保存 token）。
- 官方 APK 的 `AudioAnalysis` 模型还包含 `loudnessCurve`；公开接口默认不返回，需 `?extend=loudnessCurve`。实测该曲返回 370 个 Float 值；`audio-analysis` 默认响应只有 `loudness` 的 main/beginning/ending 标量。
- 用 **music.apple.com 页面 JS 里的 developer JWT** + `Origin: https://music.apple.com`、`Referer`、`x-apple-renewal: true` 实测：
  - `GET /v1/catalog/us/songs/1685653199/audio-analysis` → 200；
  - `GET /v1/catalog/us/songs/1685653199/flexml-analysis` → 200，约 3.6 KB；
  - `data[0].type = flexml-analysis`，`attributes.videoEvents` 有等长的 `timeInSeconds`/`score`（该曲 370 个）；样例 scores 以 `200,875,200,...,699,...,400,...,899` 出现，确实编码 beat/bar/segment/section。
- 这说明 F11 所说的 scale-2/3 真实时间并非只能通过 Apple Music 私有模型获得，公开 catalog endpoint 可以取到；target 走 hook 只是因为它在官方 app 进程里复用客户端的 OkHttp 实例与鉴权。

### 9.3 本轮接入

- `AppleMusicAudioAnalysis` 增加 `flexEvents: List<AppleFlexEvent>`（time/scale/amplitude）；`AppleMusicAudioAnalysisSource.analysis` 在拿到 audio-analysis 后再抓 flexml，解析失败/无资源时保持空。
- `AppleMusicAudioAnalysisSource` 请求 `audio-analysis?extend=loudnessCurve` 并解析 `loudnessCurve.value`；bridge 的 `songLoudnessSamples` 只使用官方曲线（按 `LoudnessModel.samplingFrequency(count, catalogDuration)` 映射）。2026-12-24 起本地结构扫描/BeatNet 回退已移除：曲线缺失或含非有限值时视为无响度 map（outgoing 响度门跳过、trailing ratio 为 1.0、Smart/DeadAir 不满足前置条件）。
- Bridge 把 `AppleFlexEvent` 映射为 `FlexMarker` 放进 `TransitionInfo.flexEvents`。
- `FlexEvents` 优先直接用真实 scale 0/1/2/3 流构造 eventOrdinal/nonShortOrdinal/downbeat；`TransitionInfo.downbeatList` 也从真实非短事件派生，保证 candidate/trim/style-12 的 bar 域一致。
- `SmartCrossFadePlanner.structureEvents` 优先用真实 flex 流，`incomingRhythmicStart` 因此能使用真实 scale-2 boundary；只有无 flex 数据时才用 tempoSegments 近似。
- 同时修正了 developer token 选择：JS bundle 中首个 JWT 是 `AMPWebPlay` 播放器 token，直接请求 amp-api 会 401；现在优先选择 issuer 不是 `AMPWebPlay` 的 developer token。

### 9.4 官方 loudnessCurve

官方 APK 的 `com.apple.android.music.mediaapi.models.AudioAnalysis` 模型和 `audioanalysis.attributes.LoudnessCurve` 说明宿主存在完整的 `loudnessCurve`。实测调用：

```text
GET /v1/catalog/us/songs/1685653199/audio-analysis?extend=loudnessCurve
```

返回 `attributes.loudnessCurve.value` 共 370 个 float，正好与 `beatsInMilliseconds` 数量一致；不传 `extend` 时该字段缺失。target 的宿主 loudness map 正是从 `AudioAnalysis.getLoudnessCurve().getValue()` 取得；本轮已把这条曲线接入 app 的 `songLoudnessSamples` 首选路径，消除了之前“本地结构扫描 loudness 与宿主曲线不同”的主要差异。（本地结构扫描已于 2026-12-24 移除，现在 loudness 只来自该官方曲线。）

Vocal map 方面，公开 `audio-analysis` 已返回 35 个 `vocalActivity` 区间；官方 APK 的 `AudioAnalysis` 同时支持 `vocalActivity`/`vocalActivities`，target 以 `startInMilliseconds`/`endInMilliseconds`/`strength` 解码为 0..4。本轮 app 已同时解析复数和单数字段，走公开接口时与宿主同源；只有无该字段/非 Apple catalog 曲目时按无 vocal map 处理（2026-12-24 起本地 InstrumentActivity ONNX 回退已移除）。

### 9.5 边界

- 只有当歌曲的 flexml 资源存在且请求成功时才使用真实事件；否则仍回退现有重建。
- 尚未在物理设备上验证 app 内实际抓取；但相同 token/header 的 curl 请求已拿到 200 和 payload，且 target 源码的 endpoint 构造与此一致。
- `FlexEvents` 使用真实事件后，桥接层仍会保留基于 beats/bars/sections 的旧字段供其他模块使用；这些字段与真实事件可能不完全一致，后续可继续统一。

## 10. 第二轮收口（2026-12-23，native 移除 + 全套剩余项）

- **移除 native SmartPcm 路径**：`TahoeSmartPcm` JNI 包装、`NativeSmartPcm` adapter、`ANDMIX_NATIVE_B64` CI secret staging、`scripts/stage-andmix-native.sh` 全部删除；`AutoMixSmartPcmProcessor` 永远使用 `KotlinSmartPcm`；`THIRD_PARTY_NOTICES` 明确 native binary 不提交、不 staging、不加载。
- **真实 flex section snapping**：新增 `model/FlexSectionSnapping.kt`；`FlexEvents` 的 downbeat 视图和 `TransitionInfo.downbeatList` 使用共享 snapped view；`firstPhraseDownbeat` 在 snapped 视图上运行；bridge 的 `sections` 使用 raw scale-3 区间（无尾段），Smart 保持 raw；`Harumeku` fixture 的 raw `[0,9,19,...]` → snapped `[3,11,19,...]` 已有测试。
- **TempoMap**：新增真实 `flexEvents` 下的 event tempo span 计算（`NativeBeatSpan`/`NativeTempo.candidateMeanBpm`）；`candidateMeanBpm`/`firstBpm`/`candidateBpm` 的回退链与无 flex 旧 fixture 兼容。
- **完整 schedule**：新增 `planner/ScheduleAdmission.kt`，从 `TransitionStyles.json` / `LaneExpander` 解析 target ramps，做 numeric + ramp + aligned schedule 可行性；`AutoMixPlanner` 的 CORE27 调用它；`StyleCatalog.EMPTY`/event span 缺失时保留 numeric-only（UNDECIDED）。
- **测试**：`:automix:testDebugUnitTest` 225 tests, 0 failures（25 suites）；`ScheduleAdmissionTest` 8/8、`FlexSectionSnappingTest` 8/8、`TempoMapTest` 8/8。
- **Style audio rate endpoints**：`RatePlacement` 现在携带 catalog 的 `ts_rate` start/end 值；bridge 的 `toDecision`/`rateLane` 对 8/9/12/15..20 直接使用 style 的 `1→2` / `2→1` 端点（不再是 generic `beatMatchedRates` 的 `outExitRate` 覆盖），Smart 3/4/33/44 等没有 `TIME_STRETCHING` 的风格才回退到 generic rate。这修复了 style 9 的 rate lane 与 target 的明显差异。
- **ScheduleAdmission → 音频 rate lane 已接通**：`PlannedTransition` 携带 CORE27 的 `ScheduleAdmission.Result`（`outgoingRamps`/`incomingRamps`/`AlignedSchedule`）；`toDecision` 直接用 target `alignedBeatSchedule27` 的 Step 表生成 `AutoMixRateLane`，并用 schedule 实际首尾 step rate 设置 `outgoingEndRate`/`incomingStartRate`。注意 target 的 catalog `ts_rate 1→2/2→1` 是 admission 校验与 ramp 窗口来源，但实际 clock 由 `outExitRate = outSpan/inSpan` 驱动；等长候选两 lane 实际为 1x（`TahoeStepSchedule.java:190-207`）。CORE26/UNDECIDED/fallback 仍走 catalog `rateLane`。
- **Wall-clock schedule 已接入 controller**：`AutoMixRateStep` 携带 target 的 `transitionStart/End`；`SmartAutoMixPlan.durationMs` 在 CORE27 使用 `AlignedSchedule.durationSeconds`（如 16 s 内容以 1→2 rate 播放为 `16·ln2 ≈ 11.09 s`），另加 `outgoingSpanMs`/`incomingSpanMs` 供 style gain/filter/DSP 使用；`AutoMixController` 的 progress 由 target step 的 content→transition 映射计算，`autoMixTransitionProgress` 线性公式仅作为 CORE26/fallback 或缺失 transition bounds 时的回退。style gain/filter 仍按各 lane 的 song-time span 采样，不再被 wall-clock duration 压缩。
- **验证缺口**：无物理设备，因此真实 flexml fetch、token 选择、KotlinSmartPcm 尾音和 Smart 决策仍只有单测/离线 harness/CI 编译级验证。

## 11. Reverb parity (2026-12-24)

Target reference: `TahoeDsp27` / `TahoeSmartPcm` / `smart_reverb_return.c` / `reverb_stereo.c`. The target uses **AppleReverb2** for REMIX_FX and AUX_REVERB (not CPlatinumVerb), and the Smart 33/44 native return for Smart.

- **REMIX_FX** (styles 17, 20): `setParams(rxRevTime, rxRevTime*0.7, 100, 0)`, `rxRevTime` clamp `0.2..20`; ring layout `.008/.05`, fixed seed 1, randomize true; ring writes clamp finite `[-4,4]`; runs whenever `remixfx_reverb_on`, including send/wet 0. App previously scaled low/high by `.99` equal (no damping), now matches.
- **AUX_REVERB** (styles 11, 13, and 14 if reachable): wet-only path: `AppleReverb2.processSample(wetL, wetR)` → `HP2 10 Hz` → `LP2 22 kHz` → outer `wetGain`; no Smart wet recovery and no extra dry add. AUX default gain is `0 dB` (not 1), `fx_reverb_randomize_reflections` is a boolean threshold (>=0.5 → fixed seed 1, not a seed), min/max delays and decay clamps match target. App previously used the Smart return (double dry / wet recovery) and seed=raw randomize.
- **Smart 33/44**: target high/low/min/wet are zero-length steps at the outgoing region start (smoke.c: at 17.499 defaults; at 17.5 high6/low5/min.9/wet100), only send ramps 0→.75 over 2 s; app's fixed 6/5/.9/100 values are correct. Smart C path uses no ring-write clamp; tail 6.5 s. `KotlinSmartPcm` is now verified against these semantics; no native `.so` dependency.
- **Dynamic reverb API**: `AutoMixReverb2` supports dynamic `configureDelayLines` (rebuild ring lengths/zero-jitter randomize=false), decay generation updates, and optional clamp; `AutoMixSmartReverbReturn` has separate Smart return and AUX wet-only paths.
- **CI**: Build workflow now runs targeted app reverb tests (AutoMixReverb2Test, AutoMixSmartReverbReturnTest, KotlinSmartPcmTest, RemixReverbRoutingTest, AuxReverbRoutingTest, AutoMixReverbParityTest, AutoMixEffectTest) because the local host lacks memory for app test compilation.

## 12. 其余可达 style 对齐（15/16/17/18/19/20、Smart 3/4/33/44、fallback 0/1）(2026-12-24)

本轮把剩余全部可达 style 的规划、选择、评分、效果与播放曲线对齐到 26B131 / beta34 target；独立验证由 task-17 完成（`StyleParityAuditTest` + `agent-notes/style-audit.md`），规划由 task-16 完成（`agent-notes/style-planner.md`），效果由 task-15 完成（`agent-notes/style-effects.md`）。

### 12.1 可达性

- BeatMatched：Dance 17/19、Filtered 8/9/12、HipHop 15/18、Pop 16/20；Smart 3/4/33/44；fallback 0/1。
- catalog-only 2/5/6/7/10/11/13/14/22 在 target `StrategyFamily` / Smart 打分 / lower policy 中均无入口，app 全 genre 矩阵测试确认不可达。
- 24 个 style 的 `TransitionStyles.json` 与 target 资源逐字节一致。

### 12.2 规划 / 选择 / 评分 / fallback

- CORE27 base：8/12 = 20、9 = 50、15/16/18/20 = 100；17 = 75×loudness、19 = 17×vocals（+0.001 endpoint），9/17 tonality 门控；15/16/18/20 的 shift、style 12 的 span/shift、matched-bars、schedule admission/rate lane/wall clock 均经 shipped-catalog 测试钉住（`StylePlannerParityTest`）。
- 目标 DJB2 加权选择按 pair planning duration 的种子抽签（`selectWeighted`）：Apple 网格下 120/90 s 选 9、120/120 s 选 8、120/118 s 选 17；bridge 测试用 120/118 s 覆盖 style 17 的 REMIX_FX 映射，120/90 s 与 120/120 s 断言目标实际选中 style 9 / style 8 及其区域（不再假定 17 恒定胜出）。
- Smart 3/4/33/44：F10 已 resolved（policy 路径 `max(nonSilent, rhythmic)`，beta34 JADX fallback 证据）；placement 缺失 current position → UNKNOWN → 不发布 Smart，observed asset 优先、否则 catalog；incoming observed asset 边界；`incomingTag`、5 s 分段、区域/截断/评分按 target。
- Fallback 0/1：Fallback 候选用 observed asset duration，DeadAir 用 catalog duration；DeadAir 无 0.3 s 门槛且与 Fallback 各自过 candidateBounds；lower policy score 加 endpoint 项（1.118 / 2.11548）；DeadAir 被 placement 拒时回落 Fallback。
- `tonalityTag` 按 `TahoeMusicalInput.eligibleWith`（missing key 为 absent/incompatible，melodicness 在 [0.25,1.0] 外可救 9/17；analysis 缺失或 key 不可解析 → 0）。

### 12.3 效果与播放曲线

- REMIX_FX：LFO phase 每帧推进（含 effect off，TahoeDsp27 L386-470）、repeater rate-change carry-over + 2 ms raised-cosine loop-wrap splice、rate index 截断与 BPM 30..260 clamp、flanger mix 0.001 门限、tape delay rate 截断；`hasRemixFx` 由 bridge instruction 显式传入（incoming 17-20 为非空 inert lane，15/16 incoming 为空）。
- AUX_DELAY：ring 容量 max(2048, ceil(sr*2.5))、0.01..2.2 s、feedback 0..0.92、LP 100..sr*0.45、0.002 时间平滑、readFrac 小数读、clampAudio 写回与首帧/复位 snap。
- 播放增益曲线（TahoeNativeWindowBridge.gain）：Smart 4/44 ring-in 线性 0→1/2 s；fallback 1 为 raw equal-power cos/sin；DeadAir 0 outgoing 线性 fade（最后 0.3 s，clamp 到区域），incoming 恒 1；3/33 incoming 与所有 outgoing 恒 1。
- 主 lane HP/LP：`hasHp/hasLp` 按 instruction 显式传递（`AutoMixFilterSettings.lowPassEnabled/highPassEnabled`），active 阈值按 target `(10, sr*0.4995)` / `(0, sr*0.4995)`；20 kHz LP（8/9/12/15/16）不再被旧的 19.5 kHz bypass 规则误判。
- 其余映射：15 的 `send_mixer_gain` 1→0/0.1 s、`fx_mixer_wet/dry` 位于 relative 0.5 的零长度 `RECEIVE_MIXER` placement（中点 step 0/1→1/0）；16 的 `fx_mixer_wet` 位于 relative 0 的零长度 placement（起始 step 到 1），`send_mixer_gain` 0→0.5/0.25，`player_gain` 在 0.25 从 1→0，`out_gain` 0.375..0.5；delay 默认 1.0 s 与 dynamic/beat length 解析；17/18/19/20 repeater/gater/flanger/reverb/filter/lfo 参数与 on 时刻；`KotlinSmartPcm` 处理 Smart 33/44 的 reverb tail，不重复走 JSON AUX_REVERB。

### 12.4 测试与 CI

- `:automix:testDebugUnitTest`：232 tests, 0 failures（新增 `StylePlannerParityTest` 5 个测试 + Smart placement/tonality/fallback 测试）。
- 新增 `StyleEffectsParityTest`（映射、AUX delay 平滑/小数读/clamp、repeater splice/carry-over、LFO always-advance、rate/BPM clamp）与 `StyleParityAuditTest`（可达性、genre/tonality/score/shift、Smart 3/4/33/44、fallback 0/1、效果映射/DSP、F10、播放曲线）。
- Build workflow 现在依次运行 `:automix:testDebugUnitTest`、reverb/routing/parity 测试、`StyleParityAuditTest`、`StyleEffectsParityTest`、`AutoMixEffectTest`、`AutoMixStyleGainsTest`、`CupertinoAutoMixBridgeTest`、`CupertinoAutoMixCoreTest`；本机 1.8 GiB 内存无法编译 app 测试，由 CI 运行。
- 新增/更新文档：`agent-notes/style-audit.md`、`agent-notes/style-effects.md`、`agent-notes/style-planner.md`。

### 12.5 验证记录

- target 证据：beta33 源码（TahoePlanner27 / TahoeSmartCrossFade / TahoeStyleCatalog27 / TahoeDsp27 / TahoeNativeWindowBridge / TahoeTransitionPlans / TahoeTransitionStrategy / TahoePolicyRequest / TahoeDuration）与 beta34 反编译 + JADX probe。
- 自动化：`:automix:testDebugUnitTest` 232 tests / 0 failures；GitHub Actions Build（run 51530197135，commit 0289b4d）运行 `:automix:testDebugUnitTest` 与 app 的 reverb/routing/style/effect/bridge/core 套件（StyleParityAuditTest 14 tests、StyleEffectsParityTest 8 tests 等）全部通过。
- 运行环境：本机 1.8 GiB 仅跑纯 Kotlin 的 :automix 套件与 probe；app 单测与 APK 构建由 CI 完成。

## 13. 移除 BeatNet 与两个 ONNX 音乐理解模型（2026-12-24）

AutoMix 不再在本地运行任何神经网络分析；分析数据只来自 Apple 服务器的 `audio-analysis` / `flexml-analysis`。

- **删除资源**：`app/src/main/assets/automix/structural_features.onnx`（31 MB）、`instrument_activity.onnx`（33 MB）；保留 `TransitionStyles.json`。另删除仅被 `BeatNetAutoMixAnalyzerTest` 使用的 `app/src/androidTest/assets/beatnet-192khz-stereo.flac`。
- **删除原生**：`app/src/main/cpp/beatnet_native.cpp`、`beatnet_native.h`、`beatnet_weights.S`、`beatnet_weights.bin`、`jni_bridge.cpp`；`CMakeLists.txt` 移除 `beatnet_native` 目标，保留 `native_audio_output` 与 `bandscnet_dsp`。
- **删除 Kotlin**：`BeatNetAutoMixAnalyzer.kt`（含 `BeatNetPcmBuffer`、`AndroidAudioDecoder`、`isEac3Mime`、`readAnalysisPcmSample` 等）与 `automix/` 下 `AutoMixStructureAnalyzer.kt`、`AutoMixInstrumentAnalyzer.kt`、`AutoMixInstrumentActivity.kt`、`AutoMixStructurePeaks.kt`、`AutoMixMelFrontend.kt`、`AutoMixLoudnessCurve.kt`。
- **删除测试**：`AutoMixInstrumentActivityTest`、`AutoMixStructurePeaksTest`、`AutoMixMelFrontendTest`、`AutoMixLoudnessCurveTest`、`AnalysisDecodeTest`、`AutoMixTransitionPlannerTest`、`BeatNetAutoMixAnalyzerTest`；`PlaybackPerformanceTest` 中只测 `readAnalysisPcmSample` 的两个用例一并移除。
- **保留**：`onnxruntime-android` 依赖与 `proguard-rules.pro` 的 `ai.onnxruntime` keep 规则（唱歌 / `BandscnetModel` 仍用 ONNX Runtime）、`app/src/main/cpp/sing/*`、`bandscnet_dsp`、`docs/sing-*`。
- **分析行为变化**：
  - Beat/结构/vocal map 只来自 Apple 服务器分析（`audio-analysis`、`flexml-analysis`、`vocalActivity`）；响度以 Apple `loudnessCurve` 优先，本地/下载曲目没有官方曲线时由 2026-12-25 恢复的本地 PCM loudness 曲线补位（见 §15）。
  - 没有 beat grid/flex 时 Beat 与 Smart 拒绝；没有响度 map 时 DeadAir 不满足前置条件；没有 `vocalActivity` 时视为无 vocal map。无 Apple 分析但存在本地 loudness 的曲目可以走 DeadAir/Gapless。
  - `THIRD_PARTY_NOTICES` 的 BeatNet 段已删除；`docs/automix-and-mix-feasibility.md`、`docs/cadence-engine-integration.md`、`docs/apple-music-integration.md` 中相关描述已标注为历史或移除。

## 14. “歌曲过渡”设置与服务器分析路径（2026-12-24/25）

### 14.1 设置页

- 设置项名称：**歌曲过渡**（原“自动混音”）；开关文案：**开启歌曲过渡**（原“启用自动混音”）。
- 开启后显示**过渡方式**：
  - **自动过渡**（AutoMixMode.Smart）：And-Mix/Cupertino 决策链；只显示 **26 / 27 核心** 选择，不显示时长/曲线。
  - **交叉淡入淡出**（AutoMixMode.Fixed）：固定交叉淡化；只显示**时长滑杆（1..12 s）**与**淡入淡出曲线（等功率/平滑/线性）**，不显示核心。
- 偏好键：AutoMixEnabledKey、AutoMixModeKey("autoMix.mode")、AutoMixCoreKey、AutoMixDurationKey、AutoMixFadeCurveKey("autoMix.fadeCurve")；AutoMixEngineKey/AutoMixEngine（Legacy/Cupertino）已删除，旧 MeloX AutoMixTransitionPlanner 与 Legacy 引擎一并移除。
- 自动过渡：Beat/Smart/DeadAir/Fallback 正常路径之外，分析失败/超时/被预载截止（配置时长 + 5 s，默认 13 s）取消时由控制器紧急构造 A1 fallback（DeadAir 优先，否则 style 1），见 §15；只有无法构造任何 fallback 候选的对才不启动过渡。交叉淡入淡出不跑任何分析，按固定时长与所选曲线启动。

### 14.2 服务器分析路径

- CupertinoTrack(apple, genreIds, durationMs, observedAssetDurationMs, localLoudness)：apple = null 表示本地/非 catalog/无 Apple 分析曲目；localLoudness 为本地/下载文件解码出的 50 fps 整首响度曲线。
- transitionInfo：有真实 flexml 时按 target TahoeFlexEvent 处理；无 flexml 但有 ≥5 个 Apple bars 时按 target fallbackTempo 合成事件（beats scale0、bars scale1、每第 16 个 bar scale3）、单 tempo segment 与单 stable range（120 bpm/120 s 网格的 target BPM 为 60*179/119 = 90.2521）；两者皆无时返回空结构。
- vocalRegions 只来自 Apple vocalActivity；songLoudnessSamples 优先 Apple loudnessCurve（extend=loudnessCurve），Apple 无曲线/曲线非有限/无法映射（无已知时长）时回退本地 loudness（§15）；无任何曲线时无 loudness map（Smart/DeadAir 不满足前置条件），无 vocalActivity 时 vocal map 为空。
- 无 Apple 分析时 Beat/Smart 拒绝；有本地 loudness 时 DeadAir 可接管，否则走 style 1（时长 ≥2 s）A1 fallback。
- 唱歌（Karaoke/Band-SCNet）的 ONNX Runtime 依赖、proguard keep、sing/** 与 bandscnet_dsp 保持不变；本次只移除 AutoMix 的两个 ONNX 模型和 BeatNet。

### 14.3 验证

- :automix:testDebugUnitTest：232 tests / 0 failures。
- GitHub Actions Build（run 51629328894，commit dd7d910）通过：Build debug APK、:automix:testDebugUnitTest、app 定向套件（reverb/routing/style/effect/fallback/decision/bridge/core，共 203 tests）。
- GitHub Actions Release test build（run 51630743338，commit dd7d910）通过。
- AutoMixFallbackPlanTest、AutoMixDecisionTest 已加入 Build 定向测试列表；新增覆盖：设置模式/曲线映射、自动过渡 vs 交叉淡入淡出触发、bar fallback、无 loudness 不跑 Smart/DeadAir、无 vocal 空、无 Apple 分析 fallback-only、inputSummary Apple-only 来源。

## 15. 本地 loudness 恢复与无 plan 兜底（2026-12-25）

### 15.1 本地 loudness 来源

- **曲线**：新增 `AutoMixLoudnessCurve`（50 fps，20 ms 帧步进，64 ms RMS 窗，-120 dB 下限，RMS 下限 1e-6）。`samples(audio, sampleRate)` 支持任意采样率，本地 22.05 kHz PCM 直接生成 20 ms 帧（hop 441 / window 1411），无需重采样。
- **解码**：新增 `LocalAudioDecoder` / `LocalLoudnessAnalyzer`。`MediaExtractor` + 平台 `MediaCodec` 读取本地/下载文件（`content://`、`file://`）；保留 ALAC（`AlacDecoderSession` + `csd-0` cookie）与 AC-3/E-AC-3（`Eac3DecoderSession`，失败再回退平台）路径、负 PTS 预滚处理、7.1.4 BS.775 下混与 22.05 kHz 线性重采样。30 s 分块解码、最多 299 s；实际解码时长写入 `LocalLoudness.durationMs`。超过 299 s 的曲目只覆盖前 299 s，DeadAir 的尾部 2 s 条件不满足时仍走 style 1，不会整首无过渡。
- **调度与缓存**：`LocalLoudnessAnalyzer.curve(mediaId, durationHintMs)` 单飞（`Deferred`）、跨曲串行（`Mutex`）、LRU 8、失败不缓存；`cached(mediaId)` 供同步紧急兜底读取；`prefetch` 非阻塞预取；`clear/close` 取消在途任务。
- **接线**：`MusicService` 以 `mediaUriProvider.resolveLocalSource(mediaId)` 作为 resolver 构造 `LocalLoudnessAnalyzer` 并注入 `AutoMixController`。`AutoMixController` 在 Apple `loudnessCurve` 缺失、非有限或无法映射（无已知时长）时取本地曲线；Apple 曲线始终优先。`CupertinoTrack.localLoudness` 进入 bridge 的 `songLoudnessSamples`，用于 outgoing 响度门、trailing ratio、Smart 前置条件与 DeadAir。
- **行为**：
  - 本地曲目（`apple = null`）没有 beat grid/section，Beat 与 Smart 拒绝；两边本地曲线显示静音尾/静音头时 DeadAir/Gapless 被选中，否则 style 1。
  - Apple 有 beat/section 但无可用曲线时，本地曲线同样能喂 Smart/Beat；Apple 曲线非有限值或缺少可映射时长时视为无 map，允许本地曲线补位。
  - `inputSummary` 的 `loud=` 现在输出 `apple:N`、`local:N` 或 `none`，日志可直接区分来源。
- **预取**：控制器在换曲、时间线变化、完成过渡、repeat/shuffle 变化及启用/切换模式时预取当前与下一首的 Apple analysis/genres 和（Apple 无曲线时的）本地 loudness；过期任务取消。Apple 预取失败不记永久 miss，plan 阶段仍会重试；plan 阶段失败才记 miss。

### 15.2 无 plan 兜底

- **Bridge**：新增 `CupertinoAutoMixBridge.fallbackPlan(outgoing, incoming, catalog, currentOutgoingPositionMs, allowUnknownIncoming, allowLateStart)`，只运行 A1 fallback 层；两个开关默认 `false`，正常 `planWithFallback` 的 target 行为不变。
  - `allowUnknownIncoming`：incoming 时长未知时，style 1 使用名义 2 s incoming 窗口（style 1 本来就只用 incoming 前 2 s）；DeadAir 仍要求真实 incoming 时长，不启用。
  - `allowLateStart`：播放头已进入/越过 fallback outgoing region 时，把 outgoing start clamp 到当前位置、两 lane 截短到剩余窗口；DeadAir 的 gapless ramps 按截短后的 region 重建。仅当 `planWithFallback` 返回 null 时由 `cupertinoPlan`/紧急路径传入；正常 `planWithFallback` 仍拒绝晚到候选。
- **Controller `cupertinoPlan`**：删除 `incomingDurationMs <= 1000` 早退。时长按 metadata → 本地曲线时长 → observed → unknown 解析；正常先走 `planWithFallback`，返回 null 再走 `fallbackPlan(allowUnknownIncoming = incoming 未知, allowLateStart = true)` 并记录 `cupertino emergency fallback plan`。
- **紧急 fallback**：`installEmergencyFallback` 为同步、只读缓存路径（`cachedAnalysis` / `cachedGenreIds` / `localLoudness.cached`），在以下情形构造 plan：`cupertinoPlan` 返回 null、分析抛异常/OOM、standby 截止（`autoMixFallbackWindowMs = max(1 s, 配置时长) + 5 s`，默认 8 s 窗口 → 13 s）仍无 plan、已 resolved-null 的对到达截止窗口。成功后设置 `smartPlan`、`smartPlanPair`、`smartPlanResolved` 并 `prepareNext(force = true)`；只有构造不出任何 fallback 候选（style 1 要求两侧 ≥2 s；DeadAir 要求两侧响度 map 且 region 为正；或播放头已越过 outgoing 末端）才放弃。
- **resolved-null 卡死修复**：`prepareNext` 原先把 `smartPlanResolved && smartPlan == null` 的早退放在 targetChanged 重置之前，导致一个失败对之后所有曲目都不再分析。现在先按 target/pair/outgoing 身份重置 `analysisTask`、`smartPlan`、`smartPlanPair`、`analysisOutgoingId`、`smartPlanResolved`、`fallbackAttempted`、`prepared*`，再处理 resolved-null；下一对恢复正常分析。`analysisOutgoingId` 额外覆盖 repeat-one 目标 id 不变但播放周期已切换的情况；repeat 回调、seek 与暂停恢复也会清除 resolved-null/fallback 状态，使下一轮/恢复后重新分析。
- **plan 归属**：`smartPlanPair = outgoingId to incomingId` 校验 plan；紧急 plan 没有 `analysisTask.attempt` 也能被 `prepareNext`/`monitorPosition` 识别，standby 按 DeadAir 的 `incomingStartMs`（如 1.5 s 静音头）正确预载并触发。
- **截止行为**：最终窗口（配置时长 + 5 s，默认 13 s）在准备 standby 前尝试紧急 fallback，保证 DeadAir 的 incoming start 被采用；已有 plan 时取消 pending analysis 并 settled；无 plan 时沿用 skip + resolved，但 target/outgoing 变化或 repeat/seek/resume 会重置，不再永久停摆。
- **生命周期**：暂停时递增 `preparationGeneration` 并取消 pending analysis（恢复后重跑，不错误 settled；resolved-null 状态在恢复时清除）；配置变化同样失效旧分析；质量切换会取消旧预取并清空本地 loudness 缓存（避免复用旧音质字节的曲线）；`release` 取消预取并关闭 `LocalLoudnessAnalyzer`。
- **明确偏离**：正常 target parity 路径（`planWithFallback` 默认参数）不变；未知 incoming 与晚到截断仅发生在 `planWithFallback` 失败后的兜底路径，用于避免“整首无过渡/无提示”。本地 loudness 是对 target 宿主 `AudioAnalysis.loudnessCurve` 的本地补位；Beat/结构/vocal 仍只来自 Apple。

### 15.3 测试与验证

- 新增/扩展单测：`AutoMixLoudnessCurveTest`、`AnalysisDecodeTest`、`LocalLoudnessAnalyzerTest`、`CupertinoAutoMixBridgeTest`（本地曲线 DeadAir、本地曲线喂 Smart、Apple 优先、非法 Apple 曲线回退本地、未知 incoming、晚到截断、DeadAir 晚到截断、inputSummary 来源）、`AutoMixFallbackPlanTest`（紧急 fallback 未知时长/晚到/本地 DeadAir）、`AutoMixDecisionTest`（截止窗口、紧急触发、plan pair、时长优先级、Apple 曲线可用性、outgoing 身份变化/重复循环重置、本地曲线使用条件）。
- Build workflow 定向测试列表已加入 `AnalysisDecodeTest`、`AutoMixLoudnessCurveTest`、`LocalLoudnessAnalyzerTest`。
- 验证记录（2026-12-25，commit 2e036ee）：
  - GitHub Actions Build run 51732397204 通过：Build debug APK、`:automix:testDebugUnitTest`（232 tests）、app 定向套件（248 tests，0 failures，含新增 3 个测试类）。
  - GitHub Actions Release test build run 51733820540 通过（R8 + 资源压缩 + debug 签名，commit 2e036ee）。

## 16. BM 过滤 style（8/9/12）过渡杂音排查与音频处理对齐（2026-12-25）

### 16.1 范围与效果对齐结论

- 三个可达 BM 过滤 style：**8 BM - Filter high to low**、**9 BM - Filter expansion**、**12 BM - Long filter high to low**。共同指令：TIME_STRETCHING（ts_rate 1↔2）、LOW_PASS / HI_PASS、RECEIVE_MIXER（out_gain）。
- 默认 `AutoMixCore.Core26` 只运行 filtered crossfade，即这三个 BM style；CORE27 另含 15–20。两个 core 下 8/9/12 都可达，因此本次同时覆盖 **CORE26（25G83 `TahoeLaneDsp` timeline）** 与 **CORE27（26B131 `TahoeDsp27` recipe）** 两条音频路径。
- 先按 target 核对效果映射：catalog 指令、placement/automation 时间、曲线（ease-out-2 / ease-in-4 / ease-out-0.5）、滤波类型与截止频率、Q（主滤波 `10^(reso*0.05)`；25G83 `TahoeBiquad` 固定 Q=1）、HP→LP 顺序、direct-form-I biquad 系数、激活阈值（CORE27 LP `(0, sr*0.4995)` / HP `(10, sr*0.4995)`；CORE26 LP/HP `(0, sr*0.4995)`）、out_gain ramp、ts_rate 端点与速率计划。均与 target 一致（`StyleEffectsParityTest`、`AutoMixFilterTest` 覆盖），**不是效果映射错位**。

### 16.2 与 target 的音频处理差异（修复前）

1. **更新粒度/时基**：CORE27 target `TahoeDsp27.processStereo` 按 `SUBBLOCK_FRAMES = 64` 分块，在每块中点 song time 精确求值 automation 并重配 biquad；CORE26 target `TahoeLanePlanBuilder.buildDsp` 按 song time 每 10 ms 建 filter key（`TahoeLaneTimeline`），`TahoeLaneDsp` 以 2.5 ms（≤128 帧）sub-block 线性插值并重配 DF1 biquad。app 则由 controller 每 20 ms 用 20 ms 采样的 `LaneTrack` 写 filter state，`AutoMixEffectProcessor` 每个 Media3 输入 buffer 才 refresh 一次。cutoff 实际按 20 ms~buffer 阶跃，在 BM 8/9/12 的 20 kHz HP/LP 起点附近产生明显 zipper/click（默认 Core26 同样受影响）。
2. **预臂与预载**：target 在过渡前预臂：CORE27 `armDsp27`（窗口 `[start-0.15 s, end+5 s]`，按 song time 处理 PCM）；CORE26 `preArmOutgoingLane`/`armLane` 把 song-time filter timeline 装到 `TahoeLaneDsp`（timeline 在区间前保持 startValue）。incoming pre-buffer 也按 song time 扫滤波；app 的 incoming pre-buffer 用 progress-0 静态滤波（style 8/9 的 HP 20 kHz / LP 1.2 kHz），outgoing pre-buffer 未滤波。pre-buffer 排空后切到 20 ms 调度时 cutoff 跳变，产生“啪”声。
3. **out_gain 位置**：CORE27 target 在 `TahoeDsp27` 末尾按 64 帧（sub-block 中点）乘 RECEIVE_MIXER out_gain（DSP27 armed 时 window gain 恒为 1）；CORE26 target 在 `TahoeLaneDsp` timeline 内包含 gain（`TahoeLanePlanBuilder.buildDsp` 收集 kind=0 out_gain effect；`isBeatDspGainArmed` 为真时 `TahoeNativeWindowBridge.gain` 返回 1），`applyTimeline` 取 sub-block **end** 的 gain 作为 target，`applyGain` 逐帧线性 ramp。app 两个 core 都用 `deck.volume` 20 ms 步进应用 style gains（且 17/18/19 outgoing 无 out_gain 时 app 会退回 base equal-power，而 target 为 1）。默认 CORE26 的 20 ms 幅度台阶/非 song-time 映射是残余 zipper/pop 的另一来源。
4. **pitch rate plan**：app 到 `beginTransition` 才 publish rate lane；incoming pre-buffer 按常量 start rate 拉伸，而不是 song-time ramp；target 预臂 rate plan（首 block 用 armed 初始速率，后续按 rate plan）。
5. **biquad 记忆**：target 每次 arm 新建 `TahoeDsp27` / 重置 `TahoeLaneDsp`（滤波记忆清零）；app 只在滤波激活时 reset，未按新 schedule 清零。
6. **预臂生命周期**：target 的 outgoing 预臂只在过渡确实会重叠时生效；app `prepareNext` 在 standby 尚未 ready 时就 arm outgoing。若 standby 迟到/失败，outgoing 会被单独滤波/淡出/变速（CORE27 out_gain 1→0 甚至会把 outgoing 单独静音）。
7. **取消恢复**：app cancel 时清除 schedule 后新 PCM 的 out_gain 直接回到 1，而缓冲中已烘焙的 PCM 仍是淡出后的增益（如 0.2），造成 step/pop；旧 deck.volume 路径的 200 ms recovery 不再生效。

### 16.3 修复

- **精确 song-time ramps**：`AutoMixStyleFilters` 增加 `outgoingRamps` / `incomingRamps`（`ResolvedRamp`，绝对 song time；bridge `styleRender` 用 `LaneExpander.resolveRamps` 填充）。`autoMixFilterSettingsAtSongTime` 按 target 语义精确求值 HP/LP/resonance/remix filter，替代 20 ms `LaneTrack` 近似。
- **音频线程 schedule**：`AutoMixFilterState` 增加不可变 `AutoMixFilterSchedule`（filters/lane/ramps/startMs/endMs/outGainInDsp/gainRampPerFrame）。`SmartAutoMixPlan.filtersInDsp` 与 `outGainInDsp` 在 **CORE26 与 CORE27 BeatMatched** 且存在 filter schedule 时为 true；`gainRampPerFrame` 仅 CORE26 为 true。`armFilterSchedule` 按 deck 预臂：incoming 在 standby pre-buffer 前 arm；outgoing 仅在 `standbyReadyForTransition` 为真时 arm，否则清除，避免 standby 迟到时 outgoing 单独滤波/淡出/变速；`beginTransition` 在 overlap 真正开始时再 arm 两 deck。`clearPreparedState`/`resetAutoMixFilters`/finish/cancel 清除；schedule armed 时 controller 不再写 20 ms filter/volume 设置（保留无 schedule 的 legacy fallback）。
- **64 帧处理**：`AutoMixEffectProcessor` 把输入按 64 帧 sub-block 处理，用 `StreamMetadata.positionOffsetUs` + 已处理帧数计算 song time。CORE27 按 `TahoeDsp27` 取 sub-block 中点 filters/out_gain 并保持到块末；CORE26 按 `TahoeLaneDsp` 取 sub-block **start** filters、**end** out_gain，并逐帧线性 ramp。窗口 `[start-0.15 s, end+5 s]`；新 schedule 重置 biquad 记忆；effects state 也按 64 帧刷新。CORE26 的 64 帧精确曲线比 target 的 10 ms key/2.5 ms 插值更细，同样按 song time 连续更新且不重置滤波记忆。
- **out_gain 进 DSP（两个 core）**：CORE27 在 DSP 末尾按 sub-block 中点乘 `out_gain`；CORE26 按 target `TahoeLaneDsp` 在块末取 out_gain、逐帧 ramp。`beginTransition` 与 transition loop 对两个 core 都保持 deck volume = 1；17/18/19 outgoing 无 out_gain 时自然保持 1，与 target 一致。Smart/fallback 仍走 controller 的 20 ms filter/volume 路径。
- **pitch 预臂**：`prepareNext` 提前 publish incoming pitch rate plan（pre-buffer 按 song-time rate ramp）；outgoing pitch plan 仅在 standby ready 后 publish，避免单独变速。incoming pre-roll 位于 lane 首个 step 之前，app 的 42.67 ms pre-roll 几何使用 `incomingStartRate` 作为 fallback（target `TahoePitchWarmup.prerollRate` 只在首个 block 用 armed rate，之后 512-hop loop 用 rate plan；app 的 fallback 避免 pre-roll 以 1x 拉伸后在 incomingStart 处跳到 2x）；`clearPreparedState` 清除 pitch plan。
- **取消恢复**：`cancelTransition` 调用 `resetAutoMixFilters(recoverOutGain = true)`，`AutoMixFilterState` 记录 recover 请求；音频线程看到 schedule 清除后，把最后烘焙的 out_gain 在 200 ms 内线性 ramp 回 1（`OUT_GAIN_RECOVERY_MS`），避免“缓冲 PCM 已淡出、新 PCM 突然满幅”的 step/pop；正常 finish 不做 recovery。
- **结论**：默认 CORE26 与 CORE27 的 BM 8/9/12 过渡 filters 与 out_gain 都已改为按 song-time 精确求值、预臂、覆盖 pre-buffer，并分别遵循 25G83（per-frame gain ramp）与 26B131（midpoint constant）的增益语义。剩余非 click 级差异见 16.4；效果参数本身与 target 一致，不需要放弃 target 对齐去改参数。

### 16.4 测试与验证

- 新增/扩展：`StyleEffectsParityTest.bmStylesCarryExactSongTimeFilterRampsAndEvaluateLikeTahoeDsp27`（8/9/12 关键 song-time cutoff 精确值）、`AutoMixEffectTest.effectProcessorEvaluatesAnArmedFilterScheduleEvery64FramesAtSongTime`（单大 buffer 对比 64 帧参考）、`AutoMixEffectTest.effectProcessorBakesTheDsp27OutGainIntoPrebufferedPcm`（CORE27 midpoint 常数 gain）、`AutoMixEffectTest.effectProcessorRampsCore26OutGainPerFrameFromTheEndKey`（CORE26 end-key + per-frame ramp）、`AutoMixFilterTest.filterSchedulePublishesAsOneImmutableStateAndClearsCleanly`、`CupertinoAutoMixBridgeTest.beatMatchedPlansMoveOutGainIntoTheDspSchedule`（CORE27/CORE26 flags、CORE26 gainRampPerFrame、fallback false）。
- Build workflow 定向测试列表加入 `AutoMixFilterTest`（其 schedule 状态测试随 CI 执行）。
- 已知但不属于本次 click 的差异：CORE26 target `TahoeLaneDsp` 在 pitch **之后**处理，app 的 effect processor 在 pitch **之前**（CORE27 DSP27 在 target 也在 pitch 之前）；CORE26 用 64 帧精确曲线 vs target 10 ms key/2.5 ms 插值；CORE26 HP 在 fc=10 Hz 时 target 仍 active、app 阈值 >10；target CORE26 timeline 在 arm 后保持首/末 key，app 用 `[start-0.15 s, end+5 s]` 窗口；target 首 block pitch 用 armed rate、后续按 rate plan，app 按 42.67 ms pre-roll 几何用 `incomingStartRate` fallback。上述差异已确认不是 BM 8/9/12 的 20 kHz 滤波阶跃/预载跳变来源，本次保留 target 曲线与参数，只对齐时序、粒度与增益路径。
- 验证记录（2026-12-25，commit f7cef49；代码同 cba9cdd，另含 nullable schedule 修复）：
  - GitHub Actions Build run 51785441399 通过：Build debug APK、`:automix:testDebugUnitTest`（232 tests）、app 定向套件（267 tests，0 failures，含 CORE26 gain-ramp、cancel-recovery、CORE26/CORE27 bridge flags 测试）。
  - GitHub Actions Release test build run 51786425315 通过（R8 + 资源压缩 + debug 签名）。

