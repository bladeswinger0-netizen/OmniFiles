package com.omnifiles.core.jobs

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps passwords out of WorkManager's on-disk database: only an opaque token travels in the work input,
 * the secret itself lives here, in memory, and is wiped as soon as the job has used it.
 */
internal object JobSecrets {
    private val vault = ConcurrentHashMap<String, CharArray>()

    fun put(secret: CharArray): String = UUID.randomUUID().toString().also { vault[it] = secret }

    /** Single use: removes the secret from the vault. */
    fun take(token: String): CharArray? = vault.remove(token)

    fun discard(token: String) { vault.remove(token)?.fill('\u0000') }
}
