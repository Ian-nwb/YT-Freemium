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

        fun hasUpdatedYtDl(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_YTDL, Context.MODE_PRIVATE)
            return prefs.getLong(KEY_LAST_UPDATE_MS, 0L) > 0L
        }

        fun ensureYtDlUpdated(app: Application, force: Boolean = false): YoutubeDL.UpdateStatus? {
            if (!ensureYtDlInitialized(app)) return null
            synchronized(updateLock) {
                val prefs = app.getSharedPreferences(PREFS_YTDL, Context.MODE_PRIVATE)
                val lastUpdate = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
                val now = System.currentTimeMillis()
                if (!force && lastUpdate > 0L && (now - lastUpdate) < UPDATE_INTERVAL_MS) {
                    return YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
                }
                return try {
                    val lock = engineLock.writeLock()
                    if (force) {
                        lock.lock()
                    } else if (!lock.tryLock()) {
                        // A routine update can wait for another day; downloads should not
                        return YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
                    }
                    val status = try {
                        try {
                            YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._NIGHTLY)
                        } catch (_: Exception) {
                            YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
                        }
                    } finally {
                        lock.unlock()
                    }
                    prefs.edit().putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis()).apply()
                    status
                } catch (e: Exception) {
                    Log.e("FreeTubeApp", "Failed to update yt-dlp", e)
                    null
                }
            }
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppTheme.apply(this)
        createNotificationChannels()
        appScope.launch {
            // Unpacking and updating the download engine is heavy; let the home page load first.
            // A download started earlier than this prepares the engine itself.
            delay(20_000)
            if (ensureYtDlInitialized(this@FreeTubeApp)) {
                ensureYtDlUpdated(this@FreeTubeApp, force = false)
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
