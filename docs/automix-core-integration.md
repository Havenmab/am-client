# AutoMix 26 / 27 双核心接入记录

分支：`experimental/and-mix-integration`（基于 upstream main `bf39baa`）
参考实现：[And-Mix](https://github.com/yuanxiaona09/And-Mix) commit `609425f`（`0.6.0-beta33`）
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
  - `CORE26`：只跑 filtered crossfade（styles 8/9/12），25G83 评分与 recipe bars。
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

## 5. 构建与验证

- `:automix:testDebugUnitTest`（`-Pglasmio.source=false`）：161 tests, 0 failures；包含 25G83/26B131 评分与 PlannerCore 选择、29 个 Smart 用例。
- App 侧新增 `CupertinoAutoMixCoreTest`（核心差异、Smart 决策与增益、过晚 placement 拒绝）与 `AutoMixDecisionTest` 核心偏好用例。
- 环境：本机补装 Android SDK 37.2 / NDK 27.1 / CMake 3.22.1；Gradle 冷启动首次约十余分钟。App 级测试结果见最终提交说明。
