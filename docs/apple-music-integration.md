# Apple Music 接入方案

状态：M0 铺路、M1 接缝骨架、以及**真实接入**（网页登录 + amp-api 读取）已落地（2026-12-05，
分支 `feat/apple-m0-m1`）。真实播放（整首）仍等 CDM 解密路径；当前只能播 30 秒未加密预览。
CI：run `47495678353` 绿（顶栏、资料库根页面、新发现瓷砖、主页卡片）；上一轮 `47493986943` 是封面修复。

### 页面布局（2026-12-05 落地，对齐原版 Apple Music）

| 页面 | 现状 | 数据与未验证项 |
|---|---|---|
| 顶栏 | 竖屏一行：标签胶囊（主页 / 新发现 / 广播 / 资料库 + 搜索）+ 账户图标贴右上角；标题行在其下 | — |
| 主页 | 首个封面货架作为首屏大卡（卡内标题 + 卡片下方标题/艺人）；分节标题带箭头；货架为方形封面 + 标题 + 副标题；不再有问候语 | `/v1/me/recommendations` 的第一个 ALBUMS/PLAYLISTS 分节改 HERO，取前 10 条 |
| 新发现 | 顶部曲风瓷砖网格（手机 2 列、平板最多 6 列，渐变底色按曲风 id 固定），第一块"全部"；点曲风后榜单带 `genre` 参数 | `/v1/catalog/{sf}/genres` 的返回形状、`charts` 的 `genre` 参数都未实测：读不到就不显示瓷砖，参数被拒退回不过滤的榜单 |
| 资料库 | 根页面 = 分类行（播放列表 / 艺人 / 专辑 / 歌曲 / 已下载 / 最近播放）+ "最近添加"网格 | "最近添加"用 `/v1/me/library/albums` 第一页，是否按添加时间排序未验证；`/v1/me/library/recently-added` 仍未接 |
| 广播 | 空页 | 没有"列出所有电台"的端点；拼装需要 `/v1/me/recommendations` 里电台/节目资源的真实 `type` 与字段名 |
| 封面 | `artworkUrl()` 之前多读了一层 `attributes`，所有图片为空；已修并加回归测试 `AppleMusicMapperTest` | 库歌单仍无 `attributes.artwork`，显示占位图 |

设置变化：原"资料库样式""资料库默认页面"两个设置在根页面改版后失效，已从外观设置里删除。
### 官方 App 那几个页面能不能用 amp-api 取到（2026-12-05 实测）

| 页面 | 结论 | 证据 |
|---|---|---|
| 资料库：播放列表 / 艺人 / 专辑 / 歌曲 | ✅ 已实现 | `/v1/me/library/{playlists,artists,albums,songs}`，需 media-user-token |
| 资料库：「最近添加」 | ✅ 存在，未接 | `/v1/me/library/recently-added`（无 user token 时 403，说明端点存在）|
| 资料库：已下载 / 电视和影片 | ❌ | 前者是本地的，后者属 music-videos，未接 |
| 广播（Apple Music Radio / Radio Episodes / Takeover） | ❌ 无法列表 | `/v1/catalog/{sf}/stations?ids=` 只能按 id 查（200 但空）；`stations`/`radio`/`rooms`/`browse` 全 400，没有「列出所有电台」的目录端点 |
| 新发现（Replay / Hits / Concerts / Spatial / DJ Mixes / 曲风网格） | ⚠️ 拼装（已落地：曲风网格 + charts） | 那页是编辑运营的导航网格，各 tile 对应网页路由；API 只给 `/v1/catalog/{sf}/genres`（200，33 个曲风，无封面）与 charts。要还原只能「自建入口 + 曲风网格 + charts」 |
| 首页推荐 / 为你打造 | ✅ 已实现 | `/v1/me/recommendations`；失败降级到公开 charts |

性能（2026-12-05 用户反馈「慢」）：首页原本按 `next` 连续拉最多 10 页才渲染（ViewModel 的 HOME 循环），
现在推荐页只出一页、不宣告 cursor；封面从 600px 降到 300px（卡片实际只有 140–160dp，600px 是 4 倍流量）。
库歌单（如 Favourite Songs）Apple 不给 `attributes.artwork`，宿主就会显示占位图，这不是加载失败。
developer token（2026-12-05 实测，改名前会全线失败）：
页面里只引用一个 entry bundle，Apple 已把它从 `/assets/index-legacy~HASH.js` 改成 `/assets/index~HASH.js`。
正则必须按 index 家族匹配（`/assets/index[^/"]*\.js`），token 直接按 JWT 形状
（`eyJ…\.…\.…`）在那份 3.3MB 的 JS 里找；匹配不到时抛 `UNAVAILABLE` 而不是 `INVALID_RESPONSE`。
用抓到的 token 实测：`/v1/catalog/cn/{search,songs,albums,albums/{id}/tracks,artists/{id}/songs,artists/{id}/albums,playlists,playlists/{id}/tracks,charts}` 全部 200，`attributes.previews[0].url` 指向 audio-ssl.itunes.apple.com（未加密）。

登录路由（实测 2026-12-05，务必照抄）：
`https://music.apple.com/login` → **302 → /{storefront} → /{storefront}/new**，落在门店首页、
没有登录表单；正确入口是 **`/{storefront}/login`**（`/cn/login` 返回 200，且内容与 `/cn/new` 不同）。
另外 Apple 按**出口 IP** 改门店：从中国大陆访问 `/us/login`、`/gb/login` 都会 302 到 `/cn`，
所以 storefront 取设备地区；若仍被重定向回首页，靠「页头登录按钮 + 弹窗回放到可见 WebView」兜住；
再不行就用登录页里的「手动粘贴 Cookie」（原始 token 或整条 Cookie 都接受）。

范围：阶段 3，为 am-client 接入 Apple Music 在线音源。本地音乐、播放器、歌词视图和 UI 沿用现有实现。

## 1. 目标

- 在线内容来自 Apple Music：目录搜索、专辑、艺人、歌单、资料库、首页与发现推荐。
- 播放使用本机落地的音频文件，由现有 Media3 播放器播放。
- 本地音乐继续可用。
- 不引入第三方音乐服务的私有 SDK。

## 2. 分工边界

| 归属 | 内容 |
|---|---|
| 项目负责人 | 网页登录与凭据获取；目录、资料库的实际请求与私有接口 JSON 解析；播放解析（获取音频资产、换密钥、解密并落地为沙箱文件）；Apple Music 官方歌词源 |
| 宿主侧（代理） | provider 骨架与注册、路由、分页、错误码映射、资源校验、缓存策略、资料库镜像与同步、播放挂钩、队列与进度持久化、UI 解耦、测试 |

约束：

- **2026-12-05 变更**：用户要求把「网页登录与凭据获取」「目录、资料库的实际请求与私有接口 JSON 解析」也交给宿主侧实现，
  因为假后端只是脚手架、不能算接入。据此 `source/apple/web/` 里的登录页、token 获取与 amp-api 读取由代理编写，
  播放解析（音频资产、换密钥、CENC 解密）仍留在项目负责人一侧。除此之外本节其余约束不变。
- 代理不写也不调试 DRM 规避与解密相关代码（见 `agent-notes/HANDOFF.md` §4）。
  2026-12-06 变更：整首播放改用第三方引擎 `dstdoll/cadence`（MIT，vendored 进 `:app`），
  代理只做落位与宿主侧接线，FairPlay 密码学本身仍来自 Apple 的二进制；见
  `docs/cadence-engine-integration.md`。
- 代理写的代码不含私有接口形状，不引入第三方音乐服务的私有 SDK（见 `docs/CODE_STYLE.md` §11）。
- 不走官方 SDK。Apple Music API 要求 Apple Developer Program 会员，每个请求带签名的 developer token；Android 上 Music User Token 没有自动管理；MusicKit for Android 以专有 `.aar` 形式分发，需要 Apple 开发者账号下载，与"不引入私有 SDK"冲突。

## 3. 现状

### 3.1 已就位

- 身份与默认值：`ProviderIds.APPLE_MUSIC = "applemusic"`（`source/api/SourceIdentity.kt`）；`SourcePreferences` 的默认浏览、搜索音源已指向它。
- 音源中立的能力接口（`source/api/`）：`MusicProvider` 加 `CatalogCapability`、`TypedSearchCapability`、`AlbumCapability`、`ArtistCapability`、`PlaylistCapability`、`FeedCapability`、`LibraryCapability`、`AccountCapability`、`LikeCapability`、`CollectionCapability`、`QualityCapability`、`PlaybackCapability`、`ResourceValidationCapability`、`AccountRevisionCapability` 等。
- 路由与解析：`SourceRouter`、`PlaybackResolver`、`MediaUriProvider` 都按 `providerId` 路由。
- 页面：首页与发现已走 `SourceFeedScreen(FeedKind.HOME / DISCOVER)`；搜索、目录、详情页面（`ui/screen/source/`、`ui/screen/search/`）消费 `SourceItem` 与 `SourceFeedPage`。
- 艺人头像：`AppleArtistArtworkClient`（iTunes Search API 与艺人页）、`AppleArtistMatcher`、`AppleArtistLogoResolver`。
- 歌词：`LyricSource` 按 `priority` 选取；`AmllTtmlDbSource` 已实现，官方源由项目负责人以 priority 0 注册。
- 播放：Media3 `MediaLibraryService`（`MusicService`）、队列（`PlaybackQueueManager`）、持久化（`PlaybackPersistence`）、缓存（`CacheManager`）。
- 接缝与骨架（M1，2026-12-05）：`source/apple/AppleMusicSession.kt`、`AppleMusicSessionState.kt`、
  `AppleMusicBackend.kt`、`AppleMusicProvider.kt`、`FakeAppleMusicSession.kt`、`FakeAppleMusicBackend.kt`；
  宿主侧窄能力 `source/api/SourcePlaybackPreparation.kt`（`PreparedPlaybackCapability`）。
- 装配：`di/SourceModule.kt` 用 `@IntoSet` 把 `LocalProvider`/`AppleMusicProvider` 交给 `ProviderRegistry`，
  并绑定 `AppleMusicBackend`/`AppleMusicSession`；M1 阶段 `AppleMusicBackend` 指向 `FakeAppleMusicBackend`。
- 登录入口：设置 →「Apple Music」（`Screen.AppleMusicAccount`，`AppleMusicAccountScreen`）。
- 真实接入（2026-12-05 第二波，`source/apple/web/`）：
  - `AppleMusicLoginActivity` + `WebAppleMusicSession`：应用内 WebView 登录 music.apple.com，从 cookie 取
    `media-user-token`；会话只暴露 `SignedIn(revision)`，revision 是 token 的 SHA-256 前 16 个 hex。
  - `AppleMusicDeveloperToken`：抓 music.apple.com 首页引用的 `assets/index-legacy*.js`，从里面正则取 JWT，
    按 JWT 的 `exp` 缓存，401 时刷新重试一次。
  - `AppleMusicCredentials`：DataStore 明文存 token/storefront/昵称（app 私有目录）。
  - `AppleMusicHttp`：amp-api 客户端（OkHttp、publicAddressDns、host 白名单、8MiB 上限、错误码映射）。
  - `AppleMusicCatalogApi` / `AppleMusicLibraryApi` / `AppleMusicMapper` / `AppleMusicJson`
    / `WebAppleMusicBackend`：目录、资料库、首页/发现、账号、预览播放。
  - 换实现/回滚：`di/SourceModule.kt` 里 `provideAppleMusicBackend` 指向 `WebAppleMusicBackend`（假后端仍在，单测用）。

### 3.2 阻塞点

状态（2026-12-05）：1、2、4 已解决；3、7 属 M4；5、6、8 见各自条目。

1. 注册表初始化未完成。`ProviderRegistry` 的生产构造器是 `startupPending = true`，`completeInitialization()` 在主代码里没有调用者；全工程 16 处 `awaitInitialized()` 会一直挂起，在线路径全部受影响。
   → 已解决：生产路径改为注入 `Set<MusicProvider>`（Hilt `@IntoSet`），构造时注册完全部 provider 后完成
   初始化；`startupPending` 只留给宿主 UI 单测（`HomeRepositoryTest` 用它验证「注册完成前保持 loading」）。
2. 没有 applemusic provider。`ProviderRegistry` 只注入 `LocalProvider`，UI 要 `applemusic` 时得到 `MISSING_PROVIDER`。
   → 已解决：`AppleMusicProvider` 经 `di/SourceModule.kt` 注册，`status` 由 session 推导
   （已登录 `READY`，未登录 `NEEDS_CONFIGURATION`，由 `requireProvider` 映射成 `AUTH_REQUIRED`）。
3. 播放解析有 12 秒超时。`PlaybackResolver` 把整次解析包在 `withTimeout(attemptTimeoutMs)` 里，默认 12 秒。
   → 未改，按 §7.1 分段：`preparePlayback`（`PreparedPlaybackCapability`）在超时之外跑，`resolve` 只读
   就绪表。选曲时启动、进度、取消、预取是 M4 的接线活。
4. 本地文件要过资源校验。非内置 provider 默认只放行 `https`，需实现 `ResourceValidationCapability` 才能返回 `file://` 等其他 scheme。
   → 已解决：`AppleMusicProvider.acceptsResource` 只放行就绪表里存在、且 `backend.accepts(resource)` 认可的 URI。
5. 网易硬编码。`NavigationBuilder` 13 处，以及 `PlaybackPersistence`、`DownloadWorker`、`MediaMetadata` 等仍写死 `ProviderIds.NETEASE`；`MediaMetadata` 以 `Long id` 为身份，Apple 曲目会是 `0L`。
   → 已清理：`NavigationBuilder`（providerId 从路由读，缺省唯一在线音源）、`SongInfoSheet` 的「播放失败」
   误报、`PlaylistBottomSheet` 的兜底 ref、`SourceBrowseScreen`/`SourceContentScreen` 的定位门控、
   `SourceTrackLocateButton` 的取曲门控、`ArtistInfoScreen` 默认值、`Download`/`DownloadWorker` 的溯源兜底。
   刻意保留：`TrackRefCodec` 与 `PlaybackPersistence` 对旧快照裸数字键的兼容解码（删了历史队列解不出来）。
   仍残留：`MediaMetadata.supportsNeteaseSongActions`（见 §3.2-8）。
6. Adam ID 是纯数字，而 `TrackRefCodec.decode` 把裸数字当网易旧 id。
   → 仍成立：Apple 的 ref 只经 `TrackRefCodec.encode` / `mediaId` / `storageKey` 传播，别处不要用裸 id
   建键（`toSongEntity`、`setCustomCacheKey`）。M1 的 provider 与假后端都遵守。
7. `playbackQualityFallbacks` 的档位链是网易档位。
   → 未改（M4）。宿主档位名沿用 `standard`/`exhigh`/`lossless`/`hires`/`dolby`，Apple 档位在实现内映射。
8. 死代码。`data/model` 根目录 16 个网易 wire 模型中 8 个零引用：`HomePage`、`Recommend`、`UserPlaylist`、`UserAccount`、`AlbumList`、`SimplePlaylist`、`PlaylistTrackOrder`、`SongAudioAvailability`（约 2650 行）。仍在使用的：`PlaylistDetail`、`AlbumDetail`、`SongUrl`、`Tracks`、`AlbumPhoto`。
   → 更正（2026-12-05 实测）：真正零引用的只有 5 个——`HomePage`、`Recommend`、`UserPlaylist`、
   `UserAccount`、`SimplePlaylist`。另外三个不能直接删：`AlbumList`
   （`ui/model/Album.kt` 的 `UserAlbumList.toAlbum/toAlbumEntity` 仍在编译）、`PlaylistTrackOrder`
   （`validatePlaylistTrackOrder` 被 `PlaylistContentTest` 引用）、`SongAudioAvailability`
   （文件里的 `availableMusicQualities` 被 `MediaUriProviderQualityTest` 引用）。
   删这批需要连同引用一起收，建议单独一提。
   → 残留的网易硬编码：`data/model/MediaMetadata.kt` 的 `supportsNeteaseSongActions`（只被
   `DetailTrackRow` 的高亮与 `MoreActionsTest` 使用，定位按钮已改为 provider 中立）。
   改它必须同时改单测，而 CI 只跑 `assembleDebug`、不编译单测，所以留到能跑 `test` 的一提里做。

## 4. 架构

~~~
UI（首页 / 发现 / 搜索 / 资料库 / 播放器，已是音源中立）
        │  SourceRouter / PlaybackResolver / MediaUriProvider（按 providerId 路由）
        ▼
AppleMusicProvider（宿主侧：能力声明、状态、分页、错误映射、校验）
        │  AppleMusicBackend / AppleMusicSession（接缝，项目负责人实现）
        ▼
项目负责人的实现 ──► 沙箱里的音频文件 ──► Media3 当本地文件播
~~~

## 5. 接缝接口

宿主侧定义、项目负责人实现。位置：`app/src/main/java/com/ljyh/mei/source/apple/`（M1 已按此落地，
与原稿的两处差异记在 §5.3）。

### 5.1 AppleMusicBackend

~~~kotlin
interface AppleMusicBackend {
    val session: AppleMusicSession

    // 目录
    suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem>
    suspend fun track(ref: TrackRef): Track?
    suspend fun tracks(refs: List<TrackRef>): List<Track>
    suspend fun album(ref: AlbumRef): SourceAlbumInfo
    suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track>
    suspend fun artist(ref: ArtistRef): SourceArtistInfo
    suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track>
    suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo>
    suspend fun playlist(ref: PlaylistRef): SourcePlaylist
    suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track>
    suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage

    // 资料库与账号
    suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem>
    suspend fun account(): SourceAccount?
    suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean>
    suspend fun setLiked(ref: TrackRef, liked: Boolean)
    suspend fun setSaved(ref: ContentRef, saved: Boolean)

    // 播放
    suspend fun availableQualities(ref: TrackRef): List<String>
    suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource
    fun accepts(resource: AudioResource): Boolean
}
~~~

### 5.2 AppleMusicSession

~~~kotlin
interface AppleMusicSession {
    val state: StateFlow<SessionState>   // SignedOut / SignedIn(revision)
    val current: SessionState           // provider.status 要同步读，不能只给 Flow
    suspend fun signIn(host: ComponentActivity)
    suspend fun signOut()
}
~~~

### 5.3 约定

- 返回宿主的中立模型（`Track`、`SourceAlbumInfo`、`SourcePage<T>` 等），不返回原始 JSON。私有接口的形状只存在于项目负责人的实现里。
- 失败抛 `SourceException(code)`：`AUTH_REQUIRED`、`AUTH_EXPIRED`、`NOT_FOUND`、`UNAVAILABLE`、`NETWORK` 等。宿主据此显示文案并提示重新登录。
- `AudioResource.quality` 用宿主档位名（`standard`、`exhigh`、`lossless`、`hires`、`dolby`），Apple 的档位在实现内部映射。
- `prepare` 是长耗时操作（下载并落地整首），不受播放路径的 12 秒超时约束；`resolve` 只在文件就绪后快速返回。
- 凭据不落日志、不进崩溃上报（`docs/CODE_STYLE.md` §9）。
- 宿主另加一条窄能力 `source/api/SourcePlaybackPreparation.kt` 的 `PreparedPlaybackCapability`
  （`preparePlayback(ref, quality, onProgress)` + `discardPrepared(ref)`）。`PlaybackCapability.resolve`
  只读内存就绪表，没有就抛 `UNAVAILABLE`；长耗时落在 `preparePlayback`（单飞、可取消、带进度）。
  这样 §7.1 的 12 秒超时不需要为 Apple 放宽。
- 换实现时只改一处：`di/SourceModule.kt` 里 `provideAppleMusicBackend` 的实现类型
  （M1 是 `FakeAppleMusicBackend`，现在是 `WebAppleMusicBackend`）。接缝以上不动。
- **播放当前只到预览**：`AppleMusicLibraryApi.prepare` 取 `attributes.previews[0].url`（未加密 30 秒 m4a），
  返回 `quality = standard`、`CachePolicy.ALLOW`。整首播放要等 CDM 解密路径（§7.1/§7.2），
  在那之前 `availableQualities` 只报 `standard`。因为预览只是一次 HTTPS 往返，
  `AppleMusicProvider.resolve` 在就绪表为空时会内联取一次（仍受 resolver 的 12 秒超时约束）；
  真正的整首 `prepare` 必须留在 `preparePlayback` 里，不许挪进解析路径。

## 6. 里程碑

| 里程碑 | 宿主侧（代理） | 项目负责人 | 验收 |
|---|---|---|---|
| M0 铺路 | 修 `ProviderRegistry` 初始化；删 8 个死模型；`MediaMetadata` 去掉网易 `Long id`；清掉 `NETEASE` 硬编码 | — | CI 绿，本地播放不受影响 |
| M1 接缝与骨架 | 两个接口、`AppleMusicProvider`、Hilt 注册、设置页登录入口、内存版 `FakeAppleMusicBackend` | — | 假后端下搜索、专辑、艺人、歌单、资料库页面走通 |
| M2 目录 | 搜索与详情透传、小缓存；艺人头像用 backend 给的 `artworkUrl`，`AppleArtistLogoResolver` 兜底 | 目录的 10 个方法 | 真机搜到歌，能打开专辑、艺人、歌单 |
| M3 资料库镜像 | Room v22 新表、同步 Worker、`LibraryCapability` 读镜像、同步状态 UI | `library()` 分页 | 同步后飞行模式能看资料库 |
| M4 播放 | `prepare` 单飞任务（进度、取消、预取下一首）；`PlaybackCapability` 与 `ResourceValidationCapability`；沙箱文件缓存（配额、LRU、登出清理）；队列与进度持久化 | `prepare`、`availableQualities` | 真机点播、后台播放、杀进程后续播 |
| M5 首页与互动 | `FeedCapability` 接 `SourceHomeFeedCache`；喜欢、收藏写穿 | `feed()`、`liked` / `setLiked`、`setSaved` | 首页有内容，喜欢状态与网页一致 |
| M6 收尾 | 下载入口、缓存配额设置、补测试、文档 | — | CI 绿，真机回归 |

- **M0、M1 已完成**；**M2 的宿主侧读取已用真实 amp-api 实现**（搜索/专辑/艺人/歌单/资料库/首页/发现/账号）。
  真实目录验收需要先真机登录：设置 →「Apple Music」→ 登录（应用内 WebView），登录后 provider 从
  `NEEDS_CONFIGURATION` 变 `READY`。播放仍只到 30 秒预览，整首等 M4 + CDM。
- M0、M1 不依赖项目负责人的代码。
- M2 之后每一项的宿主侧都可以先对着假后端做完，与项目负责人的实现并行。
- 每个里程碑在独立 worktree 和分支上进行；代理不 push、不跑 Gradle，由负责人合并并跑 `scripts/ci.sh build`。验收以 CI 绿和真机可观测结果为准。

## 7. 宿主侧硬点

### 7.1 播放解析的 12 秒超时

`PlaybackResolver` 的 `attemptTimeoutMs` 默认 12 秒，整次解析（含 `originalResolver`）都在 `withTimeout` 里。下载并落地整首一定超时。处理方式：

- 播放解析拆成两段。`prepare` 是长耗时任务，放在超时之外，宿主在选曲时启动，带进度、可取消；`resolve` 只在文件就绪后快速返回 `file://`。
- `MusicService.createDataSourceFactory()` 的 `ResolvingDataSource` 里有 `runBlocking`，长耗时不能压在这条路径上。

### 7.2 本地文件要过资源校验

`PlaybackResolver.validateResource` 对非内置 provider 只放行 `https`，除非 provider 实现 `ResourceValidationCapability`。实现时只接受 backend 自己产出的 URI（`backend.accepts(resource)`），不要放行任意 `file://`。

返回 `CachePolicy.NO_STORE` 时，`CacheManager` 的播放 DataSource 走直连、不进 SimpleCache，避免把落地文件再复制一份。

### 7.3 Adam ID 与旧网易解码

`TrackRefCodec.decode` 把裸数字当网易旧 id。Apple 的 ref 必须始终经 `TrackRefCodec.encode` / `mediaId` / `storageKey`，否则会串到网易分支。`MediaMetadata.id` 对 Apple 是 `0L`，凡按 `id` 建键的地方（`toSongEntity`、`setCustomCacheKey`）都要改成按 `trackRef`。

### 7.4 音质档位

`playbackQualityFallbacks` 的档位链是网易的，`isSupportedPlaybackQuality` 只认 `MusicQuality`。宿主侧把回退链改成按 provider 可配置。

### 7.5 注册表初始化

`ProviderRegistry` 改为注入 `Set<MusicProvider>`（Hilt `@IntoSet`），构造时注册完所有 provider 后调用 `completeInitialization()`。不做这一步，任何在线解析都会挂起。

### 7.6 降级

网页版接口或凭据机制变化时，provider 的 `status` 置为 `NEEDS_CONFIGURATION`，错误码用 `AUTH_EXPIRED` / `UNAVAILABLE`，UI 降级提示，不让 App 崩溃。

### 7.7 资料库 id 与目录 id（2026-12-06）

资料库行用自己的 key（`p.…`、`i.…`、`l.…`），目录接口只认 Adam id。拿 library key 去打 `/v1/catalog/{sf}/albums/{id}` 一律 404，页面报「没有可用的音频资源」。处理分两层：

- 映射层（`AppleMusicMapper` 与 `AppleMusicFeedCards` 共用 `appleCatalogId()`）：行里带的目录身份优先，取值顺序是 `relationships.catalog`（`include=catalog` 才有）、`attributes.playParams.catalogId`、`playParams.globalId`、`meta.catalogId` / `meta.catalogIds`；都没有才退回行自己的 key。
- 详情层（`AppleMusicCatalogApi`）：ref 是 library key 时改走 `/v1/me/library/…`。专辑、歌曲、歌单的单行读 `/v1/me/library/{kind}/{id}`；专辑有目录孪生就连信息带曲目一起走目录（两边曲目数一致），没有就走资料库曲目；`include=catalog` 被拒时退回不带 include 的请求。返回的 ref 保持请求的 ref，否则 `SourceRouter` 判 `INVALID_RESPONSE`。

播放走的是目录 id：`AppleMusicBackend.playableRef` 把 library key 的曲目换成它的目录孪生再交给 `prepare`（资料库行没有孪生就原样返回），ready 表仍按宿主请求的 ref 记，所以 `resolve` 不用改。

`GET` 的路径、查询串和状态码会进诊断日志（不含 header 和 body），资料库页还会记一行「N 行里有 M 行带目录 id」。

### 7.8 请求耗时（2026-12-06）

从国内网络实测：`amp-api` 每个请求 TTFB 0.4–0.65 s，封面 CDN（`isN-ssl.mzstatic.com`）的节点里只有少数能在几十毫秒内完成 TLS 握手，其余要 3–8 s 甚至超时，而 TCP 都是瞬间连上，客户端挑不出坏节点。处理方式：

- 诊断日志：每个 GET 记路径、查询串、状态码和耗时；封面请求超过 1 秒记一行 `ImageNet`；`preparePlayback` 完成时记耗时。
- 详情页：专辑、歌单的信息和第一页曲目并发发出，不再串行。
- 资料库页、歌单和专辑详情：首次进入先显示磁盘快照再后台刷新（复用离线恢复的那份快照），下拉刷新和编辑后的重载不显示旧内容。
- 封面：图片客户端用 `PreferredEdgeDns` 按实测握手耗时给 mzstatic 节点排序（好节点在前，坏节点超时后换下一个地址），连接池保留更久。
- **快照读回一直失败（2026-12-07 修）**：`SourceHomeFeedCache` 解码时把封面地址一律按 `file://` 校验，Apple 的 https 封面全被拒，于是首页和资料库每次进入都重新请求。现在 https 封面原样保留，只有 `file://` 才做路径校验。
- **新发现和广播也有快照**：键是 `feed:<kind>:<category>`，分页游标一起存，恢复后还能继续翻页；首页仍是那份不带键的记录（封面查询在读）。当天 6 点后写过的 feed 直接用，不再发请求；更旧的先显示再后台刷新。
- feed 不再因为喜欢/收藏变化而整页重载；快照读写失败会打 `SourceCache` 日志（无记录 / 过期 / 属主不符 / 解码失败 / 超过 8 MiB）。
- 接口客户端打开 `retryOnConnectionFailure`，连接或握手超时会换下一个地址。
- **developer token 不能每次请求都重新抓**（2026-12-07 修）：苹果网页 token 的有效期是两个多月，而 `jwtExpiryMs` 把「超过 30 天」当成不可信退回 30 分钟兜底，小于 1 小时刷新余量，于是 `token()` 每次调用都重新下载 music.apple.com 首页和 bundle（诊断日志里 3 小时 191 次「developer token refreshed」），所有请求都排在它后面。现在按 token 自己的 `exp` 判断（上限放宽到 366 天），兜底有效期 6 小时，并且两次抓取至少间隔 5 分钟。

### 7.9 歌词（2026-12-06 实测）

- 官方歌词是两个资源：`/v1/catalog/{sf}/songs/{id}/syllable-lyrics`（`itunes:timing="Word"`，每个词一个 `span`）和 `/lyrics`（`itunes:timing="Line"`）。两个并发请求，词级优先；没歌词的歌两个都 404（`40403 No related resources`）。
- 歌曲资源自带 `attributes.hasLyrics`，资料库歌曲也有。`Track.hasLyrics` → `MediaMetadata.hasLyrics` → `LyricManager`：切歌时来源判定没歌词，歌词页立刻收起、展开按钮置灰；有歌词或来源不知道时，歌词页先显示加载圈，加载完没有歌词同样收起。
- 账号没登录时官方歌词接口不可用，会落到 amll-ttml-db。

### 7.10 起播预热（2026-12-06）

官方 Android 客户端（7.0.3）的做法：自定义 `PlayerLoadControl`（起播缓冲 5 s、最小/最大 50 s），`shouldContinueLoading` 在缓冲不足 300 s 时继续向后两个 period 预读，`shouldPrepareNextPeriodForCaching` 在当前 period 不再读网络时提前准备下一首；`PlaybackQueueMediaSource.prepareMediaSourceUpstream` 在条目入队时就 prepare 它的媒体源；播放列表数据里带首段用的 prefetch key。

宿主侧对应改动：

- `MAX_PREPARATIONS` 从 1 改成 3。原来的值会让准备下一首取消当前那首，播放器打开当前那首时又取消下一首，两边互相取消，谁也准备不完。
- `AppleStreaming` 自己持有一份 `StreamCache`（`cacheDir/apple-stream`），播放器和窗口预取用同一个变体键；切歌时宿主调 `setWindow(当前, 下一首, 上一首, 音质)`，缓存按「当前首段 → 下一首 30 s → 当前整首 → 上一首 15 s」的顺序在后台取，播放器的 data source 随后复用同一份缓存。
- `prepare` 查过的目录歌曲在 30 秒内复用，流打开时不再重复请求；master 失效时重新查。

### 7.11 节拍与过渡（2026-12-07）

- 苹果的节拍数据：`GET /v1/catalog/{sf}/songs/{id}/audio-analysis`（批量 `/v1/catalog/{sf}/audio-analysis?ids=…`），开发者 token 即可，不需要 media-user-token。返回 `beats.beatsInMilliseconds`、`beats.barsInMilliseconds`、`bpm`（main / beginning / ending）、`key`、`loudness`、`energy`、`danceability`、`acousticness`、`melodicness`、`valence`、`vocalActivity`。资料库 key（`i.…`）没有这个资源，要用目录 id。`AppleMusicAudioAnalysisSource` 按曲目 id 缓存，没分析的也记住。
- 自动过渡的选点换成 MeloX 的做法（`AutoMixTransition.kt`）：过渡时长先按小节数定死（3–32 s），再在出曲、入曲的拍网格上两两配对，按 8 项加权罚分取最小（时序 0.25、边界 0.19、重叠 0.17、轮廓 0.13、安静开头 0.09、乐句 0.08、安静结尾 0.05、变速 0.04）；重叠区间另有 5 项响度/频谱罚分。
- 特征提取顺带算出打分要用的逐帧信号（能量、响度、低/中/高频占比、频谱新颖度），算法和 MeloX 一致。
- Apple Music 的歌有分析数据时直接用它的 BPM、节拍、小节线，不再跑本地模型；窗口信号仍然本地解码计算。
- 窗口信号要解码 PCM：多数设备没有系统 ALAC 解码器（播放用的是 app 自己的 `cadence-alac`），所以无损曲目在分析里也用 `AlacDecoderSession` 逐包解码（magic cookie 取 `MediaFormat` 的 `csd-0`，36 字节的整原子会去掉 4 字节头）。打不开或解不出就当分析失败，走兜底。
- 和 MeloX 的差别：MeloX 分析整首，我们目前只分析出曲结尾和入曲开头各 32 s，所以入曲候选点被限制在窗口内（`latestIncomingStart` 不超过「窗口末尾 − 过渡时长」）。设置里多了「避开安静开头」「分析置信度门槛」「失败行为」。

### 7.12 音质选择与空间音频（2026-12-07）

- 设置里只有三档：高质量（AAC 256 kbps）、无损（ALAC，最高 24 位/48 kHz）、高解析度无损（ALAC，最高 24 位/192 kHz）。杜比全景声不在档位里，是单独的「空间音频」开关；只有带 Atmos 混音的曲目才会请求 Atmos（E-AC-3 JOC），设备不能解 E-AC-3 时请求苹果的 binaural AAC 渲染。
- 档位是上限而不是要求：引擎从 master 里选「不高于所选档位的最高呈现」，没有就向下（高解析度无损 → 无损 → AAC 256 → 128 → HE-AAC 64）。宿主不再自己走阶梯（`playbackQualityFallbacks` 只试一次）。
- 请求名是 `high` / `lossless` / `hires`，空间音频加后缀 `+atmos` / `+spatial`（`AppleCatalog.policy`）；旧的 `musicQuality` 键由 DataStore 迁移映射到「档位 + 空间音频开关」（`PlaybackQualityMigration`）。
- **实际音质**：`AppleStreaming.prepare` 读一次 master，用 `WrapperKeyClient.preview` 选出呈现并把名字写进 `AudioResource.quality`（`hires:24:192000`、`lossless:16:44100`、`high:256`、`atmos:768`、`spatial:256`），master 留给流打开时复用（30 s）。进度条下的音质指示读这个值：只有无损、高解析度无损、杜比全景声（和 binaural 的「空间音频」）显示，有损不显示。
- 之前「开了杜比后没有杜比源的歌也显示杜比全景声」的原因：资源上报的是请求的音质名，而不是引擎实际选的呈现。
- **流 URI 里的音质名要百分号编码**（`Uri.encode`）：`Uri.getQueryParameter` 会把裸的 `+` 读成空格，`hires+atmos` 变成 `hires atmos` 后引擎按「不带空间音频」解析，播放器和窗口预取于是打开两份不同的呈现；两者在流缓存里落到同一个目录（变体名清洗后都是 `hires_atmos`），互相覆盖分片文件，ALAC 解到一半报 `ALAC decode failed (code=-3)`。
- **解码失败要降一档**：解码器拒绝某个呈现后，宿主把该曲目的请求降一级（Atmos → 同档立体声 → 无损 → 高质量），并丢弃旧请求的准备结果；`AppleMusicProvider.resolve` 只认按请求名准备好的资源，不再拿别的音质的资源顶替。准备还在进行时 `resolve` 继续等（上限 15 s），由解析器自己的超时决定重试，而不是提前判「无音源」跳歌。

### 7.13 封面清晰度与动态封面（2026-12-07）

- **清晰度**：模型里的封面地址在映射时写死成 300 px（当时为列表省流量），播放器页的 `size1600()` 只对网易云地址生效，所以大封面全是放大的 300 px。现在 `AppleArtworkSizeMapper`（Coil mapper）按每个图片请求实测的显示尺寸改写地址里的 `WxH`，列表不取大图，大封面按需取大。
- **动态封面**：`attributes.editorialVideo` 给两套 HLS（不加密、无需登录、约 8 秒）：`motionTallVideo3x4` / `motionDetailTall`（3:4）和 `motionSquareVideo1x1` / `motionDetailSquare`（1:1）。专辑和歌单请求带 `extend=editorialVideo`；歌曲只带专辑 id，播放器用 `AppleMotionArtworkResolver` 按专辑 id 查一次并记住结果。
- **竖版动态封面是通栏头图**：手机竖屏下，有竖版动态封面的专辑/歌单详情页，头图改成通栏 3:4、无圆角无阴影、顶到页首，标题和艺人名以白字叠在封面下部，封面下缘渐隐进页面背景色；其余信息（曲目数、播放按钮、简介）仍在封面下方。没有动态封面或不是竖屏时，头图版式不变。
- **用在哪里**：专辑/歌单详情页——手机用竖版并把封面变成 3:4，平板用方版；播放器——手机竖屏用竖版（封面 3:4），其余布局用方版。播放组件是 `MotionArtwork`（ExoPlayer + TextureView，静音循环，首帧淡入，居中裁切，退后台暂停，离开即释放），首页精选卡片原有的 `SourceFeedMotionCover` 保持不变。
- **多彩页面背景**：背景色取动态封面 `previewFrame.bgColor`——手机用竖版的，平板用方版的，整页上下同色，直接用下发值（之前经过 `detailBackgroundColor` 提亮，浅色主题下几乎变成默认灰）。只有当它和当前主题的文字色对比度不足 4.5:1 时才沿原色相推移到够用，因为页面文字色来自主题、不跟封面走。没有动态封面时仍从静态封面提取。官方客户端（逆向 7.0.3）不做视频帧取色，用的就是这个字段：同一张专辑《Red》，竖版 `a1a08a`、方版 `2e2e4c`，正好是官方两张截图里手机和平板的背景色。
- **官方实现的其他要点**（逆向所得）：`EditorialVideo.Flavor` 有 12 个值，`title` 就是 API 键；播放器页先问 `DETAIL_TALL`（要求容器宽高比在 0.55–0.75 之间）再问 `DETAIL_SQUARE`，动效容器固定 3:4，没有动效时封面是正方形；播放用 media3，`REPEAT_MODE_ONE`、禁用音轨而不是音量置 0、按容器像素设 `setMaxVideoSize`；首帧之前显示 `previewFrame`；播放页在有视频时背景直接是纯黑；有总开关 `key_is_motion_enabled`（默认开）和播放页减弱开关。

### 7.14 只有有损音源的歌曲（2026-12-07）

- 有些歌曲苹果只提供有损立体声（`audioTraits: ["lossy-stereo"]`），`extendedAssetUrls` 里没有 `enhancedHls`（加密母带）。引擎原来只走加密 HLS，准备时报"Track has no encrypted HLS asset"，歌曲被直接跳过。
- 现在 `CadencePlayback.prepare` 在没有加密母带时改为下载 `extendedAssetUrls.plus`（256 kbps AAC，完整长度、无需登录），落地成本地文件按普通 `high:256` 播放；`lightweightPlus`、`lightweight` 依次兜底。
- 音源对请求完全没有内容时，主机按阶梯降档重试（先去掉空间音频，再 hires → lossless → high），降到底才跳歌；解析时若既没准备好也没人在准备该请求，会自己准备一次。

### 7.15 歌词翻译与发音（2026-12-07 实测）

- 只有 `syllable-lyrics` 支持本地化：`?l=<语言>&l[lyrics]=<语言>&l[script]=ja-Latn&l[script]=ko-Latn&l[script]=zh-Latn&extend=ttmlLocalizations`，返回 `attributes.ttmlLocalizations`——同一份逐词 TTML，元数据里多了 `<translations><translation type="subtitle|replacement" xml:lang="…"><text for="L…">`（逐行翻译）和 `<transliterations><transliteration xml:lang="ja-Latn|ko-Latn|zh-Latn-pinyin"><text for="L…"><span …>`（逐词发音）。
- `l[lyrics]` 用设备语言（中文按地区分 `zh-Hans-CN` / `zh-Hant-TW`），`l[script]` 必须写成 `语言-文字`（四位文字码），一次可以给多个；苹果只回歌曲实际语言的那一个。`/lyrics`（逐行）不支持 `ttmlLocalizations`，`l=zh-CN` 这种写法也拿不到翻译——参数名是 `l[lyrics]`。
- 歌词源优先用 `ttmlLocalizations`，没有再退回 `ttml`；本地化请求被拒时退回不带参数的 `syllable-lyrics`，不会丢掉逐词。
- 解析器本来就认 `<translations>` / `<transliterations>`（按 `itunes:key` 对行），所以「翻译歌词」「罗马音」两个开关现在有数据可显示。

### 7.16 动态封面的页面呈现：官方 7.0.3 实测参数（2026-12-08）

逆向自 `Apple-Music-7.0.3-1626.apks`（resources.arsc + layout AXML + dex）。官方详情页有**两套**版式，我们只对齐了「uber」那套（通栏 3:4），非 uber 的 1:1 卡片版式没做。

**详情页 uber 版式**（`res/layout/epoxy_layout_collection_page_uber_header.xml`）

| 项 | 官方值 | 我们的对应 |
| --- | --- | --- |
| 图片/视频框 | 3:4，通栏，顶到屏幕顶（under status bar）；**不按屏高截断** | `PlaylistHeader.MotionHeroCover`：`frameWidth = 列表槽宽 + 2×heroBleed`（= 屏幕宽）、`requiredWidth(frameWidth)` 让帧撑出列表的 `horizontalContentPadding`，`frameHeight = frameWidth * 4/3`，帧层 `clipToBounds()`；纵向：头图顶部内边距 = 状态栏高度（确定性种子）+ `positionInWindow().y + listState.firstVisibleItemScrollOffset` 的实测校正（头图是列表第一个 item，这两项之和与滚动无关，不会卡在错误的首次测量上） |
| 裁切 | 居中裁切 | `MotionArtwork(alignTop = false)`；静态帧 `ContentScale.Crop` |
| 底部渐变 | `extend_color_gradient`，**固定 250dp**、贴底、透明→页面底色 | `HERO_BOTTOM_FADE = 250.dp` |
| 顶部 scrim | `collection_header_uber_toolbar_gradient`，**120dp**，`#40000000`→透明 | `HERO_TOP_SCRIM = 120.dp` + `Color(0x40000000)` |
| 文字块位置 | 从「1:1 结束线 + 15dp」开始（`header_non_uber_title_margin_top = 15dp`） | `Column(padding(top = coverWidth + 15.dp))`，与帧层同级，块高由内容决定 |
| 标题 | `Title2Medium`：20sp、medium、**白色**、无阴影 | 20sp / `FontWeight.Medium` / `HeroPrimaryText = Color.White` |
| 艺人 | `Title3`：20sp、regular、白色 | 20sp / `FontWeight.Normal` / 白色 |
| 元信息行 | `Caption2Emphasized`：11sp、medium、上边距 **4dp** | 11sp / `Medium` / `Color.White.copy(alpha = 0.85f)` |
| 文字左右边距 | `default_padding = 16dp` | `HERO_TEXT_PADDING = 16.dp` |
| 播放按钮 | 在帧内、紧跟元信息行，上下各 **16dp** | 动作行作为槽位传进 hero，`HERO_ACTION_GAP = 16.dp` |

> 文字为什么是白色：7.0.3 截图里 hero 的标题/艺人/元信息是白字，而同一页下方的简介是深色字——即 hero 这一块**不走 `label_color`**。之前按 `label_color` 取主题色，在浅色主题下变成深字压在暗部封面上，不可读。

播放器显示通栏动效时，封面卡在同一个矩形上会留下四份痕迹，全部由 `AppleMusicPlayer` 里的 `wallpaperShown = tallMotionWallpaper && **sheetExpanded**` 一个开关关掉（只在完全展开、不含过渡时才为真：展开过程中只显示普通封面卡，展开完成的那一帧卡片立即隐藏、动效 180ms 淡入，两者不会同时可见也不算"先闪一下"）：内容 `.alpha(0f)`；卡底色 `.background(...)`（它在 alpha 层外面，只淡出内容带不走它）；卡的原生阴影（`playerArtworkAppearance` 的 layer，同样在 alpha 层外面，直接让 opacity 传 0）；以及交给共享封面层的占位色 —— `playerArtwork(backgroundColor = ...)` 会写进 `layers.artworkBackgroundColor`，由 `PlayerSheetArtworkOverlay` 在**卡的矩形**上 `drawRect` 出来（`sheetContentVisible` 为假时这里原本是一块不透明灰方块，为真时则是半透明浅块）。另外 `PlayerSheetArtworkOverlay` 里加了一条：端点 `targetArtworkOpacity ≤ 0` 时直接 alpha=0，避免弹层回弹过程中把半透明的卡/占位画回屏幕上。

**我们的播放器动效（2026-12-08 用户要求改成简单做法）**：动效帧铺满播放器整页（不做 3:4 顶块、不做镜像倒影、不用纯黑底），底部用 `BlendMode.DstIn` 的纵向渐变把视频淡出（0→45% 不透明，90% 之后全透明），直接露出下面照常绘制的 `FluidBackground`；静态帧 `previewFrame` 垫在视频下面，首帧后 300ms 淡入；视频层仍不参与触摸命中。

**出现时机（对照官方展开连拍）**：`wallpaperShown = 有竖版动效 && (展开态 || 拖动中 || 过渡中 || progress > 0.02)`——面板一开始升起，动效就在面板里、被 `BottomSheet` 的 `clipPlayerBackground` 裁成面板的圆角矩形并随面板长高（官方连拍第 3→6 张即此过程），不再"过渡期显示封面卡、展开完成才换成动效"。期间封面卡的所有痕迹（内容 alpha、底色、两个原生阴影、共享封面层的占位与封面图）全部关闭：`playerArtwork(shared = !wallpaperShown)` 让共享层的 `sharesArtwork` 变假、整层不画，`PlayerSheetArtworkOverlay` 另有 `targetArtworkOpacity ≤ 0 → alpha 0` 的兜底；动效本身 120ms 淡入。收起回到胶囊后 `wallpaperShown` 变假，迷你播放器照常显示自己的小封面（`MiniPlayer` 在 `!sharesArtwork` 时本来就自己画缩略图）。

官方播放器把动效层做成 `view_motion_container`（这里保留逆向记录，供以后想再贴近官方时参考）：3:4 框顶对齐、宽=屏宽，框下垫一条 `motion_barrier`（`player_motion_barrier_margin = -150dp`）驱动的镜像层 `motion_blur`（`scaleY=-1`）+ `motion_color_gradient_overlay`（`#59000000`），有视频时播放器底色为纯黑。我们的 `AppleMusicPlayer` 用「3:4 框 + 镜像模糊（静态帧，`graphicsLayer{scaleY=-1}` + `Modifier.blur`，区域从框底一直铺到 sheet 底，对应官方 `motion_blur` 从 -150dp barrier 到 parent 底）+ 从框底透明→35% 黑→纯黑的渐变 + 纯黑底」近似实现；圆角 progress 联动（`(collapsed-expanded)*progress+expanded`）与平板版式未实现。

### 7.17 页面快照与内存（2026-12-08）

- **专辑详情页的快照读不回来**：详情页头部那一栏原来固定按歌单栏（`SourceFeedLayout.PLAYLISTS`）写入，而 `SourceContentParser.feed` 读回时会按布局校验条目类型（PLAYLISTS 栏只收歌单条目），专辑条目被判为无效数据，于是专辑详情页的快照每次都"写入成功、读取失败"。现在 `cacheLibraryContent` 按条目类型选布局（专辑 `ALBUMS`、歌单 `PLAYLISTS`、其他 `GRID`）。
- **快照大小上限 8 MiB → 2 MiB**，读取不再额外保留一份字节数组。
- **动态封面播放器**（`MotionArtwork`、`SourceFeedMotionCover`）改用几秒的小缓冲（1.5 s / 4 s，默认是 50 s）并关闭音轨：装饰性视频不该占十几 MB 堆内存。
- **日志查看**只读文件末尾 512 KB；分享时不再把每个日志文件整份读出来比较（曾因此 OOM）。
- **`AppleMotionArtworkResolver` 不能把 null 放进 `ConcurrentHashMap`**：没有动态封面的歌曲占多数，之前每次切歌都在主线程抛 NPE 导致应用闪退；现在只有非空结果才写缓存。
- 崩溃特征：堆上限约 288 MB，`OutOfMemoryError` 的触发点各不相同（ExoPlayer、日志页、协程、Compose 无障碍），根因都是内存而不是触发点本身。

### 7.18 艺人页（2026-12-08）

**为什么整页不可用**：热门单曲走 `GET /v1/catalog/{sf}/artists/{id}/songs?limit=30`，而 amp-api 这个端点
的 limit 上限是 **20**（`limit=25/30/50` 一律 `400 40005 Invalid Parameter Value`）。400 在
`AppleMusicHttp` 里映射成 `UNAVAILABLE`，UI 又把它显示成「没有可用的音频资源」，于是热门单曲整块消失、
专辑货架下面多出一行重试。同一个上限还打断三处：艺人 logo 解析（靠曲目做证据）、「全部歌曲」翻页
（`MAX_PAGE_SIZE=100`）、播放器侧的 logo 预取（`PageRequest()` 默认 30）。现在分页在
`AppleMusicCatalogApi.fetchPaged(maxLimit=…)` 里夹到上限；宿主继续按 `received` 累加 offset，翻页不受影响。

**栏目数据（官方客户端的 11 块）**：官方网页客户端把艺人页当作 artist 资源的 `views` 来取，一条请求带全部栏目：

```
GET /v1/catalog/{sf}/artists/{id}?views=latest-release,top-songs,…&limit[view.top-songs]=10&…
```

| 栏目 | view | 说明 |
| --- | --- | --- |
| 最新发行 | `latest-release` | 只能取 1 条：`limit>1` 会让整条请求 400 |
| 热门单曲 | `top-songs` | 详情页取 10 条，「全部歌曲」每页 20 |
| 代表专辑 | `featured-albums` | 带 `editorialNotes`（卡片下的编辑文案） |
| 专辑 | `full-albums` | 与代表专辑有重叠，官方不去重 |
| 单曲与 EP | `singles` | |
| 音乐视频 | `music-videos` | 16:9 |
| 现场专辑 | `live-albums` | |
| 合辑 | `compilation-albums` | |
| 参与作品 | `appears-on-albums` | |
| 更多内容 | `playlists` | 同名 view `more-to-see` 在 us 是上传视频与影片，宿主无法渲染，故用歌单 |
| 类似艺人 | `similar-artists` | **cn 门店没有这个栏目**（`views` 里根本不出现），us 有 |

- `with=attributes` 实测无效（带不带字段一致），`include[albums|songs|music-videos]=artists,composers` 只影响随带
  relationships；封面、`editorialNotes`、`trackCount`、`releaseDate`、`genreNames`、`isSingle`、`isCompilation` 默认就有。
- 门店/艺人没有某栏目时 `views` 里没有该键（单发该 view 是 404），所以「缺失」是正常答案而不是错误；分页用 offset，
  `next` 只带 offset，其它参数要自己补。
- 宿主侧：`AppleMusicCatalogApi.artistShelves` 一次请求取回全部栏目并映射成 `SourceArtistShelf`；
  窄能力 `ArtistShelvesCapability`（不加 `SourceCapability` 枚举值，用现有 `ARTIST` 门控）只给能出栏目的音源声明。
  `Track.isMusicVideo` 区分视频条目（视频不可播，点击进详情）。
- 艺人单资源去掉了 `include=albums`：amp-api 不发布 relationship 的 `total`，那份 80 KiB 的数据只换来一个永远为 null 的计数。

**版式**：`ArtistPageMode` 两档——`PHONE`（手机竖屏）保持原样（通栏 1:1 封面 + 最新发行卡 + 10 行热门单曲 + 货架）；
`WIDE`（平板任意方向、手机横屏）按官方平板版式：圆形头像 + 最新发行（带日期/编辑文案）与热门单曲（2 列 × 5 行）
并排，代表专辑带编辑文案的 4 列卡片，其余栏目为单行货架（音乐视频 16:9、类似艺人圆形）。分支开关是窗口而不是旋转：
平板竖屏同样是 `WIDE`。卡片宽度用 `BoxWithConstraints` 的实测宽度按 `columns = (w - 2*24 + gap)/(minCard + gap)` 计算，
货架滑到屏幕边缘（`glasmioHorizontalEdgeToEdge` + `glasmioHorizontalContentPadding`）。

**资料库艺人**：资料库里关注的艺人行是 `r.…` 这种 library key，目录路径对它一律 404。现在
`catalogArtistId()` 先读 `/v1/me/library/artists/{key}` 再按行上的目录身份取 Adam id，艺人信息、单曲、专辑、
栏目四条路径都走它；没有目录孪生的行仍旧是「无相关艺人」。


**栏目页（2026-12-08 下午补）**：

- **每个栏目的箭头**：专辑 / 单曲与 EP / 现场专辑 / 合辑 / 参与作品 / 更多内容（歌单）/ 音乐视频都有「进入全部」页；
  规则是「栏目返回的条目多于页面展示的数量」才给箭头（官方实现是 `view.next != null` 才显示 chevron，
  我们按 `items.size > 13（视频 10） || view.next != null` 判断，避免请求量大于展示量时的误判）。
- **页面展示数量**：正方形卡片栏目 13 个，音乐视频 10 个；数据按 `releaseDate` 从新到旧（amp-api 的 view 已排好序）。
  为了在合并版本后仍够 13 个，`full-albums`/`singles` 一次取 40 条，其余 24 条，视频 12 条。
- **全部作品页**：`/v1/catalog/{sf}/artists/{id}/view/{view}?offset=&limit=100`，卡片网格（手机 2–4 列、平板 3–6 列），
  自动翻页；`next` 只带 offset，所以分页用宿主自己的 offset 而不是回放 cursor；该艺人没有这一栏或 offset 越界时
  amp-api 一律 404，宿主把它当成空页；`latest-release` 这类单条栏目没有列表页（limit 上限 1）。
- **版本归组**（重要）：**不要按名字归一化去重**。艺人 view 由苹果服务端按「版本组」归好，一个组只出一张，
  但同一个艺人的 view 里同时存在 `1989` 与 `1989 (Taylor's Version) [Deluxe]`、`Red` 与 `Red (Taylor's Version)`、
  `Fearless` 与 `Fearless (Taylor's Version)`、`Speak Now (Deluxe Edition)` 与 `Speak Now (Taylor's Version)` ——
  名字归一化会把这 8 张并成 4 张。实测 `/artists/{id}/albums` 这个关系端点反而会返回 100 行（含单曲、合辑、卡拉 OK、
  混音），**艺人页的「专辑」栏目必须用 `full-albums` view，不能用这个关系端点**。
- **保留哪一版**：由苹果服务端决定，客户端照单渲染。实测 12 个组里只有 8 个的 view 代表是组内最新发行，
  所以「取最新/取曲目最多」这类启发式都对不上；归组键也不存在于专辑属性里（upc/trackCount/name/releaseDate 全不同），
  唯一稳定键就是 `other-versions` 关系本身（完全图）。
- **其他版本**：`GET /v1/catalog/{sf}/albums/{id}?views=other-versions&limit[view.other-versions]=100`，
  结果**不含请求的那张自己**，没有兄弟版本时是 404 而不是空数组；该 view 的 offset 分页是坏的（会重复），
  必须一次取全。专辑详情页在曲目列表下方按「其他版本」货架展示，副标题用曲目数（官方同口径）。
- **热门单曲**：三行一列、横向滑动，箭头进「全部歌曲」。平板/横屏下「最新发行 + 热门单曲」放在**同一个横向滚动行**里
  （照原版 MeiloX 的做法）：右滑看更多单曲时最新发行跟着一起移出屏幕，两个块的标题行顶对齐；手机竖屏仍是
  「最新发行卡片（圆角面板）+ 下面的单曲货架」，面板只在手机竖屏出现，平板版式不带面板背景。
### 7.19 艺人页的头图、背景色与动态头像（2026-12-08）

官方 ArtistViewModel 的艺人请求（逆向 7.0.3 `profiles/ArtistViewModel.java:361`）带这些参数：
`extend=hero,bornOrFormed,artistBio,isGroup,editorialArtwork,origin`、`extend[artists]=editorialVideo`、
`extend[albums]=editorialVideo`、`art[artists:url]=c`、`views=<各栏目>`、`limit[artists:view.top-songs]=24`、
`relate[songs]=artists`、`include[songs]=albums`、`omit[resource]=autos`、`include[concerts]=artists,venues`。

- **头像太糊**：艺人 `attributes.artwork` 本来就是 1600–7000 px 的模板（我们这边 Taylor 1640、SZA 7108），
  但宿主模型里固定成了 300 px（列表行够用，圆头像/通栏头图不够）。现在 `artist()` 带 `extend=hero`，
  用 `attributes.hero[0].content[0].artwork` 解析到 1200 px 作为 `heroArtworkUrl`；平板圆头像与手机通栏头图都用它，
  列表缩略图仍用 300 px。
- **页面背景色**：`attributes.artwork.bgColor`（六位 hex）就是官方那一页的底色（Taylor `070706`、Coldplay `0090d5`）。
  `ArtistDetailTheme(backgroundRgb=…)` 现在直接用这个颜色铺整页，并且**用它的亮度决定页面明暗**；仍保留
  「对比度不足 4.5:1 时沿原色相推移」这条兜底，因为文字色来自主题而不是苹果的配色。
- **`textColor1`–`textColor4` 是什么**：artwork 字典里的四档**推荐文字色**，按重要性递减——1 标题、2 副标题/艺人、
  3 三级信息（时间、计数）、4 最弱（角标）。苹果为每张图挑好了一套 `bgColor + textColor1..4`，官方在图上直接叠字时用它们
  （例如 artist hero 标题取 `textColor1`）。我们已经把 `textColor1` 存进模型（`textColorRgb`），但暂未替换主题文字色：
  整页文字（栏目标题、歌曲行）都来自 Glasmio 主题，单点替换会让同一页出现两套字色。要完全贴近官方，得让这一页的
  `LocalGlassColors` 也按 `textColor1/2` 生成，这是下一步。
- **动态头像**：`attributes.editorialVideo` 里的 `motionArtistSquare1x1`（`video` = HLS，`previewFrame` 给静帧与 bgColor），
  另外还有 `motionArtistFullscreen16x9`/`motionArtistWide16x9`。**必须显式 `extend=editorialVideo`** 才会下发；
  实测 BTS / Billie Eilish / NewJeans 有，Taylor Swift / Sabrina Carpenter / Bad Bunny 没有（所以是逐艺人可选）。
  宿主把方形 clip 放进 `SourceArtistMotion`，圆头像用 `MotionArtwork` 叠在静帧上淡入。
### 7.20 艺人头图（uber header）与两段背景色（2026-12-08 下午，逆向实测）

**头图用动态帧**：`ArtistEpoxyController.getUberHeaderArtworkUrl()` 先取 `editorialVideo`，有动态视频就用
`getPreviewFrameImageUrl()`（`SPECIFIC_RECTANGLE` 裁切），没有才退回 artist 的 artwork。所以有 motionArtist 的艺人
（BTS / Billie / Dua Lipa …）头图铺的是动态帧，其余艺人是静态圆头像。

**背景色不是 `artwork.bgColor`**。`controller/mediaapi/controller/b.java:849-905` 的优先级：
① `editorialVideo`（手机 `motionArtistSquare1x1` / 平板 `motionArtistWide16x9`）的 `previewFrame.bgColor`；
② `editorialArtwork`（手机 `vipSquare` / 平板 `centeredFullscreenBackground`）的 `bgColor`；③ `attributes.hero.bgColor`。
宽窄用 `res/values-sw600dp/bools.xml:is_tablet` 判定。实测 Dua Lipa：artwork/hero=`835739`（棕）、wide 动态帧=`2d8095`（青）、
square 动态帧=`0f6b88`（青）——官方那一页的青就是视频预览帧色。

**「两种背景色」= base 与 adjustedBg 两段**（`la/C1227a.java:16-45`、`p036m7/b.java:56-70`）：头图区/顶栏用 base（头图色），
整页底用 adjustedBg = 亮度 > 0.1 时压到 **0.6 倍亮度**，中间竖向渐变；`isDark` 阈值 **0.43**。滚动时颜色切换走
`ValueAnimator.ofArgb` + **250ms** + DecelerateInterpolator，所以看起来像「滑到某处突然换了一种底色」。

**镜像反射**（`la/R0.java:33-50`、`la/p2.java:29`）：`mirrorHeightRatio = 3.0`，`mirrorHeight = 3 × artworkHeight`，
总高 = artwork + mirror = 4×；遮罩（`la/n2.java`）在 0/0.4 处全透明（倒影从 40% 才开始出现），向下渐隐。
头图静帧先画，视频叠在同一层之上（`Rb.X2.a(... "EditorialHero", PlainTexture)`），圆头像与标题是独立的一层、不参与缩放模糊。
滚动：视差系数 0.4、缩放 1.0→1.05 封顶、超过 100dp 后模糊半径 `(offset-100)*100/600`（clamp 0..100px）。
头图高 520/572dp；折叠高 = 顶栏 + 18 + 96 + 16 + 72。
翻转本身所在的类（`ArtistHeaderBackgroundKt$ArtistHeaderArtwork`）在 jadx 产物里缺失，`scaleY=-1` 常量在已反编译的类里没出现，
所以「怎么翻」只能确认到 `FLIP_BLUR_HERO` 变换与几何，具体 API 仍待补该类。

我们的实现：有动态视频的艺人，平板头图铺满宽高比 3.1:1 的横幅（动态帧静图 + 宽版 HLS），圆环头像叠在中间，
横幅下方是同一静帧的模糊镜像（`graphicsLayer{scaleY=-1}` + `Modifier.blur`）并渐隐到页面色；手机竖屏的通栏封面也播方形 clip。
没有动态视频的艺人保持圆头像版式。页面底色按上面的优先级取头图色，并按 0.6 倍亮度生成整页色、`0.43` 判明暗。
**仍然缺口**：「艺人信息」页依赖的 identities / expertise / translatedNames 在 amp-api 里没有对应字段；
本机无法逐像素核对版式，平板版式的间距以真机反馈为准。
## 8. 待定事项

1. 项目负责人的实现放哪：**已定**——同一模块的 `source/apple/`，实现 `AppleMusicBackend`/
   `AppleMusicSession`，不动 `settings.gradle.kts` 与工作流。
2. 资料库镜像怎么存：曲目元数据复用 `song` 表（`providerId`、`providerTrackId` 已是中性字段，历史、喜欢、下载能直接用），集合关系和同步游标用新表（推荐）；还是全部用独立新表。**未定**（M3）。
3. 开工顺序：**已定**——先做 M0、M1，已完成。
4. 资料库行在哪个字段带目录 id（`relationships.catalog` / `playParams` / `meta`）是用代码一起覆盖的，真机上哪种生效要等诊断日志确认；艺术家（`library-artists`）的详情还没有 library 回退。

## 9. 参考

- `agent-notes/HANDOFF.md`：阶段 3 的决策、现状与踩坑记录
- `docs/CODE_STYLE.md`：代码风格与协作标准
- `docs/glasmio-integration.md`：同类接入文档
- Apple Music API 文档：https://developer.apple.com/documentation/applemusicapi
- Developer token：https://developer.apple.com/documentation/applemusicapi/generating-developer-tokens
- Music User Token：https://developer.apple.com/documentation/applemusicapi/user-authentication-for-musickit.md
