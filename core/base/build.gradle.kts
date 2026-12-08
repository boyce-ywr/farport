plugins {
    id("com.android.library")
}

// 所有模块共用的地基（M4）：界面文字的统一出口（Texts / tx）、日志（WpLog）、崩溃落盘、代理拨号。
// 不依赖任何第三方库；除 Texts 的 Android 实现外都是纯 JVM 代码，单测离线可跑。
android {
    namespace = "com.ywr.waypoint.core.base"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
