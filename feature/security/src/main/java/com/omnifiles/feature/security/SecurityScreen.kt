package com.omnifiles.feature.security

import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class Page(val title: String) {
    HUB("Security"), APPS("Installed apps"), FILES("Files and installers"), AUDIT("Device security check"), CHECKSUM("File checksums")
}

@Composable
private fun levelColor(l: Level): Color = when (l) {
    Level.HIGH -> MaterialTheme.colorScheme.error
    Level.MEDIUM -> MaterialTheme.colorScheme.tertiary
    Level.LOW -> MaterialTheme.colorScheme.primary
}

private fun describe(r: Reputation) = when (r) {
    is Reputation.Malicious -> "${r.source}: MALICIOUS. ${r.detail}"
    is Reputation.Suspicious -> "${r.source}: suspicious. ${r.detail}"
    is Reputation.Clean -> "${r.source}: no detections. ${r.detail}"
    is Reputation.Unknown -> "${r.source}: not in its database (that is neither good nor bad)"
    is Reputation.Failed -> "${r.source}: ${r.message}"
    is Reputation.NoKey -> "${r.source}: online lookup skipped — no API key configured; on-device checks still work normally"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityScreen(onBack: () -> Unit, vm: SecurityViewModel = hiltViewModel()) {
    var page by rememberSaveable { mutableStateOf(Page.HUB) }
    var showKeys by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }
    BackHandler(enabled = page != Page.HUB) { page = Page.HUB }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(page.title) },
                navigationIcon = { IconButton(onClick = { if (page == Page.HUB) onBack() else page = Page.HUB }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (page) {
                Page.HUB -> Hub(onOpen = { p ->
                    when (p) { Page.APPS -> vm.scanApps(); Page.FILES -> vm.scanFiles(); Page.AUDIT -> vm.runAudit(); else -> Unit }
                    page = p
                }, onKeys = { showKeys = true })
                Page.APPS -> AppsPage(vm)
                Page.FILES -> FilesPage(vm)
                Page.AUDIT -> AuditPage(vm)
                Page.CHECKSUM -> ChecksumPage(vm)
            }
        }
    }
    if (showKeys) KeysDialog(vm.keys.collectAsStateWithLifecycle().value, onSave = { vm.saveKeys(it); showKeys = false }, onDismiss = { showKeys = false })
}

@Composable
private fun Hub(onOpen: (Page) -> Unit, onKeys: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.VerifiedUser, null, Modifier.padding(end = 14.dp), tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Protection centre", style = MaterialTheme.typography.titleMedium)
                        Text("On-device checks work without API keys. Online reputation lookups are optional.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                        Text("Keep Google Play Protect enabled for app installation protection.", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        val cards = listOf(
            Triple(Page.APPS, "Scan installed apps", "Explains which apps hold powerful or unusual permissions"),
            Triple(Page.FILES, "Scan files and installers", "Finds disguised programs and rates APK files before you install them"),
            Triple(Page.AUDIT, "Device security check", "Screen lock, patches, debugging, accessibility, root and more"),
            Triple(Page.CHECKSUM, "File checksums", "MD5, SHA-1, SHA-256, SHA-512 and a compare box to verify downloads"),
        )
        items(cards) { (p, t, s) ->
            ElevatedCard(onClick = { onOpen(p) }, modifier = Modifier.fillMaxWidth()) {
                ListItem(
                    leadingContent = {
                        Icon(
                            when (p) {
                                Page.APPS -> Icons.Default.Apps
                                Page.FILES -> Icons.Default.FolderOpen
                                Page.AUDIT -> Icons.Default.VerifiedUser
                                Page.CHECKSUM -> Icons.Default.Tag
                                else -> Icons.Default.VerifiedUser
                            },
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    headlineContent = { Text(t) },
                    supportingContent = { Text(s) },
                )
            }
        }
        item {
            ElevatedCard(onClick = onKeys, modifier = Modifier.fillMaxWidth()) {
                ListItem(headlineContent = { Text("Reputation lookup (optional)") }, supportingContent = { Text("Add free VirusTotal / MalwareBazaar keys to check a file's hash") })
            }
        }
        item {
            Text(
                "Photo privacy: in the file browser, select photos and choose More, then Remove photo metadata. " +
                    "It saves a copy without location, camera and date information.",
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun Busy(text: String) = Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    CircularProgressIndicator(); Text(text, Modifier.padding(top = 16.dp))
}

@Composable
private fun ReputationBlock(id: String, path: String?, vm: SecurityViewModel) {
    val results by vm.reputations.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val keys by vm.keys.collectAsStateWithLifecycle()
    val hasOnlineProvider = keys.virusTotal.isNotBlank() || keys.malwareBazaar.isNotBlank()
    Column {
        results[id]?.forEach { Text(describe(it), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp)) }
        if (path != null && id !in results && hasOnlineProvider) OutlinedButton(onClick = { vm.checkReputation(id, path) }, enabled = id !in checking) {
            Text(if (id in checking) "Checking…" else "Optional online lookup · hash only")
        } else if (path != null && id !in results) {
            Text("Built-in checks are available without an API key. Online reputation lookup is optional and currently off.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun AssessmentCard(title: String, subtitle: String, a: Assessment?, extra: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (a != null) Text("${a.level.name} (${a.score})", color = levelColor(a.level), style = MaterialTheme.typography.labelLarge)
            }
            if (open) {
                a?.findings?.forEach { Text("+${it.points}  ${it.text}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                if (a != null && a.findings.isEmpty()) Text("Nothing unusual found.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                Box(Modifier.padding(top = 8.dp)) { extra() }
            }
        }
    }
}

@Composable
private fun AppsPage(vm: SecurityViewModel) {
    val s by vm.apps.collectAsStateWithLifecycle()
    when (val st = s) {
        AppScanState.Idle, AppScanState.Running -> Busy("Reading installed apps…")
        is AppScanState.Done -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                val n = { l: Level -> st.results.count { it.assessment.level == l } }
                Text("${st.results.size} apps: ${n(Level.HIGH)} high, ${n(Level.MEDIUM)} medium, ${n(Level.LOW)} low. Tap an app to see why. These are indicators, not proof.", style = MaterialTheme.typography.bodySmall)
            }
            items(st.results, key = { it.facts.packageName }) { r ->
                AssessmentCard(r.facts.label, r.facts.packageName, r.assessment) { ReputationBlock(r.facts.packageName, r.apkPath, vm) }
            }
        }
    }
}

@Composable
private fun FilesPage(vm: SecurityViewModel) {
    val s by vm.files.collectAsStateWithLifecycle()
    when (val st = s) {
        FileScanState.Idle -> Busy("Starting…")
        is FileScanState.Running -> Busy("Scanning… ${st.count} files")
        is FileScanState.Done -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("Suspicious files", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            if (st.findings.isEmpty()) item { Text("No disguised or suspicious files found.", style = MaterialTheme.typography.bodySmall) }
            items(st.findings, key = { "f" + it.file.id }) { f ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row {
                            Text(f.file.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text(f.level.name, color = levelColor(f.level), style = MaterialTheme.typography.labelLarge)
                        }
                        Text(f.reason, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        TextButton(onClick = { vm.trashFile(f.file) }) { Text("Move to Recycle Bin") }
                    }
                }
            }
            item { Text("Installer files (.apk)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp)) }
            if (st.apks.isEmpty()) item { Text("No APK files found.", style = MaterialTheme.typography.bodySmall) }
            items(st.apks, key = { "a" + it.file.id }) { a ->
                AssessmentCard(a.facts?.label ?: a.file.name, a.facts?.packageName ?: "Couldn't read this file", a.assessment) {
                    Column {
                        ReputationBlock(a.file.id, a.file.localFile?.path, vm)
                        TextButton(onClick = { vm.trashFile(a.file) }) { Text("Move to Recycle Bin") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditPage(vm: SecurityViewModel) {
    val checks by vm.audit.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val list = checks ?: return Busy("Checking your device…")
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Security score ${DeviceAudit.score(list)} / 100", style = MaterialTheme.typography.headlineSmall) }
        items(list, key = { it.id }) { c ->
            val (word, color) = when (c.status) {
                Status.OK -> "OK" to MaterialTheme.colorScheme.primary
                Status.WARN -> "REVIEW" to MaterialTheme.colorScheme.tertiary
                Status.BAD -> "FIX" to MaterialTheme.colorScheme.error
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row { Text(c.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Text(word, color = color, style = MaterialTheme.typography.labelLarge) }
                    Text(c.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    c.settingsAction?.let { action ->
                        if (c.status != Status.OK) TextButton(onClick = {
                            runCatching { ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }) { Text("Open settings") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChecksumPage(vm: SecurityViewModel) {
    val st by vm.checksum.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var expected by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::computeChecksums) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Choose a file") } }
        st?.let { c ->
            item { Text("${c.name}  •  ${Formatter.formatShortFileSize(ctx, c.size)}", style = MaterialTheme.typography.titleSmall) }
            if (c.running) item { CircularProgressIndicator() }
            c.error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error) } }
            if (c.digests.isNotEmpty()) {
                items(c.digests.entries.toList()) { (algo, hex) ->
                    Column {
                        Text(algo + if (algo == "MD5" || algo == "SHA-1") "  (legacy, fine for checking downloads only)" else "", style = MaterialTheme.typography.labelMedium)
                        Text(hex, style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    OutlinedTextField(expected, { expected = it }, label = { Text("Paste the expected hash to compare") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    if (expected.isNotBlank()) {
                        val hit = c.digests.entries.firstOrNull { Checksums.matches(expected, it.value) }
                        Text(
                            if (hit != null) "Match: the ${hit.key} hash is identical." else "No match. The file is different from what that hash describes${Checksums.identify(expected)?.let { " (compared as $it)" }.orEmpty()}.",
                            color = if (hit != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KeysDialog(current: ApiKeys, onSave: (ApiKeys) -> Unit, onDismiss: () -> Unit) {
    var vt by remember { mutableStateOf(current.virusTotal) }
    var mb by remember { mutableStateOf(current.malwareBazaar) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reputation lookup") },
        text = {
            Column {
                Text(
                    "Only a file's SHA-256 hash is sent, never the file. Keys are free: create an account at virustotal.com and at bazaar.abuse.ch. " +
                        "VirusTotal's free key is for personal, non-commercial use (4 lookups per minute, 500 per day).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(vt, { vt = it }, label = { Text("VirusTotal API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.padding(top = 8.dp))
                OutlinedTextField(mb, { mb = it }, label = { Text("MalwareBazaar Auth-Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(ApiKeys(vt, mb)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
