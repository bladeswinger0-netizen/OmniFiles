package com.omnifiles.feature.viewer

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.ProviderRegistry
import com.omnifiles.core.fs.VirtualFile
import com.omnifiles.core.fs.toLocalFile
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface ViewerState {
    data object Loading : ViewerState
    data class Ready(val file: VirtualFile, val kind: ViewerKind, val local: File) : ViewerState
    data class Failed(val message: String) : ViewerState
}

@HiltViewModel
class ViewerViewModel @Inject constructor(
    private val registry: ProviderRegistry,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val _state = MutableStateFlow<ViewerState>(ViewerState.Loading)
    val state: StateFlow<ViewerState> = _state.asStateFlow()
    private var loadedId: String? = null

    fun load(fileId: String) {
        if (loadedId == fileId) return
        loadedId = fileId
        viewModelScope.launch {
            _state.value = ViewerState.Loading
            _state.value = runCatching {
                val file = registry.resolve(fileId) ?: error("File no longer exists")
                ViewerState.Ready(file, ViewerRegistry.kindOf(file), file.toLocalFile(ctx.cacheDir))
            }.getOrElse { ViewerState.Failed(it.message ?: "Couldn't open file") }
        }
    }

    suspend fun saveText(file: VirtualFile, text: String) = withContext(Dispatchers.IO) {
        file.openOutput().use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}
