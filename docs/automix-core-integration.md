# AutoMix 26 / 27 双核心接入记录

分支：`experimental/and-mix-integration`（基于 upstream main `bf39baa`）
参考实现：[And-Mix](https://github.com/yuanxiaona09/And-Mix) commit `609425f`（`0.6.0-beta33`）；另以用户提供的 `And-Mix-0.6.0-beta34.apk` 反编译 DEX 与原生 `libam_apple_schedule.so` 做行为/表对照
范围：只接入 AutoMix 相关能力；不引入 USB 独占、高精度重采样或 Xposed 形态。

## 1. 接入结果

| 能力 | 状态 |
| --- | --- |
| 26 核心（25G83） | 已接入，默认核心 |
| 27 核心（26B131 / iOS 27.2.1） | 已接入，设置中标记为实验性 |
| 设置切换 | 设置 → 播放 → 自动混音 → 混音核心，26 / 27 即时生效并持久化 |
| 决策顺序 | Beat → Smart → DeadAir → Fallback，与 And-Mix 一致 |
| Smart 过渡（3/33/4/44） | 已接入决策、区域、增益与 reverb 效果 |
| 旧 MeloX 兜底 | Cupertino 引擎下不再偷偷回落；仅显式 Legacy 引擎保留 |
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
- Smart 实时增益：outgoing 保持 1.0；3/33 incoming 保持 1.0，4/44 incoming 前 2 s ease-out-0.5 从 0 到 1；不再落回通用等功率淡入淡出。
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
- **Smart 与本地曲目**：结构/乐器扫描对所有曲目都运行（不再因缺少 Apple genres 跳过），否则 Smart 只能用 bar 近似 sections；Cupertino 不再用固定时长的定时 fallback 顶替尚未到达/已全部拒绝的决策，统一等 Beat→Smart→DeadAir→Fallback。
- **beta34 Smart**：incoming trend 的 falling 分界为 -6 dB（与 beta34 DEX 对照）；强一致上升返回 consistency bit，允许选 3/33。
- **25G83 效果表对照**：从 beta34 的 `libam_apple_schedule.so` 表读出 8/9/12 的 effect 行，确认与 `TransitionStyles.json` 的 LP/HP/gain/rate 定义一致；当前 26 核心复用这些 JSON 表有原生对照依据。

## 6. AUNewTimePitch 接入尝试（2026-12-23）

本轮把之前未接线的 `AutoMixTimePitch.kt`（AUNewTimePitch 的 Kotlin 直译）接入了 Media3 的音频处理器链：

- 新增 `AutoMixTimePitchAudioProcessor`：支持 PCM 16-bit / Float、单声道 / 立体声；按 target `TahoePcmStream.windowFrames` 的采样率档位（512/1024/2048/4096/8192）选择窗长；用当前 `PlaybackParameters.speed` 驱动 `AutoMixTimePitch`，并实现 `getMediaDuration` / `getDurationAfterProcessorApplied` 的倍率映射。
- 新增 `AutoMixAudioProcessorChain`：按 `DefaultAudioSink.DefaultAudioProcessorChain` 的顺序保留 EQ、`AutoMixEffectProcessor`、karaoke、silence skipping，把最后的 Sonic 换成 Apple pitch；`applyPlaybackParameters` 只把 rate 交给这条链。
- `MusicService` 在普通输出路径关闭 AudioTrack playback parameters，改用该链，避免 AudioTrack/Sonic 与 Apple pitch 双重变速；USB bit-perfect 保持原来的 Media3/Sonic 链不变。
- 按 target `TahoePcmProcessor` / `TahoePitchWarmup` 补了 7/8 窗口历史预热、预热 replay 丢弃、首次非 1 倍速才启动、启动后在 rate=1 继续走透明 overlap-add 而不是直接旁路（避免交接时跳过约 40 ms 音频）。
- 不支持的多声道/非 16-bit/float 格式直接旁路，不会因为音频格式让播放失败。

### 6.1 原生 Smart 33/44 与尾音（可选二进制）

- 新增 `dev.amautomix.diagnostics.TahoeSmartPcm` JNI 包装和 `AutoMixSmartPcmProcessor`：对 outgoing 使用 And-Mix 的原生 `TahoeSmartPcm`，在出入 `effectEndFrame` 后由原生状态生成 5–6 s 的 reverb tail；输入结束后由 processor 继续 `getOutput` 排空尾音。
- `AutoMixController` 在 Smart 33/44 时把 outgoing 的 style/regions 交给该 processor；`finishTransition` 不立即停掉 outgoing deck，而是保留它直到 `tailFinished`（最多 8 s 兜底），期间不准备下一首；尾音结束后再 stop/clear/prepare。
- Smart 33/44 现在始终由 `AutoMixSmartPcmProcessor` 处理 outgoing 33/44 reverb 与尾音：有 native 库时使用 `TahoeSmartPcm`，没有时使用纯 Kotlin `KotlinSmartPcm`（同一组从 beta34 `.so` 提取的参数：high decay 6 s、low decay 5 s、min delay 0.9 s、max 0.05 s、wet 100%、send 0→0.75/2 s、return 1，尾音 6.5 s）。bridge 对 33/44 返回 `styleEffects=null`，JSON AUX_REVERB 不再重复执行。

**二进制不入库**：`libam_apple_schedule.so` 是从用户提供的 `And-Mix-0.6.0-beta34.apk` 中提取的第三方二进制，And-Mix 没有 LICENSE，仓库又是 public；`app/src/main/jniLibs/` 本来就由 `.gitignore` 排除。当前树和分支历史都不包含该 `.so`。

- 本地/私有构建：`scripts/stage-andmix-native.sh /path/to/And-Mix-0.6.0-beta34.apk`，把 `.so` 放到被忽略的 `app/src/main/jniLibs/arm64-v8a/`，再构建。
- CI：设置仓库 secret `ANDMIX_NATIVE_B64`（APK 提取的 `.so` 的 base64）后，Build / Release-test 会临时写入；没有 secret 的 CI 构建会自动走 JSON fallback，不包含 native tail。
- 公开分发该二进制前，必须先取得 And-Mix 上游作者的授权；详见 `THIRD_PARTY_NOTICES`。

### 6.2 incoming 预滚与 512-frame tempo

- incoming 预滚：按 target `TahoePreRoll` 把 incoming 提前一个窗长 seek，静音起播；预滚时长 = 窗长 / `incomingStartRate`，由独立的 1–20 ms 定时器在 outgoing 计划起点前触发，避免 40 ms 主监控的误差。
- tempo：`AutoMixTimePitchAudioProcessor` 现在读取每 deck 的 `AutoMixRateLane`（controller 在 transition 开始时发布，20 ms 更新 fallback），以 512-frame hop 计算每个输入块的 song-time rate；输出位于 rate plan 窗口内时按 `autoMixTempoRate` 取样，否则回退到控制器算出的 rate。

仍保留的近似：预滚使用 48 kHz 窗长（4096），44.1 kHz 时目标窗长同为 4096 但也按 48 kHz 秒数计算，可能有 <8 ms 偏差；native tail 的停止兜底为 8 s；incoming 预滚不改变目标计划起点，而依赖定时器和 target 的因果补偿思路近似。

## 7. 构建与验证

- `:automix:testDebugUnitTest`（`-Pglasmio.source=false`）：201 tests, 0 failures；包含 25G83/26B131 评分、bar-span BPM、PlannerCore 选择、29 个 Smart 用例、5 个 Flex event 用例，以及 `NativeTempoMath` 的 26 个 C-oracle 对照用例。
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
- **稳定范围 fail-closed**：`beatStabilityMap` 为空时不再保留 nominal window；桥接层对本地/BeatNet 曲目合成整首稳定段，Apple grid 仍按素材的 tempo segments。
- **25G83 style 12**：`baseIncoming` 改为 prepared/truncated incoming，再按 32/16/8 个完整事件位移；`prepareBeatPair` 的 incoming trim 改为完整事件 ordinal，并保留“落到 scale-0 就拒绝”的语义。
- **25G83 tempo tags**：style 8/9/12 的 `leadBpm/baseBpm/followBpm` 改为 trimmed outgoing / prepared incoming / executed incoming 三个真正锚点，缺失按 target 拒绝，不再用 mean fallback。
- **style 9 eligibility**：新增 `leadMelodicness/followMelodicness`、music/vocal map resolved 标志；`eligibleWith = 兼容 key 或 melodicness 在 [0.25,1.0] 之外`；bridge 传入 Apple melodicness 并区分 Apple/instrument map。
- **leading vocals**：目标最强票语义（strength 5 是否决）、`followVocals` 为空时不再用 pair-level 回退、候选起点改为事件流 `firstBeat-4` 且要求非 scale 0。
- **loudness**：`buildLoudnessMap` 有任意非有限样本时整张 map 视为 null；空 region 在非空 map 上不再通过；`trailingLoudnessRatio` 只在 target 的 vocal-map 前提下计算（core26：vocal map known；core27：followVocals 非空）。
- **26B131 schedule admission**：新增 beta34 的 `scheduleRecipe` 数值门（relationship、out/in bar 数、scaledIn/out ratio、非 HipHop/Pop 要求相等），不满足的候选不再替换 `bestForStyle`。
- **26B131 Smart placement**：`SmartCrossFadePlanner.plan` 增加 `observedOutgoingDurationSeconds`；区域构建/裁剪仍用 catalog duration，placement 用 observed asset duration；asset 已知而当前位置未知时按 UNKNOWN→拒绝，asset 未知时不检查 placement。`CupertinoTrack.observedAssetDurationMs` 由 controller 的解析媒体时长填入。
- **26B131 其他**：core27 tone gate 改用 raw `tonalityTag <= 0`；候选/placement 比较去除多余 epsilon；mean multiplier 在 mean 不可用时回退 candidate start BPM。

### 8.3 仍待完成/已知边界

- **SmartPcm Kotlin fallback**：已实现 `KotlinSmartPcm`（`app/src/main/java/com/ljyh/mei/playback/automix/KotlinSmartPcm.kt`），无 `.so` 时由 `AutoMixSmartPcmProcessor` 使用；参数来自 beta34 表提取（33/44 的 high/low decay、delay、wet、send 2 s ramp、return），活动窗 + 6.5 s 自然尾音。它不等同于 native delay-line 存储的逐字节移植；native 库存在时仍优先 native。
- **native candidate 路径已接线**：`AutoMixPlanner.genericCandidates` 现在直接调用 `NativeTempoMath` 的 outgoing/incoming end downbeat 与 `buildCandidateRanges`（完整事件 ordinal + stable suffix + interval gate）；lastSection 仍走 26B131 的自有 grid。`TempoMap` 的 candidate mean/start BPM 仍保留时间/bar 实现，尚未整体切到 `NativeBeatSpan`。
- **F10 已确认**：beta34 `TransitionDiagnostics.probeLoudnessRegions` 的 JADX fallback 反编译显示，policy 路径在 nonSilent 与 rhythmic 都有限时取 `max(nonSilent, rhythmic)`，当前实现正确；`stylingRegionsAt` 的 nonSilent-only 只是 timeline/diagnostic 路径，不是 policy 输入。
- **F11 已从近似升级为真实输入（可用时）**：`flexml-analysis` 的真实 `videoEvents` 现在由 `AppleMusicAudioAnalysisSource` 单独抓取并解析，`AppleFlexEvent` → `FlexMarker` → `TransitionInfo.flexEvents`；`FlexEvents` 和 `SmartCrossFadePlanner.structureEvents` 优先使用真实 scale 0/1/2/3 事件，`TransitionInfo.downbeatList` 也以真实非短事件为 bar 域。只有歌曲/网络没有 flexml 数据时才退回 scale-2 的 tempoSegments 近似。
- **F8 非 4/4 剩余的 scale-1/2/3 划分、F9 的 incoming asset duration、F6 的完整 `resolveLane`/`alignedBeatSchedule27` 检查**：数值门已实现，调度器/ramp 可执行性仍需后续接入。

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
- 用 **music.apple.com 页面 JS 里的 developer JWT** + `Origin: https://music.apple.com`、`Referer`、`x-apple-renewal: true` 实测：
  - `GET /v1/catalog/us/songs/1685653199/audio-analysis` → 200；
  - `GET /v1/catalog/us/songs/1685653199/flexml-analysis` → 200，约 3.6 KB；
  - `data[0].type = flexml-analysis`，`attributes.videoEvents` 有等长的 `timeInSeconds`/`score`（该曲 370 个）；样例 scores 以 `200,875,200,...,699,...,400,...,899` 出现，确实编码 beat/bar/segment/section。
- 这说明 F11 所说的 scale-2/3 真实时间并非只能通过 Apple Music 私有模型获得，公开 catalog endpoint 可以取到；target 走 hook 只是因为它在官方 app 进程里复用客户端的 OkHttp 实例与鉴权。

### 9.3 本轮接入

- `AppleMusicAudioAnalysis` 增加 `flexEvents: List<AppleFlexEvent>`（time/scale/amplitude）；`AppleMusicAudioAnalysisSource.analysis` 在拿到 audio-analysis 后再抓 flexml，解析失败/无资源时保持空。
- Bridge 把 `AppleFlexEvent` 映射为 `FlexMarker` 放进 `TransitionInfo.flexEvents`。
- `FlexEvents` 优先直接用真实 scale 0/1/2/3 流构造 eventOrdinal/nonShortOrdinal/downbeat；`TransitionInfo.downbeatList` 也从真实非短事件派生，保证 candidate/trim/style-12 的 bar 域一致。
- `SmartCrossFadePlanner.structureEvents` 优先用真实 flex 流，`incomingRhythmicStart` 因此能使用真实 scale-2 boundary；只有无 flex 数据时才用 tempoSegments 近似。
- 同时修正了 developer token 选择：JS bundle 中首个 JWT 是 `AMPWebPlay` 播放器 token，直接请求 amp-api 会 401；现在优先选择 issuer 不是 `AMPWebPlay` 的 developer token。

### 9.4 边界

- 只有当歌曲的 flexml 资源存在且请求成功时才使用真实事件；否则仍回退现有重建。
- 尚未在物理设备上验证 app 内实际抓取；但相同 token/header 的 curl 请求已拿到 200 和 payload，且 target 源码的 endpoint 构造与此一致。
- `FlexEvents` 使用真实事件后，桥接层仍会保留基于 beats/bars/sections 的旧字段供其他模块使用；这些字段与真实事件可能不完全一致，后续可继续统一。
