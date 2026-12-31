package com.freetube.app

import android.content.ComponentName
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class DownloadsActivity : AppCompatActivity() {

    private data class DownloadedItem(
        val name: String,
        val uri: Uri,
        val file: File?,
        val sizeBytes: Long,
        val isAudio: Boolean
    ) {
        val id: String get() = uri.toString()
        val title: String get() = name.substringBeforeLast('.')
    }

    private lateinit var recycler: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var tvCount: TextView
    private lateinit var header: View
    private lateinit var videoContainer: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var audioBar: LinearLayout
    private lateinit var tvAudioTitle: TextView
    private lateinit var btnAudioPlayPause: ImageButton
    private lateinit var seekAudio: SeekBar

    private val items = mutableListOf<DownloadedItem>()
    private val adapter = DownloadsAdapter()
    private val tasksAdapter = DownloadTasksAdapter(
        onCancel = { sendToService(DownloadService.ACTION_CANCEL, it) },
        onRetry = {
            DownloadTasks.remove(it.id)
            sendToService(DownloadService.ACTION_DOWNLOAD, it)
        },
        loadThumb = ::loadTaskThumb
    )
    private var watcher: Job? = null
    private lateinit var positions: PlaybackPositions
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var isSeeking = false
    private var fullscreen = false

    private val handler = Handler(Looper.getMainLooper())
    private val images = Executors.newFixedThreadPool(2)
    private val imageCache = LruCache<String, Bitmap>(60)

    private val seekUpdater = object : Runnable {
        override fun run() {
            controller?.let {
                if (!isSeeking) {
                    seekAudio.max = it.duration.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
                    seekAudio.progress = it.currentPosition.toInt()
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updatePlayerUi()

        override fun onPlayerError(error: PlaybackException) {
            Toast.makeText(this@DownloadsActivity, "This file can't be played", Toast.LENGTH_SHORT).show()
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)
        AppTheme.styleSystemBars(this)
        positions = PlaybackPositions(this)

        header = findViewById(R.id.downloadsHeader)
        recycler = findViewById(R.id.recyclerDownloads)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvCount = findViewById(R.id.tvCount)
        videoContainer = findViewById(R.id.videoPlayerContainer)
        playerView = findViewById(R.id.offlinePlayerView)
        audioBar = findViewById(R.id.audioPlayerBar)
        tvAudioTitle = findViewById(R.id.tvAudioTitle)
        btnAudioPlayPause = findViewById(R.id.btnAudioPlayPause)
        seekAudio = findViewById(R.id.seekAudio)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnCloseVideo).setOnClickListener { stop() }
        findViewById<ImageButton>(R.id.btnAudioClose).setOnClickListener { stop() }
        findViewById<ImageButton>(R.id.btnAudioPrevious).setOnClickListener { controller?.seekToPrevious() }
        findViewById<ImageButton>(R.id.btnAudioNext).setOnClickListener { controller?.seekToNextMediaItem() }
        btnAudioPlayPause.setOnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        seekAudio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                isSeeking = false
                controller?.seekTo(seekAudio.progress.toLong())
            }
        })
        playerView.setFullscreenButtonClickListener { setFullscreen(it) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreen) setFullscreen(false) else finish()
            }
        })

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = ConcatAdapter(tasksAdapter, adapter)
        (recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }

    override fun onStart() {
        super.onStart()
        DownloadService.resumeInterrupted(this)
        loadDownloads()
        watcher = MainScope().launch {
            var running = DownloadTasks.active.size
            DownloadTasks.tasks.collect { tasks ->
                tasksAdapter.submitList(tasks)
                // One fewer running means a file was just saved
                val now = tasks.count { it.state != DownloadTask.State.FAILED }
                if (now < running) loadDownloads()
                running = now
                updateListState(tasks.size)
            }
        }
        val token = SessionToken(this, ComponentName(this, OfflinePlayerService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (future !== controllerFuture) return@addListener
            controller = try { future.get() } catch (_: Exception) { null }
            controller?.addListener(playerListener)
            playerView.player = controller
            updatePlayerUi()
            handler.post(seekUpdater)
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        watcher?.cancel()
        handler.removeCallbacks(seekUpdater)
        playerView.player = null
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        images.shutdownNow()
        super.onDestroy()
    }

    /** Plays the tapped file, with the rest of the same kind queued behind it. */
    private fun playItem(item: DownloadedItem) {
        val player = controller ?: return
        // Don't play over a video that is still running in the background
        PlaybackService.mediaCommandListener?.invoke(PlaybackService.ACTION_PAUSE)

        val queue = items.filter { it.isAudio == item.isAudio }
        val media = queue.map {
            val art = Thumbnails.file(this, it.name)
            MediaItem.Builder()
                .setMediaId(it.id)
                .setUri(it.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(it.title)
                        .setArtist(getString(R.string.app_name))
                        .setMediaType(
                            if (it.isAudio) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO
                        )
                        .apply {
                            if (art.exists()) setArtworkData(art.readBytes(), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        }
                        .build()
                )
                .build()
        }
        // Artwork travels between processes, so keep very long queues to a safe size
        val index = queue.indexOf(item)
        val from = (index - 10).coerceAtLeast(0)
        val window = media.subList(from, (index + 30).coerceAtMost(media.size))
        player.setMediaItems(window, index - from, positions.get(item.id))
        player.prepare()
        player.play()
    }

    private fun stop() {
        if (fullscreen) setFullscreen(false)
        controller?.run {
            pause()
            stop()
            clearMediaItems()
        }
        updatePlayerUi()
        adapter.notifyDataSetChanged()
    }

    private fun updatePlayerUi() {
        val player = controller
        val current = player?.currentMediaItem
        val isVideo = current?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_VIDEO
        playerView.keepScreenOn = isVideo && player?.isPlaying == true
        videoContainer.visibility = if (current != null && isVideo) View.VISIBLE else View.GONE
        audioBar.visibility = if (current != null && !isVideo) View.VISIBLE else View.GONE
        if (current == null && fullscreen) setFullscreen(false)
        tvAudioTitle.text = current?.mediaMetadata?.title ?: ""
        btnAudioPlayPause.setImageResource(if (player?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play)
        adapter.setPlaying(current?.mediaId)
    }

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        val size = controller?.videoSize
        requestedOrientation = when {
            !on -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            size != null && size.height > size.width -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val others = if (on) View.GONE else View.VISIBLE
        header.visibility = others
        findViewById<View>(R.id.downloadsList).visibility = others
        findViewById<View>(R.id.btnCloseVideo).visibility = others
        videoContainer.updateLayoutParams<LinearLayout.LayoutParams> {
            height = if (on) ViewGroup.LayoutParams.MATCH_PARENT
            else resources.getDimensionPixelSize(R.dimen.offline_video_height)
        }
        WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun loadDownloads() {
        items.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val columns = MediaStore.MediaColumns.RELATIVE_PATH
            contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.MIME_TYPE
                ),
                "$columns LIKE ? OR $columns LIKE ? OR $columns LIKE ?",
                arrayOf(
                    "${Environment.DIRECTORY_MUSIC}/${DownloadService.FOLDER}/%",
                    "${Environment.DIRECTORY_MOVIES}/${DownloadService.FOLDER}/%",
                    "${Environment.DIRECTORY_DOWNLOADS}/FreeTube/%"
                ),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(3).orEmpty()
                    val isAudio = mime.startsWith("audio/") || name.endsWith(".mp3", true) || name.endsWith(".m4a", true)
                    if (!isAudio && !mime.startsWith("video/")) continue
                    val collection = if (isAudio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                    items.add(DownloadedItem(name, uri, null, cursor.getLong(2), isAudio))
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val storage = Environment.getExternalStorageDirectory()
            listOf(
                "${Environment.DIRECTORY_MUSIC}/${DownloadService.FOLDER}",
                "${Environment.DIRECTORY_MOVIES}/${DownloadService.FOLDER}",
                "${Environment.DIRECTORY_DOWNLOADS}/FreeTube"
            )
                .flatMap { File(storage, it).listFiles()?.toList().orEmpty() }
                .filter { it.isFile }
                .sortedByDescending { it.lastModified() }
                .forEach { file ->
                    val isAudio = file.extension.lowercase() in setOf("mp3", "m4a")
                    items.add(DownloadedItem(file.name, Uri.fromFile(file), file, file.length(), isAudio))
                }
        }

        adapter.notifyDataSetChanged()
        updateListState(DownloadTasks.tasks.value.size)
    }

    private fun updateListState(taskCount: Int) {
        val saved = resources.getQuantityString(R.plurals.item_count, items.size, items.size)
        val active = DownloadTasks.active.size
        tvCount.text = if (active > 0) "$active downloading • $saved" else saved
        val empty = items.isEmpty() && taskCount == 0
        tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        recycler.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun sendToService(action: String, task: DownloadTask) {
        val intent = Intent(this, DownloadService::class.java)
            .setAction(action)
            .putExtra(DownloadService.EXTRA_TASK_ID, task.id)
            .putExtra(DownloadService.EXTRA_URL, task.url)
            .putExtra(DownloadService.EXTRA_TITLE, task.title)
            .putExtra(DownloadService.EXTRA_FORMAT, task.format)
            .putExtra(DownloadService.EXTRA_QUALITY, task.quality)
            .putExtra(DownloadService.EXTRA_IS_PLAYLIST, task.isPlaylist)
        // Cancelling posts no notification of its own, so it must not promise a foreground service
        if (action == DownloadService.ACTION_DOWNLOAD) ContextCompat.startForegroundService(this, intent)
        else startService(intent)
    }

    private fun loadTaskThumb(videoId: String, onReady: (Bitmap) -> Unit) {
        imageCache.get(videoId)?.let {
            onReady(it)
            return
        }
        if (images.isShutdown) return
        images.execute {
            val bytes = Thumbnails.fetch(videoId) ?: return@execute
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
            handler.post {
                imageCache.put(videoId, bitmap)
                onReady(bitmap)
            }
        }
    }

    private fun confirmDelete(item: DownloadedItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete file?")
            .setMessage(item.name)
            .setPositiveButton("Delete") { _, _ -> delete(item) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete(item: DownloadedItem) {
        controller?.let { player ->
            for (i in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(i).mediaId == item.id) player.removeMediaItem(i)
            }
        }
        val deleted = try {
            item.file?.delete() ?: (contentResolver.delete(item.uri, null, null) > 0)
        } catch (_: SecurityException) {
            // Files saved by an earlier install belong to it, not to us
            false
        }
        if (deleted) {
            positions.clear(item.id)
            Thumbnails.file(this, item.name).delete()
            loadDownloads()
        } else {
            Toast.makeText(this, "Could not delete file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadImage(item: DownloadedItem): Bitmap? {
        val saved = Thumbnails.file(this, item.name)
        return try {
            when {
                saved.exists() -> BitmapFactory.decodeFile(saved.path)
                // Files from before thumbnails were saved: take a frame from the video itself
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !item.isAudio ->
                    contentResolver.loadThumbnail(item.uri, Size(320, 180), null)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private inner class DownloadsAdapter : RecyclerView.Adapter<DownloadsAdapter.VH>() {

        private var playingId: String? = null

        fun setPlaying(id: String?) {
            if (id == playingId) return
            val previous = playingId
            playingId = id
            items.forEachIndexed { i, item ->
                if (item.id == previous || item.id == id) notifyItemChanged(i)
            }
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
            val ivType: ImageView = view.findViewById(R.id.ivType)
            val watched: ProgressBar = view.findViewById(R.id.pbWatched)
            val tvName: TextView = view.findViewById(R.id.tvFileName)
            val tvMeta: TextView = view.findViewById(R.id.tvFileMeta)
            val btnDelete: ImageButton = view.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val playing = item.id == playingId
            holder.tvName.text = item.title
            val mb = item.sizeBytes / (1024.0 * 1024.0)
            val size = String.format(Locale.US, "%s • %.1f MB", item.name.substringAfterLast('.').uppercase(), mb)
            holder.tvMeta.text = if (playing) "Now playing • $size" else size
            val fraction = positions.fraction(item.id)
            holder.watched.visibility = if (fraction > 0f) View.VISIBLE else View.GONE
            holder.watched.progress = (fraction * 1000).toInt()

            holder.ivType.setImageResource(if (item.isAudio) R.drawable.ic_music else R.drawable.ic_video)
            bindImage(holder, item)
            holder.itemView.setOnClickListener { playItem(item) }
            holder.btnDelete.setOnClickListener { confirmDelete(item) }
        }

        private fun bindImage(holder: VH, item: DownloadedItem) {
            holder.ivThumb.tag = item.id
            val cached = imageCache.get(item.id)
            holder.ivThumb.setImageBitmap(cached)
            holder.ivType.visibility = if (cached == null) View.VISIBLE else View.GONE
            if (cached != null || images.isShutdown) return
            images.execute {
                val bitmap = loadImage(item) ?: return@execute
                handler.post {
                    imageCache.put(item.id, bitmap)
                    // The row may have been reused for another file meanwhile
                    if (holder.ivThumb.tag == item.id) {
                        holder.ivThumb.setImageBitmap(bitmap)
                        holder.ivType.visibility = View.GONE
                    }
                }
            }
        }
    }
}
