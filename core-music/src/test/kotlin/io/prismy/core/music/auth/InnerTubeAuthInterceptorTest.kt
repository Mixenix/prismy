package io.prismy.core.music.auth

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.net.InetAddress
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InnerTubeAuthInterceptorTest {
    private lateinit var server: MockWebServer
    private lateinit var provider: FakeProvider
    private lateinit var client: OkHttpClient

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
        provider = FakeProvider()
        client = OkHttpClient.Builder()
            .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) })
            .addInterceptor(InnerTubeAuthInterceptor(provider))
            .build()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `adds auth headers to music player requests`() {
        server.enqueue(MockResponse().setBody("{}"))

        client.newCall(
            Request.Builder().url("http://music.youtube.com:${server.port}/youtubei/v1/player").build(),
        ).execute().close()

        val request = server.takeRequest()
        assertEquals("SAPISIDHASH 1700000000_abc", request.getHeader("Authorization"))
        assertEquals("SAPISID=cookie", request.getHeader("Cookie"))
        assertEquals("0", request.getHeader("X-Goog-AuthUser"))
        assertEquals("visitor-1", request.getHeader("X-Goog-Visitor-Id"))
        assertEquals("brand", request.getHeader("X-Goog-PageId"))
    }

    @Test
    fun `401 retries once anonymously and marks session expired`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("{}"))

        client.newCall(
            Request.Builder().url("http://music.youtube.com:${server.port}/youtubei/v1/browse").build(),
        ).execute().use { assertEquals(200, it.code) }

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertTrue(first.getHeader("Authorization") != null)
        assertNull(second.getHeader("Authorization"))
        assertNull(second.getHeader("Cookie"))
        assertTrue(provider.expired)
    }

    @Test
    fun `does not add account headers to unrelated hosts`() {
        server.enqueue(MockResponse().setBody("{}"))

        client.newCall(
            Request.Builder().url("http://example.com:${server.port}/api").build(),
        ).execute().close()

        val request = server.takeRequest()
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
    }

    private class FakeProvider : GoogleAuthProvider {
        var expired = false

        override fun status(): GoogleAccountStatus =
            if (expired) GoogleAccountStatus.SessionExpired() else GoogleAccountStatus.Authenticated()

        override fun authHeaders(now: Instant?): GoogleAuthHeaders? =
            if (expired) null else GoogleAuthHeaders(
                cookie = "SAPISID=cookie",
                authorization = "SAPISIDHASH 1700000000_abc",
                authUser = 0,
                visitorData = "visitor-1",
                pageId = "brand",
            )

        override fun cookieHeader(): String? = if (expired) null else "SAPISID=cookie"

        override fun markSessionExpired() {
            expired = true
        }
    }
}
