package com.omnifiles.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.omnifiles.core.fs.Capability
import com.omnifiles.feature.office.OfficeContent
import com.omnifiles.feature.office.OfficeKind
import com.omnifiles.feature.office.OfficeSession
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
fun ViewerScreen(
    fileId: String,
    onBack: () -> Unit,
    vm: ViewerViewModel = hiltViewModel(key = fileId),
) {
    LaunchedEffect(fileId) { vm.load(fileId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val editor = remember { TextEditorState() }
    val office = remember { OfficeSession() }
    var confirmDiscard by remember { mutableStateOf(false) }

    val ready = state as? ViewerState.Ready
    LaunchedEffect(ready) {
        if (ready != null && ready.kind == ViewerKind.TEXT) editor.load(ready.local)
    }
    val canEdit = ready != null && ready.kind == ViewerKind.TEXT && editor.loaded && !editor.truncated &&
        Capability.WRITE in ready.file.capabilities && ready.local.length() <= EDIT_LIMIT

    fun leave() { if ((editor.editing && editor.dirty) || office.dirty) confirmDiscard = true else onBack() }
    BackHandler(enabled = editor.editing || office.dirty) {
        if (editor.editing && !editor.dirty) editor.editing = false else confirmDiscard = true
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(ready?.file?.name ?: "", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = ::leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (canEdit && !editor.editing) {
                        IconButton(onClick = { editor.editing = true }) { Icon(Icons.Default.Edit, "Edit") }
                    }
                    if (canEdit && editor.editing) {
                        IconButton(enabled = editor.dirty, onClick = {
                            scope.launch {
                                runCatching { vm.saveText(ready!!.file, editor.content) }
                                    .onSuccess { editor.original = editor.content; editor.editing = false; snackbar.showSnackbar("Saved") }
                                    .onFailure { snackbar.showSnackbar("Couldn't save: ${it.message}") }
                            }
                        }) { Icon(Icons.Default.Save, "Save") }
                    }
                    if (office.dirty) {
                        IconButton(onClick = {
                            scope.launch {
                                runCatching { office.save() }
                                    .onSuccess { snackbar.showSnackbar("Saved") }
                                    .onFailure { snackbar.showSnackbar("Couldn't save: ${it.message}") }
                            }
                        }) { Icon(Icons.Default.Save, "Save") }
                    }
                    if (ready != null) {
                        IconButton(onClick = { openExternally(ctx, ready.local, ready.file.mimeType) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open with")
                        }
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val s = state) {
                ViewerState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is ViewerState.Failed -> Message(s.message)
                is ViewerState.Ready -> when (s.kind) {
                    ViewerKind.IMAGE -> ImageContent(s.local)
                    ViewerKind.VIDEO -> MediaContent(s.local, isAudio = false)
                    ViewerKind.AUDIO -> MediaContent(s.local, isAudio = true)
                    ViewerKind.PDF -> PdfContent(s.local)
                    ViewerKind.OFFICE -> OfficeKind.fromName(s.file.name)?.let { kind ->
                        OfficeContent(
                            file = s.local, kind = kind, session = office,
                            canEdit = Capability.WRITE in s.file.capabilities,
                            onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        )
                    }
                    ViewerKind.TEXT -> if (editor.loaded) TextContent(editor)
                        else CircularProgressIndicator(Modifier.align(Alignment.Center))
                    ViewerKind.UNSUPPORTED -> Unsupported(s.file.name) {
                        openExternally(ctx, s.local, s.file.mimeType)
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("Your edits haven't been saved.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; editor.editing = false; onBack() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
        )
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Unsupported(name: String, onOpenWith: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.height(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(name, textAlign = TextAlign.Center)
        Text("No built-in viewer for this type yet.", textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onOpenWith) { Text("Open with…") }
    }
}
