package com.omnifiles.feature.tools

import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import java.util.PriorityQueue

enum class Category(val label: String) {
    IMAGES("Images"), VIDEO("Video"), AUDIO("Audio"), DOCUMENTS("Documents"), ARCHIVES("Archives"), APPS("Apps"), OTHER("Other")
}

fun categoryOf(name: String): Category = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng", "raw", "svg" -> Category.IMAGES
    "mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v" -> Category.VIDEO
    "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr" -> Category.AUDIO
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "md", "rtf", "epub", "csv" -> Category.DOCUMENTS
    "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz" -> Category.ARCHIVES
    "apk", "xapk", "apks", "aab" -> Category.APPS
    else -> Category.OTHER
}

data class CategoryStat(val bytes: Long = 0, val count: Long = 0)
class SizedFile(val file: VirtualFile, val bytes: Long)

class ScanResult(
    val totalBytes: Long,
    val totalFiles: Long,
    val categories: Map<Category, CategoryStat>,
    val largestFiles: List<SizedFile>,
    val largestFolders: List<SizedFile>,
) {
    /** The result after the given files were removed (e.g. moved to the Recycle Bin), without rescanning. */
    fun without(ids: Set<String>): ScanResult {
        val gone = largestFiles.filter { it.file.id in ids }
        val cats = categories.toMutableMap()
        for (g in gone) {
            val c = categoryOf(g.file.name)
            val s = cats[c] ?: continue
            cats[c] = CategoryStat((s.bytes - g.bytes).coerceAtLeast(0), (s.count - 1).coerceAtLeast(0))
        }
        return ScanResult(
            (totalBytes - gone.sumOf { it.bytes }).coerceAtLeast(0), (totalFiles - gone.size).coerceAtLeast(0), cats,
            largestFiles.filter { it.file.id !in ids }, largestFolders,
        )
    }
}

/** Walks a storage tree once, keeping only the figures that matter, so it stays light on very large devices. */
object StorageAnalyzer {
    const val TOP_FILES = 50
    const val TOP_FOLDERS = 30
    private const val MAX_DIRS = 500_000
    private const val MAX_DEPTH = 64 // also guards against symlink loops

    suspend fun scan(root: VirtualFile, onProgress: (files: Long, bytes: Long) -> Unit = { _, _ -> }): ScanResult {
        val catBytes = LongArray(Category.entries.size)
        val catCount = LongArray(Category.entries.size)
        val fileHeap = PriorityQueue<SizedFile>(compareBy { it.bytes })
        val dirHeap = PriorityQueue<SizedFile>(compareBy { it.bytes })
        var files = 0L
        var bytes = 0L
        var dirs = 0

        suspend fun walk(dir: VirtualFile, depth: Int): Long {
            currentCoroutineContext().ensureActive()
            var total = 0L
            for (c in runCatching { dir.list() }.getOrDefault(emptyList())) {
                if (c.isDirectory) {
                    if (++dirs <= MAX_DIRS && depth < MAX_DEPTH) total += walk(c, depth + 1)
                } else {
                    val s = c.size
                    total += s; bytes += s; files++
                    val cat = categoryOf(c.name).ordinal
                    catBytes[cat] += s; catCount[cat]++
                    fileHeap.add(SizedFile(c, s))
                    if (fileHeap.size > TOP_FILES) fileHeap.poll()
                    if (files % 500 == 0L) { onProgress(files, bytes); yield() }
                }
            }
            if (depth > 0 && total > 0) {
                dirHeap.add(SizedFile(dir, total))
                if (dirHeap.size > TOP_FOLDERS) dirHeap.poll()
            }
            return total
        }

        walk(root, 0)
        onProgress(files, bytes)
        return ScanResult(
            bytes, files,
            Category.entries.associateWith { CategoryStat(catBytes[it.ordinal], catCount[it.ordinal]) },
            fileHeap.sortedByDescending { it.bytes },
            dirHeap.sortedByDescending { it.bytes },
        )
    }
}
