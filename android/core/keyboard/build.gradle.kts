plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 应用内自绘的终端键盘面板（方案 C）：键位与几何、修饰键状态机、长按 / 连发 / 符号行翻页的判定，
// 加上把同一块面板接到普通输入框（路径类）上的那一层。规格见 docs/design/terminal-keyboard/README.md。
// 只依赖 Compose 与 :core:base；终端（:feature:terminal）和文件管理（:feature:files）都用它。
android {
    namespace = "com.ywr.farport.core.keyboard"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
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
    api(project(":core:base"))

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // 屏幕级面板出现时的系统返回（BackHandler）；App 与两个 feature 模块已经在用，不是新依赖
    implementation("androidx.activity:activity-compose:1.13.0")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
    // 触摸逻辑里的长按 / 连发定时器：单测里用虚拟时间走
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")

    // 读屏语义的真机测试（靶机上没有 TalkBack，用 Compose 的测试规则直接触发语义动作）；只进测试 APK
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
