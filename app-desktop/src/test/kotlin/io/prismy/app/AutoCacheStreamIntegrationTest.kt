package io.prismy.app

import io.prismy.core.audio.DefaultLocalStreamServer
import io.prismy.core.audio.GooglevideoStreamInterceptor
import io.prismy.core.music.AudioQuality
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamResolver
import io.prismy.core.music.StreamSource
import io.prismy.core.storage.DefaultCacheManager
import io.prismy.core.storage.SqliteDatabase
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutoCacheStreamIntegrationTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun `completed stream moves into audio and survives a cache restart`() {
        val upstream = MockWebServer()
        val payload = ByteArray(100) { it.toByte() }
        upstream.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(payload)))
        upstream.start()
        try {
            val cacheRoot = root.resolve("cache")
            val dbPath = root.resolve("library.sqlite")
            var database = SqliteDatabase.open(dbPath).also { it.migrate() }
            var manager = DefaultCacheManager(database, { cacheRoot }, { Long.MAX_VALUE }, Clock.fixed(Instant.parse("2026-12-14T12:00:00Z"), ZoneOffset.UTC))
            val client = OkHttpClient.Builder()
                .addInterceptor(GooglevideoStreamInterceptor(hostSuffix = "localhost"))
                .build()
            val resolver = object : StreamResolver {
                override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream = ResolvedStream(
                    videoId = "auto1",
                    url = upstream.url("/videoplayback?clen=100&c=VISIONOS").toString(),
                    expiresAt = Instant.now().plusSeconds(3600),
                    mimeType = "audio/webm",
                    codec = "opus",
                    bitrateKbps = 128,
                    contentLengthBytes = 100,
                    itag = 251,
                    source = StreamSource.INNERTUBE_VISIONOS,
                )
            }
            val adapter = CacheManagerStreamCacheAdapter(manager, { cacheRoot }, { true })
            val server = DefaultLocalStreamServer(client, resolver, cacheRoot.resolve("tmp"), adapter)
            val port = runBlockingTest { server.start() }
            try {
                val url = server.urlFor("auto1", "webm")
                val response = java.net.http.HttpClient.newHttpClient().send(
                    java.net.http.HttpRequest.newBuilder(java.net.URI(url)).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofByteArray(),
                )
                assertEquals(200, response.statusCode())
                assertEquals(payload.toList(), response.body().toList())
                waitFor { runBlockingTest { manager.autoCache().any { it.videoId == "auto1" } } }
                val entry = runBlockingTest { assertNotNull(manager.autoCache().firstOrNull { it.videoId == "auto1" }) }
                assertTrue(Files.isRegularFile(cacheRoot.resolve(entry.audioRelativePath)))
                server.releaseCompletedParts()
                assertFalse(Files.exists(cacheRoot.resolve("tmp/auto1.part")))
            } finally {
                runBlockingTest { server.stop() }
                database.close()
            }
            // A new process/manager instance must find the persisted auto-cache row.
            database = SqliteDatabase.open(dbPath).also { it.migrate() }
            manager = DefaultCacheManager(database, { cacheRoot }, { Long.MAX_VALUE }, Clock.systemUTC())
            try {
                assertTrue(runBlockingTest { manager.autoCache().any { it.videoId == "auto1" } })
            } finally {
                database.close()
            }
        } finally {
            upstream.shutdown()
        }
    }

    private fun <T> runBlockingTest(block: suspend () -> T): T = kotlinx.coroutines.runBlocking { block() }

    private fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(condition(), "condition not met within ${timeoutMs}ms")
    }
}
