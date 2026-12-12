package com.ywr.farport.feature.files

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.base.ClipText
import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.tx

/** 顶栏/工具条上的文字按钮，和终端状态条的 ChromeButton 同一个长相。 */
@Composable
internal fun ChromeAction(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    enabled: Boolean = true,
    /** 给读屏用：「‹」「＋」这类符号按钮要说人话。 */
    description: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // 可点范围不小于 48dp（M4 无障碍）；文字本身还是原来的大小
    Box(
        modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
                emphasized -> scheme.primary
                else -> scheme.onSurface
            },
            maxLines = 1,
        )
    }
}

/** 小标签（编码、语言、只读等）。 */
@Composable
internal fun Tag(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: (() -> Unit)? = null) {
    val label = @Composable { m: Modifier ->
        Text(
            text,
            modifier = m
                .clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (onClick == null) {
        label(modifier)
    } else {
        // 能点的标签：看上去还是小标签，可点范围撑到 48dp
        Box(
            modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { label(Modifier) }
    }
}

/** 空态 / 错误态 / 加载态的居中说明。 */
@Composable
internal fun CenterMessage(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    isError: Boolean = false,
    action: String? = null,
    /** 空态 / 错误态的小插画；加载中这类一闪而过的状态不带。 */
    art: FilesArt? = null,
    /** 连接 / 读取中：标题下方一条不定进度条。 */
    progress: Boolean = false,
    /** 第二个动作（如连不上时的「编辑主机」），排在 [action] 右边。 */
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    /** 报错发生在哪（哪台主机、哪个路径）：「复制报错」会带上，贴给别人时才知道说的是哪里。 */
    where: String? = null,
    onAction: () -> Unit = {},
) {
    // 报错：原因可以长按选中，旁边再给一个「复制报错」（标题 + 原因 + 位置 + 版本环境，一次拿全）
    val copyable = isError && detail != null
    val context = LocalContext.current
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (art != null) FilesIllustration(art, isError, Modifier.padding(bottom = 6.dp))
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            if (detail != null) {
                val text = @Composable {
                    Text(
                        detail,
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                if (copyable) Selectable(content = text) else text()
            }
            if (progress) {
                androidx.compose.material3.LinearProgressIndicator(
                    Modifier.padding(top = 14.dp).width(140.dp).height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline,
                )
            }
            if (secondary != null || copyable) {
                androidx.compose.foundation.layout.Row(Modifier.padding(top = 8.dp)) {
                    if (action != null) ChromeAction(action, emphasized = true, onClick = onAction)
                    if (secondary != null) ChromeAction(secondary, emphasized = true, onClick = onSecondary)
                    if (copyable) CopyErrorAction(title, detail, where, context)
                }
            } else if (action != null) {
                ChromeAction(action, Modifier.padding(top = 8.dp), emphasized = true, onClick = onAction)
            }
        }
    }
}

/**
 * 双指捏合缩放，**不拦截单指滚动**：只有两根手指都按下时才消费事件，
 * 所以可以直接套在 LazyColumn / 横向滚动容器外面（文本字号、PDF 缩放都用它）。
 */
internal fun Modifier.pinchZoom(onZoom: (factor: Float) -> Unit, onEnd: () -> Unit = {}): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var zoomed = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) {
                    onZoom(zoom)
                    zoomed = true
                }
                event.changes.forEach { it.consume() }
            }
            if (pressed == 0) break
        }
        if (zoomed) onEnd()
    }
}

/** 「复制报错」：把 [ClipText.errorReport] 的全文放进剪贴板。 */
@Composable
internal fun CopyErrorAction(title: String, detail: String?, where: String?, context: android.content.Context = LocalContext.current) {
    ChromeAction(tx(R.string.fm_copy_error)) {
        context.copyText("error", ClipText.errorReport(title, detail, where), tx(R.string.fm_copied))
    }
}

/**
 * 这块内容里的文字可以长按选中，选中后的浮层只有 复制 / 全选（[inAppTextMenu]）。
 *
 * 凡是用户可能想抄走的文字（报错原文、指纹、公钥、地址、路径、版本号…）都包一层它；
 * 自带菜单白名单，所以放在对话框、底部面板这些独立窗口里也不会冒出系统的「智能文本操作」。
 * 里面的按钮照常能点；整行可点的列表行不要包（长按归行自己的菜单）。
 */
@Composable
fun Selectable(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SelectionContainer(modifier.inAppTextMenu(), content = content)
}

/**
 * 这棵子树里，文字选中后的菜单只保留 剪切 / 复制 / 粘贴 / 全选。
 *
 * 默认菜单会带上平台的「智能文本操作」（选中日期、网址、电话，多出一个按钮把内容交给日历 / 浏览器 / 拨号盘）
 * 和别的应用注册的「处理文字」入口（翻译之类）。文件管理里的一切都应该留在应用内，所以用白名单滤掉。
 * 对话框是独立的窗口，需要在对话框内容上单独再加一次。
 */
fun Modifier.inAppTextMenu(): Modifier = filterTextContextMenuComponents { component ->
    val key = component.key
    key == TextContextMenuKeys.CopyKey || key == TextContextMenuKeys.SelectAllKey ||
        key == TextContextMenuKeys.CutKey || key == TextContextMenuKeys.PasteKey
}
