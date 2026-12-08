plugins {
    id("com.android.library")
}

// D7：纯 Kotlin 的 RFB（VNC）客户端。不依赖任何 Android API，也不引第三方 VNC 库 / so；
// 唯一要平台帮忙的是 Tight 的 JPEG/PNG 子编码，由调用方注入 [ImageDecoder]。
android {
    namespace = "com.ywr.waypoint.core.vnc"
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
    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
