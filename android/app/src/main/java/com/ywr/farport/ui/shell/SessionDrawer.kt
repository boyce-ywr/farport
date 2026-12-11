package com.ywr.farport.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.FilesScreen
import com.ywr.farport.feature.files.LocationHooks
import com.ywr.farport.feature.files.TerminalHooks
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.ui.TextAction

/**
 * 会话内的文件抽屉（D17）：从底部拉起，盖住终端 / 桌面的下 3/4，上面留一截会话可见；不和终端分屏抢地方。
 * 系统返回键先在文件里逐级返回，到根了再收起抽屉（`FilesScreen` 的返回处理 → [onClose]）。
 */
@Composable
fun BoxScope.FilesDrawer(
    open: Boolean,
    title: String,
    workspace: FilesWorkspace?,
    onClose: () -> Unit,
    /** 与文件页同一份收藏（同一组件）；点收藏在抽屉里就地跳转。 */
    favorites: FavoritesModel? = null,
    location: LocationHooks? = null,
    terminal: TerminalHooks? = null,
) {
    // 终端的输入法开着时先收起来：抽屉要的是整块下半屏
    val view = LocalView.current
    LaunchedEffect(open) {
        if (open) view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
    }
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.matchParentSize()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
    }
    AnimatedVisibility(
        open && workspace != null,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        val scheme = MaterialTheme.colorScheme
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .clip(RoundedCornerShape(topStart = Ui.RadiusLarge, topEnd = Ui.RadiusLarge))
                .background(scheme.background)
                // 抽屉贴着屏幕底：避开导航栏（与输入法），文件页底部的状态行不被盖住
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(Ui.RadiusSmall)).background(handleColor()))
            }
            Row(Modifier.fillMaxWidth().padding(start = Ui.PagePadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextAction(tx(R.string.shell_collapse), onClick = onClose)
            }
            if (workspace != null) {
                if (favorites != null) {
                    val active = workspace.active
                    FavoritesBar(favorites, workspace, canAdd = active != null && active.error == null && favorites.supports(active), inDrawer = true)
                }
                FilesScreen(
                    workspace = workspace,
                    onBack = onClose,
                    onAddLocation = {},
                    showTabStrip = false,
                    modifier = Modifier.weight(1f),
                    favorites = favorites,
                    location = location,
                    terminal = terminal,
                    // 抽屉贴着屏幕底：提示要让开系统的剪贴板预览（约 104dp 高）
                    messageLift = 120.dp,
                )
            }
        }
    }
}
