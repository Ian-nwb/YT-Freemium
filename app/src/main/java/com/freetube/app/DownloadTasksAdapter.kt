package com.freetube.app

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.progressindicator.LinearProgressIndicator

/** Running, waiting and failed downloads, shown above the finished files. */
class DownloadTasksAdapter(
    private val onCancel: (DownloadTask) -> Unit,
    private val onRetry: (DownloadTask) -> Unit,
    private val loadThumb: (videoId: String, onReady: (Bitmap) -> Unit) -> Unit
) : ListAdapter<DownloadTask, DownloadTasksAdapter.Holder>(Diff) {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.ivTaskThumb)
        val percent: TextView = view.findViewById(R.id.tvTaskPercent)
        val title: TextView = view.findViewById(R.id.tvTaskTitle)
        val detail: TextView = view.findViewById(R.id.tvTaskDetail)
        val bar: LinearProgressIndicator = view.findViewById(R.id.pbTask)
        val retry: View = view.findViewById(R.id.btnTaskRetry)
        val cancel: View = view.findViewById(R.id.btnTaskCancel)
    }

    private object Diff : DiffUtil.ItemCallback<DownloadTask>() {
        override fun areItemsTheSame(a: DownloadTask, b: DownloadTask) = a.id == b.id
        override fun areContentsTheSame(a: DownloadTask, b: DownloadTask) = a == b

        // Any payload means "update in place", which keeps rows from flickering on every percent
        override fun getChangePayload(a: DownloadTask, b: DownloadTask) = Unit
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_download_task, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val task = getItem(position)
        holder.thumb.setImageDrawable(null)
        val videoId = if (task.isPlaylist) null else YouTubeUrls.videoId(task.url)
        holder.thumb.tag = videoId
        if (videoId != null) {
            loadThumb(videoId) { if (holder.thumb.tag == videoId) holder.thumb.setImageBitmap(it) }
        }
        bindProgress(holder, task)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) onBindViewHolder(holder, position) else bindProgress(holder, getItem(position))
    }

    private fun bindProgress(holder: Holder, task: DownloadTask) {
        val failed = task.state == DownloadTask.State.FAILED
        val measured = task.percent >= 0
        holder.title.text = task.title
        holder.percent.text = when {
            failed -> "!"
            measured -> "${task.percent}%"
            else -> ""
        }
        holder.detail.text = if (failed) task.detail else "${task.label} • ${task.detail}"
        holder.bar.visibility = if (failed) View.GONE else View.VISIBLE
        val indeterminate = !measured && task.state == DownloadTask.State.RUNNING
        if (holder.bar.isIndeterminate != indeterminate) {
            // The indicator only accepts a mode change while hidden
            holder.bar.visibility = View.INVISIBLE
            holder.bar.isIndeterminate = indeterminate
            if (!failed) holder.bar.visibility = View.VISIBLE
        }
        if (!indeterminate) holder.bar.setProgressCompat(task.percent.coerceAtLeast(0), false)
        holder.retry.visibility = if (failed) View.VISIBLE else View.GONE
        holder.retry.setOnClickListener { onRetry(task) }
        holder.cancel.contentDescription = if (failed) "Dismiss" else "Cancel download"
        holder.cancel.setOnClickListener { onCancel(task) }
    }
}
