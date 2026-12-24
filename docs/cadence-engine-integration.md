# Cadence 引擎接入（整首播放的解密后端）

状态：2026-12-06，P0–P4 代码落地并本地 `:app:assembleDebug` 通过；P5 与真机验证待做。
上游 `dstdoll/cadence` @ `63cdde0d682d86605dbe36b958a6d5481ca6af31`（2026-12-02，MIT）。
本文件取代 `agent-notes/full-track-playback.md` 里"等负责人自己实现解密"的假设：解密改由 cadence
的引擎提供，宿主侧接缝（`AppleMusicBackend.prepare` / `accepts`）不变。

## 1. 目标与范围

- 目标：整首播放（不再是 30 秒未加密预览），档位 AAC 256 / ALAC 无损 / Dolby Atmos（E-AC-3）。
- 范围内：把 cadence 的解密后端接进 `:app`，宿主侧只改 `source/apple/` 与播放挂钩。
- 范围外：cadence 的 UI、目录层、下载 UI、歌单、设置页；这些继续用本仓已有实现。

## 2. 决策记录（2026-12-06，用户拍板）

| # | 决定 | 理由 |
|---|---|---|
| 1 | **落位方式**：vendored 进 `:app`（`app/src/main/java/app/cadence/backend/**`），不改 `settings.gradle.kts` | 符合 `apple-music-integration.md` §8.1「同一模块」；JNI 符号写死 `app.cadence.backend.*`，保包名才能用上游预编译 `.so` |
| 2 | **Apple 专有二进制不入库**：`.so` 放 git-ignored 的 `app/src/main/jniLibs/arm64-v8a/`，由 `scripts/fetch-cadence-native.sh` 从 pinned commit 取并逐文件校验 SHA-256 | 本仓是公开 AGPL 仓库，Apple 的 FairPlay/StoreServices 二进制不是我们能再许可的；本仓只分发 MIT 代码 |
| 3 | **档位**：AAC 256 + ALAC + Atmos 都做 | 用户要求；ALAC 要接 `AlacAudioRenderer`/`NativeAlac`，Atmos 要接 `Eac3AudioRenderer`/`NativeEac3` |
| 4 | **账号**：待定（见 §4），默认走原生登录 | WebView 登录拿到的 media-user-token 换不了 FairPlay 密钥 |

## 3. 引擎是什么

两个 Rust 库做全部工作，**FairPlay 的密码学本身仍在 Apple 的二进制里**，cadence 只做参数搬运和容器手术：

```
Kotlin  WrapperKeyClient ─► master.m3u8 / media.m3u8 / 每段的 skd:// keyUri
        NativeWrapper.init(filesDir, ANDROID_ID, dns)      [libcadence-native.so]
        NativeWrapper.kd(adamId, keyUri) -> jlong          └─► Apple: SPC → POST /music/fps → CKC → kd 上下文
        NativeDrm.clearSegment(kd, init, seg)              [libcadence_android_drm.so]
              └─ dlopen + dlsym("core_wrapper_decrypt_sample") ──► Apple NfcRKVnxuKZy04KWbdFu71Ou(ctx, 5, in, out, len)
        NativeDrm.decryptFileWithKdPlanMeta(kds, in, out…) ──► 渐进式 .m4a（ftyp + mdat + moov，faststart）
```

- 容器层是纯 Rust（`cadence-container`）：解析 `enca`/`sinf`/`senc`/`trun`，把 `enca` 改写成 `alac`/`mp4a`/`ec-3`，
  把 `senc/saiz/saio` 改成 `free`，逐子样本（`cbcs`）调用 Apple 的解密函数。**输出长度等于输入长度**。
- 解密产物有两条形态：可寻址的 clear fMP4（流式，需要自定义 `DataSource`）与**普通渐进式 `.m4a`**（下载路径）。
  本仓走后者：`file://` 落地文件，正好命中 `AppleMusicBackend.prepare` 的契约（`NO_STORE` + `file://`）。

依赖闭包（`.so` 之间是 `DT_NEEDED` 硬链接，缺一个都加载失败）：

```
libcadence_android_drm.so ──dlopen──► libcadence-native.so
libcadence-native.so ──► libstoreservicescore.so, libandroidappmusic.so, libmediaplatform.so, libc++_shared.so
libandroidappmusic.so ──► libCoreFP.so, libCoreLSKD.so, libCoreADI.so, libCoreFoundation.so,
                          libdispatch.so, libBlocksRuntime.so, libicu*×3, libcurl.so, libxml2.so,
                          libdaapkit.so, libmedialibrarycore.so, libstdc++.so
```

`libcadence_auth_android.so`（4 MB，SRP/HSA2 无头登录）**与解密无关**，只有走 cadence 自己的无头登录才需要。

## 4. 密钥与账号：为什么现在的登录不够

`NativeWrapper.kd()` 落到 Apple 的 `SVFootHillSessionCtrl::getPersistentKey()`，认证凭据来自 StoreServices
在 `mpl_db` 里的账号会话 + 设备身份（`adi.pb`、`fsi.pdat`、`IC-Info.sids`，由 CoreADI/FairPlay 在原生登录后自建）。
三条证据：

1. 引擎从不读 `MUSIC_TOKEN`：`native/cadence-native-rs/src/core.rs:1138` 只在登录成功后写出；全仓没有读取点。
2. `importSession(mediaUserToken)`（`real/RealAuthService.kt:333`）只写 `sessions/active.json`，供 amp-api 用，不碰引擎。
3. 上游故障排查（`AGENTS.md`）原文：*"`KEY_REJECTED` (`Invalid CKC error`) … the device identity was never
   provisioned … sign out and sign in on the device so StoreServices completes provisioning"*。

因此三条路：

| 方案 | 做法 | 代价 |
|---|---|---|
| **A. 原生登录并存**（默认） | 保留 WebView 登录供 amp-api；另加 Apple ID + 2FA 原生登录（`NativeWrapper.setCredentials/login/submitCode/awaitingCode`）只服务引擎 | 用户要登两次（或引导一次原生登录后复用它的 `MUSIC_TOKEN` 给目录用） |
| B. 全面替换 | 目录与解密都用原生会话 | 要重写 `source/apple/web/` 的登录与凭据链 |
| C. 会话包导入 | 导入 cadence app 导出的 `cadence-session`（含 `mpl_db`） | `identity.rs` 会 retire 别的设备写的 `adi.pb/fsi.pdat`，基本只适合同机重装 |

### 4.1 2FA 的收码通道（2026-12-06 真机实测）

StoreServices 的验证码由 **Apple 决定发到哪**：新设备登录默认推送到受信任设备（用户的 iPhone），
`cadence` 的 `dialog_handler`（`native/cadence-native-rs/src/core.rs:653`）**只应答标题为 "Sign In" 的对话框**
（挑「Use Existing Apple ID」），其它 2FA 对话框一律回空响应，因此 App 内**没有「改用短信/来电」的入口**。
引擎自己的注释确认通道无关：`engine.rs:82` — *"Supply the HSA2 verification code once the trusted-device/SMS
prompt arrives"*，我们只负责把 6 位码交回去。

真机日志（`files/logs/cadence.log`，2026-12-06 13:25–13:28）显示 `showDialog()` → `promptForCredentials()` →
`handleCredentialsResponse()` 走完，随后一次提交得到 `StoreServices rejected the verification code`，
说明链路本身通，失败是码本身（过期/输错）。

想要 App 内选短信，只有两条路：

| 路 | 代价 | 结果 |
|---|---|---|
| 改 `dialog_handler`：抓 Apple 2FA 对话框的标题/按钮，挑「短信/受信任电话」分支 | 需要 Rust 工具链 + NDK 重编 `libcadence-native.so`（本机暂无 cargo），且要先探测 Apple 对话框结构 | 未知，可能 Apple 这个流程根本不提供短信按钮 |
| 用 `NativeAuth`（SRP 路径，`libcadence_auth_android.so` 已随包）的 `request_sms` | 只走 IDMSA：能列受信任号码、发短信、拿 media-user-token | **不 provision StoreServices 设备身份 → 拿不到 FairPlay 密钥**，只能看目录 |

**2026-12-06 探针实测（`patches/cadence-native-dialog-probe.patch`）**：整个登录过程 Apple 只弹一个对话框——
`dialog-probe msg="" buttons=["Use Existing Apple ID", "Create New Apple ID", "Cancel"] title="Sign In"`；
2FA 不走对话框，而是凭据请求里带码（`CredentialsRequest::requiresHSA2VerificationCode()` 为真时，
`core.rs` 把 6 位码拼进密码字符串回给 Apple），码由 Apple 自己发到受信任设备。
`libstoreservicescore.so` 里与 2FA 相关的符号只有 `requiresHSA2VerificationCode`，**没有任何请求短信的 API**。
结论：**App 内无法让 Apple 改用短信**；短信入口只存在于 Apple 自己的网页登录（appleid.apple.com / music.apple.com），
也就是 `WebView` 那条路，而它拿到的 media-user-token 只能走 Widevine（AAC 256），不能换 FairPlay 密钥。

**2026-12-06 结果：把客户端身份对齐官方 App 后，短信到了。** 官方 Music 7.0.3 的 UA 是
`Music/7.0.3 Android/` + `build/1626`（在 `classes3.dex` 里），cadence 报的是 `Music/5.0.2` + `build/7663314`。
把 `native/store-config` 的 `PRODUCT_VERSION`/`BUILD_VERSION` 改成 `7.0.3`/`1626` 后重编 native 库，
再登录时 Apple 虽然文案仍写"已发送至你的设备"，**实际把验证码用短信发到了登记的手机号**，登录随即成功
（`AuthenticateFlow responseType=6` → `mint: music_token obtained (244 chars)`）。补丁见
`patches/cadence-native-client-identity.patch`，脚本见 `scripts/build-cadence-native.sh`。

受信任设备不在手边、又不想改客户端身份时，只剩「网页登录 + Widevine」或等设备回来。

## 5. 落位

| 路径 | 内容 | 进 git |
|---|---|---|
| `app/src/main/java/app/cadence/backend/**`（87 个文件） | 上游 `backend` 模块源码，**原样复制**，保包名 | 是 |
| `app/src/main/java/app/cadence/playback/{AlacAudioRenderer,Eac3AudioRenderer}.kt` | 上游 app 模块的 ALAC / E-AC-3 renderer，原样复制（Android 没有 ALAC 解码器） | 是 |
| `app/src/main/jniLibs/arm64-v8a/*.so`（21 个，约 71 MB） | Apple 专有二进制 + cadence 的 2 个 Rust 库 | **否**（`.gitignore`） |
| `scripts/fetch-cadence-native.sh` | 从 pinned commit（或 `CADENCE_DIR` 本地检出）取 `.so` 并校验哈希；`--check` 只验证 | 是 |
| `scripts/cadence-native.sha256` | 21 个文件的 SHA-256 清单 | 是 |

构建改动（`app/build.gradle.kts`）：

- `cadenceEngineStaged`：`src/main/jniLibs/arm64-v8a/libcadence-native.so` 存在时为 true。
  只在 staged 时切换 `jniLibs.useLegacyPackaging = false`（见 §6）并加 `org.bytedeco:javacpp:1.5.11`，
  没 stage 的检出仍按原样构建。
- 常开依赖：`kotlinx-serialization-json`（vendored 模型用 `@Serializable`）、`androidx.documentfile`（发布步骤用 SAF）。
- `app/proguard-rules.pro`：5 个 JNI 类的 `native` 方法、3 个 native 回调、`org.bytedeco.javacpp.**` 的 keep。

## 6. 构建与打包的坑

| 项 | 要求 | 说明 |
|---|---|---|
| ABI | 只有 `arm64-v8a` | 上游只发 arm64；本仓 `abiFilters` 已是 arm64-v8a |
| `useLegacyPackaging` | staged 时改为 `false` | 上游默认把 `.so` 不压缩打进 APK（`extractNativeLibs=false`），并注明"从 APK 内加载会改变 CKC/GetPersistentKey 观察到的库路径，KD 就死在这里"；本仓原为 `true`（安装期解压），两条路需要在真机各验一次，先按上游默认。实测：staged 后 debug APK 从 64 MB 涨到 **140 MB**（28 个 `.so`，76.5 MB 全部 stored） |
| JavaCPP | 需要 `org.bytedeco:javacpp:1.5.11` 的类 | `libandroidappmusic.so` 是 JavaCPP 构建，加载时解析 `org.bytedeco.javacpp.*`，缺类会留下致命的 pending exception |
| `libc++_shared.so` | 必须在 `libcadence-native.so` 的 `NEEDED` 里 | 上游构建脚本会校验；我们只消费预编译产物 |
| 16 KB 页设备 | **已知限制**，见 §6.1 | Apple 的 blobs 里 6 个 `p_align = 4096`；设备以 16 KB 页启动时这些库 `dlopen` 会失败。无法重链接 |
| minSdk | 29（本仓 31） | 本仓更高，无冲突 |
| 线程 | `init` 必须在一条 join 过的专用线程里跑 | StoreServices/DeviceGUID 会捕获该线程状态；KD 之后可在任意 worker 跑 |
| DNS | `init(baseDir, ANDROID_ID, dnsServers)`，网络切换后 `setDnsServers` | 引擎设 `ANDROID_DNS_MODE=local`，由它自己解析 Apple 域名 |
| CI | `build.yml` / `release-test.yml` 里已加 `scripts/fetch-cadence-native.sh` 一步 | 没有 staged `.so` 时 `useLegacyPackaging`/javacpp 走另一条分支，引擎不会被触发 |

### 6.1 16 KB 页对齐实测（2026-12-06，真机 Redmi 25053RP5CC / Android 17）

装 debug 包后系统弹出「Android 应用兼容性 → 此应用不符合 16 KB 对齐要求」，点名 5 个库。实测数据：

| `p_align` | 库 | 判定 |
|---|---|---|
| `0x1000`（4 KB） | `libandroidappmusic.so`、`libCoreFP.so`、`libCoreLSKD.so`、`libCoreADI.so`、`libc++_shared.so`、`libstdc++.so` | **真违规**：`p_align < 16384` |
| `0x10000`（64 KB） | `libmediaplatform.so`、`libdaapkit.so`、`libBlocksRuntime.so`、`libicudata_sv_apple.so` 被对话框点名（「未知错误」）；`libCoreFoundation.so`/`libcurl.so`/`libdispatch.so`/`libicu*`/`libmedialibrarycore.so`/`libstoreservicescore.so`/`libxml2.so` 未被点名 | 按标准判据：`libicudata_sv_apple.so` 的 LOAD `p_offset`/`p_vaddr` 在 16 KB 下不同余；其余几个量到对齐合规，疑为检查器兜底文案 |
| `0x4000`（16 KB） | `libcadence-native.so`、`libcadence_android_drm.so`、`libcadence_auth_android.so`，以及本仓自己的 `native_audio_output`/`oboe`/`glasmio_liquid_menu_sdf`/`androidx.graphics.path`/`renderscript-toolkit` | 合规 |

> 注：本仓原 BeatNet 原生库（`beatnet_native`）已于 2026-12-24 随 BeatNet 模型移除，不再打包；当前 CMake 仅构建 `native_audio_output` 与 `bandscnet_dsp`，见 `docs/automix-core-integration.md` 第 13 节。

设备本身：`ro.boot.hardware.cpu.pagesize = 4096`、`ro.product.cpu.pagesize.max = 16384`，即**当前 4 KB 页，硬件支持 16 KB**。
所以现在这些库能正常加载，弹窗只是 debuggable 包的预警；一旦设备以 16 KB 页启动，引擎会整体不可用。

对策（待定，改不了 Apple 的二进制）：

1. 运行期读 `getconf PAGE_SIZE`/`Build.SUPPORTED_64_BIT_ABIS` 之外的页大小信号，16 KB 时禁用引擎并显示明确文案；
2. 只支持 4 KB 页设备（文档写明）；
3. 向上游反馈，等其换一份 16 KB 对齐的 Apple blob（上游同为这批二进制，短期内不现实）。

同时记录另一处观察：装包后首页显示「请先登录此音源 / 配置音源」，这是预期——原生登录替换了 WebView 登录，未登录时 provider 状态就是 `NEEDS_CONFIGURATION`。

### 6.2 本地重编 `libcadence-native.so`（2026-12-06）

为了探测 Apple 的登录对话框，`libcadence-native.so` 改为**本地重编**：补丁在 `patches/`，
脚本是 `scripts/build-cadence-native.sh`（Rust + `aarch64-linux-android` target + NDK；Windows 上要用
`stable-x86_64-pc-windows-gnu` host，MSVC host 没有链接器）。构建产物覆盖到 git-ignored 的
`app/src/main/jniLibs/arm64-v8a/`，并写 `local-native-build.txt` 记录来源、补丁与哈希；
`scripts/fetch-cadence-native.sh` 看到这个标记就**不再用上游预编译库覆盖它**（其余 20 个 Apple 库照旧校验哈希）。

实测构建：首次 48 秒，改一行后 5–6 秒，产物 `NEEDED` 与上游一致（含 `libc++_shared.so`），SONAME 正确。


### 6.3 压缩体积：`-Pmei.extractNativeLibs` 开关（2026-12-09）

staged 的 28 个 `.so` 共 76.5 MB，现在按上游默认 **不压缩**（`useLegacyPackaging=false`，包里全是 `Stored`），
占了 release 包 95 MB 的 80%。实测把它们 deflate（gzip -9）：76.5 MB → 36.1 MB，**整体约省 40 MB**
（release 95 MB → 56 MB）。另外查过：28 个库里都没有 `.symtab`/`.debug_*`，strip 省不出东西。

开关：

- `-Pmei.extractNativeLibs=true` → `useLegacyPackaging = true`（压缩进包、安装时解压）；
- 不传该属性 → 保持原行为（staged 时 `false`）；
- 只影响 APK 体积，装机后的占用基本不变（解压出来的库仍在应用目录）。

CI：`release-test.yml` 加了 `workflow_dispatch` 输入 `extract_native_libs`，
命令行用 `scripts/ci.sh release --compressed`；发布资产会多一个 `am-client-release-test-c.apk` 以便对照。

**风险**：上游注明「从 APK 内加载会改变 CKC/GetPersistentKey 观察到的库路径」，所以压缩版必须真机验：
① 能正常播加密曲目（KD 成功）；② Atmos/ALAC 正常；③ 冷启动/切换网络后仍能播。
验过就可以把默认切到压缩版。

### 6.4 发布签名（2026-12-09）

keystore 已生成：`CN=am-client, OU=Android, O=Havenmab, L=Shanghai, ST=Shanghai, C=CN`，RSA 4096，有效期到 2054-04-26，
SHA256 指纹 `83:58:2E:D1:75:5D:DE:38:0C:CC:FF:96:B1:84:01:0F:AD:A8:68:45:CF:39:27:06:94:30:0F:A9:53:06:62:AF`。

- 私钥与口令只在本地 `.secrets/`（`am-client-release.jks` + `release-keystore.properties`），两者都被 git 忽略；
  **必须自行备份**，丢了就没法给已发布的包做升级签名。
- 构建依次找签名材料：gradle 属性（`-Pmei.releaseStoreFile` 等）→ 环境变量（`MEI_RELEASE_*`）→
  `.secrets/release-keystore.properties`。有材料就用 release 签名；没有则退回 `-Pmei.releaseDebugSigned` 的
  debug 签名（仅供体积/性能对比）；都没有则不签名。
- CI：`release-test.yml` 有「从 `AMCLIENT_RELEASE_KEYSTORE_B64` secret 解出 keystore」的步骤，口令走
  `AMCLIENT_RELEASE_STORE_PASSWORD` / `AMCLIENT_RELEASE_KEY_ALIAS` / `AMCLIENT_RELEASE_KEY_PASSWORD`。
  **这四个 secret 还没建**（当前 token 没有 Secrets 权限），所以 CI 现在仍出 debug 签名包。
- secret 建好之前，用 `scripts/sign-release.sh <apk> [-o out.apk]` 给 CI 产物补签名
  （内部 uber-apk-signer 1.3.0，v1+v2+v3，允许重签）。

## 7. 宿主侧接线

按 `agent-notes/full-track-playback.md` 的契约，只动 `source/apple/` 与播放挂钩：

| 位置 | 改动 |
|---|---|
| `di/SourceModule.kt` 的 `provideAppleMusicBackend` | 换成覆盖 `prepare`/`availableQualities`/`accepts` 的实现：目录继续委托 `WebAppleMusicBackend`，播放走引擎 |
| `AppleMusicBackend.prepare` | 长耗时：amp-api 取 `extendedAssetUrls.enhancedHls` → `WrapperKeyClient` 选变体 → `HlsDownloader` 下载 → `KeyPlan` → `KdResolver` → `NativeDrm.decryptFileWithKdPlanMeta` 解密成 `.m4a` 落 `cacheDir/apple-playback/` → 返回 `AudioResource(file://…, NO_STORE)`，`onProgress` 上报。实现在 `source/apple/engine/CadencePlayback.kt` |
| `availableQualities` | 按用户选择报 `exhigh`（AAC 256）/ `lossless`（ALAC）/ `dolby`（Atmos） |
| `accepts` | 只认自己产出的那个沙箱目录下的 `file://` |
| `AppleMusicProvider.resolve` | 去掉内联 `prepare` 回退（12 秒超时路径上不许下载），只读就绪表；命中不了就先**等最多 8 秒**（每 100 ms 轮询就绪表），仍没有再抛 `UNAVAILABLE`。等的是 `MusicService` 已经启动的那份下载，本方法自己不做 IO |
| 播放挂钩 | `MusicService.onMediaItemTransition` → `startFullTrackPreparation`：曲目成为当前项时启动 `preparePlayback`（单飞，切换时取消上一份）；准备完成后若播放器仍停在该曲且有错误，重建数据源自愈。预取下一首、`discardPrepared` 未做（P5） |
| `MusicService.createDataSourceFactory()` | 不需要改：落地文件走已有的 `file://` 分支（`.setKey(null)`） |
| 渲染器 | ALAC 走 `AlacAudioRenderer` + `NativeAlac`（Android 无 ALAC 解码器）；Atmos 走 `Eac3AudioRenderer` + `NativeEac3`，在 `createRenderersFactory()` 里注册 |
| 沙箱缓存 | 配额 + LRU + 登出清理（新文件），登出钩子挂在 `AppleMusicProvider.syncSession` 清就绪表处 |

## 8. 分阶段

| 阶段 | 内容 | 验收 | 状态 |
|---|---|---|---|
| P0 | 落位与构建管线（本节 §5、§6）：vendored 源码、fetch 脚本、依赖、proguard、文档 | 无 staged `.so` 时 CI 绿；`fetch --check` 通过 | 已落地（本地构建通过） |
| P1 | 原生登录：Apple ID + 2FA，`initNative` 只跑一次，登录后 `MUSIC_TOKEN`/`STOREFRONT_ID` 可读 | 真机登录成功，`Provisioning.snapshot` 六个文件齐全 | 代码落地，待真机 |
| P2 | AAC 256 整首：`prepare` → 解密 → 落 `.m4a` → ExoPlayer 播；`resolve` 只读就绪表；预取与取消 | 真机点播整首、后台播放、杀进程后续播 | 代码落地（预取下一首/取消待补），待真机 |
| P3 | ALAC 无损：`AlacAudioRenderer` + `NativeAlac` 注册，档位上报 | 无损可播，采样率/位深正确 | 代码落地，待真机 |
| P4 | Atmos：`Eac3AudioRenderer` + `NativeEac3`，`HlsVariants` 选 `ec-3` 变体 | Atmos 音轨可播（设备支持时） | 代码落地，待真机 |
| P5 | 沙箱缓存配额/LRU/登出清理、失败降级 UI、预取下一首、单测 | CI 绿 + 真机回归 | 未做 |

## 8.1 2026-12-06 真机验证记录（Redmi 25053RP5CC / Android 17）

登录：`auth: credentials set` → `dialog-probe ... title="Sign In"` → `2FA code submitted`（短信码）→
`AuthenticateFlow responseType=6 (signed in)` → `mint: apiToken ok` → `minted music_token (244 chars)`。
设备上出现 `MUSIC_TOKEN`(244 字符)、`mpl_db/{accounts,cookies,httpcache}.sqlitedb`、`adi.pb`、`fairplay_f1`。

整首播放（AAC 256）：`resolved <id> -> aac` → `Kd: exchange` 预取 key（adamId 0，`P000000000/s1/e1`）与正式 key
（`p1237319133/c22`）→ `_decryptContextWithCkcKey() successfully created a decryptContext` →
`cadence-timing: parse_ms=678 … samples=9614 bytes=7140517` → `landed <id>_exhigh.m4a (7179587 bytes, aac)` →
`AudioTrack: start … maxAmplitude 19440`（蓝牙 A2DP 出声）。
注：`decrypt_ms=0` 是正常的——`workers=1` 时逐片段解密计入 `parse_ms`（`cadence-android-drm/src/lib.rs:367-376`）。

验证途中修掉的两个坑：

1. **`enhancedHls` 拿不到**：`/v1/catalog/{sf}/songs/{id}` 必须带 `extend=extendedAssetUrls`，否则 `attributes.extendedAssetUrls`
   根本不出现，表现为"Track has no encrypted HLS asset"（`CadencePlayback.catalogAttributes`）。
2. **首个 resolve 超时**：`resolve` 里的等待 × 质量回退链会撑爆 `PlaybackResolver` 的 12 秒；等待压到 3 秒，
   真正兜底交给"准备完成后重建数据源"的自愈逻辑（`MusicService.startFullTrackPreparation`）。

### 8.2 2026-12-06 音频栈故障（audioserver 反复 abort）

真机上点击播放会连跳数首、最后卡住；日志里 `MediaUriProvider` 报 `No playable full source is available`，
随后系统侧 `IAudioFlinger::createTrack` 超时、`audioserver` SIGABRT（`TimeCheck timeout`），
`AudioSystem-JNI: Command failed ... -32` + `DecoderAudioRenderer: Audio sink error`，
ExoPlayer 报 `StuckPlayerException: no progress for 10000 ms`（`resourceScheme=mei-apple-stream`）。

分两件事处理：

1. **连跳**（我们的问题）：`resolve` 命不中就立刻抛 `UNAVAILABLE`，而宿主对 `SourceException` 有
   "跳过不可用曲目"策略 → 跳一首、下一首的准备还没跑完就又失败 → 连环跳。改为：`resolve` 无条件等
   最多 10 秒（流式准备是亚秒级），并且在数据源发起 resolve **之前**先启动准备
   （`MusicService.createDataSourceFactory` → `prepareFullTrack(mediaId)`）。
2. **audioserver abort**（设备/音频栈）：崩溃从 14:32:15 就开始（含
   `IAudioPolicyService::setDeviceConnectionState` 超时 = 蓝牙路由切换），早于我们的流式播放；
   卡住点始终是厂商 HAL 的 `StreamOutHalAidl::sendCommand_start`。可疑触发之一是无损档的
   **48 kHz/24-bit ALAC 进 44.1 kHz/16-bit 的 A2DP 链路**（`Port` 只声明 44100/INT_16）。
   防御性改动：有蓝牙输出时向 Apple 请求 **16-bit/44.1 kHz** 的 rendition（`WrapperKeyClient.resolve`
   的 `preferredBitDepth`/`maxSampleRate`），并让 `AlacAudioRenderer` **恒定输出 16-bit PCM**
   （不再走 float）。根治仍待用官方 App / 扬声器对照确认是设备 HAL 还是我们触发。

### 8.3 2026-12-06 所有歌曲都无法播放的真正原因：libc++ 版本冲突

症状：任何歌都报

```
ERROR_CODE_AUDIO_TRACK_INIT_FAILED ... AudioTrack init failed
  -> NoClassDefFoundError: com.ljyh.mei.playback.NativeAudioBridge
   -> UnsatisfiedLinkError: dlopen failed: cannot locate symbol
      "_ZTTNSt6__ndk118basic_stringstreamIcNS_11char_traitsIcEENS_9allocatorIcEEEE"
```

根因：cadence 的 `jniLibs` 里带了一份 **Apple 2019 年构建的 `libc++_shared.so`**（912 KB），打进 APK 后成为整个进程唯一的 libc++。
本仓自己的 `libnative_audio_output.so` 与 `liboboe.so` 都是 NDK r27 编译的（当时还包括已移除的 BeatNet 原生库），`NEEDED libc++_shared.so`，
需要新版 libc++ 才有的符号（如 `basic_stringstream` 的 vtable）——老库里没有（`strings` 计数：Apple 版 0 个，NDK r27 版 23 个）。
于是音频输出 provider 初始化失败，**所有音源（含本地文件）都放不出声**。

修复：把 `app/src/main/jniLibs/arm64-v8a/libc++_shared.so` 换成 NDK 工具链自带的版本
（`$NDK/toolchains/llvm/prebuilt/<host>/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so`），
并用 `local-libcxx.txt` 标记，避免 `scripts/fetch-cadence-native.sh` 覆盖回 Apple 那份。
实测 Apple 的 `libcadence-native.so` / `libcadence_android_drm.so` 在新的 libc++ 下照常加载
（`[NATIVE-LOAD] … ok`），两边因此可以共存。

### 8.4 2026-12-06 音频轨 2 秒缓冲把 audioserver 拖死

现象：`AudioTrack: set() ... sampleRate 44100, format 0x1, channelMask 0x3, frameCount 88200`
——44100 Hz 下 **88200 帧 = 2.0 秒**的 PCM 缓冲；随后 `IAudioFlinger::createTrack` 卡 5 秒、
audioserver 被 `TimeCheck` 看门狗 SIGABRT，播放器报 `AudioTrack init failed` / `Audio sink error`
（`AudioSystem-JNI: Command failed ... -32`）→ `StuckPlayerException`。

根因：media3 的 `DefaultAudioTrackBufferSizeProvider` 默认把 HAL 报的 `getMinBufferSize` **乘 4**
（`pcmBufferMultiplicationFactor`），而这台设备的 HAL 报的 min buffer 本身就大，四倍后成了 2 秒；
厂商 HAL 在创建这么大的轨时卡住，触发 audioserver 的 5 秒 `TimeCheck`。

修复：在 `MusicService` 的 `DefaultAudioSink.Builder` 上挂
`DefaultAudioTrackBufferSizeProvider.Builder().setPcmBufferMultiplicationFactor(1).build()`
（缓冲降到约 500 ms）。顺带说明：同一个进程里 Apple 的库要 2019 年 libc++、本仓自己的 NDK 库要新版 libc++，
按 §8.3 换成 NDK 自带 libc++ 后两边都正常；FairPlay 换 key 依赖它，日志里 `key c23 ready in 1374ms` 即证。

## 9. 风险

1. **法务**：Apple 的 FairPlay 绕过与专有二进制再分发，与 Apple 开发者协议/DMCA 规避条款冲突；本仓不提交这些二进制，
   但打出来的 APK 必然包含它们。分发决策由项目负责人承担。
2. **不可维护的上游**：Apple 二进制不可重链接（16 KB 页、签名、版本），上游更新若换 `.so`，只能整体替换 + 重新验证。
3. **JNI 包名锁死**：只要用上游预编译库，`app.cadence.backend.engine.media.*` 的类名就不能改。
4. **验证条件**：本机现在可以跑 Gradle（`./gradlew :app:assembleDebug` 通过），但没有连着的真机，登录/解密/播放只能上真机验；`app/src/test` 在本分支上本来就编译不过（`SearchRepositoryTest`/`SourceResolutionTest`/`VersionUpdateCheckerTest` 引用已删除的网易符号），所以单测暂时不能作为回归门槛。
5. **凭据落盘**：`mpl_db` 等同账号 cookie，`MUSIC_TOKEN`/`amp.json` 上游用 AES-256-GCM 封装（`SecretFiles`），
   本仓接入时不要把这两个文件写进日志、备份或崩溃上报。

## 10. 未决

1. ~~账号方案~~ **已定 B（全面替换）**：WebView 登录已删除（`AppleMusicLoginActivity`、`WebAppleMusicSession` 一并移除），
   登录/退出由设置页的 `AppleMusicAccountScreen` + `NativeAppleMusicSession` 承担，凭据仍写进 `AppleMusicCredentials`，
   目录侧 `AppleMusicHttp`/amp-api 不用改。
2. `useLegacyPackaging` 到底取 `false`（上游默认）还是 `true`（本仓原设置）——要真机各验一次 KD 是否可用。
3. 落地文件目录与配额归属：当前落在 `cacheDir/apple-playback`，配额/LRU/登出清理还没做（P5）。
4. 首次点播的容忍度：下载+解密通常超过 `resolve` 的 8 秒等待，第一次点播可能报一次错、随后自愈；要不要把 Apple 的解析超时单独放宽由负责人定。
4. 上游跟踪策略：跟 `main` 还是钉 commit（当前钉 commit）。
