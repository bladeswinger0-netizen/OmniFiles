package com.omnifiles.core.net

import com.jcraft.jsch.HostKeyRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

/** Not a real cipher: just proves nothing readable is written to disk. */
private class ScrambleBox : SecretBox {
    override fun encrypt(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }
    override fun decrypt(blob: ByteArray) = encrypt(blob)
}

/** In-memory server: a map of path -> bytes, null meaning "folder". */
private class FakeClient : RemoteClient {
    val tree = sortedMapOf<String, ByteArray?>("/" to null, "/docs" to null, "/docs/a.txt" to "hello".toByteArray())
    override val alive = true
    override fun list(path: String) = tree.keys.filter { it != path && it.substringBeforeLast('/').ifEmpty { "/" } == path }
        .map { RemoteEntry(it.substringAfterLast('/'), tree[it] == null, tree[it]?.size?.toLong() ?: 0, 0) }
    override fun stat(path: String) = if (path in tree) RemoteEntry(path.substringAfterLast('/'), tree[path] == null, tree[path]?.size?.toLong() ?: 0, 0) else null
    override fun open(path: String): InputStream = ByteArrayInputStream(tree[path] ?: throw FileNotFoundException(path))
    override fun create(path: String, append: Boolean): OutputStream = object : ByteArrayOutputStream() {
        override fun close() { super.close(); tree[path] = toByteArray() }
    }
    override fun mkdir(path: String) { tree[path] = null }
    override fun rename(from: String, to: String) {
        tree.keys.filter { it == from || it.startsWith("$from/") }.forEach { k -> tree[to + k.removePrefix(from)] = tree.remove(k) }
    }
    override fun delete(path: String, isDir: Boolean) { tree.keys.filter { it == path || it.startsWith("$path/") }.forEach { tree.remove(it) } }
    override fun close() {}
}

class NetTest {

    @Before fun jvmXml() { NetXml.parserFactory = { KXmlParser() } }

    private fun repo(file: File = File(Files.createTempDirectory("omni-net").toFile(), "c.bin")) = ConnectionRepository(file, ScrambleBox())

    // ------------------------------------------------------------ encrypted store

    @Test fun connections_areEncryptedAtRestAndSurviveRestart() {
        val file = File(Files.createTempDirectory("omni-net").toFile(), "c.bin")
        val c = Connection(kind = ConnKind.SFTP, name = "NAS", host = "nas.local", username = "me", password = "hunter2")
        repo(file).upsert(c)

        assertFalse("password must not be readable on disk", file.readBytes().decodeToString().contains("hunter2"))
        val reloaded = repo(file).connections.value.single()
        assertEquals("hunter2", reloaded.password)
        assertEquals("NAS", reloaded.name)
    }

    @Test fun repository_deleteAndCorruptFileAreHandled() {
        val file = File(Files.createTempDirectory("omni-net").toFile(), "c.bin")
        val r = repo(file)
        val c = Connection(kind = ConnKind.WEBDAV, name = "Cloud", host = "cloud.example")
        r.upsert(c)
        r.delete(c.id)
        assertTrue(r.connections.value.isEmpty())

        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertTrue("an unreadable file is set aside, not fatal", repo(file).connections.value.isEmpty())
        assertTrue(File(file.path + ".bad").exists())
    }

    @Test fun connection_toStringNeverLeaksSecrets() {
        val s = Connection(kind = ConnKind.SMB, name = "Share", host = "h", password = "topsecret", passphrase = "pp").toString()
        assertFalse(s.contains("topsecret")); assertFalse(s.contains("pp)"))
    }

    // ------------------------------------------------------------ remote files

    private fun provider(): Pair<RemoteProvider, Connection> {
        val r = repo()
        val conn = Connection(kind = ConnKind.SFTP, name = "Server", host = "h", basePath = "/")
        r.upsert(conn)
        val fake = FakeClient()
        return RemoteProvider("sftp", ConnKind.SFTP, r, ClientPool { fake }) to conn
    }

    @Test fun remote_browseReadWriteRenameDelete() = runBlocking<Unit> {
        val (p, conn) = provider()
        val root = p.roots().single()
        assertEquals("Server", root.name)
        assertNull("can't navigate above the start folder", root.parent)

        val docs = root.list().single()
        assertTrue(docs.isDirectory)
        assertEquals("sftp:${conn.id}/docs", docs.id)

        val file = docs.list().single()
        assertEquals("hello", file.openInput().use { it.readBytes().decodeToString() })

        val created = docs.createFile("b.txt")
        created.openOutput(false).use { it.write("new".toByteArray()) }
        assertEquals("new", created.openInput().use { it.readBytes().decodeToString() })

        val renamed = created.rename("c.txt")
        assertEquals("c.txt", renamed.name)
        renamed.delete()
        assertEquals(listOf("a.txt"), docs.list().map { it.name })
    }

    @Test fun remote_resolveAndServerSideMove() = runBlocking<Unit> {
        val (p, conn) = provider()
        val a = p.resolve("${conn.id}/docs/a.txt")!!
        assertEquals("a.txt", a.name)
        assertEquals("docs", a.parent!!.name)

        val root = p.roots().single()
        val moved = a.moveTo(root)
        assertEquals("sftp:${conn.id}/a.txt", moved!!.id)
        assertNull(p.resolve("${conn.id}/docs/a.txt"))
        assertNull(p.resolve("unknown-connection/x"))
    }

    // ------------------------------------------------------------ host key pinning

    @Test fun hostKeys_areCheckedAgainstThePinnedFingerprint() {
        val key = byteArrayOf(1, 2, 3, 4)
        var seen = ""
        val fp = PinnedHostKeys.fingerprint(key)
        assertTrue(fp.startsWith("SHA256:"))
        assertEquals(HostKeyRepository.NOT_INCLUDED, PinnedHostKeys(null) { seen = it }.check("h", key))
        assertEquals(fp, seen)
        assertEquals(HostKeyRepository.OK, PinnedHostKeys(fp).check("h", key))
        assertEquals(HostKeyRepository.CHANGED, PinnedHostKeys(fp).check("h", byteArrayOf(9, 9)))
    }

    // ------------------------------------------------------------ WebDAV parsing

    @Test fun webdav_multiStatusIsParsedAndSelfIsSkipped() {
        val xml = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">
          <d:response><d:href>/dav/files/me/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
          <d:response><d:href>/dav/files/me/My%20Notes.txt</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>42</d:getcontentlength><d:getlastmodified>Wed, 01 Jan 2025 10:00:00 GMT</d:getlastmodified></d:prop></d:propstat></d:response>
          <d:response><d:href>/dav/files/me/Photos/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
        </d:multistatus>""".replace(Regex(">\\s+<"), "><")
        val entries = WebDavParser.parse(ByteArrayInputStream(xml.toByteArray()), "/dav/files/me/")
        assertEquals(listOf("My Notes.txt", "Photos"), entries.map { it.name })
        assertFalse(entries[0].isDir)
        assertEquals(42L, entries[0].size)
        assertEquals(1735725600000L, entries[0].modified)
        assertTrue(entries[1].isDir)
    }
}
