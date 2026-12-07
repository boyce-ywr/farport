package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission

/** 一次 `lstat`/`stat` 的结果。[mode] 是完整的 `st_mode`（含文件类型位）。 */
class RawStat(val mode: Int, val size: Long, val mtimeMillis: Long)

/**
 * 取文件属性的口子。真机上用 [OsStatSource]（每个目录项一次 `lstat` 系统调用）；
 * JVM 单测里 `android.system.Os` 不可用，换成 [NioStatSource]。
 */
interface StatSource {
    /** 不跟随符号链接；不存在或无权限返回 null。 */
    fun lstat(path: String): RawStat?

    /** 跟随符号链接；悬空或无权限返回 null。 */
    fun stat(path: String): RawStat?

    fun readlink(path: String): String?
}

object OsStatSource : StatSource {
    override fun lstat(path: String): RawStat? = try {
        Os.lstat(path).let { RawStat(it.st_mode, it.st_size, it.st_mtime * 1000) }
    } catch (_: ErrnoException) {
        null
    }

    override fun stat(path: String): RawStat? = try {
        Os.stat(path).let { RawStat(it.st_mode, it.st_size, it.st_mtime * 1000) }
    } catch (_: ErrnoException) {
        null
    }

    override fun readlink(path: String): String? = try {
        Os.readlink(path)
    } catch (_: ErrnoException) {
        null
    }
}

object NioStatSource : StatSource {
    override fun lstat(path: String): RawStat? = read(path, LinkOption.NOFOLLOW_LINKS)

    override fun stat(path: String): RawStat? = read(path)

    private fun read(path: String, vararg options: LinkOption): RawStat? = try {
        val a = Files.readAttributes(Paths.get(path), PosixFileAttributes::class.java, *options)
        var mode = 0
        for (p in a.permissions()) {
            mode = mode or when (p) {
                PosixFilePermission.OWNER_READ -> 0x100
                PosixFilePermission.OWNER_WRITE -> 0x80
                PosixFilePermission.OWNER_EXECUTE -> 0x40
                PosixFilePermission.GROUP_READ -> 0x20
                PosixFilePermission.GROUP_WRITE -> 0x10
                PosixFilePermission.GROUP_EXECUTE -> 0x8
                PosixFilePermission.OTHERS_READ -> 0x4
                PosixFilePermission.OTHERS_WRITE -> 0x2
                PosixFilePermission.OTHERS_EXECUTE -> 0x1
                else -> 0
            }
        }
        mode = mode or when {
            a.isSymbolicLink -> LocalBackend.S_IFLNK
            a.isDirectory -> LocalBackend.S_IFDIR
            a.isRegularFile -> LocalBackend.S_IFREG
            else -> 0
        }
        RawStat(mode, a.size(), a.lastModifiedTime().toMillis())
    } catch (_: IOException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }

    override fun readlink(path: String): String? = try {
        Files.readSymbolicLink(Paths.get(path)).toString()
    } catch (_: Exception) {
        null
    }
}

/**
 * 本机文件系统直读（需要 `MANAGE_EXTERNAL_STORAGE` 才能看全盘）。
 *
 * 列目录的代价 = 一次 `readdir` + 每项一次 `lstat`（符号链接再多一次 `stat` + `readlink`），
 * 这是 1 万条目首屏 ≤ 300 ms 的前提；不要换成 `File.isDirectory()/length()/lastModified()` 三连。
 */
class LocalBackend(
    private val home: String = "/",
    private val stats: StatSource = OsStatSource,
    override val displayName: String = tx(R.string.files_device_storage),
) : AbstractFileBackend() {

    override val id: String get() = "local"
    override val kind: FileBackend.Kind get() = FileBackend.Kind.Local

    override fun homePath(): String = PosixPath.normalize(home)

    override fun list(path: String): List<FileEntry> {
        val dir = PosixPath.normalize(path)
        val names = File(dir).list() ?: throw explain(dir, wantDirectory = true)
        val prefix = if (dir == PosixPath.ROOT) "/" else "$dir/"
        val out = ArrayList<FileEntry>(names.size)
        for (name in names) out += entryOf(prefix + name, name)
        return out
    }

    override fun stat(path: String): FileEntry {
        val p = PosixPath.normalize(path)
        if (stats.lstat(p) == null) throw explain(p, wantDirectory = false)
        return entryOf(p, if (p == PosixPath.ROOT) "/" else PosixPath.name(p))
    }

    private fun entryOf(path: String, name: String): FileEntry {
        val l = stats.lstat(path)
            ?: return FileEntry(path, name, FileType.Other) // 权限不够连属性都取不到（如根目录下的部分项）
        if (l.mode and S_IFMT == S_IFLNK) {
            val target = stats.readlink(path) ?: "?"
            val t = stats.stat(path) ?: return FileEntry(path, name, FileType.Other, modifiedMillis = l.mtimeMillis, linkTarget = target)
            return FileEntry(path, name, typeOf(t.mode), sizeOf(t), t.mtimeMillis, t.mode and PERM_MASK, target)
        }
        return FileEntry(path, name, typeOf(l.mode), sizeOf(l), l.mtimeMillis, l.mode and PERM_MASK)
    }

    private fun typeOf(mode: Int) = when (mode and S_IFMT) {
        S_IFDIR -> FileType.Directory
        S_IFREG -> FileType.File
        else -> FileType.Other
    }

    private fun sizeOf(s: RawStat) = if (s.mode and S_IFMT == S_IFDIR) -1L else s.size

    override fun openRead(path: String, offset: Long): InputStream {
        val f = File(PosixPath.normalize(path))
        try {
            val input = FileInputStream(f)
            if (offset > 0) input.channel.position(offset)
            return input
        } catch (e: IOException) {
            throw explain(f.path, wantDirectory = false, cause = e)
        }
    }

    override fun openRandom(path: String): RandomReader {
        val f = File(PosixPath.normalize(path))
        val raf = try {
            RandomAccessFile(f, "r")
        } catch (e: IOException) {
            throw explain(f.path, wantDirectory = false, cause = e)
        }
        val channel = raf.channel
        return object : RandomReader {
            override val size: Long = channel.size()

            // FileChannel 的定位读（pread）不改文件位置，本身线程安全
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
                channel.read(ByteBuffer.wrap(buffer, offset, length), position)

            override fun close() = raf.close()
        }
    }

    override fun openWrite(path: String, append: Boolean): OutputStream {
        val f = File(PosixPath.normalize(path))
        try {
            return FileOutputStream(f, append)
        } catch (e: IOException) {
            if (f.isDirectory) throw FileBackendException.Failed(tx(R.string.files_this_is_a_folder_and_can, f.path), e)
            val parent = f.parentFile
            if (parent != null && !parent.isDirectory) throw FileBackendException.NotFound(parent.path, e)
            throw FileBackendException.AccessDenied(f.path, e)
        }
    }

    override fun delete(path: String, monitor: OpMonitor) {
        val p = PosixPath.normalize(path)
        if (p == PosixPath.ROOT) throw FileBackendException.Failed(tx(R.string.files_the_root_directory_can_t_be))
        val l = stats.lstat(p) ?: throw explain(p, wantDirectory = false)
        deleteRecursively(File(p), l.mode and S_IFMT == S_IFDIR, monitor)
    }

    private fun deleteRecursively(f: File, isRealDirectory: Boolean, monitor: OpMonitor) {
        monitor.checkCancelled()
        monitor.onItem(f.path)
        if (isRealDirectory) {
            val names = f.list() ?: throw FileBackendException.AccessDenied(f.path)
            for (name in names) {
                val child = File(f, name)
                val l = stats.lstat(child.path) ?: continue
                // 符号链接只删链接本身，绝不跟进去删目标
                deleteRecursively(child, l.mode and S_IFMT == S_IFDIR, monitor)
            }
        }
        if (!f.delete() && stats.lstat(f.path) != null) throw FileBackendException.AccessDenied(f.path)
    }

    override fun rename(path: String, newName: String): String {
        if (!PosixPath.isValidName(newName)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, newName))
        val from = PosixPath.normalize(path)
        val parent = PosixPath.parent(from) ?: throw FileBackendException.Failed(tx(R.string.files_the_root_directory_can_t_be_2))
        val to = PosixPath.join(parent, newName)
        if (to == from) return to
        if (stats.lstat(from) == null) throw FileBackendException.NotFound(from)
        // 只改大小写（a.txt → A.txt）在大小写不敏感的外置存储上「目标已存在」是它自己，不算冲突
        val caseOnly = PosixPath.name(from).equals(newName, ignoreCase = true)
        if (!caseOnly && stats.lstat(to) != null) throw FileBackendException.AlreadyExists(to)
        if (!File(from).renameTo(File(to))) throw FileBackendException.AccessDenied(from)
        return to
    }

    override fun createDirectory(parent: String, name: String): String {
        if (!PosixPath.isValidName(name)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, name))
        val target = PosixPath.join(parent, name)
        if (stats.lstat(target) != null) throw FileBackendException.AlreadyExists(target)
        if (!File(target).mkdir()) {
            if (!File(PosixPath.normalize(parent)).isDirectory) throw FileBackendException.NotFound(parent)
            throw FileBackendException.AccessDenied(target)
        }
        return target
    }

    override fun moveNative(from: String, toDir: String, newName: String): Boolean =
        File(PosixPath.normalize(from)).renameTo(File(PosixPath.join(toDir, newName)))

    override fun space(path: String): StorageSpace? {
        val f = File(PosixPath.normalize(path))
        val total = f.totalSpace
        return if (total <= 0) null else StorageSpace(total, f.usableSpace)
    }

    override fun setModified(path: String, millis: Long) {
        File(PosixPath.normalize(path)).setLastModified(millis)
    }

    override fun localFile(path: String): File = File(PosixPath.normalize(path))

    private fun explain(path: String, wantDirectory: Boolean, cause: Throwable? = null): FileBackendException {
        val l = stats.lstat(path)
        return when {
            l == null && !File(path).exists() && cause !is SecurityException -> {
                // lstat 失败既可能是不存在，也可能是上级目录不让进
                val parent = File(path).parentFile
                if (parent != null && parent.exists() && !parent.canExecute()) FileBackendException.AccessDenied(path, cause)
                else FileBackendException.NotFound(path, cause)
            }
            wantDirectory && l != null && stats.stat(path)?.let { it.mode and S_IFMT != S_IFDIR } == true ->
                FileBackendException.Failed(tx(R.string.files_not_a_folder, path), cause)
            cause is NoSuchFileException -> FileBackendException.NotFound(path, cause)
            else -> FileBackendException.AccessDenied(path, cause)
        }
    }

    companion object {
        const val S_IFMT = 0xF000
        const val S_IFDIR = 0x4000
        const val S_IFREG = 0x8000
        const val S_IFLNK = 0xA000
        const val PERM_MASK = 0xFFF

        init {
            // 与内核常量对一下，防止哪天手滑改错（OsConstants 在 JVM 单测里是 0，跳过）
            if (OsConstants.S_IFMT != 0) check(OsConstants.S_IFMT == S_IFMT && OsConstants.S_IFLNK == S_IFLNK)
        }
    }
}
