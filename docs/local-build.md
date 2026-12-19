# 在本机构建 release APK

本文是 CI（.github/workflows/release-test.yml）的等价本地流程。CI 跑不动时按这个来。

## 0. 机器要求

| 项 | 要求 |
| --- | --- |
| 磁盘 | 至少 10 GB 空闲（依赖缓存约 2 GB + 构建产物 1–2 GB + 引擎 76 MB） |
| 内存 | 8 GB 起步，16 GB 更稳（R8 压缩 release 很吃内存） |
| JDK | **21**（CI 用的 temurin 21；Gradle 9.6.0 也支持 17） |
| Android SDK | platforms;android-37.1、platforms;android-37.2、build-tools;37.0.0、ndk;27.1.12297006、cmake;3.22.1 |

用 Android Studio 的话：Settings → SDK Manager 勾上上面四个包即可；命令行则用 sdkmanager。

### 0.1 aarch64 Linux 主机

官方 SDK 的 Linux 主机工具只有 x86-64（`aapt2`、NDK 的 clang、SDK 的 CMake 都是）。
在 aarch64 主机上有两条路，2026-12-13 在本机实测可用：

1. **aapt2 用静态 aarch64 版**（[android-sdk-tools](https://github.com/Lzhiyong/android-sdk-tools)
   的 `android-sdk-tools-static-aarch64.zip`，从 AOSP 源码构建、静态链接），加
   `-Pandroid.aapt2FromMavenOverride=<path>/aapt2`。资源链接比模拟快约 3.4 倍（95 s vs 323 s）。
2. **其余 x86 工具用 qemu 透明模拟**：`apt install qemu-user`，加 `amd64` 源装
   `libc6:amd64 libstdc++6:amd64`，再手动注册 binfmt（`/proc/sys/fs/binfmt_misc/register`，
   `P` 标志，interpreter `/usr/bin/qemu-x86_64`）。NDK 的 clang / CMake 就能直接跑。
   注意 `ports.ubuntu.com` 没有 amd64 索引，amd64 源要指向 `archive.ubuntu.com`。

首次全量构建约 35 分钟（全部模拟），换 aapt2 后资源管线 95 s；native 编译是剩余大头。

## 1. 准备仓库

    git clone https://github.com/Havenmab/am-client.git
    cd am-client
    git checkout feat/sing-bandscnet      # 或你想构建的分支

## 2. Glasmio 源码（必须）

gradle.properties 里默认 glasmio.source=true，构建脚本会检查仓库**同级目录**下有没有 Glasmio 源码：

    cd ..
    git clone https://github.com/NEORUAA/Glasmio.git
    cd Glasmio && git checkout 7dcec5a4e0170f0fd78aa5aa8fc0155b735a5c7d && cd ..

（CI 就是检出这个 pinned commit 再放到 ../Glasmio。也可以放到任意位置，用
 -Pglasmio.sourceDir=/绝对路径/Glasmio 指定。）

如果不想拉源码，可以改用 Maven 上的 0.1.6：加 -Pglasmio.source=false。但那样拿不到
gradle/patches 里的动效补丁，外观会和 CI 产物有差异。

## 3. 引擎 native 库（必须）

Apple 的 FairPlay/StoreServices 等 20 个 so 不随仓库分发，首次构建要按 pinned commit 拉取并校验：

    scripts/fetch-cadence-native.sh

脚本会下载 dstdoll/cadence 的固定提交（约 76 MB）到 app/src/main/jniLibs/arm64-v8a，并逐个核对
scripts/cadence-native.sha256。已有本地 cadence 检出的可以用 CADENCE_DIR=/path/to/cadence 复用。

Windows 上请在 Git Bash / WSL 里跑这个脚本。

## 4. SDK 路径

在仓库根目录建 local.properties（不进 git）：

    sdk.dir=C:\\Users\\<你>\\AppData\\Local\\Android\\Sdk

（macOS/Linux 写成 /home/you/Android/Sdk；也可以用环境变量 ANDROID_HOME，但 local.properties 最省事。）

## 5. 签名（三选一）

| 方式 | 做法 | 结果 |
| --- | --- | --- |
| 正式 keystore | 项目根建 .secrets/release-keystore.properties，写 storeFile / storePassword / alias / keyPassword，并把 jks 放进去 | 可用正式签名 |
| 调试签名 | 构建时加 -Pmei.releaseDebugSigned=true | debug key 签名，仅供自用对比 |
| 不签 | 什么都不配 | 产出一个未签名 APK（装不上） |

CI 的四个 secret（AMCLIENT_RELEASE_*）就是把上面第一行那套东西传进去；本地直接用 properties 文件即可。

## 6. 构建

    ./gradlew :app:assembleRelease \
      -Pmei.releaseDebugSigned=true \
      -Pmei.extractNativeLibs=true \
      -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease \
      --no-daemon --build-cache

参数含义：

- -Pmei.extractNativeLibs=true：压缩 native 库（56 MB 版本）；设成 false 回到 95 MB 不压缩版；
- -x lintVital*：和 CI 一样跳过 lintVital（它很慢，且 release 构建不需要它拦）；
- 有正式 keystore 时去掉 -Pmei.releaseDebugSigned=true；
- 第一次构建会下载 Gradle 9.6.0 和全部依赖，约 5–15 分钟（看网速）；
- 只编 arm64-v8a：`settings.gradle.kts` 会把 `android.injected.build.abi=arm64-v8a`
  写进 Glasmio 副本的 `gradle.properties`，否则它会替 arm64-v8a/armeabi-v7a/x86/x86_64
  各跑一遍 CMake（app 自己早就只留 arm64-v8a，是子工程在编全套）。

产物：app/build/outputs/apk/release/app-release.apk

## 7. 安装

    adb install -r app/build/outputs/apk/release/app-release.apk

如果手机上装的是别的签名版本，先 adb uninstall com.havenmab.amclient（会清掉本地数据）。

## 8. 常见问题

| 现象 | 原因/处理 |
| --- | --- |
| "requires Glasmio source at ../Glasmio" | 第 2 步没做，或改用 -Pglasmio.source=false |
| jniLibs 目录为空 / KD 报错 | 第 3 步没跑，或换网重跑（脚本会校验 sha256） |
| OutOfMemoryError / 卡在 R8 | 提高 org.gradle.jvmargs（gradle.properties 里 -Xmx4096m 可改 6g），或加 -Dorg.gradle.workers.max=2 |
| SDK 找不到 platforms;android-37.1 | SDK Manager 里勾选或 sdkmanager 安装（版本号必须一致） |
| release APK 装不上、报签名冲突 | 换 -Pmei.releaseDebugSigned=true，或先卸载旧包 |