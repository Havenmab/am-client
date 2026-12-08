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

## 4. 踩坑

- **`SongListDetailPage` 的参数顺序**：`aboveTracks` 必须放在 `content` 之前。`content` 是尾部 lambda，
  新参数加在它后面会让调用点的 lambda 绑到新参数上，编译报「No value passed for parameter 'content'」。
- **`albumCaption` 改成 `@Composable`**：「其他版本」卡片要显示曲目数（`stringResource`）。

