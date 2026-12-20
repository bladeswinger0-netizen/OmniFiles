package com.omnifiles.core.fs

import java.io.InputStream
import java.io.OutputStream

/**
 * The single abstraction the whole app talks to.
 * Local file, zip entry, SFTP file, cloud file: all look like this to the UI.
 * That is what lets us browse INSIDE an archive like a normal folder.
 */
interface VirtualFile {
    /** Globally unique, e.g. "local:/storage/emulated/0/DCIM" */
    val id: String
    val name: String
    val isDirectory: Boolean
    val size: Long
    val lastModified: Long
    val mimeType: String?
    val parent: VirtualFile?
    val capabilities: Set<Capability>

    /** Real java.io.File if this lives on local storage (lets libraries use random access). */
    val localFile: java.io.File? get() = null

    suspend fun list(): List<VirtualFile>
    suspend fun openInput(): InputStream
    suspend fun openOutput(append: Boolean = false): OutputStream
    suspend fun createDirectory(name: String): VirtualFile
    suspend fun createFile(name: String): VirtualFile
    suspend fun rename(newName: String): VirtualFile
    suspend fun delete()

    /** Optional fast path (same-backend rename). Return null if unsupported; caller falls back to copy+delete. */
    suspend fun moveTo(dir: VirtualFile): VirtualFile? = null
}

enum class Capability { READ, WRITE, DELETE, RENAME }

/** One provider per backend (local, SAF, SFTP, archive, cloud). */
interface FileProvider {
    val scheme: String
    suspend fun resolve(path: String): VirtualFile?
    suspend fun roots(): List<VirtualFile>
}

class UnsupportedOperation(message: String) : UnsupportedOperationException(message)

/** Providers that can present a plain file (zip, 7z, ...) as a browsable folder. */
interface FolderOpener {
    fun canOpen(file: VirtualFile): Boolean
    /** [password] is only used by encrypted archives. Throws [ArchivePasswordException] when it is needed or wrong. */
    suspend fun asFolder(file: VirtualFile, password: String? = null): VirtualFile?
}

/** Thrown when an archive needs a password ([wrong] = false) or the supplied one failed ([wrong] = true). */
class ArchivePasswordException(val wrong: Boolean) :
    java.io.IOException(if (wrong) "Wrong password" else "This archive is password-protected")
