package com.omnifiles.core.net

import android.webkit.MimeTypeMap
import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal data class RemoteEntry(val name: String, val isDir: Boolean, val size: Long, val modified: Long)

/** One protocol connection. All calls block, so callers run them on an IO dispatcher. */
internal interface RemoteClient : Closeable {
    val alive: Boolean
    fun list(path: String): List<RemoteEntry>
    fun stat(path: String): RemoteEntry?
    fun open(path: String): InputStream
    fun create(path: String, append: Boolean): OutputStream
    fun mkdir(path: String)
    fun rename(from: String, to: String)
    fun delete(path: String, isDir: Boolean)
}

internal fun join(dir: String, name: String) = if (dir == "/" || dir.isEmpty()) "/$name" else "${dir.trimEnd('/')}/$name"

/** One live client per saved server, created on first use and reused; a dropped session is replaced transparently. */
internal class ClientPool(private val factory: (Connection) -> RemoteClient) {
    private val clients = HashMap<String, RemoteClient>()

    @Synchronized
    fun get(conn: Connection): RemoteClient {
        clients[conn.id]?.takeIf { it.alive }?.let { return it }
        clients.remove(conn.id)?.runCatching { close() }
        return factory(conn).also { clients[conn.id] = it }
    }

    @Synchronized
    fun drop(id: String) { clients.remove(id)?.runCatching { close() } }

    /** Runs [op]; if the session went stale, reconnects and retries once. */
    fun <T> run(conn: Connection, op: (RemoteClient) -> T): T = try {
        op(get(conn))
    } catch (e: IOException) {
        if (e is java.io.FileNotFoundException) throw e
        drop(conn.id)
        op(get(conn))
    }
}

/** Serves one protocol (sftp / smb / webdav) for every saved server of that kind. */
class RemoteProvider internal constructor(
    override val scheme: String,
    private val kind: ConnKind,
    internal val repo: ConnectionRepository,
    internal val pool: ClientPool,
) : FileProvider {

    override suspend fun roots(): List<VirtualFile> =
        repo.connections.value.filter { it.kind == kind }.map { rootOf(it) }

    internal fun rootOf(conn: Connection) = RemoteVirtualFile(this, conn, conn.rootPath, RemoteEntry(conn.name, true, 0, 0))

    /** Ids look like "<scheme>:<connectionId>/<remote path>"; this receives everything after the scheme. */
    override suspend fun resolve(path: String): VirtualFile? {
        val conn = repo.get(path.substringBefore('/')) ?: return null
        val remote = "/" + path.substringAfter('/', "")
        val clean = if (remote.length > 1) remote.trimEnd('/') else remote
        if (clean == conn.rootPath) return rootOf(conn)
        val entry = withContext(Dispatchers.IO) { pool.run(conn) { it.stat(clean) } } ?: return null
        return RemoteVirtualFile(this, conn, clean, entry)
    }
}

internal class RemoteVirtualFile(
    private val provider: RemoteProvider,
    internal val conn: Connection,
    private val path: String,
    private val entry: RemoteEntry,
) : VirtualFile {

    private val isRoot get() = path == conn.rootPath
    private val parentPath get() = path.substringBeforeLast('/').ifEmpty { "/" }

    override val id get() = "${provider.scheme}:${conn.id}$path"
    override val name: String get() = if (isRoot) conn.name else path.substringAfterLast('/')
    override val isDirectory get() = entry.isDir
    override val size get() = entry.size
    override val lastModified get() = entry.modified
    override val mimeType: String? get() =
        if (isDirectory) null
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    override val parent: VirtualFile? get() =
        if (isRoot) null else RemoteVirtualFile(provider, conn, parentPath, RemoteEntry(parentPath.substringAfterLast('/'), true, 0, 0))
    override val capabilities get() = setOf(Capability.READ, Capability.WRITE, Capability.DELETE, Capability.RENAME)

    private suspend fun <T> io(op: (RemoteClient) -> T): T = withContext(Dispatchers.IO) { provider.pool.run(conn, op) }
    private fun child(e: RemoteEntry) = RemoteVirtualFile(provider, conn, join(path, e.name), e)

    override suspend fun list(): List<VirtualFile> = io { it.list(path) }.map(::child)
    override suspend fun openInput(): InputStream = io { it.open(path) }
    override suspend fun openOutput(append: Boolean): OutputStream = io { it.create(path, append) }

    override suspend fun createDirectory(name: String): VirtualFile {
        io { it.mkdir(join(path, name)) }
        return child(RemoteEntry(name, true, 0, System.currentTimeMillis()))
    }

    override suspend fun createFile(name: String): VirtualFile {
        io { it.create(join(path, name), false).close() }
        return child(RemoteEntry(name, false, 0, System.currentTimeMillis()))
    }

    override suspend fun rename(newName: String): VirtualFile {
        val target = join(parentPath, newName)
        io { it.rename(path, target) }
        return RemoteVirtualFile(provider, conn, target, entry.copy(name = newName))
    }

    override suspend fun delete() { io { it.delete(path, isDirectory) } }

    /** Server-side move: no download/upload when both ends are the same server. */
    override suspend fun moveTo(dir: VirtualFile): VirtualFile? {
        if (dir !is RemoteVirtualFile || dir.conn.id != conn.id) return null
        val target = join(dir.path, name)
        io { it.rename(path, target) }
        return RemoteVirtualFile(provider, conn, target, entry)
    }
}
