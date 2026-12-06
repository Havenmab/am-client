# 整首播放接入方案（宿主侧接缝）

日期：2026-12-06。状态：等 `prepare` 的整首实现；宿主侧接线可以先做。

本文只定义接缝和宿主侧。音频资产的获取、换密钥、解密由项目负责人实现，本文不涉及，也不给方案。

## 1. 现状

- 播放只到预览：`AppleMusicLibraryApi.prepare` 取 `attributes.previews[0].url`（未加密 30 秒 m4a），
  返回 `quality = standard`、`CachePolicy.ALLOW`。
- `AppleMusicProvider.resolve` 在就绪表为空时会内联取一次预览，仍受 `PlaybackResolver` 的 12 秒超时约束。
- `availableQualities` 只报 `standard`。
- 整首播放的宿主侧接缝已经就位：`PreparedPlaybackCapability`（`preparePlayback` 单飞、可取消、带进度；
  `discardPrepared`）和 `AppleMusicProvider` 的内存就绪表。

## 2. 分工

| 归属 | 内容 |
|---|---|
| 项目负责人 | `AppleMusicBackend.prepare` / `availableQualities` / `accepts` 的整首实现：产出沙箱内可播的落地文件 |
| 宿主侧（代理） | 预取任务、就绪表读取、数据源、文件缓存（配额 / LRU / 登出清理）、音质回退链、降级、测试 |

代理不写也不调试换密钥与解密相关代码（`docs/apple-music-integration.md` §2）。本文不涉及这部分。

## 3. 项目负责人的模块要满足的契约

### 3.1 落点

只改一处：`di/SourceModule.kt` 的 `provideAppleMusicBackend`（现在绑定 `WebAppleMusicBackend`）。
要实现或替换的是 `source/apple/AppleMusicBackend.kt` 的三个成员：

```kotlin
suspend fun availableQualities(ref: TrackRef): List<String>
suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource
fun accepts(resource: AudioResource): Boolean
```

### 3.2 AudioResource

| 字段 | 值 | 说明 |
|---|---|---|
| `uri` | `file://` URI | 沙箱内已经可播的落地文件 |
| `quality` | `standard` / `exhigh` / `lossless` / `hires` / `dolby` | 宿主档位名，Apple 的档位在实现内映射 |
| `contentId` | `ref.trackId` | |
| `mimeType` | 实际类型 | |
| `cachePolicy` | `NO_STORE` | 落地文件不再进 SimpleCache（`apple-music-integration.md` §7.2） |
| `headers` / `expiresAtMs` / `contentLength` | 不设 | |

### 3.3 行为

- `onProgress(0f..1f)`，处理完成时调 `1f`。
- 失败抛 `SourceException(code)`：`AUTH_REQUIRED` / `AUTH_EXPIRED`（凭据失效，宿主提示重新登录）、
  `NOT_FOUND`、`UNAVAILABLE`、`NETWORK`、`TIMEOUT`。
- 协程取消要能传播，不要吞 `CancellationException`。
- 凭据不落日志、不进崩溃上报（`docs/CODE_STYLE.md` §9）。

### 3.4 硬约束

- 长耗时只在 `preparePlayback` 里跑，不进 `resolve` 路径（`PlaybackResolver` 的 12 秒超时）。
- 不压到 `MusicService.createDataSourceFactory()` 的 `runBlocking` 上。
- `accepts` 只认自己产出的 URI，不放行任意 `file://`。

## 4. 宿主侧任务（代理）

| # | 任务 | 位置 |
|---|---|---|
| 1 | 预取任务：选曲时启动 `preparePlayback`，单飞、可取消、带进度；当前曲就绪后预取下一首；队列放弃时 `discardPrepared` | 播放挂钩 |
| 2 | `resolve` 只读就绪表，没有就抛 `UNAVAILABLE`，不再内联取预览 | `source/apple/AppleMusicProvider.kt` |
| 3 | 数据源只读就绪表 | `playback/MusicService.kt` 的 `createDataSourceFactory()` |
| 4 | 沙箱文件缓存：配额、LRU、登出清理 | 新文件 |
| 5 | 音质回退链按 provider 可配 | `apple-music-integration.md` §7.4 |
| 6 | 降级：整首失败时的 UI 提示；是否回退预览由负责人定 | `apple-music-integration.md` §7.6 |
| 7 | 单测：预取、取消、就绪表、资源校验 | `app/src/test` |

## 5. 联调顺序

1. 负责人先给一个能编过的 `prepare`（先返回预览也行）。
2. 宿主侧接上任务 1–3，真机点播整首。
3. 再做任务 4–7。

## 6. 待负责人确认

1. **落地文件目录**：是否由宿主侧先提供缓存目录接口（分配文件、配额、LRU、登出清理），负责人的模块往里写。
2. **失败回退**：整首失败时是否回退到预览。
3. **音质档位**：`availableQualities` 报哪些档位。

## 7. 验收

- 真机点播整首、后台播放、杀进程后续播（`apple-music-integration.md` M4 的验收口径）。
- 整首失败时 UI 提示，App 不崩溃；`AUTH_EXPIRED` 提示重新登录。
- CI 绿。
