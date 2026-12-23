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

仍保留的差异：Smart 33/44 的 `TahoeSmartPcm` 原生 reverb 尾音（以及目标在 transition 结束后继续渲染 tail 的时长/释放逻辑）尚未接入；当前仍由 JSON `AUX_REVERB` + 现有 `AutoMixSmartReverbReturn` 完成，并在过渡结束时停止 outgoing deck。该差异主要影响 33/44 的尾音长度与断尾，不影响选曲/风格/起点决策。

## 7. 构建与验证

- `:automix:testDebugUnitTest`（`-Pglasmio.source=false`）：161 tests, 0 failures；包含 25G83/26B131 评分与 PlannerCore 选择、29 个 Smart 用例。
- App 侧新增/更新 `CupertinoAutoMixCoreTest`（无 genre 的 26 核心、26 最高分、27 的 current+10.5 门、Smart 决策与增益）、`CupertinoAutoMixBridgeTest`（未知 genre 不再造 family）、`AutoMixDecisionTest`（Cupertino 不再用定时 fallback）。本机 1.8 GiB 内存上 App 全量 Kotlin 编译 30 分钟未完成，故 App 编译与 release-test APK 由 GitHub Actions 验证。
- 环境：本机补装 Android SDK 37.2 / NDK 27.1 / CMake 3.22.1；Gradle 冷启动首次约十余分钟。App 级测试结果见最终提交说明。
