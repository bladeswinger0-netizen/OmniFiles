package com.omnifiles.core.vault

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.GeneralSecurityException

class VaultTest {
    private val dir = Files.createTempDirectory("omni-vault").toFile().apply { deleteOnExit() }
    private var now = 1_000L

    private val vault: Vault = run {
        StreamingAeadConfig.register(); AeadConfig.register()
        val sa = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM_HKDF_1MB")).getPrimitive(RegistryConfiguration.get(), StreamingAead::class.java)
        val ad = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM")).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        Vault(dir, sa, ad) { now++ }
    }

    private fun add(name: String, data: ByteArray, mime: String? = "text/plain") = vault.add(name, mime, ByteArrayInputStream(data))
    private fun read(e: VaultEntry) = ByteArrayOutputStream().also { vault.export(e, it) }.toByteArray()

    @Test fun roundTrip_smallAndMultiSegmentFiles() {
        val small = "secret notes".toByteArray()
        val big = ByteArray(3 * 1024 * 1024 + 123) { (it * 31).toByte() } // spans several 1 MB segments
        val a = add("notes.txt", small); val b = add("movie.mp4", big, "video/mp4")
        assertEquals(small.toList(), read(a).toList())
        assertEquals(big.toList(), read(b).toList())
        assertTrue(vault.verify(a) && vault.verify(b))
        assertEquals(listOf("movie.mp4", "notes.txt"), vault.list().map { it.name })
    }

    @Test fun nothingReadableIsStoredOnDisk() {
        val e = add("passport-scan.jpg", "TOP-SECRET-CONTENT".repeat(50).toByteArray(), "image/jpeg")
        val raw = dir.listFiles()!!.joinToString("") { it.readBytes().decodeToString(throwOnInvalidSequence = false) }
        assertFalse("content", raw.contains("TOP-SECRET-CONTENT"))
        assertFalse("name", raw.contains("passport"))
        assertTrue(dir.listFiles()!!.any { it.name == "${e.id}.bin" })
    }

    @Test fun tamperingIsDetected() {
        val e = add("a.bin", ByteArray(5000) { 7 })
        val f = File(dir, "${e.id}.bin")
        val bytes = f.readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte(); f.writeBytes(bytes)
        assertFalse(vault.verify(e))
        assertThrows(IOException::class.java) { read(e) }
    }

    @Test fun aCiphertextCannotBeSwappedUnderAnotherEntry() {
        val a = add("a.txt", "AAAA".repeat(500).toByteArray()); val b = add("b.txt", "BBBB".repeat(500).toByteArray())
        File(dir, "${b.id}.bin").writeBytes(File(dir, "${a.id}.bin").readBytes())
        assertFalse("b now points at a's ciphertext", vault.verify(b))
    }

    @Test fun deleteRemovesTheFileAndTheIndexEntry() {
        val e = add("x.txt", "x".toByteArray())
        vault.delete(e)
        assertTrue(vault.list().isEmpty()); assertFalse(File(dir, "${e.id}.bin").exists())
    }

    @Test fun aDamagedIndexIsReportedNotSilentlyReset() {
        add("x.txt", "x".toByteArray())
        File(dir, "index.bin").writeBytes(byteArrayOf(1, 2, 3))
        assertThrows(GeneralSecurityException::class.java) { vault.list() }
        assertTrue("encrypted files are still there", dir.listFiles()!!.any { it.name.endsWith(".bin") && it.name != "index.bin" })
    }

    @Test fun aFailedAddLeavesNoPartialFile() {
        val before = dir.listFiles()!!.size
        assertThrows(IOException::class.java) {
            vault.add("bad", null, object : java.io.InputStream() { override fun read() = throw IOException("boom") })
        }
        assertEquals(before, dir.listFiles()!!.size)
    }
}
