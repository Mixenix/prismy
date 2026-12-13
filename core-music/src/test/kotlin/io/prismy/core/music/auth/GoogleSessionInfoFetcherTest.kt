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
import kotlin.test.assertTrue

class GoogleSessionInfoFetcherTest {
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
    fun `reads visitor and dataSync from the homepage`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """<script>window.ytcfg={"VISITOR_DATA":"visitor-1","DATASYNC_ID":"brand||user"}</script>""",
            ),
        )
        val fetcher = GoogleSessionInfoFetcher(
            OkHttpClient(),
            MusicClientSettings(musicBaseUrl = server.url("/").toString().trimEnd('/')),
        )

        val info = fetcher.fetch("SAPISID=cookie")

        assertEquals("visitor-1", info.visitorData)
        assertEquals("brand||user", info.dataSyncId)
        val request = server.takeRequest()
        assertEquals("SAPISID=cookie", request.getHeader("Cookie"))
        assertTrue(!info.toString().contains("brand"))
    }
}
