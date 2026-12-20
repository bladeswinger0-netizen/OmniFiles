package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayOutputStream

/**
 * Replaces the text of chosen paragraphs in an OpenDocument text (.odt) or presentation (.odp) and copies the rest of
 * content.xml verbatim. Paragraphs are addressed by their position among the outermost text:p / text:h elements of the
 * document body, ignoring notes, annotations and speaker notes: the same rule [OdfReader] uses.
 * A rewritten paragraph keeps its element and style; inline formatting inside it is flattened to that style.
 * The reader marks paragraphs with links, fields, notes, pictures or tracked changes as read-only, so they never get here.
 */
internal object OdfEditor {

    fun normalize(text: String) = sanitizeXml(text).replace("\r", "")

    private fun isPara(n: String) = n == "text:p" || n == "text:h"
    private fun isSkipped(n: String) = n == "text:note" || n == "office:annotation" || n == "presentation:notes"

    fun rewriteContent(pkg: OoxmlPackage, edits: Map<Int, String>): ByteArray {
        val out = ByteArrayOutputStream()
        val input = pkg.stream("content.xml") ?: error("Not an OpenDocument file")
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)
            var inBody = false
            var skip = 0
            var pDepth = 0
            var index = -1
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    val n = p.name
                    when {
                        n == "office:body" -> inBody = true
                        inBody && isSkipped(n) -> skip++
                        inBody && skip == 0 && isPara(n) -> {
                            pDepth++
                            if (pDepth == 1) {
                                index++
                                val text = edits[index]
                                if (text != null) {
                                    rewriteParagraph(p, ser, normalize(text))
                                    pDepth--
                                    ev = p.next()
                                    continue
                                }
                            }
                        }
                    }
                    XmlCopy.write(p, ser)
                } else if (ev == XmlPullParser.END_TAG) {
                    val n = p.name
                    when {
                        n == "office:body" -> inBody = false
                        inBody && isSkipped(n) -> skip--
                        inBody && skip == 0 && isPara(n) && pDepth > 0 -> pDepth--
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

    /** At START of a paragraph. Writes its start tag, drops the old content, writes [text], then closes it. Leaves the parser on the END_TAG. */
    private fun rewriteParagraph(p: XmlPullParser, ser: XmlSerializer, text: String) {
        val name = p.name
        XmlCopy.write(p, ser)
        var depth = 1
        while (depth > 0) {
            p.next()
            if (p.eventType == XmlPullParser.START_TAG) depth++ else if (p.eventType == XmlPullParser.END_TAG) depth--
        }
        writeText(ser, text)
        ser.endTag(null, name)
    }

    /** ODF collapses runs of spaces, so anything but a single inner space is written as text:s; tabs and line breaks are elements. */
    private fun writeText(ser: XmlSerializer, text: String) {
        val sb = StringBuilder()
        fun flush() { if (sb.isNotEmpty()) { ser.text(sb.toString()); sb.setLength(0) } }
        var i = 0
        var atStart = true
        while (i < text.length) {
            val c = text[i]
            when (c) {
                '\n' -> { flush(); ser.startTag(null, "text:line-break"); ser.endTag(null, "text:line-break"); atStart = true; i++ }
                '\t' -> { flush(); ser.startTag(null, "text:tab"); ser.endTag(null, "text:tab"); atStart = false; i++ }
                ' ' -> {
                    var j = i
                    while (j < text.length && text[j] == ' ') j++
                    val run = j - i
                    val next = text.getOrNull(j)
                    if (run == 1 && !atStart && next != null && next != '\n' && next != '\t') {
                        sb.append(' ')
                    } else {
                        flush()
                        ser.startTag(null, "text:s")
                        if (run > 1) ser.attribute(null, "text:c", run.toString())
                        ser.endTag(null, "text:s")
                    }
                    atStart = false
                    i = j
                }
                else -> { sb.append(c); atStart = false; i++ }
            }
        }
        flush()
    }

    /** Independent re-read used to verify a save: paragraph index to its text, counted by the same rule as the editor. */
    fun paragraphTexts(pkg: OoxmlPackage): Map<Int, String> {
        val result = HashMap<Int, String>()
        val input = pkg.stream("content.xml") ?: return result
        input.use {
            val p = Xml.parser(it)
            var inBody = false
            var skip = 0
            var pDepth = 0
            var index = -1
            var sb: StringBuilder? = null
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val n = p.name
                        when {
                            n == "office:body" -> inBody = true
                            inBody && isSkipped(n) -> skip++
                            inBody && skip == 0 && isPara(n) -> { pDepth++; if (pDepth == 1) { index++; sb = StringBuilder() } }
                            inBody && skip == 0 && pDepth > 0 && n == "text:s" ->
                                sb?.append(" ".repeat((p.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 1000)))
                            inBody && skip == 0 && pDepth > 0 && n == "text:tab" -> sb?.append('\t')
                            inBody && skip == 0 && pDepth > 0 && n == "text:line-break" -> sb?.append('\n')
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val n = p.name
                        when {
                            n == "office:body" -> inBody = false
                            inBody && isSkipped(n) -> skip--
                            inBody && skip == 0 && isPara(n) && pDepth > 0 -> {
                                pDepth--
                                if (pDepth == 0) { result[index] = sb.toString(); sb = null }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inBody && skip == 0 && pDepth > 0) sb?.append(p.text)
                }
                ev = p.next()
            }
        }
        return result
    }
}
