package com.freetube.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.concurrent.Executors

/** Shows what plays next: tap to play, drag the handle to reorder, swipe or X to remove. */
class QueueSheet(private val activity: AppCompatActivity, private val onPlay: (PlayQueue.Item) -> Unit) {

    private val dialog = BottomSheetDialog(activity)
    private val view = LayoutInflater.from(activity).inflate(R.layout.sheet_queue, null)
    private val empty: View = view.findViewById(R.id.tvQueueEmpty)
    private val clear: View = view.findViewById(R.id.btnQueueClear)
    private val images = Executors.newFixedThreadPool(2)
    private val adapter = Adapter()

    private val touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
    ) {
        override fun isLongPressDragEnabled() = false

        override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            PlayQueue.move(from.bindingAdapterPosition, to.bindingAdapterPosition)
            adapter.notifyItemMoved(from.bindingAdapterPosition, to.bindingAdapterPosition)
            return true
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) = remove(holder)
    })

    fun show() {
        val list = view.findViewById<RecyclerView>(R.id.rvQueue)
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        touch.attachToRecyclerView(list)
        clear.setOnClickListener {
            val count = PlayQueue.size
            PlayQueue.clear()
            adapter.notifyItemRangeRemoved(0, count)
            updateEmpty()
        }
        updateEmpty()
        dialog.setOnDismissListener { images.shutdownNow() }
        dialog.setContentView(view)
        dialog.show()
    }

    private fun updateEmpty() {
        empty.visibility = if (PlayQueue.size == 0) View.VISIBLE else View.GONE
        clear.visibility = if (PlayQueue.size == 0) View.GONE else View.VISIBLE
    }

    private fun remove(holder: RecyclerView.ViewHolder) {
        val at = holder.bindingAdapterPosition
        if (at == RecyclerView.NO_POSITION) return
        PlayQueue.remove(at)
        adapter.notifyItemRemoved(at)
        updateEmpty()
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.ivQueueThumb)
        val title: TextView = view.findViewById(R.id.tvQueueTitle)
        val remove: View = view.findViewById(R.id.btnQueueRemove)
        val handle: View = view.findViewById(R.id.ivQueueHandle)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = PlayQueue.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_queue, parent, false))

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = PlayQueue.items[position]
            holder.title.text = item.title
            holder.thumb.setImageBitmap(thumbs.get(item.id))
            holder.thumb.tag = item.id
            if (thumbs.get(item.id) == null) images.execute {
                val bitmap = Thumbnails.fetch(item.id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return@execute
                thumbs.put(item.id, bitmap)
                holder.thumb.post { if (holder.thumb.tag == item.id) holder.thumb.setImageBitmap(bitmap) }
            }
            holder.itemView.setOnClickListener {
                val chosen = PlayQueue.takeFrom(holder.bindingAdapterPosition) ?: return@setOnClickListener
                dialog.dismiss()
                onPlay(chosen)
            }
            holder.remove.setOnClickListener { remove(holder) }
            holder.handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(holder)
                false
            }
        }
    }

    private companion object {
        val thumbs = LruCache<String, Bitmap>(40)
    }
}
