package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser

internal class OdsWorkbook(val names: List<String>, val sheets: List<SheetData>)

/** OpenDocument (odt / ods / odp) readers. Same output models as the OOXML readers, so the UI is shared. */
internal object OdfReader {
    private const val MAX_BLOCKS = 20_000
    private const val MAX_ROWS = 10_000
    private const val MAX_COLS = 200
    private const val MAX_SLIDES = 300
    private const val MAX_IMAGE = 15L * 1024 * 1024
    private const val MAX_IMAGE_TOTAL = 40L * 1024 * 1024
    private val UNSUPPORTED_IMAGES = setOf("emf", "wmf", "tif", "tiff")
    private val HIDDEN_CLASSES = setOf("footer", "header", "date-time", "page-number")

    private class StyleInfo(var run: DocRun = DocRun(""), var align: Align? = null)

    private val FIELD_PREFIXES = listOf(
        "text:date", "text:time", "text:page-", "text:title", "text:subject", "text:author-", "text:file-name", "text:sequence",
        "text:variable-", "text:user-field", "text:expression", "text:table-formula", "text:database-", "text:conditional-text",
        "text:hidden-", "text:chapter", "text:modification-", "text:creation-", "text:print-", "text:editing-", "text:word-count",
        "text:character-count", "text:paragraph-count", "text:description", "text:initial-creator", "text:creator", "text:keywords",
    )

    /** Inline content we never rewrite: links, bookmarks, fields, notes, pictures/frames, tracked changes, ruby and index marks. */
    internal fun isComplexTag(n: String) =
        n == "text:a" || n == "text:meta" || n == "text:ruby" || n == "text:note" || n.startsWith("text:bookmark") ||
            n.startsWith("text:reference-mark") || n.startsWith("text:change") || n.startsWith("text:toc-mark") ||
            n.startsWith("text:alphabetical-index-mark") || n.startsWith("draw:") || n.startsWith("office:annotation") ||
            FIELD_PREFIXES.any { n.startsWith(it) }

    fun requireOdf(pkg: OoxmlPackage) {
        require(pkg.has("content.xml")) { "Not an OpenDocument file" }
        val encrypted = pkg.stream("META-INF/manifest.xml")?.use { input ->
            val p = Xml.parser(input)
            var found = false
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && !found) {
                if (ev == XmlPullParser.START_TAG && p.name == "manifest:encryption-data") found = true
                ev = p.next()
            }
            found
        } ?: false
        if (encrypted) throw LegacyOrEncryptedException()
    }

    private fun runProps(p: XmlPullParser): DocRun {
        val weight = p.attr("fo:font-weight")
        val italic = p.attr("fo:font-style")
        val underline = p.attr("style:text-underline-style")
        val strike = p.attr("style:text-line-through-style")
        return DocRun(
            text = "",
            bold = weight != null && (weight == "bold" || (weight.toIntOrNull() ?: 0) >= 700),
            italic = italic == "italic" || italic == "oblique",
            underline = underline != null && underline != "none",
            strike = strike != null && strike != "none",
            color = p.attr("fo:color")?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or (0xFF shl 24) },
            sizeSp = p.attr("fo:font-size")?.takeIf { it.endsWith("pt") }?.removeSuffix("pt")?.toFloatOrNull()?.coerceIn(8f, 40f),
        )
    }

    private fun merge(cur: DocRun, over: DocRun) = cur.copy(
        bold = cur.bold || over.bold, italic = cur.italic || over.italic,
        underline = cur.underline || over.underline, strike = cur.strike || over.strike,
        color = over.color ?: cur.color, sizeSp = over.sizeSp ?: cur.sizeSp,
    )

    private fun image(pkg: OoxmlPackage, href: String?, budget: LongArray): ByteArray? {
        if (href == null || href.startsWith("http") || budget[0] > MAX_IMAGE_TOTAL) return null
        if (href.substringAfterLast('.').lowercase() in UNSUPPORTED_IMAGES) return null
        val bytes = runCatching { pkg.bytes(resolvePart("", href.removePrefix("./")), MAX_IMAGE) }.getOrNull() ?: return null
        budget[0] += bytes.size
        return bytes
    }

    // ------------------------------------------------------------------ ODT

    fun readText(pkg: OoxmlPackage): DocxDocument {
        val styles = HashMap<String, StyleInfo>()
        val blocks = ArrayList<DocBlock>()
        val budget = LongArray(1)
        var truncated = false

        var curName: String? = null
        var curStyle: StyleInfo? = null
        var inBody = false
        var tableDepth = 0
        var table: MutableList<List<List<DocParagraph>>>? = null
        var row: MutableList<List<DocParagraph>>? = null
        var cell: MutableList<DocParagraph>? = null
        var pDepth = 0
        var runs = ArrayList<DocRun>()
        var images = ArrayList<ByteArray>()
        var heading = 0
        var listItem = false
        var align = Align.START
        var indent = 0
        var base = DocRun("")
        val spans = ArrayDeque<DocRun>()
        var listDepth = 0
        var noteDepth = 0
        var paraIndex = -1
        var complex = false

        pkg.stream("content.xml")!!.use { input ->
            val p = Xml.parser(input)
            fun cur() = spans.lastOrNull() ?: base
            fun addRun(t: String) { if (t.isNotEmpty()) runs.add(cur().copy(text = t)) }

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && !truncated) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val n = p.name
                        if (inBody && noteDepth == 0 && pDepth > 0 && isComplexTag(n)) complex = true
                        when {
                            n == "style:style" -> { curName = p.attr("style:name"); curStyle = StyleInfo() }
                            n == "style:text-properties" -> curStyle?.run = runProps(p)
                            n == "style:paragraph-properties" -> curStyle?.align = when (p.attr("fo:text-align")) {
                                "center" -> Align.CENTER
                                "end", "right" -> Align.END
                                "justify" -> Align.JUSTIFY
                                else -> null
                            }
                            n == "office:text" -> inBody = true
                            !inBody -> Unit
                            n == "text:note" || n == "office:annotation" -> noteDepth++
                            noteDepth > 0 -> Unit
                            n == "text:list" -> listDepth++
                            n == "table:table" -> { tableDepth++; if (tableDepth == 1) table = ArrayList() }
                            n == "table:table-row" -> if (tableDepth == 1) row = ArrayList()
                            n == "table:table-cell" || n == "table:covered-table-cell" -> if (tableDepth == 1) cell = ArrayList()
                            n == "text:p" || n == "text:h" -> {
                                pDepth++
                                if (pDepth == 1) {
                                    runs = ArrayList(); images = ArrayList(); spans.clear()
                                    paraIndex++; complex = false
                                    val st = styles[p.attr("text:style-name")]
                                    base = st?.run ?: DocRun("")
                                    align = st?.align ?: Align.START
                                    heading = if (n == "text:h") (p.attr("text:outline-level")?.toIntOrNull() ?: 1).coerceIn(1, 6) else 0
                                    listItem = listDepth > 0
                                    indent = (listDepth - 1).coerceIn(0, 6)
                                }
                            }
                            n == "text:span" -> spans.addLast(merge(cur(), styles[p.attr("text:style-name")]?.run ?: DocRun("")))
                            n == "text:s" -> if (pDepth > 0) addRun(" ".repeat((p.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 200)))
                            n == "text:tab" -> if (pDepth > 0) addRun("\t")
                            n == "text:line-break" -> if (pDepth > 0) addRun("\n")
                            n == "draw:image" -> if (pDepth > 0) image(pkg, p.attr("xlink:href"), budget)?.let { images.add(it) }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val n = p.name
                        when {
                            n == "style:style" -> {
                                val nm = curName
                                val st = curStyle
                                if (nm != null && st != null) styles[nm] = st
                                curName = null; curStyle = null
                            }
                            n == "office:text" -> inBody = false
                            !inBody -> Unit
                            n == "text:note" || n == "office:annotation" -> noteDepth--
                            noteDepth > 0 -> Unit
                            n == "text:list" -> listDepth--
                            n == "text:span" -> spans.removeLastOrNull()
                            n == "text:p" || n == "text:h" -> {
                                pDepth--
                                if (pDepth == 0) {
                                    val para = DocxReader.mergeRuns(runs).let { merged ->
                                        DocParagraph(merged, heading, listItem, align, indent, images, index = paraIndex, editable = !complex, inTable = cell != null)
                                    }
                                    val target = cell
                                    if (target != null) {
                                        target.add(para)
                                    } else {
                                        val prevBlank = (blocks.lastOrNull() as? DocBlock.Para)?.p?.isBlank == true
                                        if (!(para.isBlank && prevBlank)) blocks.add(DocBlock.Para(para))
                                    }
                                    if (blocks.size >= MAX_BLOCKS) truncated = true
                                }
                            }
                            n == "table:table-cell" || n == "table:covered-table-cell" ->
                                if (tableDepth == 1) { row?.add(cell ?: emptyList()); cell = null }
                            n == "table:table-row" -> if (tableDepth == 1) { table?.add(row ?: emptyList()); row = null }
                            n == "table:table" -> {
                                if (tableDepth == 1) { table?.let { blocks.add(DocBlock.Table(it)) }; table = null }
                                tableDepth--
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inBody && noteDepth == 0 && pDepth > 0) addRun(p.text)
                }
                ev = p.next()
            }
        }
        return DocxDocument(blocks, truncated)
    }

    // ------------------------------------------------------------------ ODS

    private fun dense(rowMap: Map<Int, Map<Int, String>>, maxRow: Int, maxCol: Int, truncated: Boolean): SheetData {
        val rows = arrayOfNulls<Array<String>>(maxRow)
        for ((r, cells) in rowMap) if (r in 1..maxRow) rows[r - 1] = Array(maxCol) { c -> cells[c] ?: "" }
        return SheetData(rows, maxCol, truncated)
    }

    private fun valueFallback(p: XmlPullParser): String? = when (p.attr("office:value-type")) {
        "float", "percentage", "currency" -> p.attr("office:value")
        "date" -> p.attr("office:date-value")
        "time" -> p.attr("office:time-value")
        "boolean" -> p.attr("office:boolean-value")?.uppercase()
        "string" -> p.attr("office:string-value")
        else -> null
    }

    fun readSheets(pkg: OoxmlPackage): OdsWorkbook {
        val names = ArrayList<String>()
        val sheets = ArrayList<SheetData>()
        pkg.stream("content.xml")!!.use { input ->
            val p = Xml.parser(input)
            var tableDepth = 0
            var rowMap = HashMap<Int, Map<Int, String>>()
            var maxRow = 0
            var maxCol = 0
            var truncated = false
            var rowIdx = 0
            var cells: HashMap<Int, String>? = null
            var col = 0
            var rowRepeat = 1
            var cellRepeat = 1
            var text = StringBuilder()
            var fallback: String? = null
            var inCell = false
            var inPara = false
            var skip = 0 // cell comments (office:annotation) are not cell content

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "table:table" -> {
                            tableDepth++
                            if (tableDepth == 1) {
                                names.add(p.attr("table:name") ?: "Sheet ${names.size + 1}")
                                rowMap = HashMap(); maxRow = 0; maxCol = 0; truncated = false; rowIdx = 0
                            }
                        }
                        "office:annotation" -> skip++
                        "table:table-row" -> if (tableDepth == 1) {
                            rowRepeat = p.attr("table:number-rows-repeated")?.toIntOrNull() ?: 1
                            cells = HashMap(); col = 0
                        }
                        "table:table-cell", "table:covered-table-cell" -> if (tableDepth == 1 && cells != null) {
                            cellRepeat = p.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1
                            text = StringBuilder(); fallback = valueFallback(p); inCell = true
                        }
                        "text:p" -> if (inCell && skip == 0) { if (text.isNotEmpty()) text.append('\n'); inPara = true }
                        "text:s" -> if (inPara) text.append(" ".repeat((p.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 200)))
                        "text:tab" -> if (inPara) text.append('\t')
                    }
                    XmlPullParser.END_TAG -> when (p.name) {
                        "office:annotation" -> skip--
                        "text:p" -> inPara = false
                        "table:table-cell", "table:covered-table-cell" -> if (inCell) {
                            inCell = false
                            val value = text.toString().ifEmpty { fallback.orEmpty() }
                            val c = cells
                            if (value.isNotEmpty() && c != null) {
                                if (col >= MAX_COLS) truncated = true
                                val limit = minOf(cellRepeat, MAX_COLS - col)
                                for (k in 0 until limit) c[col + k] = value
                                if (limit > 0) maxCol = maxOf(maxCol, col + limit)
                            }
                            col += cellRepeat
                        }
                        "table:table-row" -> if (tableDepth == 1) {
                            val c = cells
                            if (c != null && c.isNotEmpty()) {
                                val limit = minOf(rowRepeat, MAX_ROWS - rowIdx)
                                if (limit < rowRepeat) truncated = true
                                for (k in 1..limit) rowMap[rowIdx + k] = c
                                if (limit > 0) maxRow = maxOf(maxRow, rowIdx + limit)
                            }
                            rowIdx += rowRepeat
                            cells = null
                        }
                        "table:table" -> {
                            if (tableDepth == 1) sheets.add(dense(rowMap, maxRow, maxCol, truncated))
                            tableDepth--
                        }
                    }
                    XmlPullParser.TEXT -> if (inPara && skip == 0) text.append(p.text)
                }
                ev = p.next()
            }
        }
        return OdsWorkbook(names, sheets)
    }

    // ------------------------------------------------------------------ ODP

    fun readSlides(pkg: OoxmlPackage): PptxDocument {
        val slides = ArrayList<Slide>()
        val budget = LongArray(1)
        pkg.stream("content.xml")!!.use { input ->
            val p = Xml.parser(input)
            var inPage = false
            var title: String? = null
            var titleIndex = -1
            var titleEditable = false
            var pDepth = 0
            var pIndex = -1
            var curIndex = -1
            var complex = false
            var body = ArrayList<SlideParagraph>()
            var images = ArrayList<ByteArray>()
            val frameClass = ArrayDeque<String?>()
            var notes = 0
            var listDepth = 0
            var para: StringBuilder? = null

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && slides.size < MAX_SLIDES) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val n = p.name
                        if (inPage && notes == 0 && pDepth > 0 && isComplexTag(n)) complex = true
                        when {
                            n == "draw:page" -> { pDepth = 0; titleIndex = -1; titleEditable = false; inPage = true; title = null; body = ArrayList(); images = ArrayList(); frameClass.clear(); listDepth = 0 }
                            !inPage -> Unit
                            n == "presentation:notes" || n == "office:annotation" -> notes++
                            notes > 0 -> Unit
                            n == "draw:frame" -> frameClass.addLast(p.attr("presentation:class") ?: frameClass.lastOrNull())
                            n == "text:list" -> listDepth++
                            n == "text:p" || n == "text:h" -> {
                                pDepth++
                                if (pDepth == 1) {
                                    pIndex++; curIndex = pIndex; complex = false
                                    if (frameClass.lastOrNull() !in HIDDEN_CLASSES) para = StringBuilder()
                                }
                            }
                            n == "text:s" -> para?.append(" ".repeat((p.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 200)))
                            n == "text:tab" -> para?.append('\t')
                            n == "text:line-break" -> para?.append('\n')
                            n == "draw:image" -> image(pkg, p.attr("xlink:href"), budget)?.let { images.add(it) }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val n = p.name
                        when {
                            n == "draw:page" -> {
                                if (inPage) slides.add(Slide(slides.size + 1, title, body, images, titleIndex = titleIndex, titleEditable = titleEditable))
                                inPage = false
                            }
                            !inPage -> Unit
                            n == "presentation:notes" || n == "office:annotation" -> notes--
                            notes > 0 -> Unit
                            n == "draw:frame" -> frameClass.removeLastOrNull()
                            n == "text:list" -> listDepth--
                            n == "text:p" || n == "text:h" -> {
                                if (pDepth > 0) pDepth--
                                if (pDepth == 0) {
                                    val t = para?.toString()?.trim().orEmpty()
                                    if (para != null) {
                                        para = null
                                        val cls = frameClass.lastOrNull()
                                        if (t.isNotEmpty()) {
                                            if (cls == "title" && title == null) { title = t; titleIndex = curIndex; titleEditable = !complex }
                                            else body.add(SlideParagraph(t, (listDepth - 1).coerceAtLeast(0), listDepth > 0 || cls == "outline", curIndex, !complex))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> para?.append(p.text)
                }
                ev = p.next()
            }
        }
        return PptxDocument(slides, truncated = false)
    }
}
