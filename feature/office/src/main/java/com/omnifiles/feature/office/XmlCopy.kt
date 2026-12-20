package com.omnifiles.feature.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer

/**
 * Streaming XML pass-through. Edits rewrite only what they must; everything else (namespaces, attributes,
 * markup we don't understand) is copied unchanged, so Word/Excel features we can't render survive a save.
 */
internal object XmlCopy {

    /** Writes the current event. Does not advance. DOCTYPE is dropped on purpose. */
    fun write(p: XmlPullParser, s: XmlSerializer) {
        when (p.eventType) {
            XmlPullParser.START_TAG -> {
                s.startTag(null, p.name)
                for (i in 0 until p.attributeCount) s.attribute(null, p.getAttributeName(i), p.getAttributeValue(i))
            }
            XmlPullParser.END_TAG -> s.endTag(null, p.name)
            XmlPullParser.TEXT -> s.text(p.text)
            XmlPullParser.CDSECT -> s.cdsect(p.text)
            XmlPullParser.COMMENT -> s.comment(p.text)
            XmlPullParser.PROCESSING_INSTRUCTION -> s.processingInstruction(p.text)
            XmlPullParser.IGNORABLE_WHITESPACE -> s.ignorableWhitespace(p.text)
            XmlPullParser.ENTITY_REF -> s.entityRef(p.name)
            else -> Unit
        }
    }

    /** At a START_TAG: copies the whole element; leaves the parser on its END_TAG. */
    fun copySubtree(p: XmlPullParser, s: XmlSerializer) {
        var depth = 0
        do {
            write(p, s)
            if (p.eventType == XmlPullParser.START_TAG) depth++ else if (p.eventType == XmlPullParser.END_TAG) depth--
            if (depth > 0) p.next()
        } while (depth > 0)
    }

    /** At a START_TAG: skips the whole element; leaves the parser on its END_TAG. */
    fun skipSubtree(p: XmlPullParser) {
        var depth = 0
        do {
            if (p.eventType == XmlPullParser.START_TAG) depth++ else if (p.eventType == XmlPullParser.END_TAG) depth--
            if (depth > 0) p.next()
        } while (depth > 0)
    }
}

/** Removes characters that are illegal in XML 1.0. */
internal fun sanitizeXml(s: String): String =
    s.filter { it == '\t' || it == '\n' || it == '\r' || it.code >= 0x20 }
