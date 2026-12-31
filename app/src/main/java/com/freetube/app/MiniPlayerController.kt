package com.freetube.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import androidx.core.animation.doOnEnd
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The floating in-app mini player: a rounded card showing the live video that can be dragged to
 * any corner, double-tapped to resize, pushed off the side to tuck away, or thrown down to close.
 *
 * The player view is only ever moved, scaled and clipped. Its layout size never changes, because
 * a real resize makes the YouTube page pause the video.
 */
@SuppressLint("ClickableViewAccessibility")
class MiniPlayerController(
    private val player: BackgroundWebView,
    private val card: View,
    private val topInset: Float,
    private val bottomInset: Float,
    private val onExpand: () -> Unit,
    private val onClose: () -> Unit,
    private val onMoved: (dockedLeft: Boolean) -> Unit
) {
    /** The video's area inside the player view, in px. */
    var videoRegion = RectF()
        set(value) {
            if (value.width() <= 0f || value.height() <= 0f || value == field) return
            field = value
            if (active && animator?.isRunning != true) apply(frame)
        }

    private val density = card.resources.displayMetrics.density
    private val margin = 12f * density
    private val radius = 12f * density
    private val stashPeek = 32f * density
    private val slop = ViewConfiguration.get(card.context).scaledTouchSlop

    private var active = false
    private var large = false
    private var dockLeft = false
    private var dockTop = false
    private var stashed = false
    private var frame = RectF()
    private var animator: ValueAnimator? = null

    private val playPause: ImageButton = card.findViewById(R.id.btnMiniPlayPause)
    private val dimButton = Runnable { playPause.background.mutate().alpha = 0 }

    private val roundedOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val region = Rect().also { videoRegion.roundOut(it) }
            outline.setRoundRect(region, radius / max(player.scaleX, 0.01f))
        }
    }

    // All frames are in the parent's coordinates; its padding holds the system bars
    private val parent get() = card.parent as View
    private val areaLeft get() = parent.paddingLeft.toFloat()
    private val areaRight get() = (parent.width - parent.paddingRight).toFloat()
    private val areaTop get() = parent.paddingTop + topInset
    private val areaBottom get() = parent.height - parent.paddingBottom - bottomInset

    private fun pageFrame() = RectF(videoRegion).apply { offset(player.left.toFloat(), player.top.toFloat()) }

    init {
        player.outlineProvider = null
        val gestures = GestureDetector(card.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (stashed) unstash() else onExpand()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (stashed) unstash() else {
                    large = !large
                    settle()
                }
                return true
            }
        })

        var downX = 0f
        var downY = 0f
        var start = RectF()
        var dragging = false
        card.setOnTouchListener { _, e ->
            gestures.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    start = RectF(frame)
                    dragging = false
                    showButton()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        animator?.cancel()
                    }
                    if (dragging) apply(RectF(start).apply { offset(dx, dy) })
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) drop()
            }
            true
        }
    }

    /** Shrinks the player from the watch page into the card. */
    fun show(animate: Boolean) {
        active = true
        stashed = false
        card.visibility = View.VISIBLE
        player.outlineProvider = roundedOutline
        player.clipToOutline = true
        showButton()
        if (animate) apply(pageFrame())
        settle(animate)
    }

    /** Puts the player back to normal, growing out of the card when [animate] is set. */
    fun hide(animate: Boolean) {
        if (!active) {
            reset()
            return
        }
        active = false
        card.visibility = View.GONE
        if (animate) moveTo(pageFrame()) { if (!active) reset() } else reset()
    }

    /** Fills a picture-in-picture window with just the video. */
    fun fillWindow(width: Float, height: Float) {
        animator?.cancel()
        card.visibility = View.GONE
        player.clipToOutline = false
        player.outlineProvider = null
        val scale = max(width / videoRegion.width(), height / videoRegion.height())
        place(scale, width / 2f, height / 2f)
    }

    /** Undoes [fillWindow]. */
    fun leaveWindow() {
        if (active) show(animate = false) else reset()
    }

    /** Re-anchors the card after its surroundings changed size. */
    fun relayout() {
        if (active && !stashed) settle(animate = false)
    }

    fun setPlaying(playing: Boolean) {
        playPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    fun release() {
        animator?.cancel()
        card.removeCallbacks(dimButton)
    }

    // The round backing fades after a moment, leaving only the icon
    private fun showButton() {
        playPause.background.mutate().alpha = 255
        card.removeCallbacks(dimButton)
        card.postDelayed(dimButton, 3000)
    }

    private fun cardWidth(): Float {
        val room = minOf(areaRight - areaLeft, parent.height.toFloat()) - margin * 2
        return if (large) room else minOf(room, 212f * density)
    }

    private fun settle(animate: Boolean = true) {
        val w = cardWidth()
        val h = w * 9f / 16f
        val left = if (dockLeft) areaLeft + margin else areaRight - margin - w
        val top = if (dockTop) areaTop + margin else areaBottom - margin - h
        val target = RectF(left, top, left + w, top + h)
        onMoved(dockLeft)
        if (animate) moveTo(target) else {
            animator?.cancel()
            apply(target)
        }
    }

    private fun drop() {
        val offLeft = (areaLeft - frame.left) / frame.width()
        val offRight = (frame.right - areaRight) / frame.width()
        when {
            frame.centerY() > areaBottom -> onClose()
            offLeft > 0.4f || offRight > 0.4f -> stash(left = offLeft > offRight)
            else -> {
                stashed = false
                dockLeft = frame.centerX() < parent.width / 2f
                dockTop = frame.centerY() < parent.height / 2f
                settle()
            }
        }
    }

    private fun stash(left: Boolean) {
        stashed = true
        dockLeft = left
        val x = if (left) areaLeft + stashPeek - frame.width() else areaRight - stashPeek
        val top = frame.top.coerceIn(
            areaTop + margin,
            max(areaTop + margin, areaBottom - margin - frame.height())
        )
        onMoved(dockLeft)
        moveTo(RectF(x, top, x + frame.width(), top + frame.height()))
    }

    private fun unstash() {
        stashed = false
        dockTop = frame.centerY() < parent.height / 2f
        settle()
    }

    private fun moveTo(target: RectF, onEnd: () -> Unit = {}) {
        animator?.cancel()
        val from = RectF(frame)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val t = it.animatedValue as Float
                apply(
                    RectF(
                        from.left + (target.left - from.left) * t,
                        from.top + (target.top - from.top) * t,
                        from.right + (target.right - from.right) * t,
                        from.bottom + (target.bottom - from.bottom) * t
                    )
                )
            }
            var cancelled = false
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            })
            doOnEnd { if (!cancelled) onEnd() }
            start()
        }
    }

    private fun apply(target: RectF) {
        frame = RectF(target)
        if (videoRegion.isEmpty) return
        val w = target.width().roundToInt()
        val h = target.height().roundToInt()
        card.layoutParams.let {
            if (it.width != w || it.height != h) {
                it.width = w
                it.height = h
                card.layoutParams = it as ViewGroup.LayoutParams
            }
        }
        card.translationX = target.left - card.left
        card.translationY = target.top - card.top
        val scale = minOf(target.width() / videoRegion.width(), target.height() / videoRegion.height())
        place(scale, target.centerX(), target.centerY())
        player.invalidateOutline()
    }

    /** Scales the player and centres its video region on a point of the parent. */
    private fun place(scale: Float, centerX: Float, centerY: Float) {
        player.pivotX = 0f
        player.pivotY = 0f
        player.scaleX = scale
        player.scaleY = scale
        player.translationX = centerX - videoRegion.centerX() * scale - player.left
        player.translationY = centerY - videoRegion.centerY() * scale - player.top
        player.clipBounds = Rect().also { videoRegion.roundOut(it) }
    }

    private fun reset() {
        animator?.cancel()
        player.clipToOutline = false
        player.outlineProvider = null
        player.clipBounds = null
        player.scaleX = 1f
        player.scaleY = 1f
        player.translationX = 0f
        player.translationY = 0f
    }
}
