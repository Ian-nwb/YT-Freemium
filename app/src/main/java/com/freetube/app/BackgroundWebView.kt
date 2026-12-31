package com.freetube.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import kotlin.math.abs

/**
 * Custom WebView that keeps Chromium's media renderer active when backgrounded or screen-off,
 * and supports pulling the video down to dock it into the mini player.
 */
class BackgroundWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    @Volatile
    var keepActive: Boolean = false

    @Volatile
    var canPullDownMinimize: Boolean = false

    var onPullDownToMiniPlayer: (() -> Unit)? = null

    /** While docked the view is only a picture; touches fall through to the mini player bar. */
    var acceptsTouch: Boolean = true

    /** Bottom of the video on screen, so a pull only starts on the player itself. */
    var playerBottomPx: Float = 0f

    /**
     * When this returns true the view keeps its last normal size whatever its parent asks for.
     * YouTube pauses the video when its viewport shrinks, so in picture-in-picture the page must
     * not notice the small window; the picture is scaled to fit instead.
     */
    var holdSize: () -> Boolean = { false }
    private var normalWidth = 0
    private var normalHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        // The window can shrink a moment before Android reports picture-in-picture
        val tiny = width < MIN_NORMAL_WIDTH_DP * density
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

    private val density = context.resources.displayMetrics.density
    private val pullThresholdPx = 85f * density

    private var trackingPull = false
    private var pullTriggered = false
    private var startX = 0f
    private var startY = 0f

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsTouch && super.dispatchTouchEvent(event)

    /** Delivers an app-generated tap even while docked. */
    fun injectTouch(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (canPullDownMinimize && onPullDownToMiniPlayer != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    pullTriggered = false
                    trackingPull = startY <= playerBottomPx
                }
                MotionEvent.ACTION_MOVE -> {
                    if (trackingPull && !pullTriggered) {
                        val dx = event.x - startX
                        val dy = event.y - startY
                        if (dy > pullThresholdPx && dy > abs(dx) * 1.5f) {
                            pullTriggered = true
                            trackingPull = false
                            // Cancel touch in WebView so it doesn't register a stray tap/scroll
                            val cancelEvent = MotionEvent.obtain(event).apply {
                                action = MotionEvent.ACTION_CANCEL
                            }
                            super.onTouchEvent(cancelEvent)
                            cancelEvent.recycle()
                            onPullDownToMiniPlayer?.invoke()
                            return true
                        } else if (dy < -24f * density || abs(dx) > 40f * density) {
                            trackingPull = false
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    trackingPull = false
                }
            }
        } else {
            trackingPull = false
        }
        return super.onTouchEvent(event)
    }

    override fun dispatchWindowVisibilityChanged(visibility: Int) {
        super.dispatchWindowVisibilityChanged(View.VISIBLE)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, View.VISIBLE)
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(View.SCREEN_STATE_ON)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(if (keepActive) true else hasWindowFocus)
    }

    override fun onPause() {
        // Intentionally no-op so background & screen-off playback is never paused
    }

    private companion object {
        const val MIN_NORMAL_WIDTH_DP = 270f
    }
}
