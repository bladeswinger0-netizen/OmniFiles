package com.omnifiles.core.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.StreamingAead
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class VaultEntry(val id: String, val name: String, val mime: String?, val size: Long, val addedAt: Long)

/**
 * Encrypted file store.
 * - Every file is encrypted in a stream (AES-256-GCM in segments, so big videos never sit in memory) with its id
 *   as associated data: a ciphertext can't be swapped under another entry, and any tampering is detected.
 * - File names, types and sizes live in an encrypted index, so the folder reveals nothing but random ids and sizes.
 * - The primitives come from the caller (Android: keys wrapped by the Keystore; tests: in-memory keys).
 */
class Vault(
    private val dir: File,
    private val streaming: StreamingAead,
    private val aead: Aead,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val indexFile get() = File(dir, "index.bin")

    init { dir.mkdirs() }

    fun list(): List<VaultEntry> = synchronized(lock) { readIndex() }.sortedByDescending { it.addedAt }

    /** Encrypts [input] into the vault. The (slow) encryption runs outside the lock; only the index update is serialised. */
    fun add(name: String, mime: String?, input: InputStream): VaultEntry {
        val id = UUID.randomUUID().toString()
        val target = File(dir, "$id.bin")
        var size = 0L
        try {
            FileOutputStream(target).use { out ->
                streaming.newEncryptingStream(out, id.toByteArray()).use { enc ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        enc.write(buf, 0, n); size += n
                    }
                }
            }
            val entry = VaultEntry(id, name, mime, size, clock())
            synchronized(lock) { writeIndex(readIndex() + entry) }
            return entry
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    /** A decrypting stream. Reading throws if the stored data was altered. */
    fun open(e: VaultEntry): InputStream =
        streaming.newDecryptingStream(FileInputStream(File(dir, "${e.id}.bin")), e.id.toByteArray())

    fun export(e: VaultEntry, out: OutputStream) { open(e).use { it.copyTo(out) } }

    /** Decrypts everything and checks the length: used before an original is deleted. */
    fun verify(e: VaultEntry): Boolean = try {
        var total = 0L
        open(e).use { ins -> val b = ByteArray(64 * 1024); while (true) { val n = ins.read(b); if (n < 0) break; total += n } }
        total == e.size
    } catch (_: Exception) { false }

    fun delete(e: VaultEntry) {
        synchronized(lock) {
            File(dir, "${e.id}.bin").delete()
            writeIndex(readIndex().filterNot { it.id == e.id })
        }
    }

    // ---------------------------------------------------------------- index

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    private fun readIndex(): List<VaultEntry> {
        if (!indexFile.isFile) return emptyList()
        // A damaged index is reported, never silently reset: that would orphan every encrypted file.
        val text = aead.decrypt(indexFile.readBytes(), INDEX_AD).decodeToString()
        return text.lines().filter { it.isNotBlank() }.map { line ->
            val p = line.split('\t')
            if (p.size != 5) throw IOException("The vault index is damaged")
            VaultEntry(dec(p[0]), dec(p[1]), dec(p[2]).ifEmpty { null }, p[3].toLong(), p[4].toLong())
        }
    }

    private fun writeIndex(entries: List<VaultEntry>) {
        val text = entries.joinToString("") { "${enc(it.id)}\t${enc(it.name)}\t${enc(it.mime.orEmpty())}\t${it.size}\t${it.addedAt}\n" }
        val tmp = File(dir, "index.bin.tmp")
        tmp.writeBytes(aead.encrypt(text.toByteArray(), INDEX_AD))
        Files.move(tmp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        val INDEX_AD = "omnifiles-vault-index-v1".toByteArray()
    }
}
