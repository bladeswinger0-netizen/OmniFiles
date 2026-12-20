package com.omnifiles.feature.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.ArchivePasswordException
import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.ProviderRegistry
import com.omnifiles.core.fs.VirtualFile
import com.omnifiles.core.jobs.ExifCleaner
import com.omnifiles.core.jobs.JobKind
import com.omnifiles.core.jobs.JobManager
import com.omnifiles.core.jobs.JobResult
import com.omnifiles.core.jobs.TrashManager
import com.omnifiles.core.vault.VaultStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SortBy { NAME, SIZE, DATE }
enum class ViewMode { LIST, GRID }
enum class ClipMode { COPY, CUT }
data class Clipboard(val ids: List<String>, val mode: ClipMode)

/** Shown when an archive needs a password ([wrong] = a previous attempt failed). */
data class PasswordPrompt(val file: VirtualFile, val wrong: Boolean, val extractAfter: Boolean)

data class BrowserState(
    val current: VirtualFile? = null,
    val items: List<VirtualFile> = emptyList(),
    val sortBy: SortBy = SortBy.NAME,
    val viewMode: ViewMode = ViewMode.LIST,
    val showHidden: Boolean = false,
    val selected: Set<String> = emptySet(),
    val clipboard: Clipboard? = null,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val searchActive: Boolean = false,
    val query: String = "",
    val searchResults: List<VirtualFile> = emptyList(),
    val searching: Boolean = false,
    val passwordPrompt: PasswordPrompt? = null,
) {
    val selecting get() = selected.isNotEmpty()
    /** False inside archives (read-only): hides cut/delete/rename/new folder/paste. */
    val writable get() = current?.capabilities?.contains(Capability.WRITE) == true
}

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val provider: FileProvider,
    private val registry: ProviderRegistry,
    private val jobs: JobManager,
    private val trash: TrashManager,
    private val vault: VaultStore,
    private val prefs: BrowserPrefs,
) : ViewModel() {

    private val _state = MutableStateFlow(BrowserState(sortBy = prefs.sortBy, viewMode = prefs.viewMode))
    val state: StateFlow<BrowserState> = _state.asStateFlow()
    private var searchJob: Job? = null

    /** Opens any location by id: a storage volume, a saved server, a cloud/SAF folder, a folder from the analyzer... */
    fun openById(id: String) = viewModelScope.launch {
        val f = runCatching { registry.resolve(id) }.getOrNull()
        if (f == null) {
            _state.update { it.copy(current = null, items = emptyList(), loading = false, error = "That location isn't available right now") }
        } else {
            closeSearch()
            open(f)
        }
    }

    fun open(dir: VirtualFile) = viewModelScope.launch {
        _state.update { it.copy(loading = true, error = null, selected = emptySet()) }
        runCatching { dir.list() }
            .onSuccess { list -> _state.update { it.copy(current = dir, items = sorted(list, it), loading = false) } }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.message) } }
    }

    /** Returns true if it handled the back press. */
    fun back(): Boolean {
        val s = _state.value
        if (s.searchActive) { closeSearch(); return true }
        if (s.selecting) { clearSelection(); return true }
        val parent = s.current?.parent ?: return false
        open(parent)
        return true
    }

    fun isArchive(f: VirtualFile) = !f.isDirectory && registry.isArchive(f)

    /** Returns true if the click was handled here; false means "open this file in a viewer". */
    fun onItemClick(f: VirtualFile): Boolean {
        when {
            _state.value.selecting -> toggleSelect(f)
            f.isDirectory -> open(f)
            isArchive(f) -> openArchive(f)
            else -> return false
        }
        return true
    }

    // ---------------------------------------------------------------- archives

    fun openArchive(f: VirtualFile, password: String? = null, extractAfter: Boolean = false) = viewModelScope.launch {
        _state.update { it.copy(loading = true, passwordPrompt = null) }
        try {
            val root = registry.asFolder(f, password)
            when {
                root == null -> _state.update { it.copy(loading = false) }
                extractAfter -> { _state.update { it.copy(loading = false) }; extractInto(f, root) }
                else -> { closeSearch(); open(root) }
            }
        } catch (e: ArchivePasswordException) {
            _state.update { it.copy(loading = false, passwordPrompt = PasswordPrompt(f, e.wrong, extractAfter)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, message = "Can't open archive: ${e.message}") }
        }
    }

    fun submitPassword(password: String) {
        val p = _state.value.passwordPrompt ?: return
        openArchive(p.file, password, p.extractAfter)
    }

    fun dismissPassword() = _state.update { it.copy(passwordPrompt = null) }

    /** ZArchiver-style "Extract here": unpack into a new folder named after the archive. */
    fun extractHere(file: VirtualFile) { openArchive(file, null, extractAfter = true) }

    private suspend fun extractInto(file: VirtualFile, root: VirtualFile) {
        val cur = _state.value.current ?: return
        val base = file.name.substringBeforeLast('.').removeSuffix(".tar")
        val existing = _state.value.items.map { it.name }.toSet()
        var name = base
        var i = 1
        while (name in existing) name = "$base (${i++})"
        runCatching { cur.createDirectory(name) }
            .onSuccess { dir -> runJob(JobKind.COPY, root.list().map { it.id }, dir.id) }
            .onFailure { e -> _state.update { it.copy(message = e.message) } }
    }

    /** [format] is "zip" or "7z"; a non-empty [password] turns on AES-256. */
    fun compressSelected(name: String, format: String, password: String) {
        val s = _state.value
        val dest = s.current ?: return
        val ext = if (format == "7z") ".7z" else ".zip"
        val fullName = if (name.endsWith(ext, ignoreCase = true)) name else name + ext
        runJob(JobKind.COMPRESS, s.selected.toList(), dest.id, fullName, format, password.takeIf { it.isNotEmpty() }?.toCharArray())
    }

    // ---------------------------------------------------------------- selection / clipboard

    fun toggleSelect(f: VirtualFile) = _state.update {
        it.copy(selected = if (f.id in it.selected) it.selected - f.id else it.selected + f.id)
    }

    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }

    fun setSort(by: SortBy) {
        prefs.sortBy = by
        _state.update { it.copy(sortBy = by, items = sorted(it.items, it.copy(sortBy = by))) }
    }

    fun setViewMode(mode: ViewMode) {
        prefs.viewMode = mode
        _state.update { it.copy(viewMode = mode) }
    }

    fun refresh() { _state.value.current?.let { open(it) } }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    fun canMoveToVault(f: VirtualFile) = f.localFile?.isFile == true

    /** Encrypts each file into the vault, proves the copy decrypts correctly, and only then deletes the original. */
    fun moveSelectedToVault() {
        val s = _state.value
        val files = s.items.filter { it.id in s.selected }.mapNotNull { it.localFile }.filter { it.isFile }
        viewModelScope.launch(Dispatchers.IO) {
            var done = 0
            var failed = 0
            for (f in files) {
                val ok = runCatching {
                    val e = vault.addFile(f)
                    if (!vault.verify(e)) { vault.delete(e); error("the encrypted copy didn't verify") }
                    check(f.delete()) { "couldn't remove the original" }
                }.isSuccess
                if (ok) done++ else failed++
            }
            val msg = "Moved $done file(s) to the vault" + if (failed > 0) ", $failed failed (their originals are untouched)" else ""
            _state.update { it.copy(selected = emptySet(), message = msg) }
            refresh()
        }
    }

    fun canCleanMetadata(f: VirtualFile) = f.localFile?.let { ExifCleaner.canClean(it) } == true

    /** Saves "name (clean).jpg" copies without location, camera and date information. Originals are untouched. */
    fun cleanPhotoMetadata() {
        val s = _state.value
        val files = s.items.filter { it.id in s.selected }.mapNotNull { it.localFile }.filter { ExifCleaner.canClean(it) }
        viewModelScope.launch(Dispatchers.IO) {
            var cleaned = 0; var none = 0; var failed = 0
            for (f in files) {
                runCatching { ExifCleaner.clean(f) }.onSuccess { if (it == null) none++ else cleaned++ }.onFailure { failed++ }
            }
            val msg = buildString {
                append("Saved $cleaned cleaned cop${if (cleaned == 1) "y" else "ies"}")
                if (none > 0) append(", $none had no private metadata")
                if (failed > 0) append(", $failed failed")
            }
            _state.update { it.copy(selected = emptySet(), message = msg) }
            refresh()
        }
    }

    fun copySelected() = setClipboard(ClipMode.COPY)
    fun cutSelected() = setClipboard(ClipMode.CUT)
    fun clearClipboard() = _state.update { it.copy(clipboard = null) }

    private fun setClipboard(mode: ClipMode) = _state.update {
        it.copy(clipboard = Clipboard(it.selected.toList(), mode), selected = emptySet())
    }

    fun paste() {
        val s = _state.value
        val clip = s.clipboard ?: return
        val dest = s.current ?: return
        runJob(if (clip.mode == ClipMode.COPY) JobKind.COPY else JobKind.MOVE, clip.ids, dest.id)
        if (clip.mode == ClipMode.CUT) clearClipboard() // cut is one-shot; copy can be pasted repeatedly
    }

    /** True when every selected item is on this device and can go to the Recycle Bin instead of being erased. */
    fun canTrashSelection(): Boolean {
        val s = _state.value
        val files = s.items.filter { it.id in s.selected }
        return files.isNotEmpty() && files.all { trash.canTrash(it) }
    }

    fun deleteSelected(permanent: Boolean = false) {
        val kind = if (!permanent && canTrashSelection()) JobKind.TRASH else JobKind.DELETE
        runJob(kind, _state.value.selected.toList(), null)
    }

    private fun runJob(
        kind: JobKind, ids: List<String>, dest: String?,
        name: String? = null, format: String? = null, password: CharArray? = null,
    ) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, selected = emptySet()) }
            val msg = when (val r = jobs.run(kind, ids, dest, name, format, password)) {
                JobResult.Done -> null
                JobResult.Cancelled -> "Cancelled"
                is JobResult.Failed -> r.message
            }
            _state.update { it.copy(busy = false, message = msg) }
            refresh()
        }
    }

    // ---------------------------------------------------------------- quick ops

    fun rename(file: VirtualFile, newName: String) = viewModelScope.launch {
        runCatching { file.rename(newName) }.onFailure { e -> _state.update { it.copy(message = e.message) } }
        refresh()
    }

    fun createFolder(name: String) = viewModelScope.launch {
        val dir = _state.value.current ?: return@launch
        runCatching { dir.createDirectory(name) }.onFailure { e -> _state.update { it.copy(message = e.message) } }
        refresh()
    }

    // ---------------------------------------------------------------- search

    fun openSearch() = _state.update { it.copy(searchActive = true) }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { it.copy(searchActive = false, query = "", searchResults = emptyList(), searching = false) }
    }

    /** Opening a folder from a result leaves search mode. */
    fun openFromSearch(dir: VirtualFile) { closeSearch(); open(dir) }

    /** Recursive, cancellable, debounced search under the current folder (works inside archives too). */
    fun onQueryChange(q: String) {
        searchJob?.cancel()
        _state.update { it.copy(query = q, searchResults = emptyList(), searching = q.isNotBlank()) }
        val needle = q.trim()
        val root = _state.value.current
        if (needle.isEmpty() || root == null) return
        searchJob = viewModelScope.launch {
            delay(300)
            val found = ArrayList<VirtualFile>()
            var dirs = 0
            fun publish() = _state.update { it.copy(searchResults = found.toList()) }

            suspend fun walk(dir: VirtualFile) {
                val children = runCatching { dir.list() }.getOrDefault(emptyList())
                for (c in children) {
                    currentCoroutineContext().ensureActive()
                    if (!_state.value.showHidden && c.name.startsWith(".")) continue
                    if (c.name.contains(needle, ignoreCase = true)) {
                        found.add(c)
                        if (found.size % 20 == 0) publish()
                    }
                    if (found.size >= MAX_RESULTS) return
                    if (c.isDirectory && ++dirs <= MAX_DIRS) walk(c) // the cap also protects against symlink loops
                    if (found.size >= MAX_RESULTS) return
                }
            }
            walk(root)
            publish()
            _state.update { it.copy(searching = false) }
        }
    }

    private fun sorted(list: List<VirtualFile>, s: BrowserState): List<VirtualFile> {
        val visible = if (s.showHidden) list else list.filterNot { it.name.startsWith(".") }
        val cmp = when (s.sortBy) {
            SortBy.NAME -> compareBy<VirtualFile> { it.name.lowercase() }
            SortBy.SIZE -> compareByDescending<VirtualFile> { it.size }
            SortBy.DATE -> compareByDescending<VirtualFile> { it.lastModified }
        }
        return visible.sortedWith(compareByDescending<VirtualFile> { it.isDirectory }.then(cmp))
    }

    private companion object {
        const val MAX_RESULTS = 500
        const val MAX_DIRS = 20_000
    }
}
