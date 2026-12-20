package com.omnifiles.feature.tools

import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.VirtualFile
import com.omnifiles.core.jobs.TrashManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface AnalyzerState {
    data object Idle : AnalyzerState
    data class Scanning(val files: Long, val bytes: Long) : AnalyzerState
    data class Done(val root: VirtualFile, val result: ScanResult, val volumeTotal: Long, val volumeFree: Long) : AnalyzerState
    data class Failed(val message: String) : AnalyzerState
}

@HiltViewModel
class AnalyzerViewModel @Inject constructor(
    private val provider: FileProvider,
    private val trash: TrashManager,
) : ViewModel() {

    private val _roots = MutableStateFlow<List<VirtualFile>>(emptyList())
    val roots: StateFlow<List<VirtualFile>> = _roots.asStateFlow()

    private val _state = MutableStateFlow<AnalyzerState>(AnalyzerState.Idle)
    val state: StateFlow<AnalyzerState> = _state.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch {
            _roots.value = provider.roots()
            _roots.value.firstOrNull()?.let { scan(it) }
        }
    }

    fun scan(root: VirtualFile) {
        job?.cancel()
        _selected.value = emptySet()
        _state.value = AnalyzerState.Scanning(0, 0)
        job = viewModelScope.launch {
            try {
                val result = StorageAnalyzer.scan(root) { f, b -> _state.value = AnalyzerState.Scanning(f, b) }
                val (total, free) = withContext(Dispatchers.IO) {
                    root.localFile?.let { runCatching { StatFs(it.path).let { s -> s.totalBytes to s.availableBytes } }.getOrNull() } ?: (0L to 0L)
                }
                _state.value = AnalyzerState.Done(root, result, total, free)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = AnalyzerState.Failed(e.message ?: "Scan failed")
            }
        }
    }

    fun toggle(f: VirtualFile) = _selected.update { if (f.id in it) it - f.id else it + f.id }
    fun clearSelection() { _selected.value = emptySet() }
    fun consumeMessage() { _message.value = null }

    /** Moves the selected files to the Recycle Bin and updates the figures without rescanning. */
    fun trashSelected() {
        val done = _state.value as? AnalyzerState.Done ?: return
        val ids = _selected.value
        val files = done.result.largestFiles.map { it.file }.filter { it.id in ids }
        viewModelScope.launch(Dispatchers.IO) {
            var moved = 0
            val movedIds = HashSet<String>()
            for (f in files) {
                if (runCatching { trash.trash(f) }.isSuccess) { moved++; movedIds.add(f.id) }
            }
            _state.value = done.copy(result = done.result.without(movedIds), volumeFree = done.volumeFree)
            _selected.value = emptySet()
            _message.value = if (moved == files.size) "Moved $moved item(s) to the Recycle Bin" else "Moved $moved of ${files.size}; the rest can't be recycled"
        }
    }
}
