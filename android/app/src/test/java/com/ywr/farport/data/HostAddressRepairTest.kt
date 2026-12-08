package com.ywr.farport.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** hosts.json 里已有的脏地址（v1.1.0 编辑器不拦多行粘贴）：启动时的一次性修复。 */
class HostAddressRepairTest {
    private fun ssh(host: String, port: Int = 22) = HostProfile(id = "h", name = "box", host = host, port = port, username = "yangweirong")

    @Test fun incidentValueKeepsFirstLine() {
        val (fixed, repair) = repairHostAddress(ssh("30.164.193.36\n8.133.163.209"))!!
        assertEquals("30.164.193.36", fixed.host)
        assertEquals(listOf("8.133.163.209"), repair.dropped)
        assertEquals("30.164.193.36\n8.133.163.209", repair.before)
        assertEquals("yangweirong@30.164.193.36", fixed.address)
    }

    @Test fun twoLines() {
        val (fixed, repair) = repairHostAddress(ssh("a\nb"))!!
        assertEquals("a", fixed.host)
        assertEquals(listOf("b"), repair.dropped)
    }

    @Test fun surroundingWhitespaceIsFixedSilently() {
        val (fixed, repair) = repairHostAddress(ssh(" 10.0.0.1 \n"))!!
        assertEquals("10.0.0.1", fixed.host)
        assertEquals(emptyList<String>(), repair.dropped)
    }

    @Test fun ipv6BracketsAreStrippedAndShownWithPort() {
        val (fixed, _) = repairHostAddress(ssh("[2001:db8::1]", port = 2222))!!
        assertEquals("2001:db8::1", fixed.host)
        assertEquals("yangweirong@[2001:db8::1]:2222", fixed.address)
        assertEquals("yangweirong@2001:db8::1", ssh("2001:db8::1").address)
    }

    @Test fun normalHostsAreUntouched() {
        for (h in listOf("30.164.193.36", "example.com", "2001:db8::1")) assertNull(repairHostAddress(ssh(h)))
    }

    @Test fun unfixableValuesAreLeftForTheUser() {
        // 不猜：留着，连接前会被拦下并说明，编辑器保存时也会拦
        assertNull(repairHostAddress(ssh("1.1.1.1 2.2.2.2")))
        assertNull(repairHostAddress(ssh("bad host\nb")))
    }
}
