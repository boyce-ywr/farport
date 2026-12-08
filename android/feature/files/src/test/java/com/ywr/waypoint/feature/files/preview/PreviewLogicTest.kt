package com.ywr.waypoint.feature.files.preview

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewLogicTest {
    @Test fun sampleSizeKeepsSmallImagesAtFullResolution() {
        assertEquals(1, ImageDecoder.sampleSize(1920, 1080))
        assertEquals(1, ImageDecoder.sampleSize(4000, 3000)) // 1200 万像素整
        assertEquals(1, ImageDecoder.sampleSize(1, 1))
    }

    @Test fun sampleSizeDownsamplesHugeImages() {
        // 1 亿像素的全景图
        val s = ImageDecoder.sampleSize(20_000, 5_000)
        assertEquals(8, s)
        assertTrue(20_000 / s <= ImageDecoder.MAX_DIMENSION)
        assertTrue((20_000L / s) * (5_000 / s) <= ImageDecoder.MAX_PIXELS)
        // 5000 万像素的相机直出
        assertEquals(4, ImageDecoder.sampleSize(8160, 6120))
        // 很长的截图：单边超限
        assertEquals(8, ImageDecoder.sampleSize(1080, 30_000))
        // 采样倍数永远是 2 的幂
        for ((w, h) in listOf(5000 to 5000, 12345 to 6789, 100_000 to 100, 65_535 to 65_535)) {
            val k = ImageDecoder.sampleSize(w, h)
            assertEquals(0, k and (k - 1))
            assertTrue((w.toLong() / k) * (h / k) <= ImageDecoder.MAX_PIXELS)
        }
    }

    @Test fun hexDumpLayout() {
        assertEquals(
            "0000  50 4b 03 04 00 ff 41 7e  |PK....A~|\n0008  0a                       |.|",
            hexDump(byteArrayOf(0x50, 0x4b, 3, 4, 0, 0xff.toByte(), 0x41, 0x7e, 0x0a)),
        )
        assertEquals("", hexDump(ByteArray(0)))
    }

    @Test fun markdownTargetsResolveInsideTheBackend() {
        assertEquals("/docs/img/a.png", resolveMarkdownTarget("img/a.png", "/docs"))
        assertEquals("/docs/a b.md", resolveMarkdownTarget("a%20b.md#section", "/docs"))
        assertEquals("/other.md", resolveMarkdownTarget("../other.md", "/docs"))
        assertEquals("越过根的 .. 停在根", "/x.md", resolveMarkdownTarget("../../../x.md", "/docs"))
        assertEquals("/abs/path.md", resolveMarkdownTarget("/abs/path.md", "/docs"))
        assertEquals("/docs/DECISIONS.md", resolveMarkdownTarget("DECISIONS.md?plain=1", "/docs"))
    }

    @Test fun externalMarkdownTargetsAreNotResolved() {
        assertNull(resolveMarkdownTarget("https://example.com/a.png", "/docs"))
        assertNull(resolveMarkdownTarget("mailto:a@b.c", "/docs"))
        assertNull(resolveMarkdownTarget("//cdn.example.com/a.js", "/docs"))
        assertNull(resolveMarkdownTarget("javascript:alert(1)", "/docs"))
        assertNull(resolveMarkdownTarget("file:///etc/passwd", "/docs"))
        assertNull(resolveMarkdownTarget("#anchor-only", "/docs"))
        assertNull(resolveMarkdownTarget("  ", "/docs"))
    }

    @Test fun installFailuresAreExplained() {
        assertEquals("已取消", describeInstallFailure(PackageInstaller.STATUS_FAILURE_ABORTED, "User rejected"))
        assertEquals(
            "和已安装的应用冲突（签名不同或版本更低）（INSTALL_FAILED_UPDATE_INCOMPATIBLE）",
            describeInstallFailure(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE"),
        )
        assertEquals("存储空间不足", describeInstallFailure(PackageInstaller.STATUS_FAILURE_STORAGE, null))
        assertEquals("系统拒绝了安装", describeInstallFailure(PackageInstaller.STATUS_FAILURE, " "))
    }

    @Test fun apkSignatureDigestFormat() {
        assertEquals(
            "E3:B0:C4:42:98:FC:1C:14:9A:FB:F4:C8:99:6F:B9:24:27:AE:41:E4:64:9B:93:4C:A4:95:99:1B:78:52:B8:55",
            ApkInspector.sha256Hex(ByteArray(0)),
        )
    }
}
