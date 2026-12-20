package com.omnifiles.feature.office

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object OoxmlWriter {

    /**
     * Saves a modified copy of [src] safely:
     * 1. write a full copy with [replacements] swapped in to a temp file next to it,
     * 2. let [verify] re-open and check that copy,
     * 3. atomically swap it over the original.
     * If anything fails, the original is untouched and the temp file is removed.
     */
    fun replace(
        src: File,
        replacements: Map<String, ByteArray>,
        removals: Set<String> = emptySet(),
        verify: (File) -> Unit,
    ) {
        val dir = src.absoluteFile.parentFile ?: error("No parent directory")
        val tmp = File(dir, ".${src.name}.omni-tmp")
        try {
            ZipFile(src).use { zin ->
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zout ->
                    val seen = HashSet<String>()
                    for (e in zin.entries().asSequence()) {
                        if (e.name in removals) continue
                        val copy = ZipEntry(e.name)
                        if (e.time >= 0) copy.time = e.time
                        if (e.name == "mimetype" && replacements[e.name] == null) {
                            // OpenDocument rule: the mimetype entry stays first and stored (not compressed) so file-type sniffers can read it
                            copy.method = ZipEntry.STORED; copy.size = e.size; copy.compressedSize = e.size; copy.crc = e.crc
                        }
                        zout.putNextEntry(copy)
                        val replacement = replacements[e.name]
                        if (replacement != null) zout.write(replacement) else zin.getInputStream(e).use { it.copyTo(zout) }
                        zout.closeEntry()
                        seen += e.name
                    }
                    for ((name, bytes) in replacements) {
                        if (name in seen) continue
                        zout.putNextEntry(ZipEntry(name)); zout.write(bytes); zout.closeEntry()
                    }
                }
            }
            verify(tmp)
            Files.move(tmp.toPath(), src.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete() // no-op after a successful move
        }
    }
}
