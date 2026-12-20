package com.omnifiles.feature.cleaner

import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.jobs.TrashManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface CleanerState {
    data object Idle : CleanerState
    data class Scanning(val stage: String, val count: Long) : CleanerState
    data class Done(val report: CleanReport, val selected: Set<String>) : CleanerState
    data class Failed(val message: String) : CleanerState
}

@HiltViewModel
class CleanerViewModel @Inject constructor(
    private val provider: FileProvider,
    private val trash: TrashManager,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val _state = MutableStateFlow<CleanerState>(CleanerState.Idle)
    val state: StateFlow<CleanerState> = _state.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private var job: Job? = null

    init { scan() }

    @Suppress("DEPRECATION")
    private val inspector = ApkInspector { f ->
        val local = f.localFile ?: return@ApkInspector null
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(local.path, 0) ?: return@ApkInspector null
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        ApkStatus(installed != null && installed.longVersionCode >= info.longVersionCode, info.packageName)
    }

    fun scan() {
        job?.cancel()
        _state.value = CleanerState.Scanning("Starting", 0)
        job = viewModelScope.launch {
            try {
                val root = provider.roots().firstOrNull() ?: error("No storage found")
                val report = CleanerEngine.scan(root, inspector) { stage, n -> _state.value = CleanerState.Scanning(stage, n) }
                // Everything is pre-selected except nothing irreversible: it all goes to the Recycle Bin.
                val ids = report.junk.values.flatten().map { it.file.id } + report.duplicates.flatMap { g -> g.extras.map { it.id } }
                _state.value = CleanerState.Done(report, ids.toSet())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = CleanerState.Failed(e.message ?: "Scan failed")
            }
        }
    }

    fun toggle(id: String) = _state.update { s ->
        if (s is CleanerState.Done) s.copy(selected = if (id in s.selected) s.selected - id else s.selected + id) else s
    }

    fun setAll(ids: Collection<String>, on: Boolean) = _state.update { s ->
        if (s is CleanerState.Done) s.copy(selected = if (on) s.selected + ids else s.selected - ids.toSet()) else s
    }

    fun consumeMessage() { _message.value = null }

    /** Moves everything selected to the Recycle Bin and updates the report in place. */
    fun clean() {
        val done = _state.value as? CleanerState.Done ?: return
        val byId = HashMap<String, Pair<com.omnifiles.core.fs.VirtualFile, Long>>()
        done.report.junk.values.flatten().forEach { byId[it.file.id] = it.file to it.bytes }
        done.report.duplicates.forEach { g -> g.extras.forEach { byId[it.id] = it to g.each } }
        viewModelScope.launch(Dispatchers.IO) {
            var moved = 0
            var bytes = 0L
            val gone = HashSet<String>()
            for (id in done.selected) {
                val (file, size) = byId[id] ?: continue
                if (trash.canTrash(file) && runCatching { trash.trash(file) }.isSuccess) { moved++; bytes += size; gone += id }
            }
            _state.value = CleanerState.Done(done.report.without(gone), done.selected - gone)
            _message.value = "Moved $moved item(s) to the Recycle Bin (${android.text.format.Formatter.formatShortFileSize(ctx, bytes)})"
        }
    }
}
