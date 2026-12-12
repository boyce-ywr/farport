plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ywr.farport.feature.files"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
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

// pdfbox 的字形表 / AFM / CMap 在 AAR 的 assets 里；JVM 单测没有 AssetManager，
// pdfbox 会退回到 classpath 上找同名资源——所以把这些 assets 解出来挂到单测的 classpath 上，
// 单测就能跑真实的「PDF → 文本层 → 坐标 → 搜索」链路，不用 Robolectric。
val pdfboxAar: Configuration = configurations.create("pdfboxAar") { isTransitive = false }
val pdfboxTestAssets = tasks.register<Sync>("pdfboxTestAssets") {
    from(pdfboxAar.elements.map { files -> files.map { zipTree(it) } }) {
        include("assets/**")
        eachFile { path = path.removePrefix("assets/") }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("pdfbox-test-assets"))
}
tasks.withType<Test>().configureEach {
    dependsOn(pdfboxTestAssets)
    val extra = files(layout.buildDirectory.dir("pdfbox-test-assets"))
    // AGP 在任务配置的最后才定下 classpath，所以放到执行前再追加
    doFirst { classpath += extra }
}

dependencies {
    api(project(":core:files"))
    // 文件名 / 路径输入框复用终端键盘面板
    implementation(project(":core:keyboard"))

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    // PDF 的目录 / 文本层 / 搜索（渲染仍走平台 PdfRenderer）。BouncyCastle 只给「证书加密」与签名用，
    // 体积大且本应用用不到：排除掉，遇到证书加密的 PDF 走降级（只渲染、没有文本层）。见 THIRD_PARTY.md
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        exclude(group = "org.bouncycastle")
    }
    pdfboxAar("com.tom-roush:pdfbox-android:2.0.27.0@aar")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
