package com.freetube.app

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Video thumbnails saved next to the app's data, keyed by the downloaded file's name. */
object Thumbnails {

    fun file(context: Context, fileName: String): File =
        File(File(context.filesDir, "thumbs").apply { mkdirs() }, fileName.hashCode().toUInt().toString(16) + ".jpg")

    /** A missing thumbnail must never fail a download, so problems are ignored. */
    fun save(context: Context, videoId: String, fileName: String) {
        try {
            val conn = URL("https://i.ytimg.com/vi/$videoId/mqdefault.jpg").openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isNotEmpty()) file(context, fileName).writeBytes(bytes)
        } catch (_: Exception) {
        }
    }
}
