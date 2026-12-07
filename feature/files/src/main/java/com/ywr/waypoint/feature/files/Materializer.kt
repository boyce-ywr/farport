package com.ywr.waypoint.feature.files

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.core.files.FileBackend
import com.ywr.waypoint.core.files.FileEntry
import com.ywr.waypoint.core.files.OpMonitor
import java.io.File
import java.security.MessageDigest

/**
 * 把一个文件变成「本机上可以直接打开的 File」。
 *
 * PDF（PdfRenderer）、APK（PackageManager）、zip（ZipFile）、图片解码都要本地文件：
 * 本机后端直接返回原文件；SAF / SFTP 的文件拷一份到应用私有 cache（同一个文件只拷一次，
 * 按 后端 + 路径 + 大小 + 修改时间 做键，文件变了会重新拷）。
 * 文本和音视频不走这里——它们用 [FileBackend.openRandom] 流式读，不需要整份落地。
 */
internal object Materializer {
    fun materialize(workspace: FilesWorkspace, backend: FileBackend, entry: FileEntry, monitor: OpMonitor = OpMonitor.None): File {
        backend.localFile(entry.path)?.let { return it }
        val key = "${backend.id}\n${entry.path}\n${entry.size}\n${entry.modifiedMillis}"
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val dir = File(workspace.previewCacheDir, digest.substring(0, 16))
        val out = File(dir, entry.name.replace('/', '_'))
        if (out.isFile && (entry.size < 0 || out.length() == entry.size)) return out
        dir.mkdirs()
        val tmp = File(dir, out.name + ".part")
        var ok = false
        try {
            backend.openRead(entry.path).use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        monitor.checkCancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        monitor.onBytes(n.toLong())
                    }
                }
            }
            ok = tmp.renameTo(out)
        } finally {
            if (!ok) tmp.delete()
        }
        if (!ok) throw java.io.IOException(tx(R.string.fm_failed_to_write_the_preview_cache))
        return out
    }
}
