package com.freetube.app

import android.app.NotificationManager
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

    @Volatile
    private var activeCount = 0

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        startQueueWorker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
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
                        notifyResult("FreeTube", msg)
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
        activeCount = (activeCount - 1).coerceAtLeast(0)
        if (activeCount == 0) {
            isForegroundStarted = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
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
            addOption("--restrict-filenames")
            addOption("-o", "${tempDir.absolutePath}/%(title).80s.%(ext)s")

            if (job.format == FORMAT_MP3) {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "0")
                addOption("--embed-metadata")
            } else {
                val formatSpec = when (job.quality) {
                    "480" -> "bestvideo[height<=480][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=480]+bestaudio/best[height<=480]/best"
                    "720" -> "bestvideo[height<=720][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=720]+bestaudio/best[height<=720]/best"
                    else -> "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best[ext=mp4]/best"
                }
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

        YoutubeDL.getInstance().execute(request, job.url) { progress, etaInSeconds, line ->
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

    private fun runDownload(job: DownloadJob) {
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
            try {
                executeDownload(job, tempDir, label)
            } catch (firstErr: Exception) {
                Log.w("DownloadService", "First attempt failed, updating yt-dlp and retrying", firstErr)
                tempDir.listFiles()?.forEach { it.deleteRecursively() }
                updateProgress("Updating download engine & retrying…", job.title, -1, force = true)
                val updated = FreeTubeApp.ensureYtDlUpdated(application, force = true)
                if (updated != null) {
                    executeDownload(job, tempDir, label)
                } else {
                    throw firstErr
                }
            }

            val targetExt = if (job.format == FORMAT_MP3) "mp3" else "mp4"
            val outputFiles = tempDir.listFiles()
                ?.filter { it.isFile && it.extension.equals(targetExt, ignoreCase = true) }
                .orEmpty()
                .ifEmpty { tempDir.listFiles()?.filter { it.isFile }.orEmpty() }

            if (outputFiles.isEmpty()) {
                throw IllegalStateException("No output file produced")
            }

            var savedCount = 0
            var lastSavedName = ""
            for (file in outputFiles) {
                lastSavedName = saveToDownloads(file, targetExt)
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
            Log.e("DownloadService", "Download error", e)
            val errMsg = cleanErrorMessage(e.message)
            notifyResult("$label download failed", errMsg)
            statusListener?.invoke("Download failed: $errMsg")
        } finally {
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

    private fun saveToDownloads(sourceFile: File, ext: String): String {
        val mimeType = if (ext == "mp3") "audio/mpeg" else "video/mp4"
        val cleanName = sourceFile.name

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

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("Could not open output stream")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return cleanName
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
