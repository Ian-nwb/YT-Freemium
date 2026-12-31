package com.freetube.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DownloadService : Service() {

    companion object {
        const val ACTION_DOWNLOAD = "com.freetube.app.ACTION_DOWNLOAD"
        const val ACTION_RESUME = "com.freetube.app.ACTION_RESUME_DOWNLOADS"
        const val ACTION_CANCEL = "com.freetube.app.ACTION_CANCEL_DOWNLOAD"
        const val ACTION_UPDATE_YTDLP = "com.freetube.app.ACTION_UPDATE_YTDLP"

        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_FORMAT = "extra_format"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_IS_PLAYLIST = "extra_is_playlist"

        const val FORMAT_MP3 = "mp3"
        const val FORMAT_M4A = "m4a"
        const val FORMAT_MP4 = "mp4"

        /** Inside Music and Movies. Files from before 2.4.1 are in Download/FreeTube. */
        const val FOLDER = "YT Freemium"

        private const val PROGRESS_NOTIFICATION_ID = 2001
        private const val FAILURE_NOTIFICATION_ID = 2002
        private var resultNotificationSeq = 2100
        private val ID_SUFFIX = Regex("""\s*\[([A-Za-z0-9_-]{11})]$""")
        private const val NOTIFY_EVERY_MS = 700L
        private const val MAX_AT_ONCE = 3
        private val AUDIO_SOURCES = setOf("m4a", "webm", "opus", "ogg", "mp4", "mp3")
        private const val FRESH_ADDRESSES = 3
        private const val MIX_SIZE = 50
        private const val REFUSALS_IN_A_ROW = 3

        /**
         * visionos: how YouTube answers quickest. "dashy" splits a file into 10 MB parts, which can
         * arrive side by side. The skipped lists are only needed for live streams and subtitles.
         */
        const val FAST_ARGS = "youtube:player_client=visionos;formats=dashy;skip=hls,dash,translated_subs"

        /** Only what a download needs: no web page, lists or second opinion. The puzzle remains. */
        const val TV_ARGS = "youtube:player_client=tv_samsung;player_skip=webpage,initial_data;formats=dashy;skip=hls,dash,translated_subs"

        /** The slow way of [Route.FULL], also with files split into parts. */
        const val FULL_ARGS = "youtube:formats=dashy;skip=translated_subs"

        /**
         * On its own, yt-dlp asks YouTube four times with long waits before it gives up. With another
         * way still to try, moving on is quicker.
         */
        fun dontLinger(request: YoutubeDLRequest, slowWay: Boolean) {
            request.addOption("--socket-timeout", if (slowWay) "20" else "8")
            request.addOption("--extractor-retries", if (slowWay) "2" else "0")
        }

        /** Set while the service runs, so opening the app doesn't start what is already going on. */
        @Volatile
        private var running = false

        /** Goes on with downloads that stopped because the phone closed the app. */
        fun resumeInterrupted(context: Context) {
            if (running || DownloadTasks.active.isEmpty()) return
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, DownloadService::class.java).setAction(ACTION_RESUME)
                )
            } catch (e: IllegalStateException) {
                Log.w("DownloadService", "Could not resume now", e)
            }
        }

        @Volatile
        var statusListener: ((message: String) -> Unit)? = null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(MAX_AT_ONCE)
    private lateinit var notificationManager: NotificationManager
    private var isForegroundStarted = false

    // Both are only touched on the main thread
    private var activeCount = 0
    private var lastStartId = 0
    private val launched = mutableSetOf<String>()

    /** Downloads the user stopped, so their errors are not reported as failures. */
    private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Why a download had to take the slow way. */
    private val slowBecause = ConcurrentHashMap<String, String>()

    /** When YouTube's answer was there and the file itself started coming in. */
    private val foundAt = ConcurrentHashMap<String, Long>()
    private val fetchedAt = ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        running = true
        notificationManager = getSystemService(NotificationManager::class.java)
        serviceScope.launch(Dispatchers.Main) {
            // Many downloads can report at once; the notification only needs a steady summary
            while (true) {
                delay(NOTIFY_EVERY_MS)
                if (isForegroundStarted && DownloadTasks.active.isNotEmpty()) {
                    notificationManager.notify(PROGRESS_NOTIFICATION_ID, buildSummary())
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                val one = intent.getStringExtra(EXTRA_TASK_ID)
                if (one != null) cancel(one) else DownloadTasks.active.forEach { cancel(it.id) }
                if (activeCount == 0) stopSelf(startId)
            }
            ACTION_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
                // A retry replaces the failed attempt, so its error shouldn't stay in the notifications
                intent.getStringExtra(EXTRA_TASK_ID)?.let { clearFailure(it) }
                val task = DownloadTask(
                    id = UUID.randomUUID().toString(),
                    url = url,
                    title = intent.getStringExtra(EXTRA_TITLE) ?: "YouTube",
                    format = intent.getStringExtra(EXTRA_FORMAT) ?: FORMAT_MP4,
                    quality = intent.getStringExtra(EXTRA_QUALITY) ?: "720",
                    isPlaylist = intent.getBooleanExtra(EXTRA_IS_PLAYLIST, false)
                )
                DownloadTasks.add(task)
                ensureForeground(buildSummary())
                launchWaiting()
            }
            // No intent means Android restarted the service after the app was closed
            ACTION_RESUME, null -> resume(startId)
            ACTION_UPDATE_YTDLP -> {
                ensureForeground(progressNotification("Updating the download engine", "", -1))
                activeCount++
                serviceScope.launch {
                    try {
                        val status = FreeTubeApp.ensureYtDlUpdated(application, force = true)
                        val msg = when (status) {
                            DownloadEngine.Update.DONE -> "Download engine updated"
                            DownloadEngine.Update.ALREADY_CURRENT -> "Download engine is already up to date"
                            null -> "Update failed — check internet connection"
                        }
                        notifyResult("YT Freemium", msg)
                        statusListener?.invoke(msg)
                    } catch (e: Exception) {
                        Log.e("DownloadService", "Update failed", e)
                        val msg = "Update failed: ${e.message}"
                        notifyResult("Update failed", e.message ?: "Unknown error")
                        statusListener?.invoke(msg)
                    } finally {
                        finishOneJob()
                    }
                }
            }
        }
        return if (activeCount > 0) START_STICKY else START_NOT_STICKY
    }

    private fun resume(startId: Int) {
        try {
            ensureForeground(buildSummary())
        } catch (e: IllegalStateException) {
            // Android doesn't always allow this from the background. Opening the app continues them.
            Log.w("DownloadService", "Not allowed to resume in the background", e)
            if (DownloadTasks.active.isNotEmpty()) {
                notifyResult("Downloads paused", "Your phone closed the app. Tap to continue.")
            }
            stopSelf(startId)
            return
        }
        launchWaiting()
        if (activeCount == 0) {
            isForegroundStarted = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private fun launchWaiting() {
        DownloadTasks.active.filter { launched.add(it.id) }.forEach { task ->
            activeCount++
            serviceScope.launch {
                try {
                    slots.withPermit { if (task.id !in cancelled) runDownload(task) }
                } finally {
                    Ffmpeg.forget(task.id)
                    if (cancelled.remove(task.id)) DownloadTasks.remove(task.id)
                    finishOneJob()
                }
            }
        }
    }

    private fun cancel(id: String) {
        val task = DownloadTasks.find(id) ?: return
        if (task.state == DownloadTask.State.FAILED) {
            DownloadTasks.remove(id)
            clearFailure(id)
            return
        }
        cancelled.add(id)
        // Gone from the page right away; the process may need a moment to stop
        DownloadTasks.remove(id)
        serviceScope.launch {
            Ffmpeg.stop(id)
            EngineRunner.stop(id)
        }
    }

    private fun finishOneJob() {
        serviceScope.launch(Dispatchers.Main) {
            activeCount = (activeCount - 1).coerceAtLeast(0)
            if (activeCount == 0) {
                isForegroundStarted = false
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                // With the id, a download queued at this very moment keeps the service alive
                stopSelf(lastStartId)
            }
        }
    }

    /** Android 15 limits this service type to 6 hours a day and crashes apps that ignore the call. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadTasks.active.forEach { cancel(it.id) }
        notifyResult("Downloads stopped", "Android's daily background limit was reached")
        stopSelf()
    }

    /** yt-dlp's ways to ask YouTube. FULL has to solve a puzzle, but covers videos FAST can't get. */
    private enum class Route { FAST, FULL }

    /** One video of a download. Playlists have many, each with its own folder. */
    private class Item(val url: String, val id: String?, val folder: File, val namePrefix: String = "")

    /** With [lookup], YouTube has been asked already and only the files themselves are left to fetch. */
    private fun buildRequest(job: DownloadTask, item: Item, route: Route, lookup: File?): YoutubeDLRequest {
        val request = if (lookup == null) YoutubeDLRequest(item.url) else YoutubeDLRequest(emptyList())
        return request.apply {
            if (lookup != null) addOption("--load-info-json", lookup.absolutePath)
            addOption("--no-playlist")
            if (route == Route.FAST) addOption("--extractor-args", FAST_ARGS)
            // Fewer at once while a video plays, so the download doesn't take its bandwidth
            addOption("--concurrent-fragments", if (PlaybackService.isPlayingNow) "4" else "8")
            // Without this, a missing part would leave a hole in the file
            addOption("--abort-on-unavailable-fragments")
            addOption("--retries", "5")
            addOption("--fragment-retries", "3")
            dontLinger(this, slowWay = route == Route.FULL)
            addOption("--newline")
            addOption("--progress")
            addOption("--no-warnings")
            // Keeps Filipino, Japanese, emoji etc. in names, only dropping characters storage rejects
            addOption("--windows-filenames")
            addOption("-o", "${item.folder.absolutePath}/%(title).160B [%(id)s].%(ext)s")

            if (job.isAudio) {
                addOption("-f", "bestaudio[ext=m4a]/bestaudio" + if (route == Route.FULL) "/best" else "")
                // The app finishes the file itself, which makes yt-dlp's own repairs a waste of time
                addOption("--fixup", "never")
                addCommands(
                    listOf(
                        "--print-to-file",
                        "after_move:%(.{title,artist,uploader})j",
                        "${item.folder.absolutePath}/%(id)s.meta"
                    )
                )
            } else {
                // H.264 plays on every phone. YouTube's VP9 and AV1 versions, the only ones above
                // 1080p, stay as a fallback because older phones can't decode them.
                val limit = job.maxHeight?.let { "[height<=$it]" }.orEmpty()
                val formatSpec = "bestvideo$limit[vcodec^=avc1]+bestaudio[ext=m4a]/" +
                    "bestvideo$limit[ext=mp4]+bestaudio[ext=m4a]/" +
                    "bestvideo$limit+bestaudio" +
                    // Ready-made files are often only 360p, so try the full set before settling for one
                    if (route == Route.FULL) "/best$limit/best" else ""
                addOption("-f", formatSpec)
                addOption("--merge-output-format", "mp4")
            }
        }
    }

    private fun executeDownload(job: DownloadTask, item: Item, route: Route, lookup: File?) {
        val progress = DownloadProgress(hasSeparateAudio = !job.isAudio)
        report(job, 0, if (route == Route.FULL) "Trying another way" else "Finding the video")
        FreeTubeApp.whileEngineInUse {
            if (job.id in cancelled) throw InterruptedException()
            EngineRunner.run(application, buildRequest(job, item, route, lookup), job.id) { line ->
                if (line.startsWith("[download] Destination")) {
                    foundAt.putIfAbsent(job.id, SystemClock.elapsedRealtime())
                }
                progress.read(line)?.let { report(job, it.percent, it.detail) }
            }
        }
    }

    /** Which video of a playlist is being worked on: its number and how many there are. */
    private val position = ConcurrentHashMap<String, Pair<Int, Int>>()

    private fun report(job: DownloadTask, percent: Int, detail: String) {
        val (number, count) = position[job.id] ?: (1 to 1)
        DownloadTasks.change(job.id) {
            it.copy(
                state = DownloadTask.State.RUNNING,
                percent = if (count > 1) ((number - 1) * 100 + percent.coerceAtLeast(0)) / count else percent,
                detail = if (count > 1) "$number of $count • $detail" else detail
            )
        }
    }

    private fun prepareEngine(job: DownloadTask) {
        if (!FreeTubeApp.ensureYtDlInitialized(application)) {
            throw IllegalStateException(FreeTubeApp.ytDlInitError ?: "The download engine failed to start")
        }
        // Only for builds without an engine of their own, which start with a very old one
        if (DownloadEngine.installedVersion(application) == null) {
            report(job, -1, "Updating the download engine (first time only)")
            FreeTubeApp.ensureYtDlUpdated(application, force = false)
        }
    }

    /** Leaves the finished file in the item's folder. */
    private fun download(job: DownloadTask, item: Item) {
        report(job, 0, "Finding the video")
        val id = item.id ?: return downloadWithEngine(job, item, null, false)
        // YouTube now and then refuses the file it has just pointed to. New addresses usually help, and
        // the parts that did arrive are kept.
        repeat(FRESH_ADDRESSES) {
            VideoLookup.prefetch(application, YouTubeUrls.watch(id))
            when (val answer = VideoLookup.answer(id, onStage = { report(job, 0, it) }) { job.id in cancelled }) {
                is VideoLookup.Answer.Direct -> {
                    answer.problem?.let { slowBecause[job.id] = DownloadErrors.explain(it) }
                    try {
                        return downloadDirectly(job, item, answer.found)
                    } catch (e: Exception) {
                        if (job.id in cancelled) throw e
                        Log.w("DownloadService", "Direct way failed", e)
                        slowBecause[job.id] = DownloadErrors.explain(e.message)
                        VideoLookup.forget(id)
                        if (e !is DirectDownload.RefusedException) return downloadWithEngine(job, item, null, false)
                    }
                }
                is VideoLookup.Answer.Ready -> {
                    slowBecause[job.id] = DownloadErrors.explain(answer.problem)
                    return downloadWithEngine(job, item, answer.file, false)
                }
                is VideoLookup.Answer.Failed -> {
                    if (DownloadErrors.isNetworkLimit(answer.problem)) throw IOException(answer.problem)
                    slowBecause[job.id] = DownloadErrors.explain(answer.problem)
                    return downloadWithEngine(job, item, null, true)
                }
                VideoLookup.Answer.NotAsked -> if (job.id in cancelled) throw InterruptedException()
            }
        }
        downloadWithEngine(job, item, null, false)
    }

    private fun downloadDirectly(job: DownloadTask, item: Item, found: DirectDownload.Found) {
        val files = mutableListOf(found.audio to File(item.folder, "audio.part"))
        if (!job.isAudio) {
            val video = found.video(job.maxHeight) ?: throw IOException("This quality isn't available directly")
            files += video to File(item.folder, "video.part")
        }
        waitForYouTube(job, found.availableAt)
        foundAt.putIfAbsent(job.id, SystemClock.elapsedRealtime())
        report(job, 0, "Downloading")
        DirectDownload.fetch(files, { job.id in cancelled }) { done, total, perSecond ->
            val left = if (perSecond > 0) (total - done) / perSecond else 0
            val speed = String.format(Locale.US, "%.1f MB/s", perSecond / 1_000_000.0)
            report(job, (done * 98 / total).toInt(), "Downloading • $speed" + if (left > 0) " • ${formatTime(left)} left" else "")
        }
        fetchedAt[job.id] = SystemClock.elapsedRealtime()
        finish(job, item, found)
    }

    private fun formatTime(seconds: Long) = if (seconds < 60) "${seconds}s" else "${(seconds + 59) / 60}m"

    private fun waitForYouTube(job: DownloadTask, until: Long) {
        while (true) {
            val left = until - SystemClock.elapsedRealtime()
            if (left <= 0) return
            if (job.id in cancelled) throw InterruptedException()
            report(job, 0, "YouTube asks to wait ${(left + 999) / 1000}s")
            Thread.sleep(left.coerceAtMost(250))
        }
    }

    private fun finish(job: DownloadTask, item: Item, found: DirectDownload.Found) {
        report(job, 99, "Finishing")
        FreeTubeApp.ensureFfmpeg(application)
        val audio = File(item.folder, "audio.part")
        val video = File(item.folder, "video.part")
        // For a playlist, the task carries the playlist's title
        val title = found.title.ifBlank { if (job.isPlaylist) found.id else job.title }
        val name = "${DirectDownload.fileName(title)} [${found.id}]"
        when (job.format) {
            FORMAT_MP3 -> Mp3Encoder.encode(
                this, job.id, audio, File(item.folder, "$name.mp3"), found.seconds, title, found.author
            )
            FORMAT_M4A -> packM4a(job, audio, File(item.folder, "$name.m4a"), title, found.author)
            else -> {
                val joined = File(item.folder, "joined.part")
                Ffmpeg.run(
                    this, job.id,
                    listOf(
                        "-i", video.absolutePath, "-i", audio.absolutePath, "-map", "0:v", "-map", "1:a",
                        "-c", "copy", "-metadata", "title=$title", "-f", "mp4", joined.absolutePath
                    )
                )
                if (!joined.renameTo(File(item.folder, "$name.mp4"))) throw IOException("Could not finish the video")
            }
        }
        item.folder.listFiles { f -> f.name.startsWith("audio.part") || f.name.startsWith("video.part") }?.forEach { it.delete() }
    }

    /** YouTube's own sound, only repacked: its streaming layout isn't understood by every player. */
    private fun packM4a(job: DownloadTask, source: File, target: File, title: String?, artist: String?) {
        fun pack(vararg codec: String) {
            val packed = File(target.path + ".part")
            Ffmpeg.run(
                this, job.id,
                buildList {
                    addAll(listOf("-i", source.absolutePath, "-map", "0:a", "-map_metadata", "-1"))
                    addAll(codec)
                    title?.let { addAll(listOf("-metadata", "title=$it")) }
                    artist?.let { addAll(listOf("-metadata", "artist=$it")) }
                    addAll(listOf("-movflags", "+faststart", "-f", "ipod", packed.absolutePath))
                }
            )
            if (!packed.renameTo(target)) throw IOException("Could not finish the M4A")
        }
        try {
            pack("-c", "copy")
        } catch (e: IOException) {
            // Some videos only come with Opus sound, which doesn't fit in an M4A
            Log.w("DownloadService", "Needs converting", e)
            pack("-c:a", "aac", "-b:a", "160k")
        }
    }

    private fun downloadWithEngine(job: DownloadTask, item: Item, lookup: File?, lookupFailed: Boolean) {
        report(job, 0, "Finding the video")
        prepareEngine(job)
        // yt-dlp joins video and sound itself, so it needs the converter from the start
        if (!job.isAudio) FreeTubeApp.ensureFfmpeg(application)
        if (lookup != null) {
            if (attempt(job, item, Route.FAST, lookup) == null) return
            item.id?.let { VideoLookup.forget(it) }
        }
        // When the lookup got no answer at all, that has been tried already
        if (!lookupFailed && attempt(job, item, Route.FAST) == null) return
        val error = attempt(job, item, Route.FULL) ?: return
        // The update waits for the other downloads, so skip it when one was just done or can't help
        if (!DownloadErrors.isNetworkLimit(error.message) && !FreeTubeApp.updatedRecently(application)) {
            report(job, -1, "Updating the download engine")
            if (FreeTubeApp.ensureYtDlUpdated(application, force = true) == DownloadEngine.Update.DONE) {
                attempt(job, item, Route.FULL)?.let { throw it }
                return
            }
        }
        throw error
    }

    /** Null when it worked. Throws right away when no other attempt could work either. */
    private fun attempt(job: DownloadTask, item: Item, route: Route, lookup: File? = null): Exception? = try {
        executeDownload(job, item, route, lookup)
        fetchedAt[job.id] = SystemClock.elapsedRealtime()
        convertEngineFile(job, item)
        null
    } catch (e: Exception) {
        when {
            job.id in cancelled -> throw e
            DownloadErrors.isPermanent(e.message) -> throw e
            else -> {
                Log.w("DownloadService", "$route attempt failed", e)
                item.folder.listFiles()?.forEach { it.deleteRecursively() }
                e
            }
        }
    }

    private fun convertEngineFile(job: DownloadTask, item: Item) {
        if (!job.isAudio) return
        val source = item.folder.listFiles()?.firstOrNull { it.extension.lowercase() in AUDIO_SOURCES && it.length() > 0 }
            ?: throw IOException("No output file produced")
        report(job, 99, "Converting")
        FreeTubeApp.ensureFfmpeg(application)
        val info = try {
            JSONObject(item.folder.listFiles()!!.first { it.extension == "meta" }.readLines().last())
        } catch (_: Exception) {
            JSONObject()
        }
        fun text(key: String) = if (info.isNull(key)) null else info.optString(key).takeIf { it.isNotBlank() }
        val artist = text("artist") ?: text("uploader")
        val raw = File(item.folder, "audio.part")
        if (!source.renameTo(raw)) throw IOException("Could not prepare the sound")
        val target = File(item.folder, "${source.nameWithoutExtension}.${job.format}")
        if (job.format == FORMAT_MP3) Mp3Encoder.encode(this, job.id, raw, target, lengthOf(raw), text("title"), artist)
        else packM4a(job, raw, target, text("title"), artist)
        raw.delete()
    }

    private fun finishedFile(job: DownloadTask, item: Item): File? =
        item.folder.listFiles()?.firstOrNull { it.isFile && it.extension.equals(job.format, ignoreCase = true) && it.length() > 0 }

    private fun lengthOf(file: File): Double {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } catch (_: Exception) {
            0.0 // Converted in one piece then
        } finally {
            reader.release()
        }
    }

    /** Returns the name it was saved under. */
    private fun process(job: DownloadTask, item: Item): String {
        item.folder.mkdirs()
        // Can be there already when the app was closed just before saving
        if (finishedFile(job, item) == null) download(job, item)
        val file = finishedFile(job, item) ?: throw IOException("No output file produced")
        report(job, 99, "Saving")
        // The id is only in the temporary name
        val name = file.nameWithoutExtension.replace(ID_SUFFIX, "").ifBlank { item.id ?: "video" }
        val saved = save(file, "${item.namePrefix}$name.${job.format}", job.format)
        val id = item.id ?: ID_SUFFIX.find(file.nameWithoutExtension)?.groupValues?.get(1)
        // The picture is an extra, so nobody has to wait for it
        if (id != null) serviceScope.launch { Thumbnails.save(this@DownloadService, id, saved) }
        item.folder.deleteRecursively()
        return saved
    }

    private fun runDownload(job: DownloadTask) {
        val tempDir = DownloadTasks.folder(this, job.id).apply { mkdirs() }
        val started = SystemClock.elapsedRealtime()
        report(job, -1, "Preparing")
        try {
            val summary = if (job.isPlaylist) runPlaylist(job, tempDir) else {
                val saved = process(job, Item(job.url, YouTubeUrls.videoId(job.url), File(tempDir, "one")))
                "$saved is in ${folderFor(job.format)}"
            }
            DownloadTasks.remove(job.id)
            val times = if (job.isPlaylist) null else timesOf(job, started)
            Log.i("DownloadService", "${job.label}: $times")
            notifyResult("${job.label} saved", summary, times)
            statusListener?.invoke("Saved: $summary")
        } catch (e: Exception) {
            if (job.id in cancelled) return
            Log.e("DownloadService", "Download error", e)
            fail(job, DownloadErrors.explain(e.message))
        } finally {
            foundAt.remove(job.id)
            fetchedAt.remove(job.id)
            slowBecause.remove(job.id)
            position.remove(job.id)
            tempDir.deleteRecursively()
        }
    }

    /** Shown when the notification is expanded, to tell a slow network from a slow phone. */
    private fun timesOf(job: DownloadTask, started: Long): String {
        val end = SystemClock.elapsedRealtime()
        val found = foundAt[job.id] ?: started
        val fetched = fetchedAt[job.id] ?: end
        fun seconds(from: Long, to: Long) = String.format(Locale.US, "%.1fs", (to - from) / 1000.0)
        return "Finding it took ${seconds(started, found)}, downloading ${seconds(found, fetched)}, " +
            "finishing ${seconds(fetched, end)}" + (slowBecause[job.id]?.let { ". It took the longer way: $it" } ?: "")
    }

    /** Every video is saved as soon as it is done, and one that fails doesn't stop the others. */
    private fun runPlaylist(job: DownloadTask, tempDir: File): String {
        val list = File(tempDir, "list.json")
        if (list.length() == 0L) {
            report(job, -1, "Reading the playlist")
            prepareEngine(job)
            val request = YoutubeDLRequest(job.url).apply {
                addOption("--flat-playlist")
                // YouTube's own mixes never end
                if (Uri.parse(job.url).getQueryParameter("list").orEmpty().startsWith("RD")) {
                    addOption("--playlist-end", "$MIX_SIZE")
                }
                addOption("--yes-playlist")
                addOption("--dump-single-json")
                addOption("--no-warnings")
                dontLinger(this, slowWay = true)
            }
            val json = FreeTubeApp.whileEngineInUse {
                if (job.id in cancelled) throw InterruptedException()
                EngineRunner.run(application, request, job.id)
            }
            list.writeText(json)
        }
        val entries = JSONObject(list.readText()).optJSONArray("entries")
        val ids = (0 until (entries?.length() ?: 0)).mapNotNull { entries?.optJSONObject(it)?.optString("id") }
            .filter { it.length == 11 }
        if (ids.isEmpty()) throw IOException("This playlist has no videos that can be downloaded.")

        val savedList = File(tempDir, "saved.txt")
        val saved = (if (savedList.exists()) savedList.readLines() else emptyList()).toMutableList()
        var lastError: Exception? = null
        var refusals = 0
        for ((i, id) in ids.withIndex()) {
            val number = "%03d".format(i + 1)
            if (number in saved) continue
            if (job.id in cancelled) throw InterruptedException()
            position[job.id] = (i + 1) to ids.size
            // Asking about the next one meanwhile, so it can begin right away
            ids.getOrNull(i + 1)?.let { VideoLookup.prefetch(application, YouTubeUrls.watch(it)) }
            try {
                process(job, Item(YouTubeUrls.watch(id), id, File(tempDir, number), namePrefix = "$number - "))
                saved += number
                refusals = 0
                savedList.appendText("$number\n")
            } catch (e: Exception) {
                if (job.id in cancelled) throw e
                Log.w("DownloadService", "Skipping $id", e)
                lastError = e
                // YouTube is holding back this network, and asking on and on only makes that last longer
                refusals = if (DownloadErrors.isNetworkLimit(e.message)) refusals + 1 else 0
                if (refusals == REFUSALS_IN_A_ROW) break
            }
        }
        if (saved.isEmpty()) throw lastError ?: IOException("Nothing could be downloaded")
        val missing = ids.size - saved.size
        return "${saved.size} of ${ids.size} files are in ${folderFor(job.format)}" +
            if (missing > 0) ". The rest failed: ${DownloadErrors.explain(lastError?.message)}" else ""
    }

    /** Failed downloads stay on the page so they can be retried. */
    private fun fail(job: DownloadTask, reason: String) {
        DownloadTasks.change(job.id) {
            it.copy(state = DownloadTask.State.FAILED, percent = -1, detail = reason)
        }
        notificationManager.notify(
            job.id,
            FAILURE_NOTIFICATION_ID,
            resultNotification("Couldn't download ${job.title}", reason)
        )
        statusListener?.invoke("Download failed: $reason")
    }

    private fun clearFailure(taskId: String) = notificationManager.cancel(taskId, FAILURE_NOTIFICATION_ID)

    // The standard folders, which music players, galleries and every file manager look in
    private fun folderFor(ext: String): String {
        val base = if (ext == FORMAT_MP4) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        return "$base/$FOLDER"
    }

    private fun save(sourceFile: File, cleanName: String, ext: String): String {
        val mimeType = when (ext) {
            FORMAT_MP3 -> "audio/mpeg"
            FORMAT_M4A -> "audio/mp4"
            else -> "video/mp4"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folderFor(ext))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val collection = if (ext == FORMAT_MP4) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out, 1 shl 20) }
                } ?: throw IllegalStateException("Could not open output stream")
            } catch (e: Exception) {
                // Don't leave a half-written hidden file behind when storage is full
                resolver.delete(uri, null, null)
                throw e
            }

            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // Android renames duplicates, e.g. "Song (1).mp3"
            return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: cleanName
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = File(Environment.getExternalStorageDirectory(), folderFor(ext)).apply { mkdirs() }
            val destFile = File(downloadsDir, cleanName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
            return destFile.name
        }
    }

    private fun ensureForeground(notification: Notification) {
        if (isForegroundStarted) {
            notificationManager.notify(PROGRESS_NOTIFICATION_ID, notification)
            return
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, PROGRESS_NOTIFICATION_ID, notification, type)
        isForegroundStarted = true
    }

    private fun buildSummary(): Notification {
        val active = DownloadTasks.active
        val single = active.singleOrNull()
        if (single != null) {
            val percent = if (single.percent >= 0) "${single.percent}% • " else ""
            return progressNotification(single.title, percent + single.detail, single.percent)
        }
        val average = if (active.isEmpty()) -1 else active.sumOf { it.percent.coerceAtLeast(0) } / active.size
        val waiting = active.count { it.state == DownloadTask.State.QUEUED }
        val detail = "$average% overall" + if (waiting > 0) " • $waiting waiting" else ""
        return progressNotification("Downloading ${active.size} items", detail, average)
    }

    private fun progressNotification(title: String, text: String, percent: Int): Notification =
        NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openDownloads())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .addAction(
                R.drawable.ic_close,
                if (DownloadTasks.active.size > 1) "Cancel all" else "Cancel",
                PendingIntent.getService(
                    this,
                    0,
                    Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun openDownloads(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun notifyResult(title: String, message: String, extra: String? = null) =
        notificationManager.notify(resultNotificationSeq++, resultNotification(title, message, extra))

    private fun resultNotification(title: String, message: String, extra: String? = null): Notification =
        NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(message, extra).joinToString("\n")))
            .setContentIntent(openDownloads())
            .setAutoCancel(true)
            .build()

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        running = false
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
