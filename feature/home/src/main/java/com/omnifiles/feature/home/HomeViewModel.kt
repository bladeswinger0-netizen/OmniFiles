package com.omnifiles.feature.home

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.net.ConnKind
import com.omnifiles.core.net.Connection
import com.omnifiles.core.net.ConnectionRepository
import com.omnifiles.core.net.ConnectionTester
import com.omnifiles.core.net.SafRoot
import com.omnifiles.core.net.SafStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StorageCard(val rootId: String, val label: String, val used: Long, val total: Long)

sealed interface EditorState {
    data object Idle : EditorState
    data object Testing : EditorState
    /** SFTP: the server's identity must be confirmed once before anything secret is sent. */
    data class NeedsTrust(val fingerprint: String) : EditorState
    data class Error(val message: String) : EditorState
    data object Saved : EditorState
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val provider: FileProvider,
    private val repo: ConnectionRepository,
    private val saf: SafStore,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    val connections: StateFlow<List<Connection>> = repo.connections
    val safRoots: StateFlow<List<SafRoot>> = saf.roots

    private val _storage = MutableStateFlow<List<StorageCard>>(emptyList())
    val storage: StateFlow<List<StorageCard>> = _storage.asStateFlow()

    private val _editor = MutableStateFlow<EditorState>(EditorState.Idle)
    val editor: StateFlow<EditorState> = _editor.asStateFlow()

    init { refreshStorage() }

    fun refreshStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            _storage.value = provider.roots().mapNotNull { r ->
                val dir = r.localFile ?: return@mapNotNull null
                runCatching {
                    val s = StatFs(dir.path)
                    StorageCard(r.id, r.name, s.totalBytes - s.availableBytes, s.totalBytes)
                }.getOrNull()
            }
        }
    }

    fun resetEditor() { _editor.value = EditorState.Idle }

    /** Validates a server (and, for SFTP, pins its host key once the user confirmed it) before saving. */
    fun testAndSave(draft: Connection, trustedFingerprint: String? = null) {
        viewModelScope.launch {
            _editor.value = EditorState.Testing
            try {
                var conn = normalize(draft)
                if (conn.kind == ConnKind.SFTP && conn.hostFingerprint.isEmpty()) {
                    val fp = trustedFingerprint ?: run {
                        _editor.value = EditorState.NeedsTrust(ConnectionTester.probeSftpHostKey(conn.host, conn.port))
                        return@launch
                    }
                    conn = conn.copy(hostFingerprint = fp)
                }
                ConnectionTester.test(conn, ctx.cacheDir)
                repo.upsert(conn)
                _editor.value = EditorState.Saved
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _editor.value = EditorState.Error(e.message ?: "Connection failed")
            }
        }
    }

    fun delete(c: Connection) = repo.delete(c.id)

    fun addSaf(uri: Uri) { runCatching { saf.add(uri) } }
    fun removeSaf(r: SafRoot) = saf.remove(r)

    private fun normalize(c: Connection): Connection {
        var host = c.host.trim()
        var base = c.basePath.trim()
        require(!host.startsWith("http://", ignoreCase = true)) { "HTTPS is required: your password would be sent unencrypted over http://" }
        host = host.removePrefix("https://").removePrefix("HTTPS://")
        if ('/' in host) {
            if (base.isEmpty()) base = host.substringAfter('/')
            host = host.substringBefore('/')
        }
        require(host.isNotBlank()) { "Enter the server address" }
        require(c.name.isNotBlank()) { "Give the connection a name" }
        if (c.kind == ConnKind.SFTP) require(c.username.isNotBlank()) { "Enter the username" }
        if (c.kind == ConnKind.SMB) require(c.share.isNotBlank()) { "Enter the share name" }
        return c.copy(name = c.name.trim(), host = host, basePath = base, username = c.username.trim())
    }
}
