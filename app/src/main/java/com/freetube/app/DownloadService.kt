package com.freetube.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlin.math.roundToInt

class DownloadService : Service() {

    companion object {
        const val ACTION_DOWNLOAD = "com.freetube.app.ACTION_DOWNLOAD"
        const val ACTION_CANCEL = "com.freetube.app.ACTION_CANCEL_DOWNLOAD"
        const val ACTION_UPDATE_YTDLP = "com.freetube.app.ACTION_UPDATE_YTDLP"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_FORMAT = "extra_format"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_IS_PLAYLIST = "extra_is_playlist"

        const val FORMAT_MP3 = "mp3"
        const val FORMAT_MP4 = "mp4"

        private const val PROGRESS_NOTIFICATION_ID = 2001
        private var resultNotificationSeq = 2100
        private val PERCENT_REGEX = Regex("""(\d+(?:\.\d+)?)%""")
        private val ID_SUFFIX = Regex("""\s*\[([A-Za-z0-9_-]{11})]$""")
        private const val NOTIFY_THROTTLE_MS = 400L

        @Volatile
        var statusListener: ((message: String) -> Unit)? = null
    }

    private data class DownloadJob(
        val url: String,
        val title: String,
        val format: String,
        val quality: String,
        val isPlaylist: Boolean
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<DownloadJob>(Channel.UNLIMITED)
    private lateinit var notificationManager: NotificationManager
    private var isForegroundStarted = false
    private var lastNotifyMs = 0L
    private var lastNotifiedPct = -2
    private var lastNotifiedTitle = ""

    // Both are only touched on the main thread
    private var activeCount = 0
    private var lastStartId = 0

    @Volatile
    private var currentProcessId: String? = null

    @Volatile
    private var cancelled = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        startQueueWorker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelled = true
                currentProcessId?.let { id ->
                    serviceScope.launch { YoutubeDL.getInstance().destroyProcessById(id) }
                }
                if (activeCount == 0) stopSelf(startId)
            }
            ACTION_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "YouTube"
                val format = intent.getStringExtra(EXTRA_FORMAT) ?: FORMAT_MP4
                val quality = intent.getStringExtra(EXTRA_QUALITY) ?: "720"
                val isPlaylist = intent.getBooleanExtra(EXTRA_IS_PLAYLIST, false)

                val kind = if (isPlaylist) "${format.uppercase()} playlist" else format.uppercase()
                ensureForeground("Preparing $kind download…", title, -1)
                activeCount++
                queue.trySend(DownloadJob(url, title, format, quality, isPlaylist))
            }
            ACTION_UPDATE_YTDLP -> {
                ensureForeground("Updating yt-dlp engine…", "Downloading latest extractor", -1)
                activeCount++
                serviceScope.launch {
                    try {
                        val status = FreeTubeApp.ensureYtDlUpdated(application, force = true)
                        val msg = when (status) {
                            YoutubeDL.UpdateStatus.DONE -> "Download engine updated"
                            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Download engine is already up to date"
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
        return START_NOT_STICKY
    }

    private fun startQueueWorker() {
        serviceScope.launch {
            for (job in queue) {
                runDownload(job)
                finishOneJob()
            }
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
        cancelled = true
        currentProcessId?.let { YoutubeDL.getInstance().destroyProcessById(it) }
        notifyResult("Downloads stopped", "Android's daily background limit was reached")
        stopSelf()
    }

    private fun buildRequest(job: DownloadJob, tempDir: File): YoutubeDLRequest {
        return YoutubeDLRequest(job.url).apply {
            if (job.isPlaylist) {
                addOption("--yes-playlist")
                addOption("--ignore-errors")
            } else {
                addOption("--no-playlist")
            }
            addOption("--newline")
            addOption("--progress")
            addOption("--no-warnings")
            // Keeps Filipino, Japanese, emoji etc. in names, only dropping characters storage rejects
            addOption("--windows-filenames")
            val name = if (job.isPlaylist) "%(playlist_index)s - %(title).150B" else "%(title).160B"
            addOption("-o", "${tempDir.absolutePath}/$name [%(id)s].%(ext)s")

            if (job.format == FORMAT_MP3) {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "0")
                addOption("--embed-metadata")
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
                    "bestvideo$limit+bestaudio/best$limit/best"
                addOption("-f", formatSpec)
                addOption("--merge-output-format", "mp4")
            }
        }
    }

    private fun executeDownload(job: DownloadJob, tempDir: File, label: String) {
        val request = buildRequest(job, tempDir)
        lastNotifiedPct = -2
        lastNotifiedTitle = ""
        updateProgress("Downloading $label • 0%", job.title, 0, force = true)

        val processId = UUID.randomUUID().toString()
        currentProcessId = processId
        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
            val parsedPct = when {
                progress in 0f..100f -> progress.roundToInt().coerceIn(0, 100)
                else -> PERCENT_REGEX.find(line)?.groupValues?.getOrNull(1)
                    ?.toFloatOrNull()?.roundToInt()?.coerceIn(0, 100) ?: -1
            }

            val isConverting = line.contains("[ExtractAudio]", ignoreCase = true) ||
                line.contains("[Merger]", ignoreCase = true) ||
                line.contains("[Fixup", ignoreCase = true) ||
                line.contains("[Metadata]", ignoreCase = true)

            if (isConverting) {
                updateProgress("Converting $label…", job.title, -1, force = true)
            } else if (parsedPct in 0..100) {
                val etaSuffix = if (etaInSeconds in 1..36000) " • ${etaInSeconds}s left" else ""
                updateProgress(
                    "Downloading $label • $parsedPct%$etaSuffix",
                    job.title,
                    parsedPct,
                    force = (parsedPct == 100)
                )
            }
        }
    }

    private fun downloadWithRetry(job: DownloadJob, tempDir: File, label: String) {
        try {
            executeDownload(job, tempDir, label)
        } catch (firstErr: Exception) {
            if (cancelled) throw firstErr
            // One private or deleted video fails the whole playlist run, but the rest did download
            if (job.isPlaylist && finishedFiles(job, tempDir).isNotEmpty()) return
            Log.w("DownloadService", "First attempt failed, updating yt-dlp and retrying", firstErr)
            tempDir.listFiles()?.forEach { it.deleteRecursively() }
            updateProgress("Updating download engine & retrying…", job.title, -1, force = true)
            FreeTubeApp.ensureYtDlUpdated(application, force = true) ?: throw firstErr
            executeDownload(job, tempDir, label)
        }
    }

    private fun finishedFiles(job: DownloadJob, dir: File): List<File> {
        val ext = if (job.format == FORMAT_MP3) "mp3" else "mp4"
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.equals(ext, ignoreCase = true) && it.length() > 0 }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    private fun runDownload(job: DownloadJob) {
        cancelled = false
        val label = if (job.isPlaylist) "${job.format.uppercase()} Playlist" else job.format.uppercase()
        updateProgress("Initializing $label engine…", job.title, -1, force = true)

        if (!FreeTubeApp.ensureYtDlInitialized(application)) {
            val err = FreeTubeApp.ytDlInitError ?: "Engine failed to initialize"
            notifyResult("Download failed", err)
            statusListener?.invoke("Download failed: $err")
            return
        }

        // First run: auto-update yt-dlp so we never hit YouTube's >90-day stale extractor error
        if (!FreeTubeApp.hasUpdatedYtDl(application)) {
            updateProgress("Updating download engine (first run)…", job.title, -1, force = true)
            FreeTubeApp.ensureYtDlUpdated(application, force = true)
        }

        val tempDir = File(cacheDir, "dl_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            downloadWithRetry(job, tempDir, label)

            val targetExt = if (job.format == FORMAT_MP3) "mp3" else "mp4"
            val outputFiles = finishedFiles(job, tempDir)
            if (outputFiles.isEmpty()) {
                throw IllegalStateException("No output file produced")
            }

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
                "Downloads/FreeTube/$lastSavedName"
            } else {
                "$savedCount files saved to Downloads/FreeTube/"
            }
            notifyResult("$label saved", summary)
            statusListener?.invoke("Saved: $summary")
        } catch (e: Exception) {
            if (cancelled) {
                statusListener?.invoke("Download cancelled")
                return
            }
            Log.e("DownloadService", "Download error", e)
            val errMsg = cleanErrorMessage(e.message)
            notifyResult("$label download failed", errMsg)
            statusListener?.invoke("Download failed: $errMsg")
        } finally {
            currentProcessId = null
            tempDir.deleteRecursively()
        }
    }

    private fun cleanErrorMessage(raw: String?): String {
        if (raw.isNullOrBlank()) return "Download failed"
        val errorLine = raw.lines()
            .firstOrNull { it.trim().startsWith("ERROR:", ignoreCase = true) }
            ?: raw.lines().lastOrNull { it.isNotBlank() && !it.trim().startsWith("WARNING:", ignoreCase = true) }
            ?: raw
        return errorLine.trim().take(160)
    }

    private fun saveToDownloads(sourceFile: File, cleanName: String, ext: String): String {
        val mimeType = if (ext == "mp3") "audio/mpeg" else "video/mp4"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, cleanName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/FreeTube")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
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
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // Android renames duplicates, e.g. "Song (1).mp3"
            return resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: cleanName
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "FreeTube"
            ).apply { mkdirs() }
            val destFile = File(downloadsDir, cleanName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(destFile.absolutePath), arrayOf(mimeType), null)
            return destFile.name
        }
    }

    private fun ensureForeground(title: String, subtitle: String, progress: Int) {
        val notification = buildProgressNotification(title, subtitle, progress)
        if (!isForegroundStarted) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, PROGRESS_NOTIFICATION_ID, notification, type)
            isForegroundStarted = true
            lastNotifyMs = SystemClock.elapsedRealtime()
            lastNotifiedPct = progress
            lastNotifiedTitle = title
        } else {
            notificationManager.notify(PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    private fun updateProgress(title: String, subtitle: String, progress: Int, force: Boolean = false) {
        if (!isForegroundStarted) return
        val now = SystemClock.elapsedRealtime()
        if (!force &&
            progress == lastNotifiedPct &&
            title == lastNotifiedTitle
        ) {
            return
        }
        if (!force && (now - lastNotifyMs) < NOTIFY_THROTTLE_MS) {
            return
        }
        lastNotifyMs = now
        lastNotifiedPct = progress
        lastNotifiedTitle = title
        notificationManager.notify(
            PROGRESS_NOTIFICATION_ID,
            buildProgressNotification(title, subtitle, progress)
        )
    }

    private fun buildProgressNotification(title: String, subtitle: String, progress: Int) =
        NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(
                R.drawable.ic_close,
                "Cancel",
                PendingIntent.getService(
                    this,
                    0,
                    Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .apply {
                if (progress in 0..100) {
                    setSubText("$progress%")
                    setProgress(100, progress, false)
                } else {
                    setProgress(0, 0, true)
                }
            }
            .build()

    private fun notifyResult(title: String, message: String) {
        val notification = NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(resultNotificationSeq++, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        queue.close()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
