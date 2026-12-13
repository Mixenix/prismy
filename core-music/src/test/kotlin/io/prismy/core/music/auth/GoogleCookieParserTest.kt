package io.prismy.core.music.auth

import io.prismy.core.music.MusicError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GoogleCookieParserTest {
    @Test
    fun `parses a browser cookie header`() {
        val session = GoogleCookieParser.parse(
            "Cookie: SAPISID=sapisid-value; __Secure-3PAPISID=secure-value; PREF=lang=ru; SID=sid-value",
        )

        assertEquals("sapisid-value", session.sapisid)
        assertEquals("secure-value", session.secure3papisid)
        assertEquals(4, session.cookies.size)
        assertTrue(session.cookieHeader.contains("SAPISID=sapisid-value"))
        assertFalse(session.toString().contains("sapisid-value"))
    }

    @Test
    fun `parses netscape cookies and keeps only youtube domains`() {
        val text = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	2147483647	SAPISID	sapisid-value
            .example.com	TRUE	/	TRUE	2147483647	OTHER	ignored
            .youtube.com	TRUE	/	FALSE	0	__Secure-3PAPISID	secure-value
        """.trimIndent()

        val session = GoogleCookieParser.parse(text)

        assertEquals(setOf("SAPISID", "__Secure-3PAPISID"), session.cookies.map { it.name }.toSet())
        assertEquals(2, session.cookies.size)
    }

    @Test
    fun `rejects cookies without a SAPISID`() {
        assertFailsWith<MusicError.InvalidCookies> {
            GoogleCookieParser.parse("SID=sid; PREF=lang=ru")
        }
    }

    @Test
    fun `rejects empty and malformed input`() {
        assertFailsWith<MusicError.InvalidCookies> { GoogleCookieParser.parse("   ") }
        assertFailsWith<MusicError.InvalidCookies> { GoogleCookieParser.parse("SAPISID") }
    }
}
