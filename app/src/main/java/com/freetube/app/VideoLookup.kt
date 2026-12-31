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
 * Asks YouTube where a video's files are before the download button is tapped, because YouTube may
 * set a waiting time that starts with the question. The answer fits every format and quality.
 */
object VideoLookup {

    sealed interface Answer {
        class Direct(val found: DirectDownload.Found) : Answer

        /** yt-dlp's answer, for videos the direct way can't get. */
        class Ready(val file: File, val problem: String) : Answer
        class Failed(val problem: String) : Answer
        object NotAsked : Answer
    }

    // The addresses stop working after about 6 hours
    private const val GOOD_FOR_MS = 2L * 60L * 60L * 1000L

    private val worker = Executors.newFixedThreadPool(2) { Thread(it, "lookup").apply { isDaemon = true } }
    private val asked = ConcurrentHashMap<String, Future<Answer>>()

    private val Answer.isFresh: Boolean
        get() = when (this) {
            is Answer.Direct -> found.isFresh
            is Answer.Ready -> file.length() > 0 && System.currentTimeMillis() - file.lastModified() < GOOD_FOR_MS
            else -> false
        }

    fun prefetch(app: Application, url: String) {
        val id = YouTubeUrls.videoId(url) ?: return
        val known = asked[id]
        if (known != null && (!known.isDone || resultOf(known)?.isFresh == true)) return
        asked[id] = worker.submit<Answer> { ask(app, id) }
    }

    private fun resultOf(future: Future<Answer>): Answer? = try {
        future.get()
    } catch (_: ExecutionException) {
        null
    }

    /** Waits for a lookup that is still running, which is quicker than starting over. */
    fun answer(id: String, giveUp: () -> Boolean): Answer {
        val running = asked[id] ?: return Answer.NotAsked
        while (!giveUp()) {
            try {
                val answer = running.get(100, TimeUnit.MILLISECONDS)
                if (answer is Answer.Failed) {
                    asked.remove(id)
                    return answer
                }
                return if (answer.isFresh) answer else Answer.NotAsked
            } catch (_: TimeoutException) {
                // Still asking
            } catch (_: ExecutionException) {
                break
            }
        }
        return Answer.NotAsked
    }

    fun forget(id: String) {
        asked.remove(id)
    }

    private fun ask(app: Application, id: String): Answer {
        val problem = try {
            return Answer.Direct(DirectDownload.find(app, id))
        } catch (e: Exception) {
            Log.w("VideoLookup", "The direct way failed: $e")
            e.message.orEmpty()
        }
        // The last one is slow, which is all the more reason to begin before it's asked for
        val file = File(File(app.cacheDir, "lookup"), "$id.json")
        // When YouTube holds back this network, FAST would only repeat the same question
        val ways = if (DownloadErrors.isNetworkLimit(problem)) listOf(DownloadService.FULL_ARGS)
        else listOf(DownloadService.FAST_ARGS, DownloadService.FULL_ARGS)
        val answered = FreeTubeApp.ensureYtDlInitialized(app) && ways.any { askEngine(app, id, file, it) }
        return if (answered) Answer.Ready(file, problem) else Answer.Failed(problem)
    }

    private fun askEngine(app: Application, id: String, file: File, way: String): Boolean {
        val request = YoutubeDLRequest(YouTubeUrls.watch(id)).apply {
            addOption("--dump-single-json")
            addOption("--no-playlist")
            addOption("--no-warnings")
            DownloadService.dontLinger(this, slowWay = way == DownloadService.FULL_ARGS)
            addOption("--extractor-args", way)
        }
        return try {
            val started = System.currentTimeMillis()
            val json = FreeTubeApp.whileEngineInUse { EngineRunner.run(app, request, "lookup $id") }
            if (!json.trimStart().startsWith("{")) return false
            file.parentFile?.mkdirs()
            file.parentFile?.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > GOOD_FOR_MS }
                ?.forEach { it.delete() }
            file.writeText(json)
            Log.i("VideoLookup", "Engine's answer after ${System.currentTimeMillis() - started} ms, $way")
            // The download itself needs a process too
            EngineRunner.standBy(app)
            true
        } catch (e: Exception) {
            Log.w("VideoLookup", "Lookup failed: $e")
            false
        }
    }
}
