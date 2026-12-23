package com.omnifiles.feature.cleaner

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val PREVIEW_ROWS = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanerScreen(onBack: () -> Unit, vm: CleanerViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Clean up") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = vm::scan) { Icon(Icons.Default.Refresh, "Scan again") } },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val s = state) {
                CleanerState.Idle -> Unit
                is CleanerState.Scanning -> Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("${s.stage}… ${s.count}", Modifier.padding(top = 16.dp))
                }
                is CleanerState.Failed -> Text(s.message, Modifier.padding(24.dp))
                is CleanerState.Done -> {
                    val r = s.report
                    if (r.isEmpty) {
                        Text("Nothing to clean up. Your storage is tidy.", Modifier.align(Alignment.Center).padding(24.dp))
                    } else {
                        val sizes = HashMap<String, Long>()
                        r.junk.values.flatten().forEach { sizes[it.file.id] = it.bytes }
                        r.duplicates.forEach { g -> g.extras.forEach { sizes[it.id] = g.each } }
                        val total = s.selected.sumOf { sizes[it] ?: 0L }
                        Column(Modifier.fillMaxSize()) {
                            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                item {
                                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                                        Column(Modifier.padding(18.dp)) {
                                            Text("Cleanup overview", style = MaterialTheme.typography.titleMedium)
                                            Text(Formatter.formatShortFileSize(ctx, total), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                                            Text("Selected for review", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                                Column(Modifier.weight(1f)) { Text("${s.selected.size}", style = MaterialTheme.typography.titleLarge); Text("items selected", style = MaterialTheme.typography.labelSmall) }
                                                Column(Modifier.weight(1f)) { Text("${r.junk.values.sumOf { it.size }}", style = MaterialTheme.typography.titleLarge); Text("junk candidates", style = MaterialTheme.typography.labelSmall) }
                                                Column(Modifier.weight(1f)) { Text("${r.duplicates.size}", style = MaterialTheme.typography.titleLarge); Text("duplicate groups", style = MaterialTheme.typography.labelSmall) }
                                            }
                                        }
                                    }
                                }
                                item {
                                    Text(
                                        "Everything below goes to the Recycle Bin, so you can undo any of it for 30 days.",
                                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                }
                                r.junk.forEach { (kind, items) ->
                                    if (items.isEmpty()) return@forEach
                                    item(key = "h-${kind.name}") {
                                        val ids = items.map { it.file.id }
                                        val all = ids.all { it in s.selected }
                                        Row(Modifier.fillMaxWidth().clickable { vm.setAll(ids, !all) }, verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(checked = all, onCheckedChange = { vm.setAll(ids, it) })
                                            Column(Modifier.weight(1f)) {
                                                Text(kind.title, style = MaterialTheme.typography.titleSmall)
                                                Text(kind.hint, style = MaterialTheme.typography.labelMedium)
                                            }
                                            Text(Formatter.formatShortFileSize(ctx, items.sumOf { it.bytes }), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    items(items.take(PREVIEW_ROWS), key = { it.file.id }) { j ->
                                        ListItem(
                                            modifier = Modifier.clickable { vm.toggle(j.file.id) }.padding(start = 24.dp),
                                            leadingContent = { Checkbox(checked = j.file.id in s.selected, onCheckedChange = { vm.toggle(j.file.id) }) },
                                            headlineContent = { Text(j.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            supportingContent = { Text(listOfNotNull(Formatter.formatShortFileSize(ctx, j.bytes), j.note.ifEmpty { null }).joinToString("  •  ")) },
                                        )
                                    }
                                    if (items.size > PREVIEW_ROWS) item(key = "more-${kind.name}") {
                                        Text("and ${items.size - PREVIEW_ROWS} more…", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 72.dp, bottom = 8.dp))
                                    }
                                }
                                if (r.duplicates.isNotEmpty()) {
                                    item(key = "h-dup") {
                                        Text(
                                            "Duplicate files  •  ${Formatter.formatShortFileSize(ctx, r.duplicates.sumOf { it.wasted })}",
                                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp),
                                        )
                                        Text("Identical copies. The oldest is kept in each group.", style = MaterialTheme.typography.labelMedium)
                                    }
                                    items(r.duplicates.take(30), key = { "g-" + it.keep.id }) { g ->
                                        Column(Modifier.padding(top = 6.dp)) {
                                            Text("${g.files.size} copies  •  ${Formatter.formatShortFileSize(ctx, g.each)} each", style = MaterialTheme.typography.labelLarge)
                                            ListItem(
                                                leadingContent = { Checkbox(checked = false, enabled = false, onCheckedChange = null) },
                                                headlineContent = { Text(g.keep.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                supportingContent = { Text("Keep") },
                                            )
                                            g.extras.forEach { f ->
                                                ListItem(
                                                    modifier = Modifier.clickable { vm.toggle(f.id) },
                                                    leadingContent = { Checkbox(checked = f.id in s.selected, onCheckedChange = { vm.toggle(f.id) }) },
                                                    headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                    supportingContent = { Text(f.parent?.name.orEmpty().let { "in $it" }) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Button(
                                onClick = vm::clean, enabled = s.selected.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                            ) { Text("Clean ${s.selected.size} item(s)  •  ${Formatter.formatShortFileSize(ctx, total)}") }
                        }
                    }
                }
            }
        }
    }
}
