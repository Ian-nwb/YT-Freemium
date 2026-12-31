package com.freetube.app

import android.app.Application
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Asks YouTube where a video's files are before the download button is tapped. That question is most
 * of the time before a download begins, and YouTube may also set a waiting time that starts with it.
 * The answer fits MP3 and every MP4 quality.
 */
object VideoLookup {

    sealed interface Answer {
        class Ready(val file: File) : Answer
        object Failed : Answer
        object NotAsked : Answer
    }

    // The addresses stop working after about 6 hours
    private const val GOOD_FOR_MS = 2L * 60L * 60L * 1000L

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "lookup").apply { isDaemon = true } }
    private val asked = ConcurrentHashMap<String, Future<Boolean>>()

    private fun fileFor(app: Application, id: String) = File(File(app.cacheDir, "lookup"), "$id.json")

    private fun File.isFresh() = length() > 0 && System.currentTimeMillis() - lastModified() < GOOD_FOR_MS

    fun prefetch(app: Application, url: String) {
        val id = YouTubeUrls.videoId(url) ?: return
        val file = fileFor(app, id)
        if (file.isFresh() || asked[id]?.isDone == false) return
        asked[id] = worker.submit<Boolean> { ask(app, url, file) }
    }

    /** Waits for a lookup that is still running, which is quicker than starting over. */
    fun answer(app: Application, url: String, giveUp: () -> Boolean): Answer {
        val id = YouTubeUrls.videoId(url) ?: return Answer.NotAsked
        val running = asked[id]
        if (running != null) {
            while (true) {
                if (giveUp()) return Answer.NotAsked
                try {
                    if (!running.get(300, TimeUnit.MILLISECONDS)) {
                        asked.remove(id)
                        return Answer.Failed
                    }
                    break
                } catch (_: TimeoutException) {
                    // Still asking
                } catch (_: ExecutionException) {
                    asked.remove(id)
                    return Answer.NotAsked
                }
            }
        }
        val file = fileFor(app, id)
        return if (file.isFresh()) Answer.Ready(file) else Answer.NotAsked
    }

    fun forget(app: Application, url: String) {
        val id = YouTubeUrls.videoId(url) ?: return
        asked.remove(id)
        fileFor(app, id).delete()
    }

    private fun ask(app: Application, url: String, file: File): Boolean =
        FreeTubeApp.ensureYtDlInitialized(app) &&
            // The last one is slow, which is all the more reason to begin before it's asked for
            listOf(DownloadService.QUICK_ARGS, DownloadService.FAST_ARGS, DownloadService.FULL_ARGS)
                .any { ask(app, url, file, it) }

    private fun ask(app: Application, url: String, file: File, way: String): Boolean {
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            DownloadService.dontLinger(this, slowWay = way == DownloadService.FULL_ARGS)
            addOption("--extractor-args", way)
        }
        return try {
            val started = System.currentTimeMillis()
            val json = FreeTubeApp.whileEngineInUse { EngineRunner.run(app, request, "lookup") }
            if (!json.trimStart().startsWith("{")) return false
            file.parentFile?.mkdirs()
            file.parentFile?.listFiles()?.filterNot { it.isFresh() }?.forEach { it.delete() }
            val part = File(file.path + ".part")
            part.writeText(json)
            Log.i("VideoLookup", "Answer after ${System.currentTimeMillis() - started} ms, $way")
            // The download itself needs a process too
            EngineRunner.standBy(app)
            part.renameTo(file)
        } catch (e: Exception) {
            Log.w("VideoLookup", "Lookup failed", e)
            false
        }
    }
}
