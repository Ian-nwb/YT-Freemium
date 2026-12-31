package com.freetube.app

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Keeps yt-dlp current. The library's own updater asks GitHub's API, which only allows 60 requests
 * an hour per network. Phones on mobile data share one, so it often failed and left people with an
 * engine YouTube no longer accepts. Plain release links have no such limit.
 */
object DownloadEngine {

    enum class Update { DONE, ALREADY_CURRENT }

    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp-nightly-builds/releases"
    private val TAG_FORMAT = Regex("""\d{4}\.\d{2}\.\d{2}(\.\d+)?""")

    // Same file and version key as the library uses
    private fun binary(context: Context) =
        File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")

    private fun prefs(context: Context) =
        context.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)

    fun installedVersion(context: Context): String? = prefs(context).getString("dlpVersion", null)

    /** Call before the library starts: it only unpacks the built-in engine when none is there. */
    fun preferBundled(context: Context) {
        val bundled = try {
            context.assets.open("engine_version.txt").use { it.readBytes().decodeToString().trim() }
        } catch (_: IOException) {
            return
        }
        val installed = installedVersion(context)
        // Versions are dates, so text order is age order
        if (installed != null && installed >= bundled && binary(context).exists()) return
        binary(context).delete()
        prefs(context).edit().putString("dlpVersion", bundled).apply()
    }

    @Throws(IOException::class)
    fun update(context: Context): Update {
        val tag = latestTag()
        if (tag == installedVersion(context) && binary(context).exists()) return Update.ALREADY_CURRENT

        val bytes = fetch("$RELEASES/download/$tag/yt-dlp")
        val expected = fetch("$RELEASES/download/$tag/SHA2-256SUMS").decodeToString().lines()
            .firstOrNull { it.trim().endsWith(" yt-dlp") || it.trim().endsWith("*yt-dlp") }
            ?.trim()?.substringBefore(' ')
            ?: throw IOException("No checksum for yt-dlp $tag")
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!actual.equals(expected, ignoreCase = true)) throw IOException("yt-dlp $tag arrived damaged")

        val target = binary(context)
        target.parentFile?.mkdirs()
        val fresh = File(target.parentFile, "yt-dlp.new")
        fresh.writeBytes(bytes)
        if (!fresh.renameTo(target)) {
            fresh.delete()
            throw IOException("Could not replace the engine")
        }
        prefs(context).edit().putString("dlpVersion", tag).apply()
        Log.i("DownloadEngine", "Updated yt-dlp to $tag")
        return Update.DONE
    }

    /** "latest" redirects to the newest release, whose address ends in its version. */
    private fun latestTag(): String {
        val conn = open("$RELEASES/latest").apply { instanceFollowRedirects = false }
        try {
            val tag = conn.getHeaderField("Location")?.trimEnd('/')?.substringAfterLast('/').orEmpty()
            if (!tag.matches(TAG_FORMAT)) throw IOException("Unexpected answer (HTTP ${conn.responseCode})")
            return tag
        } finally {
            conn.disconnect()
        }
    }

    private fun fetch(url: String): ByteArray {
        val conn = open(url)
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 20_000
    }
}

/** yt-dlp's errors in words a person can act on. */
object DownloadErrors {

    private val permanent = listOf(
        listOf("private video", "video is private") to "This video is private.",
        listOf("members-only", "join this channel") to "This video is for channel members only.",
        listOf("confirm your age", "age-restricted") to "This video is age-restricted, so it can't be downloaded.",
        listOf("in your country", "geo restrict", "geo-restrict") to "This video isn't available in your country.",
        listOf("has been removed", "account associated", "no longer available", "copyright") to "This video was removed.",
        listOf("live event will begin", "premieres in") to "This video hasn't started yet.",
        listOf("no space left", "enospc") to "There isn't enough storage left."
    )

    private val temporary = listOf(
        listOf("not a bot") to
            "YouTube is limiting this network right now. Try later, or switch between Wi-Fi and mobile data.",
        listOf("http error 403", "forbidden") to "YouTube refused this download. Try again in a few minutes.",
        listOf("http error 429", "too many requests") to "Too many downloads at once. Wait a few minutes and try again.",
        listOf(
            "failed to resolve", "timed out", "network is unreachable", "connection reset",
            "connection aborted", "urlopen error", "unable to connect"
        ) to "The connection dropped. Check your internet and try again.",
        listOf("requested format is not available") to "This quality isn't available. Try another one."
    )

    private fun find(raw: String?, list: List<Pair<List<String>, String>>): String? {
        val text = raw?.lowercase() ?: return null
        return list.firstOrNull { (signs, _) -> signs.any { it in text } }?.second
    }

    /** YouTube is holding back this network, which a newer engine doesn't change. */
    fun isNetworkLimit(raw: String?): Boolean = raw?.contains("not a bot", ignoreCase = true) == true

    /** True when trying again can't help. */
    fun isPermanent(raw: String?): Boolean = find(raw, permanent) != null

    fun explain(raw: String?): String {
        find(raw, permanent)?.let { return it }
        find(raw, temporary)?.let { return it }
        if (raw.isNullOrBlank()) return "Something went wrong. Try again."
        val line = raw.lines().lastOrNull { it.trim().startsWith("ERROR:", ignoreCase = true) }
            ?: raw.lines().lastOrNull { it.isNotBlank() && !it.trim().startsWith("WARNING:", ignoreCase = true) }
            ?: raw
        // Drops the technical "[youtube] dQw4w9WgXcQ:" in front of the actual message
        return line.trim().removePrefix("ERROR:").trim().replace(Regex("""^\[[^\]]+\] [^:]+: """), "").take(200)
    }
}
