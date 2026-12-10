package com.ywr.farport.ui.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.feature.files.FavoriteHooks
import com.ywr.farport.feature.files.FileTab
import com.ywr.farport.feature.files.FilesWorkspace
import kotlin.math.roundToInt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.data.Favorite
import com.ywr.farport.data.FavoriteValidity
import com.ywr.farport.data.Favorites
import com.ywr.farport.ui.MinTouch
import com.ywr.farport.ui.StatusDot
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.theme.MonoFamily
import com.ywr.farport.ui.theme.WpTheme

/** 收藏卡要画的一切：收藏本身、主机别名、是否失效、是不是「当前」、是否在连接。 */
class FavoriteView(
    val fav: Favorite,
    val hostLabel: String,
    val validity: FavoriteValidity,
    val active: Boolean,
    val busy: Boolean,
)

/**
 * 收藏的数据与操作：App 层实现**一份**（数据都在 `FavoriteRepository`），文件页与会话抽屉共用同一个对象、同一套组件，
 * 只是点开时落在哪不同（[open] 的 inDrawer）。同时也是文件页的星标 / 多选收藏开关（[FavoriteHooks]）。
 */
interface FavoritesModel : FavoriteHooks {
    val items: List<Favorite>
    val hintDismissed: Boolean
    fun hostLabel(f: Favorite): String
    fun validity(f: Favorite): FavoriteValidity

    /** 收藏所在位置此刻开着的标签（没开为 null）。 */
    fun tabFor(f: Favorite): FileTab?
    fun open(f: Favorite, inDrawer: Boolean)
    fun rename(f: Favorite)
    fun moveToFront(f: Favorite)
    fun remove(f: Favorite)

    /** 拖动排序松手：挪到第几位。 */
    fun move(f: Favorite, to: Int)

    /** 空态里的「收藏当前目录」。 */
    fun addHere(tab: FileTab)
    fun dismissHint()
}

/** 把收藏配上当前状态（哪张是「当前」、哪张在连接）。 */
fun favoriteViews(favorites: FavoritesModel, workspace: FilesWorkspace): List<FavoriteView> {
    val active = workspace.active
    val preview = workspace.previews.lastOrNull()
    return favorites.items.map { f ->
        val t = favorites.tabFor(f)
        FavoriteView(
            fav = f,
            hostLabel = favorites.hostLabel(f),
            validity = favorites.validity(f),
            // active 只在这里判一次空，后面整段都靠它；不能省：没开任何位置时 t 与 active 同为 null，t === active 也成立
            active = active != null && t === active && if (f.kind == Favorite.Kind.Dir) {
                FileListing.keyOf(if (active.loading) active.target else active.path) == f.path && active.error == null
            } else {
                preview != null && preview.backend === active.backend && FileListing.keyOf(preview.entry.path) == f.path
            },
            busy = t != null && t.connectStep != null,
        )
    }
}

/**
 * 收藏栏：有收藏时是单行紧凑 chip（最多 [Favorites.STRIP_MAX] 个）+ 末尾固定的「全部收藏 (N)」；
 * 还没有收藏、也没关过引导时是一行引导。文件页与会话抽屉共用。规格见 `docs/design/favorites/favorites-spec.md`。
 */
@Composable
@NonRestartableComposable
fun FavoritesBar(favorites: FavoritesModel, workspace: FilesWorkspace, canAdd: Boolean, inDrawer: Boolean = false) {
    if (favorites.items.isNotEmpty()) {
        FavoriteStrip(favoriteViews(favorites, workspace), favorites, inDrawer)
    } else if (!favorites.hintDismissed) {
        FavoriteHint(
            canAdd = canAdd,
            onAdd = { workspace.active?.let(favorites::addHere) },
            onDismiss = favorites::dismissHint,
        )
    }
}

@Composable
fun FavoriteStrip(views: List<FavoriteView>, model: FavoritesModel, inDrawer: Boolean) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = Ui.PagePadding - 4.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 单行、不换行、不横滑：最多 3 个，放不下的整个不摆（不画半截 chip），都在「全部收藏」里；「全部收藏」固定在最右
        FitRow(Modifier.weight(1f)) {
            views.take(Favorites.STRIP_MAX).forEachIndexed { i, v -> FavoriteChip(v, first = i == 0, model, inDrawer) }
        }
        // 「全部收藏 (N)」：比通用 TextAction 收紧左右留白，给 chip 多让一点位置；可点区域仍 ≥ 48dp
        Box(
            Modifier
                .heightIn(min = MinTouch)
                .widthIn(min = MinTouch)
                .clip(RoundedCornerShape(Ui.RadiusSmall))
                .clickable(role = Role.Button) { showAll = true }
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(tx(R.string.fav_all, views.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
    if (showAll) {
        FavoritesSheet(views, model, inDrawer, onDismiss = { showAll = false })
    }
}

/**
 * 一行里能完整放下几个就摆几个，后面的不摆（不画半截 chip）；第一个总会摆（极窄时被裁掉右边）。
 */
@Composable
@NonRestartableComposable
private fun FitRow(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.clipToBounds()) { measurables, c ->
        var x = 0
        val placed = ArrayList<androidx.compose.ui.layout.Placeable>()
        for ((i, m) in measurables.withIndex()) {
            // chip 的名称与主机都已按字数截过，按自然宽度量；放不下的（第一个除外）整个不摆
            val p = m.measure(Constraints(maxHeight = c.maxHeight))
            if (i > 0 && x + p.width > c.maxWidth) break
            placed += p
            x += p.width
        }
        val h = placed.maxOfOrNull { it.height } ?: 0
        layout(x.coerceIn(c.minWidth, c.maxWidth), h) {
            var px = 0
            for (p in placed) {
                p.placeRelative(px, (h - p.height) / 2)
                px += p.width
            }
        }
    }
}

/** 读屏一句：「收藏 deploy，prod-web 的目录 /srv/deploy」（失效的再补一句原因）。 */
private fun spokenOf(v: FavoriteView): String {
    val f = v.fav
    val base = tx(if (f.kind == Favorite.Kind.Dir) R.string.fav_a11y_dir else R.string.fav_a11y_file, f.displayName, v.hostLabel, f.path)
    return when (v.validity) {
        FavoriteValidity.Ok -> base
        FavoriteValidity.HostGone -> base + ", " + tx(R.string.fav_host_gone)
        FavoriteValidity.TreeRevoked -> base + ", " + tx(R.string.fav_tree_revoked)
    }
}

/** 单行紧凑 chip：`★ 名称 [主机]`，视觉 34dp、可点 48dp；长按出菜单。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteChip(v: FavoriteView, first: Boolean, model: FavoritesModel, inDrawer: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val f = v.fav
    val dead = v.validity != FavoriteValidity.Ok
    var menu by remember { mutableStateOf(false) }
    val spoken = spokenOf(v)
    val shape = RoundedCornerShape(Ui.RadiusSmall)
    Box {
        Box(
            Modifier
                .heightIn(min = MinTouch)
                .clip(shape)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = tx(R.string.a11y_open),
                    onLongClickLabel = tx(R.string.fav_a11y_menu),
                    onLongClick = { menu = true },
                    onClick = { model.open(f, inDrawer) },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = spoken
                    selected = v.active
                }
                .padding(end = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .height(32.dp)
                    .alpha(if (dead) 0.45f else 1f)
                    .clip(shape)
                    .background(if (v.active) scheme.primary.copy(alpha = 0.14f) else scheme.surface)
                    .padding(start = 6.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StarMark(v, MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(4.dp))
                Text(
                    Favorites.clip(f.displayName, Favorites.CHIP_NAME_MAX),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (v.active) scheme.primary else scheme.onSurface,
                    textDecoration = if (dead) TextDecoration.LineThrough else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(5.dp))
                HostBadge(Favorites.clip(if (dead) tx(R.string.fav_host_gone) else v.hostLabel, Favorites.CHIP_HOST_MAX))
            }
        }
        FavoriteMenu(menu, v, first, model) { menu = false }
    }
}

/** chip 里的主机徽标：等宽小字、`surfaceVariant` 小圆角底。 */
@Composable
@NonRestartableComposable
private fun HostBadge(text: String) {
    Text(
        text,
        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 4.dp, vertical = 1.dp),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** 收藏的长按菜单（chip 与面板行共用）：头一行是只读的「主机 · 完整路径」。 */
@Composable
@NonRestartableComposable
private fun FavoriteMenu(expanded: Boolean, v: FavoriteView, first: Boolean, model: FavoritesModel, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val f = v.fav
    val dead = v.validity != FavoriteValidity.Ok
    DropdownMenu(expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = {
                Text(
                    v.hostLabel + " · " + f.path,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            enabled = false,
            onClick = {},
        )
        // 0 重命名 / 1 移到最前 / 2 删除收藏（失效的只能删；第一个不用「移到最前」）
        for (op in 0..2) {
            if (op == 0 && dead || op == 1 && first) continue
            DropdownMenuItem(
                text = {
                    Text(
                        tx(MENU_LABELS[op]),
                        color = if (op == 2) scheme.error else Color.Unspecified,
                    )
                },
                onClick = {
                    onDismiss()
                    when (op) {
                        0 -> model.rename(f)
                        1 -> model.moveToFront(f)
                        else -> model.remove(f)
                    }
                },
            )
        }
    }
}

private val MENU_LABELS = intArrayOf(R.string.fav_menu_rename, R.string.fav_menu_to_front, R.string.fav_menu_remove)

private val SheetRowHeight = 56.dp

/** 面板里拖动排序的状态：拖的是哪条、手指累计移动了多少。 */
private class FavDrag(val rowPx: Float) {
    var id by mutableStateOf<String?>(null)
    var dy by mutableFloatStateOf(0f)

    /** 从第 [from] 行拖到了第几行（按整行四舍五入，夹在列表里）。 */
    fun target(from: Int, count: Int): Int = (from + (dy / rowPx).roundToInt()).coerceIn(0, count - 1)

    fun reset() {
        id = null
        dy = 0f
    }
}

/**
 * 「全部收藏」面板：每行 56dp，点 = 打开；长按并拖动 = 调整顺序（拖着的那行浮起，落点画强调色描框，松手即保存）；
 * 行尾 ⋯ = 与 chip 相同的菜单。读屏用户用「上移 / 下移」自定义动作排序。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoritesSheet(views: List<FavoriteView>, model: FavoritesModel, inDrawer: Boolean, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val rowPx = with(LocalDensity.current) { SheetRowHeight.toPx() }
    val drag = remember(rowPx) { FavDrag(rowPx) }
    val from = views.indexOfFirst { it.fav.id == drag.id }
    val to = if (from < 0) -1 else drag.target(from, views.size)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        sheetMaxWidth = 640.dp,
        containerColor = scheme.surface,
        shape = RoundedCornerShape(topStart = Ui.RadiusLarge, topEnd = Ui.RadiusLarge),
        dragHandle = { BottomSheetDefaults.DragHandle(Modifier.clearAndSetSemantics { }) },
    ) {
        // 标题 +「长按拖动排序」小字（行尾的 ≡ 是同一个提示）
        Text(
            tx(R.string.fav_all_title, views.size),
            modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() },
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurface,
        )
        Text(
            tx(R.string.fav_drag_hint),
            modifier = Modifier.padding(horizontal = 20.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column {
                views.forEachIndexed { i, v ->
                    // 拖动时，被跨过的行让出一格
                    val shift = when {
                        from < 0 || i == from -> 0f
                        from < to && i in (from + 1)..to -> -rowPx
                        from > to && i in to until from -> rowPx
                        else -> 0f
                    }
                    val animated by animateFloatAsState(shift, label = "favShift")
                    FavoriteSheetRow(v, i, views.size, drag, if (i == from) drag.dy else animated, model) {
                        onDismiss()
                        model.open(v.fav, inDrawer)
                    }
                }
            }
            // 落位指示：目标格画一圈强调色描边 + 淡底
            if (to >= 0) {
                Box(
                    Modifier
                        .offset { IntOffset(0, (to * rowPx).roundToInt()) }
                        .padding(horizontal = 10.dp, vertical = 2.dp)
                        .fillMaxWidth()
                        .height(SheetRowHeight - 4.dp)
                        .clip(RoundedCornerShape(Ui.RadiusSmall))
                        .background(scheme.primary.copy(alpha = 0.08f))
                        .border(1.5.dp, scheme.primary, RoundedCornerShape(Ui.RadiusSmall)),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteSheetRow(
    v: FavoriteView,
    index: Int,
    count: Int,
    drag: FavDrag,
    offsetY: Float,
    model: FavoritesModel,
    onOpen: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val f = v.fav
    val dead = v.validity != FavoriteValidity.Ok
    val dragging = drag.id == f.id
    var menu by remember { mutableStateOf(false) }
    val spoken = spokenOf(v)
    val menuLabel = tx(R.string.fav_a11y_menu)
    val upLabel = tx(R.string.fav_a11y_move_up)
    val downLabel = tx(R.string.fav_a11y_move_down)
    Box(
        Modifier
            .offset { IntOffset(0, offsetY.roundToInt()) }
            .zIndex(if (dragging) 1f else 0f)
            .fillMaxWidth()
            .height(SheetRowHeight)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .shadow(if (dragging) 8.dp else 0.dp, RoundedCornerShape(Ui.RadiusSmall))
            .clip(RoundedCornerShape(Ui.RadiusSmall))
            .background(
                when {
                    dragging -> scheme.surfaceVariant
                    v.active -> scheme.primary.copy(alpha = 0.10f)
                    else -> scheme.surface
                },
            )
            // 点 = 打开；长按 = 菜单（读屏的长按动作也是它）。拖动手势挂在里层，先拿到事件：
            // 长按后一动就转成拖动排序（同时收起刚弹出的菜单），没动松手菜单留着
            .combinedClickable(
                role = Role.Button,
                onClickLabel = tx(R.string.a11y_open),
                onLongClickLabel = menuLabel,
                onLongClick = { menu = true },
                onClick = onOpen,
            )
            // 行的位置在拖动过程中不变（key 带上 index：排完序后按新位置重新挂手势）
            .pointerInput(f.id, index, count) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        drag.id = f.id
                        drag.dy = 0f
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        drag.dy += amount.y
                        menu = false
                    },
                    onDragEnd = {
                        val target = drag.target(index, count)
                        drag.reset()
                        if (target != index) model.move(f, target)
                    },
                    onDragCancel = drag::reset,
                )
            }
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
                selected = v.active
                customActions = buildList {
                    if (index > 0) add(CustomAccessibilityAction(upLabel) { model.move(f, index - 1); true })
                    if (index < count - 1) add(CustomAccessibilityAction(downLabel) { model.move(f, index + 1); true })
                }
            },
    ) {
        Row(Modifier.fillMaxSize().padding(start = 12.dp).alpha(if (dead) 0.45f else 1f), verticalAlignment = Alignment.CenterVertically) {
            StarMark(v, MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    f.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (v.active) scheme.primary else scheme.onSurface,
                    textDecoration = if (dead) TextDecoration.LineThrough else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when (v.validity) {
                        FavoriteValidity.HostGone -> tx(R.string.fav_host_gone)
                        FavoriteValidity.TreeRevoked -> tx(R.string.fav_tree_revoked)
                        FavoriteValidity.Ok -> v.hostLabel + " · " + Favorites.locationTail(f)
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            KindGlyph(f.kind, scheme.onSurfaceVariant)
            Box {
                Spacer(Modifier.width(16.dp))
                FavoriteMenu(menu, v, index == 0, model) { menu = false }
            }
            // 拖动把手：纯视觉提示（整行长按都能拖）
            Text("≡", Modifier.padding(end = 12.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
        }
    }
}

/** ★（失效时灰）；连接中换成琥珀状态点。chip 与面板行共用。 */
@Composable
@NonRestartableComposable
private fun StarMark(v: FavoriteView, style: androidx.compose.ui.text.TextStyle) {
    if (v.busy) {
        StatusDot(WpTheme.extras.chrome.busy)
    } else {
        val scheme = MaterialTheme.colorScheme
        Text("★", style = style, color = if (v.validity != FavoriteValidity.Ok) scheme.onSurfaceVariant else scheme.primary)
    }
}

/** 面板行右侧 14dp 的小图标：目录复用底栏「文件」的文件夹图形，文件是一张圆角纸。纯装饰（类型在读屏句子里说）。 */
@Composable
@NonRestartableComposable
private fun KindGlyph(kind: Favorite.Kind, color: Color) {
    Canvas(Modifier.size(14.dp)) {
        val u = size.minDimension / 20f
        val st = Stroke(width = 1.6f * u, join = StrokeJoin.Round)
        if (kind == Favorite.Kind.Dir) filesIcon(color, u, st)
        else drawRoundRect(color, Offset(4f * u, 2f * u), Size(12f * u, 16f * u), CornerRadius(2f * u), style = st)
    }
}

/**
 * 空态（还没有收藏、没关过引导）：一句话 + 「收藏当前目录」+ ✕。不弹整屏教程。
 */
@Composable
@NonRestartableComposable
fun FavoriteHint(canAdd: Boolean, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Ui.PagePadding, vertical = 2.dp)
            .clip(RoundedCornerShape(Ui.RadiusLarge))
            .background(scheme.surface)
            .heightIn(min = MinTouch)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Text("☆", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            tx(R.string.fav_hint), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (canAdd) TextAction(tx(R.string.fav_hint_add), emphasized = true, onClick = onAdd)
        TextAction("✕", description = tx(R.string.fav_hint_dismiss), color = scheme.onSurfaceVariant, onClick = onDismiss)
    }
}

/** 收藏相关的对话框。 */
sealed interface FavoriteDialog {
    class Rename(val fav: Favorite) : FavoriteDialog
    class Gone(val fav: Favorite, val validity: FavoriteValidity) : FavoriteDialog
    class Missing(val fav: Favorite, val hostLabel: String) : FavoriteDialog
}

@Composable
@NonRestartableComposable
fun FavoriteDialogs(
    dialog: FavoriteDialog,
    hostLabel: (Favorite) -> String,
    onDismiss: () -> Unit,
    onRename: (Favorite, String) -> Unit,
    onRemove: (Favorite) -> Unit,
    onOpenParent: (Favorite) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    when (dialog) {
        is FavoriteDialog.Rename -> {
            val f = dialog.fav
            var text by remember(f.id) { mutableStateOf(f.displayName) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(tx(R.string.fav_rename_title)) },
                text = {
                    Column {
                        OutlinedTextField(
                            text, { if (it.length <= Favorites.MAX_LABEL) text = it },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(tx(R.string.fav_rename_hint, Favorites.lastSegment(f.path)), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        Text(
                            hostLabel(f) + " · " + f.path,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                            color = scheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = { TextButton({ onRename(f, text) }) { Text(tx(R.string.save)) } },
                dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
            )
        }
        is FavoriteDialog.Gone -> {
            val tree = dialog.validity == FavoriteValidity.TreeRevoked
            ConfirmDialog(
                title = tx(if (tree) R.string.fav_tree_gone_title else R.string.fav_gone_title),
                detail = tx(if (tree) R.string.fav_tree_gone_text else R.string.fav_gone_text, dialog.fav.displayName),
                confirm = tx(R.string.fav_remove),
                onConfirm = { onRemove(dialog.fav) },
                onDismiss = onDismiss,
            )
        }
        is FavoriteDialog.Missing -> {
            val f = dialog.fav
            val dir = f.kind == Favorite.Kind.Dir
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(tx(if (dir) R.string.fav_missing_dir_title else R.string.fav_missing_file_title)) },
                text = { Text(tx(R.string.fav_missing_text, dialog.hostLabel, f.path)) },
                confirmButton = { TextButton({ onOpenParent(f) }) { Text(tx(if (dir) R.string.fav_open_parent else R.string.fav_open_folder)) } },
                dismissButton = { TextButton({ onRemove(f) }) { Text(tx(R.string.fav_remove), color = scheme.error) } },
            )
        }
    }
}
