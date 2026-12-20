package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipFile

internal object Xml {
    /** Overridable so JVM unit tests can plug in kXML. On a device this is Android's own pull parser. */
    var parserFactory: () -> XmlPullParser = { android.util.Xml.newPullParser() }

    fun parser(input: InputStream): XmlPullParser = parserFactory().apply { setInput(input, null) }

    var serializerFactory: () -> XmlSerializer = { android.util.Xml.newSerializer() }

    fun serializer(out: OutputStream): XmlSerializer = serializerFactory().apply { setOutput(out, "UTF-8") }
}

internal fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

internal class LegacyOrEncryptedException :
    IOException("This file is password-protected or uses the old binary format (.doc, .xls, .ppt).")

internal data class Rel(val id: String, val type: String, val target: String, val external: Boolean)

/** Resolves a relationship target against the folder of the part that declares it. */
internal fun resolvePart(baseDir: String, target: String): String {
    if (target.startsWith("/")) return target.trimStart('/')
    val parts = ArrayDeque<String>()
    baseDir.split('/').filter { it.isNotEmpty() }.forEach(parts::addLast)
    for (seg in target.split('/')) when (seg) {
        "", "." -> Unit
        ".." -> parts.removeLastOrNull()
        else -> parts.addLast(seg)
    }
    return parts.joinToString("/")
}

/** Read-only view of an Office Open XML package (a ZIP of XML parts) with zip-bomb limits. */
internal class OoxmlPackage private constructor(private val zip: ZipFile) : Closeable {

    fun has(name: String) = zip.getEntry(name) != null

    /** Streaming access; throws if the part inflates past [MAX_PART]. */
    fun stream(name: String): InputStream? =
        zip.getEntry(name)?.let { LimitedInputStream(zip.getInputStream(it), MAX_PART) }

    fun bytes(name: String, limit: Long = MAX_PART): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.size > limit) throw IOException("Part too large: $name")
        zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw IOException("Part too large: $name")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    /** Relationships declared for [partName], keyed by id, with targets resolved to package paths. */
    fun rels(partName: String): Map<String, Rel> {
        val dir = partName.substringBeforeLast('/', "")
        val file = partName.substringAfterLast('/')
        val relsPath = if (dir.isEmpty()) "_rels/$file.rels" else "$dir/_rels/$file.rels"
        val input = stream(relsPath) ?: return emptyMap()
        val out = HashMap<String, Rel>()
        input.use {
            val p = Xml.parser(it)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "Relationship") {
                    val id = p.attr("Id")
                    val target = p.attr("Target")
                    if (id != null && target != null) {
                        val external = p.attr("TargetMode") == "External"
                        out[id] = Rel(id, p.attr("Type").orEmpty(), if (external) target else resolvePart(dir, target), external)
                    }
                }
                ev = p.next()
            }
        }
        return out
    }

    override fun close() = zip.close()

    companion object {
        const val MAX_PART = 48L * 1024 * 1024

        fun open(file: File): OoxmlPackage {
            RandomAccessFile(file, "r").use { raf ->
                // OLE2 header: old .doc/.xls/.ppt files and encrypted OOXML packages
                if (raf.length() >= 8 && raf.readInt() == 0xD0CF11E0.toInt()) throw LegacyOrEncryptedException()
            }
            return OoxmlPackage(ZipFile(file))
        }
    }
}

private class LimitedInputStream(inner: InputStream, private var left: Long) : FilterInputStream(inner) {
    override fun read(): Int {
        val b = super.read()
        if (b >= 0 && --left < 0) throw IOException("Part too large")
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) {
            left -= n
            if (left < 0) throw IOException("Part too large")
        }
        return n
    }
}
