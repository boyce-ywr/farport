package com.ywr.waypoint.core.rdp

import com.ywr.waypoint.core.base.tx
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * libwaypoint-rdp.so 的来源与加载（D14：release 默认把 arm64 的 so 打进 APK）。按顺序找：
 *
 * 1. 应用私有目录里导入过的「RDP 组件包」→ `System.load`：不重装 APK 就换 so 的覆盖路径
 * 2. APK 自带（release 默认；debug 用 `-Pwaypoint.rdp.bundle=true`）→ `System.loadLibrary`
 * 3. 都没有（打包时显式关掉了 RDP）：报「RDP 组件没有安装」，界面给出导入入口
 *
 * 组件包 = 只含 `libwaypoint-rdp.so` 的 zip，由 `third_party/freerdp/build.sh` 产出。
 * 导入时校验整包 SHA-256 必须在 [KNOWN_PACKS] 里（构建是可复现的，见 third_party/freerdp/README.md），
 * 不认识的包一律拒绝——这是会被 dlopen 进进程的原生代码。
 */
class RdpLibrary(
    private val baseDir: File,
    val abi: String,
    private val knownPacks: List<Pack> = KNOWN_PACKS,
) {
    data class Pack(val abi: String, val sha256: String, val freerdp: String, val size: Long)

    sealed interface Status {
        data class Ready(val version: String, val source: String) : Status
        data object NotInstalled : Status
        data class Failed(val reason: String) : Status
    }

    private val installed: File get() = File(baseDir, "$abi/$LIB_FILE")

    @Volatile var status: Status = Status.NotInstalled
        private set

    val isInstalled: Boolean get() = installed.isFile

    /** 尝试加载；已加载过直接返回。不抛异常。同一进程只能加载一次（so 卸不掉），换包要重启应用。 */
    @Synchronized
    fun load(): Status {
        (status as? Status.Ready)?.let { return it }
        var packError: String? = null
        if (installed.isFile) {
            try {
                System.load(installed.absolutePath)
                status = Status.Ready(RdpNative.nativeVersion(), SOURCE_PACK)
                return status
            } catch (e: UnsatisfiedLinkError) {
                // 导入的包坏了 / 不兼容：退回 APK 自带的
                packError = e.message
            }
        }
        status = try {
            System.loadLibrary(LIB_NAME)
            Status.Ready(RdpNative.nativeVersion(), SOURCE_APK)
        } catch (_: UnsatisfiedLinkError) {
            if (packError != null) Status.Failed(tx(R.string.rdp_failed_to_load_the_rdp_component, packError)) else Status.NotInstalled
        }
        return status
    }

    /**
     * 从 zip 流安装组件包：先整包落到临时文件算 SHA-256，校验通过再解出 so。
     * 已加载过旧版本时新文件要等下次启动才生效（同一进程不能卸载 so）。
     */
    @Synchronized
    fun install(source: InputStream, onProgress: (Long) -> Unit = {}): Pack {
        val dir = File(baseDir, abi).apply { mkdirs() }
        val tmp = File(dir, "pack.zip.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        tmp.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = source.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                out.write(buf, 0, n)
                total += n
                if (total > MAX_PACK_BYTES) throw IOException(tx(R.string.rdp_the_component_pack_is_too_large))
                onProgress(total)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val pack = knownPacks.firstOrNull { it.sha256 == sha }
        if (pack == null) {
            tmp.delete()
            throw IOException(tx(R.string.rdp_unknown_component_pack_sha_256_refusing, sha))
        }
        if (pack.abi != abi) {
            tmp.delete()
            throw IOException(tx(R.string.rdp_this_pack_is_for_but_this, pack.abi, abi))
        }
        val target = installed
        val part = File(dir, "$LIB_FILE.part")
        ZipInputStream(tmp.inputStream()).use { zin ->
            var found = false
            while (true) {
                val e = zin.nextEntry ?: break
                if (e.name != LIB_FILE) continue
                part.outputStream().use { zin.copyTo(it) }
                found = true
                break
            }
            if (!found) throw IOException(tx(R.string.rdp_the_component_pack_doesn_t_contain, LIB_FILE))
        }
        tmp.delete()
        target.delete()
        if (!part.renameTo(target)) throw IOException(tx(R.string.rdp_can_t_write, target.path))
        // 只读：dlopen 进来的文件不应再被改写
        target.setWritable(false, false)
        return pack
    }

    fun uninstall() {
        installed.setWritable(true)
        installed.delete()
    }

    companion object {
        const val LIB_NAME = "waypoint-rdp"
        const val LIB_FILE = "lib$LIB_NAME.so"
        const val FREERDP_VERSION = "3.34.2"
        private const val MAX_PACK_BYTES = 32L shl 20

        /** 已知的组件包（third_party/freerdp/build.sh 的输出；改了构建要同步更新这里和 README）。 */
        val KNOWN_PACKS = listOf(
            Pack("arm64-v8a", "854aca8f692be41880df9a591e58522afe2babcefa0514dc8dbf7d1227f58342", FREERDP_VERSION, 2_406_702),
            Pack("x86_64", "811aafd9c929ce543b2983ee4107aac579c0f6c1dfa5c46693ba975cca665c12", FREERDP_VERSION, 2_641_928),
        )

        val SOURCE_APK: String get() = tx(R.string.rdp_source_apk)
        val SOURCE_PACK: String get() = tx(R.string.rdp_source_pack)

        fun packFileName(abi: String) = "rdp-pack-$abi.zip"
    }
}
