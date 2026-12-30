package com.freetube.app

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class PlaybackService : Service() {

    companion object {
        const val ACTION_UPDATE = "com.freetube.app.ACTION_UPDATE"
        const val ACTION_PLAY = "com.freetube.app.ACTION_PLAY"
        const val ACTION_PAUSE = "com.freetube.app.ACTION_PAUSE"
        const val ACTION_TOGGLE = "com.freetube.app.ACTION_TOGGLE"
        const val ACTION_NEXT = "com.freetube.app.ACTION_NEXT"
        const val ACTION_PREV = "com.freetube.app.ACTION_PREV"
        const val ACTION_REWIND_10 = "com.freetube.app.ACTION_REWIND_10"
        const val ACTION_FORWARD_10 = "com.freetube.app.ACTION_FORWARD_10"
        const val ACTION_STOP = "com.freetube.app.ACTION_STOP"
        const val ACTION_SET_SLEEP_TIMER = "com.freetube.app.ACTION_SET_SLEEP_TIMER"
        const val ACTION_VIDEO_ENDED = "com.freetube.app.ACTION_VIDEO_ENDED"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_IS_PLAYING = "extra_is_playing"
        const val EXTRA_POSITION_MS = "extra_position_ms"
        const val EXTRA_DURATION_MS = "extra_duration_ms"
        const val EXTRA_SPEED = "extra_speed"
        const val EXTRA_SLEEP_MINUTES = "extra_sleep_minutes"

        private const val NOTIFICATION_ID = 1001

        @Volatile
        var mediaCommandListener: ((command: String) -> Unit)? = null

        @Volatile
        var seekCommandListener: ((positionMs: Long) -> Unit)? = null

        @Volatile
        var sleepTimerEndMs: Long = 0L

        @Volatile
        var sleepOnTrackEnd: Boolean = false

        fun getSleepTimerLabel(): String {
            if (sleepOnTrackEnd) return "End of track"
            val remaining = sleepTimerEndMs - System.currentTimeMillis()
            if (remaining <= 0L) return "Off"
            val mins = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
            return "${mins}m left"
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepJob: Job? = null
    private var artworkJob: Job? = null

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus: Boolean = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var currentTitle: String = "FreeTube"
    private var currentVideoId: String? = null
    private var currentArtwork: Bitmap? = null
    private var isPlaying: Boolean = false
    private var currentPositionMs: Long = 0L
    private var currentDurationMs: Long = 0L
    private var currentSpeed: Float = 1.0f
    private var isForegroundStarted: Boolean = false

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                mediaCommandListener?.invoke(ACTION_PAUSE)
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                mediaCommandListener?.invoke(ACTION_PAUSE)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FreeTube::PlaybackWakeLock")

        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val wifiLockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm?.createWifiLock(wifiLockMode, "FreeTube::WifiLock")?.apply {
            setReferenceCounted(false)
        }

        mediaSession = MediaSessionCompat(this, "FreeTubeSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    requestAudioFocus()
                    mediaCommandListener?.invoke(ACTION_PLAY)
                }
                override fun onPause() { mediaCommandListener?.invoke(ACTION_PAUSE) }
                override fun onSkipToNext() { mediaCommandListener?.invoke(ACTION_NEXT) }
                override fun onSkipToPrevious() { mediaCommandListener?.invoke(ACTION_PREV) }
                override fun onRewind() { mediaCommandListener?.invoke(ACTION_REWIND_10) }
                override fun onFastForward() { mediaCommandListener?.invoke(ACTION_FORWARD_10) }
                override fun onSeekTo(pos: Long) {
                    currentPositionMs = pos.coerceAtLeast(0L)
                    updateMediaSession()
                    seekCommandListener?.invoke(currentPositionMs)
                }
                override fun onStop() {
                    mediaCommandListener?.invoke(ACTION_STOP)
                    stopPlaybackService()
                }
            })
            isActive = true
        }

        val noisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(becomingNoisyReceiver, noisyFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(becomingNoisyReceiver, noisyFilter)
        }
    }

    private fun requestAudioFocus() {
        if (hasAudioFocus) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(audioFocusChangeListener)
            .build()
        audioFocusRequest = req
        val res = audioManager.requestAudioFocus(req)
        hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let {
            audioManager.abandonAudioFocusRequest(it)
        }
        audioFocusRequest = null
        hasAudioFocus = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE -> {
                val newTitle = intent.getStringExtra(EXTRA_TITLE) ?: currentTitle
                val newUrl = intent.getStringExtra(EXTRA_URL)
                val newPlaying = intent.getBooleanExtra(EXTRA_IS_PLAYING, false)
                val newPos = intent.getLongExtra(EXTRA_POSITION_MS, currentPositionMs)
                val newDur = intent.getLongExtra(EXTRA_DURATION_MS, currentDurationMs)
                val newSpeed = intent.getFloatExtra(EXTRA_SPEED, 1.0f)

                val notificationChanged = !isForegroundStarted ||
                    newTitle != currentTitle ||
                    newPlaying != isPlaying

                currentTitle = newTitle
                isPlaying = newPlaying
                currentPositionMs = newPos.coerceAtLeast(0L)
                if (newDur > 0L) currentDurationMs = newDur
                currentSpeed = if (newSpeed > 0f) newSpeed else 1.0f

                val videoId = extractVideoId(newUrl)
                if (videoId != null && videoId != currentVideoId) {
                    currentVideoId = videoId
                    loadThumbnailAsync(videoId)
                }

                if (isPlaying) {
                    requestAudioFocus()
                }
                updateLocks(isPlaying)
                updateMediaSession()
                if (notificationChanged) showOrUpdateNotification()
            }
            ACTION_SET_SLEEP_TIMER -> {
                configureSleepTimer(intent.getIntExtra(EXTRA_SLEEP_MINUTES, 0))
                if (isForegroundStarted) showOrUpdateNotification()
            }
            ACTION_VIDEO_ENDED -> {
                if (sleepOnTrackEnd) {
                    sleepOnTrackEnd = false
                    sleepTimerEndMs = 0L
                    mediaCommandListener?.invoke(ACTION_PAUSE)
                    if (isForegroundStarted) showOrUpdateNotification()
                }
            }
            ACTION_PLAY -> {
                requestAudioFocus()
                mediaCommandListener?.invoke(ACTION_PLAY)
            }
            ACTION_PAUSE, ACTION_TOGGLE, ACTION_NEXT, ACTION_PREV,
            ACTION_REWIND_10, ACTION_FORWARD_10 -> {
                mediaCommandListener?.invoke(intent.action!!)
            }
            ACTION_STOP -> {
                mediaCommandListener?.invoke(ACTION_PAUSE)
                stopPlaybackService()
            }
        }
        return START_NOT_STICKY
    }

    private fun configureSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        when {
            minutes < 0 -> {
                sleepOnTrackEnd = true
                sleepTimerEndMs = 0L
            }
            minutes == 0 -> {
                sleepOnTrackEnd = false
                sleepTimerEndMs = 0L
            }
            else -> {
                sleepOnTrackEnd = false
                val delayMs = minutes * 60_000L
                sleepTimerEndMs = System.currentTimeMillis() + delayMs
                sleepJob = serviceScope.launch {
                    delay(delayMs)
                    sleepTimerEndMs = 0L
                    mediaCommandListener?.invoke(ACTION_PAUSE)
                    if (isForegroundStarted) showOrUpdateNotification()
                }
            }
        }
    }

    private fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = Uri.parse(url)
            val v = uri.getQueryParameter("v")
            if (!v.isNullOrBlank()) return v
            val segments = uri.pathSegments
            if (segments.size >= 2 && segments[0] == "shorts") return segments[1]
            if (uri.host == "youtu.be" && segments.isNotEmpty()) return segments[0]
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun loadThumbnailAsync(videoId: String) {
        artworkJob?.cancel()
        artworkJob = serviceScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    val conn = URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                } catch (_: Exception) {
                    null
                }
            }
            if (bmp != null && videoId == currentVideoId) {
                currentArtwork = bmp
                updateMediaSession()
                if (isForegroundStarted) showOrUpdateNotification()
            }
        }
    }

    private fun updateLocks(playing: Boolean) {
        wakeLock?.let { wl ->
            if (playing) {
                if (!wl.isHeld) wl.acquire(6 * 60 * 60 * 1000L)
            } else {
                if (wl.isHeld) wl.release()
            }
        }
        wifiLock?.let { wfl ->
            try {
                if (playing) {
                    if (!wfl.isHeld) wfl.acquire()
                } else {
                    if (wfl.isHeld) wfl.release()
                }
            } catch (_: Exception) {}
        }
    }

    private fun updateMediaSession() {
        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        val speed = if (isPlaying) currentSpeed else 0f
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_REWIND or
            PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_STOP

        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, currentPositionMs, speed)
                .build()
        )

        val metaBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "FreeTube")
        if (currentDurationMs > 0L) {
            metaBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs)
        }
        currentArtwork?.let {
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
            metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, it)
        }
        mediaSession.setMetadata(metaBuilder.build())
    }

    private fun serviceActionIntent(action: String, reqCode: Int): PendingIntent {
        return PendingIntent.getService(
            this,
            reqCode,
            Intent(this, PlaybackService::class.java).apply { this.action = action },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun showOrUpdateNotification() {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseLabel = if (isPlaying) "Pause" else "Play"
        val playPauseAction = if (isPlaying) ACTION_PAUSE else ACTION_PLAY

        val sleepLabel = getSleepTimerLabel()
        val subtitle = buildString {
            append(if (isPlaying) "Playing" else "Paused")
            if (sleepLabel != "Off") {
                append(" • Sleep: ")
                append(sleepLabel)
            }
        }

        val notification = NotificationCompat.Builder(this, FreeTubeApp.CHANNEL_PLAYBACK)
            .setSmallIcon(R.drawable.ic_play)
            .setLargeIcon(currentArtwork)
            .setContentTitle(currentTitle)
            .setContentText(subtitle)
            .setContentIntent(openAppIntent)
            .setOngoing(isPlaying)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_skip_previous, "Previous", serviceActionIntent(ACTION_PREV, 1))
            .addAction(R.drawable.ic_replay_10, "-10s", serviceActionIntent(ACTION_REWIND_10, 2))
            .addAction(playPauseIcon, playPauseLabel, serviceActionIntent(playPauseAction, 3))
            .addAction(R.drawable.ic_forward_10, "+10s", serviceActionIntent(ACTION_FORWARD_10, 4))
            .addAction(R.drawable.ic_skip_next, "Next", serviceActionIntent(ACTION_NEXT, 5))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 2, 4)
            )
            .build()

        if (!isForegroundStarted) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            isForegroundStarted = true
        } else {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun stopPlaybackService() {
        sleepJob?.cancel()
        sleepOnTrackEnd = false
        sleepTimerEndMs = 0L
        abandonAudioFocus()
        updateLocks(false)
        isForegroundStarted = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        sleepOnTrackEnd = false
        sleepTimerEndMs = 0L
        abandonAudioFocus()
        updateLocks(false)
        try { unregisterReceiver(becomingNoisyReceiver) } catch (_: Exception) {}
        mediaSession.isActive = false
        mediaSession.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
