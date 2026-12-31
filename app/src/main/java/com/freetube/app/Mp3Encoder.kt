package com.freetube.app

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * Converts to MP3 on all processor cores. An MP3 encoder only uses one, so the sound is cut into
 * pieces that are encoded side by side.
 *
 * Every piece starts on an MP3 frame boundary, and starts a few frames early. Those extra frames
 * are dropped again when joining, so each piece continues exactly where the one before it ended.
 */
object Mp3Encoder {

    private const val RATE = 44_100
    private const val SAMPLES_PER_FRAME = 1152
    private const val BITRATE = 192_000
    private const val EXTRA_BEFORE = 12L
    private const val EXTRA_AFTER = 2L
    private const val MIN_PIECE_SECONDS = 30.0

    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)

    // Shared, so several downloads at once don't fight over the cores
    private val workers = Executors.newFixedThreadPool(cores) { Thread(it, "mp3").apply { isDaemon = true } }
    private val running = ConcurrentHashMap<String, MutableSet<Process>>()
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class Piece(val first: Long, val end: Long?)

    fun encode(
        context: Context,
        jobId: String,
        source: File,
        target: File,
        seconds: Double,
        title: String?,
        artist: String?
    ) {
        if (jobId in stopped) throw InterruptedException()
        val frames = (seconds * RATE / SAMPLES_PER_FRAME).toLong()
        val count = (seconds / MIN_PIECE_SECONDS).toInt().coerceIn(1, cores * 2)
        val pieces = (0 until count).map { i ->
            Piece(frames * i / count, if (i < count - 1) frames * (i + 1) / count else null)
        }
        val parts = pieces.indices.map { File(target.parentFile, "${target.name}.$it.piece") }
        val joined = File(target.path + ".joining")
        try {
            val jobs = pieces.mapIndexed { i, piece ->
                workers.submit(Callable { encodePiece(context, jobId, source, piece, parts[i]) })
            }
            try {
                jobs.forEach { it.get() }
            } catch (e: ExecutionException) {
                jobs.forEach { it.cancel(false) }
                running[jobId]?.toList()?.forEach { it.destroy() }
                throw e.cause ?: e
            }
            // Under its real name only once complete, in case the app is closed halfway
            joined.outputStream().buffered(1 shl 16).use { out ->
                out.write(tag(title, artist))
                pieces.forEachIndexed { i, piece -> copyFrames(parts[i], piece, out) }
            }
            if (!joined.renameTo(target)) throw IOException("Could not finish the MP3")
        } finally {
            joined.delete()
            parts.forEach { it.delete() }
        }
    }

    fun stop(jobId: String) {
        stopped.add(jobId)
        running[jobId]?.toList()?.forEach { it.destroy() }
    }

    fun forget(jobId: String) {
        stopped.remove(jobId)
        running.remove(jobId)
    }

    private fun encodePiece(context: Context, jobId: String, source: File, piece: Piece, out: File) {
        if (jobId in stopped) throw InterruptedException()
        val from = (piece.first - EXTRA_BEFORE).coerceAtLeast(0) * SAMPLES_PER_FRAME
        val until = piece.end?.let { ":end_pts=${(it + EXTRA_AFTER) * SAMPLES_PER_FRAME}" }.orEmpty()
        val command = buildList {
            add(File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath)
            addAll(listOf("-y", "-nostdin", "-hide_banner", "-loglevel", "error"))
            // Jumping close to the start is quick; atrim then cuts at the exact sample
            if (from > RATE) addAll(listOf("-ss", ((from / RATE) - 1).toString()))
            addAll(listOf("-copyts", "-threads", "1", "-i", source.absolutePath, "-vn", "-map_metadata", "-1"))
            addAll(listOf("-af", "aresample=$RATE,atrim=start_pts=$from$until,asetpts=N/SR/TB"))
            addAll(listOf("-ac", "2", "-c:a", "libmp3lame", "-b:a", "$BITRATE", "-compression_level", "7"))
            // Frames that borrow space from earlier ones could not be joined
            addAll(listOf("-reservoir", "0", "-write_xing", "0", "-id3v2_version", "0"))
            addAll(listOf("-f", "mp3", out.absolutePath))
        }
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val process = ProcessBuilder(command).redirectErrorStream(true).apply {
            environment()["LD_LIBRARY_PATH"] = "$packages/python/usr/lib:$packages/ffmpeg/usr/lib"
            environment()["TMPDIR"] = context.cacheDir.absolutePath
        }.start()
        val mine = running.getOrPut(jobId) { ConcurrentHashMap.newKeySet() }
        mine.add(process)
        try {
            if (jobId in stopped) process.destroy()
            val log = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            if (jobId in stopped) throw InterruptedException()
            if (code != 0 || out.length() == 0L) throw IOException("Converting failed ($code): ${log.takeLast(300)}")
        } finally {
            mine.remove(process)
        }
    }

    /** Copies the frames that belong to this piece, leaving out the extra ones around it. */
    private fun copyFrames(part: File, piece: Piece, out: OutputStream) {
        val data = part.readBytes()
        val skip = minOf(EXTRA_BEFORE, piece.first)
        val last = piece.end?.let { skip + it - piece.first } ?: Long.MAX_VALUE
        var at = 0
        var frame = 0L
        var start = -1
        while (at + 4 <= data.size && frame < last) {
            if (data[at] != 0xFF.toByte()) throw IOException("Unexpected data in the converted sound")
            if (frame == skip) start = at
            val padding = (data[at + 2].toInt() shr 1) and 1
            at += 144 * BITRATE / RATE + padding
            frame++
        }
        if (start < 0 || (piece.end != null && frame < last)) throw IOException("A converted piece is too short")
        out.write(data, start, minOf(at, data.size) - start)
    }

    /** Title and artist as an ID3v2.3 tag, so music players show more than a file name. */
    private fun tag(title: String?, artist: String?): ByteArray {
        val body = ByteArrayOutputStream()
        listOf("TIT2" to title, "TPE1" to artist).forEach { (id, text) ->
            if (text.isNullOrBlank()) return@forEach
            val value = byteArrayOf(1) + text.toByteArray(Charsets.UTF_16) // 1 means UTF-16 with its marker
            body.write(id.toByteArray())
            body.write(byteArrayOf(0, 0, (value.size shr 8).toByte(), value.size.toByte(), 0, 0))
            body.write(value)
        }
        if (body.size() == 0) return ByteArray(0)
        val n = body.size()
        val size = byteArrayOf(
            (n shr 21 and 127).toByte(), (n shr 14 and 127).toByte(), (n shr 7 and 127).toByte(), (n and 127).toByte()
        )
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0) + size + body.toByteArray()
    }
}
