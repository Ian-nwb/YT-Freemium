package com.freetube.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Plays downloaded files with a queue, in the background and from the lock screen. */
class OfflinePlayerService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var positions: PlaybackPositions

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        positions = PlaybackPositions(this)
        setMediaNotificationProvider(
            // The default id is the one PlaybackService already uses
            DefaultMediaNotificationProvider.Builder(this).setNotificationId(NOTIFICATION_ID).build()
        )

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(ResumeListener(player))

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        session = MediaSession.Builder(this, player)
            .setId("offline")
            .setSessionActivity(openApp)
            .setCallback(QueueCallback)
            .build()
    }

    /** Remembers where each file was left, and picks up there when the queue reaches it. */
    private inner class ResumeListener(private val player: Player) : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            val left = oldPosition.mediaItem?.mediaId ?: return
            if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) return
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                positions.clear(left)
            } else {
                positions.save(left, oldPosition.positionMs, C.TIME_UNSET)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // A tapped file is already started at its saved position by the screen
            if (mediaItem == null || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
            val at = positions.get(mediaItem.mediaId)
            if (at > 0L) player.seekTo(at)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveCurrent(player)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) player.currentMediaItem?.let { positions.clear(it.mediaId) }
        }
    }

    private fun saveCurrent(player: Player) {
        val id = player.currentMediaItem?.mediaId ?: return
        if (player.playbackState == Player.STATE_ENDED) return
        positions.save(id, player.currentPosition, player.duration)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            saveCurrent(player)
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /** A file's address isn't sent along with a queue; the id is that address, so put it back. */
    private object QueueCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(
                mediaItems.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList()
            )
    }

    private companion object {
        const val NOTIFICATION_ID = 1002
    }
}

/** Last playback position of each downloaded file. */
class PlaybackPositions(context: Context) {
    private val prefs = context.getSharedPreferences("freetube_positions", Context.MODE_PRIVATE)

    fun get(id: String): Long = prefs.getLong(id, 0L)

    /** Fraction watched, 0 to 1, for the progress line in the list. */
    fun fraction(id: String): Float = prefs.getFloat("$id#f", 0f)

    fun save(id: String, positionMs: Long, durationMs: Long) {
        val nearEnd = durationMs > 0 && positionMs > durationMs - 10_000
        if (positionMs < 5_000 || nearEnd) {
            clear(id)
            return
        }
        prefs.edit().putLong(id, positionMs).apply {
            if (durationMs > 0) putFloat("$id#f", positionMs.toFloat() / durationMs)
        }.apply()
    }

    fun clear(id: String) = prefs.edit().remove(id).remove("$id#f").apply()
}
