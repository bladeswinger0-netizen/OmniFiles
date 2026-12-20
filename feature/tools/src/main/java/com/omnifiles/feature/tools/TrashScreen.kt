package com.omnifiles.feature.tools

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.text.DateFormat
import java.util.Date

private enum class Confirm { PURGE, EMPTY }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(onBack: () -> Unit, vm: TrashViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (state.selected.isEmpty()) "Recycle Bin" else "${state.selected.size} selected") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (state.selected.isNotEmpty()) {
                        IconButton(onClick = vm::restoreSelected) { Icon(Icons.Default.Restore, "Restore") }
                        IconButton(onClick = { confirm = Confirm.PURGE }) { Icon(Icons.Default.DeleteForever, "Delete permanently") }
                    } else if (state.items.isNotEmpty()) {
                        IconButton(onClick = vm::selectAll) { Icon(Icons.Default.SelectAll, "Select all") }
                        IconButton(onClick = { confirm = Confirm.EMPTY }) { Icon(Icons.Default.DeleteSweep, "Empty Recycle Bin") }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.padding(16.dp), shape = MaterialTheme.shapes.small) {
                Text("Deleted items stay here for 30 days, then are removed automatically.", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium)
            }
            if (state.items.isEmpty() && !state.loading) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { Text("The Recycle Bin is empty") }
            } else LazyColumn {
                items(state.items, key = { it.id }) { e ->
                    ListItem(
                        modifier = Modifier.clickable { vm.toggle(e) },
                        leadingContent = { Checkbox(checked = e.id in state.selected, onCheckedChange = { vm.toggle(e) }) },
                        headlineContent = { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val from = File(e.originalPath).parentFile?.name.orEmpty()
                            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.deletedAt))
                            Text("from $from  •  ${Formatter.formatShortFileSize(ctx, e.size)}  •  $date", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                    )
                }
            }
        }
    }

    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (c == Confirm.EMPTY) "Empty the Recycle Bin?" else "Delete ${state.selected.size} item(s) permanently?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { if (c == Confirm.EMPTY) vm.emptyAll() else vm.purgeSelected(); confirm = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}
