package com.ywr.waypoint.feature.files

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** 语法高亮的颜色。取值由 App 的主题 token 提供（`ui/theme/Theme.kt`），深浅两套。 */
@Immutable
data class SyntaxColors(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val type: Color,
    val annotation: Color,
    val tag: Color,
    val attribute: Color,
    val heading: Color,
    val link: Color,
    val punctuation: Color,
)

/**
 * 文件管理用到的、Material 配色之外的语义色：文件类型图标的色相、状态色、语法色。
 * 底色/文字/分隔线仍然直接用 `MaterialTheme.colorScheme`（A「矿物」的那套 token）。
 */
@Immutable
data class FilesColors(
    val folder: Color,
    val document: Color,
    val code: Color,
    val image: Color,
    val media: Color,
    val archive: Color,
    val pdf: Color,
    val apk: Color,
    val unknown: Color,
    val ok: Color,
    val busy: Color,
    val error: Color,
    val syntax: SyntaxColors,
)

/** [mono] 是 App 的 `MonoFamily`：等宽字体只从这里拿，本模块不硬编码字体。 */
@Immutable
class FilesStyle(val colors: FilesColors, val mono: FontFamily)

val LocalFilesStyle = staticCompositionLocalOf<FilesStyle> {
    error("FilesStyle is missing: provide it in WaypointTheme with CompositionLocalProvider(LocalFilesStyle provides …)")
}
