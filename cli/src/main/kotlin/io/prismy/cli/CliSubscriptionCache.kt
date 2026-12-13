package io.prismy.cli

import io.prismy.core.vpn.StoredSubscription
import io.prismy.core.vpn.SubscriptionCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Minimal encrypted subscription cache for the CLI (M1). The M3 application replaces this
 * with the generic EncryptedSecretStore + CacheManager adapter; the on-disk payload is
 * AES-256-GCM encrypted and all files are `0600`.
 */
class CliSubscriptionCache(private val directory: Path) : SubscriptionCache {

    private val json = Json { ignoreUnknownKeys = true }
    private val keyFile: Path = directory.resolve(KEY_FILE)
    private val payloadFile: Path = directory.resolve(PAYLOAD_FILE)

    override suspend fun load(): StoredSubscription? = withContext(Dispatchers.IO) {
        if (!Files.isRegularFile(payloadFile)) return@withContext null
        runCatching {
            val key = readOrCreateMasterKey()
            val encrypted = Files.readAllBytes(payloadFile)
            require(encrypted.size > IV_SIZE + TAG_SIZE)
            val nonce = encrypted.copyOfRange(0, IV_SIZE)
            val cipherText = encrypted.copyOfRange(IV_SIZE, encrypted.size)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            }
            val plain = cipher.doFinal(cipherText)
            val payload = json.decodeFromString<CachedPayload>(String(plain, Charsets.UTF_8))
            StoredSubscription(
                rawBody = Base64.getDecoder().decode(payload.rawBodyB64),
                fetchedAt = Instant.parse(payload.fetchedAt),
                headers = payload.headers,
                sourceUrl = payload.sourceUrl,
            )
        }.getOrNull()
    }

    override suspend fun save(stored: StoredSubscription) = withContext(Dispatchers.IO) {
        Files.createDirectories(directory)
        setOwnerOnly(directory, executable = true)
        val key = readOrCreateMasterKey()
        val payload = CachedPayload(
            rawBodyB64 = Base64.getEncoder().encodeToString(stored.rawBody),
            fetchedAt = stored.fetchedAt.toString(),
            headers = stored.headers,
            sourceUrl = stored.sourceUrl,
        )
        val nonce = ByteArray(IV_SIZE).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }
        val encrypted = nonce + cipher.doFinal(json.encodeToString(payload).toByteArray())
        val temporary = Files.createTempFile(directory, "subscription-", ".tmp")
        Files.write(temporary, encrypted)
        setOwnerOnly(temporary, executable = false)
        Files.move(
            temporary,
            payloadFile,
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        setOwnerOnly(payloadFile, executable = false)
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            Files.deleteIfExists(payloadFile)
            Unit
        }
    }

    private fun readOrCreateMasterKey(): ByteArray {
        if (Files.isRegularFile(keyFile)) {
            val key = Files.readAllBytes(keyFile)
            require(key.size == KEY_SIZE) { "corrupted CLI master key" }
            return key
        }
        Files.createDirectories(directory)
        setOwnerOnly(directory, executable = true)
        val key = ByteArray(KEY_SIZE).also { SecureRandom().nextBytes(it) }
        val temporary = Files.createTempFile(directory, "subscription-key-", ".tmp")
        Files.write(temporary, key)
        setOwnerOnly(temporary, executable = false)
        Files.move(
            temporary,
            keyFile,
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        setOwnerOnly(keyFile, executable = false)
        return key
    }

    private fun setOwnerOnly(path: Path, executable: Boolean) {
        val permissions = buildSet {
            add(PosixFilePermission.OWNER_READ)
            add(PosixFilePermission.OWNER_WRITE)
            if (executable) add(PosixFilePermission.OWNER_EXECUTE)
        }
        try {
            Files.setPosixFilePermissions(path, permissions)
        } catch (_: UnsupportedOperationException) {
            // non-POSIX filesystem; the CLI still works, permissions are best effort
        }
    }

    @Serializable
    private data class CachedPayload(
        val rawBodyB64: String,
        val fetchedAt: String,
        val headers: Map<String, String> = emptyMap(),
        val sourceUrl: String? = null,
    )

    private companion object {
        const val KEY_FILE = "subscription.key"
        const val PAYLOAD_FILE = "subscription.bin"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE = 32
        const val IV_SIZE = 12
        const val TAG_BITS = 128
        const val TAG_SIZE = 16
    }
}
