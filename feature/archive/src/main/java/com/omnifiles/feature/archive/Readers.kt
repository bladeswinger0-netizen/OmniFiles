package com.omnifiles.feature.archive

import com.github.junrar.Archive
import com.omnifiles.core.fs.ArchivePasswordException
import com.omnifiles.core.fs.UnsupportedOperation
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import net.lingala.zip4j.ZipFile as Zip4jFile
import net.lingala.zip4j.exception.ZipException as Zip4jException

internal interface ArchiveReader : Closeable {
    val entries: List<EntryInfo>
    /** Blocking. Caller must run on an IO dispatcher. */
    fun open(path: String): InputStream
}

/** Cleans an entry name. Returns null for unsafe names (zip-slip "..") so they are never exposed. */
internal fun normalizeEntryName(raw: String): String? {
    val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.any { it == ".." } || parts.isEmpty()) return null
    return parts.joinToString("/")
}

/** Reads up to [limit] bytes: enough to prove a password is right without extracting everything. */
private fun probe(input: InputStream, limit: Int = 1 shl 20) {
    val buf = ByteArray(8192)
    var left = limit
    while (left > 0) {
        val n = input.read(buf, 0, minOf(buf.size, left))
        if (n < 0) break
        left -= n
    }
}

internal object ArchiveReaders {
    private val ZIP = listOf(".zip", ".apk", ".jar", ".cbz")
    private val TAR = listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tar.xz", ".txz")

    fun supports(name: String): Boolean {
        val n = name.lowercase()
        return (ZIP + TAR + listOf(".7z", ".rar")).any { n.endsWith(it) }
    }

    /** Throws [ArchivePasswordException] when the archive is encrypted and [password] is missing or wrong. */
    fun open(file: File, name: String, password: String? = null): ArchiveReader {
        val n = name.lowercase()
        return when {
            ZIP.any { n.endsWith(it) } -> openZip(file, password)
            n.endsWith(".7z") -> SevenZReader(file, password)
            n.endsWith(".rar") -> RarReader(file, password)
            TAR.any { n.endsWith(it) } -> TarReader(file, n)
            else -> throw UnsupportedOperation("Unsupported archive: $name")
        }
    }

    private fun openZip(file: File, password: String?): ArchiveReader {
        @Suppress("DEPRECATION")
        val plain = ZipFile(file)
        val encrypted = plain.entries.toList().any { it.generalPurposeBit.usesEncryption() }
        if (!encrypted) return ZipReader(plain)
        plain.close()
        // commons-compress can't decrypt ZIPs; zip4j handles ZipCrypto and AES-128/256.
        if (password == null) throw ArchivePasswordException(wrong = false)
        return Zip4jReader(file, password)
    }
}

internal class ZipReader(private val zip: ZipFile) : ArchiveReader {
    private val raw = zip.entries.toList().mapNotNull { e -> normalizeEntryName(e.name)?.let { it to e } }
    private val byPath = raw.toMap()
    override val entries = raw.map { (p, e) -> EntryInfo(p, e.isDirectory, e.size.coerceAtLeast(0), e.time) }

    override fun open(path: String): InputStream =
        zip.getInputStream(byPath[path] ?: throw FileNotFoundException(path))

    override fun close() = zip.close()
}

/** Password-protected ZIP (ZipCrypto or AES). */
internal class Zip4jReader(file: File, password: String) : ArchiveReader {
    private val zip = Zip4jFile(file, password.toCharArray())
    private val raw = zip.fileHeaders.mapNotNull { h -> normalizeEntryName(h.fileName)?.let { it to h } }
    private val byPath = raw.toMap()
    override val entries = raw.map { (p, h) ->
        EntryInfo(p, h.isDirectory, h.uncompressedSize.coerceAtLeast(0), h.lastModifiedTimeEpoch)
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: Zip4jException) {
        if (e.type == Zip4jException.Type.WRONG_PASSWORD) throw ArchivePasswordException(wrong = true) else throw e
    }

    init {
        // AES archives carry a password verifier, so the first read fails fast on a wrong password.
        val first = raw.firstOrNull { (_, h) -> !h.isDirectory && h.uncompressedSize > 0 }
        if (first != null) {
            try {
                guard { zip.getInputStream(first.second).use { it.read() } }
            } catch (e: ArchivePasswordException) {
                runCatching { zip.close() }; throw e
            }
        }
    }

    override fun open(path: String): InputStream =
        guard { zip.getInputStream(byPath[path] ?: throw FileNotFoundException(path)) }

    override fun close() = zip.close()
}

internal class SevenZReader(file: File, password: String?) : ArchiveReader {
    private val sz: SevenZFile = try {
        @Suppress("DEPRECATION")
        SevenZFile(file, password?.toCharArray())
    } catch (e: PasswordRequiredException) {
        throw ArchivePasswordException(wrong = false)
    } catch (e: IOException) {
        // Encrypted headers (-mhe) with a wrong password fail here.
        if (password != null) throw ArchivePasswordException(wrong = true) else throw e
    }
    private val raw = sz.entries.toList().mapNotNull { e -> normalizeEntryName(e.name ?: "")?.let { it to e } }
    private val byPath = raw.toMap()
    override val entries = raw.map { (p, e) ->
        EntryInfo(p, e.isDirectory, e.size.coerceAtLeast(0), if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0)
    }

    init {
        // Opening the entry builds the decoder stack and populates contentMethods.
        // Inspecting contentMethods before this point misses encrypted entries.
        val first = raw.firstOrNull { (_, e) -> !e.isDirectory && e.size > 0 }
        if (first != null) {
            try {
                open(first.first).use { probe(it) }
            } catch (e: PasswordRequiredException) {
                runCatching { sz.close() }
                throw ArchivePasswordException(wrong = false)
            } catch (e: Exception) {
                val encrypted = first.second.contentMethods?.any {
                    it.method == SevenZMethod.AES256SHA256
                } == true
                runCatching { sz.close() }
                if (encrypted) throw ArchivePasswordException(wrong = true)
                throw e
            }
        }
    }

    // SevenZFile is not thread-safe.
    override fun open(path: String): InputStream = synchronized(this) {
        sz.getInputStream(byPath[path] ?: throw FileNotFoundException(path))
    }

    override fun close() = sz.close()
}

internal class RarReader(file: File, password: String?) : ArchiveReader {
    private val rar: Archive = try {
        if (password != null) Archive(file, password) else Archive(file) // RAR5 throws here; message is surfaced
    } catch (e: Exception) {
        if (e.javaClass.simpleName.contains("V5")) throw e
        // Encrypted headers can't be read without the password.
        throw ArchivePasswordException(wrong = password != null)
    }
    private val raw = rar.fileHeaders.mapNotNull { h -> normalizeEntryName(h.fileName)?.let { it to h } }
    private val byPath = raw.toMap()
    override val entries = raw.map { (p, h) -> EntryInfo(p, h.isDirectory, h.fullUnpackSize, h.mTime?.time ?: 0) }

    init {
        val firstEncrypted = raw.firstOrNull { (_, h) -> h.isEncrypted && !h.isDirectory }
        if (firstEncrypted != null) {
            if (password == null) { runCatching { rar.close() }; throw ArchivePasswordException(wrong = false) }
            try {
                open(firstEncrypted.first).use { probe(it, 64 * 1024) }
            } catch (e: Exception) {
                runCatching { rar.close() }; throw ArchivePasswordException(wrong = true)
            }
        }
    }

    override fun open(path: String): InputStream = synchronized(this) {
        rar.getInputStream(byPath[path] ?: throw FileNotFoundException(path))
    }

    override fun close() = rar.close()
}

/** tar, tar.gz, tar.bz2, tar.xz. Streams are sequential, so open() rescans to the entry. */
internal class TarReader(private val file: File, private val lname: String) : ArchiveReader {
    private fun openTarStream(): TarArchiveInputStream {
        val raw = BufferedInputStream(FileInputStream(file))
        val s: InputStream = when {
            lname.endsWith(".gz") || lname.endsWith(".tgz") -> GZIPInputStream(raw)
            lname.endsWith(".bz2") || lname.endsWith(".tbz2") -> BZip2CompressorInputStream(raw)
            lname.endsWith(".xz") || lname.endsWith(".txz") -> XZCompressorInputStream(raw)
            else -> raw
        }
        return TarArchiveInputStream(s)
    }

    override val entries: List<EntryInfo> = buildList {
        openTarStream().use { tis ->
            while (true) {
                val e = tis.nextEntry ?: break
                val p = normalizeEntryName(e.name) ?: continue
                add(EntryInfo(p, e.isDirectory, e.size, e.lastModifiedDate.time))
            }
        }
    }

    override fun open(path: String): InputStream {
        val tis = openTarStream()
        while (true) {
            val e = tis.nextEntry ?: run { tis.close(); throw FileNotFoundException(path) }
            if (normalizeEntryName(e.name) == path) {
                return object : FilterInputStream(tis) { override fun close() = tis.close() }
            }
        }
    }

    override fun close() {}
}
