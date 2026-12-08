plugins {
    id("com.android.library")
}

android {
    namespace = "com.ywr.waypoint.core.files"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // SftpBackend 复用 :core:ssh 的 SshConnection（同一条连接上开 SFTP 子系统）
    api(project(":core:ssh"))
    // MINA 的 SFTP 客户端（与 sshd-core 同版本）；体积影响见 docs/m2-files.md
    implementation("org.apache.sshd:sshd-sftp:2.20.1")

    testImplementation(project(":testing"))
    testImplementation("junit:junit:4.13.2")
}
