package com.freetube.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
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

    /** Swiping down leaves fullscreen when the brightness and volume swipes are off. */
    var onSwipeDown: (() -> Unit)? = null
    private var leaving = false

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
        if (!gesturesEnabled || gestureListener == null) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    leaving = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.y - downY
                    // Not from the very top, where a swipe opens the system bars
                    if (downY > height * 0.12f && dy > height * 0.18f && dy > abs(ev.x - downX) * 1.5f) {
                        leaving = true
                        return true
                    }
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastY = ev.y
                isDraggingVertical = false
                isLeftSide = downX < width / 2f
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (dy > touchSlop && dy > dx * 1.5f) {
                    isDraggingVertical = true
                    lastY = ev.y
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingVertical = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (leaving) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                leaving = false
                onSwipeDown?.invoke()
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
