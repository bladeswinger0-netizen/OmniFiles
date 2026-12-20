package com.omnifiles.feature.cleaner

import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

private class FsFile(private val f: File) : VirtualFile {
    override val id get() = "test:${f.absolutePath}"
    override val name: String get() = f.name
    override val isDirectory get() = f.isDirectory
    override val size get() = if (f.isFile) f.length() else 0L
    override val lastModified get() = f.lastModified()
    override val mimeType: String? get() = null
    override val parent: VirtualFile? get() = null
    override val capabilities get() = setOf(Capability.READ)
    override suspend fun list(): List<VirtualFile> = f.listFiles()?.map { FsFile(it) } ?: emptyList()
    override suspend fun openInput() = f.inputStream()
    override suspend fun openOutput(append: Boolean) = FileOutputStream(f, append)
    override suspend fun createDirectory(name: String): VirtualFile = this
    override suspend fun createFile(name: String): VirtualFile = this
    override suspend fun rename(newName: String): VirtualFile = this
    override suspend fun delete() {}
}

class CleanerEngineTest {

    private fun names(r: CleanReport, k: JunkKind) = r.junk.getValue(k).map { it.file.name }.sorted()

    @Test fun findsEachKindOfJunk() = runBlocking<Unit> {
        val root = Files.createTempDirectory("omni-clean").toFile().apply { deleteOnExit() }
        fun file(path: String, size: Int = 10) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(size) { 1 }) }
        file("a.tmp"); file("x.LOG"); file("keep/real.txt", 50)
        file(".thumbnails/t1", 5)
        file("empty.txt", 0); file(".nomedia", 0)
        File(root, "emptyParent/emptyChild").mkdirs()
        File(root, "DCIM").mkdirs()
        file("apks/installed.apk", 100); file("apks/new.apk", 100)

        val r = CleanerEngine.scan(FsFile(root), { f -> ApkStatus(f.name == "installed.apk", "Demo") })

        assertEquals(listOf("a.tmp", "x.LOG"), names(r, JunkKind.TEMP))
        assertEquals(listOf("t1"), names(r, JunkKind.THUMBNAILS))
        assertEquals(listOf("empty.txt"), names(r, JunkKind.EMPTY_FILES))
        assertEquals("only the top-most empty folder, and never DCIM", listOf("emptyParent"), names(r, JunkKind.EMPTY_FOLDERS))
        assertEquals(listOf("installed.apk"), names(r, JunkKind.OLD_APKS))
    }

    @Test fun duplicates_keepTheOldestAndIgnoreSameSizeDifferentContent() = runBlocking<Unit> {
        val root = Files.createTempDirectory("omni-dup").toFile().apply { deleteOnExit() }
        val content = ByteArray(5000) { (it % 251).toByte() }
        val orig = File(root, "d1/photo.bin").apply { parentFile.mkdirs(); writeBytes(content); setLastModified(1_000_000L) }
        File(root, "d2/photo_copy.bin").apply { parentFile.mkdirs(); writeBytes(content); setLastModified(9_000_000L) }
        File(root, "d3/other.bin").apply { parentFile.mkdirs(); writeBytes(ByteArray(5000) { 7 }) }

        val r = CleanerEngine.scan(FsFile(root), { null })

        val g = r.duplicates.single()
        assertEquals(5000L, g.each)
        assertEquals(orig.name, g.keep.name)
        assertEquals(listOf("photo_copy.bin"), g.extras.map { it.name })
        assertEquals(5000L, g.wasted)
    }

    @Test fun duplicates_largerThanThePartialHashAreComparedInFull() = runBlocking<Unit> {
        val root = Files.createTempDirectory("omni-dup2").toFile().apply { deleteOnExit() }
        val a = ByteArray(200_000) { 3 }
        val b = a.copyOf().also { it[199_999] = 9 } // identical start, different end
        File(root, "a.bin").writeBytes(a); File(root, "a2.bin").writeBytes(a); File(root, "b.bin").writeBytes(b)
        val r = CleanerEngine.scan(FsFile(root), { null })
        assertEquals(1, r.duplicates.size)
        assertTrue(r.duplicates.single().files.none { it.name == "b.bin" })
    }
}
