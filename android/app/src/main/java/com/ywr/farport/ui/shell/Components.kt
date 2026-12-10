package com.ywr.farport.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.ui.ListCard
import com.ywr.farport.ui.MinTouch
import com.ywr.farport.ui.StatusDot
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.tabs.TabMetrics
import com.ywr.farport.ui.theme.MonoFamily
import kotlin.math.cos
import kotlin.math.sin

/**
 * 外壳的视觉 token（D17「一个强调色、两种圆角、三种字号」）：圆角只有 [RadiusLarge]（卡片、面板）与
 * [RadiusSmall]（徽标、标签、按钮）；字号只用 bodyLarge / bodyMedium / bodySmall；强调色只用 colorScheme.primary。
 */
object Ui {
    val RadiusLarge = 12.dp
    val RadiusSmall = 8.dp

    /** 页面左右留白（所有一级 / 二级页一致）。 */
    val PagePadding = 16.dp
}

/** 长按菜单里的一项。[danger] 用错误色；需要二次确认的由调用方在 [onClick] 里弹框。 */
class RowAction(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/**
 * 连接卡片上的链路徽标（D18 跳板机）：经由的 SSH 主机链 `⇢ A → B`（从本机这一侧开始）；[broken] = 链有问题
 * （跳板被删 / 成环 / 超过 3 台），显示成警示色的「跳板配置有误」。直连的主机没有这个徽标。
 */
class RouteChip(val text: String, val broken: Boolean = false)

/**
 * 连接卡片（D17）：固定两行——[title] + 一行元信息 [meta]（地址 / 类型 / 延迟 / 上次使用）。右侧最多一个徽标 [badge]。
 * 点一下 = 主动作；长按 = [menu]。左边可选一个状态点（开着会话时）。
 * 经跳板 / 隧道的主机可带 [route]：链路徽标放在第二行行首（不加第三行），元信息跟在后面。
 */
@Composable
fun HostRow(
    title: String,
    meta: String,
    onClick: () -> Unit,
    clickLabel: String,
    modifier: Modifier = Modifier,
    metaMono: Boolean = false,
    status: Color? = null,
    badge: String? = null,
    badgeTone: BadgeTone = BadgeTone.Accent,
    menu: List<RowAction> = emptyList(),
    /**
     * 长按菜单的另一种给法：长按时才现建（主机菜单有十来项、每项都要取一遍文字，滚动中新出现的每一行都在付这笔钱）。
     * 非空时优先于 [menu]。
     */
    menuItems: (() -> List<RowAction>)? = null,
    route: RouteChip? = null,
    /** 行尾的一步动作（比如「继续 work」：接回上次的 tmux 会话）；放在徽标后面，不占第二行。 */
    action: RowAction? = null,
    /** 打开方式的小徽标（`tmux` / `herdr`，等宽小字）：点这一行会用什么打开；普通 shell 为 null。 */
    modeBadge: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    // 菜单第一次长按之前不进组合（关着的 DropdownMenu 也要建几份状态）；打开过就一直留着，收起动画照常
    var everOpened by remember { mutableStateOf(false) }
    val hasMenu = menuItems != null || menu.isNotEmpty()
    Box(modifier) {
        ListCard(
            onClick = onClick,
            clickLabel = clickLabel,
            onLongClick = if (!hasMenu) null else ({
                everOpened = true
                open = true
            }),
            onLongClickLabel = if (!hasMenu) null else tx(R.string.a11y_host_menu),
        ) {
            if (status != null) {
                StatusDot(status)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
                Text(
                    title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (route != null) {
                        RouteBadge(route, Modifier.padding(end = 6.dp).widthIn(max = 180.dp))
                    }
                    Text(
                        meta,
                        style = if (metaMono) MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily) else MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (modeBadge != null) {
                ModeBadge(modeBadge, Modifier.padding(start = 8.dp, end = if (badge == null) 8.dp else 0.dp))
            }
            if (badge != null) {
                Badge(badge, badgeTone, Modifier.padding(start = 8.dp, end = 8.dp))
            }
            if (action != null) {
                TextAction(action.label, Modifier.widthIn(max = 160.dp), emphasized = true, onClick = action.onClick)
            }
        }
        if (everOpened) DropdownMenu(open, onDismissRequest = { open = false }) {
            for (a in menuItems?.invoke() ?: menu) {
                DropdownMenuItem(
                    { Text(a.label, color = if (a.danger) scheme.error else scheme.onSurface) },
                    onClick = {
                        open = false
                        a.onClick()
                    },
                )
            }
        }
    }
}

enum class BadgeTone { Accent, Muted, Warning }

/** 行尾的小徽标（类型 / 置顶 / 需修复）：小圆角块、bodySmall。 */
@Composable
fun Badge(text: String, tone: BadgeTone = BadgeTone.Accent, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        modifier = modifier
            .clip(RoundedCornerShape(Ui.RadiusSmall))
            .background(if (tone == BadgeTone.Warning) scheme.errorContainer else scheme.surfaceVariant)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        style = MaterialTheme.typography.bodySmall,
        color = when (tone) {
            BadgeTone.Accent -> scheme.primary
            BadgeTone.Muted -> scheme.onSurfaceVariant
            BadgeTone.Warning -> scheme.onErrorContainer
        },
        maxLines = 1,
    )
}

/** 主机行的打开方式徽标（`tmux` / `herdr`）：等宽小字、描边小圆角，与置顶 / 类型徽标区分开；读屏念「用 tmux 打开」。 */
@Composable
private fun ModeBadge(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        modifier = modifier
            .clip(RoundedCornerShape(Ui.RadiusSmall))
            .border(1.dp, scheme.outline, RoundedCornerShape(Ui.RadiusSmall))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = tx(R.string.open_badge_desc, text) },
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
        color = scheme.primary,
        maxLines = 1,
    )
}

/** [HostRow] 第二行行首的链路徽标：等宽小字、小圆角；坏链用警示色。读屏念「经由 A → B」。 */
@Composable
private fun RouteBadge(route: RouteChip, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = if (route.broken) tx(R.string.jump_badge_broken) else "⇢ " + route.text
    Text(
        label,
        modifier = modifier
            .clip(RoundedCornerShape(Ui.RadiusSmall))
            .background(if (route.broken) scheme.errorContainer else scheme.surfaceVariant)
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .clearAndSetSemantics { contentDescription = if (route.broken) label else tx(R.string.jump_badge_desc, route.text) },
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
        color = if (route.broken) scheme.onErrorContainer else scheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 分组标题：小字、次要色，读屏当标题。右侧可带一个计数。 */
@Composable
fun GroupTitle(text: String, count: Int? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (count != null) {
            Text("  $count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * 空列表的内联引导（D17）：一句说明 + 一条主线动作，就地放在列表里，不弹整屏教程。
 */
@Composable
fun InlineEmpty(text: String, action: String, onAction: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(Ui.RadiusLarge))
            .background(scheme.surface)
            .heightIn(min = MinTouch + 12.dp)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        TextAction(action, emphasized = true, onClick = onAction)
    }
}

/**
 * 一级页的页头：标题 + 可选的主动作（「＋」）+ 次级入口菜单（主机库 / 密钥）。设置是底栏的一级页，不在这个菜单里。
 */
@Composable
fun PillarHeader(
    title: String,
    onHostLibrary: () -> Unit,
    onKeys: () -> Unit,
    addLabel: String? = null,
    onAdd: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        trailing()
        if (onAdd != null) TextAction("+", emphasized = true, description = addLabel, onClick = onAdd)
        Box {
            TextAction("⋯", description = tx(R.string.shell_more), onClick = { menu = true })
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem({ Text(tx(R.string.shell_host_library)) }, onClick = { menu = false; onHostLibrary() })
                DropdownMenuItem({ Text(tx(R.string.keys)) }, onClick = { menu = false; onKeys() })
            }
        }
    }
}

/**
 * 一级页的外框：窄屏 = 页面在上、[PillarBar] 在底；宽屏（≥ 600dp，含手机横屏，和会话标签同一个断点）= 左栏 + 页面。
 * 两种排法里 [content] 是同一个调用点，只是摆的位置不同：旋转屏幕时页面里记着的状态不丢。
 */
@Composable
fun PillarFrame(
    current: Pillar,
    onSelect: (Pillar) -> Unit,
    counts: Map<Pillar, Int>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val rail = TabMetrics.useRail(maxWidth.value.toInt())
        Layout({
            Box { content() }
            PillarBar(current, onSelect, counts, rail)
        }) { measurables, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val nav = measurables[1].measure(Constraints(maxWidth = w, maxHeight = h))
            val page = measurables[0].measure(if (rail) Constraints.fixed(w - nav.width, h) else Constraints.fixed(w, h - nav.height))
            layout(w, h) {
                if (rail) {
                    nav.place(0, 0)
                    page.place(nav.width, 0)
                } else {
                    page.place(0, 0)
                    nav.place(0, page.height)
                }
            }
        }
    }
}

/**
 * 一级导航：终端 / 远控 / 文件 / 设置。窄屏是底栏（四项等分）；[rail] = 宽屏的左栏（四项竖排）。
 * 选中项只用低对比底色（图标后面一块淡强调色）+ 2dp 强调色指示条（底栏在上沿、左栏在左沿），不用高饱和填充。
 * 图标用 Canvas 现画（不引图标库，D10 体积）。[counts]：每页正在进行的会话数，> 0 时在文字后面带一个小数字。
 */
@Composable
fun PillarBar(current: Pillar, onSelect: (Pillar) -> Unit, counts: Map<Pillar, Int> = emptyMap(), rail: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val line = scheme.outline.copy(alpha = 0.35f)
    if (rail) {
        Row(Modifier.fillMaxHeight().background(scheme.surface)) {
            Column(Modifier.width(PillarRailWidth).verticalScroll(rememberScrollState()).padding(vertical = 8.dp).selectableGroup()) {
                for (p in Pillar.entries) PillarItem(p, p == current, counts[p] ?: 0, true, Modifier.fillMaxWidth(), onSelect)
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(line))
        }
    } else {
        Column(Modifier.fillMaxWidth().background(scheme.surface)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(line))
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup()) {
                for (p in Pillar.entries) PillarItem(p, p == current, counts[p] ?: 0, false, Modifier.weight(1f), onSelect)
            }
        }
    }
}

/** 左栏的宽度：放得下「Terminal · 12」这样带计数的一行字。 */
private val PillarRailWidth = 88.dp

/**
 * 一级导航里的一项：图标在上、单行文字在下；点击区至少 56dp 高（> 48dp）。
 * 读屏念「已选中，设置，标签，第 4 个，共 4 个」；有进行中的会话时是「终端，2 个会话运行中」，不念「·」。
 */
@Composable
private fun PillarItem(p: Pillar, on: Boolean, count: Int, rail: Boolean, modifier: Modifier, onSelect: (Pillar) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val accent = scheme.primary
    val color = if (on) accent else scheme.onSurfaceVariant
    val label = pillarLabel(p)
    Column(
        modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(Ui.RadiusLarge))
            .selectable(selected = on, role = Role.Tab) { onSelect(p) }
            .semantics { contentDescription = if (count > 0) label + ", " + tx(R.string.notif_sessions, count) else label }
            .drawBehind {
                if (on) {
                    val t = 2.dp.toPx()
                    if (rail) {
                        val inset = 14.dp.toPx()
                        drawLine(accent, Offset(t / 2, inset), Offset(t / 2, size.height - inset), t, StrokeCap.Round)
                    } else {
                        val half = 24.dp.toPx()
                        drawLine(accent, Offset(size.width / 2 - half, t / 2), Offset(size.width / 2 + half, t / 2), t, StrokeCap.Round)
                    }
                }
            }
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(Ui.RadiusSmall))
                .background(if (on) accent.copy(alpha = 0.14f) else Color.Transparent)
                .padding(horizontal = 14.dp, vertical = 3.dp),
        ) {
            PillarIcon(p, color, Modifier.size(20.dp).clearAndSetSemantics { })
        }
        Text(
            if (count > 0) "$label · $count" else label,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, start = 2.dp, end = 2.dp).clearAndSetSemantics { },
        )
    }
}

fun pillarLabel(p: Pillar): String = when (p) {
    Pillar.Terminal -> tx(R.string.pillar_terminal)
    Pillar.Remote -> tx(R.string.pillar_remote)
    Pillar.Files -> tx(R.string.pillar_files)
    Pillar.Settings -> tx(R.string.settings)
}

/** 四个底栏图标：终端（提示符 >_）、远控（显示器）、文件（文件夹）、设置（齿轮）。20dp 画布，线宽 1.6dp，单色线性。 */
@Composable
private fun PillarIcon(p: Pillar, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 20f
        val stroke = Stroke(width = 1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (p) {
            Pillar.Terminal -> terminalIcon(color, u, stroke)
            Pillar.Remote -> remoteIcon(color, u, stroke)
            Pillar.Files -> filesIcon(color, u, stroke)
            Pillar.Settings -> settingsIcon(color, u, stroke)
        }
    }
}

/** 齿轮：六个齿的轮廓（齿顶半径 8.3、齿根 6.2）+ 中心孔，和另外三个图标同一线宽、同一圆角接头。 */
internal fun DrawScope.settingsIcon(c: Color, u: Float, stroke: Stroke) {
    val gear = Path()
    for (i in 0 until 24) {
        // 每个齿 4 个点：齿顶两角（±12°）、齿根两角（21° / 39°）
        val k = i % 4
        val deg = (i / 4) * 60 + when (k) {
            0 -> -12
            1 -> 12
            2 -> 21
            else -> 39
        }
        val a = Math.toRadians(deg.toDouble())
        val r = (if (k < 2) 8.3f else 6.2f) * u
        val x = 10f * u + r * sin(a).toFloat()
        val y = 10f * u - r * cos(a).toFloat()
        if (i == 0) gear.moveTo(x, y) else gear.lineTo(x, y)
    }
    gear.close()
    drawPath(gear, c, style = stroke)
    drawCircle(c, 2.5f * u, Offset(10f * u, 10f * u), style = stroke)
}

internal fun DrawScope.terminalIcon(c: Color, u: Float, stroke: Stroke) {
    drawRoundRect(c, Offset(1.5f * u, 3f * u), Size(17f * u, 14f * u), CornerRadius(2.5f * u), style = stroke)
    val chevron = Path().apply {
        moveTo(5f * u, 7.5f * u)
        lineTo(8f * u, 10f * u)
        lineTo(5f * u, 12.5f * u)
    }
    drawPath(chevron, c, style = stroke)
    drawLine(c, Offset(10f * u, 13f * u), Offset(14.5f * u, 13f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
}

internal fun DrawScope.remoteIcon(c: Color, u: Float, stroke: Stroke) {
    drawRoundRect(c, Offset(1.5f * u, 2.5f * u), Size(17f * u, 11.5f * u), CornerRadius(2f * u), style = stroke)
    drawLine(c, Offset(10f * u, 14f * u), Offset(10f * u, 17f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
    drawLine(c, Offset(6f * u, 17.5f * u), Offset(14f * u, 17.5f * u), strokeWidth = stroke.width, cap = StrokeCap.Round)
}

internal fun DrawScope.filesIcon(c: Color, u: Float, stroke: Stroke) {
    val folder = Path().apply {
        moveTo(2f * u, 5f * u)
        lineTo(2f * u, 16f * u)
        quadraticTo(2f * u, 17f * u, 3f * u, 17f * u)
        lineTo(17f * u, 17f * u)
        quadraticTo(18f * u, 17f * u, 18f * u, 16f * u)
        lineTo(18f * u, 7.5f * u)
        quadraticTo(18f * u, 6.5f * u, 17f * u, 6.5f * u)
        lineTo(9.5f * u, 6.5f * u)
        lineTo(7.8f * u, 4f * u)
        lineTo(3f * u, 4f * u)
        quadraticTo(2f * u, 4f * u, 2f * u, 5f * u)
        close()
    }
    drawPath(folder, c, style = stroke)
}

/** 危险操作的二次确认：标题 + 后果说明 + 红色确认 / 取消。 */
@Composable
fun ConfirmDialog(title: String, detail: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = {
            TextButton({
                onDismiss()
                onConfirm()
            }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
    )
}
