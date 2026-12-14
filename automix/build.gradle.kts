plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// cupertino-mix 的决策层（iOS 27.2.1 AutoMix 逆向）：纯 Kotlin/数据层，不含 Android API 与音频 IO。
// 样式表（TransitionStyles.json）由宿主 app 放到 assets/automix/ 并传给 StyleCatalog.load()。
android {
    namespace = "dev.amautomix.automix"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
