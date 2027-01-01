package com.freetube.app

import androidx.core.view.doOnNextLayout
import kotlin.math.hypot
import org.json.JSONArray
import android.view.ViewConfiguration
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
import android.graphics.RectF
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import org.json.JSONObject
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class PlayerState { HIDDEN, EXPANDED, MINI, SHORTS }

    private enum class Tab(val pivotClass: String, val url: String) {
        HOME("pivot-w2w", "https://m.youtube.com/"),
        SUBS("pivot-subs", "https://m.youtube.com/feed/subscriptions"),
        YOU("pivot-you", "https://m.youtube.com/feed/you")
    }

    private lateinit var webView: BackgroundWebView
    private lateinit var browseWebView: WebView
    private lateinit var browseArea: FrameLayout
    private lateinit var browseRefresh: SwipeRefreshLayout
    private lateinit var browseSpinner: View
    private lateinit var playerSpinner: View
    private lateinit var errorView: View
    private lateinit var bottomNav: LinearLayout
    private lateinit var btnTopBack: ImageButton
    private lateinit var btnTopFilter: ImageButton
    private lateinit var tvTopTitle: TextView
    private lateinit var search: SearchOverlay
    private lateinit var mini: MiniPlayerController
    private lateinit var placeholder: PlayerPlaceholder
    private lateinit var rootContainer: FrameLayout
    private lateinit var tilt: OrientationEventListener
    private lateinit var miniProgress: ProgressBar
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

    private var playerState = PlayerState.HIDDEN
    private var currentTab = Tab.HOME
    private var browseFailed = false
    private var suppressPip = false
    private var lastPositionMs = 0L
    private var shownDark = true
    private var themeChecked = false
    private var videoAfterTheme: String? = null
    private var playerWarm = false
    private var lastOpenedId: String? = null
    private var miniOnLeft = false

    /** Where the user put the floating button: which side, and how far down from 0 to 1. Below 0 is unmoved. */
    private var buttonOnLeft = false
    private var buttonY = -1f
    private var fullscreenByRotation = false
    private var holdPortrait = false
    private var videoWidth = 16
    private var videoHeight = 9

    private var currentUrl: String = ""
    private var currentTitle: String = "YT Freemium"
    private var isPlaying: Boolean = false
    private var isTouchLocked: Boolean = false
    private var isWebFullscreen: Boolean = false

    private var playbackMode: String = MODE_NORMAL
    private var defaultQuality: String = QUALITY_AUTO
    private var mobileProfile: String = DATA_SAME
    private var onMobileData: Boolean = false
    private var sponsorBlockEnabled: Boolean = true
    private lateinit var sponsorBlock: SponsorBlock
    private lateinit var shortsLimit: ShortsLimit
    private var loopEnabled: Boolean = false
    private var autoPipEnabled: Boolean = true
    private var hideShortsEnabled: Boolean = false
    private var hidePostsEnabled: Boolean = false
    private var hideCommentsEnabled: Boolean = false
    private var hideRelatedEnabled: Boolean = false
    private var autoSkipAdsEnabled: Boolean = true
    private var noIdlePauseEnabled: Boolean = true
    private var noPreviewEnabled: Boolean = true
    private var swipeGesturesEnabled: Boolean = false
    private var screenLockFeatureEnabled: Boolean = false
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
        shownDark = AppTheme.isDark(resources.configuration)
        AppTheme.styleSystemBars(this)
        useFullRefreshRate()

        audioManager = getSystemService(AudioManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        webView = findViewById(R.id.webView)
        browseWebView = findViewById(R.id.browseWebView)
        rootContainer = findViewById(R.id.rootContainer)
        miniProgress = findViewById(R.id.miniProgress)
        browseArea = findViewById(R.id.browseArea)
        browseRefresh = findViewById(R.id.browseRefresh)
        browseSpinner = findViewById(R.id.browseSpinner)
        playerSpinner = findViewById(R.id.playerSpinner)
        errorView = findViewById(R.id.errorView)
        bottomNav = findViewById(R.id.bottomNav)
        btnTopBack = findViewById(R.id.btnTopBack)
        btnTopFilter = findViewById(R.id.btnTopFilter)
        tvTopTitle = findViewById(R.id.tvTopTitle)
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
        setupWatchHelpers()
        setupWebView()
        setupBrowseWebView()
        setupMiniPlayer()
        setupFullscreenGestures()
        setupTouchLock()
        setupControls()
        setupBackNavigation()
        registerServiceListeners()
        val background = ContextCompat.getColor(this, R.color.bg)
        webView.setBackgroundColor(background)
        browseWebView.setBackgroundColor(background)
        placeholder = PlayerPlaceholder(findViewById(R.id.playerPlaceholder), webView) {
            playerSpinner.visibility = View.GONE
        }
        // Keep both pages' renderer from being slowed down or killed while the app is in use
        listOf(webView, browseWebView).forEach {
            it.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            it.settings.offscreenPreRaster = true
        }
        setupShell()
        setPlayerState(PlayerState.HIDDEN, animate = false)

        val startTab = if (startPage == START_SUBS) Tab.SUBS else Tab.HOME
        currentTab = startTab
        updateNavUi()
        val restore = afterThemeChange
        afterThemeChange = null
        browseWebView.loadUrl(restore?.browseUrl ?: startTab.url)

        val incomingUrl = extractIncomingUrl(intent)
        when {
            // A recreated activity keeps its old intent; don't replay it
            restore?.playerUrl != null -> videoAfterTheme = restore.playerUrl
            savedInstanceState != null -> Unit
            incomingUrl != null -> openUrl(incomingUrl)
            startPage == START_DOWNLOADS -> openDownloads()
            startPage == START_SEARCH -> search.open("")
        }
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        playbackMode = prefs.getString(KEY_PLAYBACK_MODE, MODE_NORMAL) ?: MODE_NORMAL
        defaultQuality = prefs.getString(KEY_DEFAULT_QUALITY, QUALITY_AUTO) ?: QUALITY_AUTO
        mobileProfile = prefs.getString(KEY_MOBILE_PROFILE, DATA_SAME) ?: DATA_SAME
        sponsorBlockEnabled = prefs.getBoolean(KEY_SPONSOR_BLOCK, true)
        loopEnabled = prefs.getBoolean(KEY_LOOP, false)
        autoPipEnabled = prefs.getBoolean(KEY_AUTO_PIP, true)
        hideShortsEnabled = prefs.getBoolean(KEY_HIDE_SHORTS, false)
        hidePostsEnabled = prefs.getBoolean(KEY_HIDE_POSTS, false)
        hideCommentsEnabled = prefs.getBoolean(KEY_HIDE_COMMENTS, false)
        hideRelatedEnabled = prefs.getBoolean(KEY_HIDE_RELATED, false)
        autoSkipAdsEnabled = prefs.getBoolean(KEY_AUTO_SKIP_ADS, true)
        noIdlePauseEnabled = prefs.getBoolean(KEY_NO_IDLE_PAUSE, true)
        noPreviewEnabled = prefs.getBoolean(KEY_NO_PREVIEW, true)
        swipeGesturesEnabled = prefs.getBoolean(KEY_SWIPE_GESTURES, false)
        screenLockFeatureEnabled = prefs.getBoolean(KEY_SCREEN_LOCK_ENABLED, false)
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
            .putString(KEY_MOBILE_PROFILE, mobileProfile)
            .putBoolean(KEY_SPONSOR_BLOCK, sponsorBlockEnabled)
            .putBoolean(KEY_LOOP, loopEnabled)
            .putBoolean(KEY_AUTO_PIP, autoPipEnabled)
            .putBoolean(KEY_HIDE_SHORTS, hideShortsEnabled)
            .putBoolean(KEY_HIDE_POSTS, hidePostsEnabled)
            .putBoolean(KEY_HIDE_COMMENTS, hideCommentsEnabled)
            .putBoolean(KEY_HIDE_RELATED, hideRelatedEnabled)
            .putBoolean(KEY_AUTO_SKIP_ADS, autoSkipAdsEnabled)
            .putBoolean(KEY_NO_IDLE_PAUSE, noIdlePauseEnabled)
            .putBoolean(KEY_NO_PREVIEW, noPreviewEnabled)
            .putBoolean(KEY_SWIPE_GESTURES, swipeGesturesEnabled)
            .putBoolean(KEY_SCREEN_LOCK_ENABLED, screenLockFeatureEnabled)
            .putBoolean(KEY_AUDIO_FX_ENABLED, audioFxEnabled)
            .putString(KEY_EQ_PRESET, eqPreset)
            .putFloat(KEY_VOLUME_BOOST, volumeBoost)
            .putString(KEY_START_PAGE, startPage)
            .putFloat(KEY_SPEED, playbackSpeed)
            .apply()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingUrl(intent)?.let { openUrl(it) }
    }

    private fun extractIncomingUrl(intent: Intent?): String? {
        if (intent == null) return null
        val raw = if (intent.action == Intent.ACTION_SEND) {
            URL_REGEX.find(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())?.value
                ?.trimEnd('.', ',', ')', ']', '>', '"', '\'')
        } else {
            intent.data?.toString()
        }
        return raw?.let { YouTubeUrls.normalize(it) }
    }

    /** Opens any YouTube link on the right surface. */
    private fun openUrl(url: String) {
        search.close()
        if (isVideoUrl(url)) {
            playVideo(url)
        } else {
            if (playerState == PlayerState.SHORTS) closePlayer()
            if (playerState == PlayerState.EXPANDED) setPlayerState(PlayerState.MINI)
            browseWebView.loadUrl(url)
        }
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
        fullscreenContainer.onPulledDown = {
            webView.webChromeClient?.onHideCustomView()
            setPlayerState(PlayerState.MINI, animate = false)
            // The page is still leaving fullscreen; a paused video reports nothing, so ask again
            for (delay in longArrayOf(250, 700, 1500)) {
                uiHandler.postDelayed({ if (playerState == PlayerState.MINI) refreshPlayerBounds() }, delay)
            }
        }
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

    /** The title and channel over a fullscreen video, shown together with the player's controls. */
    private val fullscreenTitleTick = object : Runnable {
        override fun run() {
            if (customView == null) return
            webView.evaluateJavascript("window.__ftOverlayInfo ? window.__ftOverlayInfo() : null") { raw ->
                val info = try { JSONArray(raw) } catch (_: Exception) { null }
                val show = customView != null && info != null && info.optString(0).isNotEmpty() &&
                    !isTouchLocked && !isInPictureInPictureMode && fullscreenContainer.translationY == 0f
                if (show) {
                    findViewById<TextView>(R.id.tvFullscreenTitle).text = info!!.optString(0)
                    findViewById<TextView>(R.id.tvFullscreenChannel).text = info.optString(1)
                }
                findViewById<View>(R.id.fullscreenTitle).visibility = if (show) View.VISIBLE else View.GONE
            }
            uiHandler.postDelayed(this, 250)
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
                fun onVideoSelected(url: String, title: String) {
                    runOnUiThread {
                        YouTubeUrls.normalize(url)?.let { if (isVideoUrl(it)) playVideo(it, title) }
                    }
                }

                @JavascriptInterface
                fun onLongPress(url: String, title: String) {
                    runOnUiThread {
                        val link = YouTubeUrls.normalize(url) ?: return@runOnUiThread
                        browseWebView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        showVideoMenu(link, title)
                    }
                }

                @JavascriptInterface
                fun onSearch() {
                    runOnUiThread { search.open("") }
                }
            },
            "FreeTubeBrowse"
        )

        addDocumentStartScript(browseWebView, PlaybackBridge.BROWSE_JS)

        browseWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                if (!request.isForMainFrame) return false
                if (isVideoUrl(uri.toString())) {
                    playVideo(uri.toString())
                    return true
                }
                return handleExternalLink(uri)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                browseFailed = false
                injectBrowseScripts()
                updateTopBar()
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                injectBrowseScripts()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                browseSpinner.visibility = View.GONE
                browseRefresh.isRefreshing = false
                updateBrowseNotice()
                injectBrowseScripts()
                updateTopBar()
                matchPageTheme()
                uiHandler.postDelayed({ warmUpPlayer() }, 2500)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    browseFailed = true
                    updateBrowseNotice()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                // The site navigates in-page, so this is the only signal for most page changes
                if (url != null && isVideoUrl(url)) {
                    if (browseWebView.canGoBack()) browseWebView.goBack()
                    playVideo(url)
                    return
                }
                tabForUrl(url)?.let {
                    currentTab = it
                    updateNavUi()
                }
                updateBrowseNotice()
                injectBrowseScripts()
                updateTopBar()
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                recreate()
                return true
            }
        }

        browseWebView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) = updateTopBar()
        }
    }

    /** Runs a script before the page's own code, so the web header never flashes in. */
    private fun addDocumentStartScript(target: WebView, script: String) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(target, script, setOf("https://*.youtube.com"))
        }
    }

    /** Keeps YouTube and Google sign-in inside the app and hands everything else to the system. */
    private fun handleExternalLink(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "intent" || scheme == "vnd.youtube") return true
        if ((scheme == "https" || scheme == "http") && YouTubeUrls.staysInApp(uri)) return false
        try {
            launchAway(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun injectBrowseScripts() {
        browseWebView.evaluateJavascript(PlaybackBridge.BROWSE_JS, null)
        browseWebView.evaluateJavascript(
            "window.__ftBrowseConfig && window.__ftBrowseConfig($hideShortsEnabled, $noPreviewEnabled, $hidePostsEnabled);",
            null
        )
    }

    // region Native shell

    /** Right after a theme change YouTube can still answer with the old colors once. */
    private fun matchPageTheme() {
        if (themeChecked || !YouTubeUrls.isYouTubeHost(browseWebView.url?.let { Uri.parse(it).host })) {
            resumeAfterTheme()
            return
        }
        themeChecked = true
        browseWebView.evaluateJavascript(
            "(function(){var c=getComputedStyle(document.body).backgroundColor.match(/[0-9.]+/g);" +
                "if(!c||c[3]==='0')c=getComputedStyle(document.documentElement).backgroundColor.match(/[0-9.]+/g);" +
                "if(!c||c[3]==='0')return 'none';return (+c[0])+(+c[1])+(+c[2])<380?'dark':'light';})()"
        ) { shown ->
            val wanted = if (shownDark) "\"dark\"" else "\"light\""
            if (shown != "\"none\"" && shown != wanted) browseWebView.reload() else resumeAfterTheme()
        }
    }

    /** The video comes back only once the colors are settled, so its page gets the right ones too. */
    private fun resumeAfterTheme() {
        val url = videoAfterTheme ?: return
        videoAfterTheme = null
        if (playerState == PlayerState.HIDDEN) playVideo(url)
    }

    /** Colors are fixed when a screen is built, so a new theme rebuilds it and returns to the same spot. */
    private fun applyThemeNow() {
        if (AppTheme.isDark(resources.configuration) == shownDark || isFinishing) return
        val watching = playerState != PlayerState.HIDDEN && currentUrl.isNotEmpty()
        afterThemeChange = ThemeRestore(
            browseUrl = browseWebView.url?.takeIf { YouTubeUrls.isYouTubeHost(Uri.parse(it).host) },
            playerUrl = if (!watching) null else {
                Uri.parse(currentUrl).buildUpon()
                    .apply { if (!YouTubeUrls.isShorts(currentUrl)) appendQueryParameter("t", "${lastPositionMs / 1000}s") }
                    .build().toString()
            }
        )
        recreate()
    }

    /** Many phones hold apps at 60 Hz unless they ask for more. */
    private fun useFullRefreshRate() {
        @Suppress("DEPRECATION")
        val screen = windowManager.defaultDisplay ?: return
        val now = screen.mode
        val best = screen.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        if (best.refreshRate > now.refreshRate + 1f) {
            window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        }
    }

    private fun setupShell() {
        search = SearchOverlay(this, findViewById(R.id.searchOverlay)) { query ->
            val link = YouTubeUrls.normalize(query)
            openUrl(link ?: YouTubeUrls.search(query))
        }

        browseRefresh.setColorSchemeResources(R.color.text_primary)
        browseRefresh.setProgressBackgroundColorSchemeResource(R.color.surface_raised)
        browseRefresh.setOnRefreshListener { browseWebView.reload() }

        findViewById<View>(R.id.navHome).setOnClickListener { selectTab(Tab.HOME) }
        findViewById<View>(R.id.navSubs).setOnClickListener { selectTab(Tab.SUBS) }
        findViewById<View>(R.id.navYou).setOnClickListener { selectTab(Tab.YOU) }
        findViewById<View>(R.id.navShorts).setOnClickListener {
            if (playerState != PlayerState.SHORTS) playVideo(SHORTS_URL)
        }

        btnTopBack.setOnClickListener { browseBack() }
        btnTopFilter.setOnClickListener {
            browseWebView.evaluateJavascript(
                "(function(){var b=document.querySelector('.search-filter-icon');if(b)b.click();})();",
                null
            )
        }
        tvTopTitle.setOnClickListener {
            YouTubeUrls.searchQuery(browseWebView.url)?.let { search.open(it) }
        }
        findViewById<View>(R.id.btnTopSearch).setOnClickListener {
            search.open(YouTubeUrls.searchQuery(browseWebView.url).orEmpty())
        }
        findViewById<View>(R.id.btnTopDownloads).setOnClickListener { openDownloads() }
        findViewById<View>(R.id.btnErrorDownloads).setOnClickListener { openDownloads() }
        findViewById<View>(R.id.btnRetry).setOnClickListener {
            if (needsSignIn()) {
                browseWebView.loadUrl(SIGN_IN_URL)
                return@setOnClickListener
            }
            errorView.visibility = View.GONE
            browseSpinner.visibility = View.VISIBLE
            browseWebView.reload()
        }
    }

    /** YouTube serves an empty Subscriptions page when signed out. */
    private fun needsSignIn(): Boolean =
        !browseFailed && tabForUrl(browseWebView.url) == Tab.SUBS &&
            CookieManager.getInstance().getCookie(Tab.HOME.url)?.contains("SAPISID=") != true

    private fun updateBrowseNotice() {
        val signIn = needsSignIn()
        errorView.visibility = if (browseFailed || signIn) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvErrorTitle).text =
            if (signIn) "Don't miss new videos" else "You're offline"
        findViewById<TextView>(R.id.tvErrorMessage).text =
            if (signIn) "Sign in to see your subscriptions." else "Check your connection, or watch your downloads."
        findViewById<MaterialButton>(R.id.btnRetry).text = if (signIn) "Sign in" else "Try again"
        findViewById<View>(R.id.btnErrorDownloads).visibility = if (signIn) View.GONE else View.VISIBLE
    }

    private fun openDownloads() = launchAway(Intent(this, DownloadsActivity::class.java))

    /** Starts another activity without Auto PiP treating it as the user leaving the app. */
    private fun launchAway(intent: Intent) {
        suppressPip = true
        updatePipParams()
        startActivity(intent)
    }

    private fun tabForUrl(url: String?): Tab? {
        val uri = url?.let { Uri.parse(it) } ?: return null
        if (uri.host?.endsWith("youtube.com") != true) return null
        return when (uri.path?.trimEnd('/')) {
            "", null -> Tab.HOME
            "/feed/subscriptions" -> Tab.SUBS
            "/feed/you", "/feed/library" -> Tab.YOU
            else -> null
        }
    }

    private fun selectTab(tab: Tab) {
        if (playerState == PlayerState.SHORTS) closePlayer()
        val atRoot = tabForUrl(browseWebView.url) == tab
        currentTab = tab
        updateNavUi()
        if (atRoot) {
            // Same as the YouTube app: tapping the current tab scrolls up, or refreshes at the top
            if (browseWebView.scrollY > 0) {
                browseWebView.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'});", null)
            } else {
                browseRefresh.isRefreshing = true
                browseWebView.reload()
            }
            return
        }
        if (YouTubeUrls.isYouTubeHost(browseWebView.url?.let { Uri.parse(it).host })) {
            browseWebView.evaluateJavascript(
                "window.__ftGoTab ? window.__ftGoTab('${tab.pivotClass}', '${tab.url}') : (location.href='${tab.url}');",
                null
            )
        } else {
            browseWebView.loadUrl(tab.url)
        }
    }

    private fun updateNavUi() {
        val shorts = playerState == PlayerState.SHORTS
        fun mark(id: Int, on: Boolean, iconOn: Int, iconOff: Int) {
            val item = findViewById<LinearLayout>(id)
            (item.getChildAt(0) as ImageView).setImageResource(if (on) iconOn else iconOff)
            item.isSelected = on
        }
        findViewById<View>(R.id.navShorts).visibility = if (hideShortsEnabled) View.GONE else View.VISIBLE
        mark(R.id.navHome, !shorts && currentTab == Tab.HOME, R.drawable.ic_nav_home_on, R.drawable.ic_nav_home)
        mark(R.id.navShorts, shorts, R.drawable.ic_nav_shorts_on, R.drawable.ic_nav_shorts)
        mark(R.id.navSubs, !shorts && currentTab == Tab.SUBS, R.drawable.ic_nav_subs_on, R.drawable.ic_nav_subs)
        mark(R.id.navYou, !shorts && currentTab == Tab.YOU, R.drawable.ic_nav_you_on, R.drawable.ic_nav_you)
    }

    private fun updateTopBar() {
        val url = browseWebView.url
        val query = YouTubeUrls.searchQuery(url)
        val atRoot = url == null || tabForUrl(url) != null
        btnTopBack.visibility = if (atRoot) View.GONE else View.VISIBLE
        btnTopFilter.visibility = if (query != null) View.VISIBLE else View.GONE
        tvTopTitle.text = when {
            atRoot -> getString(R.string.app_name)
            query != null -> query
            else -> browseWebView.title.orEmpty().removeSuffix(" - YouTube").takeUnless {
                it.isBlank() || it == "YouTube" || it.startsWith("http") || it.startsWith("m.youtube.com")
            }.orEmpty()
        }
        tvTopTitle.textSize = if (atRoot) 20f else 17f
    }

    private fun browseBack() {
        when {
            tabForUrl(browseWebView.url) == null && browseWebView.canGoBack() -> browseWebView.goBack()
            tabForUrl(browseWebView.url) != Tab.HOME -> selectTab(Tab.HOME)
            else -> moveTaskToBack(true)
        }
    }

    // endregion

    // region Player surface

    private fun setupMiniPlayer() {
        webView.pullListener = object : BackgroundWebView.PullListener {
            override fun onPullStart() {
                placeholder.hide()
                fabDownload.hide()
                tvModeBadge.visibility = View.GONE
                // The feed shows through behind the shrinking player
                browseWebView.onResume()
                mini.pullStart()
            }

            override fun onPull(distancePx: Float) = mini.pull(distancePx)

            override fun onPullEnd(distancePx: Float, velocityPxPerSecond: Float, cancelled: Boolean) {
                if (!cancelled && mini.shouldDock(velocityPxPerSecond)) {
                    setPlayerState(PlayerState.MINI)
                } else {
                    mini.pullCancel {
                        if (playerState == PlayerState.EXPANDED) browseWebView.onPause()
                        updateFloatingControlsVisibility()
                    }
                }
            }
        }
        webView.onSwipeUpToFullscreen = {
            if (playerState == PlayerState.EXPANDED && customView == null) {
                fullscreenByRotation = false
                tapIntoFullscreen()
            }
        }
        webView.holdSize = { isInPictureInPictureMode }
        fullscreenContainer.holdSize = { isInPictureInPictureMode }

        mini = MiniPlayerController(
            player = webView,
            card = findViewById(R.id.miniCard),
            topInset = resources.getDimension(R.dimen.topbar_height),
            bottomInset = resources.getDimension(R.dimen.nav_height),
            onExpand = { setPlayerState(PlayerState.EXPANDED) },
            onClose = { closePlayer() },
            onMoved = { left ->
                miniOnLeft = left
                updateFloatingControlsVisibility()
            }
        )
        rootContainer.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                rootContainer.post {
                    if (isInPictureInPictureMode) fitPip() else mini.relayout()
                    updateFloatingControlsVisibility()
                }
            }
        }
        btnMiniPlayPause.setOnClickListener {
            webView.onResume()
            webView.resumeTimers()
            webView.evaluateJavascript("window.__ftToggle && window.__ftToggle();", null)
        }
        btnMiniClose.setOnClickListener { closePlayer() }

        // Rotation behaves like the YouTube app: sideways is fullscreen, upright leaves it
        tilt = object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                val sideways = degrees in 60..120 || degrees in 240..300
                val upright = degrees !in 30..330
                if (upright && holdPortrait) {
                    holdPortrait = false
                    updateOrientation()
                }
                if (sideways && customView != null && !fullscreenByRotation && autoRotateOn()) {
                    fullscreenByRotation = true
                    updateOrientation()
                }
            }
        }
    }

    private fun autoRotateOn(): Boolean =
        Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    /** On phones only the video rotates; browsing stays upright. */
    private fun updateOrientation() {
        val phone = resources.configuration.smallestScreenWidthDp < 600
        requestedOrientation = when {
            customView != null && videoHeight > videoWidth -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            customView != null && !fullscreenByRotation -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            customView != null || !phone -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            playerState == PlayerState.EXPANDED && !holdPortrait && videoWidth >= videoHeight ->
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /**
     * Browsers only allow fullscreen from a real tap, so this drops an invisible layer on the page
     * and taps it; the layer's click handler then turns fullscreen on.
     */
    private fun enterFullscreenByRotation() {
        webView.postDelayed({
            val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (!sideways || playerState != PlayerState.EXPANDED || customView != null || isInPictureInPictureMode) {
                return@postDelayed
            }
            fullscreenByRotation = true
            tapIntoFullscreen()
        }, 300)
    }

    private fun tapIntoFullscreen() {
        webView.evaluateJavascript("!!(window.__ftArmFullscreen && window.__ftArmFullscreen());") { armed ->
            if (armed == "true") dispatchNativeTap(0.5f, 0.5f)
        }
    }

    private fun playVideo(url: String, title: String = "") {
        webView.pageCovered = false
        val shorts = YouTubeUrls.isShorts(url)
        if (shorts && shortsLimit.isUsedUp) {
            showShortsLimit()
            return
        }
        val sameVideo = !shorts && playerState != PlayerState.HIDDEN &&
            extractVideoId(url) != null && extractVideoId(url) == extractVideoId(currentUrl)
        val opening = playerState == PlayerState.HIDDEN
        setPlayerState(if (shorts) PlayerState.SHORTS else PlayerState.EXPANDED)
        if (sameVideo) return

        currentUrl = url
        currentTitle = "YT Freemium"
        holdPortrait = false
        videoWidth = 16
        videoHeight = 9
        playerSpinner.visibility = View.VISIBLE
        val id = extractVideoId(url)
        if (!shorts && id != null) placeholder.show(id, title, slideUp = opening) else placeholder.hide()
        if (shorts || id == null || !playerWarm) {
            webView.loadUrl(url)
        } else {
            openInLoadedPage(url, id)
        }
    }

    /** About three times faster than loading the page again. Falls back to that if it doesn't work. */
    /** False when nothing is queued. */
    private fun playNextInQueue(): Boolean {
        val item = PlayQueue.takeFirst() ?: return false
        playFromQueue(item)
        return true
    }

    /** Changes the video without changing how the player is shown: open, mini, or in the background. */
    private fun playFromQueue(item: PlayQueue.Item) {
        val running = playerState == PlayerState.EXPANDED || playerState == PlayerState.MINI
        if (!running || !playerWarm) {
            playVideo(item.url, item.title)
            return
        }
        currentUrl = item.url
        currentTitle = item.title
        videoWidth = 16
        videoHeight = 9
        updateMiniPlayerUi()
        openInLoadedPage(item.url, item.id)
    }

    private fun addToQueue(url: String, title: String, first: Boolean) {
        val id = extractVideoId(url) ?: return
        PlayQueue.add(PlayQueue.Item(id, title), first)
        Toast.makeText(this, if (first) "Playing next" else "Added to queue (${PlayQueue.size})", Toast.LENGTH_SHORT).show()
    }

    private fun showQueue() = QueueSheet(this) { playFromQueue(it) }.show()

    private fun openInLoadedPage(url: String, id: String) {
        val uri = Uri.parse(url)
        val path = JSONObject.quote("${uri.encodedPath}?${uri.encodedQuery}")
        webView.evaluateJavascript("!!(window.__ftOpen && window.__ftOpen($path));") { opened ->
            if (opened != "true") {
                if (extractVideoId(currentUrl) == id) webView.loadUrl(url)
                return@evaluateJavascript
            }
            applyConfigToWebView()
            uiHandler.postDelayed({
                // Still on another video, and the user hasn't moved on either
                val stuck = playerState != PlayerState.HIDDEN && extractVideoId(webView.url) != id &&
                    extractVideoId(currentUrl) in listOf(id, extractVideoId(webView.url)) && lastOpenedId == id
                if (stuck) webView.loadUrl(url)
            }, 2500)
        }
        lastOpenedId = id
    }

    /** Loads the player's page ahead of the first video, once the feed is done loading. */
    private fun warmUpPlayer() {
        val empty = webView.url == null || webView.url == BLANK
        if (playerWarm || playerState != PlayerState.HIDDEN || !empty) return
        webView.loadUrl(WARM_URL)
    }

    private fun closePlayer() {
        // Shorts use a different page, so only a watch page is worth keeping
        if (playerWarm && playerState != PlayerState.SHORTS) {
            webView.evaluateJavascript("window.__ftClose && window.__ftClose();", null)
        } else {
            playerWarm = false
            webView.evaluateJavascript("window.__ftPause && window.__ftPause();", null)
            webView.loadUrl(BLANK)
            uiHandler.postDelayed({ warmUpPlayer() }, 2500)
        }
        webView.keepActive = false
        isPlaying = false
        currentUrl = ""
        playerSpinner.visibility = View.GONE
        PlaybackService.release()
        setPlayerState(PlayerState.HIDDEN)
        applyThemeNow()
    }

    private fun setPlayerState(state: PlayerState, animate: Boolean = true) {
        val previous = playerState
        playerState = state
        if (state != PlayerState.EXPANDED) placeholder.hide()
        val navHeight = resources.getDimensionPixelSize(R.dimen.nav_height)
        val docked = state == PlayerState.MINI

        webView.acceptsTouch = state == PlayerState.EXPANDED || state == PlayerState.SHORTS
        webView.visibility = if (state == PlayerState.HIDDEN) View.INVISIBLE else View.VISIBLE
        webView.updateLayoutParams<FrameLayout.LayoutParams> {
            bottomMargin = if (state == PlayerState.SHORTS) navHeight else 0
        }

        if (state == PlayerState.EXPANDED || state == PlayerState.SHORTS) {
            // Nothing in the feed is visible, so let it idle
            browseWebView.onPause()
        } else {
            browseWebView.onResume()
        }

        if (docked) {
            webView.keepActive = isPlaying
            webView.onResume()
            webView.resumeTimers()
            webView.evaluateJavascript("window.__ftResetPullTouch && window.__ftResetPullTouch();", null)
            updateMiniPlayerUi()
            // The position is already known; asking the page again would delay the animation
            if (mini.videoRegion.isEmpty) {
                refreshPlayerBounds { if (playerState == PlayerState.MINI) mini.show(animate) }
            } else {
                mini.show(animate)
            }
        } else {
            mini.hide(animate && previous == PlayerState.MINI && state == PlayerState.EXPANDED)
        }
        updateOrientation()
        updateNavUi()
        updateFloatingControlsVisibility()
        updatePipParams()
        updateKeepScreenOn()
    }

    /** Asks the page where the video is. Everything that moves the player relies on this. */
    private fun refreshPlayerBounds(then: () -> Unit = {}) {
        webView.evaluateJavascript("window.__ftPlayerRect ? window.__ftPlayerRect() : ''") { raw ->
            val parts = raw.trim('"').split(',').mapNotNull { it.toFloatOrNull() }
            val width = webView.width.toFloat()
            if (width > 0f) {
                val region = if (parts.size == 3 && parts[2] > 0f) {
                    val px = width / parts[2]
                    RectF(0f, parts[0] * px, width, (parts[0] + parts[1]) * px)
                } else {
                    RectF(0f, 0f, width, width * 9f / 16f)
                }
                mini.videoRegion = region
                webView.playerBottomPx = region.bottom
            }
            then()
        }
    }

    /** Fills the picture-in-picture window with the video while the page keeps its full size. */
    private fun fitPip() {
        val w = rootContainer.width.toFloat()
        val h = rootContainer.height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (customView != null) {
            val scale = maxOf(w / fullscreenContainer.width, h / fullscreenContainer.height)
            fullscreenContainer.pivotX = 0f
            fullscreenContainer.pivotY = 0f
            fullscreenContainer.scaleX = scale
            fullscreenContainer.scaleY = scale
            fullscreenContainer.translationX = (w - fullscreenContainer.width * scale) / 2f - fullscreenContainer.left
            fullscreenContainer.translationY = (h - fullscreenContainer.height * scale) / 2f - fullscreenContainer.top
        } else {
            mini.fillWindow(w, h)
        }
    }

    // endregion

    private fun extractVideoId(url: String?): String? = YouTubeUrls.videoId(url)

    private fun updateMiniPlayerUi(positionMs: Long = -1L, durationMs: Long = -1L) {
        if (playerState != PlayerState.MINI) return
        mini.setPlaying(isPlaying)
        if (positionMs >= 0 && durationMs > 0) {
            miniProgress.progress = (positionMs * 1000 / durationMs).toInt()
        }
    }

    private fun isFullscreenNow(): Boolean {
        val landscapeVideo =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                playerState == PlayerState.EXPANDED
        return customView != null || isWebFullscreen || landscapeVideo
    }

    private fun updateFloatingControlsVisibility() {
        val fs = isFullscreenNow()
        webView.canPullDownMinimize = playerState == PlayerState.EXPANDED &&
            !fs &&
            !isInPictureInPictureMode &&
            !isTouchLocked

        if (fs || isInPictureInPictureMode || isTouchLocked) {
            fabDownload.hide()
            tvModeBadge.visibility = View.GONE
        } else {
            // Shorts keeps its like/comment buttons bottom-right, so the button moves up there
            val margin = when (playerState) {
                PlayerState.HIDDEN -> 52 + 16
                PlayerState.MINI -> 52 + 16
                else -> 24
            }
            fabDownload.updateLayoutParams<FrameLayout.LayoutParams> {
                // Stay out of the way of the floating mini player
                val side = if (playerState == PlayerState.MINI && !miniOnLeft) Gravity.START else Gravity.END
                gravity = side or
                    if (playerState == PlayerState.SHORTS) Gravity.TOP else Gravity.BOTTOM
                marginStart = dpToPx(16)
                topMargin = dpToPx(8)
                bottomMargin = dpToPx(margin)
                if (buttonY >= 0f) placeMovedButton(this)
            }
            fabDownload.show()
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
                    // Late messages from a page that was just closed
                    if (playerState == PlayerState.HIDDEN) return@runOnUiThread
                    val changed = isPlaying != playing
                    isPlaying = playing
                    webView.keepActive = playing
                    currentTitle = title
                    currentUrl = url
                    lastPositionMs = positionMs
                    updateMiniPlayerUi(positionMs, durationMs)
                    if (!isInPictureInPictureMode) refreshPlayerBounds()
                    if (changed) {
                        updatePipParams()
                        updateKeepScreenOn()
                    }
                    if (playing) {
                        playerSpinner.visibility = View.GONE
                        placeholder.fadeOut()
                    }
                    syncPlaybackService(playing, title, url, positionMs, durationMs, speed)
                    if (changed) requestSegments()
                }
            },
            onUrlChanged = { url, title ->
                runOnUiThread {
                    if (playerState == PlayerState.HIDDEN) return@runOnUiThread
                    currentUrl = url
                    currentTitle = title
                    requestSegments()
                    updateMiniPlayerUi()
                    refreshPlayerBounds()
                    updateFloatingControlsVisibility()
                }
            },
            onVideoEnded = {
                runOnUiThread {
                    if (PlaybackService.sleepOnTrackEnd) {
                        // The page already paused itself and is holding back autoplay
                        PlaybackService.clearSleepAtTrackEnd()
                        applyConfigToWebView()
                        updateFloatingControlsVisibility()
                    } else if (playerState != PlayerState.HIDDEN && playerState != PlayerState.SHORTS) {
                        playNextInQueue()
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
            },
            onVideoSize = { w, h ->
                runOnUiThread {
                    videoWidth = w
                    videoHeight = h
                    refreshPlayerBounds()
                    updatePipParams()
                }
            },
            onOpenBrowse = { url ->
                runOnUiThread { YouTubeUrls.normalize(url)?.let { openUrl(it) } }
            },
            canAutoResume = { audioManager.mode == AudioManager.MODE_NORMAL },
            onSegmentSkipped = { category ->
                runOnUiThread {
                    val what = when (category) {
                        "sponsor" -> "sponsor"
                        "selfpromo" -> "self-promotion"
                        "interaction" -> "subscribe reminder"
                        "intro" -> "intro"
                        "outro" -> "end cards"
                        else -> "segment"
                    }
                    if (!isInPictureInPictureMode) Toast.makeText(this, "Skipped $what", Toast.LENGTH_SHORT).show()
                }
            },
            onCovered = { covered -> webView.pageCovered = covered },
            onVideoHeld = { url, title ->
                runOnUiThread {
                    val link = YouTubeUrls.normalize(url) ?: return@runOnUiThread
                    if (playerState != PlayerState.EXPANDED) return@runOnUiThread
                    webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    showVideoMenu(link, title)
                }
            }
        )
        webView.addJavascriptInterface(bridge, PlaybackBridge.BRIDGE_NAME)

        addDocumentStartScript(webView, PlaybackBridge.BACKGROUND_PLAY_JS)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                if (!request.isForMainFrame) return false
                if (playerState == PlayerState.HIDDEN) return !YouTubeUrls.isInAppHost(uri.host)
                val url = uri.toString()
                if (YouTubeUrls.isYouTubeHost(uri.host) && !isVideoUrl(url) && uri.path != "/shorts") {
                    openUrl(url)
                    return true
                }
                val leaving = handleExternalLink(uri)
                // The video itself led elsewhere: don't leave an empty player behind
                if (leaving && !isVideoUrl(webView.url.orEmpty())) closePlayer()
                return leaving
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                playerWarm = false
                if (url == null || url == BLANK) return
                if (playerState != PlayerState.HIDDEN) currentUrl = url
                injectBackgroundScript()
                updateFloatingControlsVisibility()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url == null || url == BLANK) {
                    if (playerState == PlayerState.HIDDEN) webView.clearHistory()
                    return
                }
                playerWarm = YouTubeUrls.isYouTubeHost(Uri.parse(url).host) && !YouTubeUrls.isShorts(url)
                if (playerState == PlayerState.HIDDEN) {
                    injectBackgroundScript()
                    webView.evaluateJavascript("window.__ftClosed = true;", null)
                    return
                }
                currentUrl = url
                playerSpinner.visibility = View.GONE
                injectBackgroundScript()
                refreshPlayerBounds()
                updateFloatingControlsVisibility()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && playerState != PlayerState.HIDDEN) {
                    closePlayer()
                    Toast.makeText(this@MainActivity, "Couldn't load the video", Toast.LENGTH_SHORT).show()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url == null || url == BLANK || playerState == PlayerState.HIDDEN) return
                // The page moved to something that is not a video: hand it to the browse surface
                val uri = Uri.parse(url)
                if (uri.path == WARM_PATH) return
                if (YouTubeUrls.isYouTubeHost(uri.host) && !isVideoUrl(url) && uri.path != "/shorts") {
                    closePlayer()
                    browseWebView.loadUrl(url)
                    return
                }
                // Shorts opened from a watch page, or the reverse
                val target = if (YouTubeUrls.isShorts(url)) PlayerState.SHORTS else PlayerState.EXPANDED
                if (isVideoUrl(url) && playerState != PlayerState.MINI && playerState != target) {
                    setPlayerState(target, animate = false)
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                recreate()
                return true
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
                fullscreenContainer.scaleX = 1f
                fullscreenContainer.scaleY = 1f
                fullscreenContainer.translationX = 0f
                fullscreenContainer.translationY = 0f
                fullscreenContainer.visibility = View.VISIBLE
                updateOrientation()
                tilt.enable()
                setFullscreenSystemBars(true)
                updateFloatingControlsVisibility()
                uiHandler.post(fullscreenTitleTick)
            }

            override fun onHideCustomView() {
                customView?.let { fullscreenContainer.removeView(it) }
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                uiHandler.removeCallbacks(fullscreenTitleTick)
                findViewById<View>(R.id.fullscreenTitle).visibility = View.GONE
                fullscreenContainer.animate().cancel()
                fullscreenContainer.scaleX = 1f
                fullscreenContainer.scaleY = 1f
                fullscreenContainer.translationY = 0f
                fullscreenContainer.visibility = View.GONE
                brightnessLevel = -1f
                window.attributes = window.attributes.apply { screenBrightness = -1f }
                tvGestureHud.visibility = View.GONE
                // Leaving with the button while the phone is still sideways goes back upright
                holdPortrait = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                fullscreenByRotation = false
                updateOrientation()
                setFullscreenSystemBars(false)
                updateFloatingControlsVisibility()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPictureInPictureMode) return
        // The phone switched between day and night. A playing video is left alone until it is closed.
        if (AppTheme.isDark(newConfig) != shownDark && !isPlaying) applyThemeNow()
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && playerState == PlayerState.EXPANDED && customView == null) {
            enterFullscreenByRotation()
        } else if (!landscape && customView != null && fullscreenByRotation) {
            webView.webChromeClient?.onHideCustomView()
        }
        updateFloatingControlsVisibility()
    }

    private fun dispatchNativeTap(normX: Float, normY: Float) {
        val targetView: View = if (customView != null) fullscreenContainer else webView
        val send: (MotionEvent) -> Unit = { event ->
            if (targetView === webView) webView.injectTouch(event) else targetView.dispatchTouchEvent(event)
        }
        val w = targetView.width
        val h = targetView.height
        if (w <= 0 || h <= 0) return

        val x = (normX.coerceIn(0.01f, 0.99f) * w)
        val y = (normY.coerceIn(0.01f, 0.99f) * h)
        val downTime = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        send(down)
        down.recycle()

        uiHandler.postDelayed({
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0)
            send(up)
            up.recycle()
        }, 45)
    }

    private fun injectBackgroundScript() {
        webView.evaluateJavascript(PlaybackBridge.BACKGROUND_PLAY_JS, null)
        applyConfigToWebView()
    }

    // On mobile data the chosen profile replaces the normal mode and quality
    private fun activeMode(): String =
        if (onMobileData && mobileProfile == MODE_AUDIO_ONLY) MODE_AUDIO_ONLY else playbackMode

    private fun activeQuality(): String =
        if (onMobileData && (mobileProfile == QUALITY_360 || mobileProfile == QUALITY_480)) mobileProfile
        else defaultQuality

    private val networkWatcher = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            runOnUiThread {
                if (mobile != onMobileData) {
                    onMobileData = mobile
                    applyConfigToWebView()
                    updateFloatingControlsVisibility()
                    updatePipParams()
                }
            }
        }
    }

    private fun requestSegments() {
        if (!sponsorBlockEnabled || playerState == PlayerState.HIDDEN || playerState == PlayerState.SHORTS) return
        extractVideoId(currentUrl)?.let { sponsorBlock.request(it) }
    }

    private fun setupWatchHelpers() {
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkWatcher)
        sponsorBlock = SponsorBlock { videoId, segments ->
            if (sponsorBlockEnabled && videoId.matches(VIDEO_ID)) {
                webView.evaluateJavascript(
                    "window.__ftSetSegments && window.__ftSetSegments('$videoId', $segments);", null
                )
            }
        }
        shortsLimit = ShortsLimit(
            this,
            isWatching = { playerState == PlayerState.SHORTS && isPlaying },
            onReached = {
                closePlayer()
                showShortsLimit()
            }
        )
        shortsLimit.start()
    }

    private fun showShortsLimit() {
        if (isFinishing || isInPictureInPictureMode) return
        MaterialAlertDialogBuilder(this)
            .setTitle("That's your Shorts for today")
            .setMessage("You set a limit of ${shortsLimit.minutes} minutes a day.")
            .setPositiveButton("Done", null)
            .setNegativeButton("5 more minutes") { _, _ ->
                shortsLimit.addFiveMinutes()
                playVideo(SHORTS_URL)
            }
            .show()
    }

    /** Long-press menu for a video in the feed. */
    private fun showVideoMenu(url: String, title: String) {
        val name = title.ifBlank { "YouTube video" }
        VideoLookup.prefetch(application, url)
        val actions = arrayOf("Play", "Play next", "Add to queue", "Download M4A (fastest)", "Download MP3", "Download MP4 (720p)", "Share")
        MaterialAlertDialogBuilder(this)
            .setTitle(name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> playVideo(url)
                    1 -> addToQueue(url, name, first = true)
                    2 -> addToQueue(url, name, first = false)
                    3 -> startDownload(url, name, DownloadService.FORMAT_M4A, "best", false)
                    4 -> startDownload(url, name, DownloadService.FORMAT_MP3, "best", false)
                    5 -> startDownload(url, name, DownloadService.FORMAT_MP4, "720", false)
                    else -> launchAway(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null
                        )
                    )
                }
            }
            .show()
    }

    private fun applyConfigToWebView() {
        updateKeepScreenOn()
        val js = "window.__ftApplyConfig && window.__ftApplyConfig(" +
            "'${activeMode()}', '${activeQuality()}', $loopEnabled, $playbackSpeed, " +
            "$hideShortsEnabled, $hideCommentsEnabled, $hideRelatedEnabled, " +
            "$autoSkipAdsEnabled, $noIdlePauseEnabled, " +
            "$audioFxEnabled, '$eqPreset', $volumeBoost, ${PlaybackService.sleepOnTrackEnd});"
        webView.evaluateJavascript(js, null)
    }

    private fun updateModeBadge() {
        if (isFullscreenNow() || isInPictureInPictureMode || isTouchLocked) {
            tvModeBadge.visibility = View.GONE
            return
        }
        val parts = mutableListOf<String>()
        when (activeMode()) {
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

    /** Like YouTube: the screen never times out during a video, but may once it is paused or audio only. */
    private fun updateKeepScreenOn() {
        val watching = isPlaying && playerState != PlayerState.HIDDEN && activeMode() != MODE_AUDIO_ONLY
        if (watching) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun canAutoPip(): Boolean =
        autoPipEnabled &&
            !suppressPip &&
            isPlaying &&
            activeMode() != MODE_AUDIO_ONLY &&
            playerState != PlayerState.HIDDEN &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun buildPipParams(): PictureInPictureParams {
        // Android rejects ratios outside roughly 0.42 to 2.39
        val ratio = (videoWidth.toFloat() / videoHeight).coerceIn(0.42f, 2.38f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).roundToInt(), 1000))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(canAutoPip())
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { setPictureInPictureParams(buildPipParams()) } catch (_: Exception) {}
        }
    }

    private fun enterPip(): Boolean = try {
        enterPictureInPictureMode(buildPipParams())
    } catch (_: Exception) {
        false
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters PiP by itself through setAutoEnterEnabled
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            canAutoPip() && powerManager.isInteractive && !isInPictureInPictureMode
        ) {
            enterPip()
        }
    }

    override fun onResume() {
        super.onResume()
        suppressPip = false
        updatePipParams()
        DownloadService.resumeInterrupted(this)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            search.close()
            placeholder.hide()
            fitPip()
        } else {
            fullscreenContainer.scaleX = 1f
            fullscreenContainer.scaleY = 1f
            fullscreenContainer.translationX = 0f
            fullscreenContainer.translationY = 0f
            mini.leaveWindow()
            // Coming back while still sideways goes straight back to fullscreen
            if (playerState == PlayerState.EXPANDED && customView == null) enterFullscreenByRotation()
        }
        webView.keepActive = isPlaying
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

    private fun isVideoUrl(url: String): Boolean = YouTubeUrls.isVideo(url)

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
        makeButtonMovable()
        tvModeBadge.setOnClickListener { showOptionsSheet() }
    }

    /** How far down the button may go: to the top of the tab bar, or of the screen's edge without one. */
    private fun buttonTravel(): Float {
        val bar = if (playerState == PlayerState.EXPANDED) 0 else resources.getDimensionPixelSize(R.dimen.nav_height)
        val height = rootContainer.height - rootContainer.paddingTop - rootContainer.paddingBottom
        return (height - bar - fabDownload.height - dpToPx(16)).toFloat().coerceAtLeast(1f)
    }

    /** Puts the button where the user left it, but never on top of the floating mini player. */
    private fun placeMovedButton(params: FrameLayout.LayoutParams) {
        params.gravity = Gravity.TOP or if (buttonOnLeft) Gravity.START else Gravity.END
        var top = dpToPx(8) + buttonY * buttonTravel()
        if (playerState == PlayerState.MINI && buttonOnLeft == miniOnLeft) {
            val card = mini.dockFrame.apply { offset(0f, -rootContainer.paddingTop.toFloat()) }
            val gap = dpToPx(12)
            if (top + fabDownload.height + gap > card.top && top < card.bottom + gap) {
                val above = card.top - gap - fabDownload.height
                top = if (above >= dpToPx(8)) above else card.bottom + gap
            }
        }
        params.topMargin = top.roundToInt()
        params.bottomMargin = 0
    }

    /** Drag the button anywhere; it settles at the nearest side and stays there from then on. */
    @SuppressLint("ClickableViewAccessibility")
    private fun makeButtonMovable() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        buttonOnLeft = prefs.getBoolean("button_left", false)
        buttonY = prefs.getFloat("button_y", -1f)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var dragging = false
        fabDownload.setOnTouchListener { button, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    button.animate().cancel()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) {
                        dragging = true
                        button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        // This is a move now, not a tap
                        val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        button.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (dragging) {
                        button.translationX = dx
                        button.translationY = dy
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                    val fromX = button.x
                    val fromY = button.y
                    buttonOnLeft = fromX + button.width / 2f < rootContainer.width / 2f
                    buttonY = ((fromY - rootContainer.paddingTop - dpToPx(8)) / buttonTravel()).coerceIn(0f, 1f)
                    prefs.edit().putBoolean("button_left", buttonOnLeft).putFloat("button_y", buttonY).apply()
                    updateFloatingControlsVisibility()
                    // Glide to its new place from where the finger let go
                    button.doOnNextLayout {
                        it.translationX = fromX - it.left
                        it.translationY = fromY - it.top
                        it.animate().translationX(0f).translationY(0f).setDuration(180).start()
                    }
                }
            }
            dragging
        }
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
        val chipNoPreview = view.findViewById<Chip>(R.id.chipNoPreview)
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

        chipInAppMini.visibility = if (playerState == PlayerState.EXPANDED) View.VISIBLE else View.GONE
        chipInAppMini.setOnClickListener {
            dialog.dismiss()
            setPlayerState(PlayerState.MINI)
        }

        chipMiniPlayer.visibility = if (playerState == PlayerState.HIDDEN) View.GONE else View.VISIBLE
        chipMiniPlayer.setOnClickListener {
            dialog.dismiss()
            if (!enterPip()) {
                Toast.makeText(this, "Pop-out isn't available on this device", Toast.LENGTH_SHORT).show()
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

        view.findViewById<Chip>(R.id.chipSponsorBlock).apply {
            isChecked = sponsorBlockEnabled
            setOnCheckedChangeListener { _, checked ->
                sponsorBlockEnabled = checked
                savePreferences()
                if (checked) requestSegments()
                else webView.evaluateJavascript("window.__ftSetSegments && window.__ftSetSegments('', []);", null)
            }
        }

        view.findViewById<ChipGroup>(R.id.chipGroupMobileData).apply {
            check(
                when (mobileProfile) {
                    QUALITY_480 -> R.id.chipData480
                    QUALITY_360 -> R.id.chipData360
                    MODE_AUDIO_ONLY -> R.id.chipDataAudio
                    else -> R.id.chipDataSame
                }
            )
            setOnCheckedStateChangeListener { _, ids ->
                mobileProfile = when (ids.firstOrNull() ?: return@setOnCheckedStateChangeListener) {
                    R.id.chipData480 -> QUALITY_480
                    R.id.chipData360 -> QUALITY_360
                    R.id.chipDataAudio -> MODE_AUDIO_ONLY
                    else -> DATA_SAME
                }
                savePreferences()
                applyConfigToWebView()
                updateFloatingControlsVisibility()
            }
        }

        view.findViewById<ChipGroup>(R.id.chipGroupShortsLimit).apply {
            check(
                when (shortsLimit.minutes) {
                    15 -> R.id.chipShorts15
                    30 -> R.id.chipShorts30
                    60 -> R.id.chipShorts60
                    else -> R.id.chipShortsOff
                }
            )
            setOnCheckedStateChangeListener { _, ids ->
                shortsLimit.minutes = when (ids.firstOrNull() ?: return@setOnCheckedStateChangeListener) {
                    R.id.chipShorts15 -> 15
                    R.id.chipShorts30 -> 30
                    R.id.chipShorts60 -> 60
                    else -> 0
                }
            }
        }

        chipNoIdlePause.isChecked = noIdlePauseEnabled
        chipNoIdlePause.setOnCheckedChangeListener { _, checked ->
            noIdlePauseEnabled = checked
            savePreferences()
            applyConfigToWebView()
        }

        chipNoPreview.isChecked = noPreviewEnabled
        chipNoPreview.setOnCheckedChangeListener { _, checked ->
            noPreviewEnabled = checked
            savePreferences()
            injectBrowseScripts()
        }

        chipHideShorts.isChecked = hideShortsEnabled
        chipHideShorts.setOnCheckedChangeListener { _, checked ->
            hideShortsEnabled = checked
            updateNavUi()
            savePreferences()
            applyConfigToWebView()
            injectBrowseScripts()
        }

        view.findViewById<Chip>(R.id.chipHidePosts).apply {
            isChecked = hidePostsEnabled
            setOnCheckedChangeListener { _, checked ->
                hidePostsEnabled = checked
                savePreferences()
                injectBrowseScripts()
            }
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
            tvSleepLabel.postDelayed({
                applyConfigToWebView()
                updateFloatingControlsVisibility()
            }, 150)
        }

        // Theme
        view.findViewById<ChipGroup>(R.id.chipGroupTheme).apply {
            check(
                when (AppTheme.current(context)) {
                    AppTheme.LIGHT -> R.id.chipThemeLight
                    AppTheme.SYSTEM -> R.id.chipThemeSystem
                    else -> R.id.chipThemeDark
                }
            )
            setOnCheckedStateChangeListener { _, ids ->
                val theme = when (ids.firstOrNull() ?: return@setOnCheckedStateChangeListener) {
                    R.id.chipThemeLight -> AppTheme.LIGHT
                    R.id.chipThemeSystem -> AppTheme.SYSTEM
                    else -> AppTheme.DARK
                }
                dialog.dismiss()
                AppTheme.set(this@MainActivity, theme)
                uiHandler.post { applyThemeNow() }
            }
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
        // With no player open, the page being browsed can still be a playlist
        val url = if (playerState == PlayerState.HIDDEN) browseWebView.url.orEmpty() else currentUrl
        val sheetTitle = if (playerState == PlayerState.HIDDEN) {
            browseWebView.title.orEmpty().removeSuffix(" - YouTube")
        } else {
            currentTitle
        }
        val isVideo = isVideoUrl(url)
        val isPlaylist = isPlaylistUrl(url)
        // Most of a download's start can already happen while the sheet is open
        if (isVideo) VideoLookup.prefetch(application, url)
        FreeTubeApp.prepareForDownloads(application)
        if (isVideo || isPlaylist) {
            downloadSection.visibility = View.VISIBLE
            tvTitle.text = sheetTitle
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
                startDownload(url, sheetTitle, DownloadService.FORMAT_MP3, "best", false)
                dialog.dismiss()
            }
            view.findViewById<View>(R.id.btnDownloadM4a).setOnClickListener {
                startDownload(url, sheetTitle, DownloadService.FORMAT_M4A, "best", false)
                dialog.dismiss()
            }
            view.findViewById<View>(R.id.btnPlaylistM4a).setOnClickListener {
                startDownload(url, sheetTitle, DownloadService.FORMAT_M4A, "best", true)
                dialog.dismiss()
            }
            btnMp4.setOnClickListener {
                startDownload(url, sheetTitle, DownloadService.FORMAT_MP4, selectedQuality(), false)
                dialog.dismiss()
            }
            btnPlaylistMp3.setOnClickListener {
                startDownload(url, sheetTitle, DownloadService.FORMAT_MP3, "best", true)
                dialog.dismiss()
            }
            btnPlaylistMp4.setOnClickListener {
                startDownload(url, sheetTitle, DownloadService.FORMAT_MP4, selectedQuality(), true)
                dialog.dismiss()
            }
        } else {
            downloadSection.visibility = View.GONE
        }

        // 9. Offline Library & Engine Update
        view.findViewById<MaterialButton>(R.id.btnOpenQueue).apply {
            text = if (PlayQueue.size == 0) "Queue" else "Queue (${PlayQueue.size})"
            setOnClickListener {
                dialog.dismiss()
                showQueue()
            }
        }

        btnOpenLibrary.setOnClickListener {
            dialog.dismiss()
            openDownloads()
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
        if (DownloadTasks.isActive(url, format, isPlaylist)) {
            Toast.makeText(this, "Already downloading. See Downloads.", Toast.LENGTH_SHORT).show()
            return
        }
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
        Toast.makeText(this, "Downloading $kind. See progress in Downloads.", Toast.LENGTH_SHORT).show()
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
        PlaybackService.push(this, intent, playing)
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
                        if (!playNextInQueue()) webView.evaluateJavascript("window.__ftNext && window.__ftNext();", null)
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
                    search.isOpen -> search.close()
                    // Back closes the comments or description before it touches the player
                    playerState == PlayerState.EXPANDED && webView.pageCovered ->
                        webView.evaluateJavascript("!!(window.__ftClosePanel && window.__ftClosePanel());") { closed ->
                            if (closed != "true" && playerState == PlayerState.EXPANDED) setPlayerState(PlayerState.MINI)
                        }
                    playerState == PlayerState.EXPANDED -> setPlayerState(PlayerState.MINI)
                    playerState == PlayerState.SHORTS -> closePlayer()
                    else -> browseBack()
                }
            }
        })
    }

    // webView is deliberately never paused in onPause/onStop, so background play keeps working.

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        search.release()
        placeholder.release()
        mini.release()
        sponsorBlock.release()
        shortsLimit.stop()
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkWatcher)
        tilt.disable()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        PlaybackService.mediaCommandListener = null
        PlaybackService.seekCommandListener = null
        DownloadService.statusListener = null
        // Also on recreation: a leaked WebView would keep playing with no way to stop it
        stopService(Intent(this, PlaybackService::class.java))
        browseWebView.destroy()
        webView.destroy()
        super.onDestroy()
    }

    private class ThemeRestore(val browseUrl: String?, val playerUrl: String?)

    companion object {
        private var afterThemeChange: ThemeRestore? = null

        private const val SHORTS_URL = "https://m.youtube.com/shorts"
        private const val SIGN_IN_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=" +
                "https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Dm%26next%3D%252F"
        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private const val WARM_PATH = "/feed/you"
        private const val WARM_URL = "https://m.youtube.com$WARM_PATH"
        private const val BLANK = "about:blank"
        private val URL_REGEX = Regex("""https?://\S+""")

        private const val PREFS_NAME = "freetube_prefs"
        private const val KEY_PLAYBACK_MODE = "playback_mode"
        private const val KEY_DEFAULT_QUALITY = "default_quality"
        private const val KEY_LOOP = "loop_enabled"
        private const val KEY_AUTO_PIP = "auto_pip_enabled"
        private const val KEY_HIDE_SHORTS = "hide_shorts_enabled"
        private const val KEY_HIDE_POSTS = "hide_posts_enabled"
        private const val KEY_HIDE_COMMENTS = "hide_comments_enabled"
        private const val KEY_HIDE_RELATED = "hide_related_enabled"
        private const val KEY_AUTO_SKIP_ADS = "auto_skip_ads_enabled"
        private const val KEY_NO_IDLE_PAUSE = "no_idle_pause_enabled"
        private const val KEY_MOBILE_PROFILE = "mobile_data_profile"
        private const val KEY_SPONSOR_BLOCK = "sponsor_block_enabled"
        private const val DATA_SAME = "same"
        private const val KEY_NO_PREVIEW = "no_preview_enabled"
        private const val KEY_SWIPE_GESTURES = "swipe_gestures_opt_in"
        private const val KEY_SCREEN_LOCK_ENABLED = "screen_lock_opt_in"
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
