package com.omnifiles.feature.archive

import android.webkit.MimeTypeMap
import com.omnifiles.core.fs.ArchivePasswordException
import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.FolderOpener
import com.omnifiles.core.fs.UnsupportedOperation
import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.io.InputStream
import java.io.OutputStream

internal class Opened(val reader: ArchiveReader, val index: ArchiveIndex)

/**
 * Makes archives browsable as read-only folders.
 * Id format: "archive:<archive-file-id>!/<path inside>"  (nesting works: archives inside archives)
 */
class ArchiveProvider(
    private val cacheDir: File,
    private val resolveSource: suspend (String) -> VirtualFile?,
) : FileProvider, FolderOpener {

    override val scheme = "archive"

    /**
     * Passwords the user entered this session, by archive id. In memory only (never persisted), so later
     * lookups (copy/extract jobs resolving entries by id) can reopen an archive that was evicted from the cache.
     */
    private val passwords = ConcurrentHashMap<String, String>()

    private val cache = object : LinkedHashMap<String, Opened>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Opened>): Boolean {
            val evict = size > 3
            if (evict) runCatching { eldest.value.reader.close() }
            return evict
        }
    }

    override suspend fun roots(): List<VirtualFile> = emptyList()

    override fun canOpen(file: VirtualFile) = !file.isDirectory && ArchiveReaders.supports(file.name)

    override suspend fun asFolder(file: VirtualFile, password: String?): VirtualFile? {
        if (!canOpen(file)) return null
        if (password != null) passwords[file.id] = password
        try {
            reader(file) // parse now so a corrupt archive or a missing/wrong password fails here, not later
        } catch (e: ArchivePasswordException) {
            passwords.remove(file.id)
            throw e
        }
        return ArchiveVirtualFile(this, file, null)
    }

    override suspend fun resolve(path: String): VirtualFile? {
        val i = path.lastIndexOf("!/")
        if (i < 0) return null
        val src = resolveSource(path.substring(0, i)) ?: return null
        val inner = path.substring(i + 2).trim('/')
        if (inner.isEmpty()) return ArchiveVirtualFile(this, src, null)
        return reader(src).index.get(inner)?.let { ArchiveVirtualFile(this, src, it) }
    }

    internal suspend fun reader(archive: VirtualFile): Opened = withContext(Dispatchers.IO) {
        val key = "${archive.id}|${archive.size}|${archive.lastModified}"
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        val local = archive.localFile ?: stage(archive, key)
        val reader = ArchiveReaders.open(local, archive.name, passwords[archive.id])
        Opened(reader, ArchiveIndex(reader.entries)).also { synchronized(cache) { cache[key] = it } }
    }

    /** Archives that aren't plain local files (e.g. nested ones) are copied to cache for random access. */
    private suspend fun stage(archive: VirtualFile, key: String): File {
        val f = File(cacheDir, "arc_${key.hashCode()}")
        if (!f.exists()) {
            val tmp = File(cacheDir, f.name + ".part")
            archive.openInput().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            tmp.renameTo(f)
        }
        return f
    }
    // TODO: evict stale arc_* files from cacheDir on app start.
}

class ArchiveVirtualFile internal constructor(
    private val provider: ArchiveProvider,
    private val archive: VirtualFile,
    private val entry: EntryInfo?, // null = the archive's root
) : VirtualFile {

    private val path get() = entry?.path ?: ""

    override val id get() = "archive:${archive.id}!/$path"
    override val name get() = entry?.path?.substringAfterLast('/') ?: archive.name
    override val isDirectory get() = entry?.isDir ?: true
    override val size get() = if (entry != null && !entry.isDir) entry.size else 0L
    override val lastModified get() = entry?.modified ?: archive.lastModified
    override val mimeType: String? get() =
        if (isDirectory) null
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    override val capabilities get() = setOf(Capability.READ)

    override val parent: VirtualFile? get() {
        if (entry == null) return archive.parent // leaving the archive -> folder that contains it
        val pp = entry.path.substringBeforeLast('/', "")
        return ArchiveVirtualFile(provider, archive, if (pp.isEmpty()) null else EntryInfo(pp, true, 0, 0))
    }

    override suspend fun list(): List<VirtualFile> =
        provider.reader(archive).index.children(path).map { ArchiveVirtualFile(provider, archive, it) }

    override suspend fun openInput(): InputStream = withContext(Dispatchers.IO) {
        provider.reader(archive).reader.open(path)
    }

    private fun readOnly(): Nothing = throw UnsupportedOperation("Archives are read-only")
    override suspend fun openOutput(append: Boolean): OutputStream = readOnly()
    override suspend fun createDirectory(name: String): VirtualFile = readOnly()
    override suspend fun createFile(name: String): VirtualFile = readOnly()
    override suspend fun rename(newName: String): VirtualFile = readOnly()
    override suspend fun delete() = readOnly()
}
