package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.feature.files.R
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ywr.waypoint.core.files.FileKind
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.core.files.RandomReader
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.ChromeAction
import com.ywr.waypoint.feature.files.LocalFilesStyle
import com.ywr.waypoint.feature.files.PreviewRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 把后端的随机读包成 MediaPlayer 能用的数据源：SFTP / SAF 上的音视频边读边播、可拖动，不用整份先下载。 */
private class ReaderDataSource(private val reader: RandomReader) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= reader.size) return -1
        val n = reader.readFully(position, buffer, offset, size)
        return if (n <= 0) -1 else n
    }

    override fun getSize(): Long = reader.size

    override fun close() = reader.close()
}

/**
 * 视频 / 音频预览。
 *
 * **为什么用系统的 `MediaPlayer` 而不是 Media3(ExoPlayer)**：体积。`MediaPlayer` 在系统框架里，
 * 对 APK 是 0 字节；Media3 实测（media3-exoplayer + media3-ui 1.11.1，R8 之后）让 release 包
 * 从 2.55 MB 涨到 3.41 MB，**+0.86 MB**，相当于整个 App 的三分之一。本应用只需要「点开、播放/暂停、拖动」，
 * 不需要自适应码率、DRM、播放列表；平台解码器覆盖的 MP4/MKV/WebM/MP3/AAC/FLAC/Ogg/Opus/WAV 已经够用，
 * 而且 `MediaDataSource` 让 SFTP/SAF 上的文件也能边读边播。将来要字幕轨、倍速、流媒体协议再换。
 */
@Composable
internal fun MediaPreview(request: PreviewRequest) {
    val scheme = MaterialTheme.colorScheme
    val isVideo = request.kind == FileKind.Video
    val player = remember { MediaPlayer() }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var durationMs by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var surfaceReady by remember { mutableStateOf(!isVideo) }
    var sourceSet by remember { mutableStateOf(false) }

    // 数据源：本机文件直接给路径；否则走随机读
    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                val local = request.backend.localFile(request.entry.path)
                if (local != null) player.setDataSource(local.path)
                else player.setDataSource(ReaderDataSource(request.backend.openRandom(request.entry.path)))
            }
            sourceSet = true
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    // 视频要等 Surface 就绪再 prepare，否则部分机型只有声音没有画面
    LaunchedEffect(sourceSet, surfaceReady) {
        if (!sourceSet || !surfaceReady || prepared) return@LaunchedEffect
        player.setOnPreparedListener { mp ->
            prepared = true
            durationMs = mp.duration.coerceAtLeast(0)
            if (mp.videoWidth > 0 && mp.videoHeight > 0) aspect = mp.videoWidth.toFloat() / mp.videoHeight
            mp.start()
            playing = true
        }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
        player.setOnCompletionListener {
            playing = false
            positionMs = durationMs
        }
        player.setOnErrorListener { _, what, extra ->
            error = tx(R.string.fm_the_system_decoder_can_t_play, what, extra)
            playing = false
            true
        }
        runCatching { player.prepareAsync() }.onFailure { error = it.message ?: tx(R.string.fm_can_t_start_playback) }
    }

    LaunchedEffect(playing) {
        while (isActive && playing) {
            if (seeking == null) positionMs = runCatching { player.currentPosition }.getOrDefault(positionMs)
            delay(250)
        }
    }

    // 切到后台就暂停；离开预览就释放播放器（连同它持有的 SFTP 文件句柄）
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
            runCatching { player.reset() }
            player.release()
        }
    }

    if (error != null) {
        CenterMessage(tx(R.string.fm_playback_failed), detail = error, isError = true)
        return
    }

    Column(Modifier.fillMaxSize().background(scheme.background)) {
        Box(Modifier.weight(1f).fillMaxWidth().background(if (isVideo) Color.Black else scheme.background), contentAlignment = Alignment.Center) {
            if (isVideo) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(h: SurfaceHolder) {
                                    runCatching { player.setDisplay(h) }
                                    surfaceReady = true
                                }

                                override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {}

                                override fun surfaceDestroyed(h: SurfaceHolder) {
                                    runCatching { player.setDisplay(null) }
                                }
                            })
                        }
                    },
                    modifier = Modifier.fillMaxWidth().aspectRatio(aspect, matchHeightConstraintsFirst = false),
                )
                if (!prepared) Text(tx(R.string.fm_loading), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("♪", style = MaterialTheme.typography.bodyLarge.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize * 4), color = LocalFilesStyle.current.colors.media)
                    Text(request.entry.name, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, modifier = Modifier.padding(horizontal = 24.dp))
                    Text(if (prepared) Formats.size(request.entry.size) else tx(R.string.fm_loading), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }

        // ── 控制条 ──
        Column(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 8.dp)) {
            Slider(
                value = seeking ?: if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                onValueChange = { seeking = it },
                onValueChangeFinished = {
                    seeking?.let { f ->
                        val target = (f * durationMs).toInt()
                        runCatching { player.seekTo(target) }
                        positionMs = target
                    }
                    seeking = null
                },
                enabled = prepared && durationMs > 0,
                colors = SliderDefaults.colors(thumbColor = scheme.primary, activeTrackColor = scheme.primary, inactiveTrackColor = scheme.outline),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ChromeAction(if (playing) tx(R.string.fm_pause) else tx(R.string.fm_play), emphasized = true, enabled = prepared) {
                    if (playing) {
                        runCatching { player.pause() }
                        playing = false
                    } else {
                        if (positionMs >= durationMs && durationMs > 0) runCatching { player.seekTo(0) }
                        runCatching { player.start() }.onSuccess { playing = true }
                    }
                }
                ChromeAction("−10s", enabled = prepared) {
                    val t = (player.currentPosition - 10_000).coerceAtLeast(0)
                    runCatching { player.seekTo(t) }
                    positionMs = t
                }
                ChromeAction("+10s", enabled = prepared) {
                    val t = (player.currentPosition + 10_000).coerceAtMost(durationMs)
                    runCatching { player.seekTo(t) }
                    positionMs = t
                }
                Box(Modifier.weight(1f))
                Text(
                    "${Formats.duration((seeking?.let { it * durationMs } ?: positionMs.toFloat()).toLong())} / ${Formats.duration(durationMs.toLong())}",
                    modifier = Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}
