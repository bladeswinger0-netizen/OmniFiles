package com.omnifiles.feature.security

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.VirtualFile
import com.omnifiles.core.jobs.TrashManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class AppResult(val facts: AppFacts, val assessment: Assessment, val apkPath: String?)
data class ApkResult(val file: VirtualFile, val facts: AppFacts?, val assessment: Assessment?)

sealed interface AppScanState {
    data object Idle : AppScanState
    data object Running : AppScanState
    data class Done(val results: List<AppResult>) : AppScanState
}

sealed interface FileScanState {
    data object Idle : FileScanState
    data class Running(val count: Long) : FileScanState
    data class Done(val findings: List<FileFinding>, val apks: List<ApkResult>) : FileScanState
}

data class ChecksumState(val name: String, val size: Long, val running: Boolean, val digests: Map<String, String> = emptyMap(), val error: String? = null)

@HiltViewModel
class SecurityViewModel @Inject constructor(
    private val provider: FileProvider,
    private val trash: TrashManager,
    private val reputation: ReputationService,
    private val keyStore: ApiKeyStore,
    @ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val inspector = AppInspector(ctx)

    private val _apps = MutableStateFlow<AppScanState>(AppScanState.Idle)
    val apps: StateFlow<AppScanState> = _apps.asStateFlow()
    private val _files = MutableStateFlow<FileScanState>(FileScanState.Idle)
    val files: StateFlow<FileScanState> = _files.asStateFlow()
    private val _audit = MutableStateFlow<List<AuditCheck>?>(null)
    val audit: StateFlow<List<AuditCheck>?> = _audit.asStateFlow()
    private val _checksum = MutableStateFlow<ChecksumState?>(null)
    val checksum: StateFlow<ChecksumState?> = _checksum.asStateFlow()
    private val _reputations = MutableStateFlow<Map<String, List<Reputation>>>(emptyMap())
    val reputations: StateFlow<Map<String, List<Reputation>>> = _reputations.asStateFlow()
    private val _checking = MutableStateFlow<Set<String>>(emptySet())
    val checking: StateFlow<Set<String>> = _checking.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    val keys: StateFlow<ApiKeys> = keyStore.keys

    fun consumeMessage() { _message.value = null }
    fun saveKeys(k: ApiKeys) { keyStore.save(k); _message.value = "Saved. Keys are stored encrypted on this device." }

    fun scanApps() {
        _apps.value = AppScanState.Running
        viewModelScope.launch(Dispatchers.IO) {
            val results = inspector.installed()
                .map { AppResult(it.facts, RiskEngine.assess(it.facts), it.apkPath) }
                .sortedByDescending { it.assessment.score }
            _apps.value = AppScanState.Done(results)
        }
    }

    fun scanFiles() {
        _files.value = FileScanState.Running(0)
        viewModelScope.launch {
            try {
                val root = provider.roots().firstOrNull() ?: error("No storage found")
                val r = DisguiseDetector.scan(root) { n -> _files.value = FileScanState.Running(n) }
                val apks = r.apks.map { f ->
                    val facts = f.localFile?.let { runCatching { inspector.apkFile(it.path) }.getOrNull() }
                    ApkResult(f, facts, facts?.let { RiskEngine.assess(it) })
                }.sortedByDescending { it.assessment?.score ?: -1 }
                _files.value = FileScanState.Done(r.findings, apks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _files.value = FileScanState.Idle
                _message.value = e.message ?: "Scan failed"
            }
        }
    }

    fun runAudit() {
        viewModelScope.launch(Dispatchers.IO) { _audit.value = DeviceAudit.evaluate(DeviceAuditCollector.collect(ctx)) }
    }

    /** Looks the file up by its SHA-256. Only the hash is sent. */
    fun checkReputation(id: String, path: String?) {
        if (path == null || id in _checking.value) return
        _checking.update { it + id }
        viewModelScope.launch {
            val result = runCatching {
                val sha = Checksums.compute(File(path).inputStream(), listOf("SHA-256")).getValue("SHA-256")
                reputation.lookup(sha)
            }.getOrElse { listOf(Reputation.Failed("Hash", it.message ?: "Couldn't read the file")) }
            _reputations.update { it + (id to result) }
            _checking.update { it - id }
        }
    }

    fun trashFile(f: VirtualFile) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!trash.canTrash(f) || runCatching { trash.trash(f) }.isFailure) { _message.value = "Couldn't move ${f.name} to the Recycle Bin"; return@launch }
            _files.update { s ->
                if (s is FileScanState.Done) FileScanState.Done(s.findings.filter { it.file.id != f.id }, s.apks.filter { it.file.id != f.id }) else s
            }
            _message.value = "Moved ${f.name} to the Recycle Bin"
        }
    }

    fun computeChecksums(uri: Uri) {
        viewModelScope.launch {
            var name = uri.lastPathSegment ?: "file"
            var size = 0L
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                }
            }
            _checksum.value = ChecksumState(name, size, running = true)
            _checksum.value = try {
                val input = ctx.contentResolver.openInputStream(uri) ?: error("Can't open the file")
                ChecksumState(name, size, running = false, digests = Checksums.compute(input))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ChecksumState(name, size, running = false, error = e.message ?: "Couldn't read the file")
            }
        }
    }
}
