package com.omnifiles.feature.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficeReadersTest {

    @Before fun useJvmParser() { Xml.parserFactory = { KXmlParser() } }

    private fun zip(vararg parts: Pair<String, String>): File {
        val f = File.createTempFile("omni", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, content) in parts) { z.putNextEntry(ZipEntry(name)); z.write(content.toByteArray()); z.closeEntry() }
        }
        return f
    }

    @Test fun docx_headingsRunsAndTables() {
        val xml = """<w:document><w:body>
            <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Title</w:t></w:r></w:p>
            <w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Bold</w:t></w:r><w:r><w:t xml:space="preserve"> plain</w:t></w:r></w:p>
            <w:tbl><w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
            </w:body></w:document>""".replace(Regex(">\\s+<"), "><")
        val doc = OoxmlPackage.open(zip("word/document.xml" to xml)).use { DocxReader.read(it) }

        val heading = (doc.blocks[0] as DocBlock.Para).p
        assertEquals(1, heading.heading)
        assertEquals("Title", heading.runs.single().text)

        val para = (doc.blocks[1] as DocBlock.Para).p
        assertEquals(listOf("Bold", " plain"), para.runs.map { it.text })
        assertTrue(para.runs[0].bold)
        assertFalse(para.runs[1].bold)

        val table = doc.blocks[2] as DocBlock.Table
        assertEquals(2, table.rows.single().size)
    }

    @Test fun xlsx_sharedStringsInlineStringsAndGaps() {
        val file = zip(
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Type="t" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst><si><t>Name</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>42</v></c></row>
                <row r="3"><c r="C3" t="inlineStr"><is><t>hi</t></is></c></row>
                </sheetData></worksheet>""".replace(Regex(">\\s+<"), "><"),
        )
        XlsxWorkbook.open(OoxmlPackage.open(file)).use { wb ->
            assertEquals(listOf("Data"), wb.sheets.map { it.name })
            val sheet = wb.sheet(0)
            assertEquals(3, sheet.colCount)
            assertEquals(listOf("Name", "42", ""), sheet.rows[0]!!.toList())
            assertNull(sheet.rows[1])
            assertEquals("hi", sheet.rows[2]!![2])
        }
    }

    @Test fun pptx_titleAndBodyPlaceholders() {
        val slide = """<p:sld><p:cSld><p:spTree>
            <p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:t>Hello</a:t></a:r></a:p></p:txBody></p:sp>
            <p:sp><p:nvSpPr><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:t>Point one</a:t></a:r></a:p></p:txBody></p:sp>
            </p:spTree></p:cSld></p:sld>""".replace(Regex(">\\s+<"), "><")
        val file = zip(
            "ppt/presentation.xml" to """<p:presentation><p:sldIdLst><p:sldId id="256" r:id="rId2"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="rId2" Type="t" Target="slides/slide1.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to slide,
        )
        val deck = OoxmlPackage.open(file).use { PptxReader.read(it) }
        val s = deck.slides.single()
        assertEquals("Hello", s.title)
        val b = s.body.single()
        assertEquals("Point one", b.text)
        assertTrue(b.bullet)
        assertTrue("plain paragraphs can be edited", b.editable)
        assertEquals(0, s.titleIndex)
        assertEquals(1, b.index)
    }

    @Test fun cellFormatting() {
        assertEquals("2024-01-01", XlsxStyles(emptyMap(), listOf(14)).format(0, "45292"))
        assertEquals("25%", XlsxStyles(emptyMap(), listOf(9)).format(0, "0.25"))
        assertEquals("12", XlsxStyles(emptyMap(), emptyList()).format(0, "12.0"))
        assertEquals("0.3", XlsxStyles(emptyMap(), emptyList()).format(0, "0.30000000000000004"))
        assertEquals("text", XlsxStyles(emptyMap(), emptyList()).format(0, "text"))
    }

    @Test fun columnReferences() {
        assertEquals(27, columnIndex("AB12"))
        assertEquals(0, columnIndex("A1"))
        assertEquals("A", columnName(0))
        assertEquals("Z", columnName(25))
        assertEquals("AA", columnName(26))
        assertEquals("AB", columnName(27))
    }

    @Test fun relationshipTargets() {
        assertEquals("xl/worksheets/sheet1.xml", resolvePart("xl", "worksheets/sheet1.xml"))
        assertEquals("media/a.png", resolvePart("word", "../media/a.png"))
        assertEquals("docProps/core.xml", resolvePart("xl", "/docProps/core.xml"))
    }
}
