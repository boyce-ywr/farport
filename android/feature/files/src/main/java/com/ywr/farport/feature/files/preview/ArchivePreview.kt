package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.R
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.FileSorter
import com.ywr.farport.core.files.FileType
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.LocalBackend
import com.ywr.farport.core.files.PosixPath
import com.ywr.farport.core.files.SortSpec
import com.ywr.farport.core.files.ViewFilter
import com.ywr.farport.core.files.ZipArchive
import com.ywr.farport.feature.files.CenterMessage
import com.ywr.farport.feature.files.ChromeAction
import com.ywr.farport.feature.files.FileIcon
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.PreviewRequest
import com.ywr.farport.feature.files.onLongPress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 包内单个文件解出来预览的大小上限（解到应用私有缓存里）。 */
private const val MAX_INNER_PREVIEW_BYTES = 256L * 1024 * 1024

/**
 * 压缩包浏览：像文件夹一样逐级进去看。底层 [ZipArchive]（`ZipFile` 只读中央目录，条目按需随机访问），
 * 打开一个几 GB 的 zip 也只是读它的目录。点包里的文件会把那一个条目解到预览缓存，再走同一套预览器。
 */
@Composable
internal fun ArchivePreview(workspace: FilesWorkspace, request: PreviewRequest, file: File) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val scope = rememberCoroutineScope()
    var archive by remember { mutableStateOf<ZipArchive?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var dir by remember { mutableStateOf(PosixPath.ROOT) }
    var opening by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(file) {
        try {
            archive = withContext(Dispatchers.IO) { ZipArchive.open(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    DisposableEffect(Unit) { onDispose { archive?.let { a -> Thread({ runCatching { a.close() } }, "wp-zip-close").start() } } }

    val zip = archive
    if (error != null) {
        CenterMessage(tx(R.string.fm_can_t_open_this_archive), detail = error, isError = true)
        return
    }
    if (zip == null) {
        CenterMessage(tx(R.string.fm_reading_the_listing))
        return
    }

    val entries = remember(zip, dir) { FileSorter.arrange(FileListing.distinctByPath(zip.list(dir)), SortSpec(), ViewFilter(showHidden = true)) }
    val keys = remember(entries) { FileListing.lazyKeys(entries) }
    val hostTab = workspace.tabs.firstOrNull { it.backend === request.backend }
    val parentDir = PosixPath.parent(request.entry.path) ?: PosixPath.ROOT

    fun openInner(entry: FileEntry) {
        if (entry.size > MAX_INNER_PREVIEW_BYTES) {
            workspace.toast(tx(R.string.fm_this_file_is_when_extracted_which, Formats.size(entry.size)))
            return
        }
        opening = entry.name
        scope.launch {
            try {
                // 解到预览缓存里一个只属于「这个压缩包 + 这个条目」的目录
                val out = withContext(Dispatchers.IO) {
                    val key = "${file.path}|${file.length()}|${file.lastModified()}|${entry.path}".hashCode().toUInt().toString(16)
                    val target = File(File(workspace.previewCacheDir, "zip-$key"), entry.name)
                    if (!target.isFile || target.length() != entry.size) {
                        target.parentFile?.mkdirs()
                        zip.open(entry.path).use { input -> target.outputStream().use { input.copyTo(it, 128 * 1024) } }
                    }
                    target
                }
                val local = LocalBackend(displayName = tx(R.string.fm_inside_archive, request.entry.name))
                workspace.preview(
                    local,
                    FileEntry(out.path, entry.name, FileType.File, out.length(), entry.modifiedMillis),
                    replace = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                workspace.toast(tx(R.string.fm_can_t_extract_this_file, e.message ?: e.javaClass.simpleName))
            } finally {
                opening = null
            }
        }
    }

    // 包里的路径在主机上并不存在（没法 cd）：长按面包屑 / 条目不给复制路径，但要说一句为什么，不能没反应
    val copyLabel = tx(R.string.fm_copy_path)
    val noPath = { workspace.toast(tx(R.string.fm_path_in_archive)) }

    Column(Modifier.fillMaxSize()) {
        // 包内路径
        Row(
            Modifier.fillMaxWidth().background(scheme.surface).padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).onLongPress(copyLabel, noPath).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val crumbs = PosixPath.breadcrumbs(dir, "📦")
                crumbs.forEachIndexed { i, crumb ->
                    if (i > 0) Text("/", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono), color = scheme.onSurfaceVariant)
                    Text(
                        crumb.label,
                        modifier = (
                            if (i == crumbs.lastIndex) Modifier
                            else Modifier.combinedClickable(onLongClickLabel = copyLabel, onLongClick = noPath) { dir = crumb.path }
                            ).padding(horizontal = 6.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono),
                        color = if (i == crumbs.lastIndex) scheme.onSurface else scheme.primary,
                        maxLines = 1,
                    )
                }
            }
            ChromeAction(tx(R.string.fm_up), enabled = dir != PosixPath.ROOT) { dir = PosixPath.parent(dir) ?: PosixPath.ROOT }
        }
        Row(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeAction(tx(R.string.fm_extract_to_the_current_folder), emphasized = true) {
                workspace.extract(request.backend, request.entry, hostTab, request.backend, parentDir, intoFolder = false)
                workspace.toast(tx(R.string.fm_extracting_to, PosixPath.name(parentDir).ifEmpty { "/" }))
            }
            ChromeAction(tx(R.string.fm_extract_to_a_folder_of_the)) {
                workspace.extract(request.backend, request.entry, hostTab, request.backend, parentDir, intoFolder = true)
                workspace.toast(tx(R.string.fm_extraction_started))
            }
        }
        Text(
            tx(R.string.fm_file_s_extracted, zip.fileCount, Formats.size(zip.totalUncompressedBytes)) +
                (if (zip.nameCharset != Charsets.UTF_8) tx(R.string.fm_archive_names_decoded, zip.nameCharset.name()) else "") +
                (if (zip.unsafeEntries > 0) tx(R.string.fm_archive_unsafe_ignored, zip.unsafeEntries) else "") +
                (opening?.let { tx(R.string.fm_archive_extracting, it) } ?: ""),
            modifier = Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
            color = if (zip.unsafeEntries > 0) LocalFilesStyle.current.colors.busy else scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider(color = scheme.outline)
        if (entries.isEmpty()) {
            CenterMessage(if (dir == PosixPath.ROOT) tx(R.string.fm_empty_archive) else tx(R.string.fm_empty_folder))
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(count = entries.size, key = { keys[it] }) { i ->
                    val entry = entries[i]
                    val kind = remember(entry) { FileKinds.of(entry) }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .combinedClickable(onLongClickLabel = copyLabel, onLongClick = noPath) {
                                if (entry.isDirectory) dir = entry.path else openInner(entry)
                            }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileIcon(entry, kind)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            if (!entry.isDirectory) {
                                Text(
                                    Formats.size(entry.size) + Formats.shortTime(entry.modifiedMillis).let { if (it.isEmpty()) "" else "  ·  $it" },
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
