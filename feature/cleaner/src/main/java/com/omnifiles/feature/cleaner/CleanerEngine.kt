package com.omnifiles.feature.cleaner

import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.security.MessageDigest

enum class JunkKind(val title: String, val hint: String) {
    TEMP("Temporary and log files", "Temp files, logs and unfinished downloads"),
    THUMBNAILS("Thumbnail caches", "Hidden gallery thumbnails; Android rebuilds them"),
    EMPTY_FILES("Empty files", "Files with no content"),
    EMPTY_FOLDERS("Empty folders", "Folders with nothing inside"),
    OLD_APKS("Installed app installers", "APK files for apps you already have"),
}

class JunkItem(val file: VirtualFile, val bytes: Long, val kind: JunkKind, val note: String = "")

/** Identical files. [files] is ordered best-original first; that one is kept, the rest are the extras. */
class DuplicateGroup(val each: Long, val files: List<VirtualFile>) {
    val keep get() = files.first()
    val extras get() = files.drop(1)
    val wasted get() = each * extras.size
}

class CleanReport(
    val junk: Map<JunkKind, List<JunkItem>>,
    val duplicates: List<DuplicateGroup>,
    val scannedFiles: Long,
) {
    val isEmpty get() = junk.values.all { it.isEmpty() } && duplicates.isEmpty()
    fun without(ids: Set<String>) = CleanReport(
        junk.mapValues { (_, v) -> v.filter { it.file.id !in ids } },
        duplicates.map { g -> DuplicateGroup(g.each, g.files.filter { it.id !in ids || it === g.keep }) }.filter { it.files.size > 1 },
        scannedFiles,
    )
}

data class ApkStatus(val installed: Boolean, val label: String)
fun interface ApkInspector { fun inspect(file: VirtualFile): ApkStatus? }

/**
 * Finds what is safe to clear: junk files, empty folders, installers of apps you already have and exact duplicates.
 * It never deletes anything: the caller decides, and everything goes to the Recycle Bin.
 * (Android doesn't allow any app to clear other apps' caches, so there is no fake "cache cleaner" here.)
 */
object CleanerEngine {
    private val TEMP_EXT = setOf("tmp", "temp", "log", "crdownload", "part", "partial", "download", "dmp")
    private val TEMP_NAMES = setOf("thumbs.db", ".ds_store", "desktop.ini")
    private val KEEP_EMPTY = setOf(".nomedia", ".gitkeep", ".keep")
    private val STANDARD_DIRS = setOf(
        "dcim", "download", "downloads", "pictures", "movies", "music", "documents", "alarms",
        "notifications", "ringtones", "podcasts", "audiobooks", "recordings",
    )
    private const val MIN_DUP_BYTES = 1024L
    private const val PARTIAL = 64L * 1024
    private const val MAX_DEPTH = 64

    suspend fun scan(
        root: VirtualFile,
        apks: ApkInspector,
        onProgress: (stage: String, count: Long) -> Unit = { _, _ -> },
    ): CleanReport {
        val junk = JunkKind.entries.associateWith { ArrayList<JunkItem>() }
        val bySize = HashMap<Long, MutableList<VirtualFile>>()
        var files = 0L

        /** Returns true if the whole tree below [dir] holds no files at all. */
        suspend fun walk(dir: VirtualFile, depth: Int, inThumbs: Boolean): Boolean {
            currentCoroutineContext().ensureActive()
            val thumbs = inThumbs || dir.name.equals(".thumbnails", ignoreCase = true)
            var hasFile = false
            var allKidsEmpty = true
            val emptyKids = ArrayList<VirtualFile>()
            for (c in runCatching { dir.list() }.getOrDefault(emptyList())) {
                if (c.isDirectory) {
                    // Our own Recycle Bin and other apps' data folders count as content: never reported, never emptied.
                    if (c.name == ".OmniFiles" || (depth == 0 && c.name.equals("android", ignoreCase = true))) {
                        allKidsEmpty = false
                        continue
                    }
                    val empty = if (depth < MAX_DEPTH) walk(c, depth + 1, thumbs) else false
                    if (empty) emptyKids += c else allKidsEmpty = false
                } else {
                    hasFile = true
                    files++
                    val lname = c.name.lowercase()
                    val ext = lname.substringAfterLast('.', "")
                    when {
                        thumbs || lname.startsWith(".thumbdata") -> junk.getValue(JunkKind.THUMBNAILS).add(JunkItem(c, c.size, JunkKind.THUMBNAILS))
                        lname in TEMP_NAMES || ext in TEMP_EXT || lname.endsWith("~") -> junk.getValue(JunkKind.TEMP).add(JunkItem(c, c.size, JunkKind.TEMP))
                        c.size == 0L && lname !in KEEP_EMPTY -> junk.getValue(JunkKind.EMPTY_FILES).add(JunkItem(c, 0, JunkKind.EMPTY_FILES))
                        ext == "apk" -> apks.inspect(c)?.takeIf { it.installed }?.let {
                            junk.getValue(JunkKind.OLD_APKS).add(JunkItem(c, c.size, JunkKind.OLD_APKS, "${it.label} is already installed"))
                        }
                    }
                    if (c.size >= MIN_DUP_BYTES) bySize.getOrPut(c.size) { ArrayList() }.add(c)
                    if (files % 400 == 0L) { onProgress("Scanning files", files); yield() }
                }
            }
            val thisEmpty = !hasFile && allKidsEmpty
            // Report only the top-most empty folders: if this folder is empty too, its parent decides.
            // The standard top-level folders (DCIM, Download...) are never reported even when empty.
            if (!thisEmpty) {
                emptyKids.filterNot { depth == 0 && it.name.lowercase() in STANDARD_DIRS }
                    .forEach { junk.getValue(JunkKind.EMPTY_FOLDERS).add(JunkItem(it, 0, JunkKind.EMPTY_FOLDERS)) }
            }
            return thisEmpty
        }

        walk(root, 0, false)
        onProgress("Scanning files", files)

        val groups = ArrayList<DuplicateGroup>()
        var compared = 0L
        for ((size, list) in bySize) {
            if (list.size < 2) continue
            for (cands in list.groupBy { hash(it, PARTIAL) }.values) {
                if (cands.size < 2) continue
                val identical = if (size <= PARTIAL) listOf(cands) else cands.groupBy { hash(it, Long.MAX_VALUE) }.values.toList()
                for (same in identical) {
                    if (same.size < 2) continue
                    val ordered = same.sortedWith(compareBy({ it.lastModified }, { it.id.length }))
                    groups.add(DuplicateGroup(size, ordered))
                }
                compared += cands.size
                if (compared % 50 == 0L) { onProgress("Comparing duplicates", compared); yield() }
            }
        }
        return CleanReport(junk, groups.sortedByDescending { it.wasted }, files)
    }

    private suspend fun hash(f: VirtualFile, limit: Long): String? = runCatching {
        currentCoroutineContext().ensureActive()
        val md = MessageDigest.getInstance("SHA-256")
        f.openInput().use { input ->
            val buf = ByteArray(64 * 1024)
            var left = limit
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                md.update(buf, 0, n)
                left -= n
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
