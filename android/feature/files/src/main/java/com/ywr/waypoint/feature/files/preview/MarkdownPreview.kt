package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.feature.files.R
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.ywr.waypoint.core.files.CodeLanguage
import com.ywr.waypoint.core.files.FileKind
import com.ywr.waypoint.core.files.FileKinds
import com.ywr.waypoint.core.files.FileType
import com.ywr.waypoint.core.files.PosixPath
import com.ywr.waypoint.core.files.text.TextLoader
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.ChromeAction
import com.ywr.waypoint.feature.files.FilesStyle
import com.ywr.waypoint.feature.files.FilesWorkspace
import com.ywr.waypoint.feature.files.LocalFilesStyle
import com.ywr.waypoint.feature.files.Materializer
import com.ywr.waypoint.feature.files.PreviewRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_MARKDOWN_BYTES = 4 * 1024 * 1024

/** 把链接/图片地址解析成后端里的路径；外部地址（带协议）或越出根的返回 null。 */
internal fun resolveMarkdownTarget(url: String, baseDir: String): String? {
    val clean = url.substringBefore('#').substringBefore('?').trim()
    if (clean.isEmpty() || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(clean) || clean.startsWith("//")) return null
    val decoded = runCatching { java.net.URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8") }.getOrDefault(clean)
    return PosixPath.normalize(if (decoded.startsWith("/")) decoded else "$baseDir/$decoded")
}

/**
 * Markdown 预览：自写解析（[Markdown]）+ 自写的 Compose 渲染，不引任何第三方库。
 * 标题 / 段落 / 列表（嵌套、任务）/ 引用 / 代码块（五种语言高亮）/ 表格 / 图片（相对路径从同一个后端取）/ 分隔线。
 * 文档内的相对链接在应用内打开；外部链接不跳浏览器，只把地址复制到剪贴板。
 */
@Composable
internal fun MarkdownPreview(workspace: FilesWorkspace, request: PreviewRequest) {
    val scheme = MaterialTheme.colorScheme
    var loaded by remember { mutableStateOf<TextLoader.Loaded?>(null) }
    var blocks by remember { mutableStateOf<List<MdBlock>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSource by remember { mutableStateOf(false) }
    val baseDir = remember(request) { PosixPath.parent(request.entry.path) ?: PosixPath.ROOT }
    val context = LocalContext.current

    LaunchedEffect(request) {
        try {
            val l = withContext(Dispatchers.IO) { request.backend.openRandom(request.entry.path).use { TextLoader.load(it, MAX_MARKDOWN_BYTES) } }
            blocks = withContext(Dispatchers.Default) { Markdown.parse(l.text) }
            loaded = l
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    val onLink: (String) -> Unit = { url ->
        val target = resolveMarkdownTarget(url, baseDir)
        if (target == null) {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("link", url))
            workspace.toast(tx(R.string.fm_external_links_aren_t_opened_inside))
        } else {
            workspace.scope.launchOpen(workspace, request, target)
        }
    }

    val list = blocks
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_read_this_file), detail = error, isError = true)
        list == null -> CenterMessage(tx(R.string.fm_opening))
        else -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ChromeAction(if (showSource) tx(R.string.fm_view_rendered) else tx(R.string.fm_view_source), emphasized = true) { showSource = !showSource }
                loaded?.let {
                    Text(
                        it.encoding.label + if (it.truncated) tx(R.string.fm_md_truncated, MAX_MARKDOWN_BYTES / 1024 / 1024) else "",
                        modifier = Modifier.padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            if (showSource) {
                TextPreview(request.backend, request.entry, CodeLanguage.Markdown)
            } else if (list.isEmpty()) {
                CenterMessage(tx(R.string.fm_empty_document))
            } else {
                val env = MdEnv(workspace, request, baseDir, LocalFilesStyle.current, onLink)
                SelectionContainer {
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        item { Box(Modifier.height(10.dp)) }
                        itemsIndexed(list) { _, block -> MdBlockView(block, env) }
                        item { Box(Modifier.height(24.dp)) }
                    }
                }
            }
        }
    }
}

private fun CoroutineScope.launchOpen(workspace: FilesWorkspace, request: PreviewRequest, target: String) {
    launch {
        val entry = try {
            withContext(Dispatchers.IO) { request.backend.stat(target) }
        } catch (e: Exception) {
            workspace.toast(tx(R.string.fm_the_linked_file_doesn_t_exist, PosixPath.name(target)))
            return@launch
        }
        if (entry.isDirectory) {
            workspace.previews.clear()
            workspace.tabs.firstOrNull { it.backend === request.backend }?.navigate(entry.path)
        } else {
            workspace.preview(request.backend, entry, replace = false)
        }
    }
}

private class MdEnv(
    val workspace: FilesWorkspace,
    val request: PreviewRequest,
    val baseDir: String,
    val style: FilesStyle,
    val onLink: (String) -> Unit,
)

@Composable
private fun MdBlockView(block: MdBlock, env: MdEnv) {
    val scheme = MaterialTheme.colorScheme
    val body = MaterialTheme.typography.bodyLarge.copy(color = scheme.onBackground, lineHeight = 24.sp)
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 24.sp
                2 -> 20.sp
                3 -> 17.sp
                else -> 15.sp
            }
            Column(Modifier.padding(top = if (block.level <= 2) 14.dp else 10.dp, bottom = 4.dp)) {
                Text(
                    inline(block.content, env, scheme.primary),
                    style = body.copy(fontSize = size, lineHeight = size * 1.35f, fontWeight = FontWeight.Bold),
                )
                if (block.level <= 2) HorizontalDivider(Modifier.padding(top = 5.dp), color = scheme.outline)
            }
        }
        is MdBlock.Paragraph -> Text(inline(block.content, env, scheme.primary), style = body, modifier = Modifier.padding(vertical = 5.dp))
        is MdBlock.CodeBlock -> CodeBlockView(block, env)
        is MdBlock.Quote -> Row(Modifier.padding(vertical = 5.dp).height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(scheme.primary.copy(alpha = 0.6f)))
            Column(Modifier.padding(start = 10.dp)) { block.blocks.forEach { MdBlockView(it, env) } }
        }
        is MdBlock.ListBlock -> Column(Modifier.padding(vertical = 3.dp)) {
            block.items.forEachIndexed { i, item ->
                Row {
                    val marker = when {
                        item.task == true -> "☑"
                        item.task == false -> "☐"
                        block.ordered -> "${block.start + i}."
                        else -> "•"
                    }
                    Text(
                        marker,
                        modifier = Modifier.widthIn(min = 24.dp).padding(top = 5.dp, end = 4.dp),
                        style = body.copy(color = if (item.task == true) scheme.primary else scheme.onSurfaceVariant),
                        textAlign = TextAlign.End,
                    )
                    Column(Modifier.weight(1f)) { item.blocks.forEach { MdBlockView(it, env) } }
                }
            }
        }
        is MdBlock.Table -> TableView(block, env, body)
        is MdBlock.Image -> MdImageView(block, env)
        MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 12.dp), color = scheme.outline, thickness = 1.dp)
    }
}

@Composable
private fun CodeBlockView(block: MdBlock.CodeBlock, env: MdEnv) {
    val scheme = MaterialTheme.colorScheme
    val language = remember(block.language) {
        when (block.language.lowercase()) {
            "kotlin", "kt", "kts" -> CodeLanguage.Kotlin
            "json", "json5", "jsonc" -> CodeLanguage.Json
            "sh", "bash", "shell", "zsh", "console" -> CodeLanguage.Shell
            "xml", "html", "svg" -> CodeLanguage.Xml
            "md", "markdown" -> CodeLanguage.Markdown
            else -> null
        }
    }
    val text = remember(block, env.style.colors.syntax) {
        buildAnnotatedString {
            var state = SyntaxHighlighter.INITIAL
            val lines = block.code.split('\n')
            for ((i, line) in lines.withIndex()) {
                val (annotated, end) = highlightLine(line, language, state, env.style.colors.syntax)
                state = end
                append(annotated)
                if (i < lines.size - 1) append('\n')
            }
        }
    }
    Box(
        Modifier
            .padding(vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(text, style = TextStyle(fontFamily = env.style.mono, fontSize = 12.5.sp, lineHeight = 18.sp, color = scheme.onSurface), softWrap = false)
    }
}

@Composable
private fun TableView(table: MdBlock.Table, env: MdEnv, body: TextStyle) {
    val scheme = MaterialTheme.colorScheme
    val cols = table.header.size
    // 列宽按内容里最长的那格估（中日韩字符算两格），夹在一个合理范围里；总宽超出屏幕就横向滚动
    val widths = remember(table) {
        List(cols) { c ->
            val longest = (listOf(table.header[c]) + table.rows.map { it[c] }).maxOf { cell ->
                Markdown.plainText(cell).fold(0) { n, ch -> n + if (ch.code > 0x2E80) 2 else 1 }
            }
            (longest * 7.6f + 24f).coerceIn(56f, 260f).dp
        }
    }
    val cell = body.copy(fontSize = 13.5.sp, lineHeight = 20.sp)
    Box(Modifier.padding(vertical = 6.dp).horizontalScroll(rememberScrollState())) {
        Column(Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, scheme.outline, RoundedCornerShape(8.dp))) {
            @Composable
            fun row(cells: List<List<MdInline>>, header: Boolean, striped: Boolean) {
                Row(
                    Modifier
                        .height(IntrinsicSize.Min)
                        .background(
                            when {
                                header -> scheme.surfaceVariant
                                striped -> scheme.surface
                                else -> scheme.background
                            },
                        ),
                ) {
                    for (c in 0 until cols) {
                        Text(
                            inline(cells[c], env, scheme.primary),
                            modifier = Modifier.width(widths[c]).padding(horizontal = 10.dp, vertical = 6.dp),
                            style = if (header) cell.copy(fontWeight = FontWeight.Bold) else cell,
                            textAlign = when (table.aligns[c]) {
                                MdBlock.Align.Left -> TextAlign.Start
                                MdBlock.Align.Center -> TextAlign.Center
                                MdBlock.Align.Right -> TextAlign.End
                            },
                        )
                        if (c < cols - 1) Box(Modifier.width(1.dp).fillMaxHeight().background(scheme.outline))
                    }
                }
            }
            row(table.header, header = true, striped = false)
            table.rows.forEachIndexed { i, r ->
                HorizontalDivider(Modifier.width(widths.fold(0.dp) { a, b -> a + b } + (cols - 1).dp), color = scheme.outline)
                row(r, header = false, striped = i % 2 == 1)
            }
        }
    }
}

@Composable
private fun MdImageView(block: MdBlock.Image, env: MdEnv) {
    val scheme = MaterialTheme.colorScheme
    val target = remember(block.url) { resolveMarkdownTarget(block.url, env.baseDir) }
    if (target == null) {
        // 外部图片不联网取：显示替代文字和地址
        Text(
            tx(R.string.fm_external_image_not_loaded, block.alt.ifBlank { tx(R.string.fm_md_image_fallback) }, block.url),
            modifier = Modifier.padding(vertical = 5.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        return
    }
    val bitmap by produceState<Result<Bitmap>?>(null, target) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val entry = env.request.backend.stat(target)
                if (entry.type != FileType.File || FileKinds.of(entry) != FileKind.Image) error(tx(R.string.fm_not_an_image))
                ImageDecoder.decode(Materializer.materialize(env.workspace, env.request.backend, entry)).bitmap
            }
        }
    }
    val result = bitmap
    when {
        result == null -> Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(80.dp).clip(RoundedCornerShape(8.dp)).background(scheme.surfaceVariant))
        result.isSuccess -> {
            val b = result.getOrThrow()
            Image(
                b.asImageBitmap(),
                contentDescription = block.alt,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp)),
            )
        }
        else -> Text(
            tx(R.string.fm_can_t_open_image, block.alt.ifBlank { PosixPath.name(target) }, PosixPath.name(target)),
            modifier = Modifier.padding(vertical = 5.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

/** 行内元素 → AnnotatedString。链接是可点的（[LinkAnnotation.Clickable]，由我们自己处理，不交给系统）。 */
private fun inline(content: List<MdInline>, env: MdEnv, linkColor: Color): AnnotatedString = buildAnnotatedString {
    fun walk(xs: List<MdInline>) {
        for (x in xs) {
            when (x) {
                is MdInline.Text -> append(x.text)
                is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { walk(x.content) }
                is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { walk(x.content) }
                is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { walk(x.content) }
                is MdInline.Code -> withStyle(
                    SpanStyle(fontFamily = env.style.mono, fontSize = 0.92.em, background = linkColor.copy(alpha = 0.12f)),
                ) { append(x.code) }
                is MdInline.Link -> withLink(
                    LinkAnnotation.Clickable(
                        tag = x.url,
                        styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                    ) { env.onLink(x.url) },
                ) { walk(x.content) }
                is MdInline.Image -> append("🖼 ${x.alt}")
                MdInline.LineBreak -> append('\n')
            }
        }
    }
    walk(content)
}
