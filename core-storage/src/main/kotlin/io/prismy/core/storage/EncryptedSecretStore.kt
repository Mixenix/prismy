package io.prismy.core.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * File-backed [SecretStore] that encrypts every value with AES-256-GCM.
 *
 * The 32-byte master key lives in `master.key` (owner read/write only) and the encrypted records
 * in `secrets.bin` (owner read/write only); the containing directory is created with owner-only
 * permissions. Every value gets a fresh 12-byte IV and both files are published through an atomic
 * temporary file rename. Secret ids are universal, e.g. `happ.subscription` or `youtube.cookies`.
 *
 * Messages of [StorageError.SecretStoreFailure] never contain secret values. [toString] is
 * redacted so the store can be logged safely.
 */
class EncryptedSecretStore(dataDir: Path) : SecretStore {

    private val root: Path = dataDir.toAbsolutePath().normalize()
    private val masterKeyFile: Path = root.resolve(MASTER_KEY_FILE)
    private val secretsFile: Path = root.resolve(SECRETS_FILE)
    private val mutex = Mutex()
    private val random = SecureRandom()
    private var cachedMasterKey: ByteArray? = null

    override suspend fun put(secretId: String, value: ByteArray) {
        require(secretId.isNotBlank()) { "secret id must not be blank" }
        require(secretId.toByteArray(StandardCharsets.UTF_8).size <= MAX_ID_BYTES) {
            "secret id is too long"
        }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val entries = readSealedEntries().toMutableMap()
                if (entries.isNotEmpty()) verifyMasterKey(entries.values.first())
                entries[secretId] = seal(value)
                writeSealedEntries(entries)
            }
        }
    }

    override suspend fun get(secretId: String): ByteArray? = withContext(Dispatchers.IO) {
        mutex.withLock {
            readSealedEntries()[secretId]?.let { open(it) }
        }
    }

    override suspend fun delete(secretId: String) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val entries = readSealedEntries()
                if (!entries.containsKey(secretId)) return@withLock
                writeSealedEntries(entries - secretId)
            }
        }
    }

    override fun toString(): String = "EncryptedSecretStore(dataDir=$root, secrets=<redacted>)"

    private fun verifyMasterKey(sealed: SealedSecret) {
        open(sealed)
    }

    private fun seal(value: ByteArray): SealedSecret {
        if (value.size > MAX_VALUE_BYTES) {
            throw StorageError.SecretStoreFailure("secret value is too large")
        }
        val iv = ByteArray(IV_SIZE).also(random::nextBytes)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            SealedSecret(iv, cipher.doFinal(value))
        } catch (error: GeneralSecurityException) {
            throw StorageError.SecretStoreFailure("unable to encrypt the secret value", error)
        }
    }

    private fun open(sealed: SealedSecret): ByteArray {
        if (sealed.iv.size != IV_SIZE) {
            throw StorageError.SecretStoreFailure("secrets file is corrupted")
        }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, sealed.iv))
            cipher.doFinal(sealed.cipherText)
        } catch (error: GeneralSecurityException) {
            throw StorageError.SecretStoreFailure(
                "unable to decrypt the stored secret (wrong master key or corrupted data)",
                error,
            )
        } catch (error: IllegalArgumentException) {
            throw StorageError.SecretStoreFailure(
                "unable to decrypt the stored secret (wrong master key or corrupted data)",
                error,
            )
        }
    }

    private fun secretKey(): SecretKeySpec = SecretKeySpec(masterKey(), KEY_ALGORITHM)

    private fun masterKey(): ByteArray {
        cachedMasterKey?.let { return it }
        ensureDirectory()
        val key = if (Files.isRegularFile(masterKeyFile)) readMasterKey() else createMasterKey()
        cachedMasterKey = key
        return key
    }

    private fun ensureDirectory() {
        try {
            Files.createDirectories(root)
            restrictDirectoryToOwner(root)
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to create the secrets directory", error)
        }
    }

    private fun readMasterKey(): ByteArray {
        val key = try {
            Files.readAllBytes(masterKeyFile)
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to read the master key file", error)
        } catch (error: SecurityException) {
            throw StorageError.SecretStoreFailure("unable to read the master key file", error)
        }
        if (key.size != KEY_SIZE) {
            throw StorageError.SecretStoreFailure("master key file is invalid")
        }
        return key
    }

    private fun createMasterKey(): ByteArray {
        val key = ByteArray(KEY_SIZE).also(random::nextBytes)
        val temporary = try {
            Files.createTempFile(root, ".master-key-", ".tmp")
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to create the master key file", error)
        }
        try {
            Files.write(temporary, key)
            restrictFileToOwner(temporary)
            return try {
                Files.move(temporary, masterKeyFile)
                key
            } catch (_: FileAlreadyExistsException) {
                readMasterKey()
            }
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to create the master key file", error)
        } finally {
            quietly { Files.deleteIfExists(temporary) }
        }
    }

    private fun readSealedEntries(): Map<String, SealedSecret> {
        if (!Files.isRegularFile(secretsFile)) return emptyMap()
        val bytes = try {
            Files.readAllBytes(secretsFile)
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to read the secrets file", error)
        } catch (error: SecurityException) {
            throw StorageError.SecretStoreFailure("unable to read the secrets file", error)
        }
        if (bytes.isEmpty()) return emptyMap()
        return try {
            decode(bytes)
        } catch (error: StorageError.SecretStoreFailure) {
            throw error
        } catch (error: Exception) {
            throw StorageError.SecretStoreFailure("secrets file is corrupted", error)
        }
    }

    private fun writeSealedEntries(entries: Map<String, SealedSecret>) {
        val payload = encode(entries)
        ensureDirectory()
        val temporary = try {
            Files.createTempFile(root, ".secrets-", ".tmp")
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to write the secrets file", error)
        }
        try {
            Files.write(temporary, payload)
            restrictFileToOwner(temporary)
            try {
                Files.move(
                    temporary,
                    secretsFile,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, secretsFile, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: IOException) {
            throw StorageError.SecretStoreFailure("unable to write the secrets file", error)
        } finally {
            quietly { Files.deleteIfExists(temporary) }
        }
    }

    private fun encode(entries: Map<String, SealedSecret>): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.write(MAGIC)
            val sorted = entries.entries.sortedBy { it.key }
            output.writeInt(sorted.size)
            for ((id, sealed) in sorted) {
                val idBytes = id.toByteArray(StandardCharsets.UTF_8)
                output.writeInt(idBytes.size)
                output.write(idBytes)
                output.writeByte(sealed.iv.size)
                output.write(sealed.iv)
                output.writeInt(sealed.cipherText.size)
                output.write(sealed.cipherText)
            }
        }
        return buffer.toByteArray()
    }

    private fun decode(bytes: ByteArray): Map<String, SealedSecret> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(MAGIC.size)
        input.readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw corrupted()
        val count = input.readInt()
        if (count < 0 || count > MAX_ENTRIES) throw corrupted()
        val entries = LinkedHashMap<String, SealedSecret>(count)
        repeat(count) {
            val idLength = input.readInt()
            if (idLength <= 0 || idLength > MAX_ID_BYTES) throw corrupted()
            val idBytes = ByteArray(idLength)
            input.readFully(idBytes)
            val id = String(idBytes, StandardCharsets.UTF_8)
            val ivLength = input.readUnsignedByte()
            if (ivLength != IV_SIZE) throw corrupted()
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val cipherLength = input.readInt()
            if (cipherLength < TAG_SIZE || cipherLength > MAX_VALUE_BYTES + TAG_SIZE) throw corrupted()
            val cipherText = ByteArray(cipherLength)
            input.readFully(cipherText)
            entries[id] = SealedSecret(iv, cipherText)
        }
        if (input.read() != -1) throw corrupted()
        return entries
    }

    private fun corrupted(): Nothing = throw StorageError.SecretStoreFailure("secrets file is corrupted")

    private class SealedSecret(val iv: ByteArray, val cipherText: ByteArray)

    private companion object {
        const val MASTER_KEY_FILE = "master.key"
        const val SECRETS_FILE = "secrets.bin"
        const val KEY_ALGORITHM = "AES"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE = 32
        const val IV_SIZE = 12
        const val TAG_BITS = 128
        const val TAG_SIZE = 16
        const val MAX_ENTRIES = 10_000
        const val MAX_ID_BYTES = 1024
        const val MAX_VALUE_BYTES = 8 * 1024 * 1024
        val MAGIC = "PRMYSS01".toByteArray(StandardCharsets.US_ASCII)
    }
}
