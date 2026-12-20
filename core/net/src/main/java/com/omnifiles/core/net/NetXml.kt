package com.omnifiles.core.net

import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

internal object NetXml {
    /** Overridable so JVM unit tests can plug in kXML. On a device this is Android's own pull parser. */
    var parserFactory: () -> XmlPullParser = { android.util.Xml.newPullParser() }

    fun parser(input: InputStream): XmlPullParser = parserFactory().apply { setInput(input, null) }
}
