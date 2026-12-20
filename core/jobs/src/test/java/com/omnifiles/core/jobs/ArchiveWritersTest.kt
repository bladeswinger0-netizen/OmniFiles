package com.omnifiles.core.jobs

import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

/** Minimal VirtualFile over java.io.File so the writers can run on the JVM. */
private class TestFile(private val f: File) : VirtualFile {
    override val id get() = "test:${f.absolutePath}"
    override val name: String get() = f.name
    override val isDirectory get() = f.isDirectory
    override val size get() = f.length()
    override val lastModified get() = f.lastModified()
    override val mimeType: String? get() = null
    override val parent: VirtualFile? get() = f.parentFile?.let { TestFile(it) }
    override val capabilities get() = setOf(Capability.READ, Capability.WRITE)
    override suspend fun list(): List<VirtualFile> = f.listFiles()?.map { TestFile(it) } ?: emptyList()
    override suspend fun openInput() = f.inputStream()
    override suspend fun openOutput(append: Boolean) = FileOutputStream(f, append)
    override suspend fun createDirectory(name: String): VirtualFile = TestFile(File(f, name).also { it.mkdirs() })
    override suspend fun createFile(name: String): VirtualFile = TestFile(File(f, name).also { it.createNewFile() })
    override suspend fun rename(newName: String): VirtualFile = TestFile(File(f.parentFile, newName).also { f.renameTo(it) })
    override suspend fun delete() { f.deleteRecursively() }
}

class ArchiveWritersTest {

    private fun workspace(): Triple<File, File, File> {
        val dir = Files.createTempDirectory("omni").toFile().apply { deleteOnExit() }
        val src = File(dir, "a.txt").apply { writeText("hello archive") }
        val out = File(dir, "out").apply { mkdirs() }
        return Triple(dir, src, out)
    }

    @Test fun sevenZ_withPassword_roundTripsAndRefusesWithoutIt() = runBlocking<Unit> {
        val (dir, src, out) = workspace()
        ArchiveWriters.create("7z", listOf(TestFile(src)), TestFile(out), "x.7z", "pw".toCharArray(), dir) { }

        SevenZFile(File(out, "x.7z"), "pw".toCharArray()).use { z ->
            val e = z.nextEntry
            assertEquals("a.txt", e.name)
            val buf = ByteArray(e.size.toInt())
            z.read(buf)
            assertEquals("hello archive", String(buf))
        }
        assertThrows(IOException::class.java) {
            SevenZFile(File(out, "x.7z")).use { z -> z.nextEntry; z.read() }
        }
    }

    @Test fun zip_withPassword_isAesEncrypted() = runBlocking<Unit> {
        val (dir, src, out) = workspace()
        ArchiveWriters.create("zip", listOf(TestFile(src)), TestFile(out), "x.zip", "pw".toCharArray(), dir) { }

        val zip = ZipFile(File(out, "x.zip"), "pw".toCharArray())
        assertTrue(zip.isEncrypted)
        zip.getInputStream(zip.getFileHeader("a.txt")).use { assertEquals("hello archive", it.readBytes().decodeToString()) }
    }

    @Test fun zip_withoutPassword_isPlain() = runBlocking<Unit> {
        val (dir, src, out) = workspace()
        ArchiveWriters.create("zip", listOf(TestFile(src)), TestFile(out), "x.zip", null, dir) { }
        assertTrue(!ZipFile(File(out, "x.zip")).isEncrypted)
    }
}
