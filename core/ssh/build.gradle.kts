plugins {
    id("com.android.library")
}

android {
    namespace = "com.ywr.waypoint.core.ssh"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:session"))
    // D6：SSH 用 Apache MINA sshd；ed25519 走 net.i2p eddsa（比 BouncyCastle 小一个数量级）
    implementation("org.apache.sshd:sshd-core:2.20.1")
    implementation("net.i2p.crypto:eddsa:0.3.0")

    testImplementation("junit:junit:4.13.2")
}
