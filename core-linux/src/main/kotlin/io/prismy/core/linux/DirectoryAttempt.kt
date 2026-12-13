package io.prismy.core.linux

import java.nio.file.Path

internal sealed interface DirectoryAttempt {
    data class Picked(val path: Path) : DirectoryAttempt

    data object Cancelled : DirectoryAttempt

    data object Unavailable : DirectoryAttempt
}

internal fun interface PortalDirectoryChooser {
    suspend fun pick(title: String, initialDirectory: Path?): DirectoryAttempt
}
