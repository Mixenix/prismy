package io.prismy.app

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.UnixDomainSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import io.prismy.core.audio.DefaultLocalStreamServer
import io.prismy.core.music.StreamResolver
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.sql.DriverManager
import javax.crypto.Cipher

/** Headless probe used by scripts/verify-runtime.sh against the packaged jlink runtime. */
object RuntimeProbe {
    fun verify() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health") { exchange -> exchange.sendResponseHeaders(204, -1) }
        server.start()
        val port = server.address.port
        server.stop(0)
        check(port > 0) { "httpserver did not bind" }

        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use { it.execute("select 1") }
        }
        Cipher.getInstance("ChaCha20-Poly1305")
        Cipher.getInstance("AES/GCM/NoPadding")
        UnixDomainSocketAddress.of(Path.of("/tmp/prismy-runtime-verifier.sock"))
        Class.forName("io.prismy.core.audio.DefaultLocalStreamServer")
        runBlocking {
            val probeServer = DefaultLocalStreamServer(
                client = OkHttpClient(),
                resolver = object : StreamResolver {
                    override suspend fun resolve(videoId: String, quality: io.prismy.core.music.AudioQuality) =
                        throw IllegalStateException("probe")
                },
                workingDirectory = Files.createTempDirectory("prismy-runtime-probe"),
            )
            val probePort = probeServer.start()
            check(probePort > 0) { "local stream server did not bind" }
            probeServer.stop()
        }
        Files.deleteIfExists(Path.of("/tmp/prismy-runtime-verifier.sock"))
        println("JLINK_RUNTIME_OK httpserver=$port sqlite=true crypto=true unixsocket=true streamServer=true")
    }
}
