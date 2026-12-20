package com.omnifiles.feature.vault

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnifiles.core.vault.VaultEntry
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(onBack: () -> Unit, onPreview: (fileId: String) -> Unit, vm: VaultViewModel = hiltViewModel()) {
    val unlocked by vm.unlocked.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findFragmentActivity() }
    val snackbar = remember { SnackbarHostState() }
    var authError by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<VaultEntry?>(null) }
    var deleting by remember { mutableStateOf<VaultEntry?>(null) }

    fun unlock() {
        val a = activity ?: run { authError = "The unlock prompt isn't available here."; return }
        authenticate(a) { ok, err -> if (ok) { authError = null; vm.unlock() } else authError = err }
    }

    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.add(uris) }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val e = exporting
        if (uri != null && e != null) vm.export(e, uri)
        exporting = null
    }

    LaunchedEffect(Unit) { vm.clearPreviews(); if (!unlocked) unlock() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.lock() } // leaving the app locks the vault

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Private vault") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (unlocked) IconButton(onClick = vm::lock) { Icon(Icons.Default.Lock, "Lock now") } },
            )
        },
        floatingActionButton = {
            if (unlocked) FloatingActionButton(onClick = { addPicker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Add, "Add files") }
        },
    ) { pad ->
        if (!unlocked) {
            Column(Modifier.padding(pad).fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Icon(Icons.Default.Lock, null, Modifier.padding(bottom = 16.dp))
                Text("The vault is locked", style = MaterialTheme.typography.titleMedium)
                authError?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp)) }
                Button(onClick = ::unlock, modifier = Modifier.padding(top = 16.dp)) { Text("Unlock") }
            }
        } else {
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
                    item {
                        Text(
                            "Files are encrypted with AES-256-GCM; the keys are protected by the Android Keystore. The unlock screen is an app lock. " +
                                "Adding files here keeps your originals; \"Move to vault\" in the file browser deletes them once the encrypted copy is verified. " +
                                "Flash storage can't be securely wiped, so deleted originals may stay recoverable by forensic tools until overwritten.",
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(16.dp),
                        )
                    }
                    if (entries.isEmpty()) item { Text("Nothing in the vault yet. Tap + to add files.", Modifier.padding(16.dp)) }
                    items(entries, key = { it.id }) { e ->
                        var menu by remember { mutableStateOf(false) }
                        ListItem(
                            headlineContent = { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text("${Formatter.formatShortFileSize(ctx, e.size)}  •  ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.addedAt))}")
                            },
                            trailingContent = {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Options") }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text("Preview") }, onClick = { menu = false; vm.preview(e, onPreview) })
                                    DropdownMenuItem(text = { Text("Export decrypted copy…") }, onClick = { menu = false; exporting = e; exportPicker.launch(e.name) })
                                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; deleting = e })
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${e.name}?") },
            text = { Text("It is removed from the vault permanently. There is no Recycle Bin for vault files.") },
            confirmButton = { TextButton(onClick = { vm.delete(e); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
