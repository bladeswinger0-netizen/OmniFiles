package com.omnifiles.feature.home

import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnifiles.core.net.ConnKind
import com.omnifiles.core.net.Connection
import com.omnifiles.core.net.SafRoot

enum class HomeTool(val title: String, val subtitle: String) {
    ANALYZER("Storage analyzer", "See what's using your space"),
    TRASH("Recycle Bin", "Restore deleted files"),
    CLEANER("Clean up", "Junk, duplicates and empty folders"),
    SECURITY("Security", "App and file scanner, device check, checksums"),
    VAULT("Private vault", "Encrypted files behind your fingerprint or screen lock"),
}

/** Id of a location's top folder, in the form the file registry understands. */
private fun Connection.rootId() = "${kind.name.lowercase()}:$id$rootPath"
private fun SafRoot.rootId(): String {
    val tree = Uri.parse(treeUri)
    return "saf:${Uri.encode(treeUri)}!${Uri.encode(DocumentsContract.getTreeDocumentId(tree))}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenRoot: (String) -> Unit, onOpenTool: (HomeTool) -> Unit, onOpenAbout: () -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val storage by vm.storage.collectAsStateWithLifecycle()
    val connections by vm.connections.collectAsStateWithLifecycle()
    val safRoots by vm.safRoots.collectAsStateWithLifecycle()
    val editor by vm.editor.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Connection?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::addSaf) }

    LaunchedEffect(Unit) { vm.refreshStorage() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OmniFiles") },
                actions = { IconButton(onClick = onOpenAbout) { Icon(Icons.Default.Info, "About and licenses") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { DashboardHero(storage, connections.size + safRoots.size, onOpenTool) }
            item { Section("Storage") }
            items(storage, key = { it.rootId }) { s -> StorageCardView(s) { onOpenRoot(s.rootId) } }

            item { Section("Network") }
            items(connections, key = { it.id }) { c ->
                var menu by remember { mutableStateOf(false) }
                ListItem(
                    modifier = Modifier.clickable { onOpenRoot(c.rootId()) },
                    leadingContent = { Icon(if (c.kind == ConnKind.WEBDAV) Icons.Default.Cloud else Icons.Default.Dns, null) },
                    headlineContent = { Text(c.name) },
                    supportingContent = { Text("${c.kind.label} • ${c.host}") },
                    trailingContent = {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Options") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; editing = c; vm.resetEditor(); showEditor = true })
                            DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; vm.delete(c) })
                        }
                    },
                )
            }
            item {
                OutlinedButton(onClick = { editing = null; vm.resetEditor(); showEditor = true }) {
                    Icon(Icons.Default.Add, null); Text("  Add server")
                }
            }

            item { Section("Cloud & external storage") }
            items(safRoots, key = { it.treeUri }) { r ->
                ListItem(
                    modifier = Modifier.clickable { onOpenRoot(r.rootId()) },
                    leadingContent = { Icon(Icons.Default.CloudQueue, null) },
                    headlineContent = { Text(r.name) },
                    trailingContent = { IconButton(onClick = { vm.removeSaf(r) }) { Icon(Icons.Default.Close, "Remove") } },
                )
            }
            item {
                Column {
                    OutlinedButton(onClick = { picker.launch(null) }) { Icon(Icons.Default.Add, null); Text("  Add cloud or external storage") }
                    Text(
                        "Pick Google Drive, OneDrive, Dropbox, a USB drive and more in the system picker. " +
                            "No account details are handled by this app.",
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            item { Section("Tools") }
            items(HomeTool.entries) { t ->
                ElevatedCard(onClick = { onOpenTool(t) }, modifier = Modifier.fillMaxWidth()) {
                    ListItem(
                        leadingContent = {
                            Icon(
                                when (t) {
                                    HomeTool.ANALYZER -> Icons.Default.PieChart
                                    HomeTool.TRASH -> Icons.Default.Delete
                                    HomeTool.CLEANER -> Icons.Default.CleaningServices
                                    HomeTool.SECURITY -> Icons.Default.Security
                                    HomeTool.VAULT -> Icons.Default.Lock
                                },
                                null,
                            )
                        },
                        headlineContent = { Text(t.title) },
                        supportingContent = { Text(t.subtitle) },
                    )
                }
            }
        }
    }

    if (showEditor) {
        ConnectionEditor(
            initial = editing, state = editor,
            onSubmit = vm::testAndSave,
            onDismiss = { showEditor = false; vm.resetEditor() },
        )
    }
}

@Composable
private fun DashboardHero(storage: List<StorageCard>, connected: Int, onOpenTool: (HomeTool) -> Unit) {
    val hour = java.time.LocalTime.now().hour
    val greeting = when (hour) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Welcome back" }
    val used = storage.sumOf { it.used }
    val total = storage.sumOf { it.total }
    val ratio = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(ratio, animationSpec = tween(900), label = "dashboard-storage")
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Text(greeting, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("Your files. In control.", style = MaterialTheme.typography.headlineSmall)
            Text("A smarter space for everything you keep.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("STORAGE USED", style = MaterialTheme.typography.labelSmall)
                    Text(if (total > 0) Formatter.formatShortFileSize(LocalContext.current, used) else "Checking…", style = MaterialTheme.typography.titleLarge)
                    Text(if (total > 0) "of " + Formatter.formatShortFileSize(LocalContext.current, total) else "Local volumes", style = MaterialTheme.typography.labelSmall)
                }
                Column(Modifier.weight(1f)) {
                    Text("CONNECTED", style = MaterialTheme.typography.labelSmall)
                    Text(connected.toString(), style = MaterialTheme.typography.titleLarge)
                    Text("cloud & network locations", style = MaterialTheme.typography.labelSmall)
                }
            }
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(6.dp))
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilledTonalButton(onClick = { onOpenTool(HomeTool.ANALYZER) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.PieChart, null); Text("  Analyze") }
                androidx.compose.material3.FilledTonalButton(onClick = { onOpenTool(HomeTool.CLEANER) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.CleaningServices, null); Text("  Clean up") }
            }
        }
    }
}
@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun StorageCardView(s: StorageCard, onClick: () -> Unit) {
    val ctx = LocalContext.current
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(s.label, style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(progress = { if (s.total > 0) s.used.toFloat() / s.total else 0f }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            Text(
                "${Formatter.formatShortFileSize(ctx, s.used)} used of ${Formatter.formatShortFileSize(ctx, s.total)}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// ---------------------------------------------------------------- server editor

@Composable
private fun ConnectionEditor(initial: Connection?, state: EditorState, onSubmit: (Connection, String?) -> Unit, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(initial ?: Connection(kind = ConnKind.SFTP, name = "", host = "")) }
    val ctx = LocalContext.current
    var keyError by remember { mutableStateOf<String?>(null) }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                require(bytes.size <= 64 * 1024) { "That file is too large to be a key" }
                draft = draft.copy(privateKey = bytes.decodeToString())
                keyError = null
            }.onFailure { keyError = it.message }
        }
    }
    LaunchedEffect(state) { if (state == EditorState.Saved) onDismiss() }

    val busy = state == EditorState.Testing
    fun field(label: String, value: String, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) = @Composable {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, enabled = !busy,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (initial == null) "Add server" else "Edit server") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (initial == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConnKind.entries.forEach { k ->
                        FilterChip(selected = draft.kind == k, onClick = { draft = draft.copy(kind = k, port = k.defaultPort) }, label = { Text(k.name) })
                    }
                }
                Text(draft.kind.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                field("Name", draft.name) { draft = draft.copy(name = it) }()
                field("Address", draft.host) { draft = draft.copy(host = it, hostFingerprint = "") }()
                field("Port", draft.port.toString(), keyboard = KeyboardType.Number) {
                    draft = draft.copy(port = it.toIntOrNull() ?: draft.port, hostFingerprint = "")
                }()
                field(if (draft.kind == ConnKind.SMB) "Username (blank = guest)" else "Username", draft.username) { draft = draft.copy(username = it) }()
                field("Password", draft.password, secret = true) { draft = draft.copy(password = it) }()
                when (draft.kind) {
                    ConnKind.SFTP -> {
                        field("Start folder (optional)", draft.basePath) { draft = draft.copy(basePath = it) }()
                        Row(Modifier.padding(top = 8.dp)) {
                            OutlinedButton(onClick = { keyPicker.launch(arrayOf("*/*")) }, enabled = !busy) {
                                Text(if (draft.privateKey.isBlank()) "Import private key" else "Key loaded, replace")
                            }
                        }
                        keyError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium) }
                        if (draft.privateKey.isNotBlank()) field("Key passphrase (if any)", draft.passphrase, secret = true) { draft = draft.copy(passphrase = it) }()
                    }
                    ConnKind.SMB -> {
                        field("Share name", draft.share) { draft = draft.copy(share = it) }()
                        field("Domain (optional)", draft.domain) { draft = draft.copy(domain = it) }()
                        field("Start folder (optional)", draft.basePath) { draft = draft.copy(basePath = it) }()
                    }
                    ConnKind.WEBDAV -> field("Base path, e.g. /remote.php/dav/files/you", draft.basePath) { draft = draft.copy(basePath = it) }()
                }
                when (state) {
                    EditorState.Testing -> Row(Modifier.padding(top = 12.dp)) { CircularProgressIndicator(Modifier.padding(end = 12.dp)); Text("Connecting…") }
                    is EditorState.Error -> Text(state.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                    else -> Unit
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(draft, null) }, enabled = !busy) { Text("Test & save") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )

    if (state is EditorState.NeedsTrust) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Trust this server?") },
            text = {
                Column {
                    Text("This is the server's identity (host key fingerprint). Compare it with the one on your server, for example with ssh-keygen -lf on its host key file. Only continue if they match.")
                    Text(state.fingerprint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
                }
            },
            confirmButton = { TextButton(onClick = { onSubmit(draft, state.fingerprint) }) { Text("Trust & connect") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}
