package com.omnifiles.feature.office

import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.math.MathContext

internal data class CellKey(val sheet: Int, val row: Int, val col: Int)

/** A paragraph on a slide: [slide] is the 1-based slide number, [para] the paragraph index inside it. */
internal data class ParaKey(val slide: Int, val para: Int)

internal fun formatNumber(d: Double): String =
    BigDecimal(d).round(MathContext(15)).stripTrailingZeros().toPlainString()

private fun displayNumber(s: String?): Double? {
    if (s.isNullOrEmpty()) return null
    return if (s.endsWith("%")) s.dropLast(1).toDoubleOrNull()?.div(100) else s.toDoubleOrNull()
}

/**
 * Numeric value of a cell on any sheet: computed formula results first, then staged edits, then what the sheet shows.
 * [dataOf] returns null for a sheet that isn't loaded (it then counts as empty).
 */
internal fun cellLookup(
    sheetNames: List<String>,
    currentSheet: Int,
    dataOf: (Int) -> SheetData?,
    edits: Map<CellKey, String>,
    computed: Map<CellKey, Double>,
): (String?, Int, Int) -> Double? = { sheet, row, col ->
    val idx = if (sheet == null) currentSheet else sheetNames.indexOfFirst { it.equals(sheet, ignoreCase = true) }
    if (idx < 0) null else {
        val key = CellKey(idx, row, col)
        val staged = edits[key]
        when {
            computed[key] != null -> computed[key]
            staged != null -> (CellContent.parse(staged, false, false) as? CellContent.Number)?.v?.toDoubleOrNull()
            else -> displayNumber(dataOf(idx)?.rows?.getOrNull(row - 1)?.getOrNull(col))
        }
    }
}

/** What a staged cell should look like in the grid: formulas show their current result when computable. */
internal fun previewCell(
    key: CellKey,
    text: String,
    sheetNames: List<String>,
    dataOf: (Int) -> SheetData?,
    edits: Map<CellKey, String>,
): String {
    if (!text.trim().startsWith("=")) return text
    return runCatching {
        val norm = FormulaEngine.normalize(text, sheetNames)
        FormulaEngine.evaluate(norm, sheetNames, cellLookup(sheetNames, key.sheet, dataOf, edits, emptyMap()))?.let(::formatNumber)
    }.getOrNull() ?: text
}

/** Applies word edits/inserts/deletes, re-reads the result to prove it, then swaps it in atomically. */
internal fun saveDocx(file: File, edits: DocEdits) {
    val originalCount = OoxmlPackage.open(file).use { DocxReader.countBodyParagraphs(it) }
    val bytes = OoxmlPackage.open(file).use { DocxEditor.rewriteDocument(it, edits) }
    OoxmlWriter.replace(file, mapOf("word/document.xml" to bytes)) { tmp ->
        OoxmlPackage.open(tmp).use { pkg ->
            val expectedCount = originalCount - edits.delete.size + edits.insertedCount
            val actualCount = DocxReader.countBodyParagraphs(pkg)
            if (actualCount != expectedCount) throw IOException("Verification failed: expected $expectedCount paragraphs, found $actualCount")
            val texts = DocxReader.read(pkg).paragraphs().map { it.plainText() }.toSet()
            val expected = edits.text.filterKeys { it !in edits.delete }.values + edits.insertAfter.values.flatten()
            for (t in expected) {
                val n = DocxEditor.normalize(t)
                if (n.isNotBlank() && n !in texts) throw IOException("Verification failed: edited text is missing")
            }
        }
    }
}

/** Applies paragraph text edits to an .odt / .odp, re-reads the result to prove them, then swaps it in atomically. */
internal fun saveOdf(file: File, edits: Map<Int, String>) {
    val bytes = OoxmlPackage.open(file).use { OdfEditor.rewriteContent(it, edits) }
    OoxmlWriter.replace(file, mapOf("content.xml" to bytes)) { tmp ->
        val texts = OoxmlPackage.open(tmp).use { OdfEditor.paragraphTexts(it) }
        for ((i, t) in edits) {
            val expected = OdfEditor.normalize(t)
            if (expected.isNotBlank() && texts[i] != expected) throw IOException("Verification failed for paragraph ${i + 1}")
        }
    }
}

/** Rewrites the edited slides, re-reads the result to prove every edit landed, then swaps it in atomically. */
internal fun savePptx(file: File, deck: PptxDocument, edits: Map<ParaKey, String>) {
    val bySlide = edits.entries.groupBy({ it.key.slide }) { it.key.para to it.value }.mapValues { it.value.toMap() }
    val replacements = OoxmlPackage.open(file).use { pkg ->
        bySlide.entries.associate { (slideNo, e) ->
            val part = deck.slides.firstOrNull { it.index == slideNo }?.part?.ifEmpty { null } ?: throw IOException("Slide $slideNo not found")
            part to PptxEditor.rewriteSlide(pkg, part, e)
        }
    }
    OoxmlWriter.replace(file, replacements) { tmp ->
        val after = OoxmlPackage.open(tmp).use { PptxReader.read(it) }
        for ((slideNo, e) in bySlide) {
            val s = after.slides.firstOrNull { it.index == slideNo } ?: throw IOException("Verification failed: slide $slideNo is missing")
            val texts = buildMap {
                if (s.titleIndex >= 0) put(s.titleIndex, s.title.orEmpty())
                s.body.forEach { put(it.index, it.text) }
            }
            for ((i, t) in e) {
                val expected = PptxEditor.normalize(t).trim()
                if (expected.isNotBlank() && texts[i] != expected) throw IOException("Verification failed on slide $slideNo")
            }
        }
    }
}

internal fun saveXlsx(file: File, wb: XlsxWorkbook, edits: Map<CellKey, String>) {
    val names = wb.sheets.map { it.name }

    // 1. Work out formula results (two passes so formulas can build on each other, on any sheet).
    val computed = HashMap<CellKey, Double>()
    val normalized = HashMap<CellKey, String>()
    val formulaKeys = edits.filterValues { it.trim().startsWith("=") }.keys
        .sortedWith(compareBy({ it.sheet }, { it.row }, { it.col }))
    for (k in formulaKeys) {
        normalized[k] = try { FormulaEngine.normalize(edits.getValue(k), names) } catch (e: FormulaEngine.Invalid) {
            throw IOException("${names[k.sheet]}!${columnName(k.col)}${k.row}: ${e.message}")
        }
    }
    repeat(2) {
        for (k in formulaKeys) {
            val lookup = cellLookup(names, k.sheet, { wb.sheet(it) }, edits, computed)
            FormulaEngine.evaluate(normalized.getValue(k), names, lookup)?.let { computed[k] = it }
        }
    }

    // 2. Rewrite each touched sheet.
    val bySheet = edits.entries.groupBy({ it.key.sheet }) { (key, text) ->
        val norm = normalized[key]
        CellEdit(key.row, key.col, if (norm != null) "=$norm" else text, computed[key]?.let(::formatNumber))
    }
    var touchedFormulas = false
    val replacements = HashMap<String, ByteArray>()
    var removals = emptySet<String>()
    OoxmlPackage.open(file).use { pkg ->
        for ((sheet, list) in bySheet) {
            val part = wb.sheets[sheet].part
            val r = XlsxEditor.rewriteSheet(pkg, part, list, wb.styles)
            replacements[part] = r.bytes
            if (r.touchedFormulas) touchedFormulas = true
        }
        if (touchedFormulas) {
            val patch = XlsxCalc.invalidate(pkg)
            replacements.putAll(patch.replacements)
            removals = patch.removals
        }
    }

    // 3. Verified, atomic save.
    OoxmlWriter.replace(file, replacements, removals) { tmp ->
        XlsxWorkbook.open(OoxmlPackage.open(tmp)).use { w ->
            for ((sheet, list) in bySheet) {
                val data = w.sheet(sheet)
                for (e in list) {
                    if (CellContent.parse(e.text, false, false) == CellContent.Empty) continue
                    val isFormula = e.text.trim().startsWith("=")
                    val ok = if (isFormula) data.isFormula(e.row, e.col)
                    else !data.rows.getOrNull(e.row - 1)?.getOrNull(e.col).isNullOrEmpty()
                    if (!ok) throw IOException("Verification failed for ${columnName(e.col)}${e.row}")
                }
            }
        }
    }
}
