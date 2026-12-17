# 播放故障定位与修复（2026-12-09）

真机日志：`log-2026-12-09.txt`（9235 行）+ `cadence.log`（73510 行）。现象：① 某张 OST 专辑的曲目完全无法播放；
②《Love Timer》放到一半跳到下一首，切回去也放不了，重启后在**同一位置**继续跳。

## 1. 日志里看到的事实

### 1.1 中途跳歌（track `1755095421`，22:38–22:41）

```
22:38:09  streaming 1755095421 asked for hires+atmos, serving lossless:16:44100
          （这首歌没有 Atmos、没有 HiRes，按上限降到 16/44.1 lossless）
22:38:16  deck=0 mime=audio/alac sampleRate=44100            # 开始播
22:38:51  W stream read failed position=3738595             # Stream read timed out after 20s
22:38:59  重开同位置，read 用了 7908ms
22:40:57  stream close reads=2018 position=23786172
          E ERROR_CODE_DECODING_FAILED  ld:ALAC decode failed (code=-3, inBytes=16388, outCap=32768)
22:40:57  W Decoder rejected lossless:16:44100 → asking for high
22:40:57  streaming 1755095421 asked for high, serving high:256（master 确实有 AAC 256）
22:40:57  W Playback resolution failed quality=high code=UNAVAILABLE
          E causes=h2e:No playable source is available -> e1b:UNAVAILABLE -> gyd:No playable full source is available
22:41:28  同一轮再失败一次 → 自动跳下一首
```

- `20s` 是 `AppleStreamDataSource.READ_TIMEOUT_SECONDS`：读某个分片要等 cadence 原生层下载+解密，超时即抛给播放器。
- 多个不同的歌都卡在 ≈3.7 MB（第 2–3 个分片交界），说明不是随机的网络抖动。
- 解码失败发生在 ≈117 s，与“放到一半”一致；失败后降到 AAC，`prepare` 成功但 **resolve 抛 UNAVAILABLE**，整首作废。
- `gyd` = `SourceException`（日志里 15:18 的 `lyrics unavailable … (gyd)` 可对照）。

### 1.2 重启后同一位置复现

分片是**解密后按文件落盘**的（`StreamCache`：每首歌一个目录、每分片一个文件），只有 layout key 变化或缓存超预算才删；
**解码失败不会让它们失效**。长度正确、内容坏掉的分片一直留着，加上播放进度也落盘，重启后从同一点恢复、立刻再炸。

### 1.3 另一类故障：卡住而不是解码失败

`1462133705`(13:23)、`1597253486`(13:28)：连续 `stream read failed`（3.79 MB / 5.82 MB / 7.78 MB / 11.9 MB / 13.9 MB），
随后 `Playback stalled: position=29840 buffered=29840`，30 s 无进展 → `StuckPlayerException` → `ERROR_CODE_TIMEOUT` → 刷新。

## 2. 本次改动

| 改动 | 位置 | 为什么 |
| --- | --- | --- |
| 解密分片落盘/命中前校验盒头 | `cadence/.../stream/ClearStream.kt` | FairPlay 解密失败时长度不变，只有盒头能识别；`isCached` 也要求文件开头是 `styp/sidx/moof/mdat/prft/emsg`，于是**已存在的坏分片会被当成未缓存重取**，坏数据不再进缓存 |
| 解码被拒后丢弃该曲流缓存 | `StreamCache.discard()` + `PlaybackCacheCapability` + `MusicService.scheduleSourceRecovery(discardCached = true)` | 失败后必须重取字节，否则重启后同一采样点继续失败 |
| 读超时先在数据源内重读一次 | `AppleStreaming.readWithRetry()` | 20 s 超时多半是分片仍在下载/解密，直接抛给播放器就变成「卡住 → 跳过」；日志同时带上分片序号 |
| resolve 失败日志带异常消息 | `PlaybackResolver.logResolutionFailure()` | 之前只打异常类名，`high` 那一步到底死在哪句 UNAVAILABLE 无法判断 |

## 3. 仍未定的一点

`high`（AAC 256）那一步为什么 `resolve` 会抛 `UNAVAILABLE`：master 里确实有 AAC 256，`streaming.prepare` 也返回了
`serving high:256`，但 80 ms 后解析失败，而日志只记了类名。为此加了 `reason=` 字段，下一次复现就能直接看到是哪一句 throw。

在此之前不改 `playbackQualityFallbacks()`（目前只返回一档）：现有单元测试仍按旧的“多档阶梯 + 旧档位名”断言，
直接改会让测试与实现同时处于半改状态；等 `reason=` 定位到根因后再一起处理。

## 4. 第二轮：日志 2（2026-12-10 07:57–08:05）暴露的真因

第一版改动确实生效了（日志里能看到 `reason=`、`discard 1755095421@hires_atmos`、`forget … (discarded)`），
但两个现象都没好，第二轮日志给出两条新事实：

### 4.1 「无法播放 / 切不回去」的真因：拒绝按**曲目**而不是按**字节**

```
07:59:53.075 E 解码失败（ALAC code=-3）
07:59:53.079 W Decoder rejected lossless:16:44100 → asking for high
07:59:53.126 D forget 1755095421 (discarded) / discard 1755095421@hires_atmos   # 新逻辑生效
07:59:54.040 GET /songs/1755095421?extend=extendedAssetUrls -> 200
07:59:54.122 W Playback resolution failed quality=high code=UNAVAILABLE reason=No playable full source is available
07:59:54.122 D streaming 1755095421 asked for high, serving high:256（AAC 明明可用）
```

`rejectCurrentSource()` 除了记字节身份，还把 `resource.contentId` 加进拒绝集；而流式资源的 `contentId` 就是**曲目 id**
（`DecryptingAppleMusicBackend.prepare` 里 `contentId = ref.trackId`）。同时 `toCachedUrl()` 又把 `contentId` 当成了
`sourceIdentity`——于是：**拒绝 lossless 之后，同一首歌的 AAC 也带着同一个 contentId 被判为「已拒绝」**，
`resolveOriginResource` 里两个静默 `continue` 直接把它丢掉 → 报「没有可播放的完整源」。拒绝集只在显式换音质时清空，
所以切回去、重启都还是放不了。

修复：

- `toCachedUrl()`：content id 等于曲目 id 时不当作字节身份，改用 `audioResourceIdentity()`（含 rendition 与 uri，逐档不同）；
- `rejectCurrentSource()`：同样不再把「等于曲目 id 的 contentId」写进拒绝集；
- 两个静默 `continue`（拿不到 CachedUrl、被判为已拒绝）与每个 attempt 的异常都补了日志，不再出现「只看到最终一句」。

### 4.2 ALAC 解码失败：重下之后仍在同一采样点

07:59:53 丢弃缓存、08:04:47 又出现同样的 `ALAC decode failed (code=-3, inBytes=16388, outCap=32768)`，
说明不是残留坏数据，而是**每次重取都在同一个位置解不出来**。现在解码器遇到坏采样时**最多连续丢 8 个**（几毫秒静音），
超过才当作流损坏报错——单点坏采样不该让整首被跳过。

## 5. 第三轮：日志 4 —— 这几首在当前商店没有可播资源

```
10:14:40  D/AppleMusicEngine: prefetch 1305659454 failed: Track 1305659454 has no encrypted master
10:14:40  D/AppleMusicEngine: prefetch 1305659455 failed: Track 1305659455 has no encrypted master
10:15:09  D/AppleMusicEngine: prefetch 1305659453 failed: Track 1305659453 has no encrypted master
10:15:26  D/AppleMusicEngine: prefetch 1554380261 failed: Track 1554380261 has no encrypted master
```

`AppleCatalog.enhancedHls()` 读的是 `attributes.extendedAssetUrls.enhancedHls`。这些曲目在 `tr` 商店里
**没有 FairPlay 流**（元数据有、资产没有）；`lossyUrl()` 的 `plus/lightweightPlus/lightweight` 也没有时，
这两条路（流式解密 / 免 DRM 的 lossy AAC）都走不通，等于**这个商店不可播**。官方客户端在同样的账号区
大概率也是灰的。

连带现象：每次失败都会 `media item X (reason=1)` → `media item null (reason=3)` → `media item 1305659453 (reason=3)`
→ 重建队列 → 下一首，200 ms 一轮，用户看到的就是「点一下立刻跳到下一首」。

修复：

- `prepareFullTrack()` 完成后那次 `refreshPlaybackSource` **每个曲目只做一次**（`preparedRefreshMediaId`），
  否则一个永远准备不好的 item 会把整张专辑刷成跳歌循环；
- `AppleStreaming.prepare()` 区分「只有 lossy」（仍走 landed-file 路径，返回 UNAVAILABLE）与「两者都没有」
  （返回 UNSUPPORTED + 每个曲目只记一条日志），让播放器停在「当前歌曲暂无可用音源」而不是连环跳。

## 6. 更正：这几首**是可播的**，API 给的是 AAC-only

用 web 端的 developer token 直接查 `tr` 商店：

```
GET /v1/catalog/tr/songs/1305659453?extend=extendedAssetUrls
  audioTraits: ["lossy-stereo"]                 # 确实没有无损
  extendedAssetUrls: { lightweight, lightweightPlus, plus, … }   # 有 AAC 资产
  extendedAssetUrls.enhancedHls: 缺失           # 没有 FairPlay 流 → 我们的流式路径报 "no encrypted master"
```

也就是说：Apple 对这类「只有 AAC」的曲目**不提供 enhancedHls**，但提供 `extendedAssetUrls` 里的 AAC。
官方客户端播的就是那份 AAC（免 DRM）。我们代码里的 `CadencePlayback.prepare()` 本来就有这条路
（`enhancedHls == null` → `prepareLossy()`，日志 `resolved %s -> lossy AAC`）。

日志 4 里之所以没走到它：

- `resolve start: …MTMwNTY1OTQ1Mw` 出现 **11 次**，但既没有成功日志也没有失败日志 —— 每次解析都因为队列被重建、
  item 被换掉而**取消**了；
- 重建来自 `prepareFullTrack()` 完成后的 `refreshPlaybackSource()`：`player.playerError` 是上一首留下的旧错误，
  于是每个 item 一准备好就重建队列，200 ms 一轮，永远轮不到解析完成。

所以 §5 的结论要修正：不是「商店不可播」，而是**我们自己的队列重建循环把可播的 AAC 路径冲掉了**。
`3c6f03f` 已把那次 refresh 限制成「每个 item 一次」。

## 7. 真因（已证）：AAC-only 曲目的资产是 iTunes-DRM 的 m4p，本引擎解不了

```
# 1) 目录：只有 lossy-stereo，且没有 enhancedHls（tr/jp/us 三个商店都一样）
audioTraits: ["lossy-stereo"]
extendedAssetUrls: { plus, lightweightPlus, lightweight, superLightweight }   # 无 enhancedHls

# 2) 把 plus 下回来（7,550,144 B），箱子里是 iTunes DRM：
ftypM4A | sinf { frma=mp4a, schm=itun }        # 无 enca/senc/pssh，只有 itun 方案

# 3) ffprobe 的直接结论：
Stream #0:0: Audio: aac (LC) (drms / 0x736D7264), 44100 Hz, stereo
```

所以：

- cadence 引擎解的是 **FairPlay Streaming**（`skd://` + CKC），这些资产走的是**老的 iTunes DRM（itun）**，
  引擎里没有对应路径；
- 把 DRM 文件原样交给 ExoPlayer：容器能解，采样解不出来 → 该 item 立刻「播完」
  （日志 `state=2 BUFFERING, duration=0, position=0` + `reason=1 AUTO`）→ 宿主按跳歌处理 → 整张专辑空转。
  这就是「播不了任何非无损歌曲」的机制：所有 `lossy-stereo` 曲目都是这种情况。

`34b1175` 的处理：下载前用一次 64 KiB range 请求探测 `sinf`/`itun`，命中就丢缓存、
抛 `UNSUPPORTED`（每个曲目只记一条 `track … is iTunes-DRM protected AAC`），让播放器停在
「当前歌曲暂无可用音源」，不再空转跳歌。

**要真正播这些歌**，需要给引擎补 **legacy iTunes DRM 解密**（`sinf`/`itun` 方案的 key 交换）；
现有 vendored API 只暴露 FPS（`NativeWrapper.kd(adamId, keyUri)`，需要 `skd://` URI，而这些资产没有）。


## 8. 更正并修复：引擎本来就有 iTunes-DRM 解密路径

§7 里"引擎没有 legacy 路径"这句是错的。vendored 的 cadence 引擎暴露了完整的 m4p 通道：

```kotlin
// app/cadence/backend/engine/media/NativeWrapper.kt
data class M4pAsset(val url: String, val decryptorCtx: Long)
fun m4pAsset(adamId: String): M4pAsset?          // StoreServices 给出资产 URL + SVSampleDecryptor 上下文
external fun releaseM4pContext(ctx: Long)

// app/cadence/backend/engine/media/NativeDrm.kt
external fun decryptM4pWithMeta(ctx, inPath, outPath, metaJson, cover, coverMime): Int
```

`WebPlayback.fetchClearM4a()` / `EngineDownloader` 早就在用这条路径（AAC-only 曲目的整首播放）——
所以"接 cadence 之前所有有损都能播"是对的：那时走的就是它。上一版把无 `enhancedHls` 的曲目直接判死，
是**我们没接这条路**，不是引擎不支持。

`c6ab56b` 的修复（`CadencePlayback.prepareM4p`）：

1. `NativeWrapper.m4pAsset(trackId)` 取资产 URL + 解密上下文；
2. 下载 `.m4p` 到临时文件；
3. `NativeDrm.decryptM4pWithMeta(ctx, tmp, landed, "{}")` 解出干净 `.m4a`；
4. `releaseM4pContext` 释放上下文，`markComplete` 标记完成，返回 `high:256` 的落地文件。

只有引擎给不出资产（`m4pAsset` 返回 null）时才报 `UNSUPPORTED`。

