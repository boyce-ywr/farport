package com.ywr.waypoint.ui

import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 空态 / 错误态的小插画（M4）。全部用 Canvas 现画：单色线条 + 一处强调色 + 背后一小团渐变光晕
 * （D11：D 版的渐变只在空态 / 启动页小面积使用）。不引入任何图片或图标库，深浅两套跟着主题 token 走。
 *
 * 画布按 120×120 的设计坐标画，[Illustration] 负责缩放。纯装饰，读屏时跳过。
 */
enum class Art { Connections, Disconnected, Welcome }

@Composable
fun Illustration(art: Art, modifier: Modifier = Modifier, size: Dp = 112.dp) {
    val scheme = MaterialTheme.colorScheme
    val line = scheme.onSurfaceVariant
    val accent = scheme.primary
    val error = scheme.error
    val ready = rememberAfterFirstFrame()
    // 尺寸始终占着，只是内容晚一两帧出现：版面不会跳
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        if (!ready) return@Canvas
        val u = this.size.minDimension / 120f
        glow(if (art == Art.Disconnected) error else accent, u)
        when (art) {
            Art.Connections -> connections(line, accent, u)
            Art.Disconnected -> disconnected(line, error, u)
            Art.Welcome -> welcome(line, accent, u)
        }
    }
}


/**
 * 首帧之后才为 true。插画这类纯装饰用它推迟到第二、三帧再画：路径描边 + 渐变第一次上屏要编译着色器，
 * 在靶机（软件渲染）上实测会让冷启动首帧多出约 200 ms，而它们晚一两帧出现用户察觉不到。
 */
@Composable
fun rememberAfterFirstFrame(): Boolean {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // 等两帧：第一个回调就在首帧里，那时再画仍然算进首帧
        withFrameNanos { }
        withFrameNanos { }
        ready = true
    }
    return ready
}

private fun DrawScope.glow(color: Color, u: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.06f), Color.Transparent),
            center = Offset(60f * u, 58f * u),
            radius = 56f * u,
        ),
        radius = 56f * u,
        center = Offset(60f * u, 58f * u),
    )
}

private fun stroke(u: Float, width: Float = 3f, dash: FloatArray? = null) = Stroke(
    width = width * u,
    cap = StrokeCap.Round,
    join = StrokeJoin.Round,
    pathEffect = dash?.let { d -> PathEffect.dashPathEffect(FloatArray(d.size) { d[it] * u }) },
)

/** 航点标记：水滴形的针 + 里面一个终端提示符「>」。应用图标也是这个形状。 */
private fun DrawScope.pin(cx: Float, top: Float, scale: Float, color: Color, u: Float, width: Float = 3f) {
    val s = scale
    val p = Path().apply {
        moveTo((cx) * u, (top + 34f * s) * u)
        cubicTo((cx - 4f * s) * u, (top + 28f * s) * u, (cx - 13f * s) * u, (top + 21f * s) * u, (cx - 13f * s) * u, (top + 13f * s) * u)
        arcTo(
            androidx.compose.ui.geometry.Rect((cx - 13f * s) * u, top * u, (cx + 13f * s) * u, (top + 26f * s) * u),
            180f, 180f, false,
        )
        cubicTo((cx + 13f * s) * u, (top + 21f * s) * u, (cx + 4f * s) * u, (top + 28f * s) * u, cx * u, (top + 34f * s) * u)
        close()
    }
    drawPath(p, color, style = stroke(u, width))
    val chevron = Path().apply {
        moveTo((cx - 4f * s) * u, (top + 8f * s) * u)
        lineTo((cx + 3f * s) * u, (top + 13f * s) * u)
        lineTo((cx - 4f * s) * u, (top + 18f * s) * u)
    }
    drawPath(chevron, color, style = stroke(u, width))
}

/** 连接列表空态：手机和一台机器，中间一条虚线航线，线上立着一枚航点。 */
private fun DrawScope.connections(line: Color, accent: Color, u: Float) {
    // 手机
    drawRoundRect(line, Offset(14f * u, 52f * u), Size(22f * u, 40f * u), CornerRadius(5f * u), style = stroke(u))
    drawLine(line, Offset(22f * u, 86f * u), Offset(28f * u, 86f * u), 3f * u, StrokeCap.Round)
    // 机器（机箱 + 两个指示灯）
    drawRoundRect(line, Offset(78f * u, 60f * u), Size(30f * u, 14f * u), CornerRadius(4f * u), style = stroke(u))
    drawRoundRect(line, Offset(78f * u, 78f * u), Size(30f * u, 14f * u), CornerRadius(4f * u), style = stroke(u))
    drawCircle(accent, 2f * u, Offset(85f * u, 67f * u))
    drawCircle(line, 2f * u, Offset(85f * u, 85f * u))
    // 航线
    val route = Path().apply {
        moveTo(38f * u, 64f * u)
        quadraticTo(58f * u, 44f * u, 76f * u, 64f * u)
    }
    drawPath(route, line, style = stroke(u, 2.5f, floatArrayOf(1f, 7f)))
    pin(58f, 14f, 1f, accent, u)
}

/** 会话断线：一根断开的连线，两头各一个插头，中间错开，旁边几道「断开」的短线。 */
private fun DrawScope.disconnected(line: Color, error: Color, u: Float) {
    drawLine(line, Offset(12f * u, 68f * u), Offset(40f * u, 68f * u), 3f * u, StrokeCap.Round)
    drawRoundRect(line, Offset(40f * u, 58f * u), Size(14f * u, 20f * u), CornerRadius(4f * u), style = stroke(u))
    drawLine(line, Offset(54f * u, 63f * u), Offset(60f * u, 63f * u), 3f * u, StrokeCap.Round)
    drawLine(line, Offset(54f * u, 73f * u), Offset(60f * u, 73f * u), 3f * u, StrokeCap.Round)

    drawRoundRect(line, Offset(72f * u, 44f * u), Size(14f * u, 20f * u), CornerRadius(4f * u), style = stroke(u))
    drawLine(line, Offset(86f * u, 54f * u), Offset(108f * u, 54f * u), 3f * u, StrokeCap.Round)

    drawLine(error, Offset(62f * u, 40f * u), Offset(58f * u, 32f * u), 3f * u, StrokeCap.Round)
    drawLine(error, Offset(68f * u, 78f * u), Offset(72f * u, 86f * u), 3f * u, StrokeCap.Round)
    drawLine(error, Offset(66f * u, 58f * u), Offset(62f * u, 52f * u), 3f * u, StrokeCap.Round)
}

/** 首次启动：一枚大的航点，下面是两道落点的波纹。 */
private fun DrawScope.welcome(line: Color, accent: Color, u: Float) {
    pin(60f, 20f, 1.9f, accent, u, 3.5f)
    drawArc(line, 200f, 140f, false, Offset(40f * u, 82f * u), Size(40f * u, 12f * u), style = stroke(u, 2.5f))
    drawArc(line.copy(alpha = 0.5f), 205f, 130f, false, Offset(26f * u, 88f * u), Size(68f * u, 18f * u), style = stroke(u, 2.5f))
}

/** 空态 / 错误态的统一版式：插画 + 一句人话 + 说明 + 下一步动作。 */
@Composable
fun EmptyState(
    art: Art,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    actions: @Composable () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Illustration(art)
        Text(title, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, textAlign = TextAlign.Center)
        if (detail != null) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Box(Modifier.padding(top = 2.dp)) { actions() }
    }
}
