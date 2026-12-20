package com.omnifiles.core.fs

/** Resolves ids like "local:/storage/emulated/0/DCIM" to a VirtualFile via the right provider. */
class ProviderRegistry(providers: List<FileProvider>) {
    private val byScheme = providers.associateBy { it.scheme }
    private val openers = providers.filterIsInstance<FolderOpener>()

    suspend fun resolve(id: String): VirtualFile? {
        val i = id.indexOf(':')
        if (i <= 0) return null
        return byScheme[id.substring(0, i)]?.resolve(id.substring(i + 1))
    }

    fun isArchive(file: VirtualFile): Boolean = openers.any { it.canOpen(file) }

    /**
     * If [file] is an archive, returns its root as a browsable folder.
     * Throws [ArchivePasswordException] if it is encrypted and [password] is missing or wrong.
     */
    suspend fun asFolder(file: VirtualFile, password: String? = null): VirtualFile? =
        openers.firstNotNullOfOrNull { if (it.canOpen(file)) it.asFolder(file, password) else null }
}
