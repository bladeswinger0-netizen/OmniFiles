package com.omnifiles.feature.vault

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.vault.VaultEntry
import com.omnifiles.core.vault.VaultStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class VaultViewModel @Inject constructor(
    private val store: VaultStore,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()
    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun consumeMessage() { _message.value = null }
    fun clearPreviews() = store.clearPreviews()

    fun unlock() { _unlocked.value = true; refresh() }

    /** Forgets everything decrypted: the list in memory and any preview files. */
    fun lock() {
        _unlocked.value = false
        _entries.value = emptyList()
        store.clearPreviews()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { store.list() }
                .onSuccess { _entries.value = it }
                .onFailure { _message.value = "Couldn't read the vault: ${it.message}" }
        }
    }

    fun add(uris: List<Uri>) {
        viewModelScope.launch {
            _busy.value = true
            var done = 0
            for (uri in uris) {
                runCatching {
                    var name = uri.lastPathSegment ?: "file"
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                    }
                    val input = ctx.contentResolver.openInputStream(uri) ?: error("Can't open $name")
                    store.addStream(name, ctx.contentResolver.getType(uri), input)
                }.onSuccess { done++ }.onFailure { _message.value = "Couldn't add a file: ${it.message}" }
            }
            _busy.value = false
            if (done > 0) _message.value = "Encrypted $done file(s). The originals are untouched."
            refresh()
        }
    }

    fun export(e: VaultEntry, uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                store.exportTo(e, ctx.contentResolver.openOutputStream(uri) ?: error("Can't write there"))
            }.onSuccess { _message.value = "Saved a decrypted copy of ${e.name}" }
                .onFailure { _message.value = "Export failed: ${it.message}" }
            _busy.value = false
        }
    }

    fun delete(e: VaultEntry) {
        viewModelScope.launch {
            runCatching { store.delete(e) }.onFailure { _message.value = "Delete failed: ${it.message}" }
            refresh()
        }
    }

    /** Decrypts to a temporary file and returns the id the viewer understands. Cleared on lock. */
    fun preview(e: VaultEntry, onReady: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { store.preview(e) }
                .onSuccess { onReady("local:${it.absolutePath}") }
                .onFailure { _message.value = "Couldn't open ${e.name}: ${it.message}" }
        }
    }
}
