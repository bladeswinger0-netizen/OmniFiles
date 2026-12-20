package com.omnifiles.core.net

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * Trust-on-first-use host key pinning. The key is checked during the handshake, BEFORE any password or
 * key is sent, so credentials never reach an impostor. [onSeen] receives the fingerprint of whatever the server offers.
 */
internal class PinnedHostKeys(private val pinned: String?, private val onSeen: (String) -> Unit = {}) : HostKeyRepository {

    override fun check(host: String?, key: ByteArray): Int {
        val fp = fingerprint(key)
        onSeen(fp)
        return when {
            pinned == null -> HostKeyRepository.NOT_INCLUDED
            pinned == fp -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "omnifiles"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    companion object {
        fun fingerprint(key: ByteArray): String =
            "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))
    }
}

internal class SftpClient(private val conn: Connection) : RemoteClient {
    private val session: Session

    init {
        val jsch = JSch()
        if (conn.privateKey.isNotBlank()) {
            jsch.addIdentity(
                "omni-${conn.id}", conn.privateKey.toByteArray(), null,
                conn.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(),
            )
        }
        val s = jsch.getSession(conn.username, conn.host, conn.port)
        s.setHostKeyRepository(PinnedHostKeys(conn.hostFingerprint.ifEmpty { null }))
        s.setConfig("StrictHostKeyChecking", "yes")
        if (conn.password.isNotEmpty()) s.setPassword(conn.password.toByteArray())
        s.setServerAliveInterval(15_000)
        try {
            s.connect(15_000)
        } catch (e: JSchException) {
            throw IOException(friendly(e), e)
        }
        session = s
    }

    override val alive get() = session.isConnected

    private fun openChannel(): ChannelSftp {
        val ch = session.openChannel("sftp") as ChannelSftp
        try { ch.connect(15_000) } catch (e: JSchException) { ch.disconnect(); throw IOException(friendly(e), e) }
        return ch
    }

    /** Each operation gets its own channel on the shared session, so transfers don't block browsing. */
    private inline fun <T> withChannel(block: (ChannelSftp) -> T): T {
        val ch = openChannel()
        try {
            return block(ch)
        } catch (e: SftpException) {
            throw mapSftp(e)
        } finally {
            ch.disconnect()
        }
    }

    override fun list(path: String): List<RemoteEntry> = withChannel { ch ->
        ch.ls(path).filterIsInstance<ChannelSftp.LsEntry>()
            .filter { it.filename != "." && it.filename != ".." }
            .map { e ->
                val a = e.attrs
                val dir = a.isDir || (a.isLink && runCatching { ch.stat(join(path, e.filename)).isDir }.getOrDefault(false))
                RemoteEntry(e.filename, dir, a.size, a.mTime * 1000L)
            }
    }

    override fun stat(path: String): RemoteEntry? = try {
        withChannel { ch ->
            val a = ch.stat(path)
            RemoteEntry(path.substringAfterLast('/'), a.isDir, a.size, a.mTime * 1000L)
        }
    } catch (e: FileNotFoundException) {
        null
    }

    override fun open(path: String): InputStream {
        val ch = openChannel()
        return try {
            val input = ch.get(path)
            object : FilterInputStream(input) {
                override fun close() { try { super.close() } finally { ch.disconnect() } }
            }
        } catch (e: Exception) {
            ch.disconnect(); throw if (e is SftpException) mapSftp(e) else e
        }
    }

    override fun create(path: String, append: Boolean): OutputStream {
        val ch = openChannel()
        return try {
            val out = ch.put(path, if (append) ChannelSftp.APPEND else ChannelSftp.OVERWRITE)
            object : FilterOutputStream(out) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() { try { super.close() } finally { ch.disconnect() } }
            }
        } catch (e: Exception) {
            ch.disconnect(); throw if (e is SftpException) mapSftp(e) else e
        }
    }

    override fun mkdir(path: String) = withChannel { it.mkdir(path) }
    override fun rename(from: String, to: String) = withChannel { it.rename(from, to) }
    override fun delete(path: String, isDir: Boolean) = withChannel { rm(it, path, isDir) }

    private fun rm(ch: ChannelSftp, path: String, isDir: Boolean) {
        if (!isDir) { ch.rm(path); return }
        for (e in ch.ls(path).filterIsInstance<ChannelSftp.LsEntry>()) {
            if (e.filename == "." || e.filename == "..") continue
            rm(ch, join(path, e.filename), e.attrs.isDir)
        }
        ch.rmdir(path)
    }

    override fun close() { runCatching { session.disconnect() } }

    private fun mapSftp(e: SftpException): IOException =
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) FileNotFoundException(e.message) else IOException(e.message, e)

    companion object {
        private fun friendly(e: JSchException): String = when {
            e.message.orEmpty().contains("Auth", ignoreCase = true) -> "Authentication failed: check the username, password or key"
            e.message.orEmpty().contains("HostKey has been changed", ignoreCase = true) ->
                "The server's identity changed since you trusted it. If this is unexpected, someone may be intercepting the connection"
            e.message.orEmpty().contains("UnknownHostKey", ignoreCase = true) -> "The server isn't trusted yet"
            else -> e.message ?: "SSH connection failed"
        }

        /** Reads the server's host key fingerprint WITHOUT authenticating (the handshake is rejected right after the key exchange). */
        fun probeHostKey(host: String, port: Int): String {
            var seen: String? = null
            val s = JSch().getSession("probe", host, port)
            s.setHostKeyRepository(PinnedHostKeys(null) { seen = it })
            s.setConfig("StrictHostKeyChecking", "yes")
            try {
                s.connect(10_000)
            } catch (_: JSchException) {
                // expected: an untrusted key is rejected before authentication
            } finally {
                s.disconnect()
            }
            return seen ?: throw IOException("Couldn't read the server's host key. Check the address and port.")
        }
    }
}
