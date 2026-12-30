package com.freetube.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var webView: BackgroundWebView
    private lateinit var browseWebView: WebView
    private lateinit var miniPlayerBar: LinearLayout
    private lateinit var ivMiniThumb: ImageView
    private lateinit var miniTextArea: LinearLayout
    private lateinit var tvMiniTitle: TextView
    private lateinit var tvMiniSubtitle: TextView
    private lateinit var btnMiniPlayPause: ImageButton
    private lateinit var btnMiniClose: ImageButton
    private lateinit var fullscreenContainer: FullscreenGestureLayout
    private lateinit var tvGestureHud: TextView
    private lateinit var btnFullscreenLock: ImageButton
    private lateinit var fabDownload: FloatingActionButton
    private lateinit var tvModeBadge: TextView
    private lateinit var touchLockOverlay: FrameLayout
    private lateinit var btnUnlockTouch: MaterialButton

    private lateinit var audioManager: AudioManager
    private lateinit var powerManager: PowerManager
    private val uiHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newSingleThreadExecutor()
    private val hideHudRunnable = Runnable { tvGestureHud.visibility = View.GONE }
    private val hideUnlockBtnRunnable = Runnable { btnUnlockTouch.visibility = View.GONE }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && isPlaying) {
                webView.keepActive = true
                webView.onResume()
                webView.resumeTimers()
                uiHandler.postDelayed({
                    webView.evaluateJavascript("window.__ftOnScreenOff && window.__ftOnScreenOff();", null)
                }, 120)
                uiHandler.postDelayed({
                    webView.evaluateJavascript("window.__ftOnScreenOff && window.__ftOnScreenOff();", null)
                }, 480)
            }
        }
    }

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentUrl: String = HOME_URL
    private var currentTitle: String = "FreeTube"
    private var isPlaying: Boolean = false
    private var serviceStarted: Boolean = false
    private var isTouchLocked: Boolean = false
    private var isWebFullscreen: Boolean = false
    private var isInAppMiniPlayer: Boolean = false
    private var browseLoaded: Boolean = false
    private var lastMiniThumbVideoId: String? = null

    private var playbackMode: String = MODE_NORMAL
    private var defaultQuality: String = QUALITY_AUTO
    private var loopEnabled: Boolean = false
    private var autoPipEnabled: Boolean = true
    private var hideShortsEnabled: Boolean = false
    private var hideCommentsEnabled: Boolean = false
    private var hideRelatedEnabled: Boolean = false
    private var autoSkipAdsEnabled: Boolean = true
    private var noIdlePauseEnabled: Boolean = true
    private var swipeGesturesEnabled: Boolean = true
    private var screenLockFeatureEnabled: Boolean = true
    private var audioFxEnabled: Boolean = false
    private var eqPreset: String = EQ_FLAT
    private var volumeBoost: Float = 1.0f
    private var startPage: String = START_HOME
    private var playbackSpeed: Float = 1.0f

    private var brightnessLevel: Float = -1f
    private var volumeFraction: Float = -1f

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* handled gracefully */ }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioManager = getSystemService(AudioManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        webView = findViewById(R.id.webView)
        browseWebView = findViewById(R.id.browseWebView)
        miniPlayerBar = findViewById(R.id.miniPlayerBar)
        ivMiniThumb = findViewById(R.id.ivMiniThumb)
        miniTextArea = findViewById(R.id.miniTextArea)
        tvMiniTitle = findViewById(R.id.tvMiniTitle)
        tvMiniSubtitle = findViewById(R.id.tvMiniSubtitle)
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause)
        btnMiniClose = findViewById(R.id.btnMiniClose)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        tvGestureHud = findViewById(R.id.tvGestureHud)
        btnFullscreenLock = findViewById(R.id.btnFullscreenLock)
        fabDownload = findViewById(R.id.fabDownload)
        tvModeBadge = findViewById(R.id.tvModeBadge)
        touchLockOverlay = findViewById(R.id.touchLockOverlay)
        btnUnlockTouch = findViewById(R.id.btnUnlockTouch)

        val screenFilter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenOffReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOffReceiver, screenFilter)
        }

        loadPreferences()
        requestRuntimePermissions()
        setupWebView()
        setupBrowseWebView()
        setupMiniPlayer()
        setupFullscreenGestures()
        setupTouchLock()
        setupControls()
        setupBackNavigation()
        registerServiceListeners()
        updateFloatingControlsVisibility()

        val incomingUrl = extractIncomingUrl(intent)
        if (incomingUrl != null) {
            webView.loadUrl(incomingUrl)
        } else {
            webView.loadUrl(resolveStartPageUrl())
            if (startPage == START_DOWNLOADS) {
                startActivity(Intent(this, DownloadsActivity::class.java))
            }
        }
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        playbackMode = prefs.getString(KEY_PLAYBACK_MODE, MODE_NORMAL) ?: MODE_NORMAL
        defaultQuality = prefs.getString(KEY_DEFAULT_QUALITY, QUALITY_AUTO) ?: QUALITY_AUTO
        loopEnabled = prefs.getBoolean(KEY_LOOP, false)
        autoPipEnabled = prefs.getBoolean(KEY_AUTO_PIP, true)
        hideShortsEnabled = prefs.getBoolean(KEY_HIDE_SHORTS, false)
        hideCommentsEnabled = prefs.getBoolean(KEY_HIDE_COMMENTS, false)
        hideRelatedEnabled = prefs.getBoolean(KEY_HIDE_RELATED, false)
        autoSkipAdsEnabled = prefs.getBoolean(KEY_AUTO_SKIP_ADS, true)
        noIdlePauseEnabled = prefs.getBoolean(KEY_NO_IDLE_PAUSE, true)
        swipeGesturesEnabled = prefs.getBoolean(KEY_SWIPE_GESTURES, true)
        screenLockFeatureEnabled = prefs.getBoolean(KEY_SCREEN_LOCK_ENABLED, true)
        audioFxEnabled = prefs.getBoolean(KEY_AUDIO_FX_ENABLED, false)
        eqPreset = prefs.getString(KEY_EQ_PRESET, EQ_FLAT) ?: EQ_FLAT
        volumeBoost = prefs.getFloat(KEY_VOLUME_BOOST, 1.0f)
        startPage = prefs.getString(KEY_START_PAGE, START_HOME) ?: START_HOME
        playbackSpeed = prefs.getFloat(KEY_SPEED, 1.0f)
    }

    private fun savePreferences() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(KEY_PLAYBACK_MODE, playbackMode)
            .putString(KEY_DEFAULT_QUALITY, defaultQuality)
            .putBoolean(KEY_LOOP, loopEnabled)
            .putBoolean(KEY_AUTO_PIP, autoPipEnabled)
            .putBoolean(KEY_HIDE_SHORTS, hideShortsEnabled)
            .putBoolean(KEY_HIDE_COMMENTS, hideCommentsEnabled)
            .putBoolean(KEY_HIDE_RELATED, hideRelatedEnabled)
            .putBoolean(KEY_AUTO_SKIP_ADS, autoSkipAdsEnabled)
            .putBoolean(KEY_NO_IDLE_PAUSE, noIdlePauseEnabled)
            .putBoolean(KEY_SWIPE_GESTURES, swipeGesturesEnabled)
            .putBoolean(KEY_SCREEN_LOCK_ENABLED, screenLockFeatureEnabled)
            .putBoolean(KEY_AUDIO_FX_ENABLED, audioFxEnabled)
            .putString(KEY_EQ_PRESET, eqPreset)
            .putFloat(KEY_VOLUME_BOOST, volumeBoost)
            .putString(KEY_START_PAGE, startPage)
            .putFloat(KEY_SPEED, playbackSpeed)
            .apply()
    }

    private fun resolveStartPageUrl(): String {
        return when (startPage) {
            START_SUBS -> "https://m.youtube.com/feed/subscriptions"
            START_SEARCH -> "https://m.youtube.com/results?search_query="
            else -> HOME_URL
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingUrl(intent)?.let { url ->
            exitInAppMiniPlayer(loadNewUrl = url)
        }
    }

    private fun extractIncomingUrl(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
            val match = URL_REGEX.find(shared)?.value ?: return null
            val cleaned = match.trimEnd('.', ',', ')', ']', '>', '"', '\'')
            return if (cleaned.startsWith("https://") || cleaned.startsWith("http://")) cleaned else null
        }
        val data = intent.data ?: return null
        val url = data.toString()
        return if (url.startsWith("https://") || url.startsWith("http://")) url else null
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun setupFullscreenGestures() {
        fullscreenContainer.gesturesEnabled = swipeGesturesEnabled
        fullscreenContainer.gestureListener = object : FullscreenGestureLayout.GestureListener {
            override fun onBrightnessDelta(deltaFraction: Float) {
                if (brightnessLevel < 0f) {
                    val cur = window.attributes.screenBrightness
                    brightnessLevel = if (cur in 0f..1f) {
                        cur
                    } else {
                        try {
                            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                        } catch (_: Exception) {
                            0.5f
                        }
                    }
                }
                brightnessLevel = (brightnessLevel + deltaFraction).coerceIn(0.05f, 1.0f)
                val lp = window.attributes
                lp.screenBrightness = brightnessLevel
                window.attributes = lp
                showGestureHud("Brightness ${(brightnessLevel * 100).roundToInt()}%")
            }

            override fun onVolumeDelta(deltaFraction: Float) {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                if (volumeFraction < 0f) {
                    volumeFraction = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / maxVol.toFloat()
                }
                volumeFraction = (volumeFraction + deltaFraction).coerceIn(0f, 1f)
                val targetVol = (volumeFraction * maxVol).roundToInt().coerceIn(0, maxVol)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                showGestureHud("Volume ${(volumeFraction * 100).roundToInt()}%")
            }

            override fun onGestureEnd() {
                volumeFraction = -1f
                uiHandler.removeCallbacks(hideHudRunnable)
                uiHandler.postDelayed(hideHudRunnable, 900)
            }
        }
    }

    private fun showGestureHud(text: String) {
        uiHandler.removeCallbacks(hideHudRunnable)
        tvGestureHud.text = text
        tvGestureHud.visibility = View.VISIBLE
    }

    private fun setupTouchLock() {
        btnFullscreenLock.setOnClickListener {
            if (screenLockFeatureEnabled) enableTouchLock()
        }

        touchLockOverlay.setOnClickListener {
            btnUnlockTouch.visibility = View.VISIBLE
            uiHandler.removeCallbacks(hideUnlockBtnRunnable)
            uiHandler.postDelayed(hideUnlockBtnRunnable, 2500)
        }

        btnUnlockTouch.setOnClickListener {
            disableTouchLock()
        }
    }

    private fun enableTouchLock() {
        if (!screenLockFeatureEnabled) return
        isTouchLocked = true
        touchLockOverlay.visibility = View.VISIBLE
        btnUnlockTouch.visibility = View.VISIBLE
        updateFloatingControlsVisibility()
        uiHandler.removeCallbacks(hideUnlockBtnRunnable)
        uiHandler.postDelayed(hideUnlockBtnRunnable, 2000)
        Toast.makeText(this, "Screen locked — tap anywhere to show Unlock", Toast.LENGTH_SHORT).show()
    }

    private fun disableTouchLock() {
        isTouchLocked = false
        uiHandler.removeCallbacks(hideUnlockBtnRunnable)
        touchLockOverlay.visibility = View.GONE
        btnUnlockTouch.visibility = View.GONE
        updateFloatingControlsVisibility()
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).roundToInt()

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupBrowseWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(browseWebView, true)
        }

        browseWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        browseWebView.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun onVideoSelected(url: String) {
                    runOnUiThread {
                        if (url.startsWith("https://") || url.startsWith("http://")) {
                            exitInAppMiniPlayer(loadNewUrl = url)
                        }
                    }
                }
            },
            "FreeTubeBrowse"
        )

        browseWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "intent" || scheme == "vnd.youtube") return true
                val urlStr = uri.toString()
                if (isVideoUrl(urlStr)) {
                    exitInAppMiniPlayer(loadNewUrl = urlStr)
                    return true
                }
                val host = uri.host?.lowercase() ?: return false
                val stayInApp = host.endsWith("youtube.com") ||
                    host == "youtu.be" ||
                    host.endsWith("google.com") ||
                    host.endsWith("gstatic.com")
                if (stayInApp) return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    false
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                injectBrowseScripts()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectBrowseScripts()
            }
        }
    }

    private fun injectBrowseScripts() {
        browseWebView.evaluateJavascript(PlaybackBridge.buildBrowseFilterJs(hideShortsEnabled), null)
        browseWebView.evaluateJavascript(BROWSE_INTERCEPT_JS, null)
    }

    private fun setupMiniPlayer() {
        webView.onPullDownToMiniPlayer = {
            if (!isInAppMiniPlayer && isVideoUrl(currentUrl)) {
                enterInAppMiniPlayer()
            }
        }

        miniPlayerBar.setOnClickListener { exitInAppMiniPlayer() }
        miniTextArea.setOnClickListener { exitInAppMiniPlayer() }
        ivMiniThumb.setOnClickListener { exitInAppMiniPlayer() }

        btnMiniPlayPause.setOnClickListener {
            webView.onResume()
            webView.resumeTimers()
            webView.evaluateJavascript("window.__ftToggle && window.__ftToggle();", null)
        }

        btnMiniClose.setOnClickListener {
            closeInAppMiniPlayer()
        }
    }

    private fun enterInAppMiniPlayer() {
        if (isInAppMiniPlayer || !isVideoUrl(currentUrl) || customView != null) return
        isInAppMiniPlayer = true

        // Keep webView full-size (never resize!) so Chromium & YouTube never pause or shrink the video
        webView.keepActive = isPlaying
        webView.onResume()
        webView.resumeTimers()
        webView.evaluateJavascript("window.__ftResetPullTouch && window.__ftResetPullTouch();", null)

        if (!browseLoaded) {
            browseLoaded = true
            browseWebView.loadUrl(HOME_URL)
        } else {
            injectBrowseScripts()
        }

        browseWebView.visibility = View.VISIBLE
        miniPlayerBar.visibility = View.VISIBLE
        updateMiniPlayerUi()
        updateFloatingControlsVisibility()
    }

    private fun exitInAppMiniPlayer(loadNewUrl: String? = null) {
        if (!isInAppMiniPlayer) {
            if (loadNewUrl != null) webView.loadUrl(loadNewUrl)
            return
        }
        isInAppMiniPlayer = false

        miniPlayerBar.visibility = View.GONE
        browseWebView.visibility = View.GONE
        webView.requestFocus()

        if (loadNewUrl != null) {
            webView.loadUrl(loadNewUrl)
        }
        updateFloatingControlsVisibility()
    }

    private fun closeInAppMiniPlayer() {
        val browseUrl = browseWebView.url
        webView.evaluateJavascript("window.__ftPause && window.__ftPause();", null)
        exitInAppMiniPlayer(
            loadNewUrl = if (!browseUrl.isNullOrBlank() && browseUrl.startsWith("https://")) browseUrl else HOME_URL
        )
    }

    private fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = Uri.parse(url)
            val v = uri.getQueryParameter("v")
            if (!v.isNullOrBlank()) return v
            val segs = uri.pathSegments
            if (segs.size >= 2 && segs[0] == "shorts") return segs[1]
            if (uri.host == "youtu.be" && segs.isNotEmpty()) return segs[0]
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun updateMiniPlayerUi() {
        if (!isInAppMiniPlayer) return
        tvMiniTitle.text = currentTitle
        tvMiniSubtitle.text = if (isPlaying) "Playing • Tap to expand" else "Paused • Tap to expand"
        btnMiniPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)

        val videoId = extractVideoId(currentUrl)
        if (videoId != null && videoId != lastMiniThumbVideoId) {
            lastMiniThumbVideoId = videoId
            thumbExecutor.execute {
                val bmp = try {
                    val conn = URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 4000
                    conn.readTimeout = 4000
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                } catch (_: Exception) {
                    null
                }
                if (bmp != null) {
                    runOnUiThread {
                        if (lastMiniThumbVideoId == videoId) {
                            ivMiniThumb.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }
    }

    private fun isFullscreenNow(): Boolean {
        val landscapeVideo =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                isVideoUrl(currentUrl) && !isInAppMiniPlayer
        return customView != null || isWebFullscreen || landscapeVideo
    }

    private fun updateFloatingControlsVisibility() {
        val fs = isFullscreenNow()
        webView.canPullDownMinimize = isVideoUrl(currentUrl) &&
            !isInAppMiniPlayer &&
            !fs &&
            !isInPictureInPictureMode &&
            !isTouchLocked

        if (fs || isInPictureInPictureMode || isTouchLocked) {
            fabDownload.visibility = View.GONE
            tvModeBadge.visibility = View.GONE
        } else {
            val fabLp = fabDownload.layoutParams as FrameLayout.LayoutParams
            val targetBottom = dpToPx(if (isInAppMiniPlayer) 88 else 72)
            if (fabLp.bottomMargin != targetBottom) {
                fabLp.bottomMargin = targetBottom
                fabDownload.layoutParams = fabLp
            }
            fabDownload.visibility = View.VISIBLE
            updateModeBadge()
        }

        val showFsLock = (customView != null || isWebFullscreen) &&
            screenLockFeatureEnabled &&
            !isTouchLocked &&
            !isInPictureInPictureMode
        btnFullscreenLock.visibility = if (showFsLock) View.VISIBLE else View.GONE
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        val bridge = PlaybackBridge(
            onPlaybackChanged = { playing, title, url, positionMs, durationMs, speed ->
                runOnUiThread {
                    isPlaying = playing
                    webView.keepActive = playing
                    currentTitle = title
                    currentUrl = url
                    updateMiniPlayerUi()
                    if (playing || serviceStarted) {
                        syncPlaybackService(playing, title, url, positionMs, durationMs, speed)
                    }
                }
            },
            onUrlChanged = { url, title ->
                runOnUiThread {
                    currentUrl = url
                    currentTitle = title
                    updateMiniPlayerUi()
                    updateFloatingControlsVisibility()
                }
            },
            onVideoEnded = {
                runOnUiThread {
                    if (PlaybackService.sleepOnTrackEnd) {
                        val intent = Intent(this, PlaybackService::class.java).apply {
                            action = PlaybackService.ACTION_VIDEO_ENDED
                        }
                        ContextCompat.startForegroundService(this, intent)
                    }
                }
            },
            onTapRequested = { normX, normY ->
                runOnUiThread {
                    dispatchNativeTap(normX, normY)
                }
            },
            onFullscreenChanged = { isFs ->
                runOnUiThread {
                    isWebFullscreen = isFs
                    updateFloatingControlsVisibility()
                }
            }
        )
        webView.addJavascriptInterface(bridge, PlaybackBridge.BRIDGE_NAME)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "intent" || scheme == "vnd.youtube") return true
                val host = uri.host?.lowercase() ?: return false
                val stayInApp = host.endsWith("youtube.com") ||
                    host == "youtu.be" ||
                    host.endsWith("google.com") ||
                    host.endsWith("gstatic.com") ||
                    host.endsWith("googlevideo.com") ||
                    host.endsWith("ytimg.com") ||
                    host.endsWith("doubleclick.net") ||
                    host.endsWith("googleadservices.com")

                if (stayInApp) return false

                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    false
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                url?.let { currentUrl = it }
                injectBackgroundScript()
                updateFloatingControlsVisibility()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                url?.let { currentUrl = it }
                injectBackgroundScript()
                updateFloatingControlsVisibility()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view)
                fullscreenContainer.visibility = View.VISIBLE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                setFullscreenSystemBars(true)
                updateFloatingControlsVisibility()
            }

            override fun onHideCustomView() {
                customView?.let { fullscreenContainer.removeView(it) }
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                fullscreenContainer.visibility = View.GONE
                tvGestureHud.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                setFullscreenSystemBars(false)
                updateFloatingControlsVisibility()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateFloatingControlsVisibility()
    }

    private fun dispatchNativeTap(normX: Float, normY: Float) {
        val targetView: View = if (customView != null) fullscreenContainer else webView
        val w = targetView.width
        val h = targetView.height
        if (w <= 0 || h <= 0) return

        val x = (normX.coerceIn(0.01f, 0.99f) * w)
        val y = (normY.coerceIn(0.01f, 0.99f) * h)
        val downTime = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        targetView.dispatchTouchEvent(down)
        down.recycle()

        uiHandler.postDelayed({
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0)
            targetView.dispatchTouchEvent(up)
            up.recycle()
        }, 45)
    }

    private fun injectBackgroundScript() {
        webView.evaluateJavascript(PlaybackBridge.BACKGROUND_PLAY_JS, null)
        applyConfigToWebView()
    }

    private fun applyConfigToWebView() {
        val js = "window.__ftApplyConfig && window.__ftApplyConfig(" +
            "'$playbackMode', '$defaultQuality', $loopEnabled, $playbackSpeed, " +
            "$hideShortsEnabled, $hideCommentsEnabled, $hideRelatedEnabled, " +
            "$autoSkipAdsEnabled, $noIdlePauseEnabled, " +
            "$audioFxEnabled, '$eqPreset', $volumeBoost);"
        webView.evaluateJavascript(js, null)
    }

    private fun updateModeBadge() {
        if (isFullscreenNow() || isInPictureInPictureMode || isTouchLocked) {
            tvModeBadge.visibility = View.GONE
            return
        }
        val parts = mutableListOf<String>()
        when (playbackMode) {
            MODE_AUDIO_ONLY -> parts.add("Audio Only")
            MODE_VIDEO_ONLY -> parts.add("Video Only")
        }
        if (audioFxEnabled && volumeBoost > 1.01f) {
            parts.add("Boost ${(volumeBoost * 100).roundToInt()}%")
        }
        if (loopEnabled) parts.add("Loop")
        val sleepLabel = PlaybackService.getSleepTimerLabel()
        if (sleepLabel != "Off") parts.add("Sleep: $sleepLabel")

        if (parts.isEmpty()) {
            tvModeBadge.visibility = View.GONE
        } else {
            tvModeBadge.text = parts.joinToString(" • ")
            tvModeBadge.visibility = View.VISIBLE
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (autoPipEnabled &&
            powerManager.isInteractive &&
            isPlaying &&
            playbackMode != MODE_AUDIO_ONLY &&
            isVideoUrl(currentUrl) &&
            !isInPictureInPictureMode &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {}
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        updateFloatingControlsVisibility()
    }

    private fun setFullscreenSystemBars(hide: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hide) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun isVideoUrl(url: String): Boolean {
        val path = try { Uri.parse(url).path } catch (_: Exception) { null } ?: return false
        return path.startsWith("/watch") || path.startsWith("/shorts/")
    }

    private fun isPlaylistUrl(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            !uri.getQueryParameter("list").isNullOrBlank() ||
                (uri.path?.startsWith("/playlist") == true)
        } catch (_: Exception) {
            false
        }
    }

    private fun setupControls() {
        fabDownload.setOnClickListener { showOptionsSheet() }
        tvModeBadge.setOnClickListener { showOptionsSheet() }
    }

    private fun showOptionsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_download, null)
        dialog.setContentView(view)

        val chipGroupMode = view.findViewById<ChipGroup>(R.id.chipGroupMode)
        val chipGroupDefaultQuality = view.findViewById<ChipGroup>(R.id.chipGroupDefaultQuality)
        val chipTouchLock = view.findViewById<Chip>(R.id.chipTouchLock)
        val chipInAppMini = view.findViewById<Chip>(R.id.chipInAppMini)
        val chipMiniPlayer = view.findViewById<Chip>(R.id.chipMiniPlayer)
        val chipScreenLockFeature = view.findViewById<Chip>(R.id.chipScreenLockFeature)
        val chipSwipeGestures = view.findViewById<Chip>(R.id.chipSwipeGestures)
        val chipAudioFx = view.findViewById<Chip>(R.id.chipAudioFx)
        val chipLoop = view.findViewById<Chip>(R.id.chipLoop)
        val chipAutoPip = view.findViewById<Chip>(R.id.chipAutoPip)
        val chipAutoSkipAds = view.findViewById<Chip>(R.id.chipAutoSkipAds)
        val chipNoIdlePause = view.findViewById<Chip>(R.id.chipNoIdlePause)
        val chipHideShorts = view.findViewById<Chip>(R.id.chipHideShorts)
        val chipHideComments = view.findViewById<Chip>(R.id.chipHideComments)
        val chipHideRelated = view.findViewById<Chip>(R.id.chipHideRelated)

        val audioFxSection = view.findViewById<LinearLayout>(R.id.audioFxSection)
        val chipGroupEq = view.findViewById<ChipGroup>(R.id.chipGroupEq)
        val chipGroupBoost = view.findViewById<ChipGroup>(R.id.chipGroupBoost)

        val chipGroupSpeed = view.findViewById<ChipGroup>(R.id.chipGroupSpeed)
        val tvSleepLabel = view.findViewById<TextView>(R.id.tvSleepLabel)
        val chipGroupSleep = view.findViewById<ChipGroup>(R.id.chipGroupSleep)
        val chipGroupStartPage = view.findViewById<ChipGroup>(R.id.chipGroupStartPage)

        val downloadSection = view.findViewById<LinearLayout>(R.id.downloadSection)
        val singleDownloadRow = view.findViewById<LinearLayout>(R.id.singleDownloadRow)
        val playlistDownloadRow = view.findViewById<LinearLayout>(R.id.playlistDownloadRow)
        val tvTitle = view.findViewById<TextView>(R.id.tvSheetTitle)
        val btnMp3 = view.findViewById<MaterialButton>(R.id.btnDownloadMp3)
        val btnMp4 = view.findViewById<MaterialButton>(R.id.btnDownloadMp4)
        val btnPlaylistMp3 = view.findViewById<MaterialButton>(R.id.btnPlaylistMp3)
        val btnPlaylistMp4 = view.findViewById<MaterialButton>(R.id.btnPlaylistMp4)
        val chipGroupQuality = view.findViewById<ChipGroup>(R.id.chipGroupQuality)

        val btnOpenLibrary = view.findViewById<MaterialButton>(R.id.btnOpenLibrary)
        val btnUpdate = view.findViewById<TextView>(R.id.btnUpdateEngine)

        // 1. Play Mode
        chipGroupMode.check(
            when (playbackMode) {
                MODE_AUDIO_ONLY -> R.id.chipModeAudioOnly
                MODE_VIDEO_ONLY -> R.id.chipModeVideoOnly
                else -> R.id.chipModeNormal
            }
        )
        chipGroupMode.setOnCheckedStateChangeListener { _, checkedIds ->
            val selectedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val newMode = when (selectedId) {
                R.id.chipModeAudioOnly -> MODE_AUDIO_ONLY
                R.id.chipModeVideoOnly -> MODE_VIDEO_ONLY
                else -> MODE_NORMAL
            }
            if (newMode != playbackMode) {
                playbackMode = newMode
                savePreferences()
                applyConfigToWebView()
                updateFloatingControlsVisibility()
            }
        }

        // 2. Default Video Quality Lock
        chipGroupDefaultQuality.check(
            when (defaultQuality) {
                QUALITY_360 -> R.id.chipQ360
                QUALITY_480 -> R.id.chipQ480
                QUALITY_720 -> R.id.chipQ720
                QUALITY_1080 -> R.id.chipQ1080
                else -> R.id.chipQAuto
            }
        )
        chipGroupDefaultQuality.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            defaultQuality = when (id) {
                R.id.chipQ360 -> QUALITY_360
                R.id.chipQ480 -> QUALITY_480
                R.id.chipQ720 -> QUALITY_720
                R.id.chipQ1080 -> QUALITY_1080
                else -> QUALITY_AUTO
            }
            savePreferences()
            applyConfigToWebView()
        }

        // 3. Controls & Distraction Filters
        chipTouchLock.visibility = if (screenLockFeatureEnabled) View.VISIBLE else View.GONE
        chipTouchLock.setOnClickListener {
            dialog.dismiss()
            enableTouchLock()
        }

        chipInAppMini.visibility = if (isVideoUrl(currentUrl) && !isInAppMiniPlayer) View.VISIBLE else View.GONE
        chipInAppMini.setOnClickListener {
            dialog.dismiss()
            enterInAppMiniPlayer()
        }

        chipMiniPlayer.setOnClickListener {
            dialog.dismiss()
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                try {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                    enterPictureInPictureMode(params)
                } catch (_: Exception) {
                    Toast.makeText(this, "Mini Player not available right now", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Picture-in-Picture not supported on this device", Toast.LENGTH_SHORT).show()
            }
        }

        chipScreenLockFeature.isChecked = screenLockFeatureEnabled
        chipScreenLockFeature.setOnCheckedChangeListener { _, checked ->
            screenLockFeatureEnabled = checked
            chipTouchLock.visibility = if (checked) View.VISIBLE else View.GONE
            if (!checked && isTouchLocked) {
                disableTouchLock()
            }
            savePreferences()
            updateFloatingControlsVisibility()
        }

        chipSwipeGestures.isChecked = swipeGesturesEnabled
        chipSwipeGestures.setOnCheckedChangeListener { _, checked ->
            swipeGesturesEnabled = checked
            fullscreenContainer.gesturesEnabled = checked
            savePreferences()
        }

        chipAudioFx.isChecked = audioFxEnabled
        audioFxSection.visibility = if (audioFxEnabled) View.VISIBLE else View.GONE
        chipAudioFx.setOnCheckedChangeListener { _, checked ->
            audioFxEnabled = checked
            audioFxSection.visibility = if (checked) View.VISIBLE else View.GONE
            savePreferences()
            applyConfigToWebView()
            updateFloatingControlsVisibility()
        }

        chipLoop.isChecked = loopEnabled
        chipLoop.setOnCheckedChangeListener { _, checked ->
            loopEnabled = checked
            savePreferences()
            applyConfigToWebView()
            updateFloatingControlsVisibility()
        }

        chipAutoPip.isChecked = autoPipEnabled
        chipAutoPip.setOnCheckedChangeListener { _, checked ->
            autoPipEnabled = checked
            savePreferences()
        }

        chipAutoSkipAds.isChecked = autoSkipAdsEnabled
        chipAutoSkipAds.setOnCheckedChangeListener { _, checked ->
            autoSkipAdsEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        chipNoIdlePause.isChecked = noIdlePauseEnabled
        chipNoIdlePause.setOnCheckedChangeListener { _, checked ->
            noIdlePauseEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        chipHideShorts.isChecked = hideShortsEnabled
        chipHideShorts.setOnCheckedChangeListener { _, checked ->
            hideShortsEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        chipHideComments.isChecked = hideCommentsEnabled
        chipHideComments.setOnCheckedChangeListener { _, checked ->
            hideCommentsEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        chipHideRelated.isChecked = hideRelatedEnabled
        chipHideRelated.setOnCheckedChangeListener { _, checked ->
            hideRelatedEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        // 4. Equalizer & Volume Boost
        chipGroupEq.check(
            when (eqPreset) {
                EQ_BASS -> R.id.chipEqBass
                EQ_VOCAL -> R.id.chipEqVocal
                EQ_ROCK -> R.id.chipEqRock
                EQ_SOFT -> R.id.chipEqSoft
                else -> R.id.chipEqFlat
            }
        )
        chipGroupEq.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            eqPreset = when (id) {
                R.id.chipEqBass -> EQ_BASS
                R.id.chipEqVocal -> EQ_VOCAL
                R.id.chipEqRock -> EQ_ROCK
                R.id.chipEqSoft -> EQ_SOFT
                else -> EQ_FLAT
            }
            savePreferences()
            applyConfigToWebView()
        }

        chipGroupBoost.check(
            when {
                volumeBoost >= 2.4f -> R.id.chipBoost250
                volumeBoost >= 1.9f -> R.id.chipBoost200
                volumeBoost >= 1.4f -> R.id.chipBoost150
                volumeBoost >= 1.2f -> R.id.chipBoost125
                else -> R.id.chipBoost100
            }
        )
        chipGroupBoost.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            volumeBoost = when (id) {
                R.id.chipBoost125 -> 1.25f
                R.id.chipBoost150 -> 1.5f
                R.id.chipBoost200 -> 2.0f
                R.id.chipBoost250 -> 2.5f
                else -> 1.0f
            }
            savePreferences()
            applyConfigToWebView()
            updateFloatingControlsVisibility()
        }

        // 5. Playback Speed
        chipGroupSpeed.check(
            when (playbackSpeed) {
                0.75f -> R.id.chipSpeed075
                1.25f -> R.id.chipSpeed125
                1.5f -> R.id.chipSpeed150
                2.0f -> R.id.chipSpeed200
                else -> R.id.chipSpeed100
            }
        )
        chipGroupSpeed.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            playbackSpeed = when (id) {
                R.id.chipSpeed075 -> 0.75f
                R.id.chipSpeed125 -> 1.25f
                R.id.chipSpeed150 -> 1.5f
                R.id.chipSpeed200 -> 2.0f
                else -> 1.0f
            }
            savePreferences()
            applyConfigToWebView()
        }

        // 6. Sleep Timer
        val currentSleep = PlaybackService.getSleepTimerLabel()
        tvSleepLabel.text = if (currentSleep == "Off") "Sleep Timer" else "Sleep Timer ($currentSleep)"
        chipGroupSleep.check(
            when {
                PlaybackService.sleepOnTrackEnd -> R.id.chipSleepTrack
                currentSleep == "Off" -> R.id.chipSleepOff
                else -> View.NO_ID
            }
        )
        chipGroupSleep.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val mins = when (id) {
                R.id.chipSleep15 -> 15
                R.id.chipSleep30 -> 30
                R.id.chipSleep60 -> 60
                R.id.chipSleepTrack -> -1
                else -> 0
            }
            val intent = Intent(this, PlaybackService::class.java).apply {
                action = PlaybackService.ACTION_SET_SLEEP_TIMER
                putExtra(PlaybackService.EXTRA_SLEEP_MINUTES, mins)
            }
            startService(intent)
            val label = when {
                mins < 0 -> "Sleep timer: End of track"
                mins == 0 -> "Sleep timer off"
                else -> "Sleep timer: ${mins}m"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            tvSleepLabel.postDelayed({ updateFloatingControlsVisibility() }, 150)
        }

        // 7. Custom Start Page
        chipGroupStartPage.check(
            when (startPage) {
                START_SUBS -> R.id.chipStartSubs
                START_SEARCH -> R.id.chipStartSearch
                START_DOWNLOADS -> R.id.chipStartDownloads
                else -> R.id.chipStartHome
            }
        )
        chipGroupStartPage.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            startPage = when (id) {
                R.id.chipStartSubs -> START_SUBS
                R.id.chipStartSearch -> START_SEARCH
                R.id.chipStartDownloads -> START_DOWNLOADS
                else -> START_HOME
            }
            savePreferences()
            Toast.makeText(this, "Start page saved", Toast.LENGTH_SHORT).show()
        }

        // 8. Downloads (Video + Playlist)
        val url = currentUrl
        val isVideo = isVideoUrl(url)
        val isPlaylist = isPlaylistUrl(url)
        if (isVideo || isPlaylist) {
            downloadSection.visibility = View.VISIBLE
            tvTitle.text = currentTitle
            singleDownloadRow.visibility = if (isVideo) View.VISIBLE else View.GONE
            playlistDownloadRow.visibility = if (isPlaylist) View.VISIBLE else View.GONE

            val selectedQuality: () -> String = {
                when (chipGroupQuality.checkedChipId) {
                    R.id.chip480 -> "480"
                    R.id.chipBest -> "best"
                    else -> "720"
                }
            }

            btnMp3.setOnClickListener {
                startDownload(url, currentTitle, DownloadService.FORMAT_MP3, "best", false)
                dialog.dismiss()
            }
            btnMp4.setOnClickListener {
                startDownload(url, currentTitle, DownloadService.FORMAT_MP4, selectedQuality(), false)
                dialog.dismiss()
            }
            btnPlaylistMp3.setOnClickListener {
                startDownload(url, currentTitle, DownloadService.FORMAT_MP3, "best", true)
                dialog.dismiss()
            }
            btnPlaylistMp4.setOnClickListener {
                startDownload(url, currentTitle, DownloadService.FORMAT_MP4, selectedQuality(), true)
                dialog.dismiss()
            }
        } else {
            downloadSection.visibility = View.GONE
        }

        // 9. Offline Library & Engine Update
        btnOpenLibrary.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(this, DownloadsActivity::class.java))
        }

        btnUpdate.setOnClickListener {
            val intent = Intent(this, DownloadService::class.java).apply {
                action = DownloadService.ACTION_UPDATE_YTDLP
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Checking for download engine updates…", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun startDownload(
        url: String,
        title: String,
        format: String,
        quality: String,
        isPlaylist: Boolean
    ) {
        val intent = Intent(this, DownloadService::class.java).apply {
            action = DownloadService.ACTION_DOWNLOAD
            putExtra(DownloadService.EXTRA_URL, url)
            putExtra(DownloadService.EXTRA_TITLE, title)
            putExtra(DownloadService.EXTRA_FORMAT, format)
            putExtra(DownloadService.EXTRA_QUALITY, quality)
            putExtra(DownloadService.EXTRA_IS_PLAYLIST, isPlaylist)
        }
        ContextCompat.startForegroundService(this, intent)
        val kind = if (isPlaylist) "${format.uppercase()} playlist" else format.uppercase()
        Toast.makeText(this, "Downloading $kind… check notifications", Toast.LENGTH_SHORT).show()
    }

    private fun syncPlaybackService(
        playing: Boolean,
        title: String,
        url: String,
        positionMs: Long,
        durationMs: Long,
        speed: Float
    ) {
        val intent = Intent(this, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_UPDATE
            putExtra(PlaybackService.EXTRA_IS_PLAYING, playing)
            putExtra(PlaybackService.EXTRA_TITLE, title)
            putExtra(PlaybackService.EXTRA_URL, url)
            putExtra(PlaybackService.EXTRA_POSITION_MS, positionMs)
            putExtra(PlaybackService.EXTRA_DURATION_MS, durationMs)
            putExtra(PlaybackService.EXTRA_SPEED, speed)
        }
        ContextCompat.startForegroundService(this, intent)
        serviceStarted = true
    }

    private fun registerServiceListeners() {
        PlaybackService.mediaCommandListener = { command ->
            runOnUiThread {
                when (command) {
                    PlaybackService.ACTION_PLAY -> {
                        webView.keepActive = true
                        webView.onResume()
                        webView.resumeTimers()
                        webView.evaluateJavascript("window.__ftPlay && window.__ftPlay();", null)
                    }
                    PlaybackService.ACTION_PAUSE, PlaybackService.ACTION_STOP -> {
                        webView.keepActive = false
                        webView.evaluateJavascript("window.__ftPause && window.__ftPause();", null)
                    }
                    PlaybackService.ACTION_TOGGLE -> {
                        webView.onResume()
                        webView.resumeTimers()
                        webView.evaluateJavascript("window.__ftToggle && window.__ftToggle();", null)
                    }
                    PlaybackService.ACTION_NEXT ->
                        webView.evaluateJavascript("window.__ftNext && window.__ftNext();", null)
                    PlaybackService.ACTION_PREV ->
                        webView.evaluateJavascript("window.__ftPrev && window.__ftPrev();", null)
                    PlaybackService.ACTION_REWIND_10 ->
                        webView.evaluateJavascript("window.__ftSeekBy && window.__ftSeekBy(-10);", null)
                    PlaybackService.ACTION_FORWARD_10 ->
                        webView.evaluateJavascript("window.__ftSeekBy && window.__ftSeekBy(10);", null)
                }
            }
        }

        PlaybackService.seekCommandListener = { posMs ->
            runOnUiThread {
                webView.evaluateJavascript("window.__ftSeekTo && window.__ftSeekTo($posMs);", null)
            }
        }

        DownloadService.statusListener = { message ->
            runOnUiThread {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isTouchLocked -> {
                        btnUnlockTouch.visibility = View.VISIBLE
                        uiHandler.removeCallbacks(hideUnlockBtnRunnable)
                        uiHandler.postDelayed(hideUnlockBtnRunnable, 2500)
                    }
                    customView != null -> webView.webChromeClient?.onHideCustomView()
                    isInAppMiniPlayer && browseWebView.canGoBack() -> browseWebView.goBack()
                    isInAppMiniPlayer -> exitInAppMiniPlayer()
                    webView.canGoBack() -> webView.goBack()
                    else -> moveTaskToBack(true)
                }
            }
        })
    }

    // Do NOT call webView.onPause() or webView.pauseTimers() so background/screen-off play works.
    override fun onPause() {
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        thumbExecutor.shutdownNow()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        PlaybackService.mediaCommandListener = null
        PlaybackService.seekCommandListener = null
        DownloadService.statusListener = null
        if (isFinishing) {
            stopService(Intent(this, PlaybackService::class.java))
            browseWebView.destroy()
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val HOME_URL = "https://m.youtube.com"
        private val URL_REGEX = Regex("""https?://\S+""")

        private val BROWSE_INTERCEPT_JS = """
            (function() {
                if (window.__ftBrowseIntercepted) return;
                window.__ftBrowseIntercepted = true;
                document.addEventListener('click', function(e) {
                    var target = e.target;
                    while (target && target.tagName !== 'A') {
                        target = target.parentElement;
                    }
                    if (!target || !target.href) return;
                    try {
                        var u = new URL(target.href, location.origin);
                        if (u.pathname.indexOf('/watch') === 0 || u.pathname.indexOf('/shorts/') === 0) {
                            e.preventDefault();
                            e.stopImmediatePropagation();
                            if (window.FreeTubeBrowse) {
                                window.FreeTubeBrowse.onVideoSelected(u.href);
                            }
                        }
                    } catch (err) {}
                }, true);
            })();
        """.trimIndent()

        private const val PREFS_NAME = "freetube_prefs"
        private const val KEY_PLAYBACK_MODE = "playback_mode"
        private const val KEY_DEFAULT_QUALITY = "default_quality"
        private const val KEY_LOOP = "loop_enabled"
        private const val KEY_AUTO_PIP = "auto_pip_enabled"
        private const val KEY_HIDE_SHORTS = "hide_shorts_enabled"
        private const val KEY_HIDE_COMMENTS = "hide_comments_enabled"
        private const val KEY_HIDE_RELATED = "hide_related_enabled"
        private const val KEY_AUTO_SKIP_ADS = "auto_skip_ads_enabled"
        private const val KEY_NO_IDLE_PAUSE = "no_idle_pause_enabled"
        private const val KEY_SWIPE_GESTURES = "swipe_gestures_enabled"
        private const val KEY_SCREEN_LOCK_ENABLED = "screen_lock_feature_enabled"
        private const val KEY_AUDIO_FX_ENABLED = "audio_fx_enabled"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_VOLUME_BOOST = "volume_boost"
        private const val KEY_START_PAGE = "start_page"
        private const val KEY_SPEED = "playback_speed"

        const val MODE_NORMAL = "normal"
        const val MODE_AUDIO_ONLY = "audio_only"
        const val MODE_VIDEO_ONLY = "video_only"

        const val QUALITY_AUTO = "auto"
        const val QUALITY_360 = "medium"
        const val QUALITY_480 = "large"
        const val QUALITY_720 = "hd720"
        const val QUALITY_1080 = "hd1080"

        const val EQ_FLAT = "flat"
        const val EQ_BASS = "bass"
        const val EQ_VOCAL = "vocal"
        const val EQ_ROCK = "rock"
        const val EQ_SOFT = "soft"

        const val START_HOME = "home"
        const val START_SUBS = "subs"
        const val START_SEARCH = "search"
        const val START_DOWNLOADS = "downloads"
    }
}
