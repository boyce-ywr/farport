package com.ywr.farport.core.files

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.ssh.SshConnectException
import com.ywr.farport.core.ssh.SshConnection
import org.apache.sshd.sftp.client.SftpClient
import org.apache.sshd.sftp.client.SftpClient.OpenMode
import org.apache.sshd.sftp.client.SftpClientFactory
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHStatPathExtension
import org.apache.sshd.sftp.common.SftpConstants
import org.apache.sshd.sftp.common.SftpException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.UncheckedIOException
import java.nio.file.attribute.FileTime
import java.time.Duration

/**
 * SFTP 后端。**不自己开连接**：从 [SshConnection] 借一个使用权，在同一条 SSH 连接上开 `sftp` 子系统通道
 * （终端的 shell 通道也在这条连接上）。连接断了，下一次操作会自动重借、重开。
 *
 * 同后端复制优先在服务器上跑 `cp -a`（D8 的 SSH 执行通道），失败再退回经客户端中转的流式复制。
 */
class SftpBackend(
    private val connection: SshConnection,
    override val displayName: String = connection.target.toString(),
) : AbstractFileBackend() {

    override val id: String = "sftp:${connection.target.username}@${connection.target.host}:${connection.target.port}"
    override val kind: FileBackend.Kind get() = FileBackend.Kind.Sftp

    private class Link(val lease: SshConnection.Lease, val client: SftpClient)

    private val lock = Any()
    private var link: Link? = null
    @Volatile private var closed = false
    @Volatile private var home: String? = null

    /** 连接过程的阶段文案（「认证 xxx」等），界面可以订阅来显示。 */
    @Volatile var onConnectStep: (String) -> Unit = {}

    private fun client(): SftpClient = synchronized(lock) {
        if (closed) throw FileBackendException.Disconnected(tx(R.string.files_this_location_has_been_closed))
        link?.let { l ->
            if (l.lease.session.isOpen && l.client.isOpen) return l.client
            dropLink()
        }
        val lease = try {
            connection.acquire(onConnectStep)
        } catch (e: SshConnectException) {
            throw FileBackendException.Disconnected(e.message ?: tx(R.string.files_connection_failed), e)
        }
        try {
            onConnectStep(tx(R.string.files_opening_sftp))
            val timer = WpLog.timer()
            val c = SftpClientFactory.instance().createSftpClient(lease.session)
            link = Link(lease, c)
            WpLog.event("sftp", "open", "host" to connection.target.host, "port" to connection.target.port, "ms" to timer.ms(), "version" to c.version)
            c
        } catch (e: IOException) {
            lease.close()
            WpLog.event("sftp", "open.failed", "host" to connection.target.host, "port" to connection.target.port, "reason" to e.message)
            throw FileBackendException.Disconnected(tx(R.string.files_the_server_doesn_t_have_the, e.message), e)
        }
    }

    private fun dropLink() {
        val l = link ?: return
        link = null
        runCatching { l.client.close() }
        l.lease.close()
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            dropLink()
        }
    }

    /** 统一的异常翻译；连接级错误顺手把通道丢掉，下次操作重连。 */
    private inline fun <T> op(path: String, block: (SftpClient) -> T): T {
        val c = client()
        try {
            return block(c)
        } catch (e: FileBackendException) {
            throw e
        } catch (e: SftpException) {
            throw translate(path, e)
        } catch (e: IOException) {
            throw connectionLost(c, e)
        } catch (e: UncheckedIOException) {
            // readDir 是惰性迭代器，遍历时的 IO 错误被包成 UncheckedIOException
            val cause = e.cause
            throw if (cause is SftpException) translate(path, cause) else connectionLost(c, cause ?: e)
        }
    }

    private fun connectionLost(c: SftpClient, e: Exception): FileBackendException {
        // 先问是不是跳板断了，再归还使用权（归还后跳板可能随之关闭，就分不清了）
        val why = connection.disconnectReason() ?: e.message ?: e.javaClass.simpleName
        if (!c.isOpen) synchronized(lock) { if (link?.client === c) dropLink() }
        return FileBackendException.Disconnected(tx(R.string.files_sftp_connection_lost, why), e)
    }

    private fun translate(path: String, e: SftpException): FileBackendException = when (e.status) {
        SftpConstants.SSH_FX_NO_SUCH_FILE, SftpConstants.SSH_FX_NO_SUCH_PATH -> FileBackendException.NotFound(path, e)
        SftpConstants.SSH_FX_PERMISSION_DENIED, SftpConstants.SSH_FX_WRITE_PROTECT -> FileBackendException.AccessDenied(path, e)
        SftpConstants.SSH_FX_FILE_ALREADY_EXISTS -> FileBackendException.AlreadyExists(path, e)
        SftpConstants.SSH_FX_OP_UNSUPPORTED -> FileBackendException.NotSupported(tx(R.string.files_this_operation))
        else -> FileBackendException.Failed(tx(R.string.files_the_server_refused_the_operation, e.message ?: "SFTP ${e.status}", path), e)
    }

    override fun homePath(): String {
        home?.let { return it }
        val h = op(".") { PosixPath.normalize(it.canonicalPath(".")) }
        home = h
        return h
    }

    private fun entry(c: SftpClient, path: String, name: String, a: SftpClient.Attributes): FileEntry {
        if (a.isSymbolicLink) {
            val target = runCatching { c.readLink(path) }.getOrDefault("?")
            // 跟随链接取真实类型；悬空链接 stat 会失败
            val t = runCatching { c.stat(path) }.getOrNull()
                ?: return FileEntry(path, name, FileType.Other, modifiedMillis = mtime(a), linkTarget = target)
            return FileEntry(path, name, typeOf(t), sizeOf(t), mtime(t), t.permissions and PERM_MASK, target)
        }
        return FileEntry(path, name, typeOf(a), sizeOf(a), mtime(a), a.permissions and PERM_MASK)
    }

    private fun typeOf(a: SftpClient.Attributes) = when {
        a.isDirectory -> FileType.Directory
        a.isRegularFile -> FileType.File
        else -> FileType.Other
    }

    private fun sizeOf(a: SftpClient.Attributes) = if (a.isDirectory) -1L else a.size

    private fun mtime(a: SftpClient.Attributes) = a.modifyTime?.toMillis() ?: 0L

    override fun list(path: String): List<FileEntry> = op(path) { c ->
        val dir = PosixPath.normalize(path)
        val prefix = if (dir == PosixPath.ROOT) "/" else "$dir/"
        val out = ArrayList<FileEntry>()
        for (d in c.readDir(dir)) {
            val name = d.filename
            if (name == "." || name == "..") continue
            out += entry(c, prefix + name, name, d.attributes)
        }
        // 有的服务器（v1.4.0 真机：Windows OpenSSH 列 `C:\`）会把同一项列两次；不去重的话界面直接崩、
        // 复制 / 删除目录时还会对同一个文件做两遍
        val unique = FileListing.distinctByPath(out)
        if (unique.size != out.size) WpLog.event("sftp", "list.duplicates", "host" to connection.target.host, "dropped" to out.size - unique.size)
        unique
    }

    override fun stat(path: String): FileEntry = op(path) { c ->
        val p = PosixPath.normalize(path)
        entry(c, p, if (p == PosixPath.ROOT) "/" else PosixPath.name(p), c.lstat(p))
    }

    override fun openRead(path: String, offset: Long): InputStream = op(path) { c ->
        val p = PosixPath.normalize(path)
        val input = c.read(p, STREAM_BUFFER)
        try {
            var left = offset
            while (left > 0) {
                val n = input.skip(left)
                if (n <= 0) break
                left -= n
            }
        } catch (e: IOException) {
            input.close()
            throw e
        }
        TranslatingInput(input, p)
    }

    override fun openRandom(path: String): RandomReader = op(path) { c ->
        val p = PosixPath.normalize(path)
        val handle = c.open(p, OpenMode.Read)
        val length = try {
            c.stat(handle).size
        } catch (e: IOException) {
            handle.close()
            throw e
        }
        object : RandomReader {
            override val size: Long = length

            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = try {
                // 一次请求别太大：超过服务器的包上限它只会少给，白等一个来回
                c.read(handle, position, buffer, offset, minOf(length, RANDOM_CHUNK))
            } catch (e: SftpException) {
                throw translate(p, e)
            } catch (e: IOException) {
                throw FileBackendException.Disconnected(
                    tx(R.string.files_sftp_connection_lost, connection.disconnectReason() ?: e.message ?: e.javaClass.simpleName), e,
                )
            }

            override fun close() {
                runCatching { handle.close() }
            }
        }
    }

    override fun openWrite(path: String, append: Boolean): OutputStream = op(path) { c ->
        val p = PosixPath.normalize(path)
        val modes = if (append) arrayOf(OpenMode.Write, OpenMode.Create, OpenMode.Append)
        else arrayOf(OpenMode.Write, OpenMode.Create, OpenMode.Truncate)
        TranslatingOutput(c.write(p, STREAM_BUFFER, *modes), p)
    }

    override fun delete(path: String, monitor: OpMonitor): Unit = op(path) { c ->
        val p = PosixPath.normalize(path)
        if (p == PosixPath.ROOT) throw FileBackendException.Failed(tx(R.string.files_the_root_directory_can_t_be))
        deleteRecursively(c, p, c.lstat(p), monitor)
    }

    private fun deleteRecursively(c: SftpClient, path: String, attrs: SftpClient.Attributes, monitor: OpMonitor) {
        monitor.checkCancelled()
        monitor.onItem(path)
        // 用 lstat 的结果判断：符号链接只删链接本身
        if (attrs.isDirectory) {
            for (d in c.readDir(path).toList()) {
                if (d.filename == "." || d.filename == "..") continue
                deleteRecursively(c, "$path/${d.filename}", d.attributes, monitor)
            }
            c.rmdir(path)
        } else {
            c.remove(path)
        }
    }

    override fun rename(path: String, newName: String): String {
        if (!PosixPath.isValidName(newName)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, newName))
        val from = PosixPath.normalize(path)
        val parent = PosixPath.parent(from) ?: throw FileBackendException.Failed(tx(R.string.files_the_root_directory_can_t_be_2))
        val to = PosixPath.join(parent, newName)
        if (to == from) return to
        return op(from) { c ->
            if (lexists(c, to)) throw FileBackendException.AlreadyExists(to)
            c.rename(from, to)
            to
        }
    }

    private fun lexists(c: SftpClient, path: String): Boolean = try {
        c.lstat(path)
        true
    } catch (e: SftpException) {
        if (e.status == SftpConstants.SSH_FX_NO_SUCH_FILE || e.status == SftpConstants.SSH_FX_NO_SUCH_PATH) false else throw e
    }

    override fun createDirectory(parent: String, name: String): String {
        if (!PosixPath.isValidName(name)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, name))
        val target = PosixPath.join(parent, name)
        return op(target) { c ->
            if (lexists(c, target)) throw FileBackendException.AlreadyExists(target)
            c.mkdir(target)
            target
        }
    }

    override fun copy(from: String, toDir: String, newName: String, monitor: OpMonitor): String {
        val src = stat(from)
        val target = PosixPath.join(toDir, newName)
        if (src.isDirectory && PosixPath.isSameOrInside(target, from)) {
            throw FileBackendException.Failed(tx(R.string.files_a_folder_can_t_be_copied))
        }
        if (exists(target)) throw FileBackendException.AlreadyExists(target)
        monitor.checkCancelled()
        monitor.onItem(src.path)
        // 先试服务器端复制：数据不经手机。服务器不给 exec（只开了 sftp 的受限账号）或没有 cp 时退回流式复制。
        val q = SshConnection::shellQuote
        val done = try {
            val bytes = FileTransfer.measure(this, listOf(src), monitor).bytes
            val r = connection.exec("cp -a -- ${q(src.path)} ${q(target)}", Duration.ofMinutes(30))
            if (r.ok) monitor.onBytes(bytes)
            r.ok
        } catch (e: OperationCancelledException) {
            throw e
        } catch (_: IOException) {
            false
        }
        if (!done) {
            // 服务器端复制可能留下半截目标，清掉再走流式
            runCatching { if (exists(target)) delete(target) }
            FileTransfer.copyTree(this, src, this, toDir, newName, monitor)
        }
        return target
    }

    override fun moveNative(from: String, toDir: String, newName: String): Boolean = try {
        op(from) { c -> c.rename(PosixPath.normalize(from), PosixPath.join(toDir, newName)) }
        true
    } catch (e: FileBackendException.Disconnected) {
        throw e
    } catch (_: FileBackendException) {
        false // 跨文件系统等：退回复制+删除
    }

    override fun space(path: String): StorageSpace? = try {
        op(path) { c ->
            val ext = c.getExtension(OpenSSHStatPathExtension::class.java)
            if (ext == null || !ext.isSupported) return@op null
            val s = ext.stat(PosixPath.normalize(path))
            val unit = if (s.f_frsize > 0) s.f_frsize else s.f_bsize
            if (s.f_blocks <= 0 || unit <= 0) null else StorageSpace(s.f_blocks * unit, s.f_bavail * unit)
        }
    } catch (e: FileBackendException.Disconnected) {
        throw e
    } catch (_: FileBackendException) {
        null
    }

    override fun setModified(path: String, millis: Long) {
        op(path) { c ->
            // SFTP v3（OpenSSH）里访问时间和修改时间是同一个标志位（ACMODTIME），只给一个的话 MINA 什么都不发
            val t = FileTime.fromMillis(millis)
            c.setStat(PosixPath.normalize(path), SftpClient.Attributes().accessTime(t).modifyTime(t))
        }
    }

    private inner class TranslatingInput(input: InputStream, private val path: String) : FilterInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = try {
            super.read(b, off, len)
        } catch (e: SftpException) {
            throw translate(path, e)
        }
    }

    private inner class TranslatingOutput(output: OutputStream, private val path: String) : FilterOutputStream(output) {
        // FilterOutputStream 默认逐字节转发，必须整块写
        override fun write(b: ByteArray, off: Int, len: Int) = try {
            out.write(b, off, len)
        } catch (e: SftpException) {
            throw translate(path, e)
        }

        override fun close() = try {
            super.close()
        } catch (e: SftpException) {
            throw translate(path, e)
        }
    }

    private companion object {
        const val PERM_MASK = 0xFFF
        const val STREAM_BUFFER = 128 * 1024
        const val RANDOM_CHUNK = 32 * 1024
    }
}
