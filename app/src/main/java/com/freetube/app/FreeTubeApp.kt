package com.freetube.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read

class FreeTubeApp : Application() {

    companion object {
        const val CHANNEL_PLAYBACK = "freetube_playback"
        const val CHANNEL_DOWNLOAD = "freetube_download"

        private const val PREFS_YTDL = "freetube_ytdl"
        private const val KEY_LAST_UPDATE_MS = "last_ytdl_update_ms"
        private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L

        @Volatile
        var isYtDlInitialized = false
            private set

        @Volatile
        var ytDlInitError: String? = null
            private set

        private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val initLock = Any()
        private val updateLock = Any()
        private val ffmpegLock = Any()

        // Downloads share the engine; replacing its files must wait until none is running
        private val engineLock = ReentrantReadWriteLock()

        fun <T> whileEngineInUse(block: () -> T): T = engineLock.read(block)

        fun updatedRecently(context: Context): Boolean {
            val last = context.getSharedPreferences(PREFS_YTDL, Context.MODE_PRIVATE).getLong(KEY_LAST_UPDATE_MS, 0L)
            return System.currentTimeMillis() - last < 30L * 60L * 1000L
        }

        fun ensureYtDlInitialized(app: Application): Boolean {
            if (isYtDlInitialized) return true
            synchronized(initLock) {
                if (isYtDlInitialized) return true
                return try {
                    DownloadEngine.prepare(app)
                    YoutubeDL.getInstance().init(app)
                    isYtDlInitialized = true
                    ytDlInitError = null
                    true
                } catch (e: Exception) {
                    Log.e("FreeTubeApp", "Failed to initialize YoutubeDL/FFmpeg", e)
                    ytDlInitError = e.message ?: "Initialization failed"
                    false
                }
            }
        }

        /** Gets the engine ready in the background, for when a download looks likely. */
        fun prepareForDownloads(app: Application) {
            backgroundScope.launch {
                try {
                    if (ensureYtDlInitialized(app) && VideoLookup.quickWayRefused) EngineRunner.standBy(app)
                    ensureFfmpeg(app)
                } catch (e: Exception) {
                    Log.w("FreeTubeApp", "Could not prepare the engine", e) // The download itself reports it
                }
            }
        }

        /** Only needed for converting and joining. Unpacking it takes long, so a lookup doesn't wait for it. */
        fun ensureFfmpeg(app: Application) = synchronized(ffmpegLock) { FFmpeg.getInstance().init(app) }

        fun ensureYtDlUpdated(app: Application, force: Boolean = false): DownloadEngine.Update? {
            if (!ensureYtDlInitialized(app)) return null
            synchronized(updateLock) {
                val prefs = app.getSharedPreferences(PREFS_YTDL, Context.MODE_PRIVATE)
                val lastUpdate = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
                val now = System.currentTimeMillis()
                if (!force && lastUpdate > 0L && (now - lastUpdate) < UPDATE_INTERVAL_MS) {
                    return DownloadEngine.Update.ALREADY_CURRENT
                }
                return try {
                    val fresh = DownloadEngine.fetchUpdate(app)
                    if (fresh != null) {
                        val lock = engineLock.writeLock()
                        if (force) {
                            lock.lock()
                        } else if (!lock.tryLock()) {
                            // A routine update can wait for another day; downloads should not
                            return DownloadEngine.Update.ALREADY_CURRENT
                        }
                        try {
                            DownloadEngine.install(app, fresh.zip, fresh.version)
                        } finally {
                            lock.unlock()
                        }
                    }
                    val status = if (fresh != null) DownloadEngine.Update.DONE else DownloadEngine.Update.ALREADY_CURRENT
                    prefs.edit().putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis()).apply()
                    status
                } catch (e: Exception) {
                    Log.e("FreeTubeApp", "Failed to update yt-dlp", e)
                    null
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Android keeps 5 connections to a server open for reuse, fewer than a download uses
        System.setProperty("http.maxConnections", "16")
        AppTheme.apply(this)
        createNotificationChannels()
        DownloadTasks.restore(this)
        Thread {
            Thread.sleep(6000)
            val dir = java.io.File(cacheDir, "check")
            if (dir.exists()) {
                val out = java.io.File(dir, "out.txt")
                repeat(2) { Log.i("CHECK", "solved=" + PuzzleSolver.solve(this, java.io.File(dir, "s.js"), out) + " " + out.readText().take(200)) }
                val json = org.json.JSONObject(java.io.File(dir, "i.json").readText())
                listOf(null, DirectDownload.Names("Real title", "Real artist")).forEach { n ->
                    val f = DirectDownload.fromEngine("dQw4w9WgXcQ", json, n)
                    Log.i("CHECK", "found title='${f?.title}' author=${f?.author} audio=${f?.audio?.itag}/${f?.audio?.size} v720=${f?.video(720)?.itag} v480=${f?.video(480)?.itag} s=${f?.seconds}")
                }
            }
        }.start()
        backgroundScope.launch {
            // Unpacking after an install is heavy, so the home page gets a head start. A download started earlier than this prepares the engine itself.
            delay(4_000)
            launch {
                try {
                    if (ensureYtDlInitialized(this@FreeTubeApp)) ensureFfmpeg(this@FreeTubeApp)
                } catch (e: Exception) {
                    Log.w("FreeTubeApp", "Could not unpack the tools", e)
                }
            }
            delay(20_000)
            if (ensureYtDlUpdated(this@FreeTubeApp, force = false) == DownloadEngine.Update.DONE) {
                // Loading it once lets Python compile the new files now instead of during a download
                EngineRunner.standBy(this@FreeTubeApp)
            }
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)

            val playbackChannel = NotificationChannel(
                CHANNEL_PLAYBACK,
                "Background Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Controls for background and screen-off playback"
                setShowBadge(false)
            }

            val downloadChannel = NotificationChannel(
                CHANNEL_DOWNLOAD,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Download progress"
                setShowBadge(false)
            }

            nm.createNotificationChannel(playbackChannel)
            nm.createNotificationChannel(downloadChannel)
        }
    }
}
