package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.ClipText
import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.feature.files.R
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.farport.core.files.CodeLanguage
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.text.EncodingDetector
import com.ywr.farport.core.files.text.TextDocument
import com.ywr.farport.core.files.text.TextEncoding
import com.ywr.farport.core.files.text.TextLoader
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.SyntaxColors
import com.ywr.farport.feature.files.Tag
import com.ywr.farport.feature.files.pinchZoom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun SyntaxColors.of(token: TokenType): SpanStyle = when (token) {
    TokenType.Keyword -> SpanStyle(color = keyword, fontWeight = FontWeight.Medium)
    TokenType.String -> SpanStyle(color = string)
    TokenType.Number -> SpanStyle(color = number)
    TokenType.Comment -> SpanStyle(color = comment, fontStyle = FontStyle.Italic)
    TokenType.Type -> SpanStyle(color = type)
    TokenType.Annotation -> SpanStyle(color = annotation)
    TokenType.Tag -> SpanStyle(color = tag)
    TokenType.Attribute -> SpanStyle(color = attribute)
    TokenType.Heading -> SpanStyle(color = heading, fontWeight = FontWeight.Bold)
    TokenType.Emphasis -> SpanStyle(fontWeight = FontWeight.Bold)
    TokenType.Link -> SpanStyle(color = link)
    TokenType.Punctuation -> SpanStyle(color = punctuation)
}

/** 给一行代码上色。制表符换成 4 个空格（等宽排版下对齐才对）。 */
internal fun highlightLine(text: String, language: CodeLanguage?, state: Int, colors: SyntaxColors): Pair<AnnotatedString, Int> {
    val line = if ('\t' in text) text.replace("\t", "    ") else text
    if (language == null || line.length > MAX_HIGHLIGHT_CHARS) return AnnotatedString(line) to SyntaxHighlighter.INITIAL
    val r = SyntaxHighlighter.highlight(language, line, state)
    if (r.tokens.isEmpty()) return AnnotatedString(line) to r.endState
    val spans = r.tokens.map { AnnotatedString.Range(colors.of(it.type), it.start, it.end) }
    return AnnotatedString(line, spanStyles = spans) to r.endState
}

private const val MAX_HIGHLIGHT_CHARS = 20_000

/** 界面上的一页：已经着好色的行。 */
private class UiPage(val lines: List<AnnotatedString>, val numbers: IntArray, val continuation: BooleanArray)

/**
 * 页的加载与缓存（界面侧）。[TextDocument] 自己有一层解码后的 LRU，这里再存着色后的结果，
 * 并保证同一页只发起一次加载、离当前位置太远的页及时丢掉。
 */
private class TextPager(
    private val doc: TextDocument,
    private val language: CodeLanguage?,
    private val colors: SyntaxColors,
    private val scope: CoroutineScope,
    /** 开始打开文件的时刻；第一页可用时打一行耗时日志（验收「大文件秒开」用）。 */
    private val openedAtNs: Long,
) {
    val pages = mutableStateMapOf<Int, UiPage>()
    private var firstPageLogged = false
    private val loading = HashSet<Int>()

    /** 每页开头的高亮状态：顺序往下读时由上一页算出来，保证跨页的块注释/多行字符串着色正确。 */
    private val startState = HashMap<Int, Int>().apply { put(0, SyntaxHighlighter.INITIAL) }

    fun get(page: Int): UiPage? {
        pages[page]?.let { return it }
        if (loading.add(page)) {
            scope.launch {
                try {
                    val state = startState[page] ?: SyntaxHighlighter.INITIAL
                    val (ui, end) = withContext(Dispatchers.IO) { build(page, state) }
                    if (ui.lines.isNotEmpty()) {
                        if (page == 0 && !firstPageLogged) {
                            firstPageLogged = true
                            Log.i("WpFiles", "text firstPage=${(SystemClock.elapsedRealtimeNanos() - openedAtNs) / 1_000_000}ms size=${doc.size}")
                        }
                        pages[page] = ui
                        if (ui.lines.size == TextDocument.PAGE_SEGMENTS) startState[page + 1] = end
                        trim(page)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 读失败（比如 SFTP 断了）：留空，下次滚到再试
                } finally {
                    loading -= page
                }
            }
        }
        return null
    }

    private fun build(page: Int, state: Int): Pair<UiPage, Int> {
        val segs = doc.page(page)
        var st = state
        val lines = ArrayList<AnnotatedString>(segs.size)
        val numbers = IntArray(segs.size)
        val cont = BooleanArray(segs.size)
        for ((i, s) in segs.withIndex()) {
            val (text, end) = highlightLine(s.text, language, st, colors)
            st = end
            lines += text
            numbers[i] = s.lineNumber
            cont[i] = s.continuation
        }
        return UiPage(lines, numbers, cont) to st
    }

    /** 不完整的最后一页（文件还在扫描）在段数变化后要重读。 */
    fun invalidateTail(segmentCount: Int) {
        val last = (segmentCount - 1) / TextDocument.PAGE_SEGMENTS
        val p = pages[last] ?: return
        val expected = minOf(TextDocument.PAGE_SEGMENTS, segmentCount - last * TextDocument.PAGE_SEGMENTS)
        if (p.lines.size < expected) pages.remove(last)
    }

    private fun trim(around: Int) {
        if (pages.size <= KEEP_PAGES) return
        pages.keys.sortedByDescending { kotlin.math.abs(it - around) }.take(pages.size - KEEP_PAGES).forEach { pages.remove(it) }
    }

    private companion object {
        const val KEEP_PAGES = 12
    }
}

/**
 * 文本 / 代码预览：编码自动检测（可手动切换）、行号、等宽、五种语言的语法高亮、自动换行开关、
 * 双指缩放字号、跳到指定行。底层是 [TextDocument] 的稀疏索引分页——任何时候内存里只有十来页，
 * 50 MB 的日志和 5 KB 的配置文件走的是同一条路。
 */
@Composable
internal fun TextPreview(backend: FileBackend, entry: FileEntry, language: CodeLanguage?) {
    val style = LocalFilesStyle.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var forced by remember { mutableStateOf<TextEncoding?>(null) }
    var doc by remember { mutableStateOf<TextDocument?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var segments by remember { mutableIntStateOf(0) }
    var lines by remember { mutableIntStateOf(0) }
    var complete by remember { mutableStateOf(false) }
    var wrap by remember { mutableStateOf(true) }
    var fontSp by remember { mutableFloatStateOf(12f) }
    var encodingMenu by remember { mutableStateOf(false) }
    var gotoDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var openedAtNs by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }

    LaunchedEffect(forced) {
        openedAtNs = SystemClock.elapsedRealtimeNanos()
        doc?.let { old -> withContext(Dispatchers.IO) { runCatching { old.close() } } }
        doc = null
        error = null
        segments = 0
        complete = false
        try {
            val d = withContext(Dispatchers.IO) {
                val reader = backend.openRandom(entry.path)
                try {
                    val enc = forced ?: run {
                        val (sample, eof) = TextLoader.sample(reader)
                        EncodingDetector.detect(sample, sample.size, eof)
                    }
                    TextDocument(reader, enc)
                } catch (e: Exception) {
                    reader.close()
                    throw e
                }
            }
            doc = d
            // 建索引在后台跑；这里每 80 ms 把进度搬到界面上，第一页几乎立刻就能看
            val indexing = launch(Dispatchers.IO) { d.index(cancelled = { !isActive }) }
            while (isActive) {
                segments = d.segmentCount
                lines = d.lineCount
                if (d.indexComplete) break
                if (indexing.isCompleted) break
                delay(80)
            }
            segments = d.segmentCount
            lines = d.lineCount
            complete = d.indexComplete
            if (complete) {
                Log.i("WpFiles", "text indexed=${(SystemClock.elapsedRealtimeNanos() - openedAtNs) / 1_000_000}ms lines=${d.lineCount} size=${d.size} encoding=${d.encoding.label}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    DisposableEffect(Unit) { onDispose { doc?.let { d -> Thread({ runCatching { d.close() } }, "wp-text-close").start() } } }

    val d = doc
    if (error != null) {
        CenterMessage(tx(R.string.fm_can_t_read_this_file), detail = error, isError = true)
        return
    }
    if (d == null) {
        CenterMessage(tx(R.string.fm_opening))
        return
    }
    val pager = remember(d, style.colors.syntax) { TextPager(d, language, style.colors.syntax, scope, openedAtNs) }
    LaunchedEffect(segments) { pager.invalidateTail(segments) }

    Column(Modifier.fillMaxSize()) {
        // ── 工具条 ──
        Row(
            Modifier.fillMaxWidth().background(scheme.surface).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Tag(d.encoding.label, color = scheme.primary) { encodingMenu = true }
                DropdownMenu(encodingMenu, { encodingMenu = false }) {
                    DropdownMenuItem(text = { Text((if (forced == null) "✓ " else "    ") + tx(R.string.fm_auto_detect)) }, onClick = {
                        forced = null
                        encodingMenu = false
                    })
                    for (enc in TextEncoding.choices) {
                        DropdownMenuItem(text = { Text((if (forced === enc) "✓ " else "    ") + enc.label) }, onClick = {
                            forced = enc
                            encodingMenu = false
                        })
                    }
                }
            }
            if (language != null) Tag(language.label, Modifier.padding(start = 6.dp))
            Text(
                (if (complete) fmt(tx(R.string.fm_text_lines_fmt), lines) else fmt(tx(R.string.fm_text_scanning_fmt), lines)),
                modifier = Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = style.mono),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
            ChromeAction(if (wrap) tx(R.string.fm_wrap_on) else tx(R.string.fm_wrap_off)) { wrap = !wrap }
            ChromeAction(tx(R.string.fm_goto_line)) { gotoDialog = true }
            // 长按拖选只够得着屏幕上这几行：整篇要抄走就用它（太长的只取开头，并说明）
            ChromeAction(tx(R.string.fm_copy_all), enabled = complete) {
                scope.launch {
                    val (text, whole) = withContext(Dispatchers.IO) { runCatching { d.head(ClipText.MAX_CHARS) }.getOrNull() } ?: return@launch
                    if (context.copyText(entry.name, text, tx(R.string.fm_copied)) && !whole) {
                        Toast.makeText(context, tx(R.string.fm_copied_partial, fmt("%,d", text.length)), Toast.LENGTH_LONG).show()
                    }
                }
            }
            ChromeAction("A−") { fontSp = (fontSp - 1f).coerceAtLeast(MIN_FONT_SP) }
            ChromeAction("A+") { fontSp = (fontSp + 1f).coerceAtMost(MAX_FONT_SP) }
        }

        if (segments == 0) {
            CenterMessage(if (complete) tx(R.string.fm_empty_file) else tx(R.string.fm_reading_2))
            return@Column
        }

        val textStyle = TextStyle(fontFamily = style.mono, fontSize = fontSp.sp, lineHeight = (fontSp * 1.45f).sp, color = scheme.onBackground)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val charWidth = remember(textStyle) { with(density) { measurer.measure("M", textStyle).size.width.toDp() } }
        val rowHeight = with(density) { textStyle.lineHeight.toDp() }
        // 行号栏宽度按最大行号的位数算
        val digits = maxOf(3, lines.toString().length)
        val gutter = charWidth * (digits + 1)

        BoxWithConstraints(
            Modifier.fillMaxSize().pinchZoom(onZoom = { f -> fontSp = (fontSp * f).coerceIn(MIN_FONT_SP, MAX_FONT_SP) }),
        ) {
            val viewport = maxWidth
            // 不换行模式：整个列表放进一个横向滚动容器，宽度按最长的一段估出来（等宽字体，字符数 × 字宽）
            val contentWidth = if (wrap) viewport else maxOf(viewport, gutter + charWidth * (d.longestSegmentBytes + 2) + 16.dp)
            Box(if (wrap) Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                // 长按可以选中并复制屏幕上的文字（选区只在当前可见的这些行里有效）
                Selectable {
                LazyColumn(state = listState, modifier = Modifier.width(contentWidth).fillMaxSize()) {
                    items(count = segments, key = { it }) { index ->
                        val page = pager.get(index / TextDocument.PAGE_SEGMENTS)
                        val i = index % TextDocument.PAGE_SEGMENTS
                        if (page == null || i >= page.lines.size) {
                            Box(Modifier.fillMaxWidth().height(rowHeight)) // 还没读到：占位，高度和一行一样，滚动条不跳
                        } else {
                            Row(Modifier.fillMaxWidth()) {
                                // 行号不参与选择：复制出来的只有正文
                                DisableSelection {
                                Text(
                                    if (page.continuation[i]) "·" else page.numbers[i].toString(),
                                    modifier = Modifier.width(gutter).padding(end = charWidth),
                                    style = textStyle,
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                )
                                }
                                Text(
                                    page.lines[i],
                                    modifier = if (wrap) Modifier.weight(1f).padding(end = 8.dp) else Modifier,
                                    style = textStyle,
                                    softWrap = wrap,
                                    maxLines = if (wrap) Int.MAX_VALUE else 1,
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }

    if (gotoDialog) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { gotoDialog = false },
            title = { Text(tx(R.string.fm_go_to_which_line)) },
            text = {
                OutlinedTextField(
                    input, { input = it.filter(Char::isDigit).take(9) },
                    singleLine = true,
                    placeholder = { Text(fmt("1 – %,d", lines)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton({
                    gotoDialog = false
                    val line = input.toIntOrNull() ?: return@TextButton
                    scope.launch {
                        val index = withContext(Dispatchers.IO) { d.segmentIndexOfLine(line) }
                        listState.scrollToItem(index)
                    }
                }) { Text(tx(R.string.fm_goto_confirm)) }
            },
            dismissButton = { TextButton({ gotoDialog = false }) { Text(tx(R.string.fm_cancel)) } },
        )
    }
}

private const val MIN_FONT_SP = 7f
private const val MAX_FONT_SP = 28f
