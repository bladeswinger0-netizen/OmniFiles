package com.omnifiles.core.jobs

import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import java.io.File
import java.io.OutputStream
import java.util.Date
import net.lingala.zip4j.io.outputstream.ZipOutputStream as Zip4jOutputStream

/**
 * Creates archives from any VirtualFile sources (including entries inside other archives).
 * - zip: standard ZIP, or AES-256 encrypted ZIP when a password is given
 * - 7z: LZMA2, with AES-256 (7-Zip compatible) when a password is given
 * A failed or cancelled job never leaves a half-written archive behind.
 */
internal object ArchiveWriters {

    suspend fun create(
        format: String,
        sources: List<VirtualFile>,
        destDir: VirtualFile,
        name: String,
        password: CharArray?,
        tempDir: File,
        onBytes: Progress,
    ): VirtualFile = when (format) {
        "zip" -> if (password == null) FileOps.zip(sources, destDir, name, onBytes)
        else zipEncrypted(sources, destDir, name, password, onBytes)
        "7z" -> sevenZ(sources, destDir, name, password, tempDir, onBytes)
        else -> throw IllegalArgumentException("Unknown archive format: $format")
    }

    // ---------------------------------------------------------------- ZIP (AES-256)

    private suspend fun zipEncrypted(
        sources: List<VirtualFile>, destDir: VirtualFile, name: String, password: CharArray, onBytes: Progress,
    ): VirtualFile {
        val out = destDir.createFile(FileOps.uniqueName(destDir, name))
        try {
            withContext(Dispatchers.IO) {
                Zip4jOutputStream(out.openOutput().buffered(), password).use { zos ->
                    for (s in sources) addEncrypted(zos, s, s.name, onBytes)
                }
            }
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { out.delete() } }
            throw e
        }
        return out
    }

    private suspend fun addEncrypted(zos: Zip4jOutputStream, f: VirtualFile, path: String, onBytes: Progress) {
        if (f.isDirectory) {
            zos.putNextEntry(ZipParameters().apply {
                setFileNameInZip("$path/"); setEncryptFiles(false); setLastModifiedFileTime(f.lastModified)
            })
            zos.closeEntry()
            for (c in f.list()) addEncrypted(zos, c, "$path/${c.name}", onBytes)
        } else {
            zos.putNextEntry(ZipParameters().apply {
                setFileNameInZip(path)
                setEncryptFiles(true)
                setEncryptionMethod(EncryptionMethod.AES)
                setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256)
                setLastModifiedFileTime(f.lastModified)
            })
            f.openInput().use { FileOps.pump(it, zos, onBytes) }
            zos.closeEntry()
        }
    }

    // ---------------------------------------------------------------- 7z

    /** 7z needs random access to its output, so it is built in the cache folder and then copied into place. */
    private suspend fun sevenZ(
        sources: List<VirtualFile>, destDir: VirtualFile, name: String, password: CharArray?,
        tempDir: File, onBytes: Progress,
    ): VirtualFile {
        val tmp = File.createTempFile("omni", ".7z", tempDir)
        var created: VirtualFile? = null
        try {
            withContext(Dispatchers.IO) {
                SevenZOutputFile(tmp, password).use { sz ->
                    val sink = object : OutputStream() {
                        override fun write(b: Int) = sz.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) = sz.write(b, off, len)
                    }
                    for (s in sources) add7z(sz, sink, s, s.name, onBytes)
                }
            }
            val target = destDir.createFile(FileOps.uniqueName(destDir, name))
            created = target
            withContext(Dispatchers.IO) { tmp.inputStream().use { i -> target.openOutput().use { o -> i.copyTo(o) } } }
            return target
        } catch (e: Exception) {
            created?.let { c -> withContext(NonCancellable) { runCatching { c.delete() } } }
            throw e
        } finally {
            tmp.delete()
        }
    }

    private suspend fun add7z(sz: SevenZOutputFile, sink: OutputStream, f: VirtualFile, path: String, onBytes: Progress) {
        val entry = SevenZArchiveEntry().apply {
            name = path
            isDirectory = f.isDirectory
            lastModifiedDate = Date(f.lastModified)
        }
        sz.putArchiveEntry(entry)
        if (f.isDirectory) {
            sz.closeArchiveEntry()
            for (c in f.list()) add7z(sz, sink, c, "$path/${c.name}", onBytes)
        } else {
            f.openInput().use { FileOps.pump(it, sink, onBytes) }
            sz.closeArchiveEntry()
        }
    }
}
