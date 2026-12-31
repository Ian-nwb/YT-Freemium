package com.freetube.app

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.updateLayoutParams
import java.util.concurrent.Executors

/**
 * Fills the player with the tapped video's thumbnail and title right away. The real page needs a
 * moment to load, and an empty screen in between is what makes opening a video feel slow.
 */
class PlayerPlaceholder(
    private val root: View,
    private val player: WebView,
    private val onReady: () -> Unit
) {

    private val image: ImageView = root.findViewById(R.id.ivPlaceholder)
    private val below: View = root.findViewById(R.id.placeholderBelow)
    private val title: TextView = root.findViewById(R.id.tvPlaceholderTitle)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var videoId: String? = null

    val isShown: Boolean get() = root.visibility == View.VISIBLE

    /** [slideUp] plays YouTube's opening motion; the page stays unseen until it has finished. */
    fun show(id: String, videoTitle: String, slideUp: Boolean) {
        main.removeCallbacksAndMessages(null)
        videoId = id
        val width = (root.parent as View).width
        image.updateLayoutParams { height = width * 9 / 16 }
        image.setImageDrawable(null)
        title.text = videoTitle
        below.visibility = View.VISIBLE
        root.visibility = View.VISIBLE
        root.animate().cancel()
        root.alpha = 1f
        root.translationY = 0f
        if (slideUp) {
            player.alpha = 0f
            root.translationY = (root.parent as View).height * 0.9f
            root.animate().translationY(0f).setDuration(260)
                .setInterpolator(DecelerateInterpolator(2f))
                .withEndAction { player.alpha = 1f }
                .start()
        }
        executor.execute {
            val bytes = Thumbnails.fetch(id) ?: return@execute
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
            main.post { if (videoId == id && isShown) image.setImageBitmap(bitmap) }
        }
        val deadline = System.currentTimeMillis() + 6_000
        main.postDelayed(object : Runnable {
            override fun run() {
                if (!isShown) return
                player.evaluateJavascript(READY_JS.replace("ID", id)) { ready ->
                    if (videoId != id || !isShown) return@evaluateJavascript
                    if (ready == "true" || System.currentTimeMillis() > deadline) {
                        // Details are in. The picture stays until playback starts, but not for
                        // long: YouTube may be waiting for a tap on its own play button.
                        below.visibility = View.GONE
                        main.postDelayed({
                            fadeOut()
                            onReady()
                        }, 2500)
                    } else {
                        main.postDelayed(this, 120)
                    }
                }
            }
        }, 120)
    }

    /** The page shows through softly instead of popping in. */
    fun fadeOut() {
        if (!isShown) return
        videoId = null
        main.removeCallbacksAndMessages(null)
        player.alpha = 1f
        root.animate().cancel()
        root.translationY = 0f
        root.animate().alpha(0f).setDuration(180).withEndAction { hide() }.start()
    }

    fun hide() {
        videoId = null
        main.removeCallbacksAndMessages(null)
        root.animate().cancel()
        root.visibility = View.GONE
        root.alpha = 1f
        root.translationY = 0f
        player.alpha = 1f
        image.setImageDrawable(null)
    }

    fun release() {
        hide()
        executor.shutdownNow()
    }

    private companion object {
        const val READY_JS =
            "(function(){var h=document.querySelector('ytm-slim-video-metadata-section-renderer h2');" +
                "return location.search.indexOf('ID')>0&&!!h&&!!h.innerText&&h.innerText!==(window.__ftOldTitle||'');})()"
    }
}
