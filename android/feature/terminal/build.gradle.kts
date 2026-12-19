plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ywr.farport.feature.terminal"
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
        // TerminalEmulator 依赖少量 android.* 静态方法（Log、SystemClock），单测里返回默认值即可
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":core:session"))
    // 终端键盘面板（键位、修饰键状态机、绘制）；:feature:files 的路径输入框也用它
    api(project(":core:keyboard"))
    implementation(project(":third_party:termux-terminal"))

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // 选择态里的系统返回（BackHandler）；App 与 :feature:files 已经在用，不是新依赖
    implementation("androidx.activity:activity-compose:1.13.0")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
    // android.jar 里的 org.json 只是桩：快捷键盘配置的 JSON 读写要一个真的实现
    testImplementation("org.json:json:20240303")
    // TerminalController 在 Main 调度器上收集会话状态：单测里换成测试调度器
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // 切会话后输入法连接跟着换的设备端测试（Compose 测试规则）；只进测试 APK
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
