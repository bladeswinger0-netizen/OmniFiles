package com.omnifiles.feature.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

/** One pass over the file computes every digest, so even large files are read only once. */
object Checksums {
    val ALGORITHMS = listOf("MD5", "SHA-1", "SHA-256", "SHA-512")

    suspend fun compute(
        input: InputStream,
        algos: List<String> = ALGORITHMS,
        onBytes: (Long) -> Unit = {},
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val digests = algos.associateWith { MessageDigest.getInstance(it) }
        val buf = ByteArray(128 * 1024)
        var total = 0L
        input.use { ins ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = ins.read(buf)
                if (n < 0) break
                digests.values.forEach { it.update(buf, 0, n) }
                total += n
                onBytes(total)
            }
        }
        digests.mapValues { (_, d) -> d.digest().joinToString("") { "%02x".format(it) } }
    }

    fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun matches(expected: String, actual: String) = normalize(expected).let { it.isNotEmpty() && it == normalize(actual) }

    /** Which algorithm a pasted hash belongs to, judged by its length. */
    fun identify(pasted: String): String? = when (normalize(pasted).length) {
        32 -> "MD5"; 40 -> "SHA-1"; 64 -> "SHA-256"; 128 -> "SHA-512"; else -> null
    }
}
