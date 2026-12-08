plugins {
    id("com.android.library")
}

// 远端终端多路复用器（tmux / herdr）的会话层：能力探测、列会话、新建 / 接入 / 结束 / 重命名的命令与输出解析、
// 「接着上次」的记忆与失效回退。纯 Kotlin（JSON 用平台自带的 org.json），不依赖 :core:ssh：
// 远端命令由调用方注入（App 用 SshConnection.exec），所以解析与决策都能离线单测。行为照 macOS 版 Multiplexer.swift。
android {
    namespace = "com.ywr.farport.core.mux"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // 界面文字走 tx()（D16：默认英文、values-zh 中文）
    implementation(project(":core:base"))
    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
    // 单测里没有 Android 的 org.json 实现（android.jar 里只是桩）：给 JVM 单测补一个真的
    testImplementation("org.json:json:20240303")
    // 只给 MuxRigTest：经真实 OpenSSH（本机 waypoint-rig）跑 tmux / herdr 的集成测试
    testImplementation(project(":core:ssh"))
}
