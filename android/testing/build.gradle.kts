plugins {
    id("com.android.library")
}

// 只给各模块的 JVM 单测用（testImplementation），不进 APK：
// XmlTexts —— 没有 Android 资源系统时直接读各模块的 strings.xml，让 tx() 在单测里也能出文字。
android {
    namespace = "com.ywr.waypoint.testing"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:base"))
}
