package com.omnifiles.core.net

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ConnKind(val label: String, val defaultPort: Int) {
    SFTP("SFTP (SSH)", 22),
    SMB("SMB (Windows / NAS share)", 445),
    WEBDAV("WebDAV (HTTPS)", 443);
}

/**
 * A saved server. Secrets live in the same record because the whole file is encrypted
 * with an Android Keystore key (see [ConnectionRepository]).
 */
@Serializable
data class Connection(
    val id: String = UUID.randomUUID().toString(),
    val kind: ConnKind,
    val name: String,
    val host: String,
    val port: Int = kind.defaultPort,
    val username: String = "",
    val password: String = "",
    val privateKey: String = "",   // SFTP: PEM / OpenSSH private key text
    val passphrase: String = "",
    val share: String = "",        // SMB share name
    val domain: String = "",       // SMB domain
    val basePath: String = "",     // folder to start in (SFTP/SMB) or WebDAV base path
    val hostFingerprint: String = "", // SFTP: pinned "SHA256:..." host key
) {
    /** Where browsing starts. WebDAV paths are relative to [basePath], which the client prepends itself. */
    val rootPath: String
        get() = if (kind == ConnKind.WEBDAV) "/" else "/" + basePath.trim('/')

    /** Never let secrets reach logs. */
    override fun toString() = "Connection($kind $name @ $host)"
}
