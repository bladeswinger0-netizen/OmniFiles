package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser

internal enum class Align { START, CENTER, END, JUSTIFY }

internal data class DocRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int? = null,
    val sizeSp: Float? = null,
) {
    fun sameStyle(o: DocRun) = copy(text = "") == o.copy(text = "")
}

internal data class DocParagraph(
    val runs: List<DocRun>,
    val heading: Int = 0,
    val listItem: Boolean = false,
    val align: Align = Align.START,
    val indentLevel: Int = 0,
    val images: List<ByteArray> = emptyList(),
    /** Position among body paragraphs (tables included); the stable address used when saving edits. */
    val index: Int = -1,
    /** False for paragraphs with links, fields, pictures, tracked changes... which we never rewrite. */
    val editable: Boolean = true,
    /** Paragraphs inside table cells can be edited and extended, but not deleted (a cell needs one). */
    val inTable: Boolean = false,
) {
    val isBlank get() = images.isEmpty() && runs.all { it.text.isBlank() }
    fun plainText() = runs.joinToString("") { it.text }
}

internal sealed interface DocBlock {
    data class Para(val p: DocParagraph) : DocBlock
    data class Table(val rows: List<List<List<DocParagraph>>>) : DocBlock
}

internal data class DocxDocument(val blocks: List<DocBlock>, val truncated: Boolean) {
    fun paragraphs(): List<DocParagraph> = blocks.flatMap { b ->
        when (b) {
            is DocBlock.Para -> listOf(b.p)
            is DocBlock.Table -> b.rows.flatten().flatten()
        }
    }
}

/** Lightweight, dependency-free DOCX reader: headings, runs, lists, tables, inline images. */
internal object DocxReader {
    private const val MAX_BLOCKS = 20_000
    private const val MAX_IMAGE = 15L * 1024 * 1024
    private const val MAX_IMAGE_TOTAL = 40L * 1024 * 1024
    private val UNSUPPORTED_IMAGES = setOf("emf", "wmf", "tif", "tiff")

    fun read(pkg: OoxmlPackage): DocxDocument {
        val main = "word/document.xml"
        require(pkg.has(main)) { "Not a Word document" }
        val styleNames = styleNames(pkg)
        val rels = pkg.rels(main)

        val blocks = ArrayList<DocBlock>()
        var truncated = false
        var imageTotal = 0L

        var tableDepth = 0
        var table: MutableList<List<List<DocParagraph>>>? = null
        var row: MutableList<List<DocParagraph>>? = null
        var cell: MutableList<DocParagraph>? = null

        var pDepth = 0
        var paraIndex = -1
        var complex = false
        var runs = ArrayList<DocRun>()
        var images = ArrayList<ByteArray>()
        var heading = 0
        var listItem = false
        var align = Align.START
        var indent = 0
        var inPPr = false
        var inRun = false
        var inRPr = false
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var color: Int? = null
        var size: Float? = null
        var fallbackDepth = 0

        pkg.stream(main)!!.use { input ->
            val p = Xml.parser(input)

            fun addRun(text: String) {
                if (text.isNotEmpty()) runs.add(DocRun(text, bold, italic, underline, strike, color, size))
            }

            fun addImage(rid: String?) {
                val rel = rid?.let { rels[it] } ?: return
                if (rel.external || imageTotal > MAX_IMAGE_TOTAL) return
                if (rel.target.substringAfterLast('.').lowercase() in UNSUPPORTED_IMAGES) return
                val bytes = runCatching { pkg.bytes(rel.target, MAX_IMAGE) }.getOrNull() ?: return
                imageTotal += bytes.size
                images.add(bytes)
            }

            fun onStart(n: String) {
                when (n) {
                    "w:tbl" -> { tableDepth++; if (tableDepth == 1) table = ArrayList() }
                    "w:tr" -> if (tableDepth == 1) row = ArrayList()
                    "w:tc" -> if (tableDepth == 1) cell = ArrayList()
                    "w:p" -> {
                        pDepth++
                        if (pDepth == 1) {
                            runs = ArrayList(); images = ArrayList()
                            paraIndex++; complex = false
                            heading = 0; listItem = false; align = Align.START; indent = 0
                        }
                    }
                    "w:pPr" -> if (pDepth == 1) inPPr = true
                    "w:pStyle" -> if (inPPr) p.attr("w:val")?.let { id -> heading = headingLevel(id, styleNames[id]) }
                    "w:numPr" -> if (inPPr) listItem = true
                    "w:jc" -> if (inPPr) align = when (p.attr("w:val")) {
                        "center" -> Align.CENTER
                        "right", "end" -> Align.END
                        "both", "distribute" -> Align.JUSTIFY
                        else -> Align.START
                    }
                    "w:ind" -> if (inPPr) {
                        val left = (p.attr("w:left") ?: p.attr("w:start"))?.toIntOrNull() ?: 0
                        indent = (left / 360).coerceIn(0, 6)
                    }
                    "w:r" -> {
                        inRun = true
                        bold = false; italic = false; underline = false; strike = false; color = null; size = null
                    }
                    "w:rPr" -> if (inRun) inRPr = true
                    "w:b" -> if (inRPr) bold = isOn(p.attr("w:val"))
                    "w:i" -> if (inRPr) italic = isOn(p.attr("w:val"))
                    "w:u" -> if (inRPr) underline = p.attr("w:val") != "none"
                    "w:strike", "w:dstrike" -> if (inRPr) strike = isOn(p.attr("w:val"))
                    "w:color" -> if (inRPr) {
                        color = p.attr("w:val")?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or (0xFF shl 24) }
                    }
                    "w:sz" -> if (inRPr) size = p.attr("w:val")?.toFloatOrNull()?.div(2f)?.coerceIn(8f, 40f)
                    "w:t" -> { val t = p.nextText(); if (inRun) addRun(t) }
                    "w:tab" -> if (inRun && !inRPr) addRun("\t")
                    "w:br", "w:cr" -> if (inRun) addRun("\n")
                    "w:drawing", "w:pict", "w:object", "w:fldChar", "w:fldSimple", "w:instrText", "w:hyperlink", "w:sdt",
                    "w:ins", "w:del", "w:footnoteReference", "w:endnoteReference", "w:commentReference",
                    "w:smartTag", "w:txbxContent", "w:sectPr", "mc:AlternateContent" -> if (pDepth >= 1) complex = true
                    "a:blip" -> addImage(p.attr("r:embed"))
                    "v:imagedata" -> addImage(p.attr("r:id"))
                }
            }

            fun onEnd(n: String) {
                when (n) {
                    "w:pPr" -> inPPr = false
                    "w:rPr" -> inRPr = false
                    "w:r" -> inRun = false
                    "w:p" -> {
                        pDepth--
                        if (pDepth == 0) {
                            val para = DocParagraph(mergeRuns(runs), heading, listItem, align, indent, images, paraIndex, !complex, cell != null)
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
                    "w:tc" -> if (tableDepth == 1) { row?.add(cell ?: emptyList()); cell = null }
                    "w:tr" -> if (tableDepth == 1) { table?.add(row ?: emptyList()); row = null }
                    "w:tbl" -> {
                        if (tableDepth == 1) { table?.let { blocks.add(DocBlock.Table(it)) }; table = null }
                        tableDepth--
                    }
                }
            }

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && !truncated) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val n = p.name
                        // mc:Fallback duplicates content already present in mc:Choice
                        if (n == "mc:Fallback") fallbackDepth++ else if (fallbackDepth == 0) onStart(n)
                    }
                    XmlPullParser.END_TAG -> {
                        val n = p.name
                        if (n == "mc:Fallback") fallbackDepth-- else if (fallbackDepth == 0) onEnd(n)
                    }
                }
                ev = p.next()
            }
        }
        return DocxDocument(blocks, truncated)
    }

    /** Number of body paragraphs, counted exactly as [DocxEditor] addresses them (blank ones included). */
    fun countBodyParagraphs(pkg: OoxmlPackage): Int {
        val input = pkg.stream("word/document.xml") ?: return 0
        var count = 0
        input.use {
            val p = Xml.parser(it)
            var pDepth = 0
            var fallback = 0
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "mc:Fallback" -> fallback++
                        "w:p" -> { pDepth++; if (pDepth == 1 && fallback == 0) count++ }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "mc:Fallback" -> fallback--
                        "w:p" -> pDepth--
                    }
                }
                ev = p.next()
            }
        }
        return count
    }

    private fun isOn(v: String?) = v == null || v !in setOf("0", "false", "off")

    private fun headingLevel(styleId: String, name: String?): Int {
        val n = (name ?: styleId).lowercase().replace(" ", "")
        return when {
            n == "title" -> 1
            n == "subtitle" -> 2
            n.startsWith("heading") -> n.removePrefix("heading").toIntOrNull()?.coerceIn(1, 6) ?: 2
            else -> 0
        }
    }

    internal fun mergeRuns(runs: List<DocRun>): List<DocRun> {
        val out = ArrayList<DocRun>()
        for (r in runs) {
            val last = out.lastOrNull()
            if (last != null && last.sameStyle(r)) out[out.lastIndex] = last.copy(text = last.text + r.text) else out.add(r)
        }
        return out
    }

    private fun styleNames(pkg: OoxmlPackage): Map<String, String> {
        val input = pkg.stream("word/styles.xml") ?: return emptyMap()
        val out = HashMap<String, String>()
        input.use {
            val p = Xml.parser(it)
            var id: String? = null
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "w:style" -> id = p.attr("w:styleId")
                        "w:name" -> { val k = id; val v = p.attr("w:val"); if (k != null && v != null) out[k] = v }
                    }
                } else if (ev == XmlPullParser.END_TAG && p.name == "w:style") {
                    id = null
                }
                ev = p.next()
            }
        }
        return out
    }
}
