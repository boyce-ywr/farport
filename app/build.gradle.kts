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
        versionCode = 1
        versionName = "0.1.0-m0"

        ndk {
            abiFilters += "arm64-v8a"   // 体积预算：只出 arm64
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        // 口令从 keystore/password.txt 读，不进仓库（见 .gitignore）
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
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.core:core-ktx:1.13.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}