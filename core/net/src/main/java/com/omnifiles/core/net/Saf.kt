package com.omnifiles.core.net

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import com.omnifiles.core.fs.Capability
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.VirtualFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class SafRoot(val treeUri: String, val name: String)

/**
 * Folders the user granted through the system picker. Google Drive, OneDrive, Dropbox, SD cards and USB
 * drives all appear there through Android's Storage Access Framework: no API keys, no sign-in code in this app.
 */
@Singleton
class SafStore @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("saf", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SafRoot.serializer())
    private val state = MutableStateFlow(load())

    val roots: StateFlow<List<SafRoot>> = state.asStateFlow()

    private val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun add(treeUri: Uri): SafRoot {
        ctx.contentResolver.takePersistableUriPermission(treeUri, rw)
        val doc = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val name = Saf.displayName(ctx.contentResolver, doc) ?: treeUri.lastPathSegment ?: "Storage"
        val root = SafRoot(treeUri.toString(), name)
        save(state.value.filterNot { it.treeUri == root.treeUri } + root)
        return root
    }

    fun remove(root: SafRoot) {
        runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(root.treeUri), rw) }
        save(state.value.filterNot { it.treeUri == root.treeUri })
    }

    private fun load(): List<SafRoot> =
        sp.getString("roots", null)?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() } ?: emptyList()

    private fun save(list: List<SafRoot>) {
        sp.edit().putString("roots", json.encodeToString(serializer, list)).apply()
        state.value = list
    }
}

class SafProvider(private val ctx: Context, private val store: SafStore) : FileProvider {
    override val scheme = "saf"

    override suspend fun roots(): List<VirtualFile> = withContext(Dispatchers.IO) {
        store.roots.value.mapNotNull { r ->
            val tree = Uri.parse(r.treeUri)
            Saf.node(ctx, tree, DocumentsContract.getTreeDocumentId(tree), null, r.name)
        }
    }

    /** Ids look like "saf:<encoded tree uri>!<encoded document id>". Only folders the user granted can be resolved. */
    override suspend fun resolve(path: String): VirtualFile? = withContext(Dispatchers.IO) {
        val i = path.indexOf('!')
        if (i < 0) return@withContext null
        val tree = Uri.parse(Uri.decode(path.substring(0, i)))
        val granted = store.roots.value.firstOrNull { it.treeUri == tree.toString() } ?: return@withContext null
        val docId = Uri.decode(path.substring(i + 1))
        val isRoot = docId == DocumentsContract.getTreeDocumentId(tree)
        Saf.node(ctx, tree, docId, null, if (isRoot) granted.name else null)
    }
}

internal object Saf {
    private val COLS = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
    )

    fun displayName(r: ContentResolver, docUri: Uri): String? =
        r.query(docUri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    fun node(ctx: Context, tree: Uri, docId: String, parentId: String?, rootName: String?): SafVirtualFile? =
        ctx.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, docId), COLS, null, null, null)
            ?.use { c -> if (c.moveToFirst()) fromCursor(ctx, tree, c, parentId, rootName) else null }

    fun children(ctx: Context, tree: Uri, docId: String): List<SafVirtualFile> =
        ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), COLS, null, null, null)
            ?.use { c -> buildList { while (c.moveToNext()) add(fromCursor(ctx, tree, c, docId, null)) } } ?: emptyList()

    fun parentOf(ctx: Context, tree: Uri, docId: String): String? = runCatching {
        DocumentsContract.findDocumentPath(ctx.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, docId))
            ?.path?.let { it.getOrNull(it.size - 2) }
    }.getOrNull()

    private fun fromCursor(ctx: Context, tree: Uri, c: android.database.Cursor, parentId: String?, rootName: String?) =
        SafVirtualFile(
            ctx = ctx, tree = tree, docId = c.getString(0), label = c.getString(1) ?: "", mime = c.getString(2),
            length = if (c.isNull(3)) 0L else c.getLong(3), modified = if (c.isNull(4)) 0L else c.getLong(4),
            flags = c.getInt(5), parentDocId = parentId, rootName = rootName,
        )
}

internal class SafVirtualFile(
    private val ctx: Context,
    internal val tree: Uri,
    internal val docId: String,
    private val label: String,
    private val mime: String?,
    private val length: Long,
    private val modified: Long,
    private val flags: Int,
    private val parentDocId: String?,
    private val rootName: String?,
) : VirtualFile {

    private val resolver get() = ctx.contentResolver
    private val isRoot get() = docId == DocumentsContract.getTreeDocumentId(tree)
    internal val docUri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    override val id get() = "saf:${Uri.encode(tree.toString())}!${Uri.encode(docId)}"
    override val name: String get() = if (isRoot && rootName != null) rootName else label
    override val isDirectory get() = mime == Document.MIME_TYPE_DIR
    override val size get() = if (isDirectory) 0L else length
    override val lastModified get() = modified
    override val mimeType: String? get() = if (isDirectory) null else mime
    override val parent: VirtualFile? get() {
        if (isRoot) return null
        val pid = parentDocId ?: Saf.parentOf(ctx, tree, docId) ?: return null
        return Saf.node(ctx, tree, pid, null, null)
    }
    override val capabilities: Set<Capability> get() = buildSet {
        add(Capability.READ)
        val canWrite = if (isDirectory) flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0 else flags and Document.FLAG_SUPPORTS_WRITE != 0
        if (canWrite) add(Capability.WRITE)
        if (flags and Document.FLAG_SUPPORTS_DELETE != 0) add(Capability.DELETE)
        if (flags and Document.FLAG_SUPPORTS_RENAME != 0) add(Capability.RENAME)
    }

    override suspend fun list(): List<VirtualFile> = withContext(Dispatchers.IO) { Saf.children(ctx, tree, docId) }

    override suspend fun openInput(): InputStream = withContext(Dispatchers.IO) {
        resolver.openInputStream(docUri) ?: throw IOException("Can't open $label")
    }

    override suspend fun openOutput(append: Boolean): OutputStream = withContext(Dispatchers.IO) {
        resolver.openOutputStream(docUri, if (append) "wa" else "wt") ?: throw IOException("Can't write $label")
    }

    private fun created(uri: Uri?, what: String): VirtualFile {
        val newId = uri?.let { DocumentsContract.getDocumentId(it) } ?: throw IOException("Couldn't create $what")
        return Saf.node(ctx, tree, newId, docId, null) ?: throw IOException("Couldn't read back $what")
    }

    override suspend fun createDirectory(name: String): VirtualFile = withContext(Dispatchers.IO) {
        created(DocumentsContract.createDocument(resolver, docUri, Document.MIME_TYPE_DIR, name), name)
    }

    override suspend fun createFile(name: String): VirtualFile = withContext(Dispatchers.IO) {
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        created(DocumentsContract.createDocument(resolver, docUri, type, name), name)
    }

    override suspend fun rename(newName: String): VirtualFile = withContext(Dispatchers.IO) {
        created(DocumentsContract.renameDocument(resolver, docUri, newName), newName)
    }

    override suspend fun delete() {
        withContext(Dispatchers.IO) { if (!DocumentsContract.deleteDocument(resolver, docUri)) throw IOException("Couldn't delete $label") }
    }

    override suspend fun moveTo(dir: VirtualFile): VirtualFile? = withContext(Dispatchers.IO) {
        val target = dir as? SafVirtualFile ?: return@withContext null
        val from = parentDocId ?: Saf.parentOf(ctx, tree, docId)
        if (target.tree != tree || from == null || flags and Document.FLAG_SUPPORTS_MOVE == 0) return@withContext null
        val moved = DocumentsContract.moveDocument(resolver, docUri, DocumentsContract.buildDocumentUriUsingTree(tree, from), target.docUri)
        moved?.let { created(it, label) }
    }
}
