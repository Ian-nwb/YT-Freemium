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
    var onSwipeUpToFullscreen: (() -> Unit)? = null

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

    // The title sits right under the video; pulling it down docks the player too, at the page top
    private val titleHeightPx = 96f * density
    private val swipeUpThresholdPx = 60f * density

    private var startedOnVideo = false
    private var titleConfirmed = false
    private var touchTime = 0L
    private var fullscreenOnRelease = false
    private var trackingPull = false
    private var pullTriggered = false
    private var startX = 0f
    private var startY = 0f

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsTouch && super.dispatchTouchEvent(event)

    /** Delivers an app-generated tap even while docked. */
    fun injectTouch(event: MotionEvent): Boolean = super.dispatchTouchEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pullTriggered = false
            fullscreenOnRelease = false
        }
        if (canPullDownMinimize && onPullDownToMiniPlayer != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    startedOnVideo = startY <= playerBottomPx
                    trackingPull = startedOnVideo ||
                        (scrollY < 24f * density && startY <= playerBottomPx + titleHeightPx)
                    // The comments panel and menus cover the same spots and have their own slide to
                    // close, so ask the page what is really under the finger
                    titleConfirmed = false
                    if (trackingPull) checkTouchedArea(event.downTime)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (trackingPull && !pullTriggered) {
                        val dx = event.x - startX
                        val dy = event.y - startY
                        if (dy > pullThresholdPx && dy > abs(dx) * 1.5f && (startedOnVideo || titleConfirmed)) {
                            takeOver(event)
                            onPullDownToMiniPlayer?.invoke()
                            return true
                        } else if (startedOnVideo && dy < -swipeUpThresholdPx && -dy > abs(dx) * 1.5f) {
                            takeOver(event)
                            fullscreenOnRelease = true
                            return true
                        } else if ((!startedOnVideo && dy < -24f * density) || abs(dx) > 40f * density) {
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
        // The finger is still down after a pull was recognised; the page must not see the rest
        if (pullTriggered) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                pullTriggered = false
                // Going fullscreen sends the page a tap, which must not mix with this finger
                if (fullscreenOnRelease && event.actionMasked == MotionEvent.ACTION_UP) {
                    fullscreenOnRelease = false
                    post { onSwipeUpToFullscreen?.invoke() }
                }
            }
            return true
        }
        return super.onTouchEvent(event)
    }

    private fun checkTouchedArea(downTime: Long) {
        touchTime = downTime
        val js = "window.__ftTouchArea ? window.__ftTouchArea(${startX / width}, ${startY / width}) : 'other'"
        evaluateJavascript(js) { area ->
            if (touchTime != downTime) return@evaluateJavascript
            when (area.trim('"')) {
                "title" -> titleConfirmed = true
                "video" -> Unit
                else -> trackingPull = false
            }
        }
    }

    /** Ends the page's own handling of this touch, so it doesn't also scroll or tap. */
    private fun takeOver(event: MotionEvent) {
        pullTriggered = true
        trackingPull = false
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        super.onTouchEvent(cancel)
        cancel.recycle()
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
