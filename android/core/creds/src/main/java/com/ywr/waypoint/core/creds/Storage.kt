package com.ywr.waypoint.core.creds

import com.ywr.waypoint.core.base.tx
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** 每个凭据一个文件（`<id>.bin`），先写临时文件再 rename，避免半截密文。 */
class FileBlobStorage(private val dir: File) : BlobStorage {
    init {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException(tx(R.string.creds_can_t_create_the_credential_directory, dir))
    }

    override fun read(id: String): ByteArray? = file(id).takeIf { it.isFile }?.readBytes()

    override fun write(id: String, blob: ByteArray) {
        val tmp = File(dir, "$id.bin.tmp")
        tmp.writeBytes(blob)
        if (!tmp.renameTo(file(id))) {
            tmp.delete()
            throw IOException(tx(R.string.creds_failed_to_write_credential, id))
        }
    }

    override fun delete(id: String) {
        file(id).delete()
    }

    override fun ids(): Set<String> =
        dir.listFiles { f -> f.name.endsWith(SUFFIX) }?.map { it.name.removeSuffix(SUFFIX) }?.toSet().orEmpty()

    private fun file(id: String) = File(dir, id + SUFFIX)

    private companion object {
        const val SUFFIX = ".bin"
    }
}

class InMemoryBlobStorage : BlobStorage {
    private val map = ConcurrentHashMap<String, ByteArray>()
    override fun read(id: String) = map[id]?.copyOf()
    override fun write(id: String, blob: ByteArray) {
        map[id] = blob.copyOf()
    }
    override fun delete(id: String) {
        map.remove(id)
    }
    override fun ids(): Set<String> = map.keys.toSet()

    /** 测试用：直接拿到落盘内容。 */
    fun raw(id: String): ByteArray? = map[id]
}
