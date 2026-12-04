// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    // :lyrics 用无版本号的 id 引用这个插件，必须在根工程声明到 classpath。
    alias(libs.plugins.kotlin.serialization) apply false
//    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.hilt) apply  false
    alias(libs.plugins.ksp) apply false
}