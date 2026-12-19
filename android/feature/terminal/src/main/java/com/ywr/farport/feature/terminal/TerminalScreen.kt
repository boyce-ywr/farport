package com.ywr.farport.feature.terminal

import com.ywr.farport.core.base.tx
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.farport.core.keyboard.Chord
import com.ywr.farport.core.keyboard.Fn
import com.ywr.farport.core.keyboard.KbColors
import com.ywr.farport.core.keyboard.KeySink
import com.ywr.farport.core.keyboard.KeyboardPanel
import com.ywr.farport.core.keyboard.PanelOptions
import com.ywr.farport.core.keyboard.rememberPasteEnabled
import com.ywr.farport.core.session.SessionState
import kotlinx.coroutines.delay

/** 状态条里的颜色语义，由 App 主题提供（深浅两套）。 */
data class TerminalChromeColors(
    val ok: Color,
    val busy: Color,
    val error: Color,
)

/**
 * 一个会话的完整界面：顶部状态条（连接状态、延迟、重连、键盘按钮）+ 终端（选中文字后的手柄与浮层在终端里）+ 底部的键盘。
 *
 * 键盘默认关着，终端占满（开关见 [KeyboardToggle]）：点一下终端或状态条上的键盘按钮打开，第一次先在底部出选择条
 * （内置键盘 / 系统键盘 + 不再问），长按键盘按钮随时重选。内置键盘是应用内的面板（[KeyboardPanel]），功能行最右是「收起」，
 * ⌨ 切到「快捷键栏 + 系统键盘」；快捷键栏上的 ⌨ 再切回来，系统键盘用返回键收起（互斥规则见 [KeyboardDock]）。
 */
@OptIn(ExperimentalLayoutApi::class) // WindowInsets.isImeVisible
@Composable
fun TerminalScreen(
    controller: TerminalController,
    input: TerminalInput,
    viewState: TerminalViewState,
    palette: TerminalPalette,
    chrome: TerminalChromeColors,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    onFontSize: (Float) -> Unit,
    onBack: () -> Unit,
    onCloseSession: () -> Unit,
    modifier: Modifier = Modifier,
    /** 这个会话对应一台保存的主机时非空：断线卡片上多一个「编辑连接」。 */
    onEditConnection: (() -> Unit)? = null,
    /** 断线卡片上的插画，由 App 给（本模块不画图）。 */
    disconnectedArt: @Composable () -> Unit = {},
    /** 非空：状态条上多一个「文件」，打开这台主机的文件抽屉（会话内的文件面板，不和终端抢屏）。 */
    onOpenFiles: (() -> Unit)? = null,
    /** 会话头的标题（App 按「别名 → 主机名」取好）；null = 用会话自己的名字。程序设的窗口标题（OSC）退到第二行。 */
    title: String? = null,
    /** 非空：替换标题前的状态点（App 给「类型图标 + 状态标记」，与会话标签同一个组件）。 */
    leading: (@Composable () -> Unit)? = null,
    /** 非空：断线卡片里多一段（App 给：接在 tmux / herdr 会话上时，说明会话还在不在、给「新建同名」）。 */
    disconnectedExtra: (@Composable () -> Unit)? = null,
    /** 快捷键盘的布局（设置 → 快捷键盘）。 */
    keyBar: KeyBarConfig = KeyBarPreset.DEFAULT,
    /** 非空：状态条上多一个回形针（文件 / 拍照 / 相册），由 App 选文件、上传、插入路径。 */
    onAttach: ((AttachSource) -> Unit)? = null,
    /** 非空：剪贴板里是图片时，「粘贴」交给它（上传后插入路径）而不是粘贴文字。 */
    onPasteImage: ((Uri) -> Unit)? = null,
    /** 压在终端底部的浮层（上传进度 / 失败原因），由 App 给。 */
    overlay: (@Composable () -> Unit)? = null,
    /** 键盘的开关与偏好（App 持有一份：切会话不变，偏好存在设置里）。 */
    keyboard: KeyboardToggle,
    /** 终端键盘面板的取色（深 / 浅），由 App 主题给。 */
    keyColors: KbColors = KbColors.Dark,
    /** 状态条左上角的「‹」：离开会话。它不是返回键——键盘开着也直接走，不先收键盘（[onBack] 才是返回键）。 */
    onUp: () -> Unit = onBack,
    /** 终端被别的东西盖住了（会话里的文件抽屉 / 预览，它会把系统键盘收走）：这期间系统键盘不见了不算用户收起，回来后重新弹。 */
    covered: Boolean = false,
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val state by controller.session.state.collectAsState()
    val rtt by controller.session.latencyMs.collectAsState()
    val echo = controller.latency.lastDrawnMs

    // 切会话时这个界面是复用的：controller / input 都是键，粘贴请求跟着换到当前会话
    DisposableEffect(controller, input, clipboard) {
        controller.clipboardSink = { text -> clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text)) }
        controller.pasteRequest = {
            clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let(input::paste)
        }
        onDispose {
            controller.clipboardSink = null
            controller.pasteRequest = null
        }
    }

    // 在终端上闪一下的回执（现在的字号、「已复制」、选区太大）
    var hud by remember { mutableStateOf<String?>(null) }
    var hudShown by remember { mutableIntStateOf(0) }
    fun flash(text: String) {
        hud = text
        hudShown++
    }
    LaunchedEffect(hudShown) {
        delay(HUD_MS)
        hud = null
    }

    // 字号只有这一个入口：A−/A+ 和双指捏合都走它，改的是 App 传进来的同一个设置项（立刻落盘）。
    // 顺手闪一下现在的字号；已经在上 / 下界时值不变，也闪，说明到头了
    fun setFontSize(sp: Float) {
        if (sp != fontSizeSp) onFontSize(sp)
        flash(
            tx(
                when {
                    sp <= MIN_FONT_SP -> R.string.term_font_size_min
                    sp >= MAX_FONT_SP -> R.string.term_font_size_max
                    else -> R.string.term_font_size
                },
                sp.toInt(),
            ),
        )
    }

    fun pasteFromClipboard() {
        val clip = clipboard?.primaryClip ?: return
        val item = clip.getItemAt(0) ?: return
        val uri = item.uri
        // 剪贴板图片：走附件上传（临时文件 → 上传 → 插入路径）
        if (uri != null && onPasteImage != null && clip.description.hasMimeType("image/*")) return onPasteImage(uri)
        item.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }?.let(input::paste)
    }

    // Paste 键：剪贴板为空时禁用（剪贴板变了、从别的应用复制完回来都重新看一眼；只看有没有，不读内容）
    val pasteEnabled = rememberPasteEnabled()

    // 选区浮层上的「复制」「分享」。文字是过 Binder 交出去的，上限 1 MB 左右：全选了几万行 scrollback 时系统会抛异常，
    // 接住、说一声，不能让它把应用带崩
    val selectionActions = SelectionActions(
        copy = { text ->
            val ok = runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text)) }.isSuccess
            // Android 13 起系统自己会弹剪贴板预览，不重复提示
            if (!ok) flash(tx(R.string.term_selection_too_large)) else if (Build.VERSION.SDK_INT < 33) flash(tx(R.string.term_copied))
            ok
        },
        paste = ::pasteFromClipboard,
        share = { text ->
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            val ok = runCatching { context.startActivity(Intent.createChooser(send, null)) }.isSuccess
            if (!ok) flash(tx(R.string.term_selection_too_large))
            ok
        },
    )

    BoxWithConstraints(modifier.fillMaxSize()) {
    val availableHeight = maxHeight.value
    Column(Modifier.fillMaxSize().background(Color(palette.background))) {
        // ── 状态条 ──
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeButton("‹", description = tx(R.string.term_a11y_back), compact = true, onClick = onUp)
            val (dot, label) = when (val s = state) {
                SessionState.Connected -> chrome.ok to tx(R.string.term_state_connected)
                is SessionState.Connecting -> chrome.busy to s.step
                is SessionState.Disconnected -> chrome.error to (s.reason ?: tx(R.string.term_state_ended))
                SessionState.Idle -> chrome.busy to tx(R.string.term_state_preparing)
                SessionState.Closed -> chrome.error to tx(R.string.term_state_closed)
            }
            if (leading != null) {
                Box(Modifier.padding(start = 2.dp, end = 10.dp)) { leading() }
            } else {
                Box(Modifier.padding(start = 2.dp, end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
            }
            val osc = controller.title?.takeIf { it.isNotBlank() }
            Column(Modifier.weight(1f)) {
                Text(
                    title ?: osc ?: controller.session.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val latencyText = buildString {
                    if (title != null && osc != null && osc != title) append(osc).append(" · ")
                    append(label)
                    if (state == SessionState.Connected) {
                        rtt?.let { append(" · RTT $it ms") }
                        echo?.let { append(tx(R.string.term_stat_echo, it)) }
                    }
                }
                Text(
                    latencyText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state is SessionState.Disconnected) {
                ChromeButton(tx(R.string.term_reconnect), emphasized = true) { controller.reconnect() }
            }
            if (onOpenFiles != null) {
                ChromeButton(tx(R.string.term_files), description = tx(R.string.term_a11y_files), compact = true, onClick = onOpenFiles)
            }
            if (onAttach != null) AttachButton(onAttach)
            KeyboardButton(keyboard)
            ChromeButton("A−", description = tx(R.string.term_a11y_font_smaller), compact = true) { setFontSize(steppedFontSp(fontSizeSp, -1)) }
            ChromeButton("A+", description = tx(R.string.term_a11y_font_larger), compact = true) { setFontSize(steppedFontSp(fontSizeSp, 1)) }
            ChromeButton(tx(R.string.term_close), description = tx(R.string.term_a11y_close_session), compact = true, onClick = onCloseSession)
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            TerminalView(
                controller = controller,
                input = input,
                palette = palette,
                fontFamily = fontFamily,
                fontSize = fontSizeSp.sp,
                state = viewState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp),
                onBack = onBack,
                onFontSize = ::setFontSize,
                selectionActions = selectionActions,
                softKeyboard = KeyboardDock.softKeyboard(keyboard.phase, keyboard.kind),
                keyboard = keyboard.phase,
                onKeyboardTap = keyboard::toggle,
            )
            hud?.let { text ->
                // 只是给眼睛看的回执：不进无障碍树（读屏用户用 A−/A+，那两个按钮的说法不变）
                Text(
                    text,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.inverseSurface)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .clearAndSetSemantics {},
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFamily),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 1,
                )
            }
            // ── 断线 / 结束：说清发生了什么、下一步能做什么（终端里的内容还留着，卡片可以收起来看）──
            val ended = state as? SessionState.Disconnected
            var dismissedFor by remember { mutableStateOf<SessionState?>(null) }
            val cardShown = ended != null && dismissedFor !== ended
            if (ended != null && cardShown) {
                DisconnectedCard(
                    reason = ended.reason,
                    canReconnect = ended.canReconnect,
                    art = disconnectedArt,
                    onReconnect = { controller.reconnect() },
                    onEdit = onEditConnection,
                    onClose = onCloseSession,
                    onDismiss = { dismissedFor = ended },
                    extra = disconnectedExtra,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            // 断线卡片在底部时，上传浮层（失败原因 + 重试）挪到顶部，不压住卡片上的「重连」
            if (overlay != null) Box(Modifier.align(if (cardShown) Alignment.TopCenter else Alignment.BottomCenter)) { overlay() }
        }

        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        // 这会儿该不该是终端的系统键盘在场：键盘开着、用的是系统键盘、终端没被抽屉盖住、窗口有焦点
        val wantsIme = KeyboardDock.softKeyboard(keyboard.phase, keyboard.kind) && !covered && LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(wantsIme, viewState) {
            if (wantsIme) {
                // 等输入连接建起来（终端节点这一帧才挂上输入法会话）
                delay(IME_AFTER_SWITCH_MS)
                viewState.showKeyboard()
            }
        }
        // 系统键盘弹出来过、现在没了 = 用户用返回键把它收起来了：键盘关闭，快捷键栏跟着走，终端回满。
        // 这里看的是「输入法窗口还在不在」而不是它占的高度：转屏时高度会掉到 0 再回来（靶机上约 200 ms），窗口一直在。
        // 仍然稍等一下再关，等的这一小段里它回来了（或被抽屉盖住了）就取消
        val imeShown = WindowInsets.isImeVisible
        LaunchedEffect(wantsIme, imeShown) {
            if (keyboard.imeGone(imeShown, wantsIme)) {
                delay(IME_GONE_MS)
                keyboard.close()
            }
        }
        when (KeyboardDock.dock(keyboard.phase, keyboard.kind, imeVisible)) {
            Dock.Panel -> {
                val decision = input.newline.decision
                val sink = run {
                    object : KeySink {
                        override fun text(text: String, chord: Chord) = input.panelText(text, chord)
                        override fun key(fn: Fn, chord: Chord) = input.panelKey(fn, chord)
                        override fun newline() {
                            val d = input.pressNewline()
                            if (!d.enabled) flash(tx(NewlineTexts.hint(d.state)))
                        }
                        override fun newlineMode(index: Int) {
                            val mode = NewlineMode.entries[index]
                            input.chooseNewline(mode)
                            flash(tx(R.string.term_newline_set, mode.label))
                        }
                        override fun paste() = pasteFromClipboard()
                        override fun copy() {
                            if (viewState.selectedText(controller)?.let(selectionActions.copy) != false) viewState.selection = null
                        }
                        override fun ime() = keyboard.switchKind()
                        override fun hide() = keyboard.close()
                    }
                }
                KeyboardPanel(
                    state = input.keyboard,
                    sink = sink,
                    colors = keyColors,
                    fontFamily = fontFamily,
                    options = PanelOptions(
                        pasteEnabled = pasteEnabled,
                        copyEnabled = viewState.selection != null,
                        newlineEnabled = decision.enabled,
                        newlineMenu = NewlineMode.entries.map { it.label },
                        newlineChoice = input.newline.manual.ordinal,
                        newlineSpoken = tx(NewlineTexts.spoken(decision)),
                    ),
                    availableHeight = availableHeight,
                )
            }
            Dock.KeyBar -> KeyBar(
                KeyboardDock.withKeyboardKey(keyBar.shownRows(availableHeight)), input, fontFamily, landscape,
                onPaste = ::pasteFromClipboard, onKeyboard = keyboard::switchKind,
            )
            Dock.Chooser -> KeyboardChooser(keyboard)
            Dock.None -> {}
        }
    }
    }
}

/** 切到系统键盘后等这么久再弹它。 */
private const val IME_AFTER_SWITCH_MS = 120L

/** 系统键盘不见了之后等这么久还没回来，才当作用户把它收起来了。 */
private const val IME_GONE_MS = 150L

/**
 * 状态条上的键盘按钮：点一下开 / 关键盘，长按重新选用哪一种。键盘开着（或正在选）时是强调色。
 */
@Composable
private fun KeyboardButton(keyboard: KeyboardToggle) {
    val on = keyboard.phase != KeyboardPhase.Closed
    Box(
        Modifier
            .size(40.dp, 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = tx(R.string.term_keyboard_choose),
                onLongClick = keyboard::rechoose,
                onClick = keyboard::toggle,
            )
            .semantics { contentDescription = tx(if (on) R.string.term_a11y_keyboard_hide else R.string.term_a11y_keyboard_show) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_term_keyboard), contentDescription = null,
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 选择条：打开键盘时问用哪一种。两个按钮（上次用的那种是强调色）+「不再问」；选了就记住并打开。
 * 不想选：返回键、或再点一下终端 / 键盘按钮。
 */
@Composable
private fun KeyboardChooser(keyboard: KeyboardToggle) {
    val scheme = MaterialTheme.colorScheme
    var dontAsk by remember { mutableStateOf(keyboard.dontAsk) }
    Column(Modifier.fillMaxWidth().background(scheme.surface).padding(start = 12.dp, end = 4.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tx(R.string.term_keyboard_which), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
            Row(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .toggleable(dontAsk, role = Role.Checkbox) { dontAsk = it }
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val box = RoundedCornerShape(4.dp)
                Box(
                    Modifier.size(18.dp).clip(box)
                        .background(if (dontAsk) scheme.primary else Color.Transparent)
                        .border(1.5.dp, if (dontAsk) scheme.primary else scheme.onSurfaceVariant, box),
                    contentAlignment = Alignment.Center,
                ) {
                    if (dontAsk) Icon(painterResource(R.drawable.ic_term_check), contentDescription = null, tint = scheme.onPrimary)
                }
                Text(
                    tx(R.string.term_keyboard_dont_ask), Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
                )
            }
        }
        Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in TerminalKeyboard.entries) {
                val current = kind == keyboard.kind
                Box(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (current) scheme.primary else scheme.surfaceVariant)
                        .clickable(role = Role.Button) { keyboard.pick(kind, dontAsk) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tx(if (kind == TerminalKeyboard.Panel) R.string.term_keyboard_panel else R.string.term_keyboard_system),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (current) scheme.onPrimary else scheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 附件来源。 */
enum class AttachSource { Files, Camera, Gallery }

/** 状态条上的回形针：点开选来源。 */
@Composable
private fun AttachButton(onPick: (AttachSource) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .size(40.dp, 48.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = tx(R.string.term_a11y_attach) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_term_attach), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            for ((src, label) in listOf(
                AttachSource.Files to R.string.term_attach_files,
                AttachSource.Camera to R.string.term_attach_camera,
                AttachSource.Gallery to R.string.term_attach_gallery,
            )) {
                DropdownMenuItem(text = { Text(tx(label)) }, onClick = {
                    open = false
                    onPick(src)
                })
            }
        }
    }
}

/** 会话断开后压在终端下半部分的卡片：原因 + 重连 / 编辑连接 / 关闭 / 收起。 */
@Composable
private fun DisconnectedCard(
    reason: String?,
    canReconnect: Boolean,
    art: @Composable () -> Unit,
    onReconnect: () -> Unit,
    onEdit: (() -> Unit)?,
    onClose: () -> Unit,
    onDismiss: () -> Unit,
    extra: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .fillMaxWidth()
            .padding(10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        art()
        Text(
            if (reason == null) tx(R.string.term_ended_title) else tx(R.string.term_disconnected_title),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurface,
        )
        Text(
            reason ?: tx(R.string.term_ended_detail),
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (reason == null) scheme.onSurfaceVariant else scheme.error,
            textAlign = TextAlign.Center,
        )
        Text(
            tx(R.string.term_disconnected_hint),
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        extra?.invoke()
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            if (canReconnect) ChromeButton(tx(R.string.term_reconnect), emphasized = true, onClick = onReconnect)
            if (onEdit != null) ChromeButton(tx(R.string.term_edit_connection), onClick = onEdit)
            ChromeButton(tx(R.string.term_close_session), onClick = onClose)
            ChromeButton(tx(R.string.term_view_output), onClick = onDismiss)
        }
    }
}

/**
 * 状态条 / 卡片上的文字按钮：可点范围不小于 48dp；[description] 给读屏（「‹」「A−」这种符号要说人话）。
 * [compact]：状态条上的按钮最窄 40dp（‹ A− A+ 就是 40dp，两个汉字的「文件」「关闭」是 44dp）、高仍是 48dp——
 * 多了一个 40dp 的键盘按钮之后，中文界面下 SSH 会话（有文件、回形针）的标题宽度和以前一样。
 */
@Composable
private fun ChromeButton(text: String, emphasized: Boolean = false, description: String? = null, compact: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .defaultMinSize(minWidth = if (compact) 40.dp else 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/** 回执在终端上停多久。 */
private const val HUD_MS = 900L

/**
 * 软键盘上方的快捷键盘：一行或两行（[rows]），放得下就等分宽度，放不下就横滑。
 * Ctrl / Alt / Shift 是粘滞键（按一下作用于下一个输入）。横屏更矮一些，竖屏单行保持原来的 48dp。
 */
@Composable
private fun KeyBar(
    rows: List<List<BarKey>>,
    input: TerminalInput,
    fontFamily: FontFamily,
    compact: Boolean,
    onPaste: () -> Unit,
    onKeyboard: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val keyHeight = when {
        compact -> 38.dp
        rows.size > 1 -> 44.dp
        else -> 48.dp
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(scheme.surface)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .semantics { contentDescription = tx(R.string.term_a11y_key_bar) },
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
    ) {
        for (row in rows) BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 每个键至少 44dp 宽（含间距）放得下就铺满一行，像一块键盘；放不下就横滑
            val fill = row.size * 48 <= maxWidth.value
            Row(
                if (fill) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (key in row) {
                    val sticky = key.action.sticky
                    val active = input.isOn(key.action)
                    Box(
                        (if (fill) Modifier.weight(1f) else Modifier.widthIn(min = 48.dp))
                            .height(keyHeight)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) scheme.primary else scheme.surfaceVariant)
                            .semantics {
                                contentDescription = key.spoken()
                                // 粘滞键：读屏要报它现在是不是按下的
                                if (sticky) stateDescription = tx(if (active) R.string.term_a11y_sticky_on else R.string.term_a11y_sticky_off)
                            }
                            .clickable(role = Role.Button) {
                                when (key.action) {
                                    KeyAction.Paste -> onPaste()
                                    KeyAction.Keyboard -> onKeyboard()
                                    else -> input.press(key)
                                }
                            }
                            .padding(horizontal = if (fill) 2.dp else 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            key.shown,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFamily),
                            color = if (active) scheme.onPrimary else scheme.onSurface,
                            maxLines = 1,
                        )
                    }
                }
                if (!fill) Spacer(Modifier.size(4.dp))
            }
        }
    }
}
