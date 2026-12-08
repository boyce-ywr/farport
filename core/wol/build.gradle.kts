plugins {
    id("com.android.library")
}

// D15 补充：Wake-on-LAN。纯 Kotlin（魔术包、地址、发送方式、「发送 → 等待开机 → 在线 / 超时」状态机），
// 不依赖 Android API 与第三方库（文字经 :core:base 的 tx 取资源）；经 SSH 中继发包由调用方注入（App 用 SshConnection.exec）。
android {
    namespace = "com.ywr.waypoint.core.wol"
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
    // 只给 WolRigTest：经真实 OpenSSH（本机 waypoint-rig）中继发包的集成测试
    testImplementation(project(":core:ssh"))
}
