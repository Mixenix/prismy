package io.prismy.app.state

import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleCookieSession
import io.prismy.core.storage.GoogleAccountStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dialog/session UI state. Opening or closing the account sheet must never mutate the stored
 * session; logout is an explicit user action only.
 */
class AccountSessionController(
    private val store: GoogleAccountStore,
) {
    private val mutableStatus = MutableStateFlow(store.status())
    val status: StateFlow<GoogleAccountStatus> = mutableStatus.asStateFlow()

    private val mutableDialogOpen = MutableStateFlow(false)
    val dialogOpen: StateFlow<Boolean> = mutableDialogOpen.asStateFlow()

    fun openDialog() {
        mutableDialogOpen.value = true
    }

    fun closeDialog() {
        mutableDialogOpen.value = false
    }

    fun refresh() {
        mutableStatus.value = store.status()
    }

    suspend fun importCookies(session: GoogleCookieSession, accountName: String? = null) {
        store.importCookies(session, accountName)
        refresh()
    }

    suspend fun logout() {
        store.clear()
        refresh()
    }
}
