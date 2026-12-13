package io.prismy.app.state

import kotlin.test.Test
import kotlin.test.assertEquals

class ImportDraftsTest {
    @Test
    fun `drafts survive separate reads and update without recomposition`() {
        val drafts = ImportDrafts()
        drafts.setVpnLink("happ://")
        drafts.setVpnLink(drafts.vpnLink.value + "crypt5/example")
        assertEquals("happ://crypt5/example", drafts.vpnLink.value)
        assertEquals("happ://crypt5/example", drafts.vpnLink.value)
    }

    @Test
    fun `cookie draft can be set and cleared independently`() {
        val drafts = ImportDrafts()
        drafts.setCookies("SAPISID=secret")
        assertEquals("SAPISID=secret", drafts.cookies.value)
        drafts.clearCookies()
        assertEquals("", drafts.cookies.value)
        assertEquals("", drafts.vpnLink.value)
    }

    @Test
    fun `clear all sensitive removes vpn and cookie drafts`() {
        val drafts = ImportDrafts()
        drafts.setVpnLink("happ://secret")
        drafts.setCookies("secret-cookie")
        drafts.setCookieFile("/tmp/cookies.txt")
        drafts.clearAllSensitive()
        assertEquals("", drafts.vpnLink.value)
        assertEquals("", drafts.cookies.value)
        assertEquals("/tmp/cookies.txt", drafts.cookieFile.value)
    }
}
