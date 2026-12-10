package com.ywr.farport.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.UploadSource
import com.ywr.farport.feature.terminal.AttachSource
import com.ywr.farport.session.TerminalUploads
import com.ywr.farport.session.UploadBatch
import com.ywr.farport.session.UploadUi
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 选出来的东西 → 上传源。都在 IO 线程上调用。 */
object AttachSources {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "attach").apply { mkdirs() }

    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())

    /** 文件 / 相册选出来的 content:// —— 直接流式读（重试时再读一遍）。大小优先取文件描述符的真实长度。 */
    fun fromUri(ctx: Context, uri: Uri): UploadSource {
        val r = ctx.contentResolver
        var name: String? = null
        var size = runCatching { r.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                if (size < 0 && !c.isNull(1)) size = c.getLong(1)
            }
        }
        val fallback = "file-" + stamp() + (MimeTypeMap.getSingleton().getExtensionFromMimeType(r.getType(uri))?.let { ".$it" } ?: "")
        return UploadSource(name ?: fallback, size) { r.openInputStream(uri) ?: throw IOException(uri.toString()) }
    }

    private fun fromFile(f: File) = UploadSource(f.name, f.length()) { f.inputStream() }

    /** 剪贴板图片：剪贴板随时会变（读权限跟着失效），先拷成临时文件再传。 */
    fun clipboard(ctx: Context, uri: Uri): UploadBatch {
        var tmp: File? = null
        return UploadBatch(
            prepare = {
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(ctx.contentResolver.getType(uri)) ?: "png"
                val f = tmp ?: File(dir(ctx), "clipboard-${stamp()}.$ext").also { out ->
                    (ctx.contentResolver.openInputStream(uri) ?: throw IOException(uri.toString())).use { i -> out.outputStream().use { i.copyTo(it) } }
                    tmp = out
                }
                listOf(fromFile(f))
            },
            cleanup = { tmp?.delete() },
        )
    }

    fun uris(ctx: Context, uris: List<Uri>) = UploadBatch({ uris.map { fromUri(ctx, it) } })

    fun photo(f: File) = UploadBatch({ listOf(fromFile(f)) }, cleanup = { f.delete() })

    fun newPhotoFile(ctx: Context) = File(dir(ctx), "IMG_${stamp()}.jpg")
}

/**
 * 回形针的三个来源：文件（多选）、拍照、相册（多选）。返回给 [com.ywr.farport.feature.terminal.TerminalScreen] 的 `onAttach`。
 * [onError] 给「没有相机应用」这种还没开始上传就失败的情况。
 */
@Composable
fun rememberAttachPicker(onBatch: (UploadBatch) -> Unit, onError: (String) -> Unit): (AttachSource) -> Unit {
    val ctx = LocalContext.current
    var photoPath by rememberSaveable { mutableStateOf<String?>(null) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onBatch(AttachSources.uris(ctx, uris))
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)) { uris ->
        if (uris.isNotEmpty()) onBatch(AttachSources.uris(ctx, uris))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = photoPath?.let(::File)
        photoPath = null
        if (f != null) if (ok && f.length() > 0) onBatch(AttachSources.photo(f)) else f.delete()
    }
    return { src ->
        try {
            when (src) {
                AttachSource.Files -> files.launch(arrayOf("*/*"))
                AttachSource.Gallery -> gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                AttachSource.Camera -> {
                    val f = AttachSources.newPhotoFile(ctx)
                    photoPath = f.path
                    camera.launch(FileProvider.getUriForFile(ctx, ctx.packageName + ".attach", f))
                }
            }
        } catch (_: ActivityNotFoundException) {
            onError(tx(R.string.attach_no_camera))
        }
    }
}

/** 压在终端底部的上传浮层：每个文件一条进度 + 总进度；失败给原因与「重试」；成功几秒后自己消失。 */
@Composable
fun UploadOverlay(uploads: TerminalUploads) {
    val ui = uploads.ui ?: return
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surface)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics {
                contentDescription = tx(R.string.attach_a11y_progress)
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        val small = MaterialTheme.typography.bodySmall
        when (ui) {
            UploadUi.Preparing -> Text(tx(R.string.attach_preparing), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
            is UploadUi.Running -> {
                val p = ui.progress
                Text(
                    tx(R.string.attach_uploading, (p.finishedCount + 1).coerceAtMost(p.files.size), p.files.size) + " · " +
                        tx(R.string.attach_total, Formats.size(p.sentBytes), if (p.totalBytes >= 0) Formats.size(p.totalBytes) else "?"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                )
                LinearProgressIndicator(progress = { p.overall }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                for (f in p.files.take(MAX_ROWS)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.name, Modifier.weight(1f), style = small, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        LinearProgressIndicator(progress = { f.fraction }, modifier = Modifier.weight(0.6f).padding(horizontal = 8.dp))
                        Text("${(f.fraction * 100).toInt()}%", style = small, color = scheme.onSurfaceVariant)
                    }
                }
            }
            is UploadUi.Failed -> {
                Text(tx(R.string.attach_failed), style = MaterialTheme.typography.bodyMedium, color = scheme.error)
                Text(ui.message, style = small, color = scheme.onSurface)
            }
            is UploadUi.Done -> Text(tx(R.string.attach_done, ui.count), style = MaterialTheme.typography.bodyMedium, color = scheme.primary)
        }
        uploads.hint?.let { Text(it, style = small, color = scheme.error) }
        Row {
            when (ui) {
                UploadUi.Preparing, is UploadUi.Running -> TextAction(tx(R.string.attach_cancel), onClick = uploads::cancel)
                is UploadUi.Failed -> {
                    if (ui.canRetry) TextAction(tx(R.string.attach_retry), emphasized = true, onClick = uploads::retry)
                    TextAction(tx(R.string.attach_close), onClick = uploads::dismiss)
                }
                is UploadUi.Done -> TextAction(tx(R.string.attach_close), onClick = uploads::dismiss)
            }
        }
    }
}

private const val MAX_PICK = 20
private const val MAX_ROWS = 6
