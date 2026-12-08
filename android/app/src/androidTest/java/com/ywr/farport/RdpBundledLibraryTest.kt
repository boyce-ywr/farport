package com.ywr.farport

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.waypoint.core.rdp.RdpNative
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 设备上的防回归（v1.2.0 的故障）：APK 自带的 libwaypoint-rdp.so 不只要 dlopen 成功，
 * JNI 方法也要真的调得到——v1.2.0 是 so 加载成功、但 `nativeVersion()` 抛 `No implementation found`，
 * 被吞成「组件没装」。这里直接调 [RdpNative.nativeVersion]，断言拿到的是真的版本号。
 *
 * 跑法：`./gradlew :app:connectedDebugAndroidTest -Pfarport.rdp.bundle=true`（debug 默认不带 so，不带时跳过）。
 */
@RunWith(AndroidJUnit4::class)
class RdpBundledLibraryTest {
    @Test
    fun bundledLibraryLoadsAndJniMethodsResolve() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bundled = File(ctx.applicationInfo.nativeLibraryDir, RdpLibrary.LIB_FILE)
        assumeTrue("这个包没有带 ${RdpLibrary.LIB_FILE}（加 -Pfarport.rdp.bundle=true）", bundled.isFile)

        val lib = RdpLibrary(
            File(ctx.cacheDir, "rdp-test-${System.nanoTime()}"), Build.SUPPORTED_ABIS.first(),
            deviceAbis = Build.SUPPORTED_ABIS.toList(),
        )
        val st = lib.load()
        Log.i("RdpBundledLibraryTest", "abi=${Build.SUPPORTED_ABIS.first()} so=${bundled.length()}B status=$st")
        assertEquals("load() 应为 Ready，实际 $st", RdpLibrary.Status.Ready(RdpLibrary.FREERDP_VERSION, RdpLibrary.SOURCE_APK), st)

        // 直接调 JNI：符号对不上时这里抛 UnsatisfiedLinkError
        val version = RdpNative.nativeVersion()
        Log.i("RdpBundledLibraryTest", "RdpNative.nativeVersion() = $version")
        assertEquals(RdpLibrary.FREERDP_VERSION, version)
    }
}
