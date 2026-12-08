package com.ywr.waypoint.feature.files

import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 文件管理里的空态 / 错误态插画（M4）：Canvas 现画的单色线条 + 一小团渐变光晕，不带任何图片资源。 */
internal enum class FilesArt { EmptyFolder, NoResults, Unreachable, NoLocation }

@Composable
internal fun FilesIllustration(art: FilesArt, isError: Boolean, modifier: Modifier = Modifier, size: Dp = 96.dp) {
    val scheme = MaterialTheme.colorScheme
    val line = scheme.onSurfaceVariant
    val accent = if (isError) scheme.error else LocalFilesStyle.current.colors.folder
    // 和 App 里的插画一样推迟到首帧之后（文件管理不在冷启动路径上，但切到空目录的那一帧同样不该被装饰拖慢）
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        ready = true
    }
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        if (!ready) return@Canvas
        val u = this.size.minDimension / 120f
        fun stroke(width: Float = 3f, dash: FloatArray? = null) = Stroke(
            width * u, cap = StrokeCap.Round, join = StrokeJoin.Round,
            pathEffect = dash?.let { d -> PathEffect.dashPathEffect(FloatArray(d.size) { d[it] * u }) },
        )
        drawCircle(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(60f * u, 60f * u), radius = 56f * u,
            ),
            radius = 56f * u, center = Offset(60f * u, 60f * u),
        )
        // 文件夹的轮廓：四种插画都从它变出来
        fun folder(color: Color, dash: FloatArray? = null) {
            val p = Path().apply {
                moveTo(22f * u, 44f * u)
                lineTo(22f * u, 86f * u)
                quadraticTo(22f * u, 92f * u, 28f * u, 92f * u)
                lineTo(92f * u, 92f * u)
                quadraticTo(98f * u, 92f * u, 98f * u, 86f * u)
                lineTo(98f * u, 52f * u)
                quadraticTo(98f * u, 46f * u, 92f * u, 46f * u)
                lineTo(60f * u, 46f * u)
                lineTo(52f * u, 36f * u)
                lineTo(28f * u, 36f * u)
                quadraticTo(22f * u, 36f * u, 22f * u, 44f * u)
                close()
            }
            drawPath(p, color, style = stroke(3f, dash))
        }
        when (art) {
            FilesArt.EmptyFolder -> {
                folder(line)
                drawLine(accent, Offset(46f * u, 70f * u), Offset(74f * u, 70f * u), 3f * u, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(1f * u, 8f * u)))
            }
            FilesArt.NoResults -> {
                folder(line, floatArrayOf(6f, 7f))
                drawCircle(accent, 13f * u, Offset(74f * u, 70f * u), style = stroke())
                drawLine(accent, Offset(84f * u, 80f * u), Offset(96f * u, 92f * u), 3.5f * u, StrokeCap.Round)
            }
            FilesArt.Unreachable -> {
                folder(line)
                drawLine(accent, Offset(50f * u, 60f * u), Offset(70f * u, 80f * u), 3.5f * u, StrokeCap.Round)
                drawLine(accent, Offset(70f * u, 60f * u), Offset(50f * u, 80f * u), 3.5f * u, StrokeCap.Round)
            }
            FilesArt.NoLocation -> {
                folder(line)
                drawLine(accent, Offset(60f * u, 58f * u), Offset(60f * u, 82f * u), 3.5f * u, StrokeCap.Round)
                drawLine(accent, Offset(48f * u, 70f * u), Offset(72f * u, 70f * u), 3.5f * u, StrokeCap.Round)
            }
        }
    }
}
