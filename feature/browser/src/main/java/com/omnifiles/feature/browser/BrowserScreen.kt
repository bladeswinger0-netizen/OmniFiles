package com.omnifiles.feature.browser

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.omnifiles.core.fs.VirtualFile
import java.text.DateFormat
import java.util.Date

private sealed interface Dialog {
    data object NewFolder : Dialog
    data class Rename(val file: VirtualFile) : Dialog
    data class Compress(val defaultBase: String) : Dialog
    data object ConfirmDelete : Dialog
    data object MoveToVault : Dialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(onOpenFile: (VirtualFile) -> Unit, vm: BrowserViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    BackHandler(enabled = state.searchActive || state.selecting || state.current?.parent != null) { vm.back() }

    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }

    val selectedItems = state.items.filter { it.id in state.selected }
    val writable = state.writable
    val grid = state.viewMode == ViewMode.GRID
    val open: (VirtualFile) -> Unit = { f -> if (!vm.onItemClick(f)) onOpenFile(f) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    when {
                        state.searchActive -> SearchField(state.query, "Search in ${state.current?.name.orEmpty()}", vm::onQueryChange)
                        state.selecting -> Text("${state.selected.size} selected")
                        else -> Text(state.current?.name ?: "OmniFiles", maxLines = 1)
                    }
                },
                navigationIcon = {
                    if (state.searchActive) IconButton(onClick = vm::closeSearch) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") }
                },
                actions = {
                    when {
                        state.searchActive -> if (state.query.isNotEmpty()) {
                            IconButton(onClick = { vm.onQueryChange("") }) { Icon(Icons.Default.Close, "Clear") }
                        }
                        state.selecting -> {
                            // Copy works everywhere, including inside archives: copy there, paste elsewhere = extract.
                            IconButton(onClick = vm::copySelected) { Icon(Icons.Default.ContentCopy, "Copy") }
                            if (writable) {
                                IconButton(onClick = vm::cutSelected) { Icon(Icons.Default.ContentCut, "Cut") }
                                IconButton(onClick = { dialog = Dialog.ConfirmDelete }) { Icon(Icons.Default.Delete, "Delete") }
                                IconButton(onClick = { moreMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                                DropdownMenu(moreMenu, { moreMenu = false }) {
                                    if (selectedItems.size == 1) {
                                        DropdownMenuItem(text = { Text("Rename") }, onClick = {
                                            moreMenu = false; dialog = Dialog.Rename(selectedItems.first())
                                        })
                                    }
                                    DropdownMenuItem(text = { Text("Compress…") }, onClick = {
                                        moreMenu = false
                                        dialog = Dialog.Compress(
                                            if (selectedItems.size == 1) selectedItems.first().let { f ->
                                                if (f.isDirectory) f.name else f.name.substringBeforeLast('.', f.name)
                                            } else "Archive"
                                        )
                                    })
                                    if (selectedItems.isNotEmpty() && selectedItems.all { vm.canMoveToVault(it) }) {
                                        DropdownMenuItem(text = { Text("Move to vault…") }, onClick = { moreMenu = false; dialog = Dialog.MoveToVault })
                                    }
                                    if (selectedItems.isNotEmpty() && selectedItems.all { vm.canCleanMetadata(it) }) {
                                        DropdownMenuItem(text = { Text("Remove photo metadata") }, onClick = {
                                            moreMenu = false; vm.cleanPhotoMetadata()
                                        })
                                    }
                                    if (selectedItems.size == 1 && vm.isArchive(selectedItems.first())) {
                                        DropdownMenuItem(text = { Text("Extract here") }, onClick = {
                                            moreMenu = false
                                            vm.extractHere(selectedItems.first()); vm.clearSelection()
                                        })
                                    }
                                }
                            }
                        }
                        else -> {
                            IconButton(onClick = vm::openSearch) { Icon(Icons.Default.Search, "Search") }
                            IconButton(onClick = { vm.setViewMode(if (grid) ViewMode.LIST else ViewMode.GRID) }) {
                                Icon(
                                    if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.ViewModule,
                                    if (grid) "List view" else "Grid view",
                                )
                            }
                            state.clipboard?.takeIf { writable }?.let { clip ->
                                IconButton(onClick = vm::paste) {
                                    BadgedBox(badge = { Badge { Text("${clip.ids.size}") } }) { Icon(Icons.Default.ContentPaste, "Paste") }
                                }
                            }
                            if (state.clipboard != null) {
                                IconButton(onClick = vm::clearClipboard) { Icon(Icons.Default.Close, "Clear clipboard") }
                            }
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                SortBy.entries.forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text(s.name.lowercase().replaceFirstChar { it.uppercase() }) },
                                        onClick = { vm.setSort(s); sortMenu = false },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (!state.selecting && !state.searchActive && writable) {
                FloatingActionButton(onClick = { dialog = Dialog.NewFolder }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state.busy || state.loading || state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!state.searchActive && !state.selecting && state.current != null) {
                val folders = state.items.count { it.isDirectory }
                val files = state.items.size - folders
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(state.current?.name ?: "Files", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Current location", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("$folders folders  ·  $files files", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                when {
                    state.searchActive -> SearchResults(state, vm::isArchive) { f ->
                        if (f.isDirectory) vm.openFromSearch(f) else open(f)
                    }
                    state.error != null -> Text("Error: ${state.error}", Modifier.padding(16.dp))
                    state.items.isEmpty() && !state.loading -> Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOpen, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("Nothing here yet", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                        Text("Create a folder or copy files into this location to get started.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                    }
                    grid -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(104.dp),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.items, key = { it.id }) { f ->
                            GridItem(
                                file = f, isArchive = vm.isArchive(f), selected = f.id in state.selected,
                                modifier = Modifier.combinedClickable(onClick = { open(f) }, onLongClick = { vm.toggleSelect(f) }),
                            )
                        }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(state.items, key = { it.id }) { f ->
                            FileRow(
                                file = f, isArchive = vm.isArchive(f), selected = f.id in state.selected,
                                modifier = Modifier.combinedClickable(onClick = { open(f) }, onLongClick = { vm.toggleSelect(f) }),
                            )
                        }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        Dialog.NewFolder -> TextPromptDialog("New folder", "", "Create", { dialog = null }) {
            vm.createFolder(it); dialog = null
        }
        is Dialog.Rename -> TextPromptDialog("Rename", d.file.name, "Rename", { dialog = null }) {
            vm.rename(d.file, it); dialog = null
        }
        is Dialog.Compress -> CompressDialog(d.defaultBase, { dialog = null }) { name, format, password ->
            vm.compressSelected(name, format, password); dialog = null
        }
        Dialog.ConfirmDelete -> {
            val recyclable = vm.canTrashSelection()
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(if (recyclable) "Move ${state.selected.size} item(s) to the Recycle Bin?" else "Delete ${state.selected.size} item(s)?") },
                text = {
                    Text(
                        if (recyclable) "You can restore them from the Recycle Bin for 30 days."
                        else "These items aren't on this device, so they can't go to the Recycle Bin. This can't be undone."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { vm.deleteSelected(); dialog = null }) { Text(if (recyclable) "Move" else "Delete") }
                },
                dismissButton = {
                    Row {
                        if (recyclable) TextButton(onClick = { vm.deleteSelected(permanent = true); dialog = null }) { Text("Delete forever") }
                        TextButton(onClick = { dialog = null }) { Text("Cancel") }
                    }
                },
            )
        }
        Dialog.MoveToVault -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Move ${state.selected.size} file(s) to the vault?") },
            text = { Text("Each file is encrypted, checked, and then the original is deleted for good (it does not go to the Recycle Bin).") },
            confirmButton = { TextButton(onClick = { vm.moveSelectedToVault(); dialog = null }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        null -> Unit
    }

    state.passwordPrompt?.let { p ->
        PasswordDialog(p.file.name, p.wrong, onSubmit = vm::submitPassword, onDismiss = vm::dismissPassword)
    }
}

// ---------------------------------------------------------------- search

@Composable
private fun SearchField(query: String, placeholder: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

@Composable
private fun SearchResults(state: BrowserState, isArchive: (VirtualFile) -> Boolean, onClick: (VirtualFile) -> Unit) {
    when {
        state.query.isBlank() -> Text("Type to search everything under ${state.current?.name.orEmpty()}", Modifier.padding(16.dp))
        state.searchResults.isEmpty() && !state.searching -> Text("No matches", Modifier.padding(16.dp))
        else -> LazyColumn(Modifier.fillMaxSize()) {
            items(state.searchResults, key = { it.id }) { f ->
                FileRow(
                    file = f, isArchive = isArchive(f), selected = false,
                    modifier = Modifier.clickable { onClick(f) },
                    subtitle = "in ${f.parent?.name.orEmpty()}",
                )
            }
        }
    }
}

// ---------------------------------------------------------------- rows, tiles

/** Image thumbnails for local images (Coil sizes the decode to the tile), icons for everything else. */
@Composable
private fun FileThumb(file: VirtualFile, isArchive: Boolean, modifier: Modifier) {
    val local = file.localFile
    if (!file.isDirectory && local != null && file.mimeType?.startsWith("image/") == true) {
        AsyncImage(
            model = local, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(8.dp)),
        )
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(
                when {
                    file.isDirectory -> Icons.Default.Folder
                    isArchive -> Icons.Default.Archive
                    else -> Icons.AutoMirrored.Filled.InsertDriveFile
                },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.7f),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun FileRow(file: VirtualFile, isArchive: Boolean, selected: Boolean, modifier: Modifier, subtitle: String? = null) {
    val ctx = LocalContext.current
    ListItem(
        modifier = modifier,
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
        ),
        leadingContent = { FileThumb(file, isArchive, Modifier.size(40.dp)) },
        headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(file.lastModified))
            val details = if (file.isDirectory) date else "${Formatter.formatShortFileSize(ctx, file.size)}  •  $date"
            Text(if (subtitle != null) "$subtitle  •  $details" else details, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
    )
}

@Composable
private fun GridItem(file: VirtualFile, isArchive: Boolean, selected: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) scheme.secondaryContainer else scheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FileThumb(file, isArchive, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(
            file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
private fun TextPromptDialog(
    title: String, initial: String, confirm: String,
    onDismiss: () -> Unit, onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank() && '/' !in text) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordDialog(name: String, wrong: Boolean, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Password required") },
        text = {
            Column {
                Text(name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = pw, onValueChange = { pw = it }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    isError = wrong, supportingText = { if (wrong) Text("Wrong password, try again") },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(pw) }, enabled = pw.isNotEmpty()) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CompressDialog(defaultBase: String, onDismiss: () -> Unit, onConfirm: (name: String, format: String, password: String) -> Unit) {
    var name by remember { mutableStateOf(defaultBase) }
    var format by remember { mutableStateOf("zip") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compress") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = format == "zip", onClick = { format = "zip" }, label = { Text("ZIP") })
                    FilterChip(selected = format == "7z", onClick = { format = "7z" }, label = { Text("7z (smaller)") })
                }
                OutlinedTextField(
                    password, { password = it }, singleLine = true, label = { Text("Password (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { if (password.isNotEmpty()) Text("Encrypted with AES-256") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim(), format, password) }, enabled = name.isNotBlank() && '/' !in name) {
                Text("Compress")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
