package io.prismy.core.vpn.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XrayVersionTest {
    @Test
    fun `parses xray 26 calver`() {
        val version = XrayVersion.parse(
            "Xray 26.11.9 (Xray, Penetrates Everything.) 676eaf6 (go1.27.3 linux/amd64)",
        )

        assertEquals(XrayVersion(26, 11, 9), version)
        assertTrue(version!!.isSupported)
    }

    @Test
    fun `supports xray 27 calver`() {
        val version = XrayVersion.parse("Xray 27.1.0 (Xray, Penetrates Everything.) abcdef")

        assertTrue(version!!.isSupported)
    }

    @Test
    fun `rejects pre calver 26 major`() {
        val version = XrayVersion.parse("Xray 25.6.8 (Xray) deadbeef")

        assertFalse(version!!.isSupported)
    }

    @Test
    fun `garbage does not parse`() {
        assertNull(XrayVersion.parse("not an xray version"))
        assertNull(XrayVersion.parse(""))
    }
}
