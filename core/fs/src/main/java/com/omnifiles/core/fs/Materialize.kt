package com.omnifiles.core.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Gives any VirtualFile a real java.io.File that viewers/players/PDF engines can open.
 * Local files are returned as-is; anything else (archive entries, cloud) is staged in [cacheDir].
 */
suspend fun VirtualFile.toLocalFile(cacheDir: File): File = withContext(Dispatchers.IO) {
    localFile?.let { return@withContext it }
    val dir = File(cacheDir, "staged").apply { mkdirs() }
    val safeName = name.replace(Regex("[^A-Za-z0-9._ -]"), "_")
    val out = File(dir, "${(id + lastModified).hashCode().toUInt()}_$safeName")
    if (!out.isFile || out.length() != size) {
        val tmp = File(dir, out.name + ".part")
        openInput().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        check(tmp.renameTo(out)) { "Could not stage $name" }
    }
    out
}
