package com.freetube.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class FreeTubeApp : Application() {

    companion object {
        const val CHANNEL_PLAYBACK = "freetube_playback"
        const val CHANNEL_DOWNLOAD = "freetube_download"

        @Volatile
        var isYtDlInitialized = false
            private set

        @Volatile
        var ytDlInitError: String? = null
            private set

        private val initLock = Any()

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
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        appScope.launch {
            ensureYtDlInitialized(this@FreeTubeApp)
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
