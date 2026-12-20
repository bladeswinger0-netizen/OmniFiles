package com.omnifiles.core.jobs

import com.omnifiles.core.fs.VirtualFile
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Recycle Bin for files on local storage. Deleted items are moved (an instant rename, no copy) into
 * `<volume>/.OmniFiles/trash/`, with a small index remembering where each one came from.
 * Items can be restored, deleted for good, or are purged automatically after 30 days.
 */
class TrashManager(
    private val volumeRoots: () -> List<File>,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Entry(
        val id: String,
        val name: String,
        val originalPath: String,
        val deletedAt: Long,
        val size: Long,
        val isDir: Boolean,
        internal val volume: File,
    ) {
        val storedFile: File get() = File(trashDir(volume), id)
    }

    fun canTrash(f: VirtualFile): Boolean {
        val local = f.localFile ?: return false
        val v = volumeOf(local) ?: return false
        return local.absolutePath != v.absolutePath && !local.absolutePath.startsWith(trashDir(v).absolutePath)
    }

    @Synchronized
    fun trash(f: VirtualFile): Entry {
        val src = f.localFile ?: throw IOException("Only files on this device can go to the Recycle Bin")
        val vol = volumeOf(src) ?: throw IOException("${src.name} is not on a known storage volume")
        val dir = trashDir(vol).apply { mkdirs() }
        File(dir, ".nomedia").createNewFile() // keep trashed photos out of the gallery
        val id = UUID.randomUUID().toString()
        val dest = File(dir, id)
        val isDir = src.isDirectory
        val size = if (isDir) src.walkTopDown().filter { it.isFile }.sumOf { it.length() } else src.length()
        if (!src.renameTo(dest)) {
            src.copyRecursively(dest)
            if (!src.deleteRecursively()) { dest.deleteRecursively(); throw IOException("Couldn't move ${src.name}") }
        }
        val entry = Entry(id, src.name, src.absolutePath, clock(), size, isDir, vol)
        write(vol, read(vol) + entry)
        return entry
    }

    @Synchronized
    fun entries(): List<Entry> = volumeRoots().flatMap { read(it) }.sortedByDescending { it.deletedAt }

    /** Puts the item back where it was (or next to it as "name (1)" if that spot is taken). Returns the new location. */
    @Synchronized
    fun restore(e: Entry): File {
        val target = uniqueTarget(File(e.originalPath))
        target.parentFile?.mkdirs()
        if (!e.storedFile.renameTo(target)) {
            e.storedFile.copyRecursively(target)
            e.storedFile.deleteRecursively()
        }
        write(e.volume, read(e.volume).filterNot { it.id == e.id })
        return target
    }

    @Synchronized
    fun purge(e: Entry) {
        e.storedFile.deleteRecursively()
        write(e.volume, read(e.volume).filterNot { it.id == e.id })
    }

    @Synchronized
    fun empty(): Int = entries().onEach { purge(it) }.size

    @Synchronized
    fun purgeOlderThan(maxAgeMs: Long): Int {
        val cutoff = clock() - maxAgeMs
        return entries().filter { it.deletedAt < cutoff }.onEach { purge(it) }.size
    }

    // ---------------------------------------------------------------- internals

    private fun volumeOf(f: File): File? = volumeRoots()
        .filter { f.absolutePath.startsWith(it.absolutePath + "/") }
        .maxByOrNull { it.absolutePath.length }

    private fun uniqueTarget(f: File): File {
        if (!f.exists()) return f
        val base = f.nameWithoutExtension
        val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
        var i = 1
        while (true) {
            val c = File(f.parentFile, "$base ($i)$ext")
            if (!c.exists()) return c
            i++
        }
    }

    private fun indexFile(volume: File) = File(trashDir(volume), "index.tsv")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    private fun read(volume: File): MutableList<Entry> {
        val f = indexFile(volume)
        if (!f.isFile) return mutableListOf()
        return f.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 6) return@mapNotNull null
            runCatching { Entry(dec(p[0]), dec(p[1]), dec(p[2]), p[3].toLong(), p[4].toLong(), p[5] == "1", volume) }.getOrNull()
        }.filter { it.storedFile.exists() }.toMutableList()
    }

    private fun write(volume: File, entries: List<Entry>) {
        val dir = trashDir(volume).apply { mkdirs() }
        val tmp = File(dir, "index.tsv.tmp")
        tmp.writeText(entries.joinToString("") { e ->
            listOf(enc(e.id), enc(e.name), enc(e.originalPath), e.deletedAt, e.size, if (e.isDir) "1" else "0").joinToString("\t") + "\n"
        })
        Files.move(tmp.toPath(), indexFile(volume).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}

private fun trashDir(volume: File) = File(volume, ".OmniFiles/trash")
