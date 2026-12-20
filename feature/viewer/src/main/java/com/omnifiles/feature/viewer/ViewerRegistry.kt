package com.omnifiles.feature.viewer

import com.omnifiles.core.fs.VirtualFile
import com.omnifiles.feature.office.OfficeKind

enum class ViewerKind { IMAGE, VIDEO, AUDIO, PDF, OFFICE, TEXT, UNSUPPORTED }

/** Decides which built-in viewer handles a file. Legacy .doc/.xls/.ppt fall through to "Open with…". */
object ViewerRegistry {
    private val textExtensions = setOf(
        "txt", "md", "json", "xml", "csv", "tsv", "log", "kt", "kts", "java", "py", "js", "ts", "html", "css",
        "yml", "yaml", "toml", "ini", "conf", "sh", "gradle", "properties", "c", "cpp", "h", "rs", "go", "sql", "svg",
    )

    fun kindOf(file: VirtualFile): ViewerKind {
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = file.mimeType.orEmpty()
        return when {
            ext == "svg" -> ViewerKind.TEXT // no SVG decoder bundled; show the markup
            mime.startsWith("image/") -> ViewerKind.IMAGE
            mime.startsWith("video/") -> ViewerKind.VIDEO
            mime.startsWith("audio/") -> ViewerKind.AUDIO
            mime == "application/pdf" || ext == "pdf" -> ViewerKind.PDF
            OfficeKind.fromName(file.name) != null -> ViewerKind.OFFICE
            mime.startsWith("text/") || ext in textExtensions -> ViewerKind.TEXT
            else -> ViewerKind.UNSUPPORTED
        }
    }
}
