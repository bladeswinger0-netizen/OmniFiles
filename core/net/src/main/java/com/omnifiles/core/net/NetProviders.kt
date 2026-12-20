package com.omnifiles.core.net

import com.omnifiles.core.fs.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object NetProviders {
    fun sftp(repo: ConnectionRepository): FileProvider = RemoteProvider("sftp", ConnKind.SFTP, repo, ClientPool { SftpClient(it) })
    fun smb(repo: ConnectionRepository): FileProvider = RemoteProvider("smb", ConnKind.SMB, repo, ClientPool { SmbClient(it) })
    fun webdav(repo: ConnectionRepository, cacheDir: File): FileProvider =
        RemoteProvider("webdav", ConnKind.WEBDAV, repo, ClientPool { WebDavClient(it, cacheDir) })
}

/** Used by the "add server" screen to validate a connection before saving it. */
object ConnectionTester {

    /** SFTP: fetches the host key fingerprint for the user to confirm. Nothing secret is sent. */
    suspend fun probeSftpHostKey(host: String, port: Int): String =
        withContext(Dispatchers.IO) { SftpClient.probeHostKey(host, port) }

    /** Connects, signs in and lists the start folder. Throws a readable error if anything is wrong. */
    suspend fun test(conn: Connection, cacheDir: File) = withContext(Dispatchers.IO) {
        require(conn.host.isNotBlank()) { "Enter the server address" }
        val client: RemoteClient = when (conn.kind) {
            ConnKind.SFTP -> SftpClient(conn)
            ConnKind.SMB -> SmbClient(conn)
            ConnKind.WEBDAV -> WebDavClient(conn, cacheDir)
        }
        try { client.list(conn.rootPath) } finally { runCatching { client.close() } }
        Unit
    }
}
