package com.freetube.app

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Fullscreen container that intercepts vertical swipes on the left half (brightness)
 * and right half (volume) while passing normal taps and horizontal drags to the player.
 */
class FullscreenGestureLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    interface GestureListener {
        fun onBrightnessDelta(deltaFraction: Float)
        fun onVolumeDelta(deltaFraction: Float)
        fun onGestureEnd()
    }

    var gestureListener: GestureListener? = null
    var gesturesEnabled: Boolean = false

    /** Dragging the video down shrinks it under the finger and, far enough, docks the mini player. */
    var onPulledDown: (() -> Unit)? = null
    private var pulling = false
    private var pullStartY = 0f
    private var velocity: VelocityTracker? = null

    /** See [BackgroundWebView.holdSize]: fullscreen video must not be resized by picture-in-picture. */
    var holdSize: () -> Boolean = { false }
    private var normalWidth = 0
    private var normalHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val tiny = width < 270f * resources.displayMetrics.density
        if (normalWidth > 0 && (tiny || holdSize())) {
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(normalWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(normalHeight, MeasureSpec.EXACTLY)
            )
            return
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        normalWidth = measuredWidth
        normalHeight = measuredHeight
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop * 2
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var isDraggingVertical = false
    private var isLeftSide = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val gestures = gesturesEnabled && gestureListener != null
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                lastY = ev.y
                isDraggingVertical = false
                pulling = false
                isLeftSide = ev.x < width / 2f
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { track(it, ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.let { track(it, ev) }
                if (ev.pointerCount > 1) return super.onInterceptTouchEvent(ev)
                val dx = abs(ev.rawX - downX)
                val dy = ev.rawY - downY
                if (abs(dy) > touchSlop && abs(dy) > dx * 1.5f) {
                    // With brightness and volume on the sides, only the middle drags the video down.
                    // Never from the very top, where a swipe opens the system bars.
                    val x = downX / width.coerceAtLeast(1)
                    val middle = !gestures || x in 0.33f..0.67f
                    if (dy > 0 && middle && downY > height * 0.12f && onPulledDown != null) {
                        pulling = true
                        pullStartY = ev.rawY
                        animate().cancel()
                        return true
                    }
                    if (gestures) {
                        isDraggingVertical = true
                        lastY = ev.y
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingVertical = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    // The view moves while it is dragged, so speed and distance are measured on the screen
    private fun track(tracker: VelocityTracker, ev: MotionEvent) {
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun pullTo(distance: Float) {
        val progress = (distance / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        pivotX = width / 2f
        pivotY = height.toFloat()
        scaleX = 1f - 0.35f * progress
        scaleY = scaleX
        translationY = distance.coerceAtLeast(0f) * 0.6f
    }

    private fun endPull(ev: MotionEvent) {
        pulling = false
        // From where the finger landed: a quick flick has few events before the drag is recognised
        val distance = ev.rawY - downY
        velocity?.computeCurrentVelocity(1000)
        val speed = velocity?.yVelocity ?: 0f
        val fast = 700f * resources.displayMetrics.density
        val leave = ev.actionMasked == MotionEvent.ACTION_UP &&
            (speed > fast || (distance > height * 0.22f && speed > -fast))
        if (leave) {
            onPulledDown?.invoke()
        } else {
            animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(180).start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pulling) {
            velocity?.let { track(it, event) }
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> pullTo(event.rawY - pullStartY)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endPull(event)
            }
            return true
        }
        if (!isDraggingVertical) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val h = height.coerceAtLeast(1).toFloat()
                val deltaFraction = (lastY - event.y) / (h * 0.7f)
                lastY = event.y
                if (isLeftSide) {
                    gestureListener?.onBrightnessDelta(deltaFraction)
                } else {
                    gestureListener?.onVolumeDelta(deltaFraction)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingVertical = false
                gestureListener?.onGestureEnd()
                return true
            }
        }
        return true
    }
}
