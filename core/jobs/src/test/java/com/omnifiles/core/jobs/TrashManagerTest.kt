package com.omnifiles.core.jobs

import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.VirtualFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

private class LocalTestFile(private val f: File) : VirtualFile {
    override val id get() = "local:${f.absolutePath}"
    override val name: String get() = f.name
    override val isDirectory get() = f.isDirectory
    override val size get() = f.length()
    override val lastModified get() = f.lastModified()
    override val mimeType: String? get() = null
    override val localFile: File get() = f
    override val parent: VirtualFile? get() = null
    override val capabilities get() = setOf(Capability.READ, Capability.WRITE)
    override suspend fun list(): List<VirtualFile> = emptyList()
    override suspend fun openInput() = f.inputStream()
    override suspend fun openOutput(append: Boolean) = FileOutputStream(f, append)
    override suspend fun createDirectory(name: String): VirtualFile = this
    override suspend fun createFile(name: String): VirtualFile = this
    override suspend fun rename(newName: String): VirtualFile = this
    override suspend fun delete() { f.deleteRecursively() }
}

class TrashManagerTest {
    private val volume = Files.createTempDirectory("omni-vol").toFile().apply { deleteOnExit() }
    private var now = 1_000_000L
    private val trash = TrashManager({ listOf(volume) }, { now })

    private fun file(name: String, text: String = "data") = File(volume, name).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun trashAndRestore_roundTrip() {
        val f = file("docs/a.txt", "hello")
        trash.trash(LocalTestFile(f))
        assertFalse(f.exists())
        val e = trash.entries().single()
        assertEquals("a.txt", e.name)
        assertEquals(5L, e.size)

        val back = trash.restore(e)
        assertEquals(f.absolutePath, back.absolutePath)
        assertEquals("hello", back.readText())
        assertTrue(trash.entries().isEmpty())
    }

    @Test fun restore_doesNotOverwriteSomethingNewAtTheOriginalPath() {
        val f = file("a.txt", "old")
        trash.trash(LocalTestFile(f))
        file("a.txt", "new")
        val back = trash.restore(trash.entries().single())
        assertEquals("a (1).txt", back.name)
        assertEquals("new", File(volume, "a.txt").readText())
        assertEquals("old", back.readText())
    }

    @Test fun folders_moveWithTheirContent() {
        file("proj/x/1.txt"); file("proj/2.txt")
        trash.trash(LocalTestFile(File(volume, "proj")))
        val e = trash.entries().single()
        assertTrue(e.isDir)
        trash.restore(e)
        assertTrue(File(volume, "proj/x/1.txt").exists())
    }

    @Test fun purgeOlderThan_removesOnlyExpiredItems() {
        trash.trash(LocalTestFile(file("old.txt")))
        now += 40L * 24 * 3600 * 1000
        trash.trash(LocalTestFile(file("new.txt")))
        assertEquals(1, trash.purgeOlderThan(TrashManager.RETENTION_MS))
        assertEquals(listOf("new.txt"), trash.entries().map { it.name })
    }

    @Test fun canTrash_refusesVolumeRootAndTheBinItself() {
        file("a.txt")
        assertTrue(trash.canTrash(LocalTestFile(File(volume, "a.txt"))))
        assertFalse(trash.canTrash(LocalTestFile(volume)))
        trash.trash(LocalTestFile(File(volume, "a.txt")))
        assertFalse(trash.canTrash(LocalTestFile(trash.entries().single().storedFile)))
    }

    @Test fun empty_clearsEverything() {
        trash.trash(LocalTestFile(file("a.txt")))
        trash.trash(LocalTestFile(file("b.txt")))
        assertEquals(2, trash.empty())
        assertTrue(trash.entries().isEmpty())
    }
}
