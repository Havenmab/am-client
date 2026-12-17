@file:Suppress("UnstableApiUsage")

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Properties
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
//    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)

}

abstract class SourceBuildMetadata : ValueSource<String, SourceBuildMetadata.Parameters> {
    interface Parameters : ValueSourceParameters {
        val sourceDirectory: DirectoryProperty
    }

    @get:Inject
    abstract val execOperations: ExecOperations

    override fun obtain(): String {
        val sourceDirectory = parameters.sourceDirectory.get().asFile
        fun git(vararg arguments: String): String? = runCatching {
            val output = ByteArrayOutputStream()
            val result = execOperations.exec {
                workingDir(sourceDirectory)
                commandLine(listOf("git") + arguments)
                environment.keys.removeAll { it.startsWith("GIT_") }
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
            output.toString(Charsets.UTF_8.name()).trim().takeIf { result.exitValue == 0 }
        }.getOrNull()

        // Archives nested in another checkout must not inherit that checkout's identity.
        val isSourceCheckout = git("rev-parse", "--show-toplevel")?.let { checkoutPath ->
            runCatching { File(checkoutPath).canonicalFile == sourceDirectory.canonicalFile }
                .getOrDefault(false)
        } ?: false
        val commitSha = if (isSourceCheckout) git("rev-parse", "HEAD").orEmpty() else ""
        val commitEpoch = if (commitSha.isNotEmpty()) {
            git("show", "-s", "--format=%ct", "HEAD")?.toLongOrNull()?.takeIf { it > 0 }
        } else null
        val sourceDirty = if (commitSha.isNotEmpty()) {
            git("status", "--porcelain=v1", "--untracked-files=normal")?.isNotEmpty() ?: true
        } else true
        val buildNumber = commitEpoch ?: (System.currentTimeMillis() / 1_000).coerceAtLeast(1)
        return "$buildNumber\n$commitSha\n$sourceDirty"
    }
}

val sourceBuildMetadata = providers.of(SourceBuildMetadata::class) {
    parameters.sourceDirectory.set(rootProject.layout.projectDirectory)
}.get().lines()
val buildNumber = sourceBuildMetadata[0].toLong()
val buildCommitSha = sourceBuildMetadata[1].ifBlank {
    providers.gradleProperty("mei.buildCommitSha").orElse("").get().trim()
}.takeIf { it.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) }.orEmpty().lowercase()
val buildSourceDirty = sourceBuildMetadata[2].toBoolean()
val canonicalRepositories = setOf("MeiloX/MeiloX", "NEORUAA/MeiloX")
val githubRepository = providers.environmentVariable("GITHUB_REPOSITORY").orElse("").get()
val githubWorkflowPath = providers.environmentVariable("GITHUB_WORKFLOW_REF").orElse("").get().substringBefore('@')
val isCanonicalCi = canonicalRepositories.any { repo ->
    githubRepository.equals(repo, ignoreCase = true) &&
        githubWorkflowPath.equals("$repo/.github/workflows/main.yml", ignoreCase = true)
}
val ciRunNumber = if (isCanonicalCi) providers.gradleProperty("mei.ciRunNumber")
    .orElse(providers.environmentVariable("GITHUB_RUN_NUMBER"))
    .orElse("0")
    .get().toLong().also { require(it >= 0) { "CI run number must not be negative." } } else 0L
val ciRunAttempt = if (isCanonicalCi) providers.gradleProperty("mei.ciRunAttempt")
    .orElse(providers.environmentVariable("GITHUB_RUN_ATTEMPT"))
    .orElse(if (ciRunNumber > 0) "1" else "0")
    .get().toInt().also {
        require(if (ciRunNumber > 0) it > 0 else it == 0) { "CI run attempt must match the run number." }
    } else 0

/**
 * The Cadence engine behind full-track playback carries Apple's own StoreServices/FairPlay
 * libraries, which this repository does not redistribute: scripts/fetch-cadence-native.sh stages
 * them into the git-ignored jniLibs directory. The build only switches to the engine's packaging
 * and dependency shape once that directory is populated, so a checkout without it builds as before.
 */
val cadenceEngineMarker = "libcadence-native.so"
val cadenceEngineStaged = layout.projectDirectory.dir("src/main/jniLibs/arm64-v8a")
    .asFile.listFiles().orEmpty().any { it.name == cadenceEngineMarker }

// ── 发布签名 ────────────────────────────────────────────────────────────────
// 本地：.secrets/release-keystore.properties（storeFile/alias/storePassword/keyPassword，已 git-ignore）。
// CI：四个 MEI_RELEASE_* 环境变量，keystore 由 secret 解出来落到 .secrets/。
// 都没有时 release 退回测试签名（-Pmei.releaseDebugSigned）或不签名。
val releaseKeystoreProperties = rootProject.file(".secrets/release-keystore.properties")
    .takeIf { it.isFile }
    ?.let { file ->
        Properties().apply { file.inputStream().use { load(it) } }
    }

fun releaseSigningValue(key: String, envName: String, property: String): String? =
    providers.gradleProperty(property).orNull
        ?: System.getenv(envName)
        ?: releaseKeystoreProperties?.getProperty(key)

val releaseStoreFile = releaseSigningValue("storeFile", "MEI_RELEASE_STORE_FILE", "mei.releaseStoreFile")
    ?.let { rootProject.file(it) }
    ?.takeIf { it.isFile }
val releaseStorePassword =
    releaseSigningValue("storePassword", "MEI_RELEASE_STORE_PASSWORD", "mei.releaseStorePassword")
val releaseKeyAlias = releaseSigningValue("alias", "MEI_RELEASE_KEY_ALIAS", "mei.releaseKeyAlias")
val releaseKeyPassword =
    releaseSigningValue("keyPassword", "MEI_RELEASE_KEY_PASSWORD", "mei.releaseKeyPassword")
val releaseSigningReady = releaseStoreFile != null &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank()

android {
    namespace = "com.ljyh.mei"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "27.1.12297006"
    useLibrary("android.test.mock")
    testBuildType = providers.gradleProperty("mei.instrumentationBuildType").orElse("debug").get()
    sourceSets.named("main") {
        val integration = if (providers.gradleProperty("glasmio.source").orNull == "true") {
            "glasmioSource"
        } else {
            "glasmioMaven"
        }
        kotlin.srcDir("src/$integration/kotlin")
    }
    defaultConfig {
        applicationId = providers.gradleProperty("mei.applicationId")
            .orElse("com.havenmab.amclient")
            .get()
        minSdk = 31
        targetSdk = 37
        versionCode = 18
        versionName = "2.0.0"
        buildConfigField("long", "BUILD_NUMBER", "${buildNumber}L")
        buildConfigField("String", "BUILD_COMMIT_SHA", "\"$buildCommitSha\"")
        buildConfigField("boolean", "BUILD_SOURCE_DIRTY", buildSourceDirty.toString())
        buildConfigField("long", "CI_RUN_NUMBER", "${ciRunNumber}L")
        buildConfigField("int", "CI_RUN_ATTEMPT", ciRunAttempt.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["mei_build_id"] =
            "number=$buildNumber;sha=$buildCommitSha;dirty=$buildSourceDirty;ci=$ciRunNumber.$ciRunAttempt"
        manifestPlaceholders["superlyricapi_version_name"] = "4.0"
        manifestPlaceholders["superlyricapi_version_code"] = "40"
        ndk {
            //noinspection ChromeOsAbiSupport
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 有正式 keystore 就用它；否则按 -Pmei.releaseDebugSigned 用 debug 签名（仅供对比），两者都无则留空。
            signingConfig = when {
                releaseSigningReady -> signingConfigs.getByName("release")
                providers.gradleProperty("mei.releaseDebugSigned").isPresent ->
                    signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21

    }
    buildFeatures {
        buildConfig = true
        compose = true
        prefab = true
    }
    packaging {
        // Direct-distribution APKs prioritize download size. Android extracts these
        // entries at install time instead of mmap'ing them directly from the APK.
        // With the Cadence engine staged, upstream's validated layout wins instead: Apple's
        // StoreServices/FairPlay stack is loaded straight out of the APK, and extracting it
        // changes the library paths its key path observes (docs/cadence-engine-integration.md).
        //
        // -Pmei.extractNativeLibs=true compresses the staged engine into the APK and lets Android
        // extract it at install instead (95 MB -> ~55 MB). Upstream warns Key Delivery observes the
        // library path, so that variant exists only to be verified on a device.
        // 默认压缩（真机已验 KD 正常：加密曲目/Atmos/ALAC 都能播）；-Pmei.extractNativeLibs=false 可回到不压缩。
        val extractNativeLibs = providers.gradleProperty("mei.extractNativeLibs").orNull
        jniLibs.useLegacyPackaging = extractNativeLibs?.toBoolean() ?: true
        // The staged engine set carries the toolchain's libc++_shared.so and the CMake build emits the
        // same library, so the merger sees it twice and fails. One copy is enough.
        jniLibs.pickFirsts += "**/libc++_shared.so"
        dex.useLegacyPackaging = true
    }
}

// Local JVM tests need OkHttp's classpath PSL resource instead of Android assets.
val okhttpJvmForUnitTests = "com.squareup.okhttp3:okhttp-jvm:${libs.versions.loggingInterceptor.get()}"
configurations.matching { it.name.contains("UnitTest") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.squareup.okhttp3:okhttp")).using(module(okhttpJvmForUnitTests))
        substitute(module("com.squareup.okhttp3:okhttp-android")).using(module(okhttpJvmForUnitTests))
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            listOf(
                "-Xopt-in=androidx.media3.common.util.UnstableApi",
                "-Xopt-in=androidx.compose.material3.ExperimentalMaterial3Api",
                "-Xopt-in=androidx.compose.foundation.ExperimentalFoundationApi",
                // 添加其他你需要的 opt-in
            )
        )
    }
}

ksp {
    arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.path)
}

dependencies {
    val glasmioVersion = providers.gradleProperty("glasmio.version").orElse("0.1.6")
    implementation("io.github.neoruaa.glasmio:glasmio-scaffold:${glasmioVersion.get()}")
    implementation("io.github.neoruaa.glasmio:glasmio-preference:${glasmioVersion.get()}")

    // Apple's libandroidappmusic.so is a JavaCPP build and resolves org.bytedeco.javacpp.* while
    // it loads; without those classes the load leaves a fatal pending exception behind.
    if (cadenceEngineStaged) {
        implementation("org.bytedeco:javacpp:1.5.11")
    }

    // Vendored Cadence engine (app/cadence/backend/**, see docs/cadence-engine-integration.md):
    // its models are @Serializable and its publish step writes through SAF documents.
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":automix"))
    implementation(libs.androidx.documentfile)

    implementation(libs.oboe)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material3.android)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.navigation.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.miuix.navigation3.ui.android)
    implementation(libs.miuix.ui.android)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.media3)
    // The featured cards play Apple's moving covers, which are HLS streams.
    implementation(libs.media3.hls)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.annotations)
    implementation(libs.androidx.core.animation)
    implementation(libs.androidx.compose.material3.window.size.class1)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    // Use the public input service instead of removed InputManager reflection on API 37.
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    ksp(libs.hilt.compiler)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.core)
    implementation(libs.coil.gif)
    implementation(libs.coil.network.okhttp)
    implementation(libs.gson)
    implementation(libs.kotlinx.coroutines.guava)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.palette)

    implementation(libs.material.icons.extended)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.jaudiotagger)

    implementation(libs.androidx.foundation)

    implementation(libs.compose.shimmer)

    implementation(libs.material.kolor)
    implementation(libs.kmpalette.core)
    implementation(libs.kmpalette.extensions.network)
    implementation (libs.compose.colorful.sliders)

    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.android)
    implementation(libs.kotlinx.serialization.core)

    implementation(libs.logging.interceptor)
    // implementation(kotlin("reflect"))
    implementation(libs.kotlin.reflect)
    ksp(libs.kotlin.metadata.jvm)


    // 列表拖拽
    implementation(libs.reorderable)

    // 歌词组件
    implementation(project(":lyrics"))
    implementation(libs.provider)
    implementation(libs.superlyricapi)

    // Band-SCNet 推理（唱歌）：仅打包 arm64-v8a，见 abiFilters。
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.0")
    implementation(libs.zoomable)
    implementation(libs.timber)
    implementation(libs.compose.cloudy)
    implementation(libs.shapes)
    implementation(libs.capsule)
}

//kotlin {
//    sourceSets {
//        getByName("main") {
//            dependencies {
//                implementation(kotlin("reflect"))
//            }
//        }
//    }
//}

val verifyNoDexAssets by tasks.registering {
    group = "verification"
    description = "Reject executable dex files in application assets."
    val assets = layout.projectDirectory.dir("src/main/assets")
    // The project currently ships no assets; declare the input only when the directory exists.
    if (assets.asFile.isDirectory) inputs.dir(assets)
    doLast {
        assets.asFile.walkTopDown().filter { it.isFile }.forEach { asset ->
            val header = asset.inputStream().use { it.readNBytes(4) }
            val executable = header.contentEquals(byteArrayOf(100, 101, 120, 10)) ||
                header.contentEquals(byteArrayOf(99, 100, 101, 120))
            check(!asset.extension.equals("dex", ignoreCase = true) && !executable) {
                "Executable dex assets are forbidden: ${asset.relativeTo(assets.asFile)}"
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyNoDexAssets) }
