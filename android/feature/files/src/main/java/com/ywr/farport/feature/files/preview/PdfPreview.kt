package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.PreviewRequest
import com.ywr.farport.feature.files.pinchZoom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 一个打开着的 PDF（渲染侧）。`PdfRenderer` 不是线程安全的、且同一时刻只能打开一页，
 * 所以所有渲染都排到这一条专用线程上。
 *
 * **页缓存上限**：渲染好的位图（阅读页 + 目录面板的缩略图共用）按字节数做 LRU，
 * 上限取 `min(64 MB, 进程堆上限的 1/4)`——1080 px 宽的 A4 页约 6.6 MB，即常见手机上约 9 页；
 * 单页位图宽度另封顶 [MAX_RENDER_WIDTH] px（再放大靠图层缩放）。
 */
internal class PdfDocument(file: File) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(fd)
    } catch (e: Exception) {
        fd.close()
        throw e
    }
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "wp-pdf").apply { isDaemon = true } }
    val dispatcher = executor.asCoroutineDispatcher()
    val pageCount: Int = renderer.pageCount

    private val cache = object : LruCache<Long, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    /** 页面的宽高比（宽/高）。 */
    fun aspect(index: Int): Float = renderer.openPage(index).use { it.width.toFloat() / it.height }

    fun cached(index: Int, width: Int): Bitmap? = cache.get(key(index, width))

    /** 把第 [index] 页渲染成 [width] 像素宽的位图。只在 [dispatcher] 上调用。 */
    fun render(index: Int, width: Int): Bitmap {
        cache.get(key(index, width))?.let { return it }
        return renderer.openPage(index).use { page ->
            val height = (width.toLong() * page.height / page.width).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE) // PDF 页面本身是透明底
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            cache.put(key(index, width), bmp)
            bmp
        }
    }

    private fun key(index: Int, width: Int) = index.toLong() shl 32 or width.toLong()

    fun close() {
        executor.execute {
            runCatching { renderer.close() }
            runCatching { fd.close() }
            cache.evictAll()
        }
        executor.shutdown()
    }

    companion object {
        val CACHE_BYTES: Int = min(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4).toInt()
    }
}

/**
 * 文本层（pdfbox）跑在自己的一条线程上，和渲染线程互不排队：搜索 100 页的同时翻页照样流畅。
 * 搜索按页切成小任务提交，交互请求（长按取词、可见页的文本）能插在两页之间。
 */
private class PdfTextHost {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wp-pdf-text").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    val dispatcher = executor.asCoroutineDispatcher()
    private var layer: PdfTextLayer? = null

    suspend fun open(context: Context, file: File): PdfTextLayer = withContext(dispatcher) {
        PDFBoxResourceLoader.init(context)
        PdfTextLayer.open(file).also { layer = it }
    }

    fun close() {
        executor.execute { runCatching { layer?.close() } }
        executor.shutdown()
    }
}

internal sealed interface TextLayerState {
    data object Loading : TextLayerState
    class Ready(val layer: PdfTextLayer) : TextLayerState
    class Failed(val reason: String) : TextLayerState
}

internal enum class PdfPanel { None, Outline, Pages, Results }

/**
 * PDF 预览：渲染走平台 `PdfRenderer`（快、出位图），目录 / 文本选择 / 搜索走 pdfbox 的文本层（后台线程，不挡首屏）。
 *
 * - 连续滚动 + 双指缩放（缩放时先图层变换跟手，松手按新宽度重渲）
 * - 顶栏：目录（多级可折叠；没有目录时是页面缩略图）、全文搜索（边搜边出结果、可停止、上一个 / 下一个、结果列表）
 * - 底栏：页码滑杆 + 「第 x / y 页」（点开输入页码跳转）；退出时记住读到哪一页，下次打开回到那里
 * - 长按选词、拖动扩展 / 拖手柄调整，选区用 pdfbox 的字形坐标画在位图上；「复制」只复制选中的字
 * - pdfbox 打不开（需要口令、损坏、证书加密）时照常渲染，顶上说明「没有目录与文本」
 */
@Composable
internal fun PdfPreview(workspace: FilesWorkspace, request: PreviewRequest, file: File) {
    val context = LocalContext.current
    var doc by remember { mutableStateOf<PdfDocument?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val aspects = remember { mutableStateListOf<Float>() }
    val textHost = remember { PdfTextHost() }
    var textState by remember { mutableStateOf<TextLayerState>(TextLayerState.Loading) }
    val firstPage = remember { CompletableDeferred<Unit>() }
    val timer = remember { WpLog.timer() }

    LaunchedEffect(file) {
        try {
            val d = withContext(Dispatchers.IO) { PdfDocument(file) }
            doc = d
            // 先用第一页的比例占位，再在渲染线程上把每页的真实比例补齐（混合横竖页的文档）
            val first = withContext(d.dispatcher) { if (d.pageCount > 0) d.aspect(0) else 0.707f }
            aspects.addAll(List(d.pageCount) { first })
            for (i in 1 until d.pageCount) {
                val a = withContext(d.dispatcher) { d.aspect(i) }
                if (a != aspects[i]) aspects[i] = a
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            error = tx(R.string.fm_this_pdf_is_password_protected_the)
        } catch (e: Exception) {
            error = e.message ?: tx(R.string.fm_not_a_valid_pdf)
        }
    }
    // 文本层等首屏出来再开（最多等 1.5 s），不和第一页的渲染抢 CPU
    LaunchedEffect(file) {
        withTimeoutOrNull(1500) { firstPage.await() }
        val t = WpLog.timer()
        textState = try {
            val layer = textHost.open(context.applicationContext, file)
            WpLog.event("pdf", "text_layer", "ms" to t.ms(), "pages" to layer.pageCount)
            TextLayerState.Ready(layer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            TextLayerState.Failed(tx(R.string.fm_pdf_text_reason_password))
        } catch (e: Throwable) {
            // 证书加密需要 BouncyCastle（没打包）会是 NoClassDefFoundError；超大文档可能 OOM——都只降级不崩
            WpLog.w("pdf", "text layer unavailable: ${e.javaClass.simpleName}")
            TextLayerState.Failed(e.message?.take(120) ?: e.javaClass.simpleName)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            doc?.close()
            textHost.close()
        }
    }

    val d = doc
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_open_this_pdf), detail = error, isError = true)
        d == null || aspects.isEmpty() -> CenterMessage(if (d != null && d.pageCount == 0) tx(R.string.fm_this_pdf_has_no_pages) else tx(R.string.fm_opening))
        else -> PdfViewer(workspace, request, d, aspects, textHost, textState) {
            if (!firstPage.isCompleted) {
                firstPage.complete(Unit)
                WpLog.event("pdf", "first_page", "ms" to timer.ms(), "pages" to d.pageCount)
            }
        }
    }
}

@Composable
private fun PdfViewer(
    workspace: FilesWorkspace,
    request: PreviewRequest,
    d: PdfDocument,
    aspects: List<Float>,
    textHost: PdfTextHost,
    textState: TextLayerState,
    onFirstPage: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { PreviewPrefs(context) }
    val docKey = remember(request) { ReadingPositions.key(request.backend.id, request.entry.path) }
    val startPage = remember { ReadingPositions.restore(prefs.lastPage(docKey), d.pageCount) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startPage)
    val layer = (textState as? TextLayerState.Ready)?.layer

    var zoom by remember { mutableFloatStateOf(1f) }
    var live by remember { mutableFloatStateOf(1f) } // 捏合过程中的临时倍数
    var viewportWidthPx by remember { mutableIntStateOf(1) }
    var viewportHeightPx by remember { mutableIntStateOf(1) }
    var panel by remember { mutableStateOf(PdfPanel.None) }
    var jumpOpen by remember { mutableStateOf(false) }
    var sliderDrag by remember { mutableStateOf<Float?>(null) }

    // 文本层：只给看得见的页（和搜索命中的页）取，离开远了就丢（pdfbox 那边还有 48 页的 LRU）
    val pageTexts = remember { mutableStateMapOf<Int, PageText>() }
    var selection by remember { mutableStateOf<TextSelection?>(null) }

    // 搜索
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<SearchResults?>(null) }
    val snippets = remember { mutableStateListOf<Triple<String, String, String>>() }
    var searchedPages by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val currentPage by remember { derivedStateOf { centerItem(listState.layoutInfo) ?: listState.firstVisibleItemIndex } }

    fun pageHeightPx(page: Int): Float = viewportWidthPx * zoom / aspects.getOrElse(page) { 0.707f }

    /** 跳到第 [page] 页；[top] ≥ 0 时让页内这个位置（0..1）落在视口上部约 1/5 处。 */
    fun goTo(page: Int, top: Float = -1f) {
        val p = page.coerceIn(0, d.pageCount - 1)
        selection = null
        scope.launch {
            val offset = if (top >= 0f) (top * pageHeightPx(p) - viewportHeightPx * 0.2f).roundToInt().coerceAtLeast(0) else 0
            listState.scrollToItem(p, offset)
        }
    }

    fun reveal(hit: SearchHit?) {
        hit ?: return
        val box = pageTexts[hit.page]?.rects(hit.start, hit.end)?.firstOrNull()
        goTo(hit.page, box?.top ?: -1f)
    }

    fun stopSearch() {
        searchJob?.cancel()
        searchJob = null
        searching = false
    }

    fun runSearch(q: String) {
        stopSearch()
        snippets.clear()
        searchedPages = 0
        val text = q.trim()
        val l = layer
        if (text.isEmpty() || l == null) {
            results = null
            return
        }
        results = SearchResults(text)
        val from = currentPage
        searchJob = scope.launch {
            searching = true
            val t = WpLog.timer()
            var jumped = false
            try {
                val batch = ArrayList<SearchHit>()
                val batchSnippets = ArrayList<Triple<String, String, String>>()
                fun flush() {
                    if (batch.isEmpty()) return
                    var r = (results ?: SearchResults(text)).append(batch)
                    snippets.addAll(batchSnippets)
                    batch.clear()
                    batchSnippets.clear()
                    if (!jumped && r.hits.any { it.page >= from }) {
                        r = r.select(r.firstFrom(from))
                        jumped = true
                        results = r
                        reveal(r.currentHit)
                    } else {
                        results = r
                    }
                }
                for (p in 0 until d.pageCount) {
                    // 每页单独提交到文本线程：取消在页与页之间立刻生效，交互请求也能插队
                    val pt = withContext(textHost.dispatcher) { l.pageText(p) }
                    ensureActive()
                    val total = (results?.size ?: 0) + batch.size
                    for (r in PdfSearch.find(pt.text, text)) {
                        if (total + batch.size >= MAX_HITS) break
                        batch += SearchHit(p, r.first, r.last)
                        batchSnippets += PdfSearch.snippet(pt.text, r.first, r.last)
                        pageTexts[p] = pt
                    }
                    searchedPages = p + 1
                    if (batch.isNotEmpty() && (!jumped || p % 8 == 7)) flush()
                    if (total + batch.size >= MAX_HITS) break
                }
                flush()
                results?.let { r -> if (!jumped && r.size > 0) results = r.select(r.firstFrom(from)).also { reveal(it.currentHit) } }
                WpLog.event("pdf", "search", "pages" to d.pageCount, "hits" to (results?.size ?: 0), "ms" to t.ms())
            } finally {
                searching = false
            }
        }
    }

    // 记住阅读位置（停下来 0.6 s 才写）
    LaunchedEffect(docKey) {
        snapshotFlow { currentPage }.collectLatest { p ->
            delay(600)
            prefs.saveLastPage(docKey, p)
        }
    }
    LaunchedEffect(Unit) {
        if (startPage > 0) workspace.toast(tx(R.string.fm_pdf_resumed, startPage + 1, d.pageCount))
    }
    // 离开远了的页丢掉文本（搜索命中的当前页除外）
    LaunchedEffect(Unit) {
        snapshotFlow { currentPage }.collectLatest { c ->
            delay(300)
            val keep = results?.currentHit?.page
            pageTexts.keys.filter { kotlin.math.abs(it - c) > 12 && it != keep && it != selection?.page }.forEach { pageTexts.remove(it) }
        }
    }
    // 搜索框打字停 0.35 s 自动搜
    LaunchedEffect(query, layer) {
        if (!searchOpen) return@LaunchedEffect
        delay(350)
        if (query.trim() != results?.query) runSearch(query)
    }

    Column(Modifier.fillMaxSize()) {
        PdfToolbar(
            textState = textState,
            outlineCount = layer?.let { OutlineTree.count(it.outline) } ?: 0,
            zoomLabel = if (zoom * live > 1.01f) fmt("%.1f×", zoom * live) else null,
            onOutline = { panel = if (panel == PdfPanel.Outline || panel == PdfPanel.Pages) PdfPanel.None else PdfPanel.Outline },
            onSearch = {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    stopSearch()
                    results = null
                    if (panel == PdfPanel.Results) panel = PdfPanel.None
                }
            },
        )
        if (textState is TextLayerState.Failed) {
            Text(
                tx(R.string.fm_pdf_text_unavailable, textState.reason),
                modifier = Modifier.fillMaxWidth().background(scheme.surfaceVariant).padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        if (searchOpen) {
            PdfSearchBar(
                query = query,
                onQuery = { query = it },
                onSubmit = { runSearch(query) },
                results = results,
                searching = searching,
                searchedPages = searchedPages,
                pageCount = d.pageCount,
                enabled = layer != null,
                onPrev = { results = results?.prev()?.also { reveal(it.currentHit) } },
                onNext = { results = results?.next()?.also { reveal(it.currentHit) } },
                onList = { panel = if (panel == PdfPanel.Results) PdfPanel.None else PdfPanel.Results },
                onStop = { stopSearch() },
            )
        }
        HorizontalDivider(color = scheme.outline)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .background(scheme.surfaceVariant)
                    .pinchZoom(
                        onZoom = { f -> live = (live * f).coerceIn(MIN_ZOOM / zoom, MAX_ZOOM / zoom) },
                        onEnd = {
                            zoom = (zoom * live).coerceIn(MIN_ZOOM, MAX_ZOOM)
                            live = 1f
                        },
                    ),
            ) {
                viewportWidthPx = constraints.maxWidth
                viewportHeightPx = constraints.maxHeight
                val pageWidth = maxWidth * zoom
                // 渲染宽度：跟着缩放走，但封顶（单页位图不超过约 4000 px 宽），再大就靠图层放大
                val renderWidth = (constraints.maxWidth * zoom).toInt().coerceIn(64, MAX_RENDER_WIDTH)
                val hitsByPage = remember(results) { results?.hits?.groupBy { it.page } ?: emptyMap() }
                Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .width(pageWidth)
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = live
                                scaleY = live
                                transformOrigin = TransformOrigin(0f, 0f)
                            },
                    ) {
                        items(count = d.pageCount, key = { it }) { index ->
                            PdfPageItem(
                                d = d,
                                index = index,
                                renderWidth = renderWidth,
                                aspect = aspects.getOrElse(index) { 0.707f },
                                pageText = pageTexts[index],
                                textReady = layer != null,
                                hits = hitsByPage[index].orEmpty(),
                                currentHit = results?.currentHit,
                                selection = selection?.takeIf { it.page == index },
                                anySelection = selection != null,
                                onRendered = onFirstPage,
                                onNeedText = {
                                    if (layer != null && pageTexts[index] == null) {
                                        scope.launch { pageTexts[index] = withContext(textHost.dispatcher) { layer.pageText(index) } }
                                    }
                                },
                                onSelect = { sel -> selection = sel },
                                onNoText = {
                                    workspace.toast(
                                        when (textState) {
                                            is TextLayerState.Loading -> tx(R.string.fm_pdf_text_loading)
                                            is TextLayerState.Failed -> tx(R.string.fm_pdf_no_text_layer)
                                            is TextLayerState.Ready -> tx(R.string.fm_pdf_page_has_no_text)
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            selection?.let { sel ->
                val pt = pageTexts[sel.page]
                if (pt != null) {
                    SelectionBar(
                        chars = pt.slice(sel.start, sel.endExclusive).length,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                        onCopy = {
                            val s = pt.slice(sel.start, sel.endExclusive)
                            copyToClipboard(context, s)
                            workspace.toast(tx(R.string.fm_pdf_copied_chars, s.length))
                            selection = null
                        },
                        onSelectPage = { selection = TextSelection(sel.page, 0, max(0, pt.length - 1)) },
                        onCancel = { selection = null },
                    )
                }
            }

            when (panel) {
                PdfPanel.Outline, PdfPanel.Pages -> PdfNavigatorPanel(
                    d = d,
                    aspects = aspects,
                    outline = layer?.outline,
                    textState = textState,
                    showPages = panel == PdfPanel.Pages || layer?.outline.isNullOrEmpty(),
                    currentPage = currentPage,
                    onTab = { panel = it },
                    onGo = { page, top ->
                        goTo(page, top)
                        panel = PdfPanel.None
                    },
                    onClose = { panel = PdfPanel.None },
                )
                PdfPanel.Results -> PdfResultsPanel(
                    results = results,
                    snippets = snippets,
                    searching = searching,
                    onPick = { i ->
                        results = results?.select(i)?.also { reveal(it.currentHit) }
                        panel = PdfPanel.None
                    },
                    onClose = { panel = PdfPanel.None },
                )
                PdfPanel.None -> Unit
            }
        }

        // ── 底栏：页码滑杆 + 第 x / y 页 ──
        Row(
            Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shown = sliderDrag?.roundToInt() ?: currentPage
            if (d.pageCount > 1) {
                Slider(
                    value = sliderDrag ?: currentPage.toFloat(),
                    onValueChange = { v ->
                        sliderDrag = v
                        scope.launch { listState.scrollToItem(v.roundToInt().coerceIn(0, d.pageCount - 1)) }
                    },
                    onValueChangeFinished = { sliderDrag = null },
                    valueRange = 0f..(d.pageCount - 1).toFloat(),
                    colors = SliderDefaults.colors(thumbColor = scheme.primary, activeTrackColor = scheme.primary, inactiveTrackColor = scheme.outline),
                    modifier = Modifier.weight(1f),
                )
            } else {
                Box(Modifier.weight(1f))
            }
            ChromeAction(
                tx(R.string.fm_pdf_page_of, shown + 1, d.pageCount),
                description = tx(R.string.fm_pdf_jump_to_page),
            ) { jumpOpen = true }
        }
    }

    if (jumpOpen) {
        PageJumpDialog(current = currentPage, pageCount = d.pageCount, onDismiss = { jumpOpen = false }) { p ->
            jumpOpen = false
            goTo(p)
        }
    }
}

/** 视口中线落在哪一页上（比「第一个可见项」更接近「正在读的页」）。 */
private fun centerItem(info: LazyListLayoutInfo): Int? {
    val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo.firstOrNull { it.offset <= mid && it.offset + it.size > mid }?.index
}

@Composable
private fun PdfPageItem(
    d: PdfDocument,
    index: Int,
    renderWidth: Int,
    aspect: Float,
    pageText: PageText?,
    textReady: Boolean,
    hits: List<SearchHit>,
    currentHit: SearchHit?,
    selection: TextSelection?,
    anySelection: Boolean,
    onRendered: () -> Unit,
    onNeedText: () -> Unit,
    onSelect: (TextSelection?) -> Unit,
    onNoText: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bitmap by produceState(d.cached(index, renderWidth), index, renderWidth) {
        if (value == null) {
            value = withContext(d.dispatcher) {
                ensureActive() // 快速划过的页不白渲染
                d.render(index, renderWidth)
            }
        }
    }
    if (bitmap != null) LaunchedEffect(Unit) { onRendered() }
    // 文本层可能比页面晚就绪（首屏先出、pdfbox 后开）：就绪后再补取一次
    LaunchedEffect(index, pageText == null, textReady) { if (pageText == null && textReady) onNeedText() }

    val textRef = remember { arrayOfNulls<PageText>(1) }
    textRef[0] = pageText
    val selRef = remember { arrayOfNulls<TextSelection>(1) }
    selRef[0] = selection
    val anySelRef = remember { BooleanArray(1) }
    anySelRef[0] = anySelection

    val hitColor = scheme.primary.copy(alpha = 0.30f)
    val currentColor = scheme.primary.copy(alpha = 0.55f)
    val selColor = LocalFilesStyle.current.colors.syntax.link.copy(alpha = 0.32f)
    val handleColor = LocalFilesStyle.current.colors.syntax.link

    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .aspectRatio(aspect)
            .background(Color.White)
            // 长按选词，按住继续拖 = 扩展选区
            .pointerInput(index) {
                var word = IntRange.EMPTY
                detectDragGesturesAfterLongPress(
                    onDragStart = { o ->
                        val pt = textRef[0]
                        val i = pt?.hitTest(o.x / size.width, o.y / size.height) ?: -1
                        if (pt == null || i < 0) {
                            word = IntRange.EMPTY
                            onNoText()
                        } else {
                            word = pt.wordAt(i)
                            onSelect(TextSelection(index, word.first, word.last))
                        }
                    },
                    onDrag = { change, _ ->
                        val pt = textRef[0]
                        if (pt != null && !word.isEmpty()) {
                            change.consume()
                            val i = pt.hitTest(change.position.x / size.width, change.position.y / size.height)
                            if (i >= 0) {
                                onSelect(if (i >= word.first) TextSelection(index, word.first, max(i, word.last)) else TextSelection(index, word.last, i))
                            }
                        }
                    },
                )
            }
            // 已有选区时：拖两端的手柄调整；点别处取消
            .pointerInput(index) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!anySelRef[0]) return@awaitEachGesture
                    val sel = selRef[0]
                    val pt = textRef[0]
                    val rects = if (sel != null && pt != null) pt.rects(sel.start, sel.endExclusive) else emptyList()
                    val slop = 28.dp.toPx()
                    val startHandle = rects.firstOrNull()?.let { Offset(it.left * size.width, it.bottom * size.height) }
                    val endHandle = rects.lastOrNull()?.let { Offset(it.right * size.width, it.bottom * size.height) }
                    fun near(p: Offset?) = p != null && hypot(down.position.x - p.x, down.position.y - p.y) < slop
                    val draggingEnd = near(endHandle)
                    val draggingStart = !draggingEnd && near(startHandle)
                    if (sel != null && pt != null && (draggingEnd || draggingStart)) {
                        down.consume()
                        val fixed = if (draggingEnd) sel.start else sel.endExclusive - 1
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            c.consume()
                            val i = pt.hitTest(c.position.x / size.width, c.position.y / size.height)
                            if (i >= 0) onSelect(TextSelection(index, fixed, i))
                        }
                    } else {
                        if (waitForUpOrCancellation() != null) onSelect(null)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        if (b != null) {
            Image(b.asImageBitmap(), contentDescription = tx(R.string.fm_pdf_page, index + 1), contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        }
        if (pageText != null && (hits.isNotEmpty() || selection != null)) {
            Canvas(Modifier.fillMaxSize()) {
                fun rect(r: NRect, color: Color) = drawRect(color, Offset(r.left * size.width, r.top * size.height), Size(r.width * size.width, r.height * size.height))
                for (h in hits) {
                    val isCurrent = h == currentHit
                    for (r in pageText.rects(h.start, h.end)) {
                        rect(r, if (isCurrent) currentColor else hitColor)
                        if (isCurrent) {
                            drawRect(
                                scheme.primary,
                                Offset(r.left * size.width, r.top * size.height),
                                Size(r.width * size.width, r.height * size.height),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }
                    }
                }
                if (selection != null) {
                    val rs = pageText.rects(selection.start, selection.endExclusive)
                    rs.forEach { rect(it, selColor) }
                    val radius = 7.dp.toPx()
                    rs.firstOrNull()?.let { drawCircle(handleColor, radius, Offset(it.left * size.width, it.bottom * size.height + radius * 0.6f)) }
                    rs.lastOrNull()?.let { drawCircle(handleColor, radius, Offset(it.right * size.width, it.bottom * size.height + radius * 0.6f)) }
                }
            }
        }
    }
}

@Composable
private fun SelectionBar(chars: Int, modifier: Modifier, onCopy: () -> Unit, onSelectPage: () -> Unit, onCancel: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            // 浅色主题下页面和 surface 都是白的：加阴影 + 描边，浮条才看得出来
            .shadow(6.dp, RoundedCornerShape(10.dp))
            .border(1.dp, scheme.outline, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surface)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            tx(R.string.fm_pdf_selected_chars, chars),
            modifier = Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
            color = scheme.onSurfaceVariant,
        )
        ChromeAction(tx(R.string.fm_copy), emphasized = true, onClick = onCopy)
        ChromeAction(tx(R.string.fm_pdf_select_page), onClick = onSelectPage)
        ChromeAction(tx(R.string.fm_cancel), onClick = onCancel)
    }
}

@Composable
private fun PdfToolbar(
    textState: TextLayerState,
    outlineCount: Int,
    zoomLabel: String?,
    onOutline: () -> Unit,
    onSearch: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeAction(if (outlineCount > 0) tx(R.string.fm_pdf_outline_count, outlineCount) else tx(R.string.fm_pdf_outline), emphasized = true, onClick = onOutline)
        ChromeAction(tx(R.string.fm_pdf_search), enabled = textState is TextLayerState.Ready, onClick = onSearch)
        Box(Modifier.weight(1f))
        val status = when (textState) {
            is TextLayerState.Loading -> tx(R.string.fm_pdf_text_loading)
            is TextLayerState.Failed -> tx(R.string.fm_pdf_no_text_layer)
            is TextLayerState.Ready -> tx(R.string.fm_pdf_long_press_hint)
        }
        Text(
            listOfNotNull(status, zoomLabel).joinToString("  ·  "),
            modifier = Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

internal fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText("PDF", text))
}

/** 共享给面板文件用：页面缩略图（同一个渲染线程 + LRU）。 */
@Composable
internal fun PdfThumbnail(d: PdfDocument, index: Int, widthPx: Int, modifier: Modifier) {
    val bitmap by produceState(d.cached(index, widthPx), index, widthPx) {
        if (value == null) value = withContext(d.dispatcher) {
            ensureActive()
            d.render(index, widthPx)
        }
    }
    Box(modifier.background(Color.White)) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = tx(R.string.fm_pdf_page, index + 1), contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
internal fun SearchProgress(done: Int, total: Int) {
    LinearProgressIndicator(
        progress = { if (total > 0) done.toFloat() / total else 0f },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.outline,
    )
}

/** 结果上限：一份几千页的文档搜一个常见字，不让命中列表把内存吃光。 */
internal const val MAX_HITS = 5000
private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 5f
private const val MAX_RENDER_WIDTH = 4000
