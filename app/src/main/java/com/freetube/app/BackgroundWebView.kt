package com.freetube.app

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.webkit.WebView

/**
 * Custom WebView that keeps Chromium's media renderer active when the Activity is
 * backgrounded or the screen turns off (overrides visibility, screen-state, and focus hooks).
 */
class BackgroundWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    @Volatile
    var keepActive: Boolean = false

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
        // Prevent Chromium from pausing <video> playback when the physical screen turns off
        super.onScreenStateChanged(View.SCREEN_STATE_ON)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(if (keepActive) true else hasWindowFocus)
    }

    override fun onPause() {
        // Intentionally no-op so background & screen-off playback is never paused by lifecycle calls
    }
}
