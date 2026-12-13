package io.prismy.core.storage

import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleCookie
import io.prismy.core.music.auth.GoogleCookieSession
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleAccountStoreTest {
    @TempDir
    lateinit var directory: Path

    private fun session() = GoogleCookieSession(
        cookies = listOf(
            GoogleCookie("SAPISID", "sapisid-secret"),
            GoogleCookie("SID", "sid-secret"),
        ),
        authUser = 1,
        visitorData = "visitor-1",
        dataSyncId = "brand||user",
    )

    @Test
    fun `round-trips an encrypted session with redacted state`() = runTest {
        val secrets = EncryptedSecretStore(directory)
        val store = GoogleAccountStore(secrets)
        store.initialize()
        assertEquals(GoogleAccountStatus.Anonymous, store.status())

        store.importCookies(session(), "Amir")

        assertEquals(GoogleAccountStatus.Authenticated("Amir"), store.status())
        val headers = assertNotNull(store.authHeaders())
        assertTrue(headers.cookie.contains("SAPISID=sapisid-secret"))
        assertTrue(headers.authorization.startsWith("SAPISIDHASH "))
        assertEquals(1, headers.authUser)
        assertEquals("visitor-1", headers.visitorData)
        assertEquals("brand", headers.pageId)
        assertFalse(store.toString().contains("sapisid-secret"))

        val reloaded = GoogleAccountStore(secrets)
        reloaded.initialize()
        assertEquals(GoogleAccountStatus.Authenticated("Amir"), reloaded.status())
        assertNotNull(reloaded.cookieHeader())
    }

    @Test
    fun `mark expired falls back to anonymous headers until re-import`() = runTest {
        val store = GoogleAccountStore(EncryptedSecretStore(directory))
        store.initialize()
        store.importCookies(session())

        store.markSessionExpired()

        assertTrue(store.status() is GoogleAccountStatus.SessionExpired)
        assertNull(store.authHeaders())
        assertNull(store.cookieHeader())
    }

    @Test
    fun `clear removes the stored session`() = runTest {
        val secrets = EncryptedSecretStore(directory)
        val store = GoogleAccountStore(secrets)
        store.initialize()
        store.importCookies(session())

        store.clear()

        assertEquals(GoogleAccountStatus.Anonymous, store.status())
        val reloaded = GoogleAccountStore(secrets)
        reloaded.initialize()
        assertEquals(GoogleAccountStatus.Anonymous, reloaded.status())
    }
}
