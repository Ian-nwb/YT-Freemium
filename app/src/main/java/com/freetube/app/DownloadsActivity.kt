package com.freetube.app

import android.content.ContentUris
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.Locale

class DownloadsActivity : AppCompatActivity() {

    private data class DownloadedItem(
        val name: String,
        val uri: Uri,
        val file: File?,
        val sizeBytes: Long,
        val isAudio: Boolean
    )

    private lateinit var recycler: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var tvCount: TextView
    private lateinit var videoContainer: FrameLayout
    private lateinit var videoView: VideoView
    private lateinit var audioBar: LinearLayout
    private lateinit var tvAudioTitle: TextView
    private lateinit var btnAudioPlayPause: ImageButton
    private lateinit var seekAudio: SeekBar

    private val items = mutableListOf<DownloadedItem>()
    private lateinit var adapter: DownloadsAdapter
    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var isSeeking = false

    private val seekUpdater = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying && !isSeeking) {
                seekAudio.progress = mp.currentPosition
            }
            if (mp != null) handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_downloads)

        recycler = findViewById(R.id.recyclerDownloads)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvCount = findViewById(R.id.tvCount)
        videoContainer = findViewById(R.id.videoPlayerContainer)
        videoView = findViewById(R.id.offlineVideoView)
        audioBar = findViewById(R.id.audioPlayerBar)
        tvAudioTitle = findViewById(R.id.tvAudioTitle)
        btnAudioPlayPause = findViewById(R.id.btnAudioPlayPause)
        seekAudio = findViewById(R.id.seekAudio)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnCloseVideo).setOnClickListener { stopVideo() }
        findViewById<ImageButton>(R.id.btnAudioClose).setOnClickListener { stopAudio() }

        btnAudioPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (mp.isPlaying) {
                mp.pause()
                btnAudioPlayPause.setImageResource(R.drawable.ic_play)
            } else {
                mp.start()
                btnAudioPlayPause.setImageResource(R.drawable.ic_pause)
            }
        }

        seekAudio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) mediaPlayer?.seekTo(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar?) { isSeeking = false }
        })

        val controller = MediaController(this)
        controller.setAnchorView(videoView)
        videoView.setMediaController(controller)

        adapter = DownloadsAdapter(
            onPlay = { item -> playItem(item) },
            onDelete = { item -> confirmDelete(item) }
        )
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        loadDownloads()
    }

    private fun loadDownloads() {
        items.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.RELATIVE_PATH
            )
            val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val selectionArgs = arrayOf("%FreeTube%")
            val sortOrder = "${MediaStore.Downloads.DATE_ADDED} DESC"

            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val size = cursor.getLong(sizeCol)
                    val mime = cursor.getString(mimeCol) ?: ""
                    val isAudio = mime.startsWith("audio/") || name.endsWith(".mp3", true)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id
                    )
                    items.add(DownloadedItem(name, uri, null, size, isAudio))
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "FreeTube"
            )
            dir.listFiles()
                ?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                ?.forEach { file ->
                    val isAudio = file.extension.equals("mp3", ignoreCase = true)
                    items.add(DownloadedItem(file.name, Uri.fromFile(file), file, file.length(), isAudio))
                }
        }

        adapter.notifyDataSetChanged()
        tvCount.text = "${items.size} items"
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun playItem(item: DownloadedItem) {
        // Don't play over a video that is still running in the background
        PlaybackService.mediaCommandListener?.invoke(PlaybackService.ACTION_PAUSE)
        if (item.isAudio) {
            stopVideo()
            stopAudio()
            try {
                val mp = MediaPlayer().apply {
                    setDataSource(this@DownloadsActivity, item.uri)
                    prepare()
                    start()
                    setOnCompletionListener {
                        btnAudioPlayPause.setImageResource(R.drawable.ic_play)
                        seekAudio.progress = 0
                    }
                }
                mediaPlayer = mp
                tvAudioTitle.text = item.name
                seekAudio.max = mp.duration.coerceAtLeast(1)
                seekAudio.progress = 0
                btnAudioPlayPause.setImageResource(R.drawable.ic_pause)
                audioBar.visibility = View.VISIBLE
                handler.post(seekUpdater)
            } catch (e: Exception) {
                Toast.makeText(this, "Cannot play audio: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            stopAudio()
            videoContainer.visibility = View.VISIBLE
            videoView.setVideoURI(item.uri)
            videoView.setOnPreparedListener { videoView.start() }
            videoView.setOnErrorListener { _, _, _ ->
                Toast.makeText(this, "Cannot play video", Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private fun stopAudio() {
        handler.removeCallbacks(seekUpdater)
        mediaPlayer?.let {
            try {
                if (it.isPlaying) it.stop()
                it.release()
            } catch (_: Exception) {}
        }
        mediaPlayer = null
        audioBar.visibility = View.GONE
    }

    private fun stopVideo() {
        try { videoView.stopPlayback() } catch (_: Exception) {}
        videoContainer.visibility = View.GONE
    }

    private fun confirmDelete(item: DownloadedItem) {
        AlertDialog.Builder(this)
            .setTitle("Delete file?")
            .setMessage(item.name)
            .setPositiveButton("Delete") { _, _ ->
                val deleted = try {
                    item.file?.delete() ?: (contentResolver.delete(item.uri, null, null) > 0)
                } catch (_: SecurityException) {
                    // Files saved by an earlier install belong to it, not to us
                    false
                }
                if (deleted) loadDownloads()
                else Toast.makeText(this, "Could not delete file", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        stopAudio()
        stopVideo()
        super.onDestroy()
    }

    private inner class DownloadsAdapter(
        private val onPlay: (DownloadedItem) -> Unit,
        private val onDelete: (DownloadedItem) -> Unit
    ) : RecyclerView.Adapter<DownloadsAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivType: ImageView = view.findViewById(R.id.ivType)
            val tvName: TextView = view.findViewById(R.id.tvFileName)
            val tvMeta: TextView = view.findViewById(R.id.tvFileMeta)
            val btnDelete: ImageButton = view.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.ivType.setImageResource(if (item.isAudio) R.drawable.ic_music else R.drawable.ic_video)
            holder.tvName.text = item.name
            val mb = item.sizeBytes / (1024.0 * 1024.0)
            val kind = if (item.isAudio) "MP3" else "MP4"
            holder.tvMeta.text = String.format(Locale.US, "%s • %.1f MB", kind, mb)
            holder.itemView.setOnClickListener { onPlay(item) }
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }
    }
}
