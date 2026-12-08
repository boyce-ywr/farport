package com.ywr.waypoint.feature.files.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HtmlSandboxTest {
    private val dir = "/sdcard/site"
    private fun r(pathAndQuery: String) = HtmlSandbox.resolve(HtmlSandbox.ORIGIN + pathAndQuery, dir)

    @Test fun relativeResourcesInsideTheDirectoryAreServed() {
        assertEquals("/sdcard/site/style.css", r("/style.css"))
        assertEquals("/sdcard/site/img/a b.png", r("/img/a%20b.png"))
        assertEquals("/sdcard/site/图/一.png", r("/%E5%9B%BE/%E4%B8%80.png"))
        assertEquals("查询串和锚点被去掉", "/sdcard/site/app.js", r("/app.js?v=3#x"))
        assertEquals("加号是字面量", "/sdcard/site/a+b.js", r("/a+b.js"))
        assertEquals("/sdcard/site/a/b.png", r("/a/./b.png"))
    }

    @Test fun anythingOutsideIsRejected() {
        assertNull(r("/../secret.txt"))
        assertNull(r("/img/../../secret.txt"))
        assertNull("编码过的 ..", r("/%2e%2e/secret.txt"))
        assertNull(r("/img/%2E%2E/%2E%2E/etc/passwd"))
        assertNull("目录本身不是资源", r("/"))
        assertNull(r("/%00"))
        assertNull("坏的百分号编码", r("/%zz"))
    }

    @Test fun otherOriginsAndSchemesAreRejected() {
        assertNull(HtmlSandbox.resolve("https://example.com/a.png", dir))
        assertNull(HtmlSandbox.resolve("http://waypoint-preview.invalid/a.png", dir))
        assertNull(HtmlSandbox.resolve("file:///sdcard/site/a.png", dir))
        assertNull(HtmlSandbox.resolve("content://media/external/images/1", dir))
        assertNull("前缀相似的主机", HtmlSandbox.resolve("https://waypoint-preview.invalid.evil.com/a.png", dir))
        assertNull(HtmlSandbox.resolve("data:text/html,<b>x</b>", dir))
    }

    @Test fun rootDirectoryBase() {
        assertEquals("/a.png", HtmlSandbox.resolve(HtmlSandbox.ORIGIN + "/a.png", "/"))
    }

    @Test fun pageUrlKeepsRelativeResolutionInTheSameDirectory() {
        assertEquals("https://waypoint-preview.invalid/index.html", HtmlSandbox.pageUrl("index.html"))
        assertEquals("https://waypoint-preview.invalid/%E6%8A%A5%E5%91%8A%201.html", HtmlSandbox.pageUrl("报告 1.html"))
    }
}
