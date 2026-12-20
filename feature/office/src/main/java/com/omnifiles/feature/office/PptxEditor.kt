package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayOutputStream

/**
 * Replaces the text of chosen slide paragraphs (addressed by [SlideParagraph.index]) and copies the rest of the slide
 * verbatim. A rewritten paragraph keeps its properties (level, bullets, alignment), its end-of-paragraph formatting
 * and the first run's character formatting, which every line of the new text then uses.
 */
internal object PptxEditor {

    fun normalize(text: String) = sanitizeXml(text).replace("\r", "")

    private sealed interface Rec {
        class Start(val name: String, val attrs: List<Pair<String, String>>) : Rec
        class End(val name: String) : Rec
        class Text(val s: String) : Rec
    }

    /** Records one element so it can be written several times (the formatting is reused for every line). */
    private fun capture(p: XmlPullParser): List<Rec> {
        val out = ArrayList<Rec>()
        var depth = 0
        do {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    out += Rec.Start(p.name, (0 until p.attributeCount).map { p.getAttributeName(it) to p.getAttributeValue(it) })
                    depth++
                }
                XmlPullParser.END_TAG -> { out += Rec.End(p.name); depth-- }
                XmlPullParser.TEXT -> out += Rec.Text(p.text)
            }
            if (depth > 0) p.next()
        } while (depth > 0)
        return out
    }

    private fun replay(ser: XmlSerializer, recs: List<Rec>) {
        for (r in recs) when (r) {
            is Rec.Start -> { ser.startTag(null, r.name); r.attrs.forEach { (n, v) -> ser.attribute(null, n, v) } }
            is Rec.End -> ser.endTag(null, r.name)
            is Rec.Text -> ser.text(r.s)
        }
    }

    fun rewriteSlide(pkg: OoxmlPackage, part: String, edits: Map<Int, String>): ByteArray {
        val out = ByteArrayOutputStream()
        val input = pkg.stream(part) ?: error("Missing slide part $part")
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)
            var index = -1
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "a:p") {
                    index++ // counted exactly like PptxReader: every a:p, in document order
                    val text = edits[index]
                    if (text != null) {
                        rewriteParagraph(p, ser, normalize(text))
                        ev = p.next()
                        continue
                    }
                }
                XmlCopy.write(p, ser)
                ev = p.next()
            }
            ser.endDocument()
        }
        return out.toByteArray()
    }

    /** At START a:p. Leaves the parser on the matching END_TAG, which it also writes. */
    private fun rewriteParagraph(p: XmlPullParser, ser: XmlSerializer, text: String) {
        XmlCopy.write(p, ser)
        var runProps: List<Rec>? = null
        var endProps: List<Rec>? = null
        p.next()
        while (!(p.eventType == XmlPullParser.END_TAG && p.name == "a:p")) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "a:pPr" -> XmlCopy.copySubtree(p, ser)
                    "a:endParaRPr" -> endProps = capture(p)
                    "a:r" -> if (runProps == null) runProps = firstRunProps(p) else XmlCopy.skipSubtree(p)
                    else -> XmlCopy.skipSubtree(p) // other runs, line breaks, fields: replaced by the new text
                }
            }
            p.next()
        }
        text.split('\n').forEachIndexed { i, line ->
            if (i > 0) { ser.startTag(null, "a:br"); ser.endTag(null, "a:br") }
            ser.startTag(null, "a:r")
            runProps?.let { replay(ser, it) }
            ser.startTag(null, "a:t"); ser.text(line); ser.endTag(null, "a:t")
            ser.endTag(null, "a:r")
        }
        endProps?.let { replay(ser, it) }
        ser.endTag(null, "a:p")
    }

    /** At START a:r: returns that run's a:rPr (if any) and consumes the run. */
    private fun firstRunProps(p: XmlPullParser): List<Rec> {
        var props: List<Rec> = emptyList()
        p.next()
        while (!(p.eventType == XmlPullParser.END_TAG && p.name == "a:r")) {
            if (p.eventType == XmlPullParser.START_TAG) {
                if (p.name == "a:rPr") props = capture(p) else XmlCopy.skipSubtree(p)
            }
            p.next()
        }
        return props
    }
}
