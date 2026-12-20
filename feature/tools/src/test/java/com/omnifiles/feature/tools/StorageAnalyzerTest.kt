package com.omnifiles.feature.tools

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

class StorageAnalyzerTest {

    private fun tree(): File {
        val root = Files.createTempDirectory("omni-scan").toFile().apply { deleteOnExit() }
        File(root, "pics").mkdirs(); File(root, "docs/deep").mkdirs()
        File(root, "pics/a.jpg").writeBytes(ByteArray(3000))
        File(root, "pics/b.PNG").writeBytes(ByteArray(1000))
        File(root, "docs/r.pdf").writeBytes(ByteArray(500))
        File(root, "docs/deep/movie.mp4").writeBytes(ByteArray(10_000))
        File(root, "tool.apk").writeBytes(ByteArray(200))
        File(root, "misc.bin").writeBytes(ByteArray(50))
        return root
    }

    @Test fun scan_totalsCategoriesAndLargest() = runBlocking<Unit> {
        val r = StorageAnalyzer.scan(FsFile(tree()))
        assertEquals(6L, r.totalFiles)
        assertEquals(14_750L, r.totalBytes)
        assertEquals(4000L, r.categories.getValue(Category.IMAGES).bytes)
        assertEquals(2L, r.categories.getValue(Category.IMAGES).count)
        assertEquals(10_000L, r.categories.getValue(Category.VIDEO).bytes)
        assertEquals(500L, r.categories.getValue(Category.DOCUMENTS).bytes)
        assertEquals(200L, r.categories.getValue(Category.APPS).bytes)
        assertEquals(50L, r.categories.getValue(Category.OTHER).bytes)
        assertEquals("movie.mp4", r.largestFiles.first().file.name)
        assertEquals("docs", r.largestFolders.first().file.name)
        assertEquals(10_500L, r.largestFolders.first().bytes)
    }

    @Test fun without_updatesTotalsLocally() = runBlocking<Unit> {
        val r = StorageAnalyzer.scan(FsFile(tree()))
        val movie = r.largestFiles.first { it.file.name == "movie.mp4" }
        val after = r.without(setOf(movie.file.id))
        assertEquals(4_750L, after.totalBytes)
        assertEquals(5L, after.totalFiles)
        assertEquals(0L, after.categories.getValue(Category.VIDEO).bytes)
        assertTrue(after.largestFiles.none { it.file.name == "movie.mp4" })
    }

    @Test fun categories_areDetectedCaseInsensitively() {
        assertEquals(Category.IMAGES, categoryOf("X.JPG"))
        assertEquals(Category.ARCHIVES, categoryOf("backup.tar"))
        assertEquals(Category.OTHER, categoryOf("noextension"))
    }
}
