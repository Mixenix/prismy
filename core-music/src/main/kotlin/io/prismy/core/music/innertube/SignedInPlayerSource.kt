package io.prismy.core.music.innertube

import io.prismy.core.music.AudioQuality
import io.prismy.core.music.InnerTubeStreamSource
import io.prismy.core.music.ResolvedStream
import io.prismy.core.music.StreamSource
import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.music.auth.GoogleAuthProvider
import java.time.Clock

/**
 * Signed-in player clients from the reference app, in its order (Samsung TV, embedded web,
 * old TV, TV, web). Only plain, non-ciphered links are accepted here; anything needing the
 * player JS falls through to the next source.
 */
class SignedInPlayerSource(
    private val http: InnerTubeHttp,
    private val authProvider: GoogleAuthProvider?,
    private val clock: Clock = Clock.systemUTC(),
) : InnerTubeStreamSource {
    override suspend fun resolve(videoId: String, quality: AudioQuality): ResolvedStream? {
        if (authProvider?.status() !is GoogleAccountStatus.Authenticated) return null
        for (profile in ClientProfiles.signedInOrder()) {
            val root = runCatching { http.player(videoId, profile) }.getOrNull() ?: continue
            if (InnerTubeFormats.status(root) != "OK") continue
            if (InnerTubeFormats.needsSignatureWork(root)) continue
            return InnerTubeFormats.parse(root, videoId, quality, StreamSource.INNERTUBE_ACCOUNT, clock)
                ?: continue
        }
        return null
    }
}
