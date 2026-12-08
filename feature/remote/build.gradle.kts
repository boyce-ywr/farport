plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ywr.waypoint.feature.remote"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":core:vnc"))
    api(project(":core:rdp"))
    // 经 SSH 主机做端口转发（SshConnection.openTunnel）
    api(project(":core:ssh"))
    // 软键盘：与终端共用同一套 IME 逻辑（KeyImeConnection）
    implementation(project(":core:session"))

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    // 沉浸式（隐藏状态栏 / 导航栏）：WindowInsetsControllerCompat；App 已经依赖同一版本，不增加体积
    implementation("androidx.core:core-ktx:1.13.1")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
