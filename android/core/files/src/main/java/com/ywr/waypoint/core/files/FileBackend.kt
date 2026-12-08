package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

enum class FileType { File, Directory, Other }

/**
 * 三种后端统一的目录项。
 *
 * - [path] 是后端内的绝对路径，一律 POSIX 风格（`/a/b`）；SAF 后端用「相对授权目录根」的虚拟路径
 * - 符号链接：[linkTarget] 非空，[type]/[size] 是**跟随链接后**的结果（悬空链接为 [FileType.Other]）
 * - 不知道的字段：[size] = -1、[modifiedMillis] = 0、[mode] = -1
 */
data class FileEntry(
    val path: String,
    val name: String,
    val type: FileType,
    val size: Long = -1,
    val modifiedMillis: Long = 0,
    /** POSIX 权限位（`mode & 07777`）；后端不提供时为 -1。 */
    val mode: Int = -1,
    val linkTarget: String? = null,
) {
    val isDirectory: Boolean get() = type == FileType.Directory
    val isSymlink: Boolean get() = linkTarget != null
    val isHidden: Boolean get() = name.startsWith(".")

    /** 小写扩展名（不含点）；没有或是点文件（`.bashrc`）时为空串。 */
    val extension: String get() = PosixPath.extension(name)
}

class StorageSpace(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

/** 后端错误。[message] 都是可以直接给用户看的中文。 */
sealed class FileBackendException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class NotFound(path: String, cause: Throwable? = null) : FileBackendException(tx(R.string.files_not_found, path), cause)
    class AccessDenied(path: String, cause: Throwable? = null) : FileBackendException(tx(R.string.files_permission_denied, path), cause)
    class AlreadyExists(path: String, cause: Throwable? = null) : FileBackendException(tx(R.string.files_an_item_with_this_name_already, path), cause)
    class NotSupported(what: String) : FileBackendException(tx(R.string.files_this_location_doesn_t_support, what))
    class Disconnected(detail: String, cause: Throwable? = null) : FileBackendException(detail, cause)
    class Failed(detail: String, cause: Throwable? = null) : FileBackendException(detail, cause)
}

/** 用户取消了一个长操作。 */
class OperationCancelledException : IOException(tx(R.string.files_cancelled))

/** 长操作的进度与取消口子。实现必须线程安全（回调来自后台线程）。 */
interface OpMonitor {
    val cancelled: Boolean

    /** 又处理完 [delta] 字节。 */
    fun onBytes(delta: Long) {}

    /** 开始处理 [path]。 */
    fun onItem(path: String) {}

    fun checkCancelled() {
        if (cancelled) throw OperationCancelledException()
    }

    companion object {
        val None: OpMonitor = object : OpMonitor {
            override val cancelled: Boolean get() = false
        }
    }
}

/** 随机读：大文本分页、媒体流式播放、zip 目录都靠它，不把整个文件读进内存。线程安全。 */
interface RandomReader : Closeable {
    val size: Long

    /** 从 [position] 读最多 [length] 字节；到文件尾返回 -1。可能少读，调用方循环。 */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    /** 读满 [length] 字节或读到文件尾，返回实际读到的字节数（0 表示已在文件尾）。 */
    fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        var done = 0
        while (done < length) {
            val n = read(position + done, buffer, offset + done, length - done)
            if (n < 0) break
            done += n
        }
        return done
    }
}

/**
 * 文件后端（D8）。本地直读、SAF、SFTP 各实现一份；界面、预览、批量操作只认这个接口。
 *
 * 约定：
 * - 所有方法**同步阻塞**，调用方放到 IO 线程；失败抛 [FileBackendException]
 * - 路径都是 POSIX 风格绝对路径，路径运算用 [PosixPath]；[rootPath] 之上不可达
 * - [list] 返回原始顺序，排序/过滤/隐藏文件在接口之上做（见 [FileSorter]）
 */
interface FileBackend : Closeable {
    /** 稳定标识，同一位置的两个实例相同（如 `local`、`sftp:ywr@host:22`、`saf:<treeUri>`）。 */
    val id: String
    val kind: Kind

    /** 标签上显示的名字。 */
    val displayName: String

    /** 面包屑最左边那一格的名字（本地/SFTP 是 `/`，SAF 是授权目录名）。 */
    val rootLabel: String get() = "/"
    val rootPath: String get() = "/"

    /** 打开时落在哪个目录。可能要访问后端（SFTP 要问服务器），放 IO 线程。 */
    fun homePath(): String

    fun list(path: String): List<FileEntry>

    fun stat(path: String): FileEntry

    fun exists(path: String): Boolean = try {
        stat(path)
        true
    } catch (_: FileBackendException.NotFound) {
        false
    }

    fun openRead(path: String, offset: Long = 0L): InputStream

    fun openRandom(path: String): RandomReader

    /** 不存在则创建；[append] 为 false 时截断。 */
    fun openWrite(path: String, append: Boolean = false): OutputStream

    /** 删除文件或整个目录（递归；不跟随符号链接）。 */
    fun delete(path: String, monitor: OpMonitor = OpMonitor.None)

    /** 同目录改名，返回新路径。 */
    fun rename(path: String, newName: String): String

    /** 返回新目录的路径。 */
    fun createDirectory(parent: String, name: String): String

    /** 后端内复制（递归），返回目标路径。目标已存在时抛 [FileBackendException.AlreadyExists]。 */
    fun copy(from: String, toDir: String, newName: String, monitor: OpMonitor = OpMonitor.None): String

    /** 后端内移动，返回目标路径。 */
    fun move(from: String, toDir: String, newName: String, monitor: OpMonitor = OpMonitor.None): String

    /**
     * 从 [root] 往下按名字搜索。[onMatch] 返回 false 即停止。
     * 默认实现是逐层 [list]；后端有更快的办法可以覆盖。
     */
    fun search(root: String, query: SearchQuery, monitor: OpMonitor = OpMonitor.None, onMatch: (FileEntry) -> Boolean)

    /** [path] 所在卷的容量；后端给不出来时返回 null。 */
    fun space(path: String): StorageSpace?

    /** 尽力而为地设置修改时间（复制时保留 mtime 用），不支持就什么都不做。 */
    fun setModified(path: String, millis: Long) {}

    /** 这个路径如果就是本机上一个可直接打开的文件，返回它（预览器优先用，省一次拷贝）。 */
    fun localFile(path: String): File? = null

    override fun close() {}

    enum class Kind(private val labelRes: Int) {
        Local(R.string.files_backend_local), Saf(R.string.files_backend_saf), Sftp(0);

        val label: String get() = if (labelRes == 0) "SFTP" else tx(labelRes)
    }
}

class SearchQuery(
    /** 不区分大小写的子串；含 `*` 或 `?` 时按通配符匹配整个文件名。 */
    val text: String,
    val includeHidden: Boolean = false,
    val maxDepth: Int = 32,
    val maxVisitedDirectories: Int = 20_000,
) {
    private val glob: Regex? = text.takeIf { it.any { c -> c == '*' || c == '?' } }?.let { pattern ->
        val sb = StringBuilder()
        for (c in pattern) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    fun matches(name: String): Boolean =
        if (glob != null) glob.matches(name) else name.contains(text, ignoreCase = true)
}
