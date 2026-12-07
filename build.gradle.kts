plugins {
    id("com.android.application") version "9.4.1" apply false
    id("com.android.library") version "9.4.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

// 版本组合是这台机器上已验证过的（见 AGENTS.md「构建」一节）：
// AGP 9 自带 Kotlin 支持，不要再加 org.jetbrains.kotlin.android，
// 否则会报 BaseExtension 强转失败。