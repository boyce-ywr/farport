package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.LocalFilesStyle

/** 搜索条：输入框 + 命中计数 / 进度 + 上一个 / 下一个 + 结果列表 + 停止。 */
@Composable
internal fun PdfSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    results: SearchResults?,
    searching: Boolean,
    searchedPages: Int,
    pageCount: Int,
    enabled: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onList: () -> Unit,
    onStop: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().background(scheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(tx(R.string.fm_pdf_search_hint), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    enabled = enabled,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            val count = when {
                results == null -> ""
                searching -> tx(R.string.fm_pdf_search_progress, results.size, searchedPages, pageCount)
                results.size == 0 -> tx(R.string.fm_pdf_search_none)
                else -> "${results.current + 1}/${results.size}"
            }
            Text(count, modifier = Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), color = scheme.onSurfaceVariant, maxLines = 1)
            val has = (results?.size ?: 0) > 0
            ChromeAction("‹", enabled = has, description = tx(R.string.fm_pdf_prev_hit), onClick = onPrev)
            ChromeAction("›", enabled = has, description = tx(R.string.fm_pdf_next_hit), onClick = onNext)
            if (searching) ChromeAction(tx(R.string.fm_pdf_stop), onClick = onStop)
            else ChromeAction(tx(R.string.fm_pdf_results), enabled = has, onClick = onList)
        }
        if (searching) SearchProgress(searchedPages, pageCount)
    }
}

/** 目录 / 页面缩略图面板（盖在阅读区上）。没有目录时只有缩略图，并说明原因。 */
@Composable
internal fun PdfNavigatorPanel(
    d: PdfDocument,
    aspects: List<Float>,
    outline: List<OutlineNode>?,
    textState: TextLayerState,
    showPages: Boolean,
    currentPage: Int,
    onTab: (PdfPanel) -> Unit,
    onGo: (page: Int, top: Float) -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasOutline = !outline.isNullOrEmpty()
    Column(Modifier.fillMaxSize().background(scheme.background)) {
        Row(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hasOutline) ChromeAction(tx(R.string.fm_pdf_outline), emphasized = !showPages) { onTab(PdfPanel.Outline) }
            ChromeAction(tx(R.string.fm_pdf_pages), emphasized = showPages) { onTab(PdfPanel.Pages) }
            Box(Modifier.weight(1f))
            ChromeAction("✕", description = tx(R.string.fm_close), onClick = onClose)
        }
        HorizontalDivider(color = scheme.outline)
        if (!hasOutline) {
            Text(
                when (textState) {
                    is TextLayerState.Loading -> tx(R.string.fm_pdf_outline_loading)
                    is TextLayerState.Failed -> tx(R.string.fm_pdf_outline_unavailable)
                    is TextLayerState.Ready -> tx(R.string.fm_pdf_no_outline)
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (showPages || outline == null) PageGrid(d, aspects, currentPage) { onGo(it, -1f) }
        else OutlineList(outline, currentPage, onGo)
    }
}

@Composable
private fun OutlineList(roots: List<OutlineNode>, currentPage: Int, onGo: (Int, Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    var expanded by remember(roots) { mutableStateOf(OutlineTree.initialExpanded(roots)) }
    val rows = remember(roots, expanded) { OutlineTree.rows(roots, expanded) }
    val current = remember(rows, currentPage) { OutlineTree.currentRow(rows, currentPage) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceAtLeast(0))
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(rows, key = { _, r -> r.id }) { i, row ->
            val here = i == current
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (here) scheme.surfaceVariant else scheme.background)
                    .clickable(enabled = row.node.page >= 0, role = Role.Button) { onGo(row.node.page, row.node.top) }
                    .defaultMinSize(minHeight = 44.dp)
                    .padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width((row.depth * 16).dp))
                Box(
                    Modifier
                        .width(40.dp)
                        .defaultMinSize(minHeight = 44.dp)
                        .then(if (row.expandable) Modifier.clickable(role = Role.Button) { expanded = OutlineTree.toggle(expanded, row.id) } else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (row.expandable) Text(if (row.expanded) "▾" else "▸", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    row.node.title.ifEmpty { tx(R.string.fm_pdf_untitled) },
                    modifier = Modifier.weight(1f),
                    style = if (row.depth == 0) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium) else MaterialTheme.typography.bodyMedium,
                    color = if (here) scheme.primary else scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (row.node.page >= 0) "${row.node.page + 1}" else "—",
                    modifier = Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PageGrid(d: PdfDocument, aspects: List<Float>, currentPage: Int, onGo: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = (currentPage - 2).coerceAtLeast(0))
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val thumbPx = with(LocalDensity.current) { 96.dp.roundToPx() }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(96.dp),
            state = gridState,
            modifier = Modifier.fillMaxSize().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count = d.pageCount, key = { it }) { i ->
                Column(
                    Modifier.clip(RoundedCornerShape(4.dp)).clickable(role = Role.Button) { onGo(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PdfThumbnail(
                        d,
                        i,
                        thumbPx,
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspects.getOrElse(i) { 0.707f })
                            .then(if (i == currentPage) Modifier.border(2.dp, scheme.primary) else Modifier.border(1.dp, scheme.outline)),
                    )
                    Text(
                        "${i + 1}",
                        modifier = Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                        color = if (i == currentPage) scheme.primary else scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 搜索结果列表：第几页 + 命中前后的上下文。 */
@Composable
internal fun PdfResultsPanel(
    results: SearchResults?,
    snippets: List<Triple<String, String, String>>,
    searching: Boolean,
    onPick: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val r = results
    Column(Modifier.fillMaxSize().background(scheme.background)) {
        Row(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    r == null -> ""
                    r.size >= MAX_HITS -> tx(R.string.fm_pdf_results_capped, MAX_HITS)
                    searching -> tx(R.string.fm_pdf_results_so_far, r.size)
                    else -> tx(R.string.fm_pdf_results_count, r.size)
                },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
            )
            ChromeAction("✕", description = tx(R.string.fm_close), onClick = onClose)
        }
        HorizontalDivider(color = scheme.outline)
        if (r == null) return@Column
        val state = rememberLazyListState(initialFirstVisibleItemIndex = (r.current - 3).coerceAtLeast(0))
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(count = minOf(r.size, snippets.size)) { i ->
                val hit = r.hits[i]
                val (pre, match, post) = snippets[i]
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (i == r.current) scheme.surfaceVariant else scheme.background)
                        .clickable(role = Role.Button) { onPick(i) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        tx(R.string.fm_pdf_page_short, hit.page + 1),
                        modifier = Modifier.width(56.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                        color = scheme.onSurfaceVariant,
                    )
                    Text(
                        buildAnnotatedString {
                            append(pre)
                            withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.Bold)) { append(match) }
                            append(post)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 输入页码跳转。 */
@Composable
internal fun PageJumpDialog(current: Int, pageCount: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("${current + 1}") }
    val target = text.trim().toIntOrNull()?.takeIf { it in 1..pageCount }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.fm_pdf_jump_to_page)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(7) },
                singleLine = true,
                isError = text.isNotEmpty() && target == null,
                supportingText = { Text(tx(R.string.fm_pdf_page_range, pageCount)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { target?.let { onGo(it - 1) } }),
            )
        },
        confirmButton = {
            TextButton(enabled = target != null, onClick = { target?.let { onGo(it - 1) } }) { Text(tx(R.string.fm_pdf_go)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tx(R.string.fm_cancel)) } },
    )
}
