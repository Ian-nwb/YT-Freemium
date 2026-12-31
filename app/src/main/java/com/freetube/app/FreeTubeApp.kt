package com.freetube.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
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
        private const val KEY_WARMED = "warmed_version"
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
                    FFmpeg.getInstance().init(app)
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

        /**
         * Python compiles the engine the first time it runs. Doing that ahead of time keeps it out of
         * someone's first download. The address is cut short on purpose: it loads the YouTube part of
         * the engine, which then stops without contacting YouTube.
         */
        private fun warmUp(app: Application) {
            val prefs = app.getSharedPreferences(PREFS_YTDL, Context.MODE_PRIVATE)
            val version = DownloadEngine.installedVersion(app) ?: "built-in"
            if (prefs.getString(KEY_WARMED, null) == version) return
            try {
                whileEngineInUse {
                    YoutubeDL.getInstance().execute(YoutubeDLRequest("https://www.youtube.com/watch?v=x"), null, null)
                }
            } catch (_: YoutubeDLException) {
                // Always ends in an error, for the short address
            }
            prefs.edit().putString(KEY_WARMED, version).apply()
        }

        /** Gets the engine ready in the background, for when a download looks likely. */
        fun prepareForDownloads(app: Application) {
            backgroundScope.launch {
                if (ensureYtDlInitialized(app)) warmUp(app)
            }
        }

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
        AppTheme.apply(this)
        createNotificationChannels()
        DownloadTasks.restore(this)
        backgroundScope.launch {
            // Unpacking and updating the download engine is heavy; let the home page load first.
            // A download started earlier than this prepares the engine itself.
            delay(20_000)
            if (ensureYtDlInitialized(this@FreeTubeApp)) {
                ensureYtDlUpdated(this@FreeTubeApp, force = false)
                warmUp(this@FreeTubeApp)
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
                description = "MP3 and MP4 download progress"
                setShowBadge(false)
            }

            nm.createNotificationChannel(playbackChannel)
            nm.createNotificationChannel(downloadChannel)
        }
    }
}
