package com.ywr.farport.core.keyboard

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.ywr.farport.core.base.tx
import kotlinx.coroutines.awaitCancellation

/** 面板的外观（深 / 浅取色 + 等宽字体），由 App 主题提供。没提供的地方（预览、测试）路径输入框就用系统键盘。 */
@Immutable
class KbStyle(val colors: KbColors, val font: FontFamily)

val LocalKbStyle = staticCompositionLocalOf<KbStyle?> { null }

/**
 * 用户选的是哪种键盘（内置面板 / 系统键盘）：全应用一份，终端和路径输入框共用，由 App 接到设置上。
 * 路径输入框拿到焦点时照它出面板或系统键盘；面板上的 ⌨、输入框尾部的键盘图标切到另一种，也写回这里。
 */
@Stable
interface KeyboardChoice {
    var system: Boolean
}

/** 没提供（预览、测试）：路径输入框默认用面板，切换只在那一个输入框里临时生效。 */
val LocalKeyboardChoice = staticCompositionLocalOf<KeyboardChoice?> { null }

/**
 * 一块能给输入框用的面板位置：屏幕底部（[PanelHostBox]）或对话框底部（[PanelAlertDialog]）。
 * 同一时间只有拿着焦点的那个输入框（[target]）在用它。
 */
@Stable
class PanelHost {
    internal var target by mutableStateOf<FieldTarget?>(null)
    internal val state = KeyboardState()
}

val LocalPanelHost = staticCompositionLocalOf<PanelHost?> { null }

/** 一个接了面板的输入框：把面板的按键变成对它的编辑。 */
internal class FieldTarget(
    private val value: () -> TextFieldValue,
    private val change: (TextFieldValue) -> Unit,
    private val done: () -> Unit,
    private val toSystem: () -> Unit,
    private val hide: () -> Unit,
    private val clipboard: ClipboardManager?,
    private val context: android.content.Context,
) : KeySink {
    private fun buffer(): EditBuffer = value().let { EditBuffer(it.text, it.selection.min, it.selection.max) }

    private fun apply(a: FieldAction) {
        when (a) {
            is FieldAction.Edit -> change(value().copy(text = a.buffer.text, selection = TextRange(a.buffer.start, a.buffer.end)))
            FieldAction.Done -> done()
            is FieldAction.Copy -> runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("text", a.text)) }
            FieldAction.None -> {}
        }
    }

    val hasSelection: Boolean get() = !value().selection.collapsed

    override fun text(text: String, chord: Chord) = apply(FieldKeys.text(buffer(), text, chord))
    override fun key(fn: Fn, chord: Chord) = apply(FieldKeys.key(buffer(), fn, chord))
    override fun newline() {}
    override fun paste() {
        val clip = runCatching { clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull() ?: return
        apply(FieldKeys.paste(buffer(), clip))
    }
    override fun copy() = apply(FieldKeys.copy(buffer()))
    override fun ime() = toSystem()
    override fun hide() = hide.invoke()
}

/** 剪贴板里现在有没有能粘贴的东西（剪贴板变了、窗口重新拿到焦点都重新看一眼）。Paste 键据此置灰。 */
@Composable
fun rememberPasteEnabled(): Boolean {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(clipboard) {
        val listener = ClipboardManager.OnPrimaryClipChangedListener { changes++ }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose { clipboard?.removePrimaryClipChangedListener(listener) }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    return remember(changes, focused) {
        runCatching {
            ClipRule.pasteEnabled(clipboard?.hasPrimaryClip() == true, clipboard?.primaryClipDescription?.mimeTypeCount ?: 0)
        }.getOrDefault(false)
    }
}

/** 一个路径类输入框与面板的连接（见 [rememberPanelField]）。 */
@Stable
class PanelField internal constructor(
    /** 加在输入框上：跟踪焦点。 */
    val modifier: Modifier,
    /** 现在用的是不是面板（否 = 系统键盘）。 */
    val usesPanel: Boolean,
    private val available: Boolean,
    private val interceptor: PlatformTextInputInterceptor,
    private val toggle: () -> Unit,
) {
    /** 把输入框包在里面：用面板时拦掉它的输入法会话，系统键盘就不会弹出来。 */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    fun Host(content: @Composable () -> Unit) = InterceptPlatformTextInput(interceptor, content)

    /**
     * 输入框尾部的小键盘图标：在面板和系统键盘之间切（要打中文名字时切过去）。没有面板可用的地方不显示。
     */
    @Composable
    fun Toggle() {
        if (!available) return
        val tint = if (usesPanel) LocalContentColor.current else MaterialTheme.colorScheme.primary
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = toggle)
                .semantics { contentDescription = tx(if (usesPanel) R.string.kb_a11y_ime else R.string.kb_a11y_use_panel) }
                .drawBehind {
                    val s = 22.dp.toPx() / KeyIcons.GRID
                    withTransform({
                        translate(size.width / 2 - KeyIcons.GRID * s / 2, size.height / 2 - KeyIcons.GRID * s / 2)
                        scale(s, s, Offset.Zero)
                    }) {
                        drawPath(KeyIcons.path(KeyIcon.Keyboard), tint, style = Stroke(KeyIcons.STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                },
        )
    }
}

/**
 * 把一个路径类输入框（文件名、目录、可执行文件路径）接到终端键盘面板上：它拿到焦点时，面板出现在最近的
 * [PanelHost]（屏幕底部或对话框底部），系统键盘不弹；面板上的 ⌨ 或输入框尾部的 [PanelField.Toggle] 切到系统键盘。
 * 用哪种键盘是全应用的同一项偏好（[LocalKeyboardChoice]）：在终端里选了系统键盘，这里拿到焦点也直接是系统键盘；
 * 在这里切过去，终端下次打开也是它。面板上的「收起」= 放掉焦点。
 *
 * 密码框和搜索框不要接这一层：密码交给系统键盘（及其自动填充），搜索要能打中文。
 *
 * 用法：
 * ```
 * val field = rememberPanelField(value, { value = it }, onDone = ::submit)
 * field.Host { OutlinedTextField(value, { value = it }, modifier = Modifier.then(field.modifier), trailingIcon = { field.Toggle() }) }
 * ```
 */
@Composable
fun rememberPanelField(value: TextFieldValue, onValueChange: (TextFieldValue) -> Unit, onDone: () -> Unit = {}): PanelField {
    val host = LocalPanelHost.current.takeIf { LocalKbStyle.current != null }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    // 用哪种键盘跟全应用的那一项走（默认是面板；在终端里选过系统键盘的，这里也是系统键盘）
    val choice = LocalKeyboardChoice.current
    var local by remember { mutableStateOf(false) }
    val system = choice?.system ?: local
    val setSystem: (Boolean) -> Unit = { if (choice != null) choice.system = it else local = it }
    var focused by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val done by rememberUpdatedState(onDone)
    val target = remember(host, choice) {
        // 收起 = 输入框放掉焦点（和返回键一样），再点输入框面板又出来
        FieldTarget({ current }, { change(it) }, { done() }, { setSystem(true) }, { focus.clearFocus() }, context.getSystemService(ClipboardManager::class.java), context)
    }
    val usesPanel = FieldKeys.usesPanel(host != null, system)
    val shows = FieldKeys.showsPanel(host != null, system, focused)
    DisposableEffect(host, shows) {
        if (shows) host?.target = target
        onDispose { if (host?.target === target) host.target = null }
    }
    // 拦截器换了实例，正在进行的输入法会话会按新的重来：切到系统键盘后会话真正建立，再把键盘弹出来
    val interceptor = remember(usesPanel) {
        PlatformTextInputInterceptor { request, next -> if (usesPanel) awaitCancellation() else next.startInputMethod(request) }
    }
    DisposableEffect(system) {
        if (system && focused) keyboard?.show()
        onDispose {}
    }
    return PanelField(
        modifier = Modifier.onFocusChanged { focused = it.isFocused },
        usesPanel = usesPanel,
        available = host != null,
        interceptor = interceptor,
        toggle = {
            setSystem(!system)
            // 切回面板：把系统键盘收起来
            if (system) keyboard?.hide()
        },
    )
}

/** 面板在某个 [PanelHost] 里的那一块：有输入框在用就画出来。 */
@Composable
private fun HostedPanel(host: PanelHost, style: KbStyle, availableHeight: Float) {
    val target = host.target ?: return
    val paste = rememberPasteEnabled()
    // 面板落在导航条上方，底色由面板自己往下铺到导航条后面
    Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
        KeyboardPanel(
            state = host.state,
            sink = target,
            colors = style.colors,
            fontFamily = style.font,
            // 单行输入框没有换行；有选区才能 Copy
            options = PanelOptions(pasteEnabled = paste, copyEnabled = target.hasSelection, newlineEnabled = false),
            availableHeight = availableHeight,
        )
    }
}

/**
 * 屏幕级的面板位置：[content] 在上，面板（有路径输入框拿着焦点时）在下，内容区相应变矮——和系统键盘弹出时一样。
 * 面板出现时返回键先把它收起来（清掉输入框的焦点）。
 */
@Composable
fun PanelHostBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val style = LocalKbStyle.current
    val host = remember { PanelHost() }
    val focus = LocalFocusManager.current
    val shown = style != null && host.target != null
    BackHandler(enabled = shown) { focus.clearFocus() }
    CompositionLocalProvider(LocalPanelHost provides host) {
        androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
            val available = maxHeight.value
            Column(Modifier.fillMaxSize()) {
                // 面板出现时由它垫着导航条，内容区不再重复留那一截
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        .then(if (shown) Modifier.consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier),
                ) { content() }
                if (style != null) HostedPanel(host, style, available)
            }
        }
    }
}

/**
 * 带面板的对话框，插槽与 Material 的 [AlertDialog] 相同。对话框是另一个窗口，屏幕底部那块面板够不着它，
 * 所以这里把对话框做成全屏透明的一层：卡片在上半部分居中，面板贴底；点卡片外面关闭。
 * 没有面板可用（[LocalKbStyle] 没提供）时就是普通的 [AlertDialog]。
 */
@Composable
fun PanelAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    val style = LocalKbStyle.current
    if (style == null) {
        AlertDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton, title = title, text = text)
        return
    }
    val host = remember { PanelHost() }
    Dialog(onDismissRequest, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // 对话框是自己的窗口，导航条图标的深浅默认不跟应用主题走：浅色面板上要用深色图标，不然三个键看不见
        val view = LocalView.current
        val lightPanel = style.colors.panel.luminance() > 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightNavigationBars = lightPanel }
        }
        CompositionLocalProvider(LocalPanelHost provides host) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                val available = maxHeight.value
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth()
                            .then(if (host.target != null) Modifier.consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier)
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } },
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).widthIn(min = 280.dp, max = 560.dp)
                                // 点在卡片上不算点外面
                                .pointerInput(Unit) { detectTapGestures { } },
                            shape = AlertDialogDefaults.shape,
                            color = AlertDialogDefaults.containerColor,
                            tonalElevation = AlertDialogDefaults.TonalElevation,
                        ) {
                            Column(Modifier.padding(24.dp)) {
                                CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                                    ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                                }
                                Spacer(Modifier.height(16.dp))
                                CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
                                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                                }
                                Spacer(Modifier.height(24.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                                    dismissButton()
                                    confirmButton()
                                }
                            }
                        }
                    }
                    HostedPanel(host, style, available)
                }
            }
        }
    }
}

/**
 * 路径类的单行输入框（值是普通字符串的那种，比如设置页里的目录）：外观就是 Material 的 OutlinedTextField，
 * 键盘用终端键盘面板。光标位置在这里自己记；外面把值改了（「恢复默认」）光标挪到末尾。
 */
@Composable
fun PathTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    textStyle: androidx.compose.ui.text.TextStyle = androidx.compose.material3.LocalTextStyle.current,
) {
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    val change: (TextFieldValue) -> Unit = {
        field = it
        if (it.text != value) onValueChange(it.text)
    }
    val panel = rememberPanelField(field, change)
    panel.Host {
        androidx.compose.material3.OutlinedTextField(
            value = field,
            onValueChange = change,
            modifier = modifier.then(panel.modifier),
            label = label,
            singleLine = true,
            isError = isError,
            textStyle = textStyle,
            trailingIcon = { panel.Toggle() },
        )
    }
}
