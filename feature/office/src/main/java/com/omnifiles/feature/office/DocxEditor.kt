package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayOutputStream

/** All addresses are original paragraph indexes ([DocParagraph.index]); one save applies them together. */
internal data class DocEdits(
    val text: Map<Int, String> = emptyMap(),
    val insertAfter: Map<Int, List<String>> = emptyMap(),
    val delete: Set<Int> = emptySet(),
) {
    val isEmpty get() = text.isEmpty() && insertAfter.isEmpty() && delete.isEmpty()
    val insertedCount get() = insertAfter.values.sumOf { it.size }
}

/**
 * Edits paragraph text, inserts new paragraphs and deletes paragraphs, copying everything else verbatim.
 * An edited paragraph keeps its properties (style, list, alignment) and the first run's formatting.
 * Callers only pass paragraphs the reader marked editable.
 */
internal object DocxEditor {

    fun normalize(text: String) = sanitizeXml(text).replace("\r", "")

    fun rewriteDocument(pkg: OoxmlPackage, edits: DocEdits): ByteArray {
        val out = ByteArrayOutputStream()
        val input = pkg.stream("word/document.xml") ?: error("Not a Word document")
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)
            var pDepth = 0
            var tblDepth = 0
            var index = -1
            var fallback = 0 // mirrors DocxReader: paragraphs inside mc:Fallback are not counted
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "w:tbl" -> tblDepth++
                        "mc:Fallback" -> fallback++
                        "w:p" -> {
                            pDepth++
                            if (pDepth == 1 && fallback == 0) {
                                index++
                                val inserts = edits.insertAfter[index].orEmpty()
                                val handled = when {
                                    index in edits.delete -> {
                                        require(tblDepth == 0) { "Paragraphs inside tables can't be deleted" }
                                        XmlCopy.skipSubtree(p)
                                        true
                                    }
                                    edits.text[index] != null -> { rewriteParagraph(p, ser, normalize(edits.text.getValue(index))); true }
                                    inserts.isNotEmpty() -> { XmlCopy.copySubtree(p, ser); true }
                                    else -> false
                                }
                                if (handled) {
                                    pDepth--
                                    inserts.forEach { t -> writeParagraph(ser, normalize(t)) }
                                    ev = p.next()
                                    continue
                                }
                            }
                        }
                    }
                    XmlCopy.write(p, ser)
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "w:p" -> pDepth--
                        "w:tbl" -> tblDepth--
                        "mc:Fallback" -> fallback--
                    }
                    XmlCopy.write(p, ser)
                } else {
                    XmlCopy.write(p, ser)
                }
                ev = p.next()
            }
            ser.endDocument()
        }
        return out.toByteArray()
    }

    /** At START_TAG w:p. Leaves the parser on the matching END_TAG, which it also writes. */
    private fun rewriteParagraph(p: XmlPullParser, ser: XmlSerializer, text: String) {
        XmlCopy.write(p, ser)
        var wroteRun = false
        p.next()
        while (!(p.eventType == XmlPullParser.END_TAG && p.name == "w:p")) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "w:pPr", "w:bookmarkStart", "w:bookmarkEnd" -> XmlCopy.copySubtree(p, ser)
                    "w:r" -> if (!wroteRun) { rewriteRun(p, ser, text); wroteRun = true } else XmlCopy.skipSubtree(p)
                    else -> XmlCopy.skipSubtree(p)
                }
            }
            p.next()
        }
        if (!wroteRun) {
            ser.startTag(null, "w:r")
            writeText(ser, text)
            ser.endTag(null, "w:r")
        }
        ser.endTag(null, "w:p")
    }

    /** At START_TAG w:r: keeps its attributes and w:rPr, replaces its content. */
    private fun rewriteRun(p: XmlPullParser, ser: XmlSerializer, text: String) {
        XmlCopy.write(p, ser)
        p.next()
        while (!(p.eventType == XmlPullParser.END_TAG && p.name == "w:r")) {
            if (p.eventType == XmlPullParser.START_TAG) {
                if (p.name == "w:rPr") XmlCopy.copySubtree(p, ser) else XmlCopy.skipSubtree(p)
            }
            p.next()
        }
        writeText(ser, text)
        ser.endTag(null, "w:r")
    }

    private fun writeParagraph(ser: XmlSerializer, text: String) {
        ser.startTag(null, "w:p")
        ser.startTag(null, "w:r")
        writeText(ser, text)
        ser.endTag(null, "w:r")
        ser.endTag(null, "w:p")
    }

    private fun writeText(ser: XmlSerializer, text: String) {
        val sb = StringBuilder()
        fun flush() {
            if (sb.isEmpty()) return
            ser.startTag(null, "w:t")
            ser.attribute(null, "xml:space", "preserve")
            ser.text(sb.toString())
            ser.endTag(null, "w:t")
            sb.setLength(0)
        }
        for (ch in text) when (ch) {
            '\n' -> { flush(); ser.startTag(null, "w:br"); ser.endTag(null, "w:br") }
            '\t' -> { flush(); ser.startTag(null, "w:tab"); ser.endTag(null, "w:tab") }
            else -> sb.append(ch)
        }
        flush()
    }
}
