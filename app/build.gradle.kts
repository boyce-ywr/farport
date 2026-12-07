plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.ywr.waypoint"
    compileSdk = 37
    buildToolsVersion = "36.0.0"   // 本机 SDK 只装了 34/36 两套 build-tools

    defaultConfig {
        applicationId = "com.ywr.waypoint"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0-m3"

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
            keyAlias = "waypoint"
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

    // RDP 组件（libwaypoint-rdp.so）默认不进 APK（D7/D10）。联调或量「含 RDP」体积时：
    //   third_party/freerdp/build.sh && ./gradlew :app:assembleDebug -Pwaypoint.rdp.bundle=true
    if (providers.gradleProperty("waypoint.rdp.bundle").orNull == "true") {
        sourceSets.getByName("main").jniLibs.directories += "../third_party/freerdp/out/jniLibs"
        // 压缩存放（安装时解出）：6 MB 的 so 在 APK 里只占约 2.4 MB；代价是安装时多占一份解压后的空间
        packaging.jniLibs.useLegacyPackaging = true
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "/META-INF/INDEX.LIST",
        )
    }
}

dependencies {
    implementation(project(":core:session"))
    implementation(project(":core:ssh"))
    implementation(project(":core:creds"))
    implementation(project(":core:files"))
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

    debugImplementation("androidx.compose.ui:ui-tooling")
}