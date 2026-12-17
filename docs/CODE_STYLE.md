# am-client 代码风格与协作标准

适用范围：仓库内的所有代码与文档。优先级高于个人习惯。与既有 MeiloX 代码冲突时，**新写或改动的代码**按本标准执行，**未改动的代码不重排**。

## 1. 硬限制（机器与流程）

1. 本机（2026-12-06 迁移后：31 GiB 内存、32 核、JDK 21，Android SDK 见 `local.properties` 的 `sdk.dir`）
   可以本地构建。改完代码先本地跑 `./gradlew :app:assembleDebug`（或加 `:app:testDebugUnitTest`），
   CI（`scripts/ci.sh build`）仍是最终验收。
2. 本机有 Android SDK，`adb` 与模拟器都可用；真机行为仍按第 4 条以真机可观测结果为准。
3. 跑 Gradle 一律加 `--no-daemon -Pkotlin.compiler.execution.strategy=in-process`，输出重定向到日志文件再 grep：
   Gradle/Kotlin daemon 会继承输出管道并常驻，不加这两个参数时命令打印完 `BUILD SUCCESSFUL` 也不会返回。
   `adb` 同理：先让 adb server 以独立后台任务起一次，前台 adb 命令才会正常退出（客户端会顺手拉起常驻 server）。
4. Robolectric 首次运行要联网下载依赖。CI 偶发 `MavenArtifactFetcher` 失败属于网络抖动，重跑即可，不要为此改代码。
5. 验收以**真机可观测结果**为准：APK、日志行、测试数。报告失败要写清哪一步、哪一行、哪次 CI run。
6. `.secrets/` 下的任何内容不得进入提交、聊天、日志或截图。

## 2. Kotlin 基础

- 官方风格；4 空格缩进；行宽不超过 120；LF 换行；文件末尾空行；无行尾空格（见 `.editorconfig`）。
- 显式可见性：默认 `private`，模块内 `internal`，确实需要跨模块时才 `public`。不要为了省事去掉 `internal`。
- 不用 `!!`、通配符 import、`println`；不写注释掉的代码。
- 优先不可变：`val`、不可变集合、`data class` + `copy()`。
- 一个文件一个主要类型。
- 新增文件控制在约 500 行以内。修改既有大文件时不要顺手拆分。
- 注释写"为什么"，不写"做了什么"。

## 3. 命名

- 类、接口、对象、Composable：`PascalCase`；函数、属性：`camelCase`；常量：`UPPER_SNAKE_CASE`。
- Composable 函数用名词或动宾短语，不加 `View`、`Composable` 后缀。
- 日志 tag 用区域名（如 `MusicService`、`LyricUtils`），与现有保持一致。
- 资源名用 `lower_snake_case`，按区域加前缀（`player_`、`artist_`、`settings_`）。

## 4. Compose

- 状态上提：无状态 Composable 只接收参数与回调；`ViewModel` 持有状态，UI 用 `collectAsStateWithLifecycle()`。
- `Modifier` 作为第一个可选参数，默认 `Modifier`。
- 不在组合阶段做副作用；副作用用 `LaunchedEffect` 或 `DisposableEffect`，key 写全。
- Lazy 列表必须给稳定的 `key`；列表项 Composable 保持无状态。
- 热路径上的数据类标 `@Immutable` 或 `@Stable`；不要把可变集合传给子组件。
- 玻璃与着色器组件各自绑定 backdrop 采样源，不采样自己；播放器展开时停止底层页面绘制。
- 新增 UI 先复用 `ui/component` 里已有的组件。

## 5. 协程与线程

- 结构化并发：`viewModelScope`、`rememberCoroutineScope`；禁止 `GlobalScope`；主线程禁止 `runBlocking`。
- 显式选择 dispatcher：IO 用于磁盘与网络，Default 用于 CPU，Main 用于 UI。
- 取消要能传播；不要吞掉 `CancellationException`。

## 6. 状态所有权

- 同一份状态只有一个写入点。例如歌词行位移只能由弹簧轨道写，sheet 展开进度只能由动画 owner 写，其它路径只读。
- 需要跨层能力时加窄门面，不把实现对象改成 `public`。

## 7. 播放路径

- 起播、切歌、seek、进度回调这条路径上禁止网络与磁盘 IO，只读内存缓存；请求放后台队列。
- 播放相关的新调用点必须能被失败吞掉：`runCatching` 加一行日志，不允许把 App 打崩。

## 8. 错误处理

- 边界处用类型化错误（sealed class 或 `Result`），不靠异常字符串。
- `runCatching` 只用在边界，并且必须记录一行日志；不要用它包住大段逻辑。
- UI 层对非关键失败要降级，不要崩溃。

## 9. 日志

- 统一用 Timber：`Timber.tag("Area").d(...)`。
- 高频 trace 用常量开关包住，默认零输出。
- 诊断日志限流。
- 不记录 token、cookie、账号 ID、完整请求头。真机日志转发前先脱敏。

## 10. 文案与资源

- 用户可见文案放 `values/strings.xml`（英文默认）和 `values-zh/strings.xml`（中文），不在代码里硬编码。
- 图标按钮要有 `contentDescription`。
- 不新增 Apple 资产（SF Pro、SF Symbols、CoreGlyphs）。

## 11. 依赖与许可证

- 项目许可证 AGPL-3.0-only。新增依赖的许可证必须与 AGPL-3.0 兼容（AGPL、GPL、LGPL、Apache、MIT、BSD、CC0），并更新 `THIRD_PARTY_NOTICES`。
- 引入新 Gradle 依赖前先在任务里说明理由，由负责人确认。
- 例外（2026-12-05，用户明确要求并授权）：Apple Music 的网页登录与 amp-api 读取集中在
  `app/src/main/java/com/ljyh/mei/source/apple/web/`，由代理实现。
  该目录之外，本条第 2 句照旧。
- `lyrics/` 是上游 vendored 代码：不改 `lyrics/src`；确需改动时记到 `lyrics/UPSTREAM.md`。

## 12. 测试

- 纯 JVM 逻辑放 `app/src/test`；需要 Android 环境才用 Robolectric。
- 测行为不测形状：不写断言源码文本的测试。
- 测试要确定性：不依赖网络、时钟、随机数，需要时注入。

## 13. 性能

- 液态玻璃、HDR、动态背景默认关闭或可降级；着色器编译放后台并预热。
- 绘制循环里不分配对象；逐帧逻辑用 `drawWithCache` 或 `graphicsLayer` 避免重组风暴。
- 不在主线程做解析、排序、IO。

## 14. Git 与协作

- 一个提交只做一件事；信息用 `type(scope): 说明`（feat、fix、refactor、test、chore、docs）。
- 不提交构建产物、APK、截图、`.secrets/`、`agent-notes/`。
- 多人协作时每个任务在自己的 worktree 和分支上改，写入范围互不重叠。代理可以在本地跑 Gradle 验证，但**不执行 `git push`**；由负责人合并、跑 CI、出包。
- 改动只碰任务范围内的文件；不顺手格式化、重排 import、改命名。

## 15. 完成定义

- CI 绿（`scripts/ci.sh build`）。
- 没有遗留调试代码和临时探针。
- 行为变化时同步更新相关文档。
- 失败如实报告：哪一步没做到、哪次 run、哪一行。
