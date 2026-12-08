# am-client

Apple Music 风格的 Android 客户端。基于 [MeiloX](https://github.com/MeiloX/MeiloX)（commit `e4ce5daf`）改造，只保留 Apple Music 一个音源；网易云、QQ 等第三方音源及其插件体系全部移除。

## 状态

- 阶段 1：导入 MeiloX 基线，验证构建。已完成。
- 阶段 2：去除非 Apple Music 音源。已完成：网易云、QQ、插件体系、脚本沙箱、跨音源回退、网易专属功能与小组件都已删除。
- 阶段 3：接入 Apple Music 音源。未开始。

目前只有本地音乐可播；首页、发现、搜索的在线内容要等 Apple Music 音源。

## 构建

本机可以本地构建（JDK 21 + Android SDK，见 `local.properties`）：

```bash
./gradlew :app:assembleDebug          # 本地产物：app/build/outputs/apk/debug/
scripts/fetch-cadence-native.sh       # 整首播放引擎的预编译库（首次需要）
```

CI 仍是最终验收：

```bash
scripts/ci.sh build      # 推送 → 等 CI → 下载 debug APK
scripts/ci.sh logs       # 看最近一次失败的关键日志
scripts/ci.sh watch      # 盯某次运行
```

## 约定

- 不打包 Apple 资产（SF Pro、SF Symbols、CoreGlyphs）。
- 不使用第三方音乐服务的私有组件。
- 代码风格见 [docs/CODE_STYLE.md](docs/CODE_STYLE.md)。
- 艺人页与动态头像的接口、逆向参数与复刻步骤见 [docs/artist-page.md](docs/artist-page.md)。
- 专辑页的元信息与栏目接口见 [docs/album-page.md](docs/album-page.md)。

## 许可证

Copyright (C) 2026 Havenmab and contributors.

本项目以 AGPL-3.0-only 发布，见 [LICENSE](LICENSE)。MeiloX 衍生代码同时按 GPL-3.0 提供，见 [licenses/GPL-3.0.txt](licenses/GPL-3.0.txt)。第三方组件见 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES)。

分发 APK 时须按 AGPL 提供完整对应源码，包括 `lyrics/` 的源码与改动说明。

## 目录

- `app/`：单模块应用（沿用 MeiloX 的 `com.ljyh.mei` 包结构）。
- `lyrics/`：LyricKt 歌词组件，见 [lyrics/UPSTREAM.md](lyrics/UPSTREAM.md)。
- `docs/upstream/`：MeiloX 原始 README。
