plugins {
    id("com.android.library")
}

android {
    namespace = "com.ywr.waypoint.core.session"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:base"))
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
