package com.omnifiles.feature.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.jobs.TrashManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TrashState(
    val items: List<TrashManager.Entry> = emptyList(),
    val selected: Set<String> = emptySet(),
    val loading: Boolean = true,
    val message: String? = null,
)

@HiltViewModel
class TrashViewModel @Inject constructor(private val trash: TrashManager) : ViewModel() {
    private val _state = MutableStateFlow(TrashState())
    val state: StateFlow<TrashState> = _state.asStateFlow()

    init { reload() }

    private fun reload(message: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val items = trash.entries()
            _state.update { it.copy(items = items, selected = emptySet(), loading = false, message = message ?: it.message) }
        }
    }

    fun toggle(e: TrashManager.Entry) = _state.update { it.copy(selected = if (e.id in it.selected) it.selected - e.id else it.selected + e.id) }
    fun selectAll() = _state.update { it.copy(selected = it.items.map { e -> e.id }.toSet()) }
    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }
    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun chosen() = _state.value.items.filter { it.id in _state.value.selected }

    fun restoreSelected() {
        val list = chosen()
        viewModelScope.launch(Dispatchers.IO) {
            val ok = list.count { runCatching { trash.restore(it) }.isSuccess }
            reload("Restored $ok of ${list.size} item(s)")
        }
    }

    fun purgeSelected() {
        val list = chosen()
        viewModelScope.launch(Dispatchers.IO) {
            val ok = list.count { runCatching { trash.purge(it) }.isSuccess }
            reload("Deleted $ok item(s) permanently")
        }
    }

    fun emptyAll() {
        viewModelScope.launch(Dispatchers.IO) { reload("Recycle Bin emptied (${trash.empty()} item(s))") }
    }
}
