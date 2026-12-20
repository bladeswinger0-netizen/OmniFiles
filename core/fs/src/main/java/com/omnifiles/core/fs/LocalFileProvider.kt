package com.omnifiles.core.fs

import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

class LocalFileProvider(private val volumes: () -> List<LocalVolume>) : FileProvider {
    override val scheme = "local"

    override suspend fun resolve(path: String): VirtualFile? {
        val f = File(path)
        if (!f.exists()) return null
        val abs = f.absolutePath
        val vol = volumes()
            .filter { abs == it.dir.absolutePath || abs.startsWith(it.dir.absolutePath + "/") }
            .maxByOrNull { it.dir.absolutePath.length }
        return LocalVirtualFile(f, vol?.dir?.absolutePath, vol?.label)
    }

    override suspend fun roots(): List<VirtualFile> =
        volumes().map { LocalVirtualFile(it.dir, it.dir.absolutePath, it.label) }
}

/**
 * A file or folder on local storage. [rootPath] is the volume it lives on: navigation never goes above it,
 * so "up" from the top of internal storage returns to the Home screen instead of /storage/emulated.
 */
class LocalVirtualFile(
    private val file: File,
    private val rootPath: String? = null,
    private val rootLabel: String? = null,
) : VirtualFile {

    private val isRoot get() = rootPath != null && file.absolutePath == rootPath
    private fun wrap(f: File) = LocalVirtualFile(f, rootPath, rootLabel)

    override val id get() = "local:${file.absolutePath}"
    override val name: String get() = if (isRoot && rootLabel != null) rootLabel else file.name.ifEmpty { "Storage" }
    override val isDirectory get() = file.isDirectory
    override val size get() = if (file.isFile) file.length() else 0L
    override val lastModified get() = file.lastModified()
    override val mimeType: String? get() =
        if (file.isDirectory) null
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
    override val localFile: File get() = file
    override val parent: VirtualFile? get() = if (isRoot) null else file.parentFile?.let(::wrap)
    override val capabilities: Set<Capability> get() = buildSet {
        if (file.canRead()) add(Capability.READ)
        if (file.canWrite()) addAll(listOf(Capability.WRITE, Capability.DELETE, Capability.RENAME))
    }

    override suspend fun list(): List<VirtualFile> = withContext(Dispatchers.IO) {
        file.listFiles()?.map(::wrap) ?: emptyList()
    }

    override suspend fun openInput(): InputStream = withContext(Dispatchers.IO) { file.inputStream() }

    override suspend fun openOutput(append: Boolean): OutputStream =
        withContext(Dispatchers.IO) { FileOutputStream(file, append) }

    override suspend fun createDirectory(name: String): VirtualFile = withContext(Dispatchers.IO) {
        File(file, name).also { check(it.mkdirs() || it.isDirectory) { "Cannot create $name" } }.let(::wrap)
    }

    override suspend fun createFile(name: String): VirtualFile = withContext(Dispatchers.IO) {
        File(file, name).also { it.createNewFile() }.let(::wrap)
    }

    override suspend fun rename(newName: String): VirtualFile = withContext(Dispatchers.IO) {
        val target = File(file.parentFile, newName)
        check(file.renameTo(target)) { "Rename failed" }
        wrap(target)
    }

    override suspend fun delete() {
        withContext(Dispatchers.IO) { check(file.deleteRecursively()) { "Delete failed" } }
    }

    override suspend fun moveTo(dir: VirtualFile): VirtualFile? = withContext(Dispatchers.IO) {
        val destDir = (dir as? LocalVirtualFile)?.file ?: return@withContext null
        val target = File(destDir, file.name)
        if (target.exists()) return@withContext null
        if (file.renameTo(target)) LocalVirtualFile(target, dir.rootPath, dir.rootLabel) else null
    }
}
