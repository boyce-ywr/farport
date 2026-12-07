package com.ywr.waypoint.feature.files.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.files.FileKind
import com.ywr.waypoint.core.files.FileKinds
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.core.files.OpMonitor
import com.ywr.waypoint.core.files.PosixPath
import com.ywr.waypoint.core.files.text.TextLoader
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.ChromeAction
import com.ywr.waypoint.feature.files.FileIcon
import com.ywr.waypoint.feature.files.FilesWorkspace
import com.ywr.waypoint.feature.files.LocalFilesStyle
import com.ywr.waypoint.feature.files.Materializer
import com.ywr.waypoint.feature.files.PreviewRequest
import com.ywr.waypoint.feature.files.PropertiesDialog
import com.ywr.waypoint.feature.files.PropertyRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 预览/打开矩阵的入口：按文件类型分发到各个预览器。**一律在应用内打开**——这个模块里没有任何
 * `Intent.ACTION_VIEW`；不认识的类型显示「不支持预览 + 文件信息」，绝不弹外部应用。
 */
@Composable
fun PreviewPane(
    workspace: FilesWorkspace,
    request: PreviewRequest,
    showBack: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    key(request) {
        var showInfo by remember { mutableStateOf(false) }
        Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            PreviewHeader(request, showBack, onClose) { showInfo = true }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Box(Modifier.fillMaxSize()) { PreviewBody(workspace, request) }
        }
        if (showInfo) PropertiesDialog(request.backend, request.entry) { showInfo = false }
    }
}

@Composable
private fun PreviewHeader(request: PreviewRequest, showBack: Boolean, onClose: () -> Unit, onInfo: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val entry = request.entry
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeAction(if (showBack) "‹" else "✕", onClick = onClose)
        FileIcon(entry, FileKinds.of(entry), Modifier.padding(horizontal = 4.dp))
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(entry.name, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                "${request.kind.label} · ${Formats.size(entry.size)} · ${request.backend.displayName}",
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ChromeAction("属性", onClick = onInfo)
    }
}

@Composable
private fun PreviewBody(workspace: FilesWorkspace, request: PreviewRequest) {
    when (request.kind) {
        FileKind.Folder -> CenterMessage("这是一个文件夹")
        FileKind.Text, FileKind.Code -> TextPreview(request.backend, request.entry, FileKinds.language(request.entry.name))
        FileKind.Markdown -> MarkdownPreview(workspace, request)
        FileKind.Html -> HtmlPreview(request)
        FileKind.Video, FileKind.Audio -> MediaPreview(request)
        FileKind.Image -> WithLocalFile(workspace, request) { ImagePreview(it) }
        FileKind.Pdf -> WithLocalFile(workspace, request) { PdfPreview(it) }
        FileKind.Apk -> WithLocalFile(workspace, request) { ApkPreview(workspace, request, it) }
        FileKind.Archive -> WithLocalFile(workspace, request) { ArchivePreview(workspace, request, it) }
        FileKind.Unknown -> UnknownPreview(workspace, request)
    }
}

/**
 * 需要本地文件的预览器（图片解码、PdfRenderer、PackageManager、ZipFile）先经过这里：
 * 本机文件直接用；SAF / SFTP 的先下到预览缓存，期间显示进度，可以随时返回取消。
 */
@Composable
internal fun WithLocalFile(workspace: FilesWorkspace, request: PreviewRequest, content: @Composable (File) -> Unit) {
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(0L) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        val bytes = AtomicLong()
        val ticker = launch {
            while (isActive) {
                done = bytes.get()
                delay(100)
            }
        }
        try {
            file = withContext(Dispatchers.IO) {
                val monitor = object : OpMonitor {
                    override val cancelled: Boolean get() = !isActive
                    override fun onBytes(delta: Long) {
                        bytes.addAndGet(delta)
                    }
                }
                Materializer.materialize(workspace, request.backend, request.entry, monitor)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            ticker.cancel()
        }
    }
    val f = file
    when {
        f != null -> content(f)
        error != null -> CenterMessage("打不开这个文件", detail = error, isError = true, action = "重试") { attempt++ }
        else -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val total = request.entry.size
            Text(
                if (done > 0) "正在取回文件  ${Formats.size(done)} / ${Formats.size(total)}" else "正在打开…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (done > 0 && total > 0) {
                LinearProgressIndicator(
                    progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.padding(top = 10.dp).fillMaxWidth(0.6f).height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/**
 * 扩展名不认识的文件：先看内容。像文本就按文本打开；否则明确告诉用户「不支持预览」，
 * 给出文件信息和开头的十六进制，外加两个应用内的出路（硬按文本看 / 是 zip 容器就按压缩包看）。
 */
@Composable
private fun UnknownPreview(workspace: FilesWorkspace, request: PreviewRequest) {
    var sniff by remember { mutableStateOf<Sniff?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            sniff = withContext(Dispatchers.IO) {
                request.backend.openRandom(request.entry.path).use { r ->
                    val (sample, _) = TextLoader.sample(r, 8192)
                    Sniff(FileKinds.looksLikeText(sample), FileKinds.looksLikeZip(sample), sample.copyOf(minOf(sample.size, 256)))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    val s = sniff
    when {
        error != null -> CenterMessage("读不了这个文件", detail = error, isError = true)
        s == null -> CenterMessage("正在识别文件类型…")
        s.text -> TextPreview(request.backend, request.entry, null)
        else -> {
            val scheme = MaterialTheme.colorScheme
            val mono = LocalFilesStyle.current.mono
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("不支持预览这种文件", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                Text(
                    "这不是文本，也不是 Waypoint 认识的图片、音视频、PDF、APK 或 zip。文件不会被交给其它应用打开。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        PropertyRow("名称", request.entry.name)
                        PropertyRow("位置", "${request.backend.displayName}  ${PosixPath.parent(request.entry.path) ?: "/"}")
                        PropertyRow("大小", "${Formats.size(request.entry.size)}（${"%,d".format(request.entry.size)} 字节）")
                        PropertyRow("修改时间", Formats.fullTime(request.entry.modifiedMillis))
                        if (request.entry.mode >= 0) PropertyRow("权限", "${Formats.mode(request.entry.mode)}  ${Formats.modeOctal(request.entry.mode)}")
                        request.entry.linkTarget?.let { PropertyRow("链接到", it) }
                    }
                }
                Row {
                    ChromeAction("仍按文本打开", emphasized = true) {
                        workspace.preview(request.backend, request.entry, FileKind.Text, replace = false)
                    }
                    if (s.zip) {
                        ChromeAction("按压缩包打开", emphasized = true) {
                            workspace.preview(request.backend, request.entry, FileKind.Archive, replace = false)
                        }
                    }
                }
                Text("文件开头 ${s.head.size} 字节", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Text(
                    hexDump(s.head),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                    color = scheme.onSurface,
                    softWrap = false,
                )
            }
        }
    }
}

private class Sniff(val text: Boolean, val zip: Boolean, val head: ByteArray)

/** 经典的 `偏移  十六进制  |可见字符|` 排版，每行 8 字节（手机屏幕放得下）。 */
internal fun hexDump(bytes: ByteArray, perLine: Int = 8): String {
    val sb = StringBuilder()
    var i = 0
    while (i < bytes.size) {
        sb.append("%04x  ".format(i))
        for (j in 0 until perLine) {
            if (i + j < bytes.size) sb.append("%02x ".format(bytes[i + j].toInt() and 0xff)) else sb.append("   ")
        }
        sb.append(" |")
        for (j in 0 until perLine) {
            if (i + j >= bytes.size) break
            val c = bytes[i + j].toInt() and 0xff
            sb.append(if (c in 0x20..0x7e) c.toChar() else '.')
        }
        sb.append("|\n")
        i += perLine
    }
    return sb.toString().trimEnd('\n')
}
