package com.ywr.farport.core.files

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 终端附件：把手机上的文件经**当前会话那条 SSH 连接**的 SFTP 传到远端，校验后把远端绝对路径插进终端（不回车）——
 * 与 macOS 版「把图片交给远端 Agent」同一语义：先上传并校验，再插入目标机器能读取的路径；任何一步失败都不插入。
 */
class UploadSource(val name: String, val size: Long, val open: () -> InputStream)

/** 一个文件的进度。[size] < 0 = 事先不知道大小。 */
class FileProgress(val name: String, val size: Long, val sent: Long, val finished: Boolean) {
    val fraction: Float get() = when {
        finished -> 1f
        size > 0 -> (sent.toFloat() / size).coerceIn(0f, 1f)
        else -> 0f
    }
}

/** 一批上传的进度快照（不可变，界面直接画）。 */
class UploadProgress(val files: List<FileProgress>) {
    val sentBytes: Long get() = files.sumOf { it.sent }
    val totalBytes: Long get() = if (files.all { it.size >= 0 }) files.sumOf { it.size } else -1

    /** 总进度：大小都知道时按字节；有不知道大小的就按文件数平均（未知大小的文件传完才算 1）。 */
    val overall: Float get() {
        if (files.isEmpty()) return 0f
        val total = totalBytes
        return if (total > 0) (sentBytes.toFloat() / total).coerceIn(0f, 1f) else files.sumOf { it.fraction.toDouble() }.toFloat() / files.size
    }

    val finishedCount: Int get() = files.count { it.finished }
}

/** 上传失败的类别：决定界面上的说法与是否给「重试」。消息都是可直接展示的。 */
class UploadException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind { NoPermission, Disconnected, Busy, Verify, Cancelled, Failed }

    val canRetry: Boolean get() = kind != Kind.Busy && kind != Kind.Cancelled
}

/** 远端目录与文件名的规则（纯函数）。 */
object UploadPaths {
    const val DEFAULT_DIR = "~/.farport/uploads"
    private const val MAX_NAME = 180

    /** 设置里的目录写法 → 远端绝对路径：空 = 默认；`~` / `~/x` 相对登录目录；相对路径也相对登录目录。 */
    fun resolveDir(spec: String, home: String): String {
        val s = spec.trim().ifEmpty { DEFAULT_DIR }
        require(s.none { it.isISOControl() }) { tx(R.string.files_upload_bad_dir, s) }
        return PosixPath.normalize(
            when {
                s == "~" -> home
                s.startsWith("~/") -> home + "/" + s.substring(2)
                s.startsWith("/") -> s
                else -> "$home/$s"
            },
        )
    }

    /** 本地文件名 → 远端能用的名字：去掉目录部分、控制字符与 `/`，空名 / `.` / `..` 换成 `file`，太长截断（保留扩展名）。 */
    fun sanitize(name: String): String {
        val n = name.substringAfterLast('/').map { if (it.isISOControl() || it == '\\') '_' else it }.joinToString("").trim()
        if (n.isEmpty() || n == "." || n == "..") return "file"
        if (n.length <= MAX_NAME) return n
        val ext = PosixPath.extension(n).let { if (it.isEmpty() || it.length > 16) "" else ".$it" }
        return n.substring(0, MAX_NAME - ext.length) + ext
    }

    /** 同目录下已有同名：`a.png` → `a-1.png` → `a-2.png`……（比较区分大小写，远端是 POSIX 文件系统）。 */
    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val base = PosixPath.baseName(name)
        val ext = name.substring(base.length)
        var n = 1
        while (true) {
            val candidate = "$base-$n$ext"
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /**
     * 插进终端的文字：路径之间空格分隔、末尾留一个空格方便接着打字；含 shell 特殊字符的路径用单引号括起来。
     * 不含换行（不会自动回车）。
     */
    fun insertText(paths: List<String>): String = paths.joinToString(" ", postfix = " ") { p ->
        if (p.isNotEmpty() && p.all { it.isLetterOrDigit() || it in SAFE }) p else "'" + p.replace("'", "'\\''") + "'"
    }

    private const val SAFE = "/._-+@%:=,~"
}

/** 把一批文件传到 [backend]（SFTP）的上传目录下。 */
class AttachmentUploader(private val backend: FileBackend) {

    /**
     * 返回远端绝对路径（与 [sources] 一一对应）。逐个上传、上传完立即回读大小校验；任何一个失败都会删掉这一批已传的文件
     * 再抛 [UploadException]——不会留下「传了一半」的批次。
     */
    fun upload(
        sources: List<UploadSource>,
        dirSpec: String,
        onProgress: (UploadProgress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): List<String> {
        require(sources.isNotEmpty())
        val done = ArrayList<String>()
        val files = sources.map { FileProgress(it.name, it.size, 0, false) }.toMutableList()
        fun report() = onProgress(UploadProgress(files.toList()))
        try {
            report()
            val dir = UploadPaths.resolveDir(dirSpec, backend.homePath())
            ensureDir(dir)
            val taken = backend.list(dir).mapTo(HashSet()) { it.name }
            for ((i, src) in sources.withIndex()) {
                if (cancelled()) throw OperationCancelledException()
                var name = UploadPaths.unique(UploadPaths.sanitize(src.name)) { it in taken }
                // 列目录之后到现在，别人可能又放了同名文件：写之前再确认一次（不覆盖）
                while (backend.exists(PosixPath.join(dir, name))) {
                    taken += name
                    name = UploadPaths.unique(name) { it in taken }
                }
                taken += name
                val target = PosixPath.join(dir, name)
                done += target
                var sent = 0L
                src.open().use { input ->
                    backend.openWrite(target).use { out ->
                        val buf = ByteArray(BUFFER)
                        var last = 0L
                        while (true) {
                            if (cancelled()) throw OperationCancelledException()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            sent += n
                            if (sent - last >= REPORT_EVERY) {
                                last = sent
                                files[i] = FileProgress(src.name, src.size, sent, false)
                                report()
                            }
                        }
                    }
                }
                // 校验：远端大小 = 实际读出的字节数（= 事先知道的大小）
                val remote = backend.stat(target).size
                if (remote != sent || (src.size >= 0 && src.size != sent)) {
                    throw UploadException(UploadException.Kind.Verify, tx(R.string.files_upload_verify_failed, name, fmtSize(remote), fmtSize(if (src.size >= 0) src.size else sent)))
                }
                files[i] = FileProgress(src.name, src.size, sent, true)
                report()
            }
            WpLog.event("attach", "upload", "files" to sources.size, "bytes" to files.sumOf { it.sent })
            return done
        } catch (e: Exception) {
            val ex = translate(e)
            WpLog.event("attach", "upload.failed", "kind" to ex.kind.name, "files" to sources.size, "done" to done.size)
            if (ex.kind != UploadException.Kind.Disconnected) for (p in done) runCatching { backend.delete(p) }
            throw ex
        }
    }

    private fun ensureDir(dir: String) {
        val parent = PosixPath.parent(dir) ?: return
        val existing = try {
            backend.stat(dir)
        } catch (_: FileBackendException.NotFound) {
            null
        }
        if (existing != null) {
            if (!existing.isDirectory) throw UploadException(UploadException.Kind.Failed, tx(R.string.files_upload_not_a_dir, dir))
            return
        }
        ensureDir(parent)
        try {
            backend.createDirectory(parent, PosixPath.name(dir))
        } catch (_: FileBackendException.AlreadyExists) {
            // 并发建好了
        }
    }

    private fun fmtSize(n: Long) = Formats.size(n)

    companion object {
        private const val BUFFER = 64 * 1024
        private const val REPORT_EVERY = 64 * 1024L

        /** 任意异常 → 可展示、分好类的 [UploadException]。 */
        fun translate(e: Throwable): UploadException = when (e) {
            is UploadException -> e
            is OperationCancelledException -> UploadException(UploadException.Kind.Cancelled, tx(R.string.files_upload_cancelled), e)
            is FileBackendException.AccessDenied -> UploadException(UploadException.Kind.NoPermission, tx(R.string.files_upload_no_permission, e.message), e)
            is FileBackendException.Disconnected -> UploadException(UploadException.Kind.Disconnected, tx(R.string.files_upload_disconnected, e.message), e)
            else -> UploadException(UploadException.Kind.Failed, tx(R.string.files_upload_failed, e.message ?: e.javaClass.simpleName), e)
        }
    }
}

/**
 * 一个终端会话的上传入口：同一时间只跑一批（第二批直接报「正在上传」），会话没连上不传，
 * **只有整批上传并校验成功才调用 [insert]**。
 */
class AttachmentRunner {
    private val busy = AtomicBoolean()

    val isBusy: Boolean get() = busy.get()

    fun run(
        connected: () -> Boolean,
        uploader: () -> AttachmentUploader,
        sources: List<UploadSource>,
        dirSpec: String,
        onProgress: (UploadProgress) -> Unit,
        cancelled: () -> Boolean,
        insert: (String) -> Unit,
    ): Result<List<String>> {
        if (!busy.compareAndSet(false, true)) return Result.failure(UploadException(UploadException.Kind.Busy, tx(R.string.files_upload_busy)))
        return try {
            if (!connected()) throw UploadException(UploadException.Kind.Disconnected, tx(R.string.files_upload_not_connected))
            val paths = uploader().upload(sources, dirSpec, onProgress, cancelled)
            if (cancelled()) throw OperationCancelledException()
            insert(UploadPaths.insertText(paths))
            Result.success(paths)
        } catch (e: Exception) {
            Result.failure(AttachmentUploader.translate(e))
        } finally {
            busy.set(false)
        }
    }
}
