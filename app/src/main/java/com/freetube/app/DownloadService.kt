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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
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

        /**
         * visionos: how YouTube answers quickest. "dashy" splits a file into 10 MB parts, which can
         * arrive side by side. The skipped lists are only needed for live streams and subtitles.
         */
        const val FAST_ARGS = "youtube:player_client=visionos;formats=dashy;skip=hls,dash,translated_subs"

        /** The slow way of [Route.FULL], also with files split into parts. */
        const val FULL_ARGS = "youtube:formats=dashy;skip=translated_subs"

        /** Also leaves out the video's web page, which takes longer to load than the answer itself. */
        const val QUICK_ARGS = "$FAST_ARGS;player_skip=webpage,initial_data"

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
                    Mp3Encoder.forget(task.id)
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
            Mp3Encoder.stop(id)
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

    /**
     * Ways to ask YouTube for a video, quickest first. FULL has to solve a puzzle, which takes 10
     * seconds or more on a phone, but covers videos the others can't get.
     */
    private enum class Route { QUICK, FAST, FULL }

    /** With [lookup], YouTube has been asked already and only the files themselves are left to fetch. */
    private fun buildRequest(job: DownloadTask, tempDir: File, route: Route, lookup: File?): YoutubeDLRequest {
        val request = if (lookup == null) YoutubeDLRequest(job.url) else YoutubeDLRequest(emptyList())
        return request.apply {
            if (lookup != null) addOption("--load-info-json", lookup.absolutePath)
            if (job.isPlaylist) {
                addOption("--yes-playlist")
                addOption("--ignore-errors")
                // Lets the next attempt pick up only the videos this one missed
                addOption("--download-archive", File(tempDir, "done.txt").absolutePath)
            } else {
                addOption("--no-playlist")
            }
            when (route) {
                Route.QUICK -> addOption("--extractor-args", QUICK_ARGS)
                Route.FAST -> addOption("--extractor-args", FAST_ARGS)
                Route.FULL -> Unit
            }
            // Fewer at once while a video plays, so the download doesn't take its bandwidth
            addOption("--concurrent-fragments", if (PlaybackService.isPlayingNow) "2" else "8")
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
            val name = if (job.isPlaylist) "%(playlist_index)s - %(title).150B" else "%(title).160B"
            addOption("-o", "${tempDir.absolutePath}/$name [%(id)s].%(ext)s")

            if (job.format == FORMAT_MP3) {
                addOption("-f", "bestaudio[ext=m4a]/bestaudio" + if (route == Route.FULL) "/best" else "")
                // Mp3Encoder converts it, which makes yt-dlp's own repairs a waste of time
                addOption("--fixup", "never")
                addCommands(
                    listOf(
                        "--print-to-file",
                        "after_move:%(.{title,artist,uploader})j",
                        "${tempDir.absolutePath}/%(id)s.meta"
                    )
                )
            } else {
                // H.264 plays on every phone. YouTube's VP9 and AV1 versions, the only ones above
                // 1080p, stay as a fallback because older phones can't decode them.
                val limit = when (job.quality) {
                    "480" -> "[height<=480]"
                    "720" -> "[height<=720]"
                    else -> ""
                }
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

    private fun executeDownload(job: DownloadTask, tempDir: File, route: Route, lookup: File?) {
        val progress = DownloadProgress(hasSeparateAudio = job.format == FORMAT_MP4)
        report(job, 0, if (route != Route.FULL) "Finding the video" else "Trying another way")
        FreeTubeApp.whileEngineInUse {
            if (job.id in cancelled) throw InterruptedException()
            EngineRunner.run(application, buildRequest(job, tempDir, route, lookup), job.id) { line ->
                if (line.startsWith("[download] Destination")) {
                    foundAt.putIfAbsent(job.id, SystemClock.elapsedRealtime())
                }
                progress.read(line)?.let { report(job, it.percent, it.detail) }
            }
        }
    }

    private fun report(job: DownloadTask, percent: Int, detail: String) =
        DownloadTasks.change(job.id) {
            it.copy(state = DownloadTask.State.RUNNING, percent = percent, detail = detail)
        }

    private fun downloadWithRetry(job: DownloadTask, tempDir: File) {
        val answer = if (job.isPlaylist) VideoLookup.Answer.NotAsked else {
            report(job, 0, "Finding the video")
            VideoLookup.answer(application, job.url) { job.id in cancelled }
        }
        // yt-dlp joins video and sound itself, so it needs the converter from the start
        if (job.format == FORMAT_MP4) FreeTubeApp.ensureFfmpeg(application)
        if (answer is VideoLookup.Answer.Ready) {
            if (attempt(job, tempDir, Route.QUICK, answer.file) == null) return
            VideoLookup.forget(application, job.url)
        }
        // YouTube now and then refuses the file it has just pointed to. Asking again takes a second and
        // usually helps. When the lookup got no answer at all, that has been tried already.
        if (answer !is VideoLookup.Answer.Failed) {
            if (attempt(job, tempDir, Route.QUICK) == null) return
            val refused = attempt(job, tempDir, Route.FAST) ?: return
            slowBecause[job.id] = DownloadErrors.explain(refused.message)
        }
        val error = attempt(job, tempDir, Route.FULL) ?: return
        // The update waits for the other downloads, so skip it when one was just done or can't help
        if (!DownloadErrors.isNetworkLimit(error.message) && !FreeTubeApp.updatedRecently(application)) {
            report(job, -1, "Updating the download engine")
            if (FreeTubeApp.ensureYtDlUpdated(application, force = true) == DownloadEngine.Update.DONE) {
                attempt(job, tempDir, Route.FULL)?.let { throw it }
                return
            }
        }
        throw error
    }

    /** Null when it worked. Throws right away when no other attempt could work either. */
    private fun attempt(job: DownloadTask, tempDir: File, route: Route, lookup: File? = null): Exception? = try {
        executeDownload(job, tempDir, route, lookup)
        null
    } catch (e: Exception) {
        when {
            job.id in cancelled -> throw e
            // One private or deleted video fails the whole playlist run, but the rest did download
            job.isPlaylist && finishedFiles(job, tempDir).isNotEmpty() -> if (route == Route.FULL) null else e
            DownloadErrors.isPermanent(e.message) -> throw e
            else -> {
                Log.w("DownloadService", "$route attempt failed", e)
                tempDir.listFiles()?.forEach { it.deleteRecursively() }
                e
            }
        }
    }

    private fun finishedFiles(job: DownloadTask, dir: File): List<File> {
        val types = if (job.format == FORMAT_MP3) AUDIO_SOURCES else setOf("mp4")
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in types && it.length() > 0 }
            // After an interruption, a song can be there both converted and not
            ?.sortedByDescending { it.extension.equals("mp3", ignoreCase = true) }
            ?.distinctBy { it.nameWithoutExtension }
            ?.sortedBy { it.name }
            .orEmpty()
    }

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

    private fun convertToMp3(job: DownloadTask, source: File): File {
        if (source.extension.equals("mp3", ignoreCase = true)) return source
        val id = ID_SUFFIX.find(source.nameWithoutExtension)?.groupValues?.get(1)
        val info = try {
            JSONObject(File(source.parentFile, "$id.meta").readLines().last())
        } catch (_: Exception) {
            JSONObject()
        }
        fun text(key: String) = if (info.isNull(key)) null else info.optString(key).takeIf { it.isNotBlank() }

        val target = File(source.parentFile, "${source.nameWithoutExtension}.mp3")
        Mp3Encoder.encode(
            this, job.id, source, target,
            seconds = lengthOf(source),
            title = text("title"),
            artist = text("artist") ?: text("uploader")
        )
        source.delete()
        return target
    }

    private fun runDownload(job: DownloadTask) {
        val label = job.label
        val started = SystemClock.elapsedRealtime()
        report(job, -1, "Preparing")

        if (!FreeTubeApp.ensureYtDlInitialized(application)) {
            fail(job, FreeTubeApp.ytDlInitError ?: "The download engine failed to start")
            return
        }

        // Only for builds without an engine of their own, which start with a very old one
        if (DownloadEngine.installedVersion(application) == null) {
            report(job, -1, "Updating the download engine (first time only)")
            FreeTubeApp.ensureYtDlUpdated(application, force = false)
        }

        val tempDir = DownloadTasks.folder(this, job.id).apply { mkdirs() }
        // After an install the converter still has to be unpacked. That can happen meanwhile.
        val converter = serviceScope.async { FreeTubeApp.ensureFfmpeg(application) }
        try {
            downloadWithRetry(job, tempDir)
            val downloaded = SystemClock.elapsedRealtime()

            val targetExt = if (job.format == FORMAT_MP3) "mp3" else "mp4"
            var outputFiles = finishedFiles(job, tempDir)
            if (outputFiles.isEmpty()) {
                throw IllegalStateException("No output file produced")
            }
            if (job.format == FORMAT_MP3) {
                report(job, 99, "Converting")
                runBlocking { converter.await() }
                outputFiles = outputFiles.mapIndexed { i, file ->
                    val which = if (outputFiles.size > 1) "${i + 1} of ${outputFiles.size} • " else ""
                    report(job, 99, which + "Converting")
                    convertToMp3(job, file)
                }
            }
            val converted = SystemClock.elapsedRealtime()

            report(job, 99, "Saving")
            var savedCount = 0
            var lastSavedName = ""
            for (file in outputFiles) {
                // The id is only in the temporary name, to match each file with its thumbnail
                val videoId = ID_SUFFIX.find(file.nameWithoutExtension)?.groupValues?.get(1)
                val cleanName = file.nameWithoutExtension.replace(ID_SUFFIX, "").ifBlank { videoId ?: "video" }
                lastSavedName = saveToDownloads(file, "$cleanName.${file.extension}", targetExt)
                if (videoId != null) Thumbnails.save(this, videoId, lastSavedName)
                savedCount++
            }

            val summary = if (savedCount == 1) {
                "$lastSavedName is in ${folderFor(targetExt)}"
            } else {
                "$savedCount files are in ${folderFor(targetExt)}"
            }
            DownloadTasks.remove(job.id)
            // Shown when the notification is expanded, to tell a slow network from a slow phone
            val found = (foundAt[job.id] ?: started) - started
            val times = "Finding it took ${found / 1000}s, downloading ${(downloaded - started - found) / 1000}s" +
                if (job.format == FORMAT_MP3) ", converting ${(converted - downloaded) / 1000}s" else "" +
                    (slowBecause[job.id]?.let { ". It took the slow way: $it" } ?: "")
            Log.i("DownloadService", "$label: $times (converting ${converted - downloaded} ms)")
            notifyResult("$label saved", summary, times)
            statusListener?.invoke("Saved: $summary")
        } catch (e: Exception) {
            if (job.id in cancelled) return
            Log.e("DownloadService", "Download error", e)
            fail(job, DownloadErrors.explain(e.message))
        } finally {
            foundAt.remove(job.id)
            slowBecause.remove(job.id)
            tempDir.deleteRecursively()
        }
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
        val base = if (ext == "mp3") Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        return "$base/$FOLDER"
    }

    private fun saveToDownloads(sourceFile: File, cleanName: String, ext: String): String {
        val mimeType = if (ext == "mp3") "audio/mpeg" else "video/mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folderFor(ext))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val collection = if (ext == "mp3") MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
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
