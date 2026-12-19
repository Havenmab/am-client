# 艺人页与动态头像（实现备忘）

本文记录艺人页当前实现、接口字段和早期实验。动态头图于 2026-12-19 接入。

## 1. 现在的状态

### 1.1 页面

| 能力 | 说明 |
| --- | --- |
| 栏目 | 最新发行、热门单曲、代表专辑、专辑、单曲与 EP、现场专辑、合辑、参与作品、艺人歌单、音乐视频、类似艺人 |
| 栏目箭头 | 条目数 > 13（音乐视频 > 10）才出现；少于该数量说明已经展示完 |
| 展示量 | 正方形卡片 13 个、音乐视频 10 个，按发行日期从新到旧 |
| 全部作品页 | `Screen.SourceArtistWorks`（`source/artist/works/{providerId}/{artistId}/{kind}`），卡片网格 + offset 自动翻页 |
| 代表专辑文案 | `editorialNotes.short`（一句话编辑语），长评 `standard` 留给专辑详情 |
| 热门单曲 | 3 行一列、横向滑动；平板下与「最新发行」同处一个横向滚动行（原版 MeiloX 写法） |
| 其他版本 | 专辑详情页曲目下方的方形货架 |
| 间距 | 栏目之间 28dp；无箭头栏目标题与卡片 12dp |
| 清晰度 | 艺人图按 1200 px 地址取（原来 300），Coil 的 size mapper 仍按请求尺寸向下改写 |

关键文件：

- `ui/screen/artist/ArtistScreen.kt`：`ArtistDetailPageLayout`（页框：封面层 + header 槽 + body 槽 + footer）、
  `ArtistDetailHeader`、`ArtistHeroLayout`、`SectionTitle`。
- `ui/screen/artist/ArtistShelves.kt`：`ArtistPageMode`（PHONE / WIDE）、`ArtistFeaturedBlock`、各栏目货架。
- `ui/screen/artist/ArtistWorksScreen.kt`：栏目「全部作品」网格。
- `ui/screen/source/SourceContentScreen.kt`：`SourceArtistDetail` 组装；`navigateSourceArtistWorks`。
- `ui/screen/source/SourceContentViewModel.kt`：`artistShelves` / `albumVersions` 状态与加载。
- `source/apple/web/AppleMusicCatalogApi.kt`：`artistShelves` / `artistWorks` / `albumVersions` / 分页 limit 夹取。
- `source/apple/web/AppleMusicMapper.kt`：艺人 hero/配色/motion 与专辑字段映射。

### 1.2 动态头图（2026-12-19）

- 艺人详情一次请求获取两种比例的素材。窗口切换时，`SourceArtistDetail` 按当前布局选择
  `SourceArtistInfo.squareMotion` 或 `wideMotion`。对应视频缺失时，手机沿用静态通栏图，宽屏沿用圆形头像。
- `ArtistMotionCover.kt` 在列表下方绘制预览帧与静音循环视频。手机显示正方形，宽屏将 16∶9 素材居中裁切到
  约 2∶1 的区域。视频首帧在 400 ms 内淡入。预览图按显示尺寸请求，长边上限为 3840 px，加载失败时使用艺人头像。
- 艺人页优先选择设备支持的最高码率，取消窗口尺寸对视频选档的限制。播放出错时恢复自适应选档并重试一次。
  预览图和视频的最高分辨率可能不同，视频以 HLS 清单和设备解码能力为准。
- 头图底部用同一帧的缩小副本做渐进模糊，再渐隐至页面底色。上滑时，头图以列表位移的 40% 上移，
  超过 100 dp 后增加模糊。完全淡出后暂停播放，回到可见区域时续播。下拉时固定顶边并放大。
- 关闭彩色详情背景只影响配色，视频依然可用。启用时优先使用预览帧底色，缺失时依次读取同形编辑图和
  `hero`，都没有时沿用图片取色。
- 回归用例在 `AppleMusicMapperTest`、`ArtistMotionCoverTest` 和 `MotionArtworkQualityTest`。

### 1.3 早期回退记录（2026-12-08 晚）

用户判定「铺满视频头图 + 镜像反射 + 两段底色 + 动态头像」这一系列视觉效果不理想，要求回退。
`git checkout 84b90dd -- .` 把工作树恢复到实验之前，只保留上面的 1200 px 清晰度。

被回退的提交（都还在历史里，可随时捡回）：

| 提交 | 内容 |
| --- | --- |
| `03abe8b` | 头图用 hero 大图、背景用服务端 bgColor、支持 motionArtist 动态头像 |
| `f4b6403` | hero/motion 解析允许 attributes 缺失 |
| `9b0a813` | 头图铺满 + 镜像反射；竖屏也播动态 |
| `f40b85b` | 头图用动态帧静图、反射加模糊 |
| `d5f4b11` | 两段背景色（base 与 0.6 倍亮度） |
| `5250837` / `4df95ec` / `f01d18b` / `5d501a3` / `630ca8f` | 去掉镜像改渐变、圆头像去白边、宽度捕获、圆心播 clip、圆头像仅平板+无视频 |

回退后的经验：**不要一次性改多层**。正确顺序是「先只铺满背景 → 再看圆头像 → 最后加渐隐」，每步出包看一眼再动下一层。

## 2. API 清单

所有请求都需要：`Authorization: Bearer <developer token>`、`Origin: https://music.apple.com`、浏览器 UA。
`{sf}` 是门店代码（`cn` / `us` …）。

### 2.1 艺人页全部栏目（一次请求）

```
GET /v1/catalog/{sf}/artists/{id}
    ?views=latest-release,top-songs,featured-albums,full-albums,singles,music-videos,
           live-albums,compilation-albums,appears-on-albums,playlists,similar-artists
    &limit[view.latest-release]=1&limit[view.top-songs]=10&limit[view.full-albums]=40&...
```

- 返回 `data[0].views.<view>.data`，`views.<view>.next` 非空表示还有更多。
- **门店没有的栏目，合并请求里直接没有这个 key**（单发该 view 是 404）——「缺失」是正常答案。
- `limit` 必须写成 `limit[view.<view>]`；裸 `limit` 会被拒。
- `latest-release` 的 limit 只能是 **1**，写大了整条请求 400。
- `with=attributes` 实测无效，可省。

| 栏目 | view | 本页 limit |
| --- | --- | --- |
| 最新发行 | `latest-release` | 1 |
| 热门单曲 | `top-songs` | 10 |
| 代表专辑 | `featured-albums` | 12 |
| 专辑 | `full-albums` | 40 |
| 单曲与 EP | `singles` | 40 |
| 音乐视频 | `music-videos` | 12 |
| 现场专辑 | `live-albums` | 24 |
| 合辑 | `compilation-albums` | 24 |
| 参与作品 | `appears-on-albums` | 24 |
| 艺人歌单 | `playlists`（「更多内容」同名 view 在 us 是上传视频） | 24 |
| 类似艺人 | `similar-artists`（**cn 门店没有**） | 24 |

### 2.2 全部作品页的分页

```
GET /v1/catalog/{sf}/artists/{id}/view/{view}?offset=N&limit=100
```

- limit 上限 100；`next` 只带 `offset`，**不要回放 next**，用宿主自己的 offset 接力。
- 该艺人没有这一栏、或 offset 越界，都是 **404**，当成空页。
- `latest-release` 这类单条栏目没有列表页（limit 上限 1）。

### 2.3 其他版本（专辑页）

```
GET /v1/catalog/{sf}/albums/{id}?views=other-versions&limit[view.other-versions]=100
```

- 结果**不含请求的那张自己**；没有兄弟版本时 404。
- 该 view 的 offset 分页是坏的（会重复/跳号），必须一次取全。
- 官方卡片副标题 = 曲目数（「N 首歌曲」）。

### 2.4 版本归组：不要按名字去重

艺人 view 由苹果服务端按「版本组」归好，一个组只出一张。同一个艺人的 view 里同时存在
`1989` 与 `1989 (Taylor's Version) [Deluxe]`、`Red` 与 `Red (Taylor's Version)` 这类不同作品，
**按名字归一化会错误合并**。也没有可用的属性键（upc / trackCount / name / releaseDate 全不同），
唯一稳定键是 `other-versions` 关系本身（完全图，1 请求/张，按 albumId 缓存即可）。

### 2.5 艺人单曲的 limit 上限是 20

`/v1/catalog/{sf}/artists/{id}/songs` 的 limit 上限 **20**，宿主默认 30 会吃到 `400 40005`，
UI 会显示成「没有可用的音频资源」。分页要在 API 层夹到 20。

## 3. 动态头图（motionArtist）

### 3.1 请求

```
GET /v1/catalog/{sf}/artists/{id}?extend=editorialArtwork,editorialVideo,hero
```

- `extend=hero` 给打印尺寸的头图（`attributes.hero[0].content[0].artwork`）。
- `extend=editorialVideo` 才会下发动态头像；**单独 `extend=editorialVideo` 就够**，与 `hero` 可叠加。
- 官方 7.0.3 `profiles/ArtistViewModel.java:361` 的完整参数（可照抄）：

```
extend=hero,bornOrFormed,artistBio,isGroup,editorialArtwork,origin
extend[artists]=editorialVideo
extend[albums]=editorialVideo
art[artists:url]=c
views=<各栏目>
limit[artists:view.top-songs]=24
relate[songs]=artists
relate[music-videos]=artists
include[songs]=albums
omit[resource]=autos
include[concerts]=artists,venues
```

### 3.2 返回字段

`data[0].attributes.editorialVideo`：

| 键 | 用途 | 尺寸 |
| --- | --- | --- |
| `motionArtistSquare1x1` | 手机竖屏头图 | previewFrame 3840×3840 |
| `motionArtistWide16x9` | **平板头图** | 3840×2160 |
| `motionArtistFullscreen16x9` | 全屏 | 3840×2160（与 wide 同源） |

每个键的形状：

```json
{
  "motionArtistWide16x9": {
    "previewFrame": {
      "bgColor": "2d8095",
      "textColor1": "020101",
      "textColor2": "020202",
      "textColor3": "1a1e1e",
      "textColor4": "1a1e1f",
      "height": 2160,
      "width": 3840,
      "url": "https://is1-ssl.mzstatic.com/image/thumb/Video211/.../{w}x{h}bb.jpg"
    },
    "video": "https://mvod.itunes.apple.com/itunes-assets/HLSMusic221/v4/.../P1304618472_default.m3u8"
  }
}
```

- `video` 是 **HLS（.m3u8）**，未加密，可直接用 media3 播；仓库里已有 `ui/component/MotionArtwork.kt`
  （静音、循环、首帧后淡入、退后台暂停、离开释放）可直接复用。
- `previewFrame.url` 是首帧静图（模板地址，自行填 `{w}x{h}`），`previewFrame.bgColor` 是背景色。

### 3.3 实测哪些艺人有

| 艺人 | id | 动态头像 |
| --- | --- | --- |
| BTS | 883131348 | ✅ square + wide + fullscreen |
| Billie Eilish | 1065981054 | ✅ |
| NewJeans | 1635469693 | ✅ |
| Dua Lipa | 1031397873 | ✅ |
| Taylor Swift | 159260351 | ❌ 只有静态 |
| Sabrina Carpenter | 390647681 | ❌ |
| Bad Bunny | 1126808565 | ❌ |

所以页面上必须按「有没有 `editorialVideo`」分支，不能假设人人都有。

### 3.4 配色（同一份 artwork 里）

`attributes.artwork` 与 `attributes.editorialVideo[*].previewFrame` 都带一套配色：

- `bgColor`：这张图的底色；Dua Lipa 静态 `835739`（棕）、wide 动态帧 `2d8095`（青）、square 动态帧 `0f6b88`（青）。
- `textColor1..4`：苹果为该图挑的**推荐文字色**，按重要性递减（1 标题 / 2 副标题 / 3 三级信息 / 4 最弱）。
  官方在图上叠字时用它们（artist hero 标题取 `textColor1`）。
- 官方整页取色优先级（`controller/mediaapi/controller/b.java:849-905`）：
  ① `editorialVideo`（手机 square / 平板 wide）的 `previewFrame.bgColor`；
  ② `editorialArtwork`（手机 `vipSquare` / 平板 `centeredFullscreenBackground`）的 `bgColor`；
  ③ `attributes.hero.bgColor`。**不是 `artwork.bgColor`**。
- 两段底色（`la/C1227a.java:16-45`、`p036m7/b.java:56-70`）：头图区用 base，整页底用 adjustedBg
  （亮度 > 0.1 时压到 0.6 倍亮度），中间竖向渐变；`isDark` 阈值 0.43；滚动时切色用 `ValueAnimator.ofArgb` + 250ms。

### 3.5 官方 uber header 的几何参数（供复刻）

- 头图静帧：`ArtistEpoxyController.getUberHeaderArtworkUrl()` 取 `editorialVideo` 的 `previewFrameImageUrl`
  （`SPECIFIC_RECTANGLE` 裁切），没有动态才退回 artist artwork。
- 头图高 520/572dp；折叠高 = 顶栏 + 18 + 96 + 16 + 72。
- 镜像反射（`la/R0.java:33-50`、`la/p2.java:29`）：`mirrorHeightRatio = 3.0`，`mirrorHeight = 3 × artworkHeight`，
  总高 = artwork + mirror = 4×；遮罩在 0/0.4 处全透明（倒影从 40% 才出现）。翻转所在类
  （`ArtistHeaderBackgroundKt$ArtistHeaderArtwork`）在 jadx 产物里缺失，`scaleY=-1` 未出现在已反编译的类里。
- 滚动：视差 0.4、缩放 1.0→1.05 封顶、超过 100dp 后模糊半径 `(offset-100)*100/600`（clamp 0..100px）。
- 层序：背景 brush → 静帧（`PlainTexture`）→ 视频 → 标题/圆形徽章（LOGO = `editorialArtwork.musicContentColorLogoTrimmed`）
  → 底部 legibility 渐变；圆形徽章是独立层，不参与缩放模糊。
- 用户口径（2026-12-08）：**圆形头像只在「平板 + 艺人没有视频头图」时出现**；手机与「平板 + 有视频」都不放圆。

## 4. 手动回归

1. 打开带两种视频的艺人页。切换浮窗和全屏，检查画面比例、顶部导航背景和播放按钮位置。
2. 向上滚动至头图完全消失，再滚回顶部。检查视频续播、底部渐隐和下拉拉伸。
3. 切换到无视频的艺人，检查旧视频已消失，静态布局和收藏、播放操作可用。
4. 检查资料库入口、彩色背景开关和切换前后台时的播放状态。

## 5. 踩过的坑

- **嵌套 Box 里取不到 `BoxWithConstraintsScope.maxWidth`**：编译报 `'val maxWidth: Dp' cannot be called in this
  context with an implicit receiver`，要在外层先 `val coverWidth = maxWidth`。
- **`SourceAlbumInfo` 在快照解析 `SourceContentParser.album()` 里是位置传参**：新字段只能加在数据类末尾，
  否则 `publishedAtMs` 会错位成 `String?`。
- **Coil 的 `AppleArtworkSizeMapper` 会按请求尺寸改写 `{w}x{h}` 地址**：模型里给大图地址不会让列表多花流量。
- **资料库艺人**（`r.…` key）没有目录回退，`/v1/catalog/.../artists/{key}` 是 404；需要在
  `AppleMusicCatalogApi` 里先读 `/v1/me/library/artists/{key}` 取目录孪生。
- **`next` 只带 offset**（栏目 view、其他版本）：不要当 cursor 回放。
