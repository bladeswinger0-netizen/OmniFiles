package com.omnifiles.feature.archive

internal data class EntryInfo(val path: String, val isDir: Boolean, val size: Long, val modified: Long)

/** Flat entry list -> folder tree. Synthesises folders that archives don't store explicitly. */
internal class ArchiveIndex(raw: List<EntryInfo>) {
    private val byPath = LinkedHashMap<String, EntryInfo>()
    private val children = HashMap<String, MutableList<EntryInfo>>()

    init {
        for (e in raw) {
            ensureDir(parentOf(e.path))
            byPath[e.path] = e
        }
        for (e in byPath.values) children.getOrPut(parentOf(e.path)) { mutableListOf() }.add(e)
    }

    fun get(path: String): EntryInfo? = byPath[path]
    fun children(dirPath: String): List<EntryInfo> = children[dirPath] ?: emptyList()

    private fun ensureDir(p: String) {
        if (p.isEmpty() || p in byPath) return
        ensureDir(parentOf(p))
        byPath[p] = EntryInfo(p, true, 0, 0)
    }

    private fun parentOf(p: String) = p.substringBeforeLast('/', "")
}
