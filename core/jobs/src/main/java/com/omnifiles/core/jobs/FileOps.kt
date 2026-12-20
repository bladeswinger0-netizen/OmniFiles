package com.omnifiles.core.jobs

import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

typealias Progress = suspend (bytes: Long) -> Unit

/** Backend-agnostic copy/move/zip. Works on any VirtualFile, including entries inside archives. */
object FileOps {

    suspend fun totalSize(files: List<VirtualFile>): Long = files.sumOf { sizeOf(it) }

    private suspend fun sizeOf(f: VirtualFile): Long =
        if (f.isDirectory) f.list().sumOf { sizeOf(it) } else f.size

    private fun isInside(dir: VirtualFile, ancestor: VirtualFile) =
        dir.id == ancestor.id || dir.id.startsWith(ancestor.id.trimEnd('/') + "/")

    suspend fun copy(src: VirtualFile, destDir: VirtualFile, onBytes: Progress): VirtualFile {
        require(!(src.isDirectory && isInside(destDir, src))) { "Can't copy a folder into itself" }
        // Names go through createFile/createDirectory (never path-joined), so entry names can't escape destDir.
        val name = uniqueName(destDir, src.name)
        return if (src.isDirectory) {
            val newDir = destDir.createDirectory(name)
            for (child in src.list()) copy(child, newDir, onBytes)
            newDir
        } else {
            val out = destDir.createFile(name)
            copyStream(src, out, onBytes)
            out
        }
    }

    suspend fun move(src: VirtualFile, destDir: VirtualFile, onBytes: Progress) {
        if (src.parent?.id == destDir.id) return
        require(!(src.isDirectory && isInside(destDir, src))) { "Can't move a folder into itself" }
        val size = sizeOf(src)
        if (src.moveTo(destDir) != null) { onBytes(size); return } // instant rename
        copy(src, destDir, onBytes)
        src.delete()
    }

    /** Creates [name] (made unique) in [destDir] containing all [sources]. Standard ZIP, UTF-8 names. */
    suspend fun zip(sources: List<VirtualFile>, destDir: VirtualFile, name: String, onBytes: Progress): VirtualFile {
        val out = destDir.createFile(uniqueName(destDir, name))
        try {
            withContext(Dispatchers.IO) {
                ZipOutputStream(out.openOutput().buffered()).use { zos ->
                    for (s in sources) addToZip(zos, s, s.name, onBytes)
                }
            }
        } catch (e: Exception) { // includes cancellation: never leave a broken zip behind
            withContext(NonCancellable) { runCatching { out.delete() } }
            throw e
        }
        return out
    }

    private suspend fun addToZip(zos: ZipOutputStream, f: VirtualFile, path: String, onBytes: Progress) {
        if (f.isDirectory) {
            zos.putNextEntry(ZipEntry("$path/").apply { time = f.lastModified })
            zos.closeEntry()
            for (c in f.list()) addToZip(zos, c, "$path/${c.name}", onBytes)
        } else {
            zos.putNextEntry(ZipEntry(path).apply { time = f.lastModified })
            f.openInput().use { pump(it, zos, onBytes) }
            zos.closeEntry()
        }
    }

    private suspend fun copyStream(src: VirtualFile, dst: VirtualFile, onBytes: Progress) {
        try {
            withContext(Dispatchers.IO) {
                src.openInput().use { input -> dst.openOutput().use { output -> pump(input, output, onBytes) } }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatching { dst.delete() } } // no half-copied files
            throw e
        }
    }

    internal suspend fun pump(input: InputStream, output: OutputStream, onBytes: Progress) {
        val buf = ByteArray(128 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            onBytes(n.toLong())
        }
    }

    // TODO: cache the listing per job if huge folders become slow.
    suspend fun uniqueName(dir: VirtualFile, name: String): String {
        val existing = dir.list().map { it.name }.toSet()
        if (name !in existing) return name
        val dot = name.lastIndexOf('.')
        val (base, ext) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var i = 1
        while ("$base ($i)$ext" in existing) i++
        return "$base ($i)$ext"
    }
}
