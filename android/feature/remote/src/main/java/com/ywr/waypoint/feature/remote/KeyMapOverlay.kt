package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * 按键映射叠层：把 [profile] 的虚拟按键画在画布上。每个键自己接触摸，所以多个键可以同时按（WASD + 空格）。
 * 编辑模式：拖动摆位置、长按删除；顶上一行「添加 / 导出 / 导入 / 完成」。
 */
@Composable
internal fun KeyMapOverlay(
    profile: KeyProfile,
    editing: Boolean,
    fontFamily: FontFamily,
    onKeys: (List<Int>, Boolean) -> Unit,
    onChange: (KeyProfile) -> Unit,
    onDone: () -> Unit,
    onAdd: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(profile)
    BoxWithConstraints(modifier) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        current.keys.forEachIndexed { index, k ->
            val sizePx = with(density) { k.sizeDp.dp.toPx() }
            var toggled by remember(k) { mutableStateOf(false) }
            var pressed by remember(k) { mutableStateOf(false) }
            val keyMod = if (editing) {
                Modifier
                    .pointerInput(index, wPx, hPx) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            val p = current
                            val kk = p.keys.getOrNull(index) ?: return@detectDragGestures
                            val nk = kk.copy(
                                cx = (kk.cx + drag.x / wPx).coerceIn(0f, 1f),
                                cy = (kk.cy + drag.y / hPx).coerceIn(0f, 1f),
                            )
                            onChange(p.copy(keys = p.keys.toMutableList().also { it[index] = nk }))
                        }
                    }
                    .pointerInput(index) {
                        detectTapGestures(onLongPress = {
                            val p = current
                            onChange(p.copy(keys = p.keys.filterIndexed { i, _ -> i != index }))
                        })
                    }
            } else {
                Modifier.pointerInput(k) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        pressed = true
                        when (k.mode) {
                            VirtualKey.Mode.Hold -> onKeys(k.keysyms, true)
                            VirtualKey.Mode.Tap -> {
                                onKeys(k.keysyms, true)
                                onKeys(k.keysyms, false)
                            }
                            VirtualKey.Mode.Toggle -> {
                                toggled = !toggled
                                onKeys(k.keysyms, toggled)
                            }
                        }
                        // 等手指抬起（或手势被取消）
                        do {
                            val ev = awaitPointerEvent()
                            ev.changes.forEach { it.consume() }
                        } while (ev.changes.any { it.pressed })
                        pressed = false
                        if (k.mode == VirtualKey.Mode.Hold) onKeys(k.keysyms, false)
                    }
                }
            }
            val active = pressed || toggled
            Box(
                Modifier
                    .offset { IntOffset((k.cx * wPx - sizePx / 2).roundToInt(), (k.cy * hPx - sizePx / 2).roundToInt()) }
                    .size(k.sizeDp.dp)
                    .clip(CircleShape)
                    .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f) else Color(0x55000000))
                    .border(1.5.dp, if (editing) MaterialTheme.colorScheme.primary else Color(0x99FFFFFF), CircleShape)
                    .then(keyMod),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    k.label, color = Color.White, maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFamily),
                )
            }
        }
        if (editing) {
            Surface(
                Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
                shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
            ) {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tx(R.string.remote_keymap_edit_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    Action(tx(R.string.remote_add), onClick = onAdd)
                    Action(tx(R.string.remote_export), onClick = onExport)
                    Action(tx(R.string.remote_import), onClick = onImport)
                    Action(tx(R.string.remote_done), emphasized = true, onClick = onDone)
                }
            }
        }
    }
}
