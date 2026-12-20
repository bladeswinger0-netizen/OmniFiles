package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

internal data class SheetRef(val name: String, val part: String)

/** Dense grid: rows[i] is spreadsheet row i+1, or null if that row is empty. */
internal class SheetData(
    val rows: Array<Array<String>?>,
    val colCount: Int,
    val truncated: Boolean,
    private val formulas: Map<Int, String> = emptyMap(),
) {
    /** row is 1-based, col is 0-based. */
    fun isFormula(row: Int, col: Int) = (row * 256 + col) in formulas

    /** Plain formula text; "" for shared/array formulas we cannot edit safely; null if the cell has no formula. */
    fun formulaText(row: Int, col: Int): String? = formulas[row * 256 + col]
}

/** "AB12" -> 27 (0-based column). */
internal fun columnIndex(ref: String): Int {
    var n = 0
    for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break }
    return n - 1
}

/** 0 -> "A", 26 -> "AA". */
internal fun columnName(index: Int): String {
    var n = index + 1
    val sb = StringBuilder()
    while (n > 0) { sb.append('A' + (n - 1) % 26); n = (n - 1) / 26 }
    return sb.reverse().toString()
}

/** Turns raw cell numbers into what Excel would show: dates, percentages, tidy decimals. */
internal class XlsxStyles(private val customFormats: Map<Int, String>, private val xfFormatIds: List<Int>) {

    fun format(xf: Int, raw: String): String {
        val d = raw.toDoubleOrNull() ?: return raw
        val id = xfFormatIds.getOrNull(xf) ?: 0
        val code = customFormats[id]
        return when {
            isDate(id, code) -> formatDate(d, id, code)
            isPercent(id, code) -> formatPercent(d, id, code)
            else -> plain(raw)
        }
    }

    fun isDateStyle(xf: Int): Boolean { val id = xfFormatIds.getOrNull(xf) ?: 0; return isDate(id, customFormats[id]) }

    fun isPercentStyle(xf: Int): Boolean { val id = xfFormatIds.getOrNull(xf) ?: 0; return isPercent(id, customFormats[id]) }

    private fun isDate(id: Int, code: String?) =
        id in 14..22 || id in 45..47 || (code != null && DATE_RE.containsMatchIn(stripLiterals(code)))

    private fun isPercent(id: Int, code: String?) = id == 9 || id == 10 || code?.contains('%') == true

    private fun formatDate(d: Double, id: Int, code: String?): String {
        val days = floor(d).toLong()
        val secs = Math.round((d - floor(d)) * 86_400)
        val hasTime = code?.let { TIME_RE.containsMatchIn(stripLiterals(it)) } ?: (id in 18..22 || id in 45..47)
        val dt = LocalDate.of(1899, 12, 30).plusDays(days).atStartOfDay().plusSeconds(secs)
        return when {
            hasTime && days == 0L -> dt.format(DateTimeFormatter.ofPattern("HH:mm"))
            hasTime -> dt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            else -> dt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        }
    }

    private fun formatPercent(d: Double, id: Int, code: String?): String {
        val decimals = when {
            id == 9 -> 0
            id == 10 -> 2
            else -> code?.substringAfter('.', "")?.takeWhile { it == '0' }?.length ?: 0
        }
        return String.format(Locale.ROOT, "%.${decimals}f%%", d * 100)
    }

    private fun plain(raw: String): String = runCatching {
        BigDecimal(raw).round(MathContext(12)).stripTrailingZeros().toPlainString()
    }.getOrDefault(raw)

    private fun stripLiterals(code: String) =
        code.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\.|_."), "")

    companion object {
        private val DATE_RE = Regex("[ydhs]|mmm", RegexOption.IGNORE_CASE)
        private val TIME_RE = Regex("[hs]", RegexOption.IGNORE_CASE)

        fun parse(pkg: OoxmlPackage): XlsxStyles {
            val input = pkg.stream("xl/styles.xml") ?: return XlsxStyles(emptyMap(), emptyList())
            val custom = HashMap<Int, String>()
            val xfs = ArrayList<Int>()
            input.use {
                val p = Xml.parser(it)
                var inCellXfs = false
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "numFmt" -> {
                                val id = p.attr("numFmtId")?.toIntOrNull()
                                val code = p.attr("formatCode")
                                if (id != null && code != null) custom[id] = code
                            }
                            "cellXfs" -> inCellXfs = true
                            "xf" -> if (inCellXfs) xfs.add(p.attr("numFmtId")?.toIntOrNull() ?: 0)
                        }
                    } else if (ev == XmlPullParser.END_TAG && p.name == "cellXfs") {
                        inCellXfs = false
                    }
                    ev = p.next()
                }
            }
            return XlsxStyles(custom, xfs)
        }
    }
}

/** Opens sheets lazily so large workbooks stay responsive. Keep open while viewing; close when done. */
internal class XlsxWorkbook private constructor(
    private val pkg: OoxmlPackage,
    val sheets: List<SheetRef>,
    private val shared: List<String>,
    internal val styles: XlsxStyles,
) : Closeable {

    private val cache = HashMap<Int, SheetData>()

    @Synchronized
    fun sheet(index: Int): SheetData = cache.getOrPut(index) { readSheet(sheets[index].part) }

    /** A sheet that was already opened, or null. Lets the UI preview cross-sheet formulas without parsing on the main thread. */
    @Synchronized
    fun cached(index: Int): SheetData? = cache[index]

    override fun close() = pkg.close()

    private fun cellText(type: String?, style: Int, v: String?, inline: String): String = when (type) {
        "s" -> v?.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
        "inlineStr" -> inline
        "str", "e" -> v.orEmpty()
        "b" -> if (v == "1") "TRUE" else "FALSE"
        else -> if (v == null) inline else styles.format(style, v)
    }

    private fun readSheet(part: String): SheetData {
        val input = pkg.stream(part) ?: return SheetData(emptyArray(), 0, false)
        val rowMap = HashMap<Int, HashMap<Int, String>>()
        var maxRow = 0
        var maxCol = 0
        var truncated = false
        val formulas = HashMap<Int, String>()
        input.use {
            val p = Xml.parser(it)
            var rowIdx = 0
            var nextCol = 0
            var cur: HashMap<Int, String>? = null
            var type: String? = null
            var style = 0
            var col = 0
            var value: String? = null
            var inInline = false
            val inline = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "row" -> {
                            rowIdx = p.attr("r")?.toIntOrNull() ?: (rowIdx + 1)
                            nextCol = 0
                            if (rowIdx <= MAX_ROWS) {
                                cur = HashMap<Int, String>().also { m -> rowMap[rowIdx] = m }
                            } else {
                                cur = null; truncated = true
                            }
                        }
                        "c" -> {
                            val ref = p.attr("r")
                            col = if (ref != null) columnIndex(ref) else nextCol
                            nextCol = col + 1
                            type = p.attr("t")
                            style = p.attr("s")?.toIntOrNull() ?: 0
                            value = null
                            inline.setLength(0)
                            inInline = false
                        }
                        "v" -> value = p.nextText()
                        "f" -> if (cur != null) {
                            val kind = p.attr("t")
                            val text = p.nextText()
                            formulas[rowIdx * 256 + col] = if (kind == "shared" || kind == "array" || kind == "dataTable") "" else text
                        }
                        "is" -> inInline = true
                        "t" -> if (inInline) inline.append(p.nextText())
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "is" -> inInline = false
                        "c" -> {
                            val row = cur
                            if (col >= MAX_COLS) {
                                truncated = true
                            } else if (row != null) {
                                val text = cellText(type, style, value, inline.toString())
                                if (text.isNotEmpty()) {
                                    row[col] = text
                                    if (col + 1 > maxCol) maxCol = col + 1
                                    if (rowIdx > maxRow) maxRow = rowIdx
                                }
                            }
                        }
                    }
                }
                ev = p.next()
            }
        }
        val rows = arrayOfNulls<Array<String>>(maxRow)
        for ((r, cells) in rowMap) {
            if (r in 1..maxRow && cells.isNotEmpty()) rows[r - 1] = Array(maxCol) { c -> cells[c] ?: "" }
        }
        return SheetData(rows, maxCol, truncated, formulas)
    }

    companion object {
        private const val MAX_ROWS = 10_000
        private const val MAX_COLS = 200

        fun open(pkg: OoxmlPackage): XlsxWorkbook {
            val main = "xl/workbook.xml"
            require(pkg.has(main)) { "Not an Excel workbook" }
            val rels = pkg.rels(main)
            val sheets = ArrayList<SheetRef>()
            pkg.stream(main)!!.use { input ->
                val p = Xml.parser(input)
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG && p.name == "sheet" && p.attr("state") != "hidden") {
                        val target = p.attr("r:id")?.let { rels[it]?.target }
                        if (target != null) sheets.add(SheetRef(p.attr("name") ?: "Sheet ${sheets.size + 1}", target))
                    }
                    ev = p.next()
                }
            }
            return XlsxWorkbook(pkg, sheets, readShared(pkg), XlsxStyles.parse(pkg))
        }

        private fun readShared(pkg: OoxmlPackage): List<String> {
            val input = pkg.stream("xl/sharedStrings.xml") ?: return emptyList()
            val out = ArrayList<String>()
            input.use {
                val p = Xml.parser(it)
                var sb: StringBuilder? = null
                var phonetic = 0
                var ev = p.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "si" -> sb = StringBuilder()
                            "rPh" -> phonetic++
                            "t" -> { val t = p.nextText(); if (phonetic == 0) sb?.append(t) }
                        }
                    } else if (ev == XmlPullParser.END_TAG) {
                        when (p.name) {
                            "rPh" -> phonetic--
                            "si" -> { out.add(sb?.toString().orEmpty()); sb = null }
                        }
                    }
                    ev = p.next()
                }
            }
            return out
        }
    }
}
