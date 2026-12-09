# 专辑详情页数据与版式（2026-12-08）

分支 `feat/album-detail`（从 `main` 开）。目标是把专辑页对齐官方：标题下的流派/年份/音质、编辑文案、
以及曲目列表下面的四个栏目。

## 1. 页面现在有什么

| 位置 | 内容 | 数据来源 |
| --- | --- | --- |
| 标题下 | `流派 · 年份 · Dolby Atmos · 无损` | `attributes.genreNames` / `releaseDate` / `audioTraits` |
| 曲目上方 | 编辑文案（可展开「更多」） | `attributes.editorialNotes.standard`（去 HTML） |
| 曲目下方 | 其他版本 | `views.other-versions`，卡片副标题 = 曲目数 |
| | 更多来自 <艺人> | `views.more-by-artist` |
| | 特别推荐（Featured On） | `views.appears-on`（歌单） |
| | 你可能也喜欢 | `views.you-might-also-like` |

实现落点：
- `source/api/SourceContent.kt`：`SourceAlbumInfo.genreNames` / `audioTraits` / `summary`；
  `AlbumShelfKind`、`SourceAlbumShelf`、`AlbumShelvesCapability`。
- `source/apple/web/AppleMusicCatalogApi.albumShelves()`：一次请求取回四个栏目。
- `ui/screen/source/SourceContentViewModel.kt`：`albumShelves` 状态 + 独立协程加载（不挡曲目列表）。
- `ui/screen/source/SourceContentScreen.kt`：`albumHeaderCaption()`（元信息行）、`plainEditorialText()`（去 HTML）、
  `AlbumNotes`（可展开文案）、footer 里的三个货架。
- `ui/screen/playlist/CommonSongListScreen.kt`：`SongListDetailScreen` / `SongListDetailPage` 新增
  `aboveTracks` 槽位（放在 `content` **之前**，否则尾部 lambda 会绑错参数），用于把编辑文案插在头图与曲目之间。

## 2. API

### 2.1 一次取回四个栏目

```
GET /v1/catalog/{sf}/albums/{id}
    ?views=other-versions,more-by-artist,appears-on,you-might-also-like
    &limit[view.other-versions]=20&limit[view.more-by-artist]=20&...
```

- 实测（us，1989 (Taylor's Version) [Deluxe] `1713845538`）：`other-versions` 1、`more-by-artist` 15、
  `appears-on` 10（playlists）、`you-might-also-like` 10（albums）。
- 单栏目也可以用路径形式翻页：`/albums/{id}/view/{view}?offset=&limit=`（`more-by-artist`、`appears-on` 都有 next）。
- 门店没有的栏目：`views` 里没有这个 key。

### 2.2 官方栏目名 ↔ view

| 页面标题 | view | 条目类型 |
| --- | --- | --- |
| Other Versions | `other-versions` | albums（不含自己；没有兄弟时 404） |
| More by <artist> | `more-by-artist` | albums |
| Featured On | `appears-on` | playlists |
| You Might Also Like | `you-might-also-like` | albums |

### 2.3 元信息字段

| 字段 | 例子 | 说明 |
| --- | --- | --- |
| `genreNames` | `["Pop", "Music", "Teen Pop"]` | 取第一个不是 `Music` 的 |
| `releaseDate` | `2023-10-27` | 页面上只显示年份 |
| `audioTraits` | `["atmos", "lossless", "lossy-stereo", "spatial"]` | `atmos` → Dolby Atmos、`lossless` → 无损；其余不显示 |
| `editorialNotes.short` | 一句话 | 货架卡片文案（艺人的「代表专辑」用） |
| `editorialNotes.standard` | 长评，**含 `<b>`/`<i>` 标签** | 专辑页文案，展示前要剥标签 |

## 3. 还没做到的：Music Videos

官方专辑页在「Other Versions」之后还有「Music Videos」，但 amp-api 的专辑资源**没有**这个栏目：

- `/albums/{id}?views=music-videos` → 200 但 `views` 为空（静默忽略）；
- `/albums/{id}/view/music-videos` → `400 Invalid Path Value`；
- `/albums/{id}/music-videos`、`/albums/{id}/relationships/music-videos` → 400 / 404；
- `include=music-videos` 只返回 `artists` 与 `tracks` 关系。

艺人侧的 `artists/{id}/view/music-videos` 有数据，但条目只有部分带 `albumName`，按专辑名过滤并不可靠。
要补这一栏，需要另找来源（例如按艺人视频 + 曲目名匹配，或服务端编辑数据），否则只能先缺着。

### 3.1 竖屏动态头图的下拉拉伸（2026-12-08）

官方（以及我们自己艺人页的竖屏头图）下拉时，画面顶部始终贴住屏幕顶端，图往下长；专辑页之前是整块内容
跟着下拉，头图上方露出一大块页面底色。几何照抄艺人页，但落点不能放在列表里：

- **为什么不能放进列表**：主题里 `LocalOverscrollFactory` 用的是 Miuix 的
  `MiuixOverscrollEffect`，它的 `MiuixOverscrollEffectNode.measure()` 是
  `placeable.placeWithLayer(0, 0) { translationY = offset; clip = true }`——整块列表内容被平移，
  **并且按平移后的边界裁剪**。列表里画的东西想伸到被拉下来的上边缘之外会被裁掉。
- **落点**：`MeiloXPinnedListPage(underlay = …)` 新增一个槽位，画在列表之前、页面内容盒子里
  （页面级图层，不受列表那个裁剪层影响）。`SongListDetailPage` / `SongListDetailScreen` 透传。
- **谁画什么**：头图格子只保留占位（`Spacer(frameHeight)`）和标题/艺人/按钮；封面、动态片段、
  底部 250dp 融色带、顶部 120dp 遮罩搬到 `MotionHeroFrame`，由 `MotionHeroFrameUnderlay` 画。
- **几何**：`MotionHeroFrameState` 由头图写入（封面/片段/背景色/frame 宽高），并在
  `onGloballyPositioned` 里写 `frameTopPx = positionInWindow().y - topInsetPx`：静止 0、下拉 +d、
  列表向上滚为负。underlay 用它做 `translationY = d`、`transformOrigin = (0.5f, 1f)`、
  `scale = 1 + max(d, 0) / frameHeight`，和艺人页 `ArtistPortraitCover` 完全一致：以底边为轴放大，
  顶边不动、底边跟着手下移。
- **top inset 改成取最小值**：`measured = positionInWindow().y + firstVisibleItemScrollOffset`。
  滚动时这个和恒定，下拉只会让它变大，所以「初始化一次，之后只取更小的值」就不会把下拉量误记成
  页面顶部留白（旧代码用 96dp 上限兜底，小幅下拉会把 inset 记进去，头图反而被钉住、不拉伸）。
- **容易踩的点**：
  - `positionInWindow()` / `positionInRoot()` 会把 overscroll 层的 `placeWithLayer` 平移算进去，
    整个测量才成立；换 `onSizeChanged` 之类的量法拿不到下拉量。
  - Kotlin 不允许 `frameState?.visible = false`（安全调用不能当赋值左值），要写
    `frameState?.let { it.visible = false }`。
  - underlay 用头图自己量出来的 `frameWidth/frameHeight`（`requiredWidth` + 居中），不要用页面
    `maxWidth` 重算，否则两侧留白不一致时宽度会差一截。


### 3.2 宽窗切换与「静转动只做一次」（2026-12-09）

- **窗口从竖屏小窗变成平板横屏**时，页面走宽版式（卡片封面），竖屏头图不再存在；如果 underlay 还留着，
  就会在宽版式上压一块「幽灵」封面（尺寸还是小窗时的宽高，居中）。所以 underlay 只为手机头图而存在：
  `underlay = if (motionHero) … else null`，并且 `MotionHeroCover` 的
  `DisposableEffect(frameState)` 在离开时把 `visible` 置 false、把 `motionUrl` 置空。
- **动态封面的「静转动」只属于整页一次**：列表把封面回收后会重建播放器，原来的实现会再走一遍 300ms 交叉淡入
  （往下滑出屏幕、再滑回来都要闪一次）。`MotionArtwork` 新增 `revealed` / `onRevealed`：
  页面用 `remember(motionUrl) { mutableStateOf(false) }` 记住「已经露过一次」，之后的播放器首帧直接置 1，
  不做渐变（首帧到来前仍显示静态封面，所以不会黑屏）。手机头图的 underlay 与平板的卡片封面共用这一个标记。


### 3.3 播放器随页面存活（2026-12-09）

只把淡入改成「首帧直接置 1」还不够：列表把封面回收后重建播放器，要等首帧才有画面，
于是「静态封面 → 硬切到动态」每次滑回来都会重现。真正的修法是**别重建播放器**：

- `MotionPlayerCache`（`ui/component/MotionPlayerCache.kt`）持有当前这条片段的一个 `ExoPlayer`，
  由页面 `remember` 一次、页面离开时 `release()`，并按 `ON_PAUSE/ON_RESUME` 暂停/恢复；
- `MotionArtwork(url, …, playerCache = …)` 复用它，并用 `isRendered(url)` 把「首帧已经出过」
  带过来：新实例一开始就是 alpha 1，视频接上新 TextureView 后下一帧即出，中间只透出静态封面几毫秒；
- 组合起来：整页第一次仍然是 300ms 静转动；之后滑出滑回都是「本来就是动态的」。


### 3.4 栏目横滑：不被页面内边距裁切 + 一次一张卡片（2026-12-09）

- **裁切**：详情页的 LazyColumn 会用 `contentPadding` 把每一格压窄（专辑页 20/24dp），
  `LazyRow` 量在这个格子里就在内边距处裁断，左右各露出半张卡。`glasmioHorizontalEdgeToEdge()`
  只放安全区那一圈，管不到页面自己的内边距。修法：
  - `MeiloXPinnedListPage` 用 `CompositionLocalProvider(LocalDetailContentInset provides horizontalContentPadding)`
    把「列表给每格的内边距」传给里面的内容；
  - `Modifier.horizontalBleed(inset)`（`ui/component/utils/HorizontalBleed.kt`）把行量宽 `inset`×2、
    再整行左移 `inset` 摆好，行本身还是占原来那一格；
  - `ArtistShelfRow` 自己取这个 inset：既当`horizontalPadding`（第一张卡和栏目标题、曲目左缘对齐），
    又当 bleed。所以专辑页那四处 `horizontalPadding = 0.dp` 可以删掉。
- **吸附**：所有卡片货架改用首页那套 `rememberHomeRowFlingBehavior(state)`（`ui/component/home`）：
  一次最多走一张卡，力度不够就弹回最近的卡位，到两端则交给 freeFling，好让 overscroll 弹性能接管。
  艺人页的 `ArtistShelfRow`（推荐/其他版本/更多来自/特别推荐/视频/相似艺人）和 `ArtistTopSongsShelf` 都换了。
  `ArtistFeaturedBlock`（最新发行 + 热门歌曲合成一条）仍是整块自由滑：里面两种宽度，没有统一的步长可吸附。


### 3.5 栏目区底色：官方色板的 grouped 档（2026-12-09，APK 逆向）

官方 7.0.3 逆向路径：`Apple-Music-7.0.3-1626.apks` → `base.apk` → apktool 出资源，
jadx 1.5.6 逐 dex（classes/2/3/4）反编译。

- **专辑页是 Compose**：`AlbumPageFragment` 合 `Gj.r.c(…, t7.d.PageBackground)`；
  页面背景是分层枚举 `t7.d`（`PageBackground / Artwork / ExtendGradient`），
  其中 `PageBackground` 在 Android 12+ 挂 `HazeSourceElement`（壁纸派生模糊）。
- **客户端有一整套 iOS 语义色板**：类 `bc.a`（`AppleColors(...)`），56 个槽：
  `systemBackground`、`secondarySystemBackground`、`tertiarySystemBackground`、
  `systemGroupedBackground`、`secondarySystemGroupedBackground`、`tertiarySystemGroupedBackground`、
  四档 `fill`、四档 `label`、`separator`、`keyColor` 等，
  通过 CompositionLocal `LocalAppleColors` 下发；静态色板是 `bc.t`（浅）与 `bc.i`（深），
  半透明衍生用 `y.b(color, alpha)`（0.08/0.1/0.2/0.4/0.5）。
- **grouped 档的步长**：官方静态浅色板 `systemBackground = #FFFFFF`、`systemGroupedBackground = #F2F2F7`
  （255 → 242，约 -5%）；深色板 `systemBackground = #000000`、`secondarySystemBackground = #1C1C1E`
  （0 → 28，往亮走）。官方截图量到的 223 → 213（×0.955）正好是这个档，所以曲目下方那一段就是 grouped 档。

实现（`SourceContentScreen.kt`）：

- 四个栏目合并成**一个** item（`album-shelves`），免得每条带子各画一次背景；
- `AlbumShelfSection`：满宽（`LocalDetailContentInset` + `horizontalBleed`）的背景带，
  浅色叠黑 5%（`ShelfBandLightAlpha`），深色叠白 11%（`ShelfBandDarkAlpha`）；
- 带子从第一个栏目标题上方 18dp 起（硬边，不做渐变），并用 `onGloballyPositioned` 量的窗口位置
  把这条带一直画到页面底部，所以滚到底、迷你播放器底下也是同一档色。

**未定的点**：官方那段的 provider 在 jadx 里只吐出残缺桩（`Rb.n.a("LocalAppleColors"); throw null`），
所以“究竟是 `secondarySystemBackground` 还是 `systemGroupedBackground`”以及深色的精确系数，
是从静态色板 + 截图推的；要更精确就得把 provider 的 smali 挖出来再校正。

## 4. 踩坑

- **`SongListDetailPage` 的参数顺序**：`aboveTracks` 必须放在 `content` 之前。`content` 是尾部 lambda，
  新参数加在它后面会让调用点的 lambda 绑到新参数上，编译报「No value passed for parameter 'content'」。
- **`albumCaption` 改成 `@Composable`**：「其他版本」卡片要显示曲目数（`stringResource`）。

