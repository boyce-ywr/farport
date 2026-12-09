package com.ywr.farport.core.files

import com.ywr.farport.core.base.tx
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * zip 浏览与解压。底层是 [ZipFile]：只读中央目录，条目数据随机访问、按需解压，整个包不进内存。
 *
 * 包内路径同样用 POSIX 绝对路径（`/` 是包的根）；zip 里没有显式目录条目的上级目录会补出来。
 * 路径里带 `..`、绝对路径之类的条目（zip slip）一律丢弃并计入 [unsafeEntries]。
 */
class ZipArchive private constructor(
    private val zip: ZipFile,
    /** 实际用来解文件名的字符集（UTF-8 解不开时退到 GBK）。 */
    val nameCharset: Charset,
) : Closeable {

    private val entries = HashMap<String, ZipEntry>()
    private val children = HashMap<String, MutableList<FileEntry>>()

    /** 已经挂进某个目录的路径：包里同时有文件 `a` 和 `a/…`（或 `a/` 目录项）时，`/a` 只出现一次（先到先得）。 */
    private val listed = HashSet<String>()

    var fileCount = 0
        private set
    var totalUncompressedBytes = 0L
        private set
    var unsafeEntries = 0
        private set

    init {
        children[PosixPath.ROOT] = ArrayList()
        val seenDirs = HashSet<String>()
        seenDirs += PosixPath.ROOT
        for (e in zip.entries()) {
            val path = safePath(e.name)
            if (path == null) {
                unsafeEntries++
                continue
            }
            if (path == PosixPath.ROOT) continue
            val isDir = e.isDirectory
            ensureDirs(PosixPath.parent(path) ?: PosixPath.ROOT, seenDirs)
            if (isDir) {
                if (seenDirs.add(path)) addChild(path, FileType.Directory, -1, e.time)
            } else if (path !in entries) {
                entries[path] = e
                addChild(path, FileType.File, e.size, e.time)
                fileCount++
                if (e.size > 0) totalUncompressedBytes += e.size
            }
        }
    }

    private fun ensureDirs(dir: String, seen: MutableSet<String>) {
        if (!seen.add(dir)) return
        ensureDirs(PosixPath.parent(dir) ?: PosixPath.ROOT, seen)
        addChild(dir, FileType.Directory, -1, 0)
    }

    private fun addChild(path: String, type: FileType, size: Long, time: Long) {
        if (type == FileType.Directory) children.getOrPut(path) { ArrayList() }
        if (!listed.add(path)) return
        val parent = PosixPath.parent(path) ?: PosixPath.ROOT
        children.getOrPut(parent) { ArrayList() } +=
            FileEntry(path, PosixPath.name(path), type, size, if (time > 0) time else 0)
    }

    /** 包内某个目录下的条目（原始顺序，排序交给 [FileSorter]）。 */
    fun list(dir: String): List<FileEntry> =
        children[PosixPath.normalize(dir)] ?: throw FileBackendException.NotFound(dir)

    fun open(path: String): InputStream {
        val e = entries[PosixPath.normalize(path)] ?: throw FileBackendException.NotFound(path)
        return zip.getInputStream(e)
    }

    /**
     * 把包内 [from]（目录或单个文件，默认整个包）解压到 [dst] 的 [dstDir] 下。
     * 目标已存在的文件按 [policy] 处理。返回写出的文件数。
     */
    fun extract(
        dst: FileBackend,
        dstDir: String,
        from: String = PosixPath.ROOT,
        policy: ConflictPolicy = ConflictPolicy.Overwrite,
        monitor: OpMonitor = OpMonitor.None,
    ): Int {
        val root = PosixPath.normalize(from)
        if (root in entries) return extractFile(root, dst, dstDir, PosixPath.name(root), policy, monitor)
        var written = 0
        for (child in list(root)) {
            monitor.checkCancelled()
            if (child.isDirectory) {
                val target = PosixPath.join(dstDir, child.name)
                val existing = runCatching { dst.stat(target) }.getOrNull()
                when {
                    existing == null -> dst.createDirectory(dstDir, child.name)
                    !existing.isDirectory -> throw FileBackendException.AlreadyExists(target)
                }
                written += extract(dst, target, child.path, policy, monitor)
            } else {
                written += extractFile(child.path, dst, dstDir, child.name, policy, monitor)
            }
        }
        return written
    }

    private fun extractFile(path: String, dst: FileBackend, dstDir: String, name: String, policy: ConflictPolicy, monitor: OpMonitor): Int {
        var targetName = name
        val target = PosixPath.join(dstDir, name)
        if (dst.exists(target)) {
            when (policy) {
                ConflictPolicy.Skip -> return 0
                ConflictPolicy.Overwrite -> {}
                ConflictPolicy.KeepBoth -> targetName = PosixPath.uniqueName(name) { dst.exists(PosixPath.join(dstDir, it)) }
            }
        }
        val out = PosixPath.join(dstDir, targetName)
        monitor.onItem(path)
        var completed = false
        try {
            open(path).use { input ->
                dst.openWrite(out).use { output ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        monitor.checkCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        monitor.onBytes(n.toLong())
                    }
                }
            }
            completed = true
        } finally {
            if (!completed) runCatching { dst.delete(out) }
        }
        entries[path]?.time?.takeIf { it > 0 }?.let { runCatching { dst.setModified(out, it) } }
        return 1
    }

    override fun close() = zip.close()

    companion object {
        /**
         * 打开一个本地 zip。文件名先按 UTF-8 解；老的 Windows 中文压缩包不带 UTF-8 标志、
         * 文件名是 GBK，UTF-8 解不开时换 GBK 再开一次。
         *
         * 「解不开」有两种表现：桌面 JVM 直接抛异常；Android 不抛，而是把坏字节换成替换符 U+FFFD。
         * 两种都要认。
         */
        fun open(file: File): ZipArchive {
            val utf8 = try {
                ZipFile(file, Charsets.UTF_8)
            } catch (e: ZipException) {
                if (!isBadName(e)) throw FileBackendException.Failed(tx(R.string.files_not_a_valid_zip_file, e.message), e)
                null
            } catch (e: IllegalArgumentException) {
                null // 部分实现用它报「文件名不是合法 UTF-8」
            }
            if (utf8 != null) {
                val garbled = utf8.entries().asSequence().any { '\uFFFD' in it.name }
                if (!garbled) return ZipArchive(utf8, Charsets.UTF_8)
                utf8.close()
            }
            val gbk = Charset.forName("GBK")
            return try {
                ZipArchive(ZipFile(file, gbk), gbk)
            } catch (e: ZipException) {
                throw FileBackendException.Failed(tx(R.string.files_not_a_valid_zip_file, e.message), e)
            }
        }

        private fun isBadName(e: ZipException): Boolean {
            val m = e.message.orEmpty()
            return m.contains("bad entry name", true) || m.contains("MALFORMED", true) || m.contains("invalid CEN header", true)
        }

        /** 包内条目名 → 安全的绝对路径；不安全返回 null。 */
        internal fun safePath(rawName: String): String? {
            val name = rawName.replace('\\', '/')
            if (name.startsWith("/") || (name.length >= 2 && name[1] == ':')) return null
            val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." || it.contains('\u0000') }) return null
            return if (parts.isEmpty()) PosixPath.ROOT else parts.joinToString("/", prefix = "/")
        }

        /**
         * 把 [sources] 打成一个 zip 写到 [dst] 的 [dstPath]。包内路径相对各自所在目录
         * （选中 `a/` 和 `b.txt` → 包里是 `a/...` 和 `b.txt`）。目录符号链接不跟进。
         */
        fun compress(
            src: FileBackend,
            sources: List<FileEntry>,
            dst: FileBackend,
            dstPath: String,
            monitor: OpMonitor = OpMonitor.None,
        ): Int {
            var files = 0
            var completed = false
            try {
                ZipOutputStream(dst.openWrite(dstPath).buffered(128 * 1024), Charsets.UTF_8).use { zip ->
                    val buf = ByteArray(128 * 1024)
                    fun add(e: FileEntry, nameInZip: String) {
                        monitor.checkCancelled()
                        monitor.onItem(e.path)
                        when {
                            e.isDirectory -> {
                                if (e.isSymlink) return
                                zip.putNextEntry(ZipEntry("$nameInZip/").apply { if (e.modifiedMillis > 0) time = e.modifiedMillis })
                                zip.closeEntry()
                                for (child in src.list(e.path)) add(child, "$nameInZip/${child.name}")
                            }
                            e.type == FileType.File -> {
                                zip.putNextEntry(ZipEntry(nameInZip).apply { if (e.modifiedMillis > 0) time = e.modifiedMillis })
                                src.openRead(e.path).use { input ->
                                    while (true) {
                                        monitor.checkCancelled()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        zip.write(buf, 0, n)
                                        monitor.onBytes(n.toLong())
                                    }
                                }
                                zip.closeEntry()
                                files++
                            }
                        }
                    }
                    for (e in sources) add(e, e.name)
                }
                completed = true
            } finally {
                if (!completed) runCatching { dst.delete(dstPath) }
            }
            return files
        }
    }
}
