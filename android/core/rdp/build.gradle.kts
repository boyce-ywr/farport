plugins {
    id("com.android.library")
}

// D7：RDP 走 FreeRDP 3.x（NDK/JNI）。本模块只有 Kotlin 侧：参数拼接、输入编码、so 的加载与安装。
// libwaypoint-rdp.so 本身不进主 APK（体积），由 third_party/freerdp/build.sh 产出，按需安装（见 RdpLibrary）。
android {
    namespace = "com.ywr.waypoint.core.rdp"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":core:base"))
    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
