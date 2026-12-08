package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.base.fmt
import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.feature.files.R
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.LocalFilesStyle
import com.ywr.waypoint.feature.files.pinchZoom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * 一个打开着的 PDF。`PdfRenderer` 不是线程安全的、且同一时刻只能打开一页，
 * 所以所有渲染都排到这一条专用线程上。渲染好的位图按字节数做 LRU。
 */
private class PdfDocument(file: File) {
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

    private companion object {
        const val CACHE_BYTES = 64 * 1024 * 1024
    }
}

/**
 * PDF 预览：`android.graphics.pdf.PdfRenderer`，连续滚动（所有页排成一列，只渲染看得见的几页）+ 双指缩放。
 * 缩放时先用图层变换即时跟手，松手后再按新的宽度重新渲染出清晰的位图。
 */
@Composable
internal fun PdfPreview(file: File) {
    var doc by remember { mutableStateOf<PdfDocument?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val aspects = remember { mutableStateListOf<Float>() }

    LaunchedEffect(file) {
        try {
            val d = withContext(kotlinx.coroutines.Dispatchers.IO) { PdfDocument(file) }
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
    DisposableEffect(Unit) { onDispose { doc?.close() } }

    val d = doc
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_open_this_pdf), detail = error, isError = true)
        d == null || aspects.isEmpty() -> CenterMessage(if (d != null && d.pageCount == 0) tx(R.string.fm_this_pdf_has_no_pages) else tx(R.string.fm_opening))
        else -> {
            var zoom by remember { mutableFloatStateOf(1f) }
            var live by remember { mutableFloatStateOf(1f) } // 捏合过程中的临时倍数
            val listState = rememberLazyListState()
            val density = LocalDensity.current
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .pinchZoom(
                        onZoom = { f -> live = (live * f).coerceIn(MIN_ZOOM / zoom, MAX_ZOOM / zoom) },
                        onEnd = {
                            zoom = (zoom * live).coerceIn(MIN_ZOOM, MAX_ZOOM)
                            live = 1f
                        },
                    ),
            ) {
                val viewportPx = constraints.maxWidth
                val pageWidth = maxWidth * zoom
                // 渲染宽度：跟着缩放走，但封顶（单页位图不超过约 4000 px 宽），再大就靠图层放大
                val renderWidth = (viewportPx * zoom).toInt().coerceIn(64, MAX_RENDER_WIDTH)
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
                            val bitmap by produceState(d.cached(index, renderWidth), index, renderWidth) {
                                if (value == null) {
                                    value = withContext(d.dispatcher) {
                                        ensureActive() // 快速划过的页不白渲染
                                        d.render(index, renderWidth)
                                    }
                                }
                            }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = with(density) { 3.dp })
                                    .aspectRatio(aspects.getOrElse(index) { 0.707f })
                                    .background(Color.White),
                                contentAlignment = Alignment.Center,
                            ) {
                                val b = bitmap
                                if (b != null) {
                                    Image(b.asImageBitmap(), contentDescription = tx(R.string.fm_pdf_page, index + 1), contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
                val current by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
                Text(
                    "$current / ${d.pageCount}" + if (zoom * live > 1.01f) fmt("  ·  %.1f×", zoom * live) else "",
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 5f
private const val MAX_RENDER_WIDTH = 4000
