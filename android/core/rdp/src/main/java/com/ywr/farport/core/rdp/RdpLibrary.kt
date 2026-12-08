package com.ywr.farport.core.rdp

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.waypoint.core.rdp.RdpNative
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * libwaypoint-rdp.so 的来源与加载（D14：release 默认把 arm64 的 so 打进 APK）。按顺序找：
 *
 * 1. 应用私有目录里导入过的「RDP 组件包」→ `System.load`：不重装 APK 就换 so 的覆盖路径（设置 › 远控里的高级功能）
 * 2. APK 自带（release 默认；debug 用 `-Pfarport.rdp.bundle=true`）→ `System.loadLibrary`
 * 3. 都加载不了 → [Status.Failed]，带一句人话原因（[Problem]）和 dlopen / JNI 的报错原文
 *
 * 状态机：[Status.NotLoaded]（还没试过，**不是**「要用户动手」）→ [load] → [Status.Ready] 或 [Status.Failed]。
 * 连接流程只在 [Status.Failed] 时提示用户；导入组件包从来不是连接流程的一部分。
 *
 * 组件包 = 只含 `libwaypoint-rdp.so` 的 zip，由 `third_party/freerdp/build.sh` 产出。
 * 导入时校验整包 SHA-256 必须在 [KNOWN_PACKS] 里（构建是可复现的，见 third_party/freerdp/README.md），
 * 不认识的包一律拒绝——这是会被 dlopen 进进程的原生代码。
 */
class RdpLibrary(
    private val baseDir: File,
    /** 本机首选 ABI（`Build.SUPPORTED_ABIS[0]`），导入组件包按它挑。 */
    val abi: String,
    private val knownPacks: List<Pack> = KNOWN_PACKS,
    /** 本机支持的全部 ABI（`Build.SUPPORTED_ABIS`），判断「架构不符」用。 */
    private val deviceAbis: List<String> = listOf(abi),
    /** 安装包里实际带了 so 的 ABI（读 APK 的 `lib/<abi>/`）；null = 不知道。只在加载失败、要解释原因时才调。 */
    private val bundledAbis: () -> Set<String>? = { null },
    private val loader: Loader = SystemLoader,
) {
    data class Pack(val abi: String, val sha256: String, val freerdp: String, val size: Long)

    /** 真正碰原生库的三件事；单测换成假的。 */
    interface Loader {
        fun loadFile(path: String)
        fun loadBundled(name: String)
        fun version(): String
    }

    object SystemLoader : Loader {
        override fun loadFile(path: String) = System.load(path)
        override fun loadBundled(name: String) = System.loadLibrary(name)
        override fun version(): String = RdpNative.nativeVersion()
    }

    /** 加载失败的原因分类：决定给用户看哪句话。 */
    enum class Problem {
        /** 安装包里没有这个 so（打包时关掉了 RDP，或者被精简掉了）。 */
        Missing,

        /** so 是别的 CPU 架构的。 */
        AbiMismatch,

        /** so 加载上了，但 JNI 接口对不上（so 和应用不是同一套构建）。 */
        Incompatible,

        /** 其它 dlopen 错误（依赖缺失、符号缺失、权限……），原文在 detail 里。 */
        LoadError,
    }

    sealed interface Status {
        /** 还没加载过：第一次连接 RDP 时自动加载，用户什么都不用做。 */
        data object NotLoaded : Status

        data class Ready(val version: String, val source: String) : Status

        /** [reason] 是给人看的一句话；[detail] 是 dlopen / JNI 的报错原文（界面折叠在「详情」里）。 */
        class Failed(val problem: Problem, val reason: String, val detail: String?) : Status
    }

    private val installed: File get() = File(baseDir, "$abi/$LIB_FILE")

    @Volatile var status: Status = Status.NotLoaded
        private set

    /** 导入的组件包加载失败、退回了 APK 自带的那份时的报错原文（设置里展示）。 */
    @Volatile var packError: String? = null
        private set

    val isInstalled: Boolean get() = installed.isFile

    /**
     * 尝试加载；已加载过直接返回。不抛异常，返回值只会是 [Status.Ready] 或 [Status.Failed]。
     * 同一进程只能加载一次（so 卸不掉），换包要重启应用；失败了下次调用会再试一次。
     */
    @Synchronized
    fun load(): Status {
        (status as? Status.Ready)?.let { return it }
        packError = null
        if (installed.isFile) {
            try {
                loader.loadFile(installed.absolutePath)
                status = Status.Ready(loader.version(), SOURCE_PACK)
                return status
            } catch (e: UnsatisfiedLinkError) {
                // 导入的包坏了 / 不兼容：退回 APK 自带的
                packError = e.message ?: e.javaClass.simpleName
            }
        }
        status = try {
            loader.loadBundled(LIB_NAME)
            Status.Ready(loader.version(), SOURCE_APK)
        } catch (e: UnsatisfiedLinkError) {
            val raw = e.message ?: e.javaClass.simpleName
            val detail = listOfNotNull(packError?.let { "[pack] $it" }, "[apk] $raw").joinToString("\n")
            failure(raw, detail).also { WpLog.w("rdp", "load failed: $detail") }
        }
        return status
    }

    /** 把 dlopen / JNI 的报错翻成人话。 */
    private fun failure(raw: String, detail: String): Status.Failed {
        val bundled = runCatching { bundledAbis() }.getOrNull()
        val problem = when {
            bundled != null && bundled.isEmpty() -> Problem.Missing
            bundled != null && deviceAbis.none { it in bundled } -> Problem.AbiMismatch
            ABI_HINTS.any { raw.contains(it, ignoreCase = true) } -> Problem.AbiMismatch
            raw.contains("No implementation found", ignoreCase = true) -> Problem.Incompatible
            MISSING_HINTS.any { raw.contains(it, ignoreCase = true) } -> Problem.Missing
            else -> Problem.LoadError
        }
        val reason = when (problem) {
            Problem.Missing -> tx(R.string.rdp_problem_missing, abi)
            Problem.AbiMismatch -> tx(R.string.rdp_problem_abi, abi)
            Problem.Incompatible -> tx(R.string.rdp_problem_incompatible)
            Problem.LoadError -> tx(R.string.rdp_problem_load_error)
        }
        return Status.Failed(problem, reason, detail)
    }

    /**
     * 从 zip 流安装组件包：先整包落到临时文件算 SHA-256，校验通过再解出 so。
     * 已加载过旧版本时新文件要等下次启动才生效（同一进程不能卸载 so）。不合法的包抛 [IOException]（消息是给人看的原因）。
     */
    @Synchronized
    fun install(source: InputStream, onProgress: (Long) -> Unit = {}): Pack {
        val dir = File(baseDir, abi).apply { mkdirs() }
        val tmp = File(dir, "pack.zip.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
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
                ?: throw IOException(tx(R.string.rdp_unknown_component_pack_sha_256_refusing, sha))
            if (pack.abi != abi) throw IOException(tx(R.string.rdp_this_pack_is_for_but_this, pack.abi, abi))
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
            target.setWritable(true)
            target.delete()
            if (!part.renameTo(target)) throw IOException(tx(R.string.rdp_can_t_write, target.path))
            // 只读：dlopen 进来的文件不应再被改写
            target.setWritable(false, false)
            return pack
        } finally {
            tmp.delete()
        }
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

        /** bionic linker 报架构不符时的措辞（`is for EM_AARCH64 instead of EM_X86_64`、`wrong ELF class` 等）。 */
        private val ABI_HINTS = listOf("instead of EM_", "ELF class", "wrong architecture")

        /** 找不到 so 本身（不是它的依赖）。 */
        private val MISSING_HINTS = listOf("\"$LIB_FILE\" not found", "couldn't find \"$LIB_FILE\"", "no $LIB_NAME in java.library.path")

        /** 已知的组件包（third_party/freerdp/build.sh 的输出；改了构建要同步更新这里和 README）。 */
        val KNOWN_PACKS = listOf(
            Pack("arm64-v8a", "854aca8f692be41880df9a591e58522afe2babcefa0514dc8dbf7d1227f58342", FREERDP_VERSION, 2_406_702),
            Pack("x86_64", "811aafd9c929ce543b2983ee4107aac579c0f6c1dfa5c46693ba975cca665c12", FREERDP_VERSION, 2_641_928),
        )

        val SOURCE_APK: String get() = tx(R.string.rdp_source_apk)
        val SOURCE_PACK: String get() = tx(R.string.rdp_source_pack)

        fun packFileName(abi: String) = "rdp-pack-$abi.zip"

        /** 这些 APK（base + split）里带了 so 的 ABI：找 `lib/<abi>/libwaypoint-rdp.so`。读不了的 APK 跳过。 */
        fun bundledAbisIn(apks: List<File>): Set<String> = apks.flatMapTo(sortedSetOf()) { apk ->
            runCatching {
                java.util.zip.ZipFile(apk).use { z ->
                    z.entries().asSequence().mapNotNull { e ->
                        val parts = e.name.split('/')
                        parts.takeIf { it.size == 3 && it[0] == "lib" && it[2] == LIB_FILE }?.get(1)
                    }.toList()
                }
            }.getOrDefault(emptyList())
        }
    }
}
