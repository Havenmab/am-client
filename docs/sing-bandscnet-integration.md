# Band-SCNet 人声分离接入（实时）

目标：在客户端里实时衰减/保留人声（卡拉 OK），模型用 Oppo Band-SCNet（48 kHz、
4096 帧/块、1064 万参数级别、ONNX 约 5 MB），推理走 ONNX Runtime，DSP 前后端走本地库。

参考实现：sing-for-android（GPL-3.0）。我们只取它的 **Band-SCNet 前后端**（bandscnet_dsp.h/cpp，
307 行）与 JNI 契约，不引入它的 MDX-Net / VR / Vi-NNet 分支，也不引入 Xposed 相关代码。

## 1. 分工与数据流

    ExoPlayer 解码 → KaraokeVocalProcessor(Media3 BaseAudioProcessor)
                       ├─ 48 kHz 重采样（模型要求 48k；曲目多为 44.1k）
                       ├─ 4096 帧块 → BandscnetDsp.analyze → 张量 1024×8×4
                       ├─ ONNX Runtime 推理（29 入 / 29 出，含 28 个循环状态）
                       ├─ BandscnetDsp.synthesize → 人声 + 伴奏（各 4096 帧）
                       ├─ 按档位混音：0% 原声 / 100% 纯伴奏（或反向留人声）
                       └─ 输出 PCM → AudioTrack

固有延迟：模型 lookahead 1536 样本（32 ms）+ 块内处理，整体约 40–60 ms，播放场景可接受。

## 2. 代码落点

| 层 | 文件 | 说明 |
| --- | --- | --- |
| native DSP | app/src/main/cpp/sing/bandscnet_dsp.{h,cpp} | 上游原样移植（GPL-3.0），未改动 |
| native JNI | app/src/main/cpp/sing/bandscnet_jni.cpp | 只改 Java 符号名（com.ljyh.mei.sing.BandscnetDsp） |
| FFT | app/src/main/cpp/sing/kissfft/ | kissfft（BSD-3），取 kiss_fft + kiss_fftr 六个文件 |
| 构建 | app/src/main/cpp/CMakeLists.txt | 新目标 bandscnet_dsp，strip + 隐藏符号 |
| Kotlin 桥 | app/src/main/java/com/ljyh/mei/sing/BandscnetDsp.kt | JNI 封装与常量（完成） |
| 推理 | （待做）com.ljyh.mei.sing.BandscnetModel | ONNX Runtime 会话 + 29 张量 ping-pong |
| 处理器 | （待做）com.ljyh.mei.sing.KaraokeVocalProcessor | BaseAudioProcessor，含重采样与混音 |
| 设置 | （待做）PreferenceKeys + 设置页 | 开关、档位、模型导入 |
| 接入 | MusicService 的 DefaultAudioProcessorChain | 等器链里加一格（可旁路） |

## 3. 分阶段

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| S1（本次） | 移植 native DSP + JNI + Kotlin 桥，CI 编译通过 | CI 绿 + 产物含 libbandscnet_dsp.so |
| S2 | BandscnetModel（ONNX Runtime，29 张量）+ 单测（用真模型跑一块静音，校验输出维度/有限值） | 单测过 |
| S3 | KaraokeVocalProcessor + 重采样 + 混音，默认旁路；设置开关与档位 | 真机听感 + CPU 占用 |
| S4 | 模型导入（SAF）与校验（文件名/大小/哈希）、状态持久化 | 用户自助换模型 |
| S5 | 性能与功耗：按机型限流、后台降级、seek/flush 状态重置 | 无爆音、无卡顿 |

## 4. 关键约束

1. **采样率**：模型固定 48 kHz；44.1 kHz 曲目需要重采样（可复用 Media3 的
   SonicAudioProcessor 或自写线性/多相），重采样必须与块边界对齐，否则会周期性爆音。
2. **状态化模型**：28 个循环状态跨块传递；seek、切歌、flush、暂停恢复都要 reset，
   否则会出现"上一首歌的残响"。
3. **旁路成本为零**：未启用/无模型时必须走 passthrough（isActive = false），
   不能因为加了处理器而改变现有播放行为。
4. **体积**：ORT arm64 的 libonnxruntime.so 约 34 MB（压缩后 ~12 MB）；模型 5 MB。
   APK 会明显变大，后续可改为首次使用时下载（与 sing-for-android 相同的策略）。
5. **USB BitPerfect 模式**绕过 DefaultAudioSink 的处理器链：该模式下一律旁路，
   并在设置里说明。

6. **每个 deck 一个处理器实例**。自动混音有两个 ExoPlayer deck，各自的 AudioSink 都会
   把处理器挂进链里；Media3 的 AudioProcessor 内部持有输出缓冲与待处理队列，一个实例被两个
   sink 共用时，一边 configure/flush 会把另一边正在写的 buffer 清掉，播放线程随后拿到的
   ByteBuffer 位置/上限全乱（实测：`newPosition > limit (24064 > 16384)`、`getShort(index, limit=0)`），
   备用 deck 一起播就判失败、自动混音整段失效。实例本身很轻，模型是懒加载的，
   只有开关时才需要预热当前 deck 那个。

## 5. 许可

- bandscnet_dsp.{h,cpp}、JNI 契约来自 sing-for-android（**GPL-3.0**）；本项目是 **AGPL-3.0-only**，
  GPL-3.0 代码可以并入 AGPL-3.0 作品，组合后整体按 AGPL-3.0 分发，需保留版权声明。
- kissfft 为 BSD-3-Clause，保留其文件头。
- 模型权重（band_scnet.onnx）来自上游权重仓库，**不打包进 APK**，由用户导入；
  分发前需确认权重自身的许可条款。
- THIRD_PARTY_NOTICES 需补 sing-for-android 与 kissfft 两条。

## 6. 验证方式

- S1：CI 里 :app:assembleDebug 通过，且 APK 内含 lib/arm64-v8a/libbandscnet_dsp.so；
- S2：单测跑 analyze→synthesize（喂零张量）确认维度、无 NaN、内存不泄漏；
- S3：真机：44.1 kHz 无损曲目开/关对比、seek 后无残响、CPU 占用（目标 < 30% 单核）、
  连续播放 30 分钟无爆音；
- S4：导入错误文件时给出明确错误，不影响播放。