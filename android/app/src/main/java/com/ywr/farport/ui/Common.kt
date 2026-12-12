package com.ywr.farport.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.ClipText
import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable

/** 链路的文字形式：`本机 → A → B → 目标`（[chain] 是从本机这一侧开始的 SSH 主机，见 `routeOf`）。 */
fun routeText(chain: List<com.ywr.farport.data.HostProfile>, target: String): String =
    (listOf(tx(R.string.this_device)) + chain.map { it.displayName } + target).joinToString(" → ")

/** 可点区域的下限（M4 无障碍）：视觉上可以小，但实际能点到的范围不小于 48dp。 */
val MinTouch: Dp = 48.dp

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
    )
}

/**
 * 文字按钮。[description] 给读屏用：同一屏上有好几个「编辑」「关闭」时，要说清是哪一个的。
 */
@Composable
fun TextAction(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    enabled: Boolean = true,
    description: String? = null,
    /** 非空时覆盖文字颜色（例如危险操作用 `error`）。 */
    color: Color? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .defaultMinSize(minWidth = MinTouch, minHeight = MinTouch)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
                color != null -> color
                emphasized -> scheme.primary
                else -> scheme.onSurface
            },
            maxLines = 1,
        )
    }
}

/**
 * 「复制报错」：标题 + 原因 + 是哪条连接（[where]）+ 版本环境，一次放进剪贴板（[ClipText.errorReport]，已脱敏）。
 * 报错旁边都放一个：拖选只能抄到屏幕上那几个字，贴给别人时缺上下文。
 */
@Composable
fun CopyErrorAction(title: String, detail: String?, where: String? = null, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    TextAction(tx(R.string.copy_error), modifier) {
        context.copyText("error", ClipText.errorReport(title, detail, where), tx(R.string.copied))
    }
}

/** 报错弹窗：正文可以长按选中（很长时能滚动），左下「复制报错」一次拿全。 */
@Composable
fun ErrorDialog(title: String, message: String, where: String? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Selectable(Modifier.verticalScroll(rememberScrollState())) { Text(message) } },
        confirmButton = { TextButton(onDismiss) { Text(tx(R.string.got_it)) } },
        dismissButton = {
            TextButton({ context.copyText("error", ClipText.errorReport(title, message, where), tx(R.string.copied)) }) { Text(tx(R.string.copy_error)) }
        },
    )
}

@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
}

/**
 * 列表行：圆角卡片、高密度（D11：矿物的密度 + 纸感的圆角）。整行是一个可点目标（≥48dp 高），
 * 读屏时行里的文字合并成一句；[description] 非空时用它替代。[onLongClick] 非空时长按出快捷菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListCard(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    description: String? = null,
    clickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        onClickLabel = clickLabel, onLongClickLabel = onLongClickLabel,
                        onLongClick = onLongClick, onClick = onClick ?: {},
                    )
                } else Modifier,
            )
            .then(if (description != null) Modifier.semantics(mergeDescendants = true) { contentDescription = description } else Modifier)
            .heightIn(min = MinTouch + 12.dp)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** 二级页面的标题栏：返回 + 标题 + 右侧操作。 */
@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction(tx(R.string.back), onClick = onBack)
        Text(
            title,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** 一组单选：横向排开，放不下可以横滑。每一项都是 48dp 高的单选目标，读屏会报「已选中」。 */
@Composable
fun <T> ChoiceRow(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((value, label) in options) {
            val on = value == selected
            Box(
                Modifier
                    .defaultMinSize(minWidth = MinTouch, minHeight = MinTouch)
                    .selectable(selected = on, role = Role.RadioButton) { onPick(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (on) scheme.primary else scheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (on) scheme.onPrimary else scheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 设置页的一块：标题 + 说明 + 内容，放在一张卡片里。 */
@Composable
fun SettingBlock(title: String, detail: String? = null, content: @Composable () -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
        if (detail != null) {
            Text(detail, modifier = Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        content()
    }
}
