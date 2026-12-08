package com.ywr.waypoint.core.rdp

/**
 * libwaypoint-rdp.so 的 JNI 入口（C 侧：third_party/freerdp/jni/waypoint_rdp.c）。
 * 调用前必须先 [com.ywr.farport.core.rdp.RdpLibrary.load] 成功。方法签名改动要两边一起改，R8 规则见 consumer-rules.pro。
 *
 * ⚠️ **包名必须与 `libwaypoint-rdp.so` 导出的 JNI 符号一致（`Java_com_ywr_waypoint_core_rdp_RdpNative_*`），
 * 改名会导致 RDP 静默失效。** 所以它故意留在 `com.ywr.waypoint`，不跟着项目改名：JNI 按「包名 + 类名 + 方法名」找符号，
 * so 导出的是 `Java_com_ywr_waypoint_core_rdp_RdpNative_*`（waypoint_rdp.c 的 `JNI` 宏 + exports.map）。
 * 并入 Farport 时把这个类挪进了 `com.ywr.farport.core.rdp`，结果 so 能 dlopen、但第一次调
 * [nativeVersion] 就抛 `UnsatisfiedLinkError: No implementation found`，RDP 整个用不了。
 * 真要改包名：C 侧宏、exports.map 一起改，重编两种 ABI 的 so，并更新 RdpLibrary.KNOWN_PACKS 的 SHA-256
 * （旧组件包随之失效），计划见 docs/m3-remote.md 的 TODO。R8 的 keep 在 core/rdp/consumer-rules.pro 与 app/proguard-rules.pro。
 * 防回归：`RdpJniBindingTest`（JVM，对照 C 源码的 JNI 宏）+ `RdpBundledLibraryTest`（设备上真调 [nativeVersion]）。
 */
object RdpNative {
    /**
     * 所有回调都在 FreeRDP 的会话线程上发生。
     * [onUpdate]/[onConnected]/[onResize] 里可以同步调用 [nativeCopy] 把帧缓冲拷进位图（此时帧缓冲是一致的）。
     */
    interface Callback {
        fun onConnected(width: Int, height: Int)
        fun onResize(width: Int, height: Int)
        fun onUpdate(x: Int, y: Int, w: Int, h: Int)

        /** 缺凭据 / 需要重新输入时：返回 [用户名, 域, 密码]；null 表示取消。 */
        fun onAuthenticate(user: String?, domain: String?, reason: Int): Array<String?>?

        /** 返回 0 拒绝、1 接受并让 FreeRDP 记住、2 仅本次接受。[oldFingerprint] 非空表示证书变了。 */
        fun onVerifyCertificate(
            host: String?, port: Int, commonName: String?, subject: String?, issuer: String?,
            fingerprint: String?, oldFingerprint: String?, flags: Int,
        ): Int

        fun onClipboard(text: String)

        /** [error] 为 0 表示正常断开；否则是 FreeRDP 的错误码，[message] 是它的英文描述。 */
        fun onDisconnected(error: Int, message: String?)
    }

    @JvmStatic external fun nativeVersion(): String
    @JvmStatic external fun nativeNew(callback: Callback, configDir: String): Long

    /** 0 = 会话线程已启动；负数 = 命令行参数解析失败。 */
    @JvmStatic external fun nativeConnect(handle: Long, args: Array<String>, password: ByteArray?): Int
    @JvmStatic external fun nativeDisconnect(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeMouse(handle: Long, flags: Int, x: Int, y: Int)
    @JvmStatic external fun nativeKey(handle: Long, scancode: Int, down: Boolean)
    @JvmStatic external fun nativeUnicode(handle: Long, codepoint: Int, down: Boolean)
    @JvmStatic external fun nativeUnicodeSupported(handle: Long): Boolean
    @JvmStatic external fun nativeClipboard(handle: Long, text: String?)
    @JvmStatic external fun nativeCopy(handle: Long, bitmap: android.graphics.Bitmap, x: Int, y: Int, w: Int, h: Int): Boolean
}
