package io.prismy.core.music.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SapisidHashSignerTest {
    private val session = GoogleCookieSession(
        cookies = listOf(
            GoogleCookie("SAPISID", "sapisid-value"),
            GoogleCookie("SID", "sid-value"),
        ),
        authUser = 2,
        visitorData = "visitor-1",
        dataSyncId = "brand-channel||user-channel",
    )

    @Test
    fun `builds the standard SAPISIDHASH header`() {
        val headers = SapisidHashSigner().headers(
            session,
            java.time.Instant.ofEpochSecond(1_700_000_000),
        )

        assertEquals(
            "SAPISIDHASH 1700000000_11055f89efabedf355d8a9cb9845ef0187ec5fdc",
            headers.authorization,
        )
        assertEquals(2, headers.authUser)
        assertEquals("visitor-1", headers.visitorData)
        assertEquals("brand-channel", headers.pageId)
        assertTrue(headers.cookie.contains("SID=sid-value"))
        assertFalse(headers.toString().contains("sapisid-value"))
    }

    @Test
    fun `uses __Secure-3PAPISID when SAPISID is absent`() {
        val secureOnly = GoogleCookieSession(listOf(GoogleCookie("__Secure-3PAPISID", "secure")))

        val headers = SapisidHashSigner().headers(secureOnly, java.time.Instant.ofEpochSecond(1))

        assertTrue(headers.authorization.startsWith("SAPISIDHASH 1_"))
    }

    @Test
    fun `rejects a session without any SAPISID cookie`() {
        assertFailsWith<io.prismy.core.music.MusicError.InvalidCookies> {
            SapisidHashSigner().headers(GoogleCookieSession(listOf(GoogleCookie("SID", "x"))))
        }
    }
}
