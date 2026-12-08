package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.R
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
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKind
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.OpMonitor
import com.ywr.farport.core.files.PosixPath
import com.ywr.farport.core.files.text.TextLoader
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.FileIcon
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.Materializer
import com.ywr.farport.feature.files.PreviewRequest
import com.ywr.farport.feature.files.PropertiesDialog
import com.ywr.farport.feature.files.PropertyRow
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
        // 同目录里有多张图片 / 视频：进连续浏览（左右滑换项）
        if (request.stream.size > 1 && (request.kind == FileKind.Image || request.kind == FileKind.Video)) {
            Box(modifier.fillMaxSize()) { GalleryPane(workspace, request, showBack, onClose) }
        } else {
            SinglePreview(workspace, request, showBack, onClose, modifier)
        }
    }
}

@Composable
private fun SinglePreview(workspace: FilesWorkspace, request: PreviewRequest, showBack: Boolean, onClose: () -> Unit, modifier: Modifier) {
    var showInfo by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PreviewHeader(
            entry = request.entry,
            subtitle = "${request.kind.label} · ${Formats.size(request.entry.size)} · ${request.backend.displayName}",
            counter = null,
            showBack = showBack,
            onClose = onClose,
        ) { showInfo = true }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Box(Modifier.fillMaxSize()) { PreviewBody(workspace, request) }
    }
    if (showInfo) PropertiesDialog(request.backend, request.entry) { showInfo = false }
}

/** 预览顶栏：返回 / 图标 / 文件名（浏览流里后面跟「· 3/17」）/ 属性。 */
@Composable
internal fun PreviewHeader(entry: FileEntry, subtitle: String, counter: String?, showBack: Boolean, onClose: () -> Unit, onInfo: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeAction(if (showBack) "‹" else "✕", onClick = onClose)
        FileIcon(entry, FileKinds.of(entry), Modifier.padding(horizontal = 4.dp))
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.name,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                if (counter != null) {
                    Text(
                        " · $counter",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalFilesStyle.current.mono),
                        color = scheme.primary,
                        maxLines = 1,
                    )
                }
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ChromeAction(tx(R.string.fm_properties), onClick = onInfo)
    }
}

@Composable
private fun PreviewBody(workspace: FilesWorkspace, request: PreviewRequest) {
    when (request.kind) {
        FileKind.Folder -> CenterMessage(tx(R.string.fm_this_is_a_folder))
        FileKind.Text, FileKind.Code -> TextPreview(request.backend, request.entry, FileKinds.language(request.entry.name))
        FileKind.Markdown -> MarkdownPreview(workspace, request)
        FileKind.Html -> HtmlPreview(request)
        FileKind.Video, FileKind.Audio -> MediaPreview(request)
        FileKind.Image -> WithLocalFile(workspace, request) { ImagePreview(it) }
        FileKind.Pdf -> WithLocalFile(workspace, request) { PdfPreview(workspace, request, it) }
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
        error != null -> CenterMessage(tx(R.string.fm_can_t_open_this_file), detail = error, isError = true, action = tx(R.string.fm_retry)) { attempt++ }
        else -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val total = request.entry.size
            Text(
                if (done > 0) tx(R.string.fm_fetching_file, Formats.size(done), Formats.size(total)) else tx(R.string.fm_opening),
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
        error != null -> CenterMessage(tx(R.string.fm_can_t_read_this_file), detail = error, isError = true)
        s == null -> CenterMessage(tx(R.string.fm_detecting_file_type))
        s.text -> TextPreview(request.backend, request.entry, null)
        else -> {
            val scheme = MaterialTheme.colorScheme
            val mono = LocalFilesStyle.current.mono
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tx(R.string.fm_this_kind_of_file_can_t), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                Text(
                    tx(R.string.fm_it_isn_t_text_nor_an),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        PropertyRow(tx(R.string.fm_prop_name), request.entry.name)
                        PropertyRow(tx(R.string.fm_prop_location), "${request.backend.displayName}  ${PosixPath.parent(request.entry.path) ?: "/"}")
                        PropertyRow(tx(R.string.fm_prop_size), tx(R.string.fm_size_with_bytes, Formats.size(request.entry.size), fmt("%,d", request.entry.size)))
                        PropertyRow(tx(R.string.fm_prop_modified), Formats.fullTime(request.entry.modifiedMillis).let { t -> if (request.entry.modifiedMillis > 0) "$t  ${Formats.zoneOffset(request.entry.modifiedMillis)}" else t })
                        if (request.entry.mode >= 0) PropertyRow(tx(R.string.fm_prop_permissions), "${Formats.mode(request.entry.mode)}  ${Formats.modeOctal(request.entry.mode)}")
                        request.entry.linkTarget?.let { PropertyRow(tx(R.string.fm_prop_link_target), it) }
                    }
                }
                Row {
                    ChromeAction(tx(R.string.fm_open_as_text_anyway), emphasized = true) {
                        workspace.preview(request.backend, request.entry, FileKind.Text, replace = false)
                    }
                    if (s.zip) {
                        ChromeAction(tx(R.string.fm_open_as_archive), emphasized = true) {
                            workspace.preview(request.backend, request.entry, FileKind.Archive, replace = false)
                        }
                    }
                }
                Text(tx(R.string.fm_first_bytes_of_the_file, s.head.size), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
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
