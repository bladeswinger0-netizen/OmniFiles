package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal class FormulaCellException(ref: String, detail: String = "a formula") :
    IllegalStateException("$ref contains $detail, which can't be edited.")

/** row is 1-based, col is 0-based. [cached] is the pre-computed result written next to a formula. */
internal data class CellEdit(val row: Int, val col: Int, val text: String, val cached: String? = null)

internal class SheetRewrite(val bytes: ByteArray, val touchedFormulas: Boolean)

/** What a typed value becomes in the file. Mirrors Excel's own entry rules. */
internal sealed interface CellContent {
    data object Empty : CellContent
    data class Number(val v: String) : CellContent
    data class Bool(val v: Boolean) : CellContent
    data class Text(val v: String) : CellContent
    /** [expr] is already normalised (no "="). */
    data class Formula(val expr: String) : CellContent

    companion object {
        private val NUMBER = Regex("""^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?$""")
        private val LEADING_ZERO = Regex("""^[+-]?0\d""")
        private val DATE = Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{1,2}):(\d{2}))?$""")

        fun parse(raw: String, isDate: Boolean, isPercent: Boolean): CellContent {
            val text = sanitizeXml(raw)
            val t = text.trim()
            if (t.isEmpty()) return Empty
            if (t.startsWith("=") && t.length > 1) return Formula(t.substring(1))
            if (isDate) dateSerial(t)?.let { return Number(BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()) }
            if (t.equals("TRUE", ignoreCase = true)) return Bool(true)
            if (t.equals("FALSE", ignoreCase = true)) return Bool(false)
            if (isPercent) {
                val body = t.removeSuffix("%").trim()
                if (NUMBER.matches(body)) return Number(BigDecimal(body).movePointLeft(2).stripTrailingZeros().toPlainString())
            }
            // Keep IDs like "007" or very long digit strings as text so no digits are lost.
            val keepAsText = LEADING_ZERO.containsMatchIn(t) || t.count { it.isDigit() } > 15
            if (NUMBER.matches(t) && !keepAsText) return Number(BigDecimal(t).stripTrailingZeros().toPlainString())
            return Text(text)
        }

        /** "2024-01-01" or "2024-01-01 13:30" -> Excel serial number. */
        fun dateSerial(s: String): Double? {
            val m = DATE.matchEntire(s) ?: return null
            val (y, mo, d) = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            val date = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: return null
            val minutes = (m.groupValues[4].toIntOrNull() ?: 0) * 60 + (m.groupValues[5].toIntOrNull() ?: 0)
            return ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), date) + minutes / 1440.0
        }
    }
}

/**
 * Rewrites one worksheet with cell edits applied. Everything else in the sheet is copied through untouched.
 * Values are stored as numbers, booleans, formulas (with cached result) or inline strings, so
 * sharedStrings.xml never needs editing. Shared/array formulas are refused: other cells depend on them.
 */
internal object XlsxEditor {

    fun rewriteSheet(pkg: OoxmlPackage, part: String, edits: List<CellEdit>, styles: XlsxStyles): SheetRewrite {
        require(edits.isNotEmpty()) { "No edits" }
        val pending = ArrayDeque(edits.sortedWith(compareBy<CellEdit>({ it.row }, { it.col })))
        val out = ByteArrayOutputStream()
        val input = pkg.stream(part) ?: error("Missing sheet part $part")
        var touched = false
        input.use {
            val p = Xml.parser(it)
            val ser = Xml.serializer(out)
            ser.startDocument("UTF-8", true)

            fun flushCells(row: Int, beforeCol: Int) {
                while (pending.isNotEmpty() && pending.first().row == row && pending.first().col < beforeCol) {
                    val e = pending.removeFirst()
                    if (writeCell(ser, columnName(e.col) + e.row, null, e, styles)) touched = true
                }
            }

            fun flushRows(beforeRow: Int) {
                while (pending.isNotEmpty() && pending.first().row < beforeRow) {
                    val row = pending.first().row
                    ser.startTag(null, "row")
                    ser.attribute(null, "r", row.toString())
                    flushCells(row, Int.MAX_VALUE)
                    ser.endTag(null, "row")
                }
            }

            var inSheetData = false
            var rowIdx = 0
            var curRow = -1
            var nextCol = 0
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when {
                        p.name == "sheetData" -> { inSheetData = true; XmlCopy.write(p, ser) }
                        p.name == "row" && inSheetData -> {
                            val r = p.attr("r")?.toIntOrNull() ?: (rowIdx + 1)
                            flushRows(r)
                            rowIdx = r; curRow = r; nextCol = 0
                            val hasEdits = pending.any { e -> e.row == r }
                            ser.startTag(null, "row")
                            for (i in 0 until p.attributeCount) {
                                val n = p.getAttributeName(i)
                                if (!(hasEdits && n == "spans")) ser.attribute(null, n, p.getAttributeValue(i)) // spans would go stale
                            }
                        }
                        p.name == "c" && inSheetData && curRow > 0 -> {
                            val ref = p.attr("r")
                            val col = ref?.let { r -> columnIndex(r) } ?: nextCol
                            nextCol = col + 1
                            flushCells(curRow, col)
                            val edit = pending.firstOrNull()?.takeIf { e -> e.row == curRow && e.col == col }
                            if (edit != null) {
                                pending.removeFirst()
                                if (replaceCell(p, ser, edit, ref ?: (columnName(col) + curRow), styles)) touched = true
                            } else {
                                XmlCopy.copySubtree(p, ser)
                            }
                        }
                        else -> XmlCopy.write(p, ser)
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when {
                        p.name == "row" && inSheetData -> { flushCells(curRow, Int.MAX_VALUE); curRow = -1; XmlCopy.write(p, ser) }
                        p.name == "sheetData" -> { flushRows(Int.MAX_VALUE); inSheetData = false; XmlCopy.write(p, ser) }
                        else -> XmlCopy.write(p, ser)
                    }
                } else {
                    XmlCopy.write(p, ser)
                }
                ev = p.next()
            }
            ser.endDocument()
        }
        check(pending.isEmpty()) { "Could not place every edit in $part" }
        return SheetRewrite(out.toByteArray(), touched)
    }

    /** At the START_TAG of the cell being replaced. Keeps its style. Returns true if formulas were involved. */
    private fun replaceCell(p: XmlPullParser, ser: XmlSerializer, e: CellEdit, ref: String, styles: XlsxStyles): Boolean {
        val style = p.attr("s")
        var depth = 0
        var hadFormula = false
        do {
            if (p.eventType == XmlPullParser.START_TAG) {
                depth++
                if (p.name == "f") {
                    hadFormula = true
                    if (p.attr("t") in setOf("shared", "array", "dataTable")) throw FormulaCellException(ref, "a shared or array formula")
                }
            } else if (p.eventType == XmlPullParser.END_TAG) {
                depth--
            }
            if (depth > 0) p.next()
        } while (depth > 0)
        val wroteFormula = writeCell(ser, ref, style, e, styles)
        return hadFormula || wroteFormula
    }

    /** Returns true if a formula was written. */
    private fun writeCell(ser: XmlSerializer, ref: String, style: String?, e: CellEdit, styles: XlsxStyles): Boolean {
        val xf = style?.toIntOrNull() ?: 0
        val content = CellContent.parse(e.text, styles.isDateStyle(xf), styles.isPercentStyle(xf))
        ser.startTag(null, "c")
        ser.attribute(null, "r", ref)
        if (style != null) ser.attribute(null, "s", style)
        when (content) {
            CellContent.Empty -> Unit
            is CellContent.Number -> { ser.startTag(null, "v"); ser.text(content.v); ser.endTag(null, "v") }
            is CellContent.Bool -> {
                ser.attribute(null, "t", "b")
                ser.startTag(null, "v"); ser.text(if (content.v) "1" else "0"); ser.endTag(null, "v")
            }
            is CellContent.Formula -> {
                ser.startTag(null, "f"); ser.text(content.expr); ser.endTag(null, "f")
                if (e.cached != null) { ser.startTag(null, "v"); ser.text(e.cached); ser.endTag(null, "v") }
            }
            is CellContent.Text -> {
                require(content.v.length <= 32_767) { "Cell text is longer than Excel's 32,767-character limit." }
                ser.attribute(null, "t", "inlineStr")
                ser.startTag(null, "is")
                ser.startTag(null, "t")
                ser.attribute(null, "xml:space", "preserve")
                ser.text(content.v)
                ser.endTag(null, "t")
                ser.endTag(null, "is")
            }
        }
        ser.endTag(null, "c")
        return content is CellContent.Formula
    }
}
