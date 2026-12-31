package com.freetube.app

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Keeps yt-dlp current. The library's own updater asks GitHub's API, which only allows 60 requests
 * an hour per network. Phones on mobile data share one, so it often failed and left people with an
 * engine YouTube no longer accepts. Plain release links have no such limit.
 *
 * yt-dlp ships as one zip, which Python has to compile again on every start. Unpacked into a folder,
 * the compiled files are kept and it starts about three times faster.
 */
object DownloadEngine {

    enum class Update { DONE, ALREADY_CURRENT }

    private const val RELEASES = "https://github.com/yt-dlp/yt-dlp-nightly-builds/releases"
    private val TAG_FORMAT = Regex("""\d{4}\.\d{2}\.\d{2}(\.\d+)?""")

    // Same place and version key as the library uses. Python runs a folder just like a file.
    private fun engine(context: Context) =
        File(context.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")

    private fun prefs(context: Context) =
        context.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)

    fun installedVersion(context: Context): String? = prefs(context).getString("dlpVersion", null)

    /** Call before the library starts: it puts its own old engine in place when it finds none. */
    fun prepare(context: Context) {
        val bundled = try {
            context.assets.open("engine_version.txt").use { it.readBytes().decodeToString().trim() }
        } catch (_: IOException) {
            null
        }
        val target = engine(context)
        val installed = installedVersion(context)
        // Versions are dates, so text order is age order
        val current = installed != null && (bundled == null || installed >= bundled)
        if (File(target, "__main__.py").exists() && (current || bundled == null)) return

        if (current && target.isFile) {
            // Updated by an earlier version of this app, which kept the zip
            install(context, target.readBytes(), installed)
        } else {
            val raw = context.resources.getIdentifier("ytdlp", "raw", context.packageName)
            install(context, context.resources.openRawResource(raw).use { it.readBytes() }, bundled)
        }
    }

    class Fresh(val version: String, val zip: ByteArray)

    /** Null when the newest version is already here. Slow, so downloads can go on meanwhile. */
    @Throws(IOException::class)
    fun fetchUpdate(context: Context): Fresh? {
        val tag = latestTag()
        if (tag == installedVersion(context)) return null

        val bytes = fetch("$RELEASES/download/$tag/yt-dlp")
        val expected = fetch("$RELEASES/download/$tag/SHA2-256SUMS").decodeToString().lines()
            .firstOrNull { it.trim().endsWith(" yt-dlp") || it.trim().endsWith("*yt-dlp") }
            ?.trim()?.substringBefore(' ')
            ?: throw IOException("No checksum for yt-dlp $tag")
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!actual.equals(expected, ignoreCase = true)) throw IOException("yt-dlp $tag arrived damaged")
        return Fresh(tag, bytes)
    }

    /** Only while no download is using the engine. */
    @Throws(IOException::class)
    fun install(context: Context, zip: ByteArray, version: String?) {
        val target = engine(context)
        val fresh = File(target.parentFile, "yt-dlp.new")
        fresh.deleteRecursively()
        fresh.mkdirs()
        // A line that names Python comes before the zip itself
        val start = (0 until zip.size - 4).firstOrNull {
            zip[it] == 'P'.code.toByte() && zip[it + 1] == 'K'.code.toByte() &&
                zip[it + 2] == 3.toByte() && zip[it + 3] == 4.toByte()
        } ?: throw IOException("Not an engine file")
        val root = fresh.canonicalPath + File.separator
        ZipInputStream(ByteArrayInputStream(zip, start, zip.size - start)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val file = File(fresh, entry.name)
                if (!file.canonicalPath.startsWith(root)) throw IOException("Unexpected path in the engine")
                if (entry.isDirectory) {
                    file.mkdirs()
                } else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { input.copyTo(it) }
                }
            }
        }
        if (!File(fresh, "__main__.py").exists()) throw IOException("The engine is incomplete")
        EngineRunner.dismiss()
        target.deleteRecursively()
        if (!fresh.renameTo(target)) throw IOException("Could not replace the engine")
        prefs(context).edit().putString("dlpVersion", version).apply()
        Log.i("DownloadEngine", "Installed yt-dlp $version")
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
