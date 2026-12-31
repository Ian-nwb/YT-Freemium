package com.freetube.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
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

    /** The finger pulls the player down; everything moves with it until it lets go. */
    interface PullListener {
        fun onPullStart()
        fun onPull(distancePx: Float)
        fun onPullEnd(distancePx: Float, velocityPxPerSecond: Float, cancelled: Boolean)
    }

    var pullListener: PullListener? = null

    /** True while the comments, the description or a menu lies over the page below the video. */
    @Volatile
    var pageCovered: Boolean = false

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
    private val pullStartPx = 14f * density

    // The title sits right under the video; pulling it down docks the player too, at the page top
    private val titleHeightPx = 96f * density
    private val panelEdgePx = 12f * density
    private val swipeUpThresholdPx = 60f * density

    private var startedOnVideo = false
    private var pulling = false
    private var pullFromY = 0f
    private var velocity: VelocityTracker? = null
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

    // Screen coordinates throughout: the view itself moves and shrinks during a pull
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            pullTriggered = false
            fullscreenOnRelease = false
            pulling = false
        }
        if (pulling) return continuePull(event)

        if (canPullDownMinimize && pullListener != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    // Comments and the description lie below the video, so the video can still be
                    // pulled then. Their own handle starts right at its edge and closes just them.
                    startedOnVideo = event.y <= playerBottomPx - if (pageCovered) panelEdgePx else 0f
                    trackingPull = startedOnVideo ||
                        (!pageCovered && scrollY < 24f * density && event.y <= playerBottomPx + titleHeightPx)
                    if (trackingPull) checkTouchedArea(event)
                }
                MotionEvent.ACTION_MOVE -> if (trackingPull) {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (dy > pullStartPx && dy > abs(dx) * 1.5f) {
                        takeOver(event)
                        pulling = true
                        pullFromY = startY + pullStartPx
                        velocity = VelocityTracker.obtain()
                        pullListener?.onPullStart()
                        return true
                    } else if (startedOnVideo && dy < -swipeUpThresholdPx && -dy > abs(dx) * 1.5f) {
                        takeOver(event)
                        fullscreenOnRelease = true
                        return true
                    } else if ((!startedOnVideo && dy < -pullStartPx) || abs(dx) > 40f * density) {
                        trackingPull = false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> trackingPull = false
            }
        } else {
            trackingPull = false
        }
        // The finger is still down after a swipe was recognised; the page must not see the rest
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

    private fun continuePull(event: MotionEvent): Boolean {
        val distance = (event.rawY - pullFromY).coerceAtLeast(0f)
        // The tracker reads view coordinates, which are useless on a moving view
        val onScreen = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
        velocity?.addMovement(onScreen)
        onScreen.recycle()
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> pullListener?.onPull(distance)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tracked = velocity?.run {
                    computeCurrentVelocity(1000)
                    yVelocity
                } ?: 0f
                // On a busy phone a quick flick can arrive as too few points to track
                val lasted = (event.eventTime - event.downTime).coerceAtLeast(1)
                val speed = if (tracked == 0f && lasted < 400) distance * 1000f / lasted else tracked
                // The last movement may have been skipped too; judge by where the finger lifted
                pullListener?.onPull(distance)
                velocity?.recycle()
                velocity = null
                pulling = false
                pullTriggered = false
                pullListener?.onPullEnd(distance, speed, event.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
        return true
    }

    /** Double-checks for a panel that opened a moment ago; [pageCovered] can be slightly behind. */
    private fun checkTouchedArea(event: MotionEvent) {
        val touch = event.downTime
        touchTime = touch
        val js = "!!(window.__ftCovered && window.__ftCovered(${event.x / width}, ${event.y / width}));"
        evaluateJavascript(js) { covered ->
            if (touchTime == touch && covered == "true") trackingPull = false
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
