@file:Suppress("UnstableApiUsage")

pluginManagement {
    repositories {
        // maven { url=uri("https://maven.aliyun.com/repository/public") }
        // maven { url=uri("https://maven.aliyun.com/repository/central") }
        // maven { url=uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://jitpack.io") }
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()

        maven{ url =uri ("https://oss.sonatype.org/content/repositories/snapshots")}
    }

}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // maven { url=uri("https://maven.aliyun.com/repository/public") }
        // maven { url=uri("https://maven.aliyun.com/repository/google") }
        // maven { url=uri("https://maven.aliyun.com/repository/central") }
        mavenLocal()
        gradlePluginPortal()
        google()
        mavenCentral()

        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://oss.sonatype.org/content/repositories/snapshots") }

    }
}

rootProject.name = "music"
include(":app")
include(":lyrics")
include(":automix")

// Local and CI source builds use a sibling checkout; CI provisions its pinned revision.
if (providers.gradleProperty("glasmio.source").orNull == "true") {
    val glasmioDirectory = file(providers.gradleProperty("glasmio.sourceDir").getOrElse("../Glasmio"))
    require(glasmioDirectory.resolve("settings.gradle.kts").isFile) {
        "-Pglasmio.source=true requires Glasmio source at $glasmioDirectory."
    }
    // Apply app-specific adaptations to the generated copy.
    val patches = listOf(
        file("gradle/patches/glasmio-player-menu-motion.patch"),
        file("gradle/patches/glasmio-settings-rows.patch"),
        file("gradle/patches/glasmio-horizontal-toolbar.patch"),
        file("gradle/patches/glasmio-horizontal-accessory.patch"),
    )
    val patchedSource = file(".gradle/glasmio-player-menu/source")
    val sourceStamp = patchedSource.resolveSibling("inputs")
    val excluded = setOf(".git", ".gradle", ".kotlin", ".idea", ".local-research", "build")
    val originals = glasmioDirectory.walkTopDown()
        .onEnter { it == glasmioDirectory || it.name !in excluded }
        .filter { it.isFile && it.name != "local.properties" }
        .toList()
    val stamp = buildString {
        appendLine(glasmioDirectory.canonicalPath)
        patches.forEach { appendLine(it.readText()) }
        for (original in originals.sortedBy { it.path }) {
            appendLine("${original.relativeTo(glasmioDirectory)}:${original.length()}:${original.lastModified()}")
        }
    }
    if (!patchedSource.resolve("settings.gradle.kts").isFile ||
        !sourceStamp.isFile || sourceStamp.readText() != stamp
    ) {
        sourceStamp.delete()
        check(patchedSource.deleteRecursively()) { "Could not reset the patched Glasmio source." }
        for (original in originals) {
            original.copyTo(patchedSource.resolve(original.relativeTo(glasmioDirectory)))
        }
        providers.exec {
            workingDir(rootDir)
            commandLine(
                listOf("git", "apply", "--whitespace=nowarn",
                    "--directory=${patchedSource.relativeTo(rootDir).invariantSeparatorsPath}") +
                    patches.map { it.absolutePath },
            )
        }.result.get()
        sourceStamp.writeText(stamp)
    }
    val sdkProperties = glasmioDirectory.resolve("local.properties").takeIf { it.isFile }
        ?: file("local.properties")
    val generatedSdkProperties = patchedSource.resolve("local.properties")
    if (sdkProperties.isFile && (!generatedSdkProperties.isFile ||
        generatedSdkProperties.readText() != sdkProperties.readText())
    ) {
        sdkProperties.copyTo(generatedSdkProperties, overwrite = true)
    }
    // 本项目只分发 arm64-v8a。Glasmio 的各子工程默认给四个 ABI 各编一遍 native，
    // 给这份副本钉死 ABI，本地和 CI 都省掉四分之三的原生编译。
    val abiProperties = patchedSource.resolve("gradle.properties")
    val abiProperty = "android.injected.build.abi=arm64-v8a"
    val abiText = if (abiProperties.isFile) abiProperties.readText() else ""
    if (abiText.lineSequence().none { it.trim() == abiProperty }) {
        val separator = if (abiText.isEmpty() || abiText.endsWith("\n")) "" else "\n"
        abiProperties.appendText(separator + abiProperty + "\n")
    }
    includeBuild(patchedSource) {
        name = "glasmio-player-menu"
    }
}
