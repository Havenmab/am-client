# am-client

Apple Music 风格的 Android 客户端，从零编写。第一阶段是界面骨架加本地播放，流媒体（MusicKit）留到第二阶段。

## 状态

- 阶段 0：工程骨架（模块、构建、CI）。
- 许可证：AGPL-3.0-only。

## 模块

| 模块 | 职责 |
| --- | --- |
| `:app` | 入口、导航、页面 |
| `:core` | 纯 JVM：领域模型、音源与播放后端接口、歌词解析 |
| `:data` | Room、DataStore、本地音乐扫描 |
| `:player` | Media3 播放后端与媒体会话 |
| `:design` | 设计 token、玻璃组件 |
| `:lyrics` | LyricKt 歌词组件，从上游 vendored，见 [lyrics/UPSTREAM.md](lyrics/UPSTREAM.md) |

## 构建

本机（1.8 GiB 内存）跑不动 Gradle，构建一律走 GitHub Actions：

```bash
scripts/ci.sh build      # 推送 → 等 CI → 下载 debug APK
scripts/ci.sh logs       # 看最近一次失败的关键日志
scripts/ci.sh watch      # 盯某次运行
```

## 约定

- 不打包 Apple 资产（SF Pro、SF Symbols、CoreGlyphs）。
- 不使用第三方音乐服务的私有组件。
- MeiloX 只作设计参考。

## 许可证

Copyright (C) 2026 Havenmab and contributors.

本项目以 AGPL-3.0-only 发布，见 [LICENSE](LICENSE)。第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

分发 APK 时须按 AGPL 提供完整对应源码，包括 `lyrics/` 的源码与改动说明。
