package com.omnifiles.feature.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import org.kxml2.io.KXmlSerializer
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class OdfReadersTest {

    @Before fun useJvmXml() {
        Xml.parserFactory = { KXmlParser() }
        Xml.serializerFactory = { KXmlSerializer() }
    }

    /** A real ODF package: "mimetype" first and stored, then content.xml. */
    private fun odfPackage(content: String): File {
        val f = File.createTempFile("omni", ".odf").apply { deleteOnExit() }
        val mime = "application/vnd.oasis.opendocument.text".toByteArray()
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = size; crc = CRC32().apply { update(mime) }.value
            })
            z.write(mime); z.closeEntry()
            z.putNextEntry(ZipEntry("content.xml")); z.write(content.replace(Regex(">\\s+<"), "><").toByteArray()); z.closeEntry()
        }
        return f
    }

    private fun odf(content: String): File {
        val f = File.createTempFile("omni", ".odf").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("content.xml")); z.write(content.replace(Regex(">\\s+<"), "><").toByteArray()); z.closeEntry()
        }
        return f
    }

    @Test fun odt_headingsSpansListsAndTables() {
        val file = odf(
            """<office:document-content><office:automatic-styles>
            <style:style style:name="T1" style:family="text"><style:text-properties fo:font-weight="bold"/></style:style>
            </office:automatic-styles><office:body><office:text>
            <text:h text:outline-level="2">Heading</text:h>
            <text:p>Plain <text:span text:style-name="T1">bold</text:span><text:s text:c="2"/>end</text:p>
            <text:list><text:list-item><text:p>Item</text:p></text:list-item></text:list>
            <table:table><table:table-row><table:table-cell><text:p>A</text:p></table:table-cell><table:table-cell><text:p>B</text:p></table:table-cell></table:table-row></table:table>
            </office:text></office:body></office:document-content>"""
        )
        val doc = OoxmlPackage.open(file).use { OdfReader.readText(it) }
        val heading = (doc.blocks[0] as DocBlock.Para).p
        assertEquals(2, heading.heading)
        assertEquals("Heading", heading.plainText())

        val para = (doc.blocks[1] as DocBlock.Para).p
        assertEquals(listOf("Plain ", "bold", "  end"), para.runs.map { it.text })
        assertEquals(listOf(false, true, false), para.runs.map { it.bold })

        assertTrue((doc.blocks[2] as DocBlock.Para).p.listItem)
        assertEquals(2, (doc.blocks[3] as DocBlock.Table).rows.single().size)
    }

    @Test fun ods_repeatedCellsAndHugeEmptyRepeatsAreCheap() {
        val file = odf(
            """<office:document-content><office:body><office:spreadsheet>
            <table:table table:name="Sheet1">
            <table:table-row>
              <table:table-cell office:value-type="string"><text:p>Hi</text:p></table:table-cell>
              <table:table-cell table:number-columns-repeated="3"/>
              <table:table-cell office:value-type="float" office:value="5"><text:p>5</text:p></table:table-cell>
            </table:table-row>
            <table:table-row table:number-rows-repeated="1000000"><table:table-cell table:number-columns-repeated="1024"/></table:table-row>
            </table:table></office:spreadsheet></office:body></office:document-content>"""
        )
        val wb = OoxmlPackage.open(file).use { OdfReader.readSheets(it) }
        assertEquals(listOf("Sheet1"), wb.names)
        val sheet = wb.sheets.single()
        assertEquals(5, sheet.colCount)
        assertEquals(1, sheet.rows.size)
        assertEquals(listOf("Hi", "", "", "", "5"), sheet.rows[0]!!.toList())
    }

    @Test fun odp_titleBodyAndSpeakerNotes() {
        val file = odf(
            """<office:document-content><office:body><office:presentation>
            <draw:page>
              <draw:frame presentation:class="title"><draw:text-box><text:p>Hello</text:p></draw:text-box></draw:frame>
              <draw:frame presentation:class="outline"><draw:text-box><text:list><text:list-item><text:p>Point</text:p></text:list-item></text:list></draw:text-box></draw:frame>
              <presentation:notes><draw:frame><draw:text-box><text:p>secret</text:p></draw:text-box></draw:frame></presentation:notes>
            </draw:page></office:presentation></office:body></office:document-content>"""
        )
        val deck = OoxmlPackage.open(file).use { OdfReader.readSlides(it) }
        val slide = deck.slides.single()
        assertEquals("Hello", slide.title)
        assertEquals(0, slide.titleIndex)
        assertTrue(slide.titleEditable)
        assertEquals(listOf(SlideParagraph("Point", 0, true, 1, true)), slide.body)
    }

    @Test fun odt_editFlattensToTheParagraphStyleKeepsSpacesAndProtectsComplexParagraphs() {
        val f = odfPackage(
            """<office:document-content><office:body><office:text>
            <text:h text:outline-level="1" text:style-name="H1">Title</text:h>
            <text:p text:style-name="P1">Plain <text:span text:style-name="T1">bold</text:span> tail</text:p>
            <text:p>See <text:a xlink:href="https://x.org">link</text:a></text:p>
            <text:p>Note<text:note><text:note-body><text:p>footnote</text:p></text:note-body></text:note></text:p>
            </office:text></office:body></office:document-content>"""
        )
        val before = OoxmlPackage.open(f).use { OdfReader.readText(it) }.paragraphs()
        assertEquals(listOf(0, 1, 2, 3), before.map { it.index })
        assertEquals("links and notes are protected", listOf(true, true, false, false), before.map { it.editable })

        saveOdf(f, mapOf(1 to "New  text\nline two", 0 to "Renamed"))

        val after = OoxmlPackage.open(f).use { OdfReader.readText(it) }.paragraphs()
        assertEquals("Renamed", after[0].plainText())
        assertEquals(1, after[0].heading)
        assertEquals("New  text\nline two", after[1].plainText())
        assertEquals("See link", after[2].plainText())
        ZipFile(f).use { z ->
            val first = z.entries().nextElement()
            assertEquals("mimetype", first.name)
            assertEquals("ODF requires the mimetype entry to stay stored", ZipEntry.STORED, first.method)
        }
    }

    @Test fun odp_editsUseDocumentWideIndexesAndLeaveSpeakerNotesAlone() {
        val f = odfPackage(
            """<office:document-content><office:body><office:presentation>
            <draw:page>
              <draw:frame presentation:class="title"><draw:text-box><text:p>Old title</text:p></draw:text-box></draw:frame>
              <draw:frame presentation:class="outline"><draw:text-box><text:list><text:list-item><text:p>Point one</text:p></text:list-item></text:list></draw:text-box></draw:frame>
              <presentation:notes><draw:frame><draw:text-box><text:p>secret</text:p></draw:text-box></draw:frame></presentation:notes>
            </draw:page>
            <draw:page><draw:frame presentation:class="title"><draw:text-box><text:p>Second</text:p></draw:text-box></draw:frame></draw:page>
            </office:presentation></office:body></office:document-content>"""
        )
        val deck = OoxmlPackage.open(f).use { OdfReader.readSlides(it) }
        assertEquals(listOf(0, 2), deck.slides.map { it.titleIndex }) // the speaker-notes paragraph is not counted
        assertEquals(1, deck.slides[0].body.single().index)

        saveOdf(f, mapOf(0 to "New title", 1 to "Changed point"))

        val after = OoxmlPackage.open(f).use { OdfReader.readSlides(it) }
        assertEquals("New title", after.slides[0].title)
        assertEquals("Changed point", after.slides[0].body.single().text)
        assertEquals("Second", after.slides[1].title)
        ZipFile(f).use { z -> assertTrue(z.getInputStream(z.getEntry("content.xml")).readBytes().decodeToString().contains("secret")) }
    }
}
