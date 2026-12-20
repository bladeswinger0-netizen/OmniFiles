package com.omnifiles.feature.archive

import com.omnifiles.core.fs.ArchivePasswordException
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Date

class ArchivePasswordTest {

    private fun tmp(name: String) = File(Files.createTempDirectory("omni").toFile().apply { deleteOnExit() }, name)

    private fun encryptedZip(): File {
        val src = tmp("a.txt").apply { writeText("secret zip") }
        val zip = tmp("x.zip")
        ZipFile(zip, "pw".toCharArray()).addFile(
            src, ZipParameters().apply { setEncryptFiles(true); setEncryptionMethod(EncryptionMethod.AES) }
        )
        return zip
    }

    private fun encrypted7z(): File {
        val f = tmp("x.7z")
        SevenZOutputFile(f, "pw".toCharArray()).use { sz ->
            val e = SevenZArchiveEntry().apply { name = "a.txt"; lastModifiedDate = Date() }
            sz.putArchiveEntry(e)
            sz.write("secret 7z".toByteArray())
            sz.closeArchiveEntry()
        }
        return f
    }

    @Test fun zip_askForPasswordThenRejectWrongThenAcceptRight() {
        val zip = encryptedZip()
        assertFalse(assertThrows(ArchivePasswordException::class.java) { ArchiveReaders.open(zip, "x.zip", null) }.wrong)
        assertTrue(assertThrows(ArchivePasswordException::class.java) { ArchiveReaders.open(zip, "x.zip", "nope") }.wrong)
        ArchiveReaders.open(zip, "x.zip", "pw").use { r ->
            assertEquals(listOf("a.txt"), r.entries.map { it.path })
            assertEquals("secret zip", r.open("a.txt").use { it.readBytes().decodeToString() })
        }
    }

    @Test fun sevenZ_askForPasswordThenRejectWrongThenAcceptRight() {
        val f = encrypted7z()
        assertFalse(assertThrows(ArchivePasswordException::class.java) { ArchiveReaders.open(f, "x.7z", null) }.wrong)
        assertTrue(assertThrows(ArchivePasswordException::class.java) { ArchiveReaders.open(f, "x.7z", "nope") }.wrong)
        ArchiveReaders.open(f, "x.7z", "pw").use { r ->
            assertEquals("secret 7z", r.open("a.txt").use { it.readBytes().decodeToString() })
        }
    }

    @Test fun plainZip_neverAsksForAPassword() {
        val src = tmp("a.txt").apply { writeText("plain") }
        val zip = tmp("p.zip")
        ZipFile(zip).addFile(src)
        ArchiveReaders.open(zip, "p.zip", null).use { assertEquals(listOf("a.txt"), it.entries.map { e -> e.path }) }
    }
}
