package com.omnifiles.feature.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import org.kxml2.io.KXmlSerializer
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class OfficeEditorsTest {

    @Before fun useJvmXml() {
        Xml.parserFactory = { KXmlParser() }
        Xml.serializerFactory = { KXmlSerializer() }
    }

    private fun zip(vararg parts: Pair<String, String>): File {
        val f = File.createTempFile("omni", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, content) in parts) { z.putNextEntry(ZipEntry(name)); z.write(content.toByteArray()); z.closeEntry() }
        }
        return f
    }

    private fun compact(s: String) = s.replace(Regex(">\\s+<"), "><")
    private fun ZipFile.text(name: String) = getInputStream(getEntry(name)).readBytes().decodeToString()
    private val noStyles = XlsxStyles(emptyMap(), emptyList())

    // ------------------------------------------------------------ cell entry rules

    @Test fun cellContent_followsExcelEntryRules() {
        assertEquals(CellContent.Number("42"), CellContent.parse(" 42 ", false, false))
        assertEquals(CellContent.Number("0.5"), CellContent.parse("0.50", false, false))
        assertEquals(CellContent.Text("007"), CellContent.parse("007", false, false))
        assertEquals(CellContent.Text("hello"), CellContent.parse("hello", false, false))
        assertEquals(CellContent.Bool(true), CellContent.parse("true", false, false))
        assertEquals(CellContent.Empty, CellContent.parse("   ", false, false))
        assertEquals(CellContent.Formula("SUM(A1:A2)"), CellContent.parse("=SUM(A1:A2)", false, false))
        assertEquals(CellContent.Number("0.3"), CellContent.parse("30%", false, true))
        assertEquals(CellContent.Number("0.3"), CellContent.parse("30", false, true))
        assertEquals(CellContent.Number("45292"), CellContent.parse("2024-01-01", true, false))
        assertEquals(CellContent.Text("2024-01-01"), CellContent.parse("2024-01-01", false, false))
    }

    // ------------------------------------------------------------ formula engine

    @Test fun formulas_normaliseAndEvaluate() {
        assertEquals("SUM(A1:B2)+3", FormulaEngine.normalize("= sum(a1:b2) + 3"))
        val row1 = { r: Int, c: Int -> if (r == 1 && c < 3) (c + 1).toDouble() else null }
        assertEquals(6.0, FormulaEngine.evaluate("SUM(A1:C1)", row1)!!, 0.0)
        assertEquals(12.0, FormulaEngine.evaluate("SUM(A1:C1)*2", row1)!!, 0.0)
        assertEquals(2.0, FormulaEngine.evaluate("AVERAGE(A1:C1)", row1)!!, 0.0)
        assertEquals(3.0, FormulaEngine.evaluate("COUNT(A1:C2)", row1)!!, 0.0)
        assertEquals(3.0, FormulaEngine.evaluate("ROUND(2.5,0)", row1)!!, 0.0)
        assertEquals(4.0, FormulaEngine.evaluate("-2^2", row1)!!, 0.0)
        assertEquals(0.5, FormulaEngine.evaluate("50%", row1)!!, 0.0)
        assertNull(FormulaEngine.evaluate("A1/0", row1))
    }

    @Test fun formulas_rejectAnythingNotFullyUnderstood() {
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=SUM(") }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=FOO(1)") }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=A1:B2") }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=1+") }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=") }
    }

    // ------------------------------------------------------------ xlsx

    private val sheetXml = compact(
        """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
        <row r="1" spans="1:3"><c r="A1" t="s"><v>0</v></c><c r="C1"><v>7</v></c></row>
        <row r="2"><c r="A2"><f>SUM(A1:C1)</f><v>7</v></c></row>
        </sheetData></worksheet>"""
    )

    private fun workbookFile() = zip(
        "xl/workbook.xml" to """<workbook><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Type="t" Target="worksheets/sheet1.xml"/></Relationships>""",
        "xl/sharedStrings.xml" to """<sst><si><t>Name</t></si></sst>""",
        "xl/worksheets/sheet1.xml" to sheetXml,
        "docProps/untouched.txt" to "keep me",
    )

    @Test fun xlsx_editInsertAndNewRow_roundTrips() {
        val file = workbookFile()
        val edits = listOf(CellEdit(1, 1, "hello"), CellEdit(1, 2, "9"), CellEdit(3, 0, "new"))
        val result = OoxmlPackage.open(file).use { XlsxEditor.rewriteSheet(it, "xl/worksheets/sheet1.xml", edits, noStyles) }
        assertFalse("stale spans must be dropped", result.bytes.decodeToString().contains("spans"))
        assertFalse(result.touchedFormulas)
        OoxmlWriter.replace(file, mapOf("xl/worksheets/sheet1.xml" to result.bytes)) { }

        XlsxWorkbook.open(OoxmlPackage.open(file)).use { wb ->
            val sheet = wb.sheet(0)
            assertEquals(listOf("Name", "hello", "9"), sheet.rows[0]!!.toList())
            assertEquals(listOf("new", "", ""), sheet.rows[2]!!.toList())
            assertEquals("SUM(A1:C1)", sheet.formulaText(2, 0))
        }
        ZipFile(file).use { assertEquals("keep me", it.text("docProps/untouched.txt")) }
    }

    @Test fun xlsx_sharedFormulasAreRefused() {
        val file = zip(
            "xl/worksheets/sheet1.xml" to compact(
                """<worksheet><sheetData><row r="1"><c r="A1"><f t="shared" ref="A1:A2" si="0">B1</f><v>1</v></c></row></sheetData></worksheet>"""
            ),
        )
        OoxmlPackage.open(file).use { pkg ->
            assertThrows(FormulaCellException::class.java) {
                XlsxEditor.rewriteSheet(pkg, "xl/worksheets/sheet1.xml", listOf(CellEdit(1, 0, "5")), noStyles)
            }
        }
    }

    @Test fun xlsx_formulaSave_cachesResultAndDropsStaleCalcChain() {
        val file = zip(
            "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/calcChain.xml" ContentType="x"/><Override PartName="/xl/workbook.xml" ContentType="y"/></Types>""",
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets><calcPr calcId="191029"/></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Type="t" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="c" Target="calcChain.xml"/></Relationships>""",
            "xl/calcChain.xml" to "<calcChain/>",
            "xl/sharedStrings.xml" to """<sst><si><t>Name</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to sheetXml,
        )
        val wb = XlsxWorkbook.open(OoxmlPackage.open(file))
        saveXlsx(file, wb, mapOf(CellKey(0, 3, 0) to "=c1*2"))
        wb.close()

        ZipFile(file).use { z ->
            assertNull("calcChain must be removed", z.getEntry("xl/calcChain.xml"))
            assertFalse(z.text("[Content_Types].xml").contains("calcChain"))
            assertTrue(z.text("[Content_Types].xml").contains("workbook.xml"))
            assertFalse(z.text("xl/_rels/workbook.xml.rels").contains("calcChain"))
            assertTrue(z.text("xl/workbook.xml").contains("fullCalcOnLoad"))
        }
        XlsxWorkbook.open(OoxmlPackage.open(file)).use { w ->
            val sheet = w.sheet(0)
            assertEquals("C1*2", sheet.formulaText(3, 0))
            assertEquals("14", sheet.rows[2]!![0])
        }
    }

    @Test fun formulas_crossSheetReferencesAreCanonicalisedAndEvaluated() {
        val sheets = listOf("Summary", "Q1 Sales", "A1")
        assertEquals("'Q1 Sales'!B2*2+Summary!C3", FormulaEngine.normalize("= 'q1 sales'!b2 * 2 + summary!c3", sheets))
        assertEquals("SUM('Q1 Sales'!A1:A3)", FormulaEngine.normalize("=sum( 'Q1 Sales'!A1:A3 )", sheets))
        assertEquals("a sheet named like a cell must stay quoted", "'A1'!B1", FormulaEngine.normalize("='a1'!b1", sheets))
        val v = FormulaEngine.evaluate("'Q1 Sales'!B2*2+Summary!C3", sheets) { sheet, r, c ->
            when {
                sheet == "Q1 Sales" && r == 2 && c == 1 -> 21.0
                sheet == "Summary" && r == 3 && c == 2 -> 8.0
                else -> null
            }
        }
        assertEquals(50.0, v!!, 0.0)
    }

    @Test fun formulas_unknownSheetsAndThreeDReferencesAreRejected() {
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=Nope!A1", listOf("Summary")) }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("=Sheet1:Sheet3!A1", listOf("Sheet1", "Sheet3")) }
        assertThrows(FormulaEngine.Invalid::class.java) { FormulaEngine.normalize("='Open sheet!A1", listOf("Open sheet")) }
    }

    @Test fun xlsx_crossSheetFormulaIsComputedAndSaved() {
        val file = zip(
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Summary" sheetId="1" r:id="rId1"/><sheet name="Data 2" sheetId="2" r:id="rId2"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Type="t" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="t" Target="worksheets/sheet2.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row r="1"><c r="A1"><v>1</v></c></row></sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet><sheetData><row r="1"><c r="B1"><v>21</v></c></row></sheetData></worksheet>""",
        )
        val wb = XlsxWorkbook.open(OoxmlPackage.open(file))
        saveXlsx(file, wb, mapOf(CellKey(0, 1, 0) to "='data 2'!b1*2"))
        wb.close()
        XlsxWorkbook.open(OoxmlPackage.open(file)).use { w ->
            val s = w.sheet(0)
            assertEquals("'Data 2'!B1*2", s.formulaText(1, 0))
            assertEquals("42", s.rows[0]!![0])
        }
    }

    // ------------------------------------------------------------ docx

    private val docXml = compact(
        """<w:document><w:body>
        <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>Old</w:t></w:r><w:r><w:t> more</w:t></w:r></w:p>
        <w:p><w:r><w:t>Keep</w:t></w:r></w:p>
        <w:p><w:hyperlink r:id="rId1"><w:r><w:t>Link</w:t></w:r></w:hyperlink></w:p>
        </w:body></w:document>"""
    )

    @Test fun docx_editKeepsParagraphStyleAndFirstRunFormatting() {
        val file = zip("word/document.xml" to docXml)
        val before = OoxmlPackage.open(file).use { DocxReader.read(it) }.paragraphs()
        assertTrue(before[0].editable)
        assertFalse("hyperlink paragraphs are protected", before[2].editable)

        saveDocx(file, DocEdits(text = mapOf(0 to "New text\nline2")))

        val after = OoxmlPackage.open(file).use { DocxReader.read(it) }.paragraphs()
        assertEquals(1, after[0].heading)
        assertEquals("New text\nline2", after[0].plainText())
        assertTrue(after[0].runs.all { it.bold })
        assertEquals("Keep", after[1].plainText())
        assertEquals("Link", after[2].plainText())
    }

    @Test fun docx_insertDeleteAndEditTogether() {
        val xml = compact("""<w:document><w:body><w:p><w:r><w:t>P0</w:t></w:r></w:p><w:p><w:r><w:t>P1</w:t></w:r></w:p><w:p><w:r><w:t>P2</w:t></w:r></w:p></w:body></w:document>""")
        val file = zip("word/document.xml" to xml)
        saveDocx(file, DocEdits(text = mapOf(2 to "Edited"), insertAfter = mapOf(0 to listOf("Inserted")), delete = setOf(1)))
        val texts = OoxmlPackage.open(file).use { DocxReader.read(it) }.paragraphs().map { it.plainText() }
        assertEquals(listOf("P0", "Inserted", "Edited"), texts)
    }

    @Test fun docx_paragraphsInTablesCannotBeDeleted() {
        val xml = compact("""<w:document><w:body><w:tbl><w:tr><w:tc><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>""")
        val file = zip("word/document.xml" to xml)
        assertTrue(OoxmlPackage.open(file).use { DocxReader.read(it) }.paragraphs().single().inTable)
        assertThrows(IllegalArgumentException::class.java) {
            OoxmlPackage.open(file).use { DocxEditor.rewriteDocument(it, DocEdits(delete = setOf(0))) }
        }
    }

    // ------------------------------------------------------------ pptx

    private val slideXml = compact(
        """<p:sld><p:cSld><p:spTree>
        <p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:rPr b="1"/><a:t>Old title</a:t></a:r></a:p></p:txBody></p:sp>
        <p:sp><p:nvSpPr><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr><p:txBody>
          <a:p><a:pPr lvl="1"/><a:r><a:rPr sz="2000"/><a:t>Point one</a:t></a:r><a:endParaRPr sz="2000"/></a:p>
          <a:p><a:fld type="slidenum"><a:t>1</a:t></a:fld></a:p>
        </p:txBody></p:sp>
        </p:spTree></p:cSld></p:sld>"""
    )

    private fun deckFile() = zip(
        "ppt/presentation.xml" to """<p:presentation><p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst></p:presentation>""",
        "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="rId2" Type="t" Target="slides/slide1.xml"/></Relationships>""",
        "ppt/slides/slide1.xml" to slideXml,
    )

    @Test fun pptx_editKeepsFormattingAndNeverTouchesFields() {
        val file = deckFile()
        val deck = OoxmlPackage.open(file).use { PptxReader.read(it) }
        val s = deck.slides.single()
        assertTrue(s.titleEditable)
        assertEquals(listOf(true, false), s.body.map { it.editable }) // the slide-number field is protected

        savePptx(file, deck, mapOf(ParaKey(1, 0) to "New title", ParaKey(1, 1) to "Line A\nLine B"))

        val after = OoxmlPackage.open(file).use { PptxReader.read(it) }.slides.single()
        assertEquals("New title", after.title)
        assertEquals("Line A\nLine B", after.body.first().text)
        ZipFile(file).use { z ->
            val xml = z.text("ppt/slides/slide1.xml")
            // two new runs (one per line) reuse the original run formatting, plus the kept end-of-paragraph formatting
            assertEquals(3, Regex("sz=\"2000\"").findAll(xml).count())
            assertTrue(xml.contains("b=\"1\"") && xml.contains("lvl=\"1\"") && xml.contains("a:fld"))
        }
    }

    // ------------------------------------------------------------ safe writer

    @Test fun writer_failedVerificationLeavesOriginalUntouched() {
        val f = zip("a.txt" to "one", "b.txt" to "two")
        assertThrows(IOException::class.java) {
            OoxmlWriter.replace(f, mapOf("a.txt" to "X".toByteArray())) { throw IOException("nope") }
        }
        ZipFile(f).use { assertEquals("one", it.text("a.txt")) }
        assertFalse(File(f.parentFile, ".${f.name}.omni-tmp").exists())
    }

    @Test fun writer_replacesAndRemovesOnlyWhatIsNamed() {
        val f = zip("a.txt" to "one", "b.txt" to "two", "c.txt" to "three")
        OoxmlWriter.replace(f, mapOf("a.txt" to "X".toByteArray()), setOf("c.txt")) { }
        ZipFile(f).use {
            assertEquals("X", it.text("a.txt"))
            assertEquals("two", it.text("b.txt"))
            assertNotNull(it.getEntry("b.txt"))
            assertNull(it.getEntry("c.txt"))
        }
    }
}
