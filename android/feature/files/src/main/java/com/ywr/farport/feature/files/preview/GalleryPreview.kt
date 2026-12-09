package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.R
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.util.LruCache
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.FileKind
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.Formats
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.FileIcon
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.PreviewRequest
import com.ywr.farport.feature.files.PropertiesDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * 图片与视频的连续浏览：同目录的图片和视频排成一条流，左右滑换项。
 *
 * - 顶栏 `名称 · 3/17`；底部缩略图条可收起（状态记住），懒加载、跟着当前项滚到中间，点缩略图直接跳
 * - 单指横滑换项、双指缩放（判定见 [GalleryGestures]）；放大后翻页器停用，单指变平移
 * - 滑到视频自动**静音**播放（循环），滑走即停并释放播放器；要声音 / 完整控制点「完整播放器」
 * - 相邻一项预先加载（远程文件会提前下到预览缓存），翻页不等待
 */
@Composable
internal fun GalleryPane(
    workspace: FilesWorkspace,
    request: PreviewRequest,
    showBack: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { PreviewPrefs(context) }
    val items = request.stream
    val pagerKeys = remember(items) { FileListing.lazyKeys(items) }
    val pager = rememberPagerState(initialPage = MediaStream.startIndex(items, request.entry)) { items.size }
    var zoomed by remember { mutableStateOf(false) }
    var stripOpen by remember { mutableStateOf(prefs.galleryStrip) }
    var showInfo by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager.currentPage) { zoomed = false }

    val current = items[pager.currentPage.coerceIn(0, items.size - 1)]
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PreviewHeader(
            entry = current,
            subtitle = "${FileKinds.of(current).label} · ${Formats.size(current.size)} · ${request.backend.displayName}",
            counter = MediaStream.counter(pager.currentPage, items.size),
            showBack = showBack,
            onClose = onClose,
        ) { showInfo = true }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            userScrollEnabled = !zoomed,
            beyondViewportPageCount = 1,
            key = { pagerKeys[it] },
        ) { page ->
            val entry = items[page]
            val req = remember(entry) { PreviewRequest(request.backend, entry) }
            val active = pager.settledPage == page
            when (FileKinds.of(entry)) {
                FileKind.Video -> InlineVideo(req, active) {
                    workspace.preview(request.backend, entry, FileKind.Video, replace = false)
                }
                else -> WithLocalFile(workspace, req) { f ->
                    ZoomableImage(f, active = active) { z -> if (page == pager.currentPage) zoomed = z }
                }
            }
        }
        // ── 缩略图条 ──
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChromeAction(if (stripOpen) tx(R.string.fm_gallery_hide_strip) else tx(R.string.fm_gallery_show_strip)) {
                    stripOpen = !stripOpen
                    prefs.galleryStrip = stripOpen
                }
                Box(Modifier.weight(1f))
                if (FileKinds.of(current) == FileKind.Video) {
                    Text(
                        tx(R.string.fm_gallery_video_muted_hint),
                        modifier = Modifier.padding(end = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (stripOpen) {
                ThumbStrip(request.backend, items, pager.currentPage) { i -> scope.launch { pager.animateScrollToPage(i) } }
            }
        }
    }
    if (showInfo) PropertiesDialog(request.backend, current) { showInfo = false }
}

@Composable
private fun ThumbStrip(backend: FileBackend, items: List<FileEntry>, current: Int, onPick: (Int) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = MediaStream.stripTarget(current, 5, items.size))
    val scheme = MaterialTheme.colorScheme
    val px = with(LocalDensity.current) { THUMB_DP.dp.roundToPx() }
    val stepPx = with(LocalDensity.current) { (THUMB_DP + 6).dp.roundToPx() }
    LaunchedEffect(current) {
        // 按「整格」算能同时看到几项（半露的不算），当前项落在中间
        val visible = (state.layoutInfo.viewportSize.width / stepPx).coerceAtLeast(1)
        state.animateScrollToItem(MediaStream.stripTarget(current, visible, items.size))
    }
    val stripKeys = remember(items) { FileListing.lazyKeys(items) }
    LazyRow(
        state = state,
        modifier = Modifier.fillMaxWidth().height((THUMB_DP + 12).dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
    ) {
        items(count = items.size, key = { stripKeys[it] }) { i ->
            val e = items[i]
            val thumb by produceState(Thumbs.cached(backend, e, px), e.path) {
                if (value == null) value = withContext(Thumbs.dispatcher) {
                    ensureActive()
                    Thumbs.load(backend, e, px)
                }
            }
            Box(
                Modifier
                    .size(THUMB_DP.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(scheme.surfaceVariant)
                    .then(if (i == current) Modifier.border(2.dp, scheme.primary, RoundedCornerShape(4.dp)) else Modifier)
                    .clickable { onPick(i) },
                contentAlignment = Alignment.Center,
            ) {
                val b = thumb
                if (b != null) {
                    Image(b.asImageBitmap(), contentDescription = e.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    FileIcon(e, FileKinds.of(e))
                }
                if (FileKinds.of(e) == FileKind.Video) {
                    Text(
                        "▶",
                        modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp).clip(RoundedCornerShape(3.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 3.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/**
 * 缩略图：只给**本机可直读**的文件生成（远程文件要先整份下载，缩略图条不值得为此占带宽，显示类型图标）。
 * 两条后台线程，结果按字节数做 LRU（8 MB，约 100 张 56dp 缩略图）。
 */
internal object Thumbs {
    val dispatcher = Executors.newFixedThreadPool(2) { r -> Thread(r, "wp-thumb").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun key(backend: FileBackend, e: FileEntry, px: Int) = "${backend.id}|${e.path}|${e.modifiedMillis}|$px"

    fun cached(backend: FileBackend, e: FileEntry, px: Int): Bitmap? = cache.get(key(backend, e, px))

    fun load(backend: FileBackend, e: FileEntry, px: Int): Bitmap? {
        val file = runCatching { backend.localFile(e.path) }.getOrNull() ?: return null
        val bmp = runCatching {
            when (FileKinds.of(e)) {
                FileKind.Video -> videoFrame(file, px)
                else -> imageThumb(file, px)
            }
        }.getOrNull() ?: return null
        cache.put(key(backend, e, px), bmp)
        return bmp
    }

    private fun imageThumb(file: File, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { scaleDown(it, px) }
    }

    private fun videoFrame(file: File, px: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            r.getFrameAtTime(0)?.let { scaleDown(it, px) }
        } finally {
            runCatching { r.release() }
        }
    }

    private fun scaleDown(b: Bitmap, px: Int): Bitmap {
        val short = minOf(b.width, b.height)
        if (short <= px * 2) return b
        val f = px * 2f / short
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
    }
}

/**
 * 浏览流里的视频：[active]（停在这一项上）时才创建播放器，**静音、循环**自动播放；
 * 一滑走（或切到后台）就停，离开组合即释放。用 TextureView 而不是 SurfaceView：跟着翻页一起平移不撕裂。
 */
@Composable
private fun InlineVideo(request: PreviewRequest, active: Boolean, onFullPlayer: () -> Unit) {
    if (!active) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("▶", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.headlineLarge)
        }
        return
    }
    val player = remember { MediaPlayer() }
    var error by remember { mutableStateOf<String?>(null) }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var sourceSet by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                val local = request.backend.localFile(request.entry.path)
                if (local != null) player.setDataSource(local.path)
                else player.setDataSource(ReaderDataSource(request.backend.openRandom(request.entry.path)))
            }
            sourceSet = 1
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    LaunchedEffect(sourceSet, surface) {
        val s = surface
        if (sourceSet == 0 || s == null || prepared) return@LaunchedEffect
        player.setSurface(s)
        player.isLooping = true
        player.setVolume(0f, 0f)
        player.setOnPreparedListener { mp ->
            prepared = true
            if (mp.videoWidth > 0 && mp.videoHeight > 0) aspect = mp.videoWidth.toFloat() / mp.videoHeight
            mp.start()
            playing = true
        }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
        player.setOnErrorListener { _, what, extra ->
            error = tx(R.string.fm_the_system_decoder_can_t_play, what, extra)
            playing = false
            true
        }
        runCatching { player.prepareAsync() }.onFailure { error = it.message ?: tx(R.string.fm_can_t_start_playback) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing) {
                runCatching { player.pause() }
                playing = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            runCatching { player.stop() }
            runCatching { player.reset() }
            player.release()
            surface?.release()
        }
    }

    if (error != null) {
        CenterMessage(tx(R.string.fm_playback_failed), detail = error, isError = true, action = tx(R.string.fm_gallery_full_player), onAction = onFullPlayer)
        return
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            surface = Surface(st)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            runCatching { player.setSurface(null) }
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().aspectRatio(aspect, matchHeightConstraintsFirst = false),
        )
        if (!prepared) Text(tx(R.string.fm_loading), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(10.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeAction(if (playing) tx(R.string.fm_pause) else tx(R.string.fm_play), emphasized = true, enabled = prepared) {
                if (playing) {
                    runCatching { player.pause() }
                    playing = false
                } else {
                    runCatching { player.start() }.onSuccess { playing = true }
                }
            }
            ChromeAction(if (muted) tx(R.string.fm_gallery_unmute) else tx(R.string.fm_gallery_mute), enabled = prepared) {
                muted = !muted
                val v = if (muted) 0f else 1f
                runCatching { player.setVolume(v, v) }
            }
            ChromeAction(tx(R.string.fm_gallery_full_player), onClick = onFullPlayer)
        }
        if (muted && prepared) {
            Text(
                tx(R.string.fm_gallery_muted),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 3.dp),
                color = Color.White,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
            )
        }
    }
}

private const val THUMB_DP = 56
