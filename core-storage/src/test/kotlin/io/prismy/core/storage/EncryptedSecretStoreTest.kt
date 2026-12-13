package io.prismy.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedSecretStoreTest {

    @TempDir
    lateinit var tempDir: Path

    private fun dataDirectory(): Path = tempDir.resolve("data")

    @Test
    fun `round trips binary secrets`() = runTest {
        val store = EncryptedSecretStore(dataDirectory())
        val secret = byteArrayOf(0, 1, 2, 3, -1, 42)

        store.put("happ.subscription", secret)

        assertEquals(secret.toList(), store.get("happ.subscription")?.toList())
    }

    @Test
    fun `returns null for a missing secret`() = runTest {
        val store = EncryptedSecretStore(dataDirectory())

        assertNull(store.get("missing"))
    }

    @Test
    fun `overwrites and deletes secrets`() = runTest {
        val store = EncryptedSecretStore(dataDirectory())
        store.put("youtube.cookies", byteArrayOf(1))

        store.put("youtube.cookies", byteArrayOf(2, 3))
        store.delete("youtube.cookies")

        assertNull(store.get("youtube.cookies"))
        store.delete("youtube.cookies")
    }

    @Test
    fun `persists encrypted secrets across store instances`() = runTest {
        val directory = dataDirectory()
        EncryptedSecretStore(directory).put("happ.subscription", "payload".toByteArray())

        val reopened = EncryptedSecretStore(directory)

        assertEquals("payload", reopened.get("happ.subscription")?.decodeToString())
    }

    @Test
    fun `wrong master key reports a failure without leaking the secret`() = runTest {
        val directory = dataDirectory()
        val secretText = "synthetic-secret-value"
        val store = EncryptedSecretStore(directory)
        store.put("happ.subscription", secretText.toByteArray())
        val keyFile = directory.resolve("master.key")
        Files.write(
            keyFile,
            ByteArray(32) { (it + 1).toByte() },
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )

        val reopened = EncryptedSecretStore(directory)
        val error = assertFailsWith<StorageError.SecretStoreFailure> {
            reopened.get("happ.subscription")
        }

        assertFalse(error.message.orEmpty().contains(secretText))
    }

    @Test
    fun `put with a wrong master key does not overwrite existing secrets`() = runTest {
        val directory = dataDirectory()
        val store = EncryptedSecretStore(directory)
        store.put("happ.subscription", byteArrayOf(1, 2, 3))
        Files.write(
            directory.resolve("master.key"),
            ByteArray(32) { (it + 5).toByte() },
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )

        assertFailsWith<StorageError.SecretStoreFailure> {
            EncryptedSecretStore(directory).put("youtube.cookies", byteArrayOf(9))
        }

        assertFalse(Files.readAllBytes(directory.resolve("secrets.bin")).isEmpty())
    }

    @Test
    fun `corrupted secrets file reports a failure without leaking the secret`() = runTest {
        val directory = dataDirectory()
        val secretText = "synthetic-secret-value"
        val store = EncryptedSecretStore(directory)
        store.put("happ.subscription", secretText.toByteArray())
        Files.write(
            directory.resolve("secrets.bin"),
            byteArrayOf(1, 2, 3, 4),
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )

        val error = assertFailsWith<StorageError.SecretStoreFailure> {
            EncryptedSecretStore(directory).get("happ.subscription")
        }

        assertFalse(error.message.orEmpty().contains(secretText))
    }

    @Test
    fun `invalid master key size reports a failure`() = runTest {
        val directory = dataDirectory()
        val store = EncryptedSecretStore(directory)
        store.put("happ.subscription", byteArrayOf(7))
        Files.write(
            directory.resolve("master.key"),
            ByteArray(16),
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )

        assertFailsWith<StorageError.SecretStoreFailure> {
            EncryptedSecretStore(directory).get("happ.subscription")
        }
    }

    @Test
    fun `unusable data directory reports a failure`() = runTest {
        val blocked = tempDir.resolve("blocked")
        Files.write(blocked, byteArrayOf(1))

        assertFailsWith<StorageError.SecretStoreFailure> {
            EncryptedSecretStore(blocked).put("happ.subscription", byteArrayOf(1))
        }
    }

    @Test
    fun `redacts secrets from toString`() = runTest {
        val store = EncryptedSecretStore(dataDirectory())
        val secretText = "synthetic-secret-value"
        store.put("happ.subscription", secretText.toByteArray())

        val rendered = store.toString()

        assertFalse(rendered.contains(secretText))
        assertTrue(rendered.contains("redacted", ignoreCase = true))
    }

    @Test
    fun `creates data directory and stores files owner-only`() = runTest {
        val directory = tempDir.resolve("nested/data")
        val store = EncryptedSecretStore(directory)
        store.put("happ.subscription", byteArrayOf(1))

        assertTrue(Files.isDirectory(directory))
        assertTrue(Files.isRegularFile(directory.resolve("master.key")))
        assertTrue(Files.isRegularFile(directory.resolve("secrets.bin")))
        if (POSIX_TEST_SUPPORTED) {
            assertEquals(
                "rw-------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve("master.key"))),
            )
            assertEquals(
                "rw-------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve("secrets.bin"))),
            )
            assertEquals(
                "rwx------",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(directory)),
            )
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    fun `tightens permissions of a pre-existing data directory`() = runTest {
        if (!POSIX_TEST_SUPPORTED) return@runTest
        val directory = dataDirectory()
        Files.createDirectories(directory)
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"))

        EncryptedSecretStore(directory).put("happ.subscription", byteArrayOf(1))

        assertEquals(
            "rwx------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(directory)),
        )
    }
}
