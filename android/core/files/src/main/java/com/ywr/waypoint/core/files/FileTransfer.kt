package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx

/** 目标已存在时怎么办。 */
enum class ConflictPolicy { Overwrite, Skip, KeepBoth }

/**
 * 跨后端的复制/移动（本地 ↔ SFTP ↔ SAF 任意组合；上传、下载就是它）。
 * 同一个后端内的操作优先交给后端自己（[FileBackend.copy] / [FileBackend.move]）。
 */
object FileTransfer {
    private const val BUFFER = 256 * 1024

    class Totals(val files: Int, val directories: Int, val bytes: Long)

    class Result(val copiedFiles: Int, val skipped: List<String>) {
        operator fun plus(o: Result) = Result(copiedFiles + o.copiedFiles, skipped + o.skipped)
    }

    /** 先数一遍要处理多少（进度条的分母）。目录符号链接不跟进。 */
    fun measure(backend: FileBackend, entries: List<FileEntry>, monitor: OpMonitor = OpMonitor.None): Totals {
        var files = 0
        var dirs = 0
        var bytes = 0L
        val stack = ArrayDeque(entries)
        while (stack.isNotEmpty()) {
            monitor.checkCancelled()
            val e = stack.removeLast()
            when {
                e.isDirectory && !e.isSymlink -> {
                    dirs++
                    runCatching { backend.list(e.path) }.getOrNull()?.let(stack::addAll)
                }
                e.type == FileType.File -> {
                    files++
                    if (e.size > 0) bytes += e.size
                }
            }
        }
        return Totals(files, dirs, bytes)
    }

    /**
     * 把 [sources]（都在 [src] 上）复制到 [dst] 的 [dstDir] 下。
     * 顶层重名按 [policy] 处理；目录合并时内部文件同样按 [policy]。
     */
    fun copy(
        src: FileBackend,
        sources: List<FileEntry>,
        dst: FileBackend,
        dstDir: String,
        policy: ConflictPolicy = ConflictPolicy.KeepBoth,
        monitor: OpMonitor = OpMonitor.None,
    ): Result {
        var result = Result(0, emptyList())
        val taken = existingNames(dst, dstDir)
        for (e in sources) {
            monitor.checkCancelled()
            if (src.id == dst.id && e.isDirectory && PosixPath.isSameOrInside(dstDir, e.path)) {
                throw FileBackendException.Failed(tx(R.string.files_the_folder_can_t_be_copied, e.name))
            }
            val name = resolveName(e.name, taken, policy)
            if (name == null) {
                result += Result(0, listOf(e.path))
                continue
            }
            val fresh = name.lowercase() !in taken
            taken += name.lowercase()
            result += if (src.id == dst.id && fresh) {
                // 同一个后端、目标不存在：交给后端自己（SFTP 会在服务器端 `cp -a`，不经手机中转）
                dst.copy(e.path, dstDir, name, monitor)
                Result(1, emptyList())
            } else {
                copyTree(src, e, dst, dstDir, name, monitor, policy)
            }
        }
        return result
    }

    /** 移动 = 同后端改名（快），否则复制成功后删源。 */
    fun move(
        src: FileBackend,
        sources: List<FileEntry>,
        dst: FileBackend,
        dstDir: String,
        policy: ConflictPolicy = ConflictPolicy.KeepBoth,
        monitor: OpMonitor = OpMonitor.None,
    ): Result {
        var result = Result(0, emptyList())
        val taken = existingNames(dst, dstDir)
        val sameBackend = src.id == dst.id
        for (e in sources) {
            monitor.checkCancelled()
            if (sameBackend && PosixPath.parent(e.path) == PosixPath.normalize(dstDir)) {
                // 原地「移动」等于什么都不做
                continue
            }
            if (sameBackend && e.isDirectory && PosixPath.isSameOrInside(dstDir, e.path)) {
                throw FileBackendException.Failed(tx(R.string.files_the_folder_can_t_be_moved, e.name))
            }
            val name = resolveName(e.name, taken, policy)
            if (name == null) {
                result += Result(0, listOf(e.path))
                continue
            }
            val target = PosixPath.join(dstDir, name)
            val overwriting = name.lowercase() in taken
            taken += name.lowercase()
            monitor.onItem(e.path)
            if (sameBackend && !overwriting) {
                dst.move(e.path, dstDir, name, monitor)
                if (e.size > 0) monitor.onBytes(e.size)
                result += Result(1, emptyList())
            } else {
                if (overwriting && !e.isDirectory && dst.exists(target)) dst.delete(target)
                val r = copyTree(src, e, dst, dstDir, name, monitor, policy)
                if (r.skipped.isEmpty()) src.delete(e.path, monitor)
                result += r
            }
        }
        return result
    }

    private fun existingNames(dst: FileBackend, dir: String): MutableSet<String> =
        dst.list(dir).mapTo(HashSet()) { it.name.lowercase() }

    /** 按策略决定落地名字；返回 null 表示跳过。 */
    private fun resolveName(name: String, taken: Set<String>, policy: ConflictPolicy): String? {
        if (name.lowercase() !in taken) return name
        return when (policy) {
            ConflictPolicy.Overwrite -> name
            ConflictPolicy.Skip -> null
            ConflictPolicy.KeepBoth -> PosixPath.uniqueName(name) { it.lowercase() in taken }
        }
    }

    /**
     * 递归复制一个目录项到 `dstDir/dstName`。目标是已存在的目录时合并进去；
     * 是已存在的文件时按 [policy]（[ConflictPolicy.KeepBoth] 在这一层等同覆盖——顶层已经改过名了）。
     */
    fun copyTree(
        src: FileBackend,
        entry: FileEntry,
        dst: FileBackend,
        dstDir: String,
        dstName: String,
        monitor: OpMonitor = OpMonitor.None,
        policy: ConflictPolicy = ConflictPolicy.Overwrite,
    ): Result {
        monitor.checkCancelled()
        val target = PosixPath.join(dstDir, dstName)
        monitor.onItem(entry.path)
        return when {
            entry.isDirectory -> {
                if (entry.isSymlink) return Result(0, listOf(entry.path)) // 目录链接不跟进
                val existing = runCatching { dst.stat(target) }.getOrNull()
                when {
                    existing == null -> dst.createDirectory(dstDir, dstName)
                    !existing.isDirectory -> throw FileBackendException.AlreadyExists(target)
                }
                var result = Result(0, emptyList())
                for (child in src.list(entry.path)) {
                    result += copyTree(src, child, dst, target, child.name, monitor, policy)
                }
                if (entry.modifiedMillis > 0) runCatching { dst.setModified(target, entry.modifiedMillis) }
                result
            }
            entry.type == FileType.File -> {
                if (policy == ConflictPolicy.Skip && dst.exists(target)) return Result(0, listOf(entry.path))
                copyFile(src, entry, dst, target, monitor)
                Result(1, emptyList())
            }
            else -> Result(0, listOf(entry.path)) // 设备文件、悬空链接等
        }
    }

    private fun copyFile(src: FileBackend, entry: FileEntry, dst: FileBackend, target: String, monitor: OpMonitor) {
        var completed = false
        try {
            src.openRead(entry.path).use { input ->
                dst.openWrite(target).use { output ->
                    val buf = ByteArray(BUFFER)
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
            // 中途失败/取消：不留半截文件
            if (!completed) runCatching { dst.delete(target) }
        }
        if (entry.modifiedMillis > 0) runCatching { dst.setModified(target, entry.modifiedMillis) }
    }
}
