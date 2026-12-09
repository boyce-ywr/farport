package com.ywr.farport.ui.tabs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.ui.MinTouch
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.shell.Badge
import com.ywr.farport.ui.shell.Ui
import com.ywr.farport.ui.shell.filesIcon
import com.ywr.farport.ui.shell.remoteIcon
import com.ywr.farport.ui.shell.terminalIcon
import com.ywr.farport.ui.theme.MonoFamily
import com.ywr.farport.ui.theme.WpTheme

/**
 * 标签条 / 左栏 / 面板里的一项（方案 A，docs/design/tabs/tabs-spec.md）。
 * [name] 已按别名 → 主机名 → 本机终端取好并去过重；[address] 是 `user@host` 一类的元信息（只进面板与会话头，不进标签）。
 */
@Immutable
data class TabItem(
    val id: String,
    val kind: SessionKind,
    val name: String,
    val status: SessionStatus,
    val statusText: String,
    val address: String? = null,
    val hasHost: Boolean = false,
)

/** 标签层的回调。关闭一律交给 [onClose]（即 `fix/close-session` 的关闭逻辑），这里不决定关完去哪。 */
class TabActions(
    val onSelect: (TabItem) -> Unit,
    val onClose: (TabItem) -> Unit,
    val onMenu: (TabItem, TabMenu) -> Unit,
    val onAll: () -> Unit,
)

fun kindLabel(kind: SessionKind): String = when (kind) {
    SessionKind.Terminal -> tx(R.string.tabs_group_terminal)
    SessionKind.Remote -> tx(R.string.tabs_group_remote)
    SessionKind.Files -> tx(R.string.tabs_group_files)
}

fun statusLabel(status: SessionStatus): String = when (status) {
    SessionStatus.Connected -> tx(R.string.tabs_state_connected)
    SessionStatus.Connecting -> tx(R.string.tabs_state_connecting)
    SessionStatus.Disconnected -> tx(R.string.tabs_state_disconnected)
    SessionStatus.Idle -> tx(R.string.tabs_state_idle)
}

fun menuLabel(m: TabMenu): String = when (m) {
    TabMenu.Reconnect -> tx(R.string.tabs_menu_reconnect)
    TabMenu.EditConnection -> tx(R.string.tabs_menu_edit)
    TabMenu.CopyAddress -> tx(R.string.tabs_menu_copy)
    TabMenu.CloseOthers -> tx(R.string.tabs_menu_close_others)
    TabMenu.Close -> tx(R.string.tabs_menu_close)
}

/**
 * 类型图标（18dp，和底栏同一组图形）+ 右下角的状态标记（10dp：● ◉ × ○）。
 * [behind] 是图标所在的底色：标记先画一圈它，跟图标线条分开。[status] 为 null 时只画图标。
 */
@Composable
fun KindIcon(kind: SessionKind, status: SessionStatus?, tint: Color, behind: Color, modifier: Modifier = Modifier) {
    val look = status?.let { SessionStatuses.look(it, WpTheme.extras.chrome, MaterialTheme.colorScheme.onSurfaceVariant) }
    Canvas(modifier.size(18.dp).clearAndSetSemantics { }) {
        val u = size.minDimension / 20f
        val stroke = Stroke(width = 1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            SessionKind.Terminal -> terminalIcon(tint, u, stroke)
            SessionKind.Remote -> remoteIcon(tint, u, stroke)
            SessionKind.Files -> filesIcon(tint, u, stroke)
        }
        if (look != null) statusMark(look, behind, Offset(size.width + 1.dp.toPx(), size.height - 2.dp.toPx()))
    }
}

/** 状态标记：画在 [center] 处、直径 10dp；形状见 [StatusShape]。静态绘制，不做动画（D10）。 */
private fun DrawScope.statusMark(look: StatusLook, behind: Color, center: Offset) {
    val v = 1.dp.toPx()
    drawCircle(behind, radius = 4.6f * v, center = center)
    when (look.shape) {
        StatusShape.Dot -> drawCircle(look.color, radius = 3.4f * v, center = center)
        StatusShape.Target -> {
            drawCircle(look.color, radius = 3f * v, center = center, style = Stroke(1.4f * v))
            drawCircle(look.color, radius = 1.1f * v, center = center)
        }
        StatusShape.Cross -> {
            val d = 2.4f * v
            drawLine(look.color, Offset(center.x - d, center.y - d), Offset(center.x + d, center.y + d), 1.6f * v, StrokeCap.Round)
            drawLine(look.color, Offset(center.x + d, center.y - d), Offset(center.x - d, center.y + d), 1.6f * v, StrokeCap.Round)
        }
        StatusShape.Ring -> drawCircle(look.color, radius = 3f * v, center = center, style = Stroke(1.4f * v))
    }
}

/** 「全部会话」等处用的 16dp 网格图标。 */
@Composable
private fun GridIcon(tint: Color) {
    Canvas(Modifier.size(16.dp).clearAndSetSemantics { }) {
        val v = 1.dp.toPx()
        val s = Stroke(1.5f * v)
        for (x in listOf(1.5f, 9.5f)) for (y in listOf(1.5f, 9.5f)) {
            drawRoundRect(
                tint, Offset(x * v, y * v), androidx.compose.ui.geometry.Size(5f * v, 5f * v),
                androidx.compose.ui.geometry.CornerRadius(1.2f * v), style = s,
            )
        }
    }
}

private fun tabDescription(item: TabItem, index: Int, count: Int): String =
    tx(R.string.a11y_session_tab, kindLabel(item.kind), item.name, statusLabel(item.status), index + 1, count)

/** 「关闭 X」的读屏说法。文件位置常和它的终端同名（都叫 prod-web），所以带上类型：「关闭 文件 prod-web」。 */
private fun closeLabel(item: TabItem): String =
    tx(R.string.a11y_close_named, if (item.kind == SessionKind.Files) kindLabel(item.kind) + " " + item.name else item.name)

/** 读屏的「关闭」自定义动作：TalkBack 的动作菜单里直接关，不用去找 ×。 */
private fun closeAction(item: TabItem, actions: TabActions) =
    CustomAccessibilityAction(closeLabel(item)) { actions.onClose(item); true }

/** 长按菜单：按 [TabMenus.items] 出项，「关闭」用错误色。 */
@Composable
private fun TabMenuPopup(open: Boolean, item: TabItem, count: Int, actions: TabActions, onDismiss: () -> Unit) {
    // 第一次长按之前不把 DropdownMenu 放进组合（关着也要建几份状态，面板、标签条每一项都带一个）；
    // 打开过就一直留着，收起动画照常。不用 State：open 一变本来就会重组到这里
    val everOpened = remember { booleanArrayOf(false) }
    if (open) everOpened[0] = true
    if (!everOpened[0]) return
    val scheme = MaterialTheme.colorScheme
    DropdownMenu(open, onDismissRequest = onDismiss) {
        for (m in TabMenus.items(item.kind, item.status, item.hasHost, count)) {
            DropdownMenuItem(
                { Text(menuLabel(m), color = if (m == TabMenu.Close) scheme.error else scheme.onSurface) },
                onClick = {
                    onDismiss()
                    actions.onMenu(item, m)
                },
            )
        }
    }
}

// ─────────────────────────────── 标签条（手机竖屏） ───────────────────────────────

/**
 * 方案 A 的标签条：`surface` 底、48dp 高；选中标签用终端同色的 `background` 底 + 2dp 强调色下划线，只有它带 ×。
 * 标签可横滑，选中的自己滚进可见范围；右端固定「全部会话」按钮，放不下时数字变强调色。会话少于 2 个时不出现。
 */
@Composable
fun SessionStrip(items: List<TabItem>, activeId: String?, actions: TabActions, modifier: Modifier = Modifier) {
    if (!TabMetrics.showStrip(items.size)) return
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth().background(scheme.surface)) {
        val scroll = rememberScrollState()
        // 按最小宽估算（量出来之前的第一帧就对）+ 实际量出来要横滑（名字长时第 3 个就可能放不下）
        val overflow = TabMetrics.overflows(maxWidth.value.toInt(), items.size) || scroll.maxValue > 0
        Column {
            Row(Modifier.fillMaxWidth().height(TabMetrics.STRIP_HEIGHT.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(scroll)) {
                    items.forEachIndexed { i, item ->
                        key(item.id) { StripTab(item, i, items.size, item.id == activeId, actions) }
                    }
                }
                Box(Modifier.width(1.dp).height(24.dp).background(scheme.outline))
                AllButton(items.size, overflow, actions.onAll)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outline))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StripTab(item: TabItem, index: Int, count: Int, active: Boolean, actions: TabActions) {
    val scheme = MaterialTheme.colorScheme
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(active) { if (active) bring.bringIntoView() }
    var menu by remember { mutableStateOf(false) }
    val accent = scheme.primary
    Box {
        Row(
            Modifier
                .bringIntoViewRequester(bring)
                .height(TabMetrics.STRIP_HEIGHT.dp)
                .widthIn(min = TabMetrics.TAB_MIN_WIDTH.dp, max = TabMetrics.TAB_MAX_WIDTH.dp + if (active) MinTouch else 0.dp)
                .background(if (active) scheme.background else Color.Transparent)
                .then(
                    if (active) {
                        Modifier.drawBehind {
                            val inset = 10.dp.toPx()
                            val h = 2.dp.toPx()
                            drawLine(accent, Offset(inset, size.height - h / 2), Offset(size.width - inset, size.height - h / 2), h, StrokeCap.Round)
                        }
                    } else Modifier,
                )
                .combinedClickable(
                    onLongClickLabel = tx(R.string.a11y_more_actions),
                    onLongClick = { menu = true },
                    onClick = { actions.onSelect(item) },
                )
                .semantics {
                    role = Role.Tab
                    selected = active
                    contentDescription = tabDescription(item, index, count)
                    customActions = listOf(closeAction(item, actions))
                }
                .padding(start = 12.dp, end = if (active) 0.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (active) scheme.onSurface else scheme.onSurfaceVariant
            Row(Modifier.weight(1f, fill = false).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
                KindIcon(item.kind, item.status, tint, if (active) scheme.background else scheme.surface)
                Spacer(Modifier.width(8.dp))
                Text(item.name, style = MaterialTheme.typography.bodyMedium, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (active) CloseBox(item, actions)
        }
        TabMenuPopup(menu, item, count, actions) { menu = false }
    }
}

/** 选中标签 / 左栏选中行 / 面板行尾的 ×：48×48dp 的点击区。 */
@Composable
private fun CloseBox(item: TabItem, actions: TabActions) {
    val label = closeLabel(item)
    Box(
        Modifier
            .size(MinTouch)
            .clickable(role = Role.Button, onClickLabel = label) { actions.onClose(item) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text("✕", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
    }
}

@Composable
private fun AllButton(count: Int, overflow: Boolean, onClick: () -> Unit) {
    val tint = if (overflow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val label = tx(R.string.a11y_all_sessions, count)
    Row(
        Modifier
            .width(TabMetrics.ALL_BUTTON_WIDTH.dp)
            .height(TabMetrics.STRIP_HEIGHT.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = label
            },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GridIcon(tint)
        Spacer(Modifier.width(4.dp))
        Text("$count", style = MaterialTheme.typography.bodySmall, color = tint)
    }
}

// ─────────────────────────────── 左栏（平板 / 横屏） ───────────────────────────────

/**
 * 宽屏（≥ 600dp，含手机横屏）时标签竖排贴左栏：208dp、`surface` 底；选中行 `background` 底 + 左侧 3dp 强调色竖条 + ×；
 * 最底一行「全部会话 · N」。规则与 [SessionStrip] 相同。
 */
@Composable
fun SessionRail(items: List<TabItem>, activeId: String?, actions: TabActions, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.width(TabMetrics.RAIL_WIDTH.dp).fillMaxHeight().background(scheme.surface)) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                items.forEachIndexed { i, item ->
                    key(item.id) { RailTab(item, i, items.size, item.id == activeId, actions) }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outline))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(TabMetrics.STRIP_HEIGHT.dp)
                    .clickable(role = Role.Button, onClick = actions.onAll)
                    .clearAndSetSemantics {
                        role = Role.Button
                        contentDescription = tx(R.string.a11y_all_sessions, items.size)
                    }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GridIcon(scheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(tx(R.string.tabs_all_sessions_count, items.size), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(scheme.outline))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailTab(item: TabItem, index: Int, count: Int, active: Boolean, actions: TabActions) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val accent = scheme.primary
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(TabMetrics.STRIP_HEIGHT.dp)
                .background(if (active) scheme.background else Color.Transparent)
                .then(
                    if (active) {
                        Modifier.drawBehind {
                            val w = 3.dp.toPx()
                            val inset = 10.dp.toPx()
                            drawLine(accent, Offset(w / 2, inset), Offset(w / 2, size.height - inset), w, StrokeCap.Round)
                        }
                    } else Modifier,
                )
                .combinedClickable(
                    onLongClickLabel = tx(R.string.a11y_more_actions),
                    onLongClick = { menu = true },
                    onClick = { actions.onSelect(item) },
                )
                .semantics {
                    role = Role.Tab
                    selected = active
                    contentDescription = tabDescription(item, index, count)
                    customActions = listOf(closeAction(item, actions))
                }
                .padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (active) scheme.onSurface else scheme.onSurfaceVariant
            Row(Modifier.weight(1f).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
                KindIcon(item.kind, item.status, tint, if (active) scheme.background else scheme.surface)
                Spacer(Modifier.width(10.dp))
                Text(item.name, style = MaterialTheme.typography.bodyMedium, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (active) CloseBox(item, actions) else Spacer(Modifier.width(12.dp))
        }
        TabMenuPopup(menu, item, count, actions) { menu = false }
    }
}

/**
 * 会话页的外框：窄屏 = 顶上 [SessionStrip]；宽屏（≥ 600dp）= 左侧 [SessionRail]（只有一个会话时也不出左栏）。
 * [content] 是会话本身（终端）。
 */
@Composable
fun SessionFrame(
    items: List<TabItem>,
    activeId: String?,
    actions: TabActions,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val rail = TabMetrics.useRail(maxWidth.value.toInt()) && TabMetrics.showStrip(items.size)
        if (rail) {
            Row(Modifier.fillMaxWidth()) {
                SessionRail(items, activeId, actions)
                content(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                SessionStrip(items, activeId, actions)
                content(Modifier.weight(1f))
            }
        }
    }
}

// ─────────────────────────────── 「全部会话」面板 ───────────────────────────────

/**
 * 「全部会话」底部面板：按 终端 → 远控 → 文件 分组，组内最近用过在前（[recency]：越大越近，null = 没切到过）；
 * 当前会话高亮 + 「当前」；行尾 × 直接关；长按出与标签相同的菜单；有已断开的会话时底部给「关闭已断开的会话」。
 * 只有遮罩、不模糊（D11 / D10）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllSessionsSheet(
    items: List<TabItem>,
    activeId: String?,
    recency: (String) -> Int?,
    actions: TabActions,
    onNew: () -> Unit,
    onCloseDisconnected: (List<TabItem>) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sessionCount = items.count { it.kind != SessionKind.Files }
    val groups = SessionPanel.groups(items.mapIndexed { i, it -> PanelItem(it.id, it.kind, recency(it.id), i) })
    val byId = items.associateBy { it.id }
    val selected = SessionPanel.selected(items.map { PanelItem(it.id, it.kind, null, 0) }, activeId)
    val disconnected = items.filter { it.kind != SessionKind.Files && it.status == SessionStatus.Disconnected }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        sheetMaxWidth = 640.dp,
        containerColor = scheme.surface,
        shape = RoundedCornerShape(topStart = Ui.RadiusLarge, topEnd = Ui.RadiusLarge),
        // 拖动条只是个视觉提示（收起靠返回键 / 点遮罩），不让读屏念 Material 自带的英文「Drag handle」
        dragHandle = { BottomSheetDefaults.DragHandle(Modifier.clearAndSetSemantics { }) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tx(R.string.tabs_all_sessions_count, items.size),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                )
                TextAction(tx(R.string.tabs_new), emphasized = true, onClick = onNew)
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                for (g in groups) {
                    item(key = "g:" + g.kind.name) {
                        Text(
                            kindLabel(g.kind) + " · " + g.items.size,
                            modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    items(g.items, key = { it.id }) { p ->
                        val item = byId.getValue(p.id)
                        PanelRow(item, item.id == selected, sessionCount, actions)
                    }
                }
            }
            if (disconnected.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(scheme.outline))
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextAction(tx(R.string.tabs_close_disconnected, disconnected.size), color = scheme.error) { onCloseDisconnected(disconnected) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PanelRow(item: TabItem, current: Boolean, sessionCount: Int, actions: TabActions) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val accent = scheme.primary
    val meta = listOfNotNull(item.address, item.statusText.takeIf { it.isNotBlank() }).joinToString(" · ")
    Box(Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(Ui.RadiusLarge))
                .background(if (current) scheme.surfaceVariant else Color.Transparent)
                .then(
                    if (current) {
                        Modifier.drawBehind {
                            val w = 3.dp.toPx()
                            val inset = 12.dp.toPx()
                            drawLine(accent, Offset(w / 2, inset), Offset(w / 2, size.height - inset), w, StrokeCap.Round)
                        }
                    } else Modifier,
                )
                .combinedClickable(
                    onLongClickLabel = tx(R.string.a11y_more_actions),
                    onLongClick = { menu = true },
                    onClick = { actions.onSelect(item) },
                )
                .semantics {
                    selected = current
                    contentDescription = tx(R.string.a11y_panel_row, kindLabel(item.kind), item.name, statusLabel(item.status)) +
                        if (current) tx(R.string.a11y_current_suffix) else ""
                    customActions = listOf(closeAction(item, actions))
                }
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
                KindIcon(item.kind, item.status, scheme.onSurface, if (current) scheme.surfaceVariant else scheme.surface)
                Column(Modifier.weight(1f).padding(start = 14.dp, top = 6.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            item.name, modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (current) Badge(tx(R.string.tabs_current), modifier = Modifier.padding(start = 6.dp))
                    }
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            CloseBox(item, actions)
        }
        TabMenuPopup(menu, item, sessionCount, actions) { menu = false }
    }
}
