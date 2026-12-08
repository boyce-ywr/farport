package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx

/**
 * 三个后端共用的默认实现：复制（流式递归）、移动（先试后端自己的改名，不行再复制+删除）、搜索（逐层列目录）。
 * 后端有更快的原生办法就覆盖对应方法。
 */
abstract class AbstractFileBackend : FileBackend {

    override fun copy(from: String, toDir: String, newName: String, monitor: OpMonitor): String {
        val src = stat(from)
        val target = PosixPath.join(toDir, newName)
        if (src.isDirectory && PosixPath.isSameOrInside(target, from)) {
            throw FileBackendException.Failed(tx(R.string.files_a_folder_can_t_be_copied))
        }
        if (exists(target)) throw FileBackendException.AlreadyExists(target)
        FileTransfer.copyTree(this, src, this, toDir, newName, monitor)
        return target
    }

    override fun move(from: String, toDir: String, newName: String, monitor: OpMonitor): String {
        val target = PosixPath.join(toDir, newName)
        if (PosixPath.normalize(from) == target) return target
        val src = stat(from)
        if (src.isDirectory && PosixPath.isSameOrInside(target, from)) {
            throw FileBackendException.Failed(tx(R.string.files_a_folder_can_t_be_moved))
        }
        if (exists(target)) throw FileBackendException.AlreadyExists(target)
        if (moveNative(from, toDir, newName)) return target
        // 跨卷之类原生改名办不到的情况：复制成功后再删源
        FileTransfer.copyTree(this, src, this, toDir, newName, monitor)
        delete(from, monitor)
        return target
    }

    /** 后端原生的「改名式」移动；办不到返回 false（由 [move] 退回复制+删除）。 */
    protected open fun moveNative(from: String, toDir: String, newName: String): Boolean = false

    override fun search(root: String, query: SearchQuery, monitor: OpMonitor, onMatch: (FileEntry) -> Boolean) {
        // 广度优先：离起点近的结果先出来。目录符号链接不跟进（避免成环）。
        val queue = ArrayDeque<Pair<String, Int>>()
        queue += PosixPath.normalize(root) to 0
        var visited = 0
        while (queue.isNotEmpty()) {
            monitor.checkCancelled()
            val (dir, depth) = queue.removeFirst()
            if (++visited > query.maxVisitedDirectories) return
            monitor.onItem(dir)
            val children = try {
                list(dir)
            } catch (_: FileBackendException) {
                continue // 读不了的目录跳过，不让整个搜索失败
            }
            for (e in children) {
                if (!query.includeHidden && e.isHidden) continue
                if (query.matches(e.name) && !onMatch(e)) return
                if (e.isDirectory && !e.isSymlink && depth < query.maxDepth) queue += e.path to depth + 1
            }
        }
    }
}
