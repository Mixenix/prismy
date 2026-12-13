package io.prismy.app.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Long-lived drafts for the import dialogs. State lives outside composition, so a
 * recomposition can never drop a pasted link/cookie or a file path.
 */
class ImportDrafts {
    private val mutableVpnLink = MutableStateFlow("")
    val vpnLink: StateFlow<String> = mutableVpnLink.asStateFlow()
    private val mutableCookies = MutableStateFlow("")
    val cookies: StateFlow<String> = mutableCookies.asStateFlow()
    private val mutableCookieFile = MutableStateFlow("")
    val cookieFile: StateFlow<String> = mutableCookieFile.asStateFlow()
    private val mutableVpnFile = MutableStateFlow("")
    val vpnFile: StateFlow<String> = mutableVpnFile.asStateFlow()

    fun setVpnLink(value: String) {
        mutableVpnLink.value = value
    }

    fun setCookies(value: String) {
        mutableCookies.value = value
    }

    fun setCookieFile(value: String) {
        mutableCookieFile.value = value
    }

    fun setVpnFile(value: String) {
        mutableVpnFile.value = value
    }

    fun clearVpn() {
        mutableVpnLink.value = ""
    }

    fun clearCookies() {
        mutableCookies.value = ""
    }

    fun clearVpnFile() {
        mutableVpnFile.value = ""
    }

    fun clearAllSensitive() {
        mutableVpnLink.value = ""
        mutableCookies.value = ""
    }
}
