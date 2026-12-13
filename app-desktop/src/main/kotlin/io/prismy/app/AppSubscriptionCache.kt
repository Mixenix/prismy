package io.prismy.app

import io.prismy.core.storage.SecretStore
import io.prismy.core.vpn.StoredSubscription
import io.prismy.core.vpn.SubscriptionCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Base64

/** Encrypted subscription cache backed by the same EncryptedSecretStore as account cookies. */
class AppSubscriptionCache(private val secrets: SecretStore) : SubscriptionCache {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun load(): StoredSubscription? = withContext(Dispatchers.IO) {
        val bytes = secrets.get(SECRET_ID) ?: return@withContext null
        runCatching {
            val payload = json.decodeFromString<Payload>(bytes.toString(Charsets.UTF_8))
            StoredSubscription(
                rawBody = Base64.getDecoder().decode(payload.rawBodyB64),
                fetchedAt = Instant.parse(payload.fetchedAt),
                headers = payload.headers,
                sourceUrl = payload.sourceUrl,
            )
        }.getOrNull()
    }

    override suspend fun save(stored: StoredSubscription) = withContext(Dispatchers.IO) {
        val payload = Payload(
            rawBodyB64 = Base64.getEncoder().encodeToString(stored.rawBody),
            fetchedAt = stored.fetchedAt.toString(),
            headers = stored.headers,
            sourceUrl = stored.sourceUrl,
        )
        secrets.put(SECRET_ID, json.encodeToString(payload).toByteArray(Charsets.UTF_8))
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        secrets.delete(SECRET_ID)
    }

    @Serializable
    private data class Payload(
        val rawBodyB64: String,
        val fetchedAt: String,
        val headers: Map<String, String> = emptyMap(),
        val sourceUrl: String? = null,
    )

    private companion object {
        const val SECRET_ID = "vpn.subscription"
    }
}
