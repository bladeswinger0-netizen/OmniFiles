package com.omnifiles.core.net

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection as SmbConnection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * SMB2/SMB3 only. SMB1 is deprecated and insecure, so it is intentionally not supported.
 * Each operation asks the server for the narrowest access it needs (SMBJ's FAQ: broad masks such as GENERIC_READ are
 * refused by servers with strict permissions).
 */
internal class SmbClient(conn: Connection) : RemoteClient {
    private val client: SMBClient
    private val connection: SmbConnection
    private val session: Session
    private val share: DiskShare

    init {
        require(conn.share.isNotBlank()) { "Enter the share name" }
        val cfg = SmbConfig.builder().withTimeout(30, TimeUnit.SECONDS).withSoTimeout(60, TimeUnit.SECONDS).build()
        client = SMBClient(cfg)
        try {
            connection = client.connect(conn.host, conn.port)
            val auth = if (conn.username.isBlank()) AuthenticationContext.anonymous()
            else AuthenticationContext(conn.username, conn.password.toCharArray(), conn.domain)
            session = connection.authenticate(auth)
            share = session.connectShare(conn.share) as DiskShare
        } catch (e: Exception) {
            runCatching { client.close() }
            throw map(e)
        }
    }

    override val alive get() = connection.isConnected

    private fun p(path: String) = path.trim('/').replace('/', '\\')

    private fun map(e: Exception): IOException = when {
        e is IOException -> e
        e is SMBApiException && (e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND) ->
            FileNotFoundException(e.message)
        e is SMBApiException && e.status == NtStatus.STATUS_LOGON_FAILURE -> IOException("Authentication failed: check the username and password", e)
        else -> IOException(e.message ?: e.javaClass.simpleName, e)
    }

    private inline fun <T> guarded(block: () -> T): T = try { block() } catch (e: Exception) { throw map(e) }

    private fun isDir(attrs: Long) = (attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L

    override fun list(path: String): List<RemoteEntry> = guarded {
        share.list(p(path))
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { RemoteEntry(it.fileName, isDir(it.fileAttributes), it.endOfFile, it.changeTime.toEpochMillis()) }
    }

    override fun stat(path: String): RemoteEntry? = try {
        val info = share.getFileInformation(p(path))
        RemoteEntry(
            path.substringAfterLast('/'),
            isDir(info.basicInformation.fileAttributes),
            info.standardInformation.endOfFile,
            info.basicInformation.changeTime.toEpochMillis(),
        )
    } catch (e: Exception) {
        val m = map(e)
        if (m is FileNotFoundException) null else throw m
    }

    override fun open(path: String): InputStream = guarded {
        val f = share.openFile(p(path), setOf(AccessMask.FILE_READ_DATA), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        object : FilterInputStream(f.inputStream) {
            override fun close() { try { super.close() } finally { f.close() } }
        }
    }

    override fun create(path: String, append: Boolean): OutputStream = guarded {
        val f = share.openFile(
            p(path), setOf(AccessMask.FILE_WRITE_DATA, AccessMask.FILE_APPEND_DATA), null, SMB2ShareAccess.ALL,
            if (append) SMB2CreateDisposition.FILE_OPEN_IF else SMB2CreateDisposition.FILE_OVERWRITE_IF, null,
        )
        val out = f.getOutputStream(append)
        object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() { try { super.close() } finally { f.close() } }
        }
    }

    override fun mkdir(path: String) = guarded { share.mkdir(p(path)) }

    override fun rename(from: String, to: String) = guarded {
        share.open(
            p(from), setOf(AccessMask.DELETE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        ).use { it.rename(p(to)) }
    }

    override fun delete(path: String, isDir: Boolean) = guarded {
        if (isDir) share.rmdir(p(path), true) else share.rm(p(path))
    }

    override fun close() { runCatching { share.close(); session.close(); connection.close(); client.close() } }
}
