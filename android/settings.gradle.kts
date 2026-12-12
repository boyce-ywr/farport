pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        google()
        mavenCentral()
    }
}

rootProject.name = "waypoint"
include(":app")
include(":core:base")
include(":core:session")
include(":core:ssh")
include(":core:creds")
include(":core:files")
include(":core:vnc")
include(":core:rdp")
include(":core:wol")
include(":core:mux")
include(":core:keyboard")
include(":feature:terminal")
include(":feature:files")
include(":feature:remote")
include(":third_party:termux-terminal")
include(":testing")