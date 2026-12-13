package io.prismy.app.state

import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleCookie
import io.prismy.core.music.auth.GoogleCookieSession
import io.prismy.core.storage.EncryptedSecretStore
import io.prismy.core.storage.GoogleAccountStore
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AccountDialogSessionTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `opening and closing the account dialog preserves an authenticated session`() = runTest {
        val store = GoogleAccountStore(EncryptedSecretStore(directory))
        store.initialize()
        val controller = AccountSessionController(store)
        controller.importCookies(
            GoogleCookieSession(listOf(GoogleCookie("SAPISID", "secret-sapisid-value"))),
            "Listener",
        )
        assertEquals(GoogleAccountStatus.Authenticated("Listener"), controller.status.value)

        controller.openDialog()
        controller.closeDialog()
        controller.openDialog()
        controller.closeDialog()

        assertEquals(GoogleAccountStatus.Authenticated("Listener"), controller.status.value)
        assertEquals(GoogleAccountStatus.Authenticated("Listener"), store.status())
    }
}
