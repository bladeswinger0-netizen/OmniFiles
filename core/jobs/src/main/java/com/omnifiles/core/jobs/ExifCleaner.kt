package com.omnifiles.core.jobs

import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * Removes privacy-sensitive metadata from photos (GPS location, camera and lens identity and serial numbers,
 * capture times, owner/artist text). The original is never touched: a cleaned copy "name (clean).jpg" is saved next to it.
 */
object ExifCleaner {

    class Result(val output: File, val removed: List<String>)

    val SUPPORTED = setOf("jpg", "jpeg", "png", "webp")

    private val GROUPS: List<Pair<String, List<String>>> = listOf(
        "Location (GPS)" to listOf(
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD,
            ExifInterface.TAG_GPS_AREA_INFORMATION,
        ),
        "Camera make and model" to listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_SOFTWARE),
        "Date and time taken" to listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ),
        "Serial numbers and owner" to listOf(
            ExifInterface.TAG_BODY_SERIAL_NUMBER, ExifInterface.TAG_LENS_SERIAL_NUMBER, ExifInterface.TAG_CAMERA_OWNER_NAME,
            ExifInterface.TAG_IMAGE_UNIQUE_ID, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
        ),
        "Comments and notes" to listOf(
            ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT, ExifInterface.TAG_MAKER_NOTE,
        ),
    )

    fun canClean(f: File) = f.isFile && f.extension.lowercase() in SUPPORTED

    /** Returns null when the photo has none of the sensitive tags (no copy is made). */
    fun clean(src: File): Result? {
        require(canClean(src)) { "Unsupported image type: ${src.name}" }
        val dest = uniqueCopyName(src)
        src.copyTo(dest)
        try {
            val exif = ExifInterface(dest.path)
            val removed = ArrayList<String>()
            for ((label, tags) in GROUPS) {
                var found = false
                for (t in tags) if (exif.getAttribute(t) != null) { exif.setAttribute(t, null); found = true }
                if (found) removed += label
            }
            if (removed.isEmpty()) { dest.delete(); return null }
            exif.saveAttributes()
            return Result(dest, removed)
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    private fun uniqueCopyName(src: File): File {
        val base = src.nameWithoutExtension
        val ext = src.extension
        var i = 0
        while (true) {
            val name = if (i == 0) "$base (clean).$ext" else "$base (clean $i).$ext"
            val f = File(src.parentFile, name)
            if (!f.exists()) return f
            i++
        }
    }
}
