package com.freetube.app

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Looks up community-marked segments at sponsor.ajay.app (data by SponsorBlock, CC BY-NC-SA 4.0).
 * Only the first characters of the video id's hash are sent, so the server can't tell which video it is.
 */
class SponsorBlock(private val onSegments: (videoId: String, segmentsJson: String) -> Unit) {

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val known = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 50
    }
    private var pending: String? = null

    /** Safe to call repeatedly; each video is only looked up once. Main thread only. */
    fun request(videoId: String) {
        known[videoId]?.let {
            onSegments(videoId, it)
            return
        }
        if (pending == videoId || executor.isShutdown) return
        pending = videoId
        executor.execute {
            val found = lookUp(videoId)
            main.post {
                if (pending == videoId) pending = null
                if (found != null) {
                    known[videoId] = found
                    onSegments(videoId, found)
                }
            }
        }
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    /** Segments as [[start, end, "category"], ...], or null when the lookup failed. */
    private fun lookUp(videoId: String): String? = try {
        val hash = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val conn = URL("$API/${hash.take(4)}?categories=${URLEncoder.encode(CATEGORIES, "UTF-8")}")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 6000
        when (conn.responseCode) {
            200 -> parse(conn.inputStream.bufferedReader().use { it.readText() }, videoId)
            404 -> "[]"
            else -> null
        }
    } catch (e: Exception) {
        Log.w("SponsorBlock", "Lookup failed", e)
        null
    }

    companion object {
        private const val API = "https://sponsor.ajay.app/api/skipSegments"
        private const val CATEGORIES = """["sponsor","selfpromo","interaction","intro","outro"]"""

        fun parse(body: String, videoId: String): String {
            val out = JSONArray()
            val videos = JSONArray(body)
            for (i in 0 until videos.length()) {
                val video = videos.getJSONObject(i)
                if (video.getString("videoID") != videoId) continue
                val segments = video.getJSONArray("segments")
                for (j in 0 until segments.length()) {
                    val s = segments.getJSONObject(j)
                    if (s.optString("actionType", "skip") != "skip") continue
                    val range = s.getJSONArray("segment")
                    out.put(JSONArray().put(range.getDouble(0)).put(range.getDouble(1)).put(s.getString("category")))
                }
            }
            return out.toString()
        }
    }
}
