package com.omnifiles.core.net

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Parses a WebDAV 207 Multi-Status body. Namespace prefixes are ignored (d:, D:, none). */
internal object WebDavParser {
    fun parse(input: InputStream, skipPath: String?): List<RemoteEntry> {
        val p = NetXml.parser(input)
        val out = ArrayList<RemoteEntry>()
        var href: String? = null
        var length = 0L
        var modified = 0L
        var dir = false
        var inResponse = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name.substringAfter(':').lowercase()) {
                    "response" -> { inResponse = true; href = null; length = 0; modified = 0; dir = false }
                    "href" -> if (inResponse) href = p.nextText().trim()
                    "getcontentlength" -> length = p.nextText().trim().toLongOrNull() ?: 0L
                    "getlastmodified" -> modified = parseDate(p.nextText().trim())
                    "collection" -> dir = true
                }
            } else if (ev == XmlPullParser.END_TAG && p.name.substringAfter(':').lowercase() == "response") {
                inResponse = false
                val h = href
                if (h != null) {
                    val clean = decode(h).trimEnd('/')
                    if (skipPath == null || clean != skipPath.trimEnd('/')) {
                        out.add(RemoteEntry(clean.substringAfterLast('/'), dir, length, modified))
                    }
                }
            }
            ev = p.next()
        }
        return out
    }

    private fun decode(href: String): String = runCatching { URI(href).path }.getOrNull() ?: href

    private fun parseDate(s: String): Long =
        runCatching { ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrDefault(0L)
}

/** WebDAV over HTTPS (Nextcloud, ownCloud, many NAS boxes). Plain HTTP is refused on purpose: credentials would travel in the clear. */
internal class WebDavClient(private val conn: Connection, private val cacheDir: File) : RemoteClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val b = chain.request().newBuilder()
            if (conn.username.isNotBlank()) b.header("Authorization", Credentials.basic(conn.username, conn.password))
            chain.proceed(b.build())
        }
        .build()

    override val alive get() = true

    private fun url(path: String, dir: Boolean = false): HttpUrl {
        val b = HttpUrl.Builder().scheme("https").host(conn.host).port(conn.port)
        (conn.basePath.trim('/') + "/" + path.trim('/')).split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        if (dir) b.addPathSegment("")
        return b.build()
    }

    private fun check(resp: Response): Response {
        if (resp.isSuccessful || resp.code == 207) return resp
        val code = resp.code
        resp.close()
        throw when (code) {
            404 -> FileNotFoundException("Not found")
            401 -> IOException("Authentication failed: check the username and password")
            403 -> IOException("Access denied")
            else -> IOException("Server answered HTTP $code")
        }
    }

    private fun propfind(path: String, depth: Int, dir: Boolean): Response {
        val xml = """<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"""
        val req = Request.Builder().url(url(path, dir))
            .header("Depth", depth.toString())
            .method("PROPFIND", xml.toRequestBody("application/xml".toMediaType()))
            .build()
        return check(http.newCall(req).execute())
    }

    override fun list(path: String): List<RemoteEntry> {
        val target = url(path, dir = true)
        return propfind(path, 1, dir = true).use { resp ->
            WebDavParser.parse(resp.body.byteStream(), runCatching { URI(target.toString()).path }.getOrNull())
        }
    }

    override fun stat(path: String): RemoteEntry? = try {
        propfind(path, 0, dir = false).use { resp ->
            WebDavParser.parse(resp.body.byteStream(), null).firstOrNull()?.copy(name = path.substringAfterLast('/'))
        }
    } catch (e: FileNotFoundException) {
        null
    }

    override fun open(path: String): InputStream =
        check(http.newCall(Request.Builder().url(url(path)).get().build()).execute()).body.byteStream()

    override fun create(path: String, append: Boolean): OutputStream {
        if (append) throw UnsupportedOperationException("WebDAV can't append to a file")
        val tmp = File.createTempFile("dav", ".part", cacheDir)
        return object : FileOutputStream(tmp) {
            private var done = false
            override fun close() {
                if (done) return
                done = true
                super.close()
                try {
                    check(http.newCall(Request.Builder().url(url(path)).put(tmp.asRequestBody("application/octet-stream".toMediaType())).build()).execute()).close()
                } finally {
                    tmp.delete()
                }
            }
        }
    }

    override fun mkdir(path: String) {
        check(http.newCall(Request.Builder().url(url(path, dir = true)).method("MKCOL", null).build()).execute()).close()
    }

    override fun rename(from: String, to: String) {
        val req = Request.Builder().url(url(from)).method("MOVE", null)
            .header("Destination", url(to).toString()).header("Overwrite", "F").build()
        check(http.newCall(req).execute()).close()
    }

    override fun delete(path: String, isDir: Boolean) {
        check(http.newCall(Request.Builder().url(url(path, isDir)).delete().build()).execute()).close()
    }

    override fun close() { http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
}
