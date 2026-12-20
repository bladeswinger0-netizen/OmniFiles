package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser

/**
 * [index] addresses the paragraph inside its slide (every a:p counts, hidden placeholders included), which is how
 * [PptxEditor] finds it again. [editable] is false for text with fields or links: those are never rewritten.
 * Defaults keep paragraphs read-only unless a reader explicitly supplies editable indexes.
 */
internal data class SlideParagraph(val text: String, val level: Int, val bullet: Boolean, val index: Int = -1, val editable: Boolean = false)

internal data class Slide(
    val index: Int,
    val title: String?,
    val body: List<SlideParagraph>,
    val images: List<ByteArray>,
    val part: String = "",
    val titleIndex: Int = -1,
    val titleEditable: Boolean = false,
)

internal data class PptxDocument(val slides: List<Slide>, val truncated: Boolean)

/** Outline-style PPTX reader: title, body text (with levels) and pictures for every slide. */
internal object PptxReader {
    private const val MAX_SLIDES = 300
    private const val MAX_IMAGE = 15L * 1024 * 1024
    private const val MAX_IMAGE_TOTAL = 40L * 1024 * 1024
    private val HIDDEN_PLACEHOLDERS = setOf("sldNum", "dt", "ftr")
    private val UNSUPPORTED_IMAGES = setOf("emf", "wmf", "tif", "tiff")
    private val COMPLEX_TAGS = setOf("a:fld", "a:hlinkClick", "a:hlinkMouseOver", "a14:m")

    fun read(pkg: OoxmlPackage): PptxDocument {
        val main = "ppt/presentation.xml"
        require(pkg.has(main)) { "Not a PowerPoint presentation" }
        val rels = pkg.rels(main)
        val parts = ArrayList<String>()
        pkg.stream(main)!!.use { input ->
            val p = Xml.parser(input)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && p.name == "p:sldId") {
                    p.attr("r:id")?.let { rels[it]?.target }?.let { parts.add(it) }
                }
                ev = p.next()
            }
        }
        val budget = LongArray(1)
        val slides = parts.take(MAX_SLIDES).mapIndexedNotNull { i, part ->
            runCatching { readSlide(pkg, part, i + 1, budget) }.getOrNull()
        }
        return PptxDocument(slides, parts.size > MAX_SLIDES)
    }

    private fun readSlide(pkg: OoxmlPackage, part: String, index: Int, budget: LongArray): Slide {
        val rels = pkg.rels(part)
        var title: String? = null
        var titleIndex = -1
        var titleEditable = false
        val body = ArrayList<SlideParagraph>()
        val images = ArrayList<ByteArray>()

        var inTitle = false
        var inPlaceholder = false
        var placeholderType: String? = null
        var para: StringBuilder? = null
        var level = 0
        var bulletOn = false
        var bulletOff = false
        var paraIndex = -1
        var complex = false

        pkg.stream(part)?.use { input ->
            val p = Xml.parser(input)
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "p:sp" -> { inTitle = false; inPlaceholder = false; placeholderType = null }
                        "p:ph" -> {
                            val t = p.attr("type")
                            inPlaceholder = true
                            placeholderType = t
                            inTitle = t == "title" || t == "ctrTitle"
                        }
                        "a:p" -> { para = StringBuilder(); level = 0; bulletOn = false; bulletOff = false; paraIndex++; complex = false }
                        "a:pPr" -> level = p.attr("lvl")?.toIntOrNull() ?: 0
                        "a:buChar", "a:buAutoNum" -> bulletOn = true
                        "a:buNone" -> bulletOff = true
                        "a:t" -> { val t = p.nextText(); para?.append(t) }
                        "a:br" -> para?.append('\n')
                        "a:blip" -> {
                            val rel = p.attr("r:embed")?.let { rels[it] }
                            if (rel != null && !rel.external && budget[0] < MAX_IMAGE_TOTAL &&
                                rel.target.substringAfterLast('.').lowercase() !in UNSUPPORTED_IMAGES
                            ) {
                                runCatching { pkg.bytes(rel.target, MAX_IMAGE) }.getOrNull()?.let {
                                    budget[0] += it.size
                                    images.add(it)
                                }
                            }
                        }
                        else -> if (p.name in COMPLEX_TAGS && para != null) complex = true
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "a:p" -> {
                            val text = para?.toString()?.trim().orEmpty()
                            para = null
                            val type = placeholderType
                            if (text.isNotEmpty() && type !in HIDDEN_PLACEHOLDERS) {
                                if (inTitle && title == null) {
                                    title = text; titleIndex = paraIndex; titleEditable = !complex
                                } else {
                                    val bodyLike = inPlaceholder && type != "subTitle"
                                    body.add(SlideParagraph(text, level, !bulletOff && (bulletOn || bodyLike), paraIndex, !complex))
                                }
                            }
                        }
                        "p:sp" -> { inTitle = false; inPlaceholder = false; placeholderType = null }
                    }
                }
                ev = p.next()
            }
        }
        return Slide(index, title, body, images, part, titleIndex, titleEditable)
    }
}
