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
                ensureForeground("Updating download engine…", "FreeTube", -1)
                activeCount++
                serviceScope.launch {
                    try {
                        if (!FreeTubeApp.ensureYtDlInitialized(application)) {
                            notifyResult("Engine init failed", FreeTubeApp.ytDlInitError ?: "Error")
                        } else {
                            val status = YoutubeDL.getInstance()
                                .updateYoutubeDL(application, YoutubeDL.UpdateChannel._STABLE)
                            val msg = when (status) {
                                YoutubeDL.UpdateStatus.DONE -> "Download engine updated"
                                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Download engine is already up to date"
                                else -> "Update check finished"
                            }
                            notifyResult("FreeTube", msg)
                            statusListener?.invoke(msg)
                        }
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

    private fun runDownload(job: DownloadJob) {
        val label = if (job.isPlaylist) "${job.format.uppercase()} Playlist" else job.format.uppercase()
        updateProgress("Initializing $label engine…", job.title, -1)

        if (!FreeTubeApp.ensureYtDlInitialized(application)) {
            val err = FreeTubeApp.ytDlInitError ?: "Engine failed to initialize"
            notifyResult("Download failed", err)
            statusListener?.invoke("Download failed: $err")
            return
        }

        val tempDir = File(cacheDir, "dl_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val request = YoutubeDLRequest(job.url).apply {
                if (job.isPlaylist) {
                    addOption("--yes-playlist")
                    addOption("--ignore-errors")
                } else {
                    addOption("--no-playlist")
                }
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

            updateProgress("Downloading $label…", job.title, 0)

            YoutubeDL.getInstance().execute(request, job.url) { progress, _, line ->
                val pct = progress.toInt().coerceIn(0, 100)
                val statusText = when {
                    line.contains("[ExtractAudio]") || line.contains("[Merger]") ->
                        "Converting $label…"
                    pct in 1..99 -> "Downloading $label ($pct%)"
                    else -> "Downloading $label…"
                }
                updateProgress(statusText, job.title, if (pct in 1..99) pct else -1)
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
            val errMsg = (e.message ?: "Download failed").take(140)
            notifyResult("$label download failed", errMsg)
            statusListener?.invoke("Download failed: $errMsg")
        } finally {
            tempDir.deleteRecursively()
        }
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
        } else {
            notificationManager.notify(PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    private fun updateProgress(title: String, subtitle: String, progress: Int) {
        if (isForegroundStarted) {
            notificationManager.notify(
                PROGRESS_NOTIFICATION_ID,
                buildProgressNotification(title, subtitle, progress)
            )
        }
    }

    private fun buildProgressNotification(title: String, subtitle: String, progress: Int) =
        NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (progress in 0..100) setProgress(100, progress, false)
                else setProgress(0, 0, true)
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
