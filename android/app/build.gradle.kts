plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ywr.farport"
    compileSdk = 37
    buildToolsVersion = "36.0.0"   // 本机 SDK 只装了 34/36 两套 build-tools

    defaultConfig {
        applicationId = "com.ywr.farport"
        minSdk = 26
        targetSdk = 36
        versionCode = 161
        versionName = "1.6.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 只带我们自己有的两种语言：依赖库（AndroidX）里其它几十种语言的字符串不进包
        androidResources.localeFilters += listOf("en", "zh")

        ndk {
            abiFilters += "arm64-v8a"   // 体积预算：只出 arm64
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 口令从 keystore/password.txt 读，不进仓库（见 .gitignore）。
    // 本机没有 keystore 时 release 不签名（产出 app-release-unsigned.apk，只用于量体积）。
    val releaseKeystore = file("../keystore/release.jks")
    signingConfigs {
        create("release") {
            val pw = file("../keystore/password.txt")
                .takeIf { it.exists() }?.readText()?.trim().orEmpty()
            storeFile = file("../keystore/release.jks")
            storePassword = pw
            keyAlias = "waypoint"   // keystore 是在项目还叫 waypoint 时生成的，别名保留 waypoint，避免签名变化导致无法覆盖安装
            keyPassword = pw
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // 只给 debug 加 x86_64：redroid 靶机是 x86_64，本地 PTY 的 JNI 库要能直接加载。
            // release 仍只出 arm64-v8a（D4）。
            ndk { abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (releaseKeystore.exists()) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // RDP 的 libwaypoint-rdp.so（D14）：release 默认打进 APK（abiFilters 只留 arm64-v8a），
    // debug 只有加 -Pfarport.rdp.bundle=true 才带（arm64 + x86_64，给 redroid 联调）。
    // so 由 third_party/freerdp/build.sh 产出到 out/jniLibs（不进仓库）；缺了 release 直接失败，避免悄悄打出没有 RDP 的包。
    // 确实要打不含 RDP 的 release（量体积）时：-Pfarport.rdp.bundle=false
    val rdpJniLibs = "../third_party/freerdp/out/jniLibs"
    val rdpBundle = providers.gradleProperty("farport.rdp.bundle").orNull
    if (rdpBundle != "false") sourceSets.getByName("release").jniLibs.directories += rdpJniLibs
    if (rdpBundle == "true") sourceSets.getByName("debug").jniLibs.directories += rdpJniLibs
    // 压缩存放（安装时解出）：6 MB 的 so 在 APK 里只占约 2.4 MB
    packaging.jniLibs.useLegacyPackaging = true

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "/META-INF/INDEX.LIST",
        )
    }
}

dependencies {
    implementation(project(":core:base"))
    implementation(project(":core:session"))
    implementation(project(":core:ssh"))
    implementation(project(":core:creds"))
    implementation(project(":core:files"))
    implementation(project(":core:wol"))
    implementation(project(":core:mux"))
    implementation(project(":core:keyboard"))
    implementation(project(":feature:terminal"))
    implementation(project(":feature:files"))
    implementation(project(":feature:remote"))

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.13.1")
    // 生物识别锁（D9）。用 1.4.0 的 registerForAuthenticationResult：不需要把 Activity 换成 FragmentActivity
    implementation("androidx.biometric:biometric:1.4.0")
    // 启动画面（M4）：Android 12 以前也有一致的启动画面；约 20 KB
    implementation("androidx.core:core-splashscreen:1.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
    // 单测里 android.jar 的 org.json 只是桩：hosts.json 的读写（HostOpenModeTest）要一个真的实现
    testImplementation("org.json:json:20240303")
    // 设备上的防回归：内置 so 加载后 JNI 方法真的能调到（connectedDebugAndroidTest，见 RdpBundledLibraryTest）
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
// release 要带 RDP 时，先确认 so 已经编好（否则 R8/打包都会成功，但装上去 RDP 用不了）
if (providers.gradleProperty("farport.rdp.bundle").orNull != "false") {
    val rdpSo = rootProject.file("third_party/freerdp/out/jniLibs/arm64-v8a/libwaypoint-rdp.so")
    tasks.matching { it.name == "preReleaseBuild" }.configureEach {
        doFirst {
            check(rdpSo.isFile) {
                "缺少 ${rdpSo.path}：先运行 third_party/freerdp/build.sh arm64-v8a（或加 -Pfarport.rdp.bundle=false 打不含 RDP 的包）"
            }
        }
    }
}
