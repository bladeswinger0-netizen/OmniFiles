package com.omnifiles.feature.security

import com.omnifiles.core.fs.VirtualFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

enum class Signature { ZIP, DEX, ELF, PE, SCRIPT, PDF, PNG, JPEG, GIF, UNKNOWN }

data class FileFinding(val file: VirtualFile, val level: Level, val reason: String)

/** Catches files that pretend to be something harmless: a "photo" that is really a program, double extensions, etc. */
object DisguiseDetector {
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val MEDIA = setOf("mp3", "mp4", "mkv", "avi", "mov", "m4a", "wav", "flac", "3gp", "webm")
    private val PLAIN_DOCS = setOf("pdf", "txt", "rtf", "csv")
    private val WINDOWS_PROGRAMS = setOf("exe", "scr", "bat", "cmd", "vbs", "msi", "ps1")
    private val DOUBLE = Regex(
        ".+\\.(jpg|jpeg|png|gif|pdf|doc|docx|xls|xlsx|ppt|pptx|txt|mp3|mp4)\\.(apk|exe|bat|cmd|scr|js|vbs|sh|jar|com|msi|ps1)$",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_FILES = 300_000

    fun sniff(h: ByteArray): Signature {
        fun at(i: Int) = h.getOrNull(i)?.toInt()?.and(0xFF) ?: -1
        return when {
            at(0) == 0x50 && at(1) == 0x4B && at(2) == 0x03 && at(3) == 0x04 -> Signature.ZIP
            at(0) == 0x64 && at(1) == 0x65 && at(2) == 0x78 && at(3) == 0x0A -> Signature.DEX
            at(0) == 0x7F && at(1) == 0x45 && at(2) == 0x4C && at(3) == 0x46 -> Signature.ELF
            at(0) == 0x4D && at(1) == 0x5A -> Signature.PE
            at(0) == 0x23 && at(1) == 0x21 -> Signature.SCRIPT
            at(0) == 0x25 && at(1) == 0x50 && at(2) == 0x44 && at(3) == 0x46 -> Signature.PDF
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> Signature.PNG
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> Signature.JPEG
            at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x38 -> Signature.GIF
            else -> Signature.UNKNOWN
        }
    }

    /** True when the name alone makes the content worth sniffing. */
    fun needsLook(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE || ext in MEDIA || ext in PLAIN_DOCS || ext in WINDOWS_PROGRAMS || DOUBLE.matches(name)
    }

    fun evaluate(name: String, head: ByteArray): Pair<Level, String>? {
        if (DOUBLE.matches(name)) return Level.HIGH to "Pretends to be a document, picture or media file but is really a program (double extension)"
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in WINDOWS_PROGRAMS) return Level.MEDIUM to "Windows program: harmless on Android, but don't run it on a PC unless you trust where it came from"
        val claimsPlain = ext in IMAGE || ext in MEDIA || ext in PLAIN_DOCS
        if (!claimsPlain) return null
        return when (sniff(head)) {
            Signature.ELF -> Level.HIGH to "Named .$ext but contains a native Android/Linux program"
            Signature.DEX -> Level.HIGH to "Named .$ext but contains Android app code"
            Signature.PE -> Level.HIGH to "Named .$ext but contains a Windows program"
            Signature.SCRIPT -> Level.MEDIUM to "Named .$ext but contains a script"
            Signature.ZIP -> Level.MEDIUM to "Named .$ext but is really a ZIP or APK archive"
            else -> null
        }
    }

    class ScanResult(val findings: List<FileFinding>, val apks: List<VirtualFile>)

    suspend fun scan(root: VirtualFile, onProgress: (Long) -> Unit = {}): ScanResult {
        val findings = ArrayList<FileFinding>()
        val apks = ArrayList<VirtualFile>()
        var seen = 0L
        suspend fun walk(dir: VirtualFile, depth: Int) {
            currentCoroutineContext().ensureActive()
            for (c in runCatching { dir.list() }.getOrDefault(emptyList())) {
                if (seen >= MAX_FILES) return
                if (c.isDirectory) {
                    if (c.name != ".OmniFiles" && !(depth == 0 && c.name.equals("android", true)) && depth < 64) walk(c, depth + 1)
                    continue
                }
                seen++
                if (c.name.endsWith(".apk", ignoreCase = true) && !DOUBLE.matches(c.name)) apks += c
                if (needsLook(c.name)) {
                    val head = runCatching { c.openInput().use { i -> ByteArray(16).also { b -> val n = i.read(b); if (n < 4) b.fill(0) } } }.getOrNull()
                    val verdict = evaluate(c.name, head ?: ByteArray(16))
                    if (verdict != null) findings += FileFinding(c, verdict.first, verdict.second)
                }
                if (seen % 500 == 0L) { onProgress(seen); yield() }
            }
        }
        walk(root, 0)
        onProgress(seen)
        return ScanResult(findings.sortedByDescending { it.level }, apks)
    }
}
