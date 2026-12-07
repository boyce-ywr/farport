package com.ywr.waypoint.feature.files

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.waypoint.core.files.FileEntry
import com.ywr.waypoint.core.files.FileKind
import com.ywr.waypoint.core.files.FileKinds

internal fun FilesColors.tint(kind: FileKind): Color = when (kind) {
    FileKind.Folder -> folder
    FileKind.Text, FileKind.Markdown -> document
    FileKind.Code, FileKind.Html -> code
    FileKind.Image -> image
    FileKind.Video, FileKind.Audio -> media
    FileKind.Pdf -> pdf
    FileKind.Apk -> apk
    FileKind.Archive -> archive
    FileKind.Unknown -> unknown
}

/**
 * 文件类型图标：文件夹是一个实心的夹子形状，文件是带类型色的圆角底 + 扩展名小标签。
 * 全部现画，不带任何位图/图标库资源（列表里上万行也只是几条绘制指令）。
 */
@Composable
internal fun FileIcon(entry: FileEntry, kind: FileKind, modifier: Modifier = Modifier) {
    val style = LocalFilesStyle.current
    val tint = style.colors.tint(kind)
    val badge = if (kind == FileKind.Folder) "" else FileKinds.badge(entry)
    Box(
        modifier
            .size(32.dp)
            .drawBehind {
                if (kind == FileKind.Folder) {
                    val w = size.width
                    val h = size.height
                    val r = w * 0.09f
                    // 后面的页签
                    val tab = Path().apply {
                        moveTo(w * 0.06f, h * 0.30f)
                        lineTo(w * 0.06f, h * 0.24f)
                        quadraticTo(w * 0.06f, h * 0.17f, w * 0.13f, h * 0.17f)
                        lineTo(w * 0.36f, h * 0.17f)
                        lineTo(w * 0.46f, h * 0.28f)
                        lineTo(w * 0.94f, h * 0.28f)
                        lineTo(w * 0.94f, h * 0.40f)
                        lineTo(w * 0.06f, h * 0.40f)
                        close()
                    }
                    drawPath(tab, tint.copy(alpha = 0.55f))
                    drawRoundRect(
                        tint,
                        topLeft = Offset(w * 0.06f, h * 0.32f),
                        size = Size(w * 0.88f, h * 0.52f),
                        cornerRadius = CornerRadius(r, r),
                    )
                } else {
                    val r = size.width * 0.2f
                    drawRoundRect(tint.copy(alpha = 0.16f), cornerRadius = CornerRadius(r, r))
                    // 没有扩展名标签时画一道类型色的竖条，照样能分辨类型
                    if (badge.isEmpty()) drawRoundRect(
                        tint,
                        topLeft = Offset(size.width * 0.465f, size.height * 0.26f),
                        size = Size(size.width * 0.07f, size.height * 0.48f),
                        cornerRadius = CornerRadius(size.width * 0.035f, size.width * 0.035f),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (kind != FileKind.Folder) {
            if (badge.isNotEmpty()) {
                Text(
                    badge,
                    style = TextStyle(
                        fontFamily = style.mono,
                        fontSize = if (badge.length >= 4) 7.sp else 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tint,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}
