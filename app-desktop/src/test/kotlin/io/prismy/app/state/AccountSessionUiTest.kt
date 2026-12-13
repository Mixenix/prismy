package io.prismy.app.state

import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleCookie
import io.prismy.core.music.auth.GoogleCookieSession
import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.storage.GoogleAccountStore
import io.prismy.core.vpn.Location
import io.prismy.core.vpn.LocationPayload
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AccountSessionUiTest {
    @TempDir
    lateinit var directory: Path

    private fun session() = GoogleCookieSession(
        cookies = listOf(GoogleCookie("SAPISID", "secret-sapisid-value")),
        authUser = 0,
        visitorData = "visitor-value",
        dataSyncId = "brand-value||user-value",
    )

    @Test
    fun `import, redacted status and logout round-trip`() = runTest {
        val store = GoogleAccountStore(EncryptedSecretStore(directory))
        store.initialize()
        assertEquals(GoogleAccountStatus.Anonymous, store.status())

        store.importCookies(session(), "Listener")
        assertEquals(GoogleAccountStatus.Authenticated("Listener"), store.status())
        assertNotNull(store.authHeaders())
        assertFalse(store.toString().contains("secret-sapisid-value"))
        assertFalse(store.status().toString().contains("brand-value"))

        store.clear()
        assertEquals(GoogleAccountStatus.Anonymous, store.status())
        assertTrue(store.authHeaders() == null)
    }

    @Test
    fun `location redacts proxy credentials`() {
        val location = Location(
            id = "loc",
            remarks = "Node",
            payload = LocationPayload.ProxyUri("vless://secret-uuid@host:443"),
        )
        assertFalse(location.toString().contains("secret-uuid"))
        assertTrue(location.toString().contains("Node"))
    }
}
