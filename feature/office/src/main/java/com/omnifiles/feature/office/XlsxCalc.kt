package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream

/**
 * When formulas are added, replaced or removed, Excel's calculation chain goes stale (a known cause of the
 * "We found a problem with some content" repair prompt). The safe fix, which Excel itself accepts, is to drop
 * calcChain.xml (with its two references) and ask for a full recalculation on open.
 */
internal object XlsxCalc {

    class Patch(val replacements: Map<String, ByteArray>, val removals: Set<String>)

    fun invalidate(pkg: OoxmlPackage): Patch {
        val repl = HashMap<String, ByteArray>()
        val remove = HashSet<String>()
        if (pkg.has("xl/calcChain.xml")) {
            remove += "xl/calcChain.xml"
            dropElements(pkg, "[Content_Types].xml") { n, p -> n == "Override" && p.attr("PartName") == "/xl/calcChain.xml" }
                ?.let { repl["[Content_Types].xml"] = it }
            dropElements(pkg, "xl/_rels/workbook.xml.rels") { n, p -> n == "Relationship" && p.attr("Target")?.endsWith("calcChain.xml") == true }
                ?.let { repl["xl/_rels/workbook.xml.rels"] = it }
        }
        forceFullCalc(pkg)?.let { repl["xl/workbook.xml"] = it }
        return Patch(repl, remove)
    }

    /** Copies [part] without the elements matching [drop]. Null if the part doesn't exist. */
    private fun dropElements(pkg: OoxmlPackage, part: String, drop: (String, XmlPullParser) -> Boolean): ByteArray? {
        val input = pkg.stream(part) ?: return null
        val out = ByteArrayOutputStream()
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && drop(p.name, p)) XmlCopy.skipSubtree(p) else XmlCopy.write(p, ser)
                ev = p.next()
            }
            ser.endDocument()
        }
        return out.toByteArray()
    }

    /** Sets fullCalcOnLoad="1" on <calcPr>. Null if the workbook has no <calcPr> to update. */
    private fun forceFullCalc(pkg: OoxmlPackage): ByteArray? {
        val input = pkg.stream("xl/workbook.xml") ?: return null
        val out = ByteArrayOutputStream()
        var found = false
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "calcPr") {
                    found = true
                    ser.startTag(null, "calcPr")
                    for (i in 0 until p.attributeCount) {
                        if (p.getAttributeName(i) != "fullCalcOnLoad") ser.attribute(null, p.getAttributeName(i), p.getAttributeValue(i))
                    }
                    ser.attribute(null, "fullCalcOnLoad", "1")
                } else {
                    XmlCopy.write(p, ser)
                }
                ev = p.next()
            }
            ser.endDocument()
        }
        return if (found) out.toByteArray() else null
    }
}
