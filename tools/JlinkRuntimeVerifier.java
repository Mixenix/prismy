import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Security;
import java.sql.DriverManager;
import javax.crypto.Cipher;

/** Runs inside the packaged jlink runtime; proves modules needed by the shipping app exist. */
public final class JlinkRuntimeVerifier {
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", exchange -> exchange.sendResponseHeaders(204, -1));
        server.start();
        int port = server.getAddress().getPort();
        if (port <= 0) throw new IllegalStateException("httpserver did not bind");
        server.stop(0);

        Class.forName("org.sqlite.JDBC");
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (var statement = connection.createStatement()) {
                statement.execute("select 1");
            }
        }

        Cipher.getInstance("ChaCha20-Poly1305");
        Cipher.getInstance("AES/GCM/NoPadding");
        UnixDomainSocketAddress.of(Path.of("/tmp/prismy-runtime-verifier.sock"));
        Class.forName("io.prismy.core.audio.DefaultLocalStreamServer");

        Path socket = Path.of("/tmp/prismy-runtime-verifier.sock");
        Files.deleteIfExists(socket);
        System.out.println("JLINK_RUNTIME_OK httpserver=" + port + " sqlite=true crypto=true unixsocket=true serverClass=true");
    }
}
