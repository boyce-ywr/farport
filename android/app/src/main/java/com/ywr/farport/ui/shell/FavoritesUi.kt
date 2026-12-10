package com.ywr.farport.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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

/** 收藏条的回调（长按菜单里的各项）。 */
class FavoriteStripActions(
    val onOpen: (Favorite) -> Unit,
    val onRename: (Favorite) -> Unit,
    val onMoveToFront: (Favorite) -> Unit,
    val onCopyPath: (Favorite) -> Unit,
    val onRemove: (Favorite) -> Unit,
)

/**
 * 位置栏上方的收藏条（设计稿 A）：横向一排两行的收藏卡。规格见 `docs/design/favorites/favorites-spec.md`。
 */
@Composable
fun FavoriteStrip(views: List<FavoriteView>, actions: FavoriteStripActions) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Ui.PagePadding - 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        views.forEachIndexed { i, v -> FavoriteChip(v, first = i == 0, actions) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteChip(v: FavoriteView, first: Boolean, actions: FavoriteStripActions) {
    val scheme = MaterialTheme.colorScheme
    val f = v.fav
    val dead = v.validity != FavoriteValidity.Ok
    var menu by remember { mutableStateOf(false) }
    val meta = when (v.validity) {
        FavoriteValidity.HostGone -> tx(R.string.fav_host_gone)
        FavoriteValidity.TreeRevoked -> tx(R.string.fav_tree_revoked)
        FavoriteValidity.Ok -> v.hostLabel + " · " + Favorites.locationTail(f)
    }
    val spoken = tx(if (f.kind == Favorite.Kind.Dir) R.string.fav_a11y_dir else R.string.fav_a11y_file, f.displayName, v.hostLabel, f.path) +
        if (dead) ", $meta" else ""
    val shape = RoundedCornerShape(Ui.RadiusSmall)
    Box {
        Box(
            Modifier
                .heightIn(min = MinTouch)
                .clip(shape)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = tx(R.string.fav_a11y_open),
                    onLongClickLabel = tx(R.string.fav_a11y_menu),
                    onLongClick = { menu = true },
                    onClick = { actions.onOpen(f) },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = spoken
                    selected = v.active
                }
                .padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .widthIn(max = 220.dp)
                    .height(44.dp)
                    .alpha(if (dead) 0.45f else 1f)
                    .clip(shape)
                    .background(if (v.active) scheme.primary.copy(alpha = 0.14f) else scheme.surface)
                    .then(if (v.active) Modifier else Modifier.border(1.dp, scheme.outline, shape))
                    .padding(start = 9.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "★",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (dead) scheme.onSurfaceVariant else scheme.primary,
                )
                Spacer(Modifier.width(7.dp))
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        f.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = MaterialTheme.typography.bodySmall.lineHeight),
                        color = if (v.active) scheme.primary else scheme.onSurface,
                        textDecoration = if (dead) TextDecoration.LineThrough else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 连接中：类型图标换成与位置标签同款的琥珀状态点
                if (v.busy) StatusDot(WpTheme.extras.chrome.busy) else KindGlyph(f.kind, scheme.onSurfaceVariant)
            }
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            // 菜单头：完整的「主机 · 路径」，只读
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
            fun item(label: String, danger: Boolean = false, run: (Favorite) -> Unit) = @Composable {
                DropdownMenuItem(
                    text = { Text(label, color = if (danger) scheme.error else Color.Unspecified) },
                    onClick = {
                        menu = false
                        run(f)
                    },
                )
            }
            if (!dead) item(tx(R.string.fav_menu_rename), run = actions.onRename)()
            if (!first) item(tx(R.string.fav_menu_to_front), run = actions.onMoveToFront)()
            if (!dead) item(tx(R.string.fav_menu_copy_path), run = actions.onCopyPath)()
            item(tx(R.string.fav_menu_remove), danger = true, run = actions.onRemove)()
        }
    }
}

/** 卡片右侧 12dp 的线性小图标：目录 = 文件夹，文件 = 文档。纯装饰（类型在读屏句子里说）。 */
@Composable
private fun KindGlyph(kind: Favorite.Kind, color: Color) {
    Canvas(Modifier.size(12.dp)) {
        val u = size.width / 12f
        val p = Path()
        if (kind == Favorite.Kind.Dir) {
            p.moveTo(1f * u, 2.5f * u); p.lineTo(4.5f * u, 2.5f * u); p.lineTo(5.7f * u, 3.8f * u)
            p.lineTo(11f * u, 3.8f * u); p.lineTo(11f * u, 10f * u); p.lineTo(1f * u, 10f * u); p.close()
        } else {
            p.moveTo(2.5f * u, 1f * u); p.lineTo(7f * u, 1f * u); p.lineTo(9.5f * u, 3.5f * u)
            p.lineTo(9.5f * u, 11f * u); p.lineTo(2.5f * u, 11f * u); p.close()
            p.moveTo(7f * u, 1f * u); p.lineTo(7f * u, 3.5f * u); p.lineTo(9.5f * u, 3.5f * u)
        }
        drawPath(p, color, style = Stroke(width = 1.3f * u, join = StrokeJoin.Round))
    }
}

/**
 * 空态（还没有收藏、没关过引导）：一句话 + 「收藏当前目录」+ ✕。不弹整屏教程。
 */
@Composable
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
    data class Rename(val fav: Favorite) : FavoriteDialog
    data class Gone(val fav: Favorite, val validity: FavoriteValidity) : FavoriteDialog
    data class Missing(val fav: Favorite, val hostLabel: String) : FavoriteDialog
}

@Composable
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
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(tx(if (tree) R.string.fav_tree_gone_title else R.string.fav_gone_title)) },
                text = { Text(tx(if (tree) R.string.fav_tree_gone_text else R.string.fav_gone_text, dialog.fav.displayName)) },
                confirmButton = { TextButton({ onRemove(dialog.fav) }) { Text(tx(R.string.fav_remove), color = scheme.error) } },
                dismissButton = { TextButton(onDismiss) { Text(tx(R.string.fav_keep)) } },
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
