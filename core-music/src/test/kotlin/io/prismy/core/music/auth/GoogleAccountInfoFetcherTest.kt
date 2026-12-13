package io.prismy.core.music.auth

import io.prismy.core.music.innertube.MusicClientSettings
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class GoogleAccountInfoFetcherTest {
    private lateinit var server: MockWebServer

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `reads account name, email and avatar`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"actions":[{"openPopupAction":{"popup":{"accountMenuRenderer":{"header":{
                  "activeAccountHeaderRenderer":{
                    "accountName":{"runs":[{"text":"Amir"}]},
                    "email":{"runs":[{"text":"amir@example.test"}]},
                    "accountPhoto":{"thumbnails":[{"url":"https://img.invalid/avatar.jpg"}]}
                  }
                }}}}}]}
                """.trimIndent(),
            ),
        )
        val fetcher = GoogleAccountInfoFetcher(
            OkHttpClient(),
            settings = MusicClientSettings(musicBaseUrl = server.url("/").toString().trimEnd('/')),
        )
        val session = GoogleCookieSession(
            listOf(GoogleCookie("SAPISID", "sapisid-value")),
            visitorData = "visitor-1",
        )

        val info = assertNotNull(fetcher.fetch(session))

        assertEquals("Amir", info.name)
        assertEquals("amir@example.test", info.email)
        assertEquals("https://img.invalid/avatar.jpg", info.avatarUrl)
        val request = server.takeRequest()
        assertEquals("SAPISID=sapisid-value", request.getHeader("Cookie"))
        assertEquals("visitor-1", request.getHeader("X-Goog-Visitor-Id"))
        assertEquals("0", request.getHeader("X-Goog-AuthUser"))
    }
}
