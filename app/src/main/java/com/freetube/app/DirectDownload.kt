package com.freetube.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

/**
 * Downloads ordinary videos without yt-dlp, so without waiting for Python: one question to YouTube,
 * then the files in many parts side by side. Whatever is out of the ordinary (live, restricted, no
 * H.264) is left to yt-dlp. It asks the same way yt-dlp's quickest client does.
 */
object DirectDownload {

    class Stream(
        val url: String, val itag: Int, val size: Long, val version: String,
        val shortSide: Int, val fps: Int, val bitrate: Long, val userAgent: String? = null
    )

    class Found(
        /** The title can be empty when YouTube didn't say. */
        val id: String, val title: String, val author: String?, val seconds: Double,
        val audio: Stream, private val videos: List<Stream>,
        /** On [SystemClock.elapsedRealtime]. YouTube refuses the files before this. */
        val availableAt: Long
    ) {
        private val foundAt = SystemClock.elapsedRealtime()

        // The addresses stop working after about 6 hours
        val isFresh: Boolean get() = SystemClock.elapsedRealtime() - foundAt < 2L * 60L * 60L * 1000L

        fun video(maxHeight: Int?): Stream? = videos
            .filter { maxHeight == null || it.shortSide <= maxHeight }
            .maxWithOrNull(compareBy({ it.shortSide }, { it.fps }, { it.bitrate }))
    }

    /** Not possible this way, for a reason that another try with fresh addresses may solve. */
    class RefusedException(message: String) : IOException(message)

    private class Client(val name: String, val number: String, val userAgent: String, val fields: JSONObject)

    private const val MAX_CONNECTIONS = 8
    private const val WHILE_PLAYING = 4
    private const val SMALL_FILE = 20L * 1024 * 1024
    private const val TRIES_PER_PART = 5

    private val threads = Executors.newCachedThreadPool { Thread(it, "download").apply { isDaemon = true } }

    fun find(app: Application, id: String): Found {
        val asked = SystemClock.elapsedRealtime()
        if (File(app.cacheDir, "refuse").exists()) throw IOException("Sign in to confirm you’re not a bot")
        val client = client(app) ?: throw IOException("This engine no longer has a quick way")
        val body = JSONObject()
            .put("context", JSONObject().put("client", client.fields))
            .put("videoId", id)
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        val conn = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").openConnection() as HttpURLConnection
        val answer = try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", client.userAgent)
            conn.setRequestProperty("Origin", "https://www.youtube.com")
            conn.setRequestProperty("X-YouTube-Client-Name", client.number)
            conn.setRequestProperty("X-YouTube-Client-Version", client.fields.optString("clientVersion"))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode != 200) throw IOException("HTTP Error ${conn.responseCode}")
            JSONObject(conn.inputStream.use { it.readBytes().decodeToString() })
        } finally {
            conn.disconnect()
        }

        val status = answer.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") throw IOException(status?.optString("reason").orEmpty().ifBlank { "Not playable" })
        val details = answer.getJSONObject("videoDetails")
        if (details.optString("videoId") != id) throw IOException("YouTube answered with another video")
        if (details.optBoolean("isLive") || details.optBoolean("isPostLiveDvr")) throw IOException("Live stream")
        val formats = answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats").items()
            .filter { it.has("url") && it.optLong("contentLength") > 0 && !it.has("drmFamilies") }
        val audio = formats
            .filter { it.optString("mimeType").startsWith("audio/mp4") && "mp4a" in it.optString("mimeType") && !it.optBoolean("isDrc") }
            .maxWithOrNull(compareBy({ languageRank(it) }, { it.optLong("bitrate") }))
            ?: throw IOException("No sound in M4A")
        val videos = formats.filter { it.optString("mimeType").startsWith("video/mp4") && "avc1" in it.optString("mimeType") }
        val wait = adWaitSeconds(answer)
        Log.i("DirectDownload", "Answer after ${SystemClock.elapsedRealtime() - asked} ms, wait ${wait}s")
        return Found(
            id = id,
            title = details.optString("title").ifBlank { id },
            author = details.optString("author").removeSuffix(" - Topic").takeIf { it.isNotBlank() },
            seconds = details.optString("lengthSeconds").toDoubleOrNull() ?: 0.0,
            audio = stream(audio),
            videos = videos.map { stream(it) },
            availableAt = SystemClock.elapsedRealtime() + ceil(wait * 1000).toLong()
        )
    }

    class Names(val title: String, val author: String?)

    /** From YouTube's public service for embedding videos. Null when the video has embedding turned off. */
    fun names(id: String): Names? = try {
        val conn = URL("https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D$id")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        val answer = JSONObject(conn.inputStream.use { it.readBytes().decodeToString() })
        answer.optString("title").takeIf { it.isNotBlank() }
            ?.let { Names(it, answer.optString("author_name").removeSuffix(" - Topic").takeIf { name -> name.isNotBlank() }) }
    } catch (e: Exception) {
        Log.w("DirectDownload", "No names for $id: $e")
        null
    }

    /** Takes the files' addresses out of yt-dlp's answer, or null when it holds nothing suitable. */
    fun fromEngine(id: String, answer: JSONObject, names: Names?): Found? {
        val formats = answer.optJSONArray("formats").items()
            .filter { it.optString("protocol") in setOf("https", "http_dash_segments") && it.optLong("filesize") > 0 && it.has("url") }
        fun JSONObject.isNone(codec: String) = optString(codec, "none") == "none"
        val audio = formats
            .filter { it.isNone("vcodec") && it.optString("acodec").startsWith("mp4a") && "drc" !in it.optString("format_id") }
            .maxWithOrNull(compareBy({ it.optInt("language_preference", -1) }, { it.optDouble("tbr", 0.0) })) ?: return null
        val videos = formats.filter { it.isNone("acodec") && it.optString("vcodec").startsWith("avc1") }
        fun convert(f: JSONObject) = Stream(
            url = f.getString("url"), itag = f.optString("format_id").takeWhile { it.isDigit() }.toIntOrNull() ?: 0,
            size = f.getLong("filesize"),
            version = Regex("[?&]lmt=(\\d+)").find(f.getString("url"))?.groupValues?.get(1).orEmpty(),
            shortSide = minOf(f.optInt("width"), f.optInt("height")), fps = f.optInt("fps"),
            bitrate = (f.optDouble("tbr", 0.0) * 1000).toLong(),
            userAgent = f.optJSONObject("http_headers")?.optString("User-Agent")
        )
        val waitMs = (audio.optLong("available_at") * 1000 - System.currentTimeMillis()).coerceIn(0, 120_000)
        return Found(
            id = id,
            // The TV player's answer has no title, and yt-dlp then makes one up
            title = names?.title ?: answer.optString("title").takeUnless { it.startsWith("youtube video #") }.orEmpty(),
            author = names?.author ?: sequenceOf("artist", "uploader").firstNotNullOfOrNull { key ->
                if (answer.isNull(key)) null else answer.optString(key).takeIf { it.isNotBlank() }
            },
            seconds = answer.optDouble("duration", 0.0),
            audio = convert(audio),
            videos = videos.map { convert(it) },
            availableAt = SystemClock.elapsedRealtime() + waitMs
        )
    }

    private fun stream(f: JSONObject) = Stream(
        url = f.getString("url"), itag = f.optInt("itag"), size = f.getString("contentLength").toLong(),
        version = f.optString("lastModified"),
        // Upright videos count by their width, as in YouTube's own quality names
        shortSide = minOf(f.optInt("width"), f.optInt("height")), fps = f.optInt("fps"), bitrate = f.optLong("bitrate")
    )

    /** Dubbed videos have several soundtracks. */
    private fun languageRank(f: JSONObject): Int {
        val track = f.optJSONObject("audioTrack") ?: return 1
        val name = track.optString("displayName").lowercase()
        return when {
            "descriptive" in name -> -1
            "original" in name -> 2
            track.optBoolean("audioIsDefault") -> 1
            else -> 0
        }
    }

    private fun JSONArray?.items(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /**
     * When an ad belongs before the video, YouTube only hands out the files once it could have been
     * skipped or would have ended. Counted the same way yt-dlp does.
     */
    private fun adWaitSeconds(answer: JSONObject): Double {
        val ads = mutableListOf<JSONObject>()
        fun JSONObject.at(vararg path: String): JSONObject? = path.fold(this as JSONObject?) { o, key -> o?.optJSONObject(key) }

        answer.optJSONArray("adPlacements").items().forEach { ad ->
            val kind = ad.at("adPlacementRenderer", "config", "adPlacementConfig")?.optString("kind")
            if (kind == "AD_PLACEMENT_KIND_START") {
                ad.at("adPlacementRenderer", "renderer", "instreamVideoAdRenderer")?.let { ads += it }
            }
        }
        answer.optJSONArray("adSlots").items().forEach { slot ->
            val trigger = slot.at("adSlotRenderer", "adSlotMetadata")?.optString("triggerEvent")
            if (trigger != "SLOT_TRIGGER_EVENT_BEFORE_CONTENT") return@forEach
            val content = slot.at(
                "adSlotRenderer", "fulfillmentContent", "fulfilledLayout", "playerBytesAdLayoutRenderer", "renderingContent"
            ) ?: return@forEach
            content.optJSONObject("instreamVideoAdRenderer")?.let { ads += it }
            content.at("playerBytesSequentialLayoutRenderer")?.optJSONArray("sequentialLayouts").items().forEach {
                it.at("playerBytesAdLayoutRenderer", "renderingContent", "instreamVideoAdRenderer")?.let { ad -> ads += ad }
            }
        }
        return ads.sumOf { ad ->
            if (ad.has("skipOffsetMilliseconds")) {
                ad.optDouble("skipOffsetMilliseconds", 0.0) / 1000
            } else {
                ad.optString("playerVars").split('&').lastOrNull { it.startsWith("length_seconds=") }
                    ?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8").toDoubleOrNull() } ?: 0.0
            }
        }
    }

    /** Read from yt-dlp's own files, so an engine update also keeps this up to date. */
    private fun client(app: Application): Client? {
        val source = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp/yt_dlp/extractor/youtube/_base.py")
        val text = try { source.readText() } catch (_: IOException) { null }
            // Not unpacked yet, right after an install
            ?: return Client("VISIONOS", "101", BUILT_IN.getString("userAgent"), withLanguage(BUILT_IN))
        val block = Regex("""\n {4}'visionos': \{\n(.*?)\n {4}\},""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
            ?: return null
        val fields = JSONObject()
        val inner = block.substringAfter("'client': {", "").substringBefore('}')
        Regex("""'(\w+)': (?:'([^']*)'|(\d+))""").findAll(inner).forEach {
            fields.put(it.groupValues[1], it.groupValues[3].toLongOrNull() ?: it.groupValues[2])
        }
        val number = Regex("""'INNERTUBE_CONTEXT_CLIENT_NAME': (\d+)""").find(block)?.groupValues?.get(1)
        // One that needs a puzzle solved is of no use here
        if (number == null || !fields.has("userAgent") || "'REQUIRE_JS_PLAYER': False" !in block) return null
        return Client(fields.optString("clientName"), number, fields.getString("userAgent"), withLanguage(fields))
    }

    private fun withLanguage(fields: JSONObject) =
        JSONObject(fields.toString()).put("hl", "en").put("timeZone", "UTC").put("utcOffsetMinutes", 0)

    private val BUILT_IN = JSONObject(
        """{"clientName":"VISIONOS","clientVersion":"1.02","deviceMake":"Apple","deviceModel":"RealityDevice17,1",
        "userAgent":"Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        "osName":"visionOS","osVersion":"26.5.23O471"}"""
    )

    /** One file being put together from parts. Which ones are there is noted beside it, to go on later. */
    private class Target(val stream: Stream, val file: File) {
        // YouTube slows down requests over 10 MB. Small parts let even a song use every connection.
        val partSize = (stream.size / MAX_CONNECTIONS + 1).coerceIn(256L * 1024, 4L * 1024 * 1024)
        val parts = ((stream.size + partSize - 1) / partSize).toInt()
        private val notes = File(file.path + ".parts")
        private val heading = "${stream.itag} ${stream.version} ${stream.size} $partSize"
        val done: MutableSet<Int> = mutableSetOf()
        val out: RandomAccessFile

        init {
            val lines = if (file.length() == stream.size && notes.exists()) notes.readLines() else emptyList()
            if (lines.firstOrNull() == heading) {
                lines.drop(1).mapNotNullTo(done) { it.toIntOrNull()?.takeIf { n -> n in 0 until parts } }
            } else {
                notes.writeText("$heading\n")
            }
            out = RandomAccessFile(file, "rw")
            if (out.length() != stream.size) out.setLength(stream.size)
        }

        fun length(part: Int) = minOf(partSize, stream.size - part * partSize)

        @Synchronized
        fun finished(part: Int) {
            done += part
            notes.appendText("$part\n")
        }

        fun close() = out.close()
    }

    /** Fetches all files together. [onProgress] gets the bytes so far, in total, and per second. */
    fun fetch(files: List<Pair<Stream, File>>, stopped: () -> Boolean, onProgress: (Long, Long, Long) -> Unit) {
        val targets = files.map { (stream, file) -> Target(stream, file) }
        try {
            val total = targets.sumOf { it.stream.size }
            val before = targets.sumOf { t -> t.done.sumOf { t.length(it) } }
            val received = AtomicLong(before)
            val waiting = ConcurrentLinkedQueue(targets.flatMap { t -> (0 until t.parts).filter { it !in t.done }.map { t to it } })
            val problem = AtomicReference<IOException>()
            // A big download would take the bandwidth of the video that is playing. A song is over in a moment.
            val connections = if (PlaybackService.isPlayingNow && total > SMALL_FILE) WHILE_PLAYING else MAX_CONNECTIONS
            val stop = { stopped() || problem.get() != null }
            val started = SystemClock.elapsedRealtime()

            val workers: List<Future<*>> = (0 until minOf(connections, waiting.size)).map {
                threads.submit {
                    val buffer = ByteArray(64 * 1024)
                    try {
                        while (!stop()) {
                            val (target, part) = waiting.poll() ?: break
                            fetchPart(target, part, buffer, received, stop)
                        }
                    } catch (e: IOException) {
                        problem.compareAndSet(null, e)
                    }
                }
            }
            while (workers.any { !it.isDone }) {
                Thread.sleep(150)
                val now = received.get()
                val ms = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
                onProgress(now, total, (now - before) * 1000 / ms)
            }
            workers.forEach { it.get() }
            if (stopped()) throw InterruptedException()
            problem.get()?.let { throw it }
        } finally {
            targets.forEach { it.close() }
        }
    }

    private fun fetchPart(target: Target, part: Int, buffer: ByteArray, received: AtomicLong, stop: () -> Boolean) {
        val from = part * target.partSize
        val length = target.length(part)
        for (attempt in 1..TRIES_PER_PART) {
            var got = 0L
            try {
                val conn = URL("${target.stream.url}&range=$from-${from + length - 1}").openConnection() as HttpURLConnection
                // No data at all for this long means a dead connection; a new one is quicker than waiting
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.setRequestProperty("Accept-Encoding", "identity")
                target.stream.userAgent?.let { conn.setRequestProperty("User-Agent", it) }
                val code = conn.responseCode
                if (code == 403 || code == 410) {
                    conn.disconnect()
                    throw RefusedException("HTTP Error $code: Forbidden")
                }
                if (code != 200 && code != 206) throw IOException("HTTP Error $code")
                conn.inputStream.use { input ->
                    while (true) {
                        if (stop()) {
                            conn.disconnect()
                            return
                        }
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (got + n > length) throw IOException("More data than asked for")
                        val chunk = ByteBuffer.wrap(buffer, 0, n)
                        while (chunk.hasRemaining()) target.out.channel.write(chunk, from + got + chunk.position())
                        got += n
                        received.addAndGet(n.toLong())
                    }
                }
                if (got != length) throw IOException("The connection ended early")
                target.finished(part)
                return
            } catch (e: IOException) {
                received.addAndGet(-got)
                if (e is RefusedException || attempt == TRIES_PER_PART || stop()) throw e
                Log.w("DirectDownload", "Part $part, try $attempt: $e")
                Thread.sleep(300L * attempt)
            }
        }
    }

    private val REPLACED = mapOf(
        '"' to '＂', '*' to '＊', ':' to '：', '<' to '＜', '>' to '＞', '?' to '？', '/' to '⧸', '\\' to '⧹', '|' to '｜'
    )

    /** Keeps Filipino, Japanese, emoji etc. in names, only changing characters storage rejects. */
    fun fileName(title: String): String {
        val clean = title.map { REPLACED[it] ?: if (it.isISOControl()) ' ' else it }.joinToString("").trim().trimStart('.')
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < clean.length) {
            val code = clean.codePointAt(i)
            val piece = String(Character.toChars(code))
            bytes += piece.toByteArray().size
            if (bytes > 160) break
            out.append(piece)
            i += piece.length
        }
        return out.toString().trim().trimEnd('.').ifBlank { "video" }
    }
}
