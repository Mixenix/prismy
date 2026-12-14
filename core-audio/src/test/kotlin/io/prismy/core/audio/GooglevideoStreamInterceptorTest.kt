package io.prismy.core.audio

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.io.ByteArrayOutputStream

class GooglevideoStreamInterceptorTest {
    @Test
    fun `ranged googlevideo GET becomes ranged POST with rn and identity encoding`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("abcdef"))
        server.start()
        try {
            val client = OkHttpClient.Builder().addInterceptor(GooglevideoStreamInterceptor(hostSuffix = "localhost")).build()
            val url = server.url("/videoplayback?clen=100&c=VISIONOS&itag=251")
            val response = client.newCall(
                Request.Builder().url(url).header("Range", "bytes=10-15").header("Accept-Encoding", "gzip").build(),
            ).execute()
            assertEquals(206, response.code)
            val recorded = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("POST", recorded.method)
            assertEquals("10-15", recorded.requestUrl?.queryParameter("range"))
            assertNotNull(recorded.requestUrl?.queryParameter("rn"))
            assertEquals("identity", recorded.getHeader("Accept-Encoding"))
            assertTrue(recorded.getHeader("User-Agent")!!.contains("visionOS", ignoreCase = true))
            assertEquals(listOf<Byte>(0x78, 0), recorded.body.readByteArray().toList())
            response.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `long stream is stitched from one mebibyte chunks with prefetch`() {
        val server = MockWebServer()
        val chunk = ByteArray(1_048_576) { (it % 251).toByte() }
        repeat(2) { server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(chunk))) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(ByteArray(100_000))))
        server.start()
        try {
            val chunkClient = OkHttpClient.Builder().build()
            val client = OkHttpClient.Builder().addInterceptor(
                GooglevideoStreamInterceptor(hostSuffix = "localhost", chunkClient = chunkClient),
            ).build()
            val total = 2_197_152L
            val response = client.newCall(
                Request.Builder().url(server.url("/videoplayback?clen=$total&c=VISIONOS")).build(),
            ).execute()
            assertEquals(206, response.code)
            val out = ByteArrayOutputStream()
            response.body.byteStream().use { it.copyTo(out) }
            assertEquals(total, out.size().toLong())
            val ranges = (0 until 3).map {
                server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.queryParameter("range")
            }
            assertEquals("0-1048575", ranges[0])
            assertEquals("1048576-2097151", ranges[1])
            assertEquals("2097152-2197151", ranges[2])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `range starting at content length returns 416 without network call`() {
        val client = OkHttpClient.Builder().addInterceptor(GooglevideoStreamInterceptor()).build()
        val response = client.newCall(
            Request.Builder()
                .url("https://rr1.googlevideo.com/videoplayback?clen=100&c=VISIONOS")
                .header("Range", "bytes=100-")
                .build(),
        ).execute()
        assertEquals(416, response.code)
        assertEquals("bytes */100", response.header("Content-Range"))
        response.close()
    }
}
