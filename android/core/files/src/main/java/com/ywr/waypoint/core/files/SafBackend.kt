package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * SAF 文档树的最小访问面。真机实现是 [ContentResolverDocumentSource]；
 * 单测里用内存假实现，这样 [SafBackend] 的路径解析、缓存、改名/移动逻辑都能离线测。
 */
interface SafDocumentSource {
    class Doc(
        val id: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val modifiedMillis: Long,
    )

    val rootId: String
    val rootName: String

    /** 一次查询拿回整个目录（不要逐项查属性）。 */
    fun children(parentId: String): List<Doc>

    fun document(id: String): Doc?

    fun openInput(id: String): InputStream

    fun openOutput(id: String, append: Boolean): OutputStream

    fun openRandom(id: String): RandomReader

    /** 返回新文档 id。提供方可能会改名（重名时加后缀），以返回的文档为准。 */
    fun create(parentId: String, name: String, directory: Boolean): String

    fun delete(id: String)

    /** 返回改名后的 id（很多提供方的 id 里带路径，改名后会变）。 */
    fun rename(id: String, newName: String): String

    /** 提供方不支持时返回 null。 */
    fun move(id: String, fromParentId: String, toParentId: String): String?

    fun space(): StorageSpace?
}

/**
 * SAF 目录授权后端：没有「所有文件访问」权限时，用户通过系统选择器授权一棵目录树。
 *
 * 对外的路径是「相对授权根」的虚拟 POSIX 路径（`/` = 授权的那个目录），内部维护 路径 → 文档 id 的缓存；
 * 缓存里没有的路径逐级列目录解析。任务书里写的 DocumentFile 这里没用：它每取一个属性就发一次查询，
 * 1 万条目会是几万次 IPC；直接用 DocumentsContract 一次查询拿回整个目录。
 */
class SafBackend(
    private val source: SafDocumentSource,
    override val id: String,
) : AbstractFileBackend() {

    override val kind: FileBackend.Kind get() = FileBackend.Kind.Saf
    override val displayName: String get() = source.rootName
    override val rootLabel: String get() = source.rootName

    private val ids = HashMap<String, String>()

    override fun homePath(): String = PosixPath.ROOT

    private fun idOf(path: String): String {
        val p = PosixPath.normalize(path)
        if (p == PosixPath.ROOT) return source.rootId
        synchronized(ids) { ids[p] }?.let { return it }
        // 逐级解析：先拿到上级的 id，再列一次上级目录（顺带把兄弟也缓存了）
        val parent = PosixPath.parent(p) ?: PosixPath.ROOT
        val parentId = idOf(parent)
        val name = PosixPath.name(p)
        var found: String? = null
        val children = try {
            source.children(parentId)
        } catch (e: FileNotFoundException) {
            throw FileBackendException.NotFound(parent, e)
        }
        synchronized(ids) {
            for (c in children) {
                val childPath = PosixPath.join(parent, sanitize(c.name))
                ids.putIfAbsent(childPath, c.id)
                if (c.name == name || sanitize(c.name) == name) found = found ?: c.id
            }
        }
        return found ?: throw FileBackendException.NotFound(p)
    }

    /** 提供方给的显示名理论上可能带 `/`，换掉以免破坏虚拟路径。 */
    private fun sanitize(name: String) = name.replace('/', '∕').ifEmpty { tx(R.string.files_unnamed) }

    private fun entry(parent: String, d: SafDocumentSource.Doc): FileEntry {
        val name = sanitize(d.name)
        return FileEntry(
            path = PosixPath.join(parent, name),
            name = name,
            type = if (d.isDirectory) FileType.Directory else FileType.File,
            size = if (d.isDirectory) -1 else d.size,
            modifiedMillis = d.modifiedMillis,
        )
    }

    override fun list(path: String): List<FileEntry> = guard(path) {
        val dir = PosixPath.normalize(path)
        val dirId = idOf(dir)
        val docs = source.children(dirId)
        val out = ArrayList<FileEntry>(docs.size)
        synchronized(ids) {
            // 这个目录下的旧缓存整体换新（处理外部的增删改名）
            val prefix = if (dir == PosixPath.ROOT) "/" else "$dir/"
            ids.keys.removeAll { it.startsWith(prefix) && it.indexOf('/', prefix.length) < 0 }
            for (d in docs) {
                val e = entry(dir, d)
                if (ids.putIfAbsent(e.path, d.id) == null) out += e // 显示名重复时只保留第一个
            }
        }
        out
    }

    override fun stat(path: String): FileEntry = guard(path) {
        val p = PosixPath.normalize(path)
        val d = source.document(idOf(p)) ?: run {
            forget(p)
            throw FileBackendException.NotFound(p)
        }
        if (p == PosixPath.ROOT) FileEntry(p, source.rootName, FileType.Directory, modifiedMillis = d.modifiedMillis)
        else entry(PosixPath.parent(p) ?: PosixPath.ROOT, d).copy(path = p, name = PosixPath.name(p))
    }

    override fun openRead(path: String, offset: Long): InputStream = guard(path) {
        val input = source.openInput(idOf(path))
        var left = offset
        while (left > 0) {
            val n = input.skip(left)
            if (n <= 0) break
            left -= n
        }
        input
    }

    override fun openRandom(path: String): RandomReader = guard(path) { source.openRandom(idOf(path)) }

    override fun openWrite(path: String, append: Boolean): OutputStream = guard(path) {
        val p = PosixPath.normalize(path)
        val existing = try {
            idOf(p)
        } catch (_: FileBackendException.NotFound) {
            null
        }
        val docId = existing ?: run {
            val parent = PosixPath.parent(p) ?: throw FileBackendException.Failed(tx(R.string.files_the_root_directory_can_t_be_3))
            val created = source.create(idOf(parent), PosixPath.name(p), directory = false)
            remember(p, created)
            created
        }
        source.openOutput(docId, append)
    }

    override fun delete(path: String, monitor: OpMonitor): Unit = guard(path) {
        val p = PosixPath.normalize(path)
        if (p == PosixPath.ROOT) throw FileBackendException.Failed(tx(R.string.files_the_granted_root_folder_can_t))
        monitor.checkCancelled()
        monitor.onItem(p)
        source.delete(idOf(p)) // 文档提供方自己递归删除
        forget(p)
    }

    override fun rename(path: String, newName: String): String = guard(path) {
        if (!PosixPath.isValidName(newName)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, newName))
        val from = PosixPath.normalize(path)
        val parent = PosixPath.parent(from) ?: throw FileBackendException.Failed(tx(R.string.files_the_granted_root_folder_can_t_2))
        val to = PosixPath.join(parent, newName)
        if (to == from) return@guard to
        val docId = idOf(from)
        if (!PosixPath.name(from).equals(newName, ignoreCase = true) && exists(to)) throw FileBackendException.AlreadyExists(to)
        val newId = source.rename(docId, newName)
        forget(from)
        remember(to, newId)
        to
    }

    override fun createDirectory(parent: String, name: String): String = guard(parent) {
        if (!PosixPath.isValidName(name)) throw FileBackendException.Failed(tx(R.string.files_invalid_name, name))
        val target = PosixPath.join(parent, name)
        if (exists(target)) throw FileBackendException.AlreadyExists(target)
        val newId = source.create(idOf(parent), name, directory = true)
        remember(target, newId)
        target
    }

    override fun moveNative(from: String, toDir: String, newName: String): Boolean {
        val src = PosixPath.normalize(from)
        val fromParent = PosixPath.parent(src) ?: return false
        val docId = idOf(src)
        val toParentId = idOf(toDir)
        var movedId = if (PosixPath.normalize(toDir) == fromParent) docId else {
            source.move(docId, idOf(fromParent), toParentId) ?: return false
        }
        forget(src)
        if (PosixPath.name(src) != newName) movedId = source.rename(movedId, newName)
        remember(PosixPath.join(toDir, newName), movedId)
        return true
    }

    override fun space(path: String): StorageSpace? = source.space()

    private fun remember(path: String, docId: String) {
        synchronized(ids) { ids[path] = docId }
    }

    /** 忘掉 [path] 和它下面的一切。 */
    private fun forget(path: String) {
        synchronized(ids) { ids.keys.removeAll { PosixPath.isSameOrInside(it, path) } }
    }

    private inline fun <T> guard(path: String, block: () -> T): T = try {
        block()
    } catch (e: FileBackendException) {
        throw e
    } catch (e: FileNotFoundException) {
        forget(PosixPath.normalize(path))
        throw FileBackendException.NotFound(path, e)
    } catch (e: SecurityException) {
        throw FileBackendException.AccessDenied(path, e)
    } catch (e: UnsupportedOperationException) {
        throw FileBackendException.NotSupported(tx(R.string.files_this_operation))
    } catch (e: IllegalStateException) {
        // DocumentsProvider 把远端异常包成 IllegalStateException 抛回来
        throw FileBackendException.Failed(e.message ?: tx(R.string.files_the_document_provider_reported_an_error), e)
    } catch (e: IllegalArgumentException) {
        throw FileBackendException.Failed(e.message ?: tx(R.string.files_the_document_provider_refused_this_operation), e)
    }
}

/** 真机上的 [SafDocumentSource]：直接走 DocumentsContract。 */
class ContentResolverDocumentSource(context: Context, private val treeUri: Uri) : SafDocumentSource {
    private val resolver = context.applicationContext.contentResolver

    override val rootId: String = DocumentsContract.getTreeDocumentId(treeUri)

    override val rootName: String by lazy {
        runCatching { document(rootId)?.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: rootId.substringAfterLast(':').substringAfterLast('/').ifBlank { tx(R.string.files_saf_display_name) }
    }

    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)

    private fun query(uri: Uri): List<SafDocumentSource.Doc> {
        val out = ArrayList<SafDocumentSource.Doc>()
        resolver.query(uri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(2).orEmpty()
                out += SafDocumentSource.Doc(
                    id = c.getString(0),
                    name = c.getString(1).orEmpty(),
                    isDirectory = mime == Document.MIME_TYPE_DIR,
                    size = if (c.isNull(3)) -1 else c.getLong(3),
                    modifiedMillis = if (c.isNull(4)) 0 else c.getLong(4),
                )
            }
        } ?: throw FileNotFoundException(tx(R.string.files_the_document_provider_didn_t_respond))
        return out
    }

    override fun children(parentId: String): List<SafDocumentSource.Doc> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId))

    override fun document(id: String): SafDocumentSource.Doc? = query(uri(id)).firstOrNull()

    override fun openInput(id: String): InputStream =
        resolver.openInputStream(uri(id)) ?: throw FileNotFoundException(id)

    override fun openOutput(id: String, append: Boolean): OutputStream =
        resolver.openOutputStream(uri(id), if (append) "wa" else "wt") ?: throw FileNotFoundException(id)

    override fun openRandom(id: String): RandomReader {
        val pfd: ParcelFileDescriptor = resolver.openFileDescriptor(uri(id), "r") ?: throw FileNotFoundException(id)
        val stream = FileInputStream(pfd.fileDescriptor)
        val channel = stream.channel
        return object : RandomReader {
            override val size: Long = runCatching { channel.size() }.getOrDefault(pfd.statSize)

            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int =
                channel.read(ByteBuffer.wrap(buffer, offset, length), position)

            override fun close() {
                stream.close()
                pfd.close()
            }
        }
    }

    override fun create(parentId: String, name: String, directory: Boolean): String {
        val mime = if (directory) Document.MIME_TYPE_DIR else "application/octet-stream"
        val created = DocumentsContract.createDocument(resolver, uri(parentId), mime, name)
            ?: throw FileNotFoundException(tx(R.string.files_failed_to_create, name))
        return DocumentsContract.getDocumentId(created)
    }

    override fun delete(id: String) {
        if (!DocumentsContract.deleteDocument(resolver, uri(id))) throw FileNotFoundException(id)
    }

    override fun rename(id: String, newName: String): String {
        val renamed = DocumentsContract.renameDocument(resolver, uri(id), newName) ?: throw FileNotFoundException(id)
        return DocumentsContract.getDocumentId(renamed)
    }

    override fun move(id: String, fromParentId: String, toParentId: String): String? = try {
        DocumentsContract.moveDocument(resolver, uri(id), uri(fromParentId), uri(toParentId))
            ?.let(DocumentsContract::getDocumentId)
    } catch (_: Exception) {
        null
    }

    override fun space(): StorageSpace? {
        // 只有系统自带的外置存储提供方（主存储）能可靠地对应到一个卷
        if (treeUri.authority != "com.android.externalstorage.documents" || !rootId.startsWith("primary:")) return null
        val dir = Environment.getExternalStorageDirectory()
        val total = dir.totalSpace
        return if (total <= 0) null else StorageSpace(total, dir.usableSpace)
    }

    private companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
    }
}
