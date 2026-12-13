package io.prismy.core.music.auth

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Adds YouTube Music account headers to InnerTube calls and performs exactly one anonymous
 * retry after a 401. Secret values are never logged.
 */
class InnerTubeAuthInterceptor(
    private val provider: GoogleAuthProvider,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!requiresAuth(original)) return chain.proceed(original)
        val headers = provider.authHeaders() ?: return chain.proceed(original)
        val authorized = original.newBuilder()
            .header("Cookie", headers.cookie)
            .header("Authorization", headers.authorization)
            .header("X-Goog-AuthUser", headers.authUser.toString())
            .apply {
                headers.visitorData?.let { header("X-Goog-Visitor-Id", it) }
                headers.pageId?.let { header("X-Goog-PageId", it) }
            }
            .build()
        val response = chain.proceed(authorized)
        if (response.code == 401) {
            response.close()
            provider.markSessionExpired()
            return chain.proceed(original)
        }
        return response
    }

    private fun requiresAuth(request: Request): Boolean {
        val host = request.url.host.lowercase()
        if (host == "music.youtube.com") return true
        if (host.endsWith(".youtube.com") && request.url.encodedPath.contains("/youtubei/v1/player")) {
            return true
        }
        return false
    }
}
