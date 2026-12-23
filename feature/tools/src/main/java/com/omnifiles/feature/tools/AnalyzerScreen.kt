package com.omnifiles.feature.tools

import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val CategoryColors = mapOf(
    Category.IMAGES to Color(0xFF4F8EF7), Category.VIDEO to Color(0xFFE5574C), Category.AUDIO to Color(0xFF9B59D0),
    Category.DOCUMENTS to Color(0xFF2FB67C), Category.ARCHIVES to Color(0xFFF0A030), Category.APPS to Color(0xFF3FC1C9),
    Category.OTHER to Color(0xFF8A8F98),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyzerScreen(
    onBack: () -> Unit,
    onOpenFolder: (id: String) -> Unit,
    vm: AnalyzerViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val roots by vm.roots.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (selected.isEmpty()) "Storage analyzer" else "${selected.size} selected") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (selected.isNotEmpty()) IconButton(onClick = vm::trashSelected) { Icon(Icons.Default.Delete, "Move to Recycle Bin") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (roots.size > 1) Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val current = (state as? AnalyzerState.Done)?.root?.id
                roots.forEach { r -> FilterChip(selected = r.id == current, onClick = { vm.scan(r) }, label = { Text(r.name) }) }
            }
            when (val s = state) {
                AnalyzerState.Idle -> Unit
                is AnalyzerState.Scanning -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("Scanning… ${s.files} files, ${Formatter.formatShortFileSize(ctx, s.bytes)}", Modifier.padding(top = 16.dp))
                }
                is AnalyzerState.Failed -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { Text(s.message) }
                is AnalyzerState.Done -> {
                    val r = s.result
                    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item {
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                                Column(Modifier.padding(18.dp)) {
                                    Text("STORAGE SNAPSHOT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(if (s.volumeTotal > 0) Formatter.formatShortFileSize(ctx, s.volumeTotal - s.volumeFree) else Formatter.formatShortFileSize(ctx, r.totalBytes), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 4.dp))
                                    Text(if (s.volumeTotal > 0) "used · ${Formatter.formatShortFileSize(ctx, s.volumeFree)} free" else "identified across scanned files", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("${r.totalFiles} files analyzed", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 12.dp))
                                }
                            }
                            Text(
                                "Scanned ${r.totalFiles} files (${Formatter.formatShortFileSize(ctx, r.totalBytes)})",
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                            StackedBar(r)
                        }
                        items(Category.entries.filter { (r.categories[it]?.bytes ?: 0) > 0 }) { c ->
                            val st = r.categories.getValue(c)
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(12.dp).background(CategoryColors.getValue(c), CircleShape))
                                Text(c.label, Modifier.weight(1f).padding(start = 12.dp))
                                Text("${Formatter.formatShortFileSize(ctx, st.bytes)}  •  ${st.count}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        item { Text("Largest folders", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp)) }
                        items(r.largestFolders, key = { "d" + it.file.id }) { f ->
                            ListItem(
                                modifier = Modifier.clickable { onOpenFolder(f.file.id) },
                                leadingContent = { Icon(Icons.Default.Folder, null) },
                                headlineContent = { Text(f.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(Formatter.formatShortFileSize(ctx, f.bytes)) },
                            )
                        }
                        item { Text("Largest files", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp)) }
                        items(r.largestFiles, key = { "f" + it.file.id }) { f ->
                            ListItem(
                                modifier = Modifier.clickable { onOpenFolder(f.file.parent?.id ?: f.file.id) }, // jump to the folder holding it
                                leadingContent = { Checkbox(checked = f.file.id in selected, onCheckedChange = { vm.toggle(f.file) }) },
                                headlineContent = { Text(f.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(Formatter.formatShortFileSize(ctx, f.bytes)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StackedBar(r: ScanResult) {
    if (r.totalBytes <= 0) return
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        var x = 0f
        for (c in Category.entries) {
            val b = r.categories[c]?.bytes ?: 0L
            if (b <= 0) continue
            val w = size.width * (b.toFloat() / r.totalBytes)
            drawRect(CategoryColors.getValue(c), Offset(x, 0f), Size(w, size.height))
            x += w
        }
    }
}
