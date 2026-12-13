package io.prismy.core.storage

sealed class StorageError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class CacheRootUnavailable(val path: String, cause: Throwable? = null) :
        StorageError("Cache directory is unavailable: $path", cause)

    class CacheRootNotWritable(val path: String) :
        StorageError("Cache directory is not writable: $path")

    class MigrationFailed(val reason: String, cause: Throwable? = null) :
        StorageError("Cache migration failed: $reason", cause)

    class DatabaseFailure(val reason: String, cause: Throwable? = null) :
        StorageError("Local database failure: $reason", cause)

    class SecretStoreFailure(val reason: String, cause: Throwable? = null) :
        StorageError("Encrypted secret store failure: $reason", cause)
}
