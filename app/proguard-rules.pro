# Please add these rules to your existing keep rules in order to suppress warnings.
# This is generated automatically by the Android Gradle plugin.
-dontwarn java.awt.image.BufferedImage
-dontwarn javax.imageio.ImageIO
-dontwarn javax.imageio.stream.ImageInputStream

# If class has fields with `@SerializedName` annotation keep its constructors
-if class * {
  @com.google.gson.annotations.SerializedName <fields>;
}
-keep class <1> {
  <init>(...);
}

-keepclasseswithmembers class * {
  @com.google.gson.annotations.SerializedName <fields>;
}

# 保留所有带有 @SerializedName 注解的字段
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# 保留类的所有构造函数
-keepclassmembers class * {
    <init>(...);
}


-keep class * extends com.google.gson.TypeAdapter {
  <init>();
}
-keep class * implements com.google.gson.TypeAdapterFactory {
  <init>();
}
-keep class * implements com.google.gson.JsonSerializer {
  <init>();
}
-keep class * implements com.google.gson.JsonDeserializer {
  <init>();
}

-if class *
-keepclasseswithmembers,allowshrinking,allowobfuscation class <1> {
  @com.google.gson.annotations.SerializedName <fields>;
}

-if class *
-keepclasseswithmembers class <1> {
  <init>(...);
  @com.google.gson.annotations.SerializedName <fields>;
}

-keep,allowobfuscation,allowshrinking @dagger.hilt.EntryPoint class * { void (); }
-keep,allowobfuscation,allowshrinking @dagger.hilt.android.AndroidEntryPoint class * { <init>(); }
-keep class * extends androidx.room.RoomDatabase { <init> (); }
# Please add these rules to your existing keep rules in order to suppress warnings.
# This is generated automatically by the Android Gradle plugin.
-dontwarn coil3.PlatformContext
-dontwarn java.awt.Graphics2D
-dontwarn java.awt.Image
-dontwarn java.awt.geom.AffineTransform
-dontwarn java.awt.image.ImageObserver
-dontwarn java.awt.image.RenderedImage
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
-dontwarn javax.imageio.ImageWriter
-dontwarn javax.imageio.stream.ImageOutputStream
-dontwarn javax.swing.filechooser.FileFilter

# 保留四大组件、自定义 Application
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keep public class * extends android.app.Application

-keepattributes Signature
-keepattributes Exceptions

# Gson
-keep class com.google.gson.** { *; }
-keep class com.google.gson.stream.** { *; }
-dontwarn com.google.gson.**

# Playback snapshots are restored through Gson reflection. Keep the model fields and
# their generic signatures so R8 cannot erase List element types in release builds.
-keep class com.ljyh.mei.playback.PlaybackSnapshot { *; }
-keep class com.ljyh.mei.playback.PlaybackItemSnapshot { *; }
-keep class com.ljyh.mei.source.core.SourceSettings { *; }
-keep class com.ljyh.mei.source.api.Track { *; }
-keep class com.ljyh.mei.source.api.SourceArtist { *; }
-keep class com.ljyh.mei.source.api.SourceAlbum { *; }
-keep class com.ljyh.mei.playback.PlaybackArtistSnapshot { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}

# 保留枚举和注解类
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepattributes *Annotation*

-keepattributes Signature

# 保持 Log 方法不被移除
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** e(...);
}

# Dagger Hilt 注解相关规则
-keep,allowobfuscation,allowshrinking @dagger.hilt.EntryPoint class * { <init>(); }
-keep,allowobfuscation,allowshrinking @dagger.hilt.android.EarlyEntryPoint class * { <init>(); }
-keep,allowobfuscation,allowshrinking @dagger.hilt.internal.ComponentEntryPoint class * { <init>(); }
-keep,allowobfuscation,allowshrinking @dagger.hilt.internal.GeneratedEntryPoint class * { <init>(); }


# WorkManager 相关规则
-keep,allowshrinking class * extends androidx.work.ListenableWorker { <init>(); }
-keep class androidx.work.WorkerParameters { <init>(); }
-keep,allowshrinking class * extends androidx.work.InputMerger { <init>(); }

# Navigation 相关规则
-keep,allowobfuscation,allowshrinking class * extends androidx.navigation.Navigator { <init>(); }

# AndroidX Startup 相关规则
-keep,allowshrinking class * extends androidx.startup.Initializer { <init>(); }

# OkHttp 相关规则
-keep,allowshrinking class okhttp3.internal.publicsuffix.PublicSuffixDatabase { <init>(); }

# 通用接口保留规则
-keep,allowobfuscation interface *
-keep,allowobfuscation interface * extends *

# Ktor 相关规则
-keep class io.ktor.client.engine.** implements io.ktor.client.HttpClientEngineContainer { <init>(); }

# VersionedParcelable 相关规则
-keep class * implements androidx.versionedparcelable.VersionedParcelable { <init>(); }
-keep public class androidx.versionedparcelable.ParcelImpl { <init>(); }

# AndroidX Annotations 相关规则
-keep,allowobfuscation @interface androidx.annotation.Keep

# Compose 相关规则
-keep,allowshrinking class * extends androidx.compose.ui.node.ModifierNodeElement { <init>(); }

# Android saves Parcelable class names in Activity state across APK updates.
-keepnames class androidx.compose.runtime.ParcelableSnapshotMutableFloatState
-keepnames class androidx.compose.runtime.ParcelableSnapshotMutableIntState
-keepnames class androidx.compose.runtime.ParcelableSnapshotMutableLongState
-keepnames class androidx.compose.runtime.ParcelableSnapshotMutableState
-keepnames class androidx.compose.runtime.snapshots.SnapshotStateList

# These enums are nested in rememberSaveable MutableState via Java serialization.
-keepnames enum com.ljyh.mei.ui.navigation.LibraryPage
-keepnames enum com.ljyh.mei.ui.screen.main.library.LibraryPlaylistFilter

-keepattributes Signature
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepattributes AnnotationDefault,RuntimeVisibleAnnotations


# Preserve SuperLyricApi's cross-process Parcelable and Binder contract.
-keep class com.hchen.superlyricapi.* { *; }
# SuperLyricApi compiles this framework entry point against its compile-only stubs.
-dontwarn android.os.ServiceManager

# --- Cadence engine (app/cadence/backend, see docs/cadence-engine-integration.md) ---
# JNI looks members up by their exact binary names, so R8 must not rename or strip these classes.
-keep class app.cadence.backend.engine.media.NativeDrm { native <methods>; }
-keep class app.cadence.backend.engine.media.NativeWrapper { native <methods>; }
-keep class app.cadence.backend.engine.media.NativeAlac { native <methods>; }
-keep class app.cadence.backend.engine.media.NativeEac3 { native <methods>; }
-keep class app.cadence.backend.real.NativeAuth { native <methods>; }
# The native layer reports events by calling these static methods by name.
-keepclassmembers class app.cadence.backend.engine.media.NativeWrapper {
    public static void onNativeEvent(int, java.lang.String, java.lang.String);
    public static void onNativeNotice(java.lang.String, java.lang.String, java.lang.String, java.lang.String);
    public static void onAppleLog(java.lang.String, java.lang.String);
}
# libandroidappmusic.so is a JavaCPP build: it resolves these classes while it loads.
-keep class org.bytedeco.javacpp.** { *; }
-dontwarn org.bytedeco.**

# ONNX Runtime 的 Java 侧对象由 native 代码按签名反射构造（libonnxruntime4j_jni.so 里
# OrtSession.getInputInfo 会 NewObject(NodeInfo, "<init>(String, ValueInfo)")）。
# R8 一旦裁掉/重命名这些构造函数，ART 会在 native 帧里直接 abort：
#   Abort message: 'No pending exception expected: java.lang.NoSuchMethodError:
#     no non-static method "Lai/onnxruntime/NodeInfo;.<init>(Ljava/lang/String;Lai/onnxruntime/ValueInfo;)V"'
# 实测 release 点"唱歌"必崩（模型加载时读 inputInfo），所以整个包都保留。
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
