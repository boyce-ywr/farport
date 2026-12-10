package com.ywr.farport.feature.files

import com.ywr.farport.core.base.tx
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ywr.farport.core.files.ConflictPolicy
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKind
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.FileSorter
import com.ywr.farport.core.files.FileTransfer
import com.ywr.farport.core.files.LocalBackend
import com.ywr.farport.core.files.PosixPath
import com.ywr.farport.core.files.SearchQuery
import com.ywr.farport.core.files.SftpBackend
import com.ywr.farport.core.files.SortSpec
import com.ywr.farport.core.files.StorageSpace
import com.ywr.farport.core.files.ViewFilter
import com.ywr.farport.core.files.ZipArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 一次预览请求。[kind] 可以强制指定（「按文本打开」「按压缩包打开」）。
 * [stream] 是图片 / 视频的连续浏览流（同目录的媒体项，按列表顺序）；空或只有一项时就是单独预览。
 */
class PreviewRequest(
    val backend: FileBackend,
    val entry: FileEntry,
    val kind: FileKind = FileKinds.of(entry),
    val stream: List<FileEntry> = emptyList(),
)

class FileClipboard(val backend: FileBackend, val entries: List<FileEntry>, val cut: Boolean)

/**
 * 文件管理的「工作区」：若干个标签（每个标签是某个后端上的一个当前目录）、跨标签的剪贴板、
 * 后台任务、预览栈。它是进程级的状态（不跟 Activity 走），所以旋转屏幕、切去终端再回来都还在。
 */
class FilesWorkspace(
    /** 远程/SAF 文件预览时的本地落脚点（应用私有 cache 目录下）。 */
    val previewCacheDir: File,
    /** 从 SFTP「下载」时落到本机的哪个目录。 */
    val downloadDir: String,
    /** 本机存储的起始目录（外置存储根）。 */
    val localHome: String,
) {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val tabs = mutableStateListOf<FileTab>()
    var activeIndex by mutableIntStateOf(0)
    var clipboard by mutableStateOf<FileClipboard?>(null)
    val tasks = FileTaskRunner(scope)
    val previews = mutableStateListOf<PreviewRequest>()

    /** 一句话提示（操作结果、链接已复制等），界面显示几秒后清掉。 */
    var message by mutableStateOf<String?>(null)
        private set
    private var messageJob: Job? = null

    val active: FileTab? get() = tabs.getOrNull(activeIndex)

    init {
        // 上次留下的预览缓存整个清掉（只是远程文件的临时副本）
        scope.launch(Dispatchers.IO) { previewCacheDir.deleteRecursively() }
        useOwnZipPathValidation()
    }

    /**
     * targetSdk ≥ 34 时，平台的 `ZipFile` 一遇到带 `..` 或绝对路径的条目就抛异常——整个压缩包都打不开，
     * 用户连「里面有什么、哪里不对」都看不到。进程里唯一用 ZipFile 的是 [ZipArchive]，它自己逐条校验：
     * 不安全的条目直接丢弃并计数（界面上会提示），解压永远不会写到目标目录之外（有单测）。
     * 所以这里把平台的一刀切回调清掉，改由我们更细的校验负责。
     */
    private fun useOwnZipPathValidation() {
        if (Build.VERSION.SDK_INT >= 34) runCatching { dalvik.system.ZipPathValidator.clearCallback() }
    }

    fun toast(text: String) {
        message = text
        messageJob?.cancel()
        messageJob = scope.launch {
            delay(3500)
            message = null
        }
    }

    /** 打开一个位置；同一个后端已经有标签就切过去。 */
    fun open(backend: FileBackend, path: String? = null): FileTab {
        val existing = tabs.indexOfFirst { it.backend.id == backend.id }
        if (existing >= 0) {
            activeIndex = existing
            if (backend !== tabs[existing].backend) backend.close()
            if (path != null) tabs[existing].navigate(path)
            return tabs[existing]
        }
        val tab = FileTab(backend, this)
        tabs += tab
        activeIndex = tabs.size - 1
        tab.start(path)
        return tab
    }

    fun close(tab: FileTab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tabs.removeAt(i)
        if (activeIndex >= tabs.size) activeIndex = (tabs.size - 1).coerceAtLeast(0) else if (i < activeIndex) activeIndex--
        previews.removeAll { it.backend === tab.backend }
        if (clipboard?.backend === tab.backend) clipboard = null
        tab.dispose()
    }

    fun closeAll() {
        tabs.toList().forEach(::close)
        previews.clear()
    }

    /** 整个工作区不再使用（进程退出前）。 */
    fun dispose() {
        closeAll()
        scope.cancel()
    }

    fun preview(
        backend: FileBackend,
        entry: FileEntry,
        kind: FileKind = FileKinds.of(entry),
        replace: Boolean = true,
        stream: List<FileEntry> = emptyList(),
    ) {
        if (replace) previews.clear()
        previews += PreviewRequest(backend, entry, kind, stream)
    }

    /** 返回 true 表示关掉了一层预览。 */
    fun closePreview(): Boolean {
        if (previews.isEmpty()) return false
        previews.removeAt(previews.size - 1)
        return true
    }

    // ── 批量操作 ────────────────────────────────────────────────────────────

    fun copyToClipboard(tab: FileTab, cut: Boolean) {
        val picked = tab.selectedEntries()
        if (picked.isEmpty()) return
        clipboard = FileClipboard(tab.backend, picked, cut)
        tab.clearSelection()
        toast(if (cut) tx(R.string.fm_cut_item_s_go_to_the, picked.size) else tx(R.string.fm_copied_item_s_go_to_the, picked.size))
    }

    fun paste(target: FileTab, policy: ConflictPolicy) {
        val clip = clipboard ?: return
        clipboard = null
        transfer(clip.backend, clip.entries, target, clip.cut, policy)
    }

    /** 复制/移动 [entries]（在 [src] 上）到 [target] 的当前目录；跨后端就是上传/下载。 */
    fun transfer(src: FileBackend, entries: List<FileEntry>, target: FileTab, move: Boolean, policy: ConflictPolicy, dstDir: String = target.path) {
        val verb = when {
            move -> tx(R.string.fm_move)
            src.id == target.backend.id -> tx(R.string.fm_copy)
            src is SftpBackend -> tx(R.string.fm_download)
            target.backend is SftpBackend -> tx(R.string.fm_upload)
            else -> tx(R.string.fm_copy)
        }
        val sourceTab = tabs.firstOrNull { it.backend.id == src.id }
        tasks.launch(tx(R.string.fm_task_verb_items, verb, entries.size), onFinished = {
            if (target.path == dstDir) target.refresh(keepPosition = true)
            if (move) sourceTab?.takeIf { it !== target }?.refresh(keepPosition = true)
        }) { task ->
            val totals = FileTransfer.measure(src, entries, task.monitor)
            task.setTotal(totals.bytes)
            val r = if (move) FileTransfer.move(src, entries, target.backend, dstDir, policy, task.monitor)
            else FileTransfer.copy(src, entries, target.backend, dstDir, policy, task.monitor)
            buildString {
                append(tx(R.string.fm_task_done_files, verb, totals.files))
                if (r.skipped.isNotEmpty()) append(tx(R.string.fm_task_skipped_suffix, r.skipped.size))
            }
        }
    }

    /** 把选中的东西下载到本机的 [downloadDir]。 */
    fun download(tab: FileTab) {
        val picked = tab.selectedEntries()
        if (picked.isEmpty()) return
        tab.clearSelection()
        val local = tabs.firstOrNull { it.backend is LocalBackend }
        val backend = local?.backend ?: LocalBackend(localHome)
        tasks.launch(tx(R.string.fm_download_item_s, picked.size), onFinished = {
            if (local != null && local.path == downloadDir) local.refresh(keepPosition = true)
        }) { task ->
            File(downloadDir).mkdirs()
            val totals = FileTransfer.measure(tab.backend, picked, task.monitor)
            task.setTotal(totals.bytes)
            FileTransfer.copy(tab.backend, picked, backend, downloadDir, ConflictPolicy.KeepBoth, task.monitor)
            tx(R.string.fm_downloaded_file_s_to, totals.files, downloadDir)
        }
    }

    fun delete(tab: FileTab, entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        tab.clearSelection()
        previews.removeAll { p -> p.backend === tab.backend && entries.any { PosixPath.isSameOrInside(p.entry.path, it.path) } }
        tasks.launch(tx(R.string.fm_task_delete_items, entries.size), onFinished = { tab.refresh(keepPosition = true) }) { task ->
            for (e in entries) {
                task.monitor.checkCancelled()
                tab.backend.delete(e.path, task.monitor)
            }
            tx(R.string.fm_deleted_item_s, entries.size)
        }
    }

    fun compress(tab: FileTab, entries: List<FileEntry>, zipName: String) {
        if (entries.isEmpty()) return
        val dir = tab.path
        tab.clearSelection()
        tasks.launch(tx(R.string.fm_compress_item_s, entries.size), onFinished = { tab.refresh(keepPosition = true) }) { task ->
            val taken = tab.backend.list(dir).mapTo(HashSet()) { it.name.lowercase() }
            val name = PosixPath.uniqueName(zipName) { it.lowercase() in taken }
            val totals = FileTransfer.measure(tab.backend, entries, task.monitor)
            task.setTotal(totals.bytes)
            val n = ZipArchive.compress(tab.backend, entries, tab.backend, PosixPath.join(dir, name), task.monitor)
            tx(R.string.fm_compressed_file_s_into, n, name)
        }
    }

    /**
     * 解压 [zip]（在 [backend] 上）到 [dstDir]。[intoFolder] 为 true 时解到以压缩包命名的子目录里。
     * 非本机文件先落一份到缓存（ZipFile 需要随机访问的本地文件）。
     */
    fun extract(backend: FileBackend, zip: FileEntry, target: FileTab?, dstBackend: FileBackend, dstDir: String, intoFolder: Boolean) {
        tasks.launch(tx(R.string.fm_task_extract, zip.name), onFinished = { target?.takeIf { it.path == dstDir }?.refresh(keepPosition = true) }) { task ->
            val local = Materializer.materialize(this, backend, zip, task.monitor)
            ZipArchive.open(local).use { archive ->
                task.setTotal(archive.totalUncompressedBytes)
                val out = if (intoFolder) {
                    val taken = dstBackend.list(dstDir).mapTo(HashSet()) { it.name.lowercase() }
                    val folder = PosixPath.uniqueName(PosixPath.baseName(zip.name).ifEmpty { tx(R.string.fm_extract) }) { it.lowercase() in taken }
                    dstBackend.createDirectory(dstDir, folder)
                } else {
                    dstDir
                }
                val n = archive.extract(dstBackend, out, policy = ConflictPolicy.KeepBoth, monitor = task.monitor)
                val warn = if (archive.unsafeEntries > 0) tx(R.string.fm_task_unsafe_dropped, archive.unsafeEntries) else ""
                tx(R.string.fm_extracted_file_s_to, n, PosixPath.name(out).ifEmpty { "/" }, warn)
            }
        }
    }

    fun createFolder(tab: FileTab, name: String) {
        runQuick(tab, tx(R.string.fm_new_folder)) { tab.backend.createDirectory(tab.path, name.trim()) }
    }

    fun rename(tab: FileTab, entry: FileEntry, newName: String) {
        tab.clearSelection()
        runQuick(tab, tx(R.string.fm_rename)) { tab.backend.rename(entry.path, newName.trim()) }
    }

    /** 很快就完的单步操作：不进任务条，失败弹一句话。 */
    private fun runQuick(tab: FileTab, what: String, block: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                tab.refresh(keepPosition = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(tx(R.string.fm_task_failed, what, e.message ?: e.javaClass.simpleName))
            }
        }
    }
}

/** 一个标签：某个后端上的当前目录、它的列表、排序/过滤/选择状态。 */
class FileTab internal constructor(val backend: FileBackend, private val workspace: FilesWorkspace) {
    private val scope get() = workspace.scope

    var path by mutableStateOf(PosixPath.ROOT)
        private set

    /** 正在去（或已经在）的目录：读目录期间就是目标目录，面包屑与收藏高亮据此立刻跟上，不等连接完成。 */
    var target by mutableStateOf(PosixPath.ROOT)
        private set
    var entries by mutableStateOf<List<FileEntry>>(emptyList())
        private set

    /** 这个目录里一共多少项（含被隐藏/过滤掉的）。 */
    var totalCount by mutableIntStateOf(0)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** 最近一次 [error] 是「这个目录不存在」（收藏跳转据此给「打开上级目录 / 移除收藏」）。 */
    var missing by mutableStateOf(false)
        private set

    /** SFTP 连接过程中的阶段文案。 */
    var connectStep by mutableStateOf<String?>(null)
        private set
    var sort by mutableStateOf(SortSpec())
        private set
    var showHidden by mutableStateOf(false)
        private set
    var filter by mutableStateOf("")
        private set
    val selection = mutableStateMapOf<String, FileEntry>()
    var space by mutableStateOf<StorageSpace?>(null)
        private set
    var listState by mutableStateOf(LazyListState())
        private set

    /** 非 null 表示正在显示递归搜索的结果。 */
    var searchResults by mutableStateOf<List<FileEntry>?>(null)
        private set
    var searching by mutableStateOf(false)
        private set

    /** 最近一次列目录的耗时说明（状态栏右下角那行小字，也是验收数据的来源）。 */
    var lastLoad by mutableStateOf<String?>(null)
        private set

    private var raw: List<FileEntry> = emptyList()
    private val backStack = ArrayList<Pair<String, Int>>()
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private var probe: LoadProbe? = null

    private class LoadProbe(val startNs: Long, val count: Int, val listMs: Long, val sortMs: Long, val path: String)

    /** 列表此刻是否在屏幕上（由界面维护）。被预览盖住时的后台刷新不计「首屏耗时」。 */
    internal var listAttached = false

    val selecting: Boolean get() = selection.isNotEmpty()

    internal fun start(initialPath: String?) {
        (backend as? SftpBackend)?.onConnectStep = { step -> scope.launch { connectStep = step } }
        loading = true
        scope.launch {
            val home = try {
                initialPath ?: withContext(Dispatchers.IO) { backend.homePath() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: tx(R.string.fm_can_t_open_this_location)
                loading = false
                return@launch
            }
            load(home, 0)
        }
    }

    fun navigate(to: String) {
        val target = PosixPath.normalize(to)
        if (target == path && error == null && !loading) return
        backStack += path to listState.firstVisibleItemIndex
        if (backStack.size > 64) backStack.removeAt(0)
        clearSelection()
        cancelSearch()
        filter = ""
        load(target, 0)
    }

    /** 上一级；已经在根上返回 false。 */
    fun up(): Boolean {
        val parent = PosixPath.parent(path) ?: return false
        navigate(parent)
        return true
    }

    /** 回到上一个看过的目录（并恢复滚动位置）；没有历史返回 false。 */
    fun back(): Boolean {
        if (backStack.isEmpty()) return false
        val (p, index) = backStack.removeAt(backStack.size - 1)
        clearSelection()
        cancelSearch()
        filter = ""
        load(p, index)
        return true
    }

    fun refresh(keepPosition: Boolean = false) {
        if (error != null && path == PosixPath.ROOT && raw.isEmpty() && totalCount == 0 && backStack.isEmpty()) {
            // 第一次就没连上：重新走一遍起始流程（重连 + 取 home）
            error = null
            start(null)
            return
        }
        load(path, if (keepPosition) listState.firstVisibleItemIndex else 0, keepOffset = if (keepPosition) listState.firstVisibleItemScrollOffset else 0)
    }

    private fun load(target: String, restoreIndex: Int, keepOffset: Int = 0) {
        loadJob?.cancel()
        val startNs = SystemClock.elapsedRealtimeNanos()
        loading = true
        error = null
        missing = false
        this.target = target
        loadJob = scope.launch {
            try {
                var listMs = 0L
                val list = withContext(Dispatchers.IO) {
                    val t = SystemClock.elapsedRealtimeNanos()
                    // 后端各自已经尽量去重了（SFTP），这里再兜一次底：SAF 提供方也可能给出同名的两项，
                    // 列表里同一路径出现两次会让 LazyColumn 直接崩
                    FileListing.distinctByPath(backend.list(target)).also { listMs = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000 }
                }
                var sortMs = 0L
                val spec = sort
                val view = ViewFilter(showHidden, filter)
                val arranged = withContext(Dispatchers.Default) {
                    val t = SystemClock.elapsedRealtimeNanos()
                    FileSorter.arrange(list, spec, view).also { sortMs = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000 }
                }
                raw = list
                totalCount = list.size
                path = target
                entries = arranged
                listState = LazyListState(restoreIndex.coerceIn(0, (arranged.size - 1).coerceAtLeast(0)), keepOffset)
                connectStep = null
                loading = false
                probe = if (listAttached) LoadProbe(startNs, list.size, listMs, sortMs, target) else null
                // 选中的东西如果已经不在了就去掉
                if (selection.isNotEmpty()) {
                    val alive = list.associateBy { it.path }
                    selection.keys.toList().forEach { k -> alive[k]?.let { selection[k] = it } ?: selection.remove(k) }
                }
                launch { space = runCatching { withContext(Dispatchers.IO) { backend.space(target) } }.getOrNull() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                raw = emptyList()
                totalCount = 0
                path = target
                entries = emptyList()
                connectStep = null
                error = e.message ?: e.javaClass.simpleName
                missing = e is com.ywr.farport.core.files.FileBackendException.NotFound
                loading = false
            }
        }
    }

    /**
     * 列表画出第一帧时由界面调用：把「点击 → 列目录 → 排序 → 上屏」的耗时打到 logcat（tag `WpFiles`），
     * 1 万条目首屏 ≤ 300 ms 的红线就是量这个数。
     */
    internal fun onListDrawn() {
        val p = probe ?: return
        probe = null
        val totalMs = (SystemClock.elapsedRealtimeNanos() - p.startNs) / 1_000_000
        Log.i("WpFiles", "list ${backend.kind} n=${p.count} list=${p.listMs}ms sort=${p.sortMs}ms firstFrame=${totalMs}ms path=${p.path}")
        val text = "$totalMs ms"
        scope.launch { lastLoad = text }
    }

    private fun rearrange() {
        val list = raw
        val spec = sort
        val view = ViewFilter(showHidden, filter)
        scope.launch {
            val arranged = withContext(Dispatchers.Default) { FileSorter.arrange(list, spec, view) }
            if (raw === list) {
                entries = arranged
                listState = LazyListState()
            }
        }
    }

    fun updateSort(spec: SortSpec) {
        sort = spec
        rearrange()
    }

    fun updateShowHidden(show: Boolean) {
        showHidden = show
        rearrange()
    }

    fun updateFilter(text: String) {
        filter = text
        if (searchResults != null) cancelSearch()
        rearrange()
    }

    /** 当前目录里有没有叫这个名字的（不区分大小写；含被隐藏/过滤掉的）。 */
    fun containsName(name: String): Boolean = raw.any { it.name.equals(name, ignoreCase = true) }

    fun toggle(entry: FileEntry) {
        if (selection.remove(entry.path) == null) selection[entry.path] = entry
    }

    fun selectAll() {
        for (e in searchResults ?: entries) selection[e.path] = e
    }

    fun clearSelection() = selection.clear()

    fun selectedEntries(): List<FileEntry> = selection.values.sortedWith { a, b -> FileSorter.naturalCompare(a.path, b.path) }

    /** 从当前目录往下递归搜索；结果边找边出。 */
    fun search(text: String) {
        cancelSearch()
        val q = text.trim()
        if (q.isEmpty()) return
        val found = ArrayList<FileEntry>()
        val seen = HashSet<String>()
        searchResults = emptyList()
        searching = true
        val root = path
        val includeHidden = showHidden
        searchJob = scope.launch {
            val pump = launch {
                while (isActive) {
                    delay(150)
                    synchronized(found) { if (found.size != searchResults?.size) searchResults = found.toList() }
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    val monitor = object : com.ywr.farport.core.files.OpMonitor {
                        override val cancelled: Boolean get() = !isActive
                    }
                    backend.search(root, SearchQuery(q, includeHidden), monitor) { e ->
                        synchronized(found) { if (seen.add(FileListing.keyOf(e.path))) found += e }
                        found.size < MAX_SEARCH_RESULTS
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 搜索中途失败：保留已经找到的
            } finally {
                pump.cancel()
            }
            searchResults = synchronized(found) { found.toList() }
            searching = false
        }
    }

    fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
        searching = false
        searchResults = null
    }

    internal fun dispose() {
        loadJob?.cancel()
        searchJob?.cancel()
        val b = backend
        // 关闭后端可能要走网络（SFTP 归还连接），别堵主线程
        Thread({ runCatching { b.close() } }, "wp-files-close").start()
    }

    private companion object {
        const val MAX_SEARCH_RESULTS = 2000
    }
}
