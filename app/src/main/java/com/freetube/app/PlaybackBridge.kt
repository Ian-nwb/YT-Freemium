package com.freetube.app

import android.webkit.JavascriptInterface

/**
 * JavaScript bridge between m.youtube.com and FreeTube's PlaybackService / MainActivity.
 * Handles background/screen-off playback, Data Saver modes, Default Quality Lock,
 * Loop, Playback Speed, Hide Shorts / Comments / Related, and MediaSession controls.
 */
class PlaybackBridge(
    private val onPlaybackChanged: (
        isPlaying: Boolean,
        title: String,
        url: String,
        positionMs: Long,
        durationMs: Long,
        speed: Float
    ) -> Unit,
    private val onUrlChanged: (url: String, title: String) -> Unit,
    private val onVideoEnded: () -> Unit,
    private val onTapRequested: (normX: Float, normY: Float) -> Unit,
    private val onFullscreenChanged: (isFullscreen: Boolean) -> Unit
) {

    @JavascriptInterface
    fun notifyPlayback(
        isPlaying: Boolean,
        title: String,
        url: String,
        positionMs: Long,
        durationMs: Long,
        speed: Float
    ) {
        onPlaybackChanged(isPlaying, cleanTitle(title), url, positionMs, durationMs, speed)
    }

    @JavascriptInterface
    fun notifyNavigation(url: String, title: String) {
        onUrlChanged(url, cleanTitle(title))
    }

    @JavascriptInterface
    fun notifyEnded() {
        onVideoEnded()
    }

    @JavascriptInterface
    fun tapAt(normX: Float, normY: Float) {
        onTapRequested(normX, normY)
    }

    @JavascriptInterface
    fun notifyFullscreen(isFullscreen: Boolean) {
        onFullscreenChanged(isFullscreen)
    }

    private fun cleanTitle(raw: String): String {
        return raw.replace(" - YouTube", "").trim().ifEmpty { "FreeTube" }
    }

    companion object {
        const val BRIDGE_NAME = "FreeTubeBridge"

        val BACKGROUND_PLAY_JS: String = """
            (function() {
                if (window.__freetubeInjected) return;
                window.__freetubeInjected = true;

                // 1. Spoof Page Visibility API
                try {
                    Object.defineProperty(document, 'hidden', {
                        get: function() { return false; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'visibilityState', {
                        get: function() { return 'visible'; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'webkitHidden', {
                        get: function() { return false; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'webkitVisibilityState', {
                        get: function() { return 'visible'; },
                        configurable: true
                    });
                    document.hasFocus = function() { return true; };
                } catch (e) {}

                // 2. Block visibilitychange / pagehide / freeze / blur events
                const blockedEvents = new Set([
                    'visibilitychange',
                    'webkitvisibilitychange',
                    'pagehide',
                    'freeze',
                    'blur'
                ]);

                const origDocAdd = Document.prototype.addEventListener;
                Document.prototype.addEventListener = function(type, listener, options) {
                    if (blockedEvents.has(type)) return;
                    return origDocAdd.call(this, type, listener, options);
                };

                const origWinAdd = Window.prototype.addEventListener;
                Window.prototype.addEventListener = function(type, listener, options) {
                    if (blockedEvents.has(type)) return;
                    return origWinAdd.call(this, type, listener, options);
                };

                ['visibilitychange', 'webkitvisibilitychange', 'pagehide', 'freeze'].forEach(function(evt) {
                    origDocAdd.call(document, evt, function(e) {
                        e.stopImmediatePropagation();
                    }, true);
                    origWinAdd.call(window, evt, function(e) {
                        e.stopImmediatePropagation();
                    }, true);
                });
                origWinAdd.call(window, 'blur', function(e) {
                    if (e.target === window) e.stopImmediatePropagation();
                }, true);

                // 3. State & settings
                let lastUrl = location.href;
                let lastTitle = document.title;
                let attachedVideo = null;
                let lastUserTouchMs = 0;
                let autoResumeTimestamps = [];
                window.__ftUserPaused = false;

                ['touchstart', 'pointerdown', 'mousedown', 'keydown'].forEach(function(evt) {
                    origDocAdd.call(document, evt, function() {
                        lastUserTouchMs = Date.now();
                    }, true);
                });

                window.__ftMode = window.__ftMode || 'normal';
                window.__ftQuality = window.__ftQuality || 'auto';
                window.__ftLoop = Boolean(window.__ftLoop);
                window.__ftSpeed = window.__ftSpeed || 1.0;
                window.__ftHideShorts = Boolean(window.__ftHideShorts);
                window.__ftHideComments = Boolean(window.__ftHideComments);
                window.__ftHideRelated = Boolean(window.__ftHideRelated);
                window.__ftAutoSkipAds = (window.__ftAutoSkipAds !== undefined) ? Boolean(window.__ftAutoSkipAds) : true;
                window.__ftNoIdlePause = (window.__ftNoIdlePause !== undefined) ? Boolean(window.__ftNoIdlePause) : true;
                window.__ftAudioFxEnabled = Boolean(window.__ftAudioFxEnabled);
                window.__ftEqPreset = window.__ftEqPreset || 'flat';
                window.__ftVolumeBoost = Number(window.__ftVolumeBoost) || 1.0;

                function syncState() {
                    const v = document.querySelector('video');
                    const playing = v ? (!v.paused && !v.ended) : false;
                    const posMs = (v && isFinite(v.currentTime)) ? Math.floor(v.currentTime * 1000) : 0;
                    const durMs = (v && isFinite(v.duration) && v.duration > 0) ? Math.floor(v.duration * 1000) : 0;
                    const speed = (v && isFinite(v.playbackRate)) ? v.playbackRate : 1.0;
                    if (window.$BRIDGE_NAME) {
                        window.$BRIDGE_NAME.notifyPlayback(
                            playing,
                            document.title || 'FreeTube',
                            location.href,
                            posMs,
                            durMs,
                            speed
                        );
                    }
                }

                function onEndedHandler() {
                    const v = document.querySelector('video');
                    if (window.__ftLoop && v) {
                        window.__ftUserPaused = false;
                        v.currentTime = 0;
                        v.play().catch(function(){});
                        syncState();
                        return;
                    }
                    if (window.$BRIDGE_NAME) {
                        window.$BRIDGE_NAME.notifyEnded();
                    }
                    syncState();
                }

                function onVideoPlayHandler() {
                    window.__ftUserPaused = false;
                    syncState();
                }

                function onVideoPauseHandler() {
                    const v = document.querySelector('video');
                    if (!v || v.ended) {
                        syncState();
                        return;
                    }
                    const now = Date.now();
                    // If the user tapped the screen recently or explicitly pressed Pause, respect it
                    if (window.__ftUserPaused || (now - lastUserTouchMs < 1300)) {
                        window.__ftUserPaused = true;
                        syncState();
                        return;
                    }
                    // Otherwise it's an involuntary screen-off / background pause — resume automatically
                    autoResumeTimestamps = autoResumeTimestamps.filter(function(t) { return now - t < 6000; });
                    if (autoResumeTimestamps.length < 6) {
                        autoResumeTimestamps.push(now);
                        setTimeout(function() {
                            const vid = document.querySelector('video');
                            if (vid && vid.paused && !vid.ended && !window.__ftUserPaused) {
                                vid.play().catch(function(){});
                            }
                        }, 120);
                    }
                    syncState();
                }

                function attachVideoListeners() {
                    const v = document.querySelector('video');
                    if (v && v !== attachedVideo) {
                        attachedVideo = v;
                        ['loadedmetadata', 'durationchange', 'seeked', 'ratechange'].forEach(function(evt) {
                            v.addEventListener(evt, syncState, false);
                        });
                        v.addEventListener('play', onVideoPlayHandler, false);
                        v.addEventListener('playing', onVideoPlayHandler, false);
                        v.addEventListener('pause', onVideoPauseHandler, false);
                        v.addEventListener('ended', onEndedHandler, false);
                        applySettingsToVideo();
                        syncState();
                    }
                }

                function getPlayer() {
                    return document.getElementById('movie_player') ||
                        document.querySelector('.html5-video-player');
                }

                function setPlayerQuality(player, qualityCode) {
                    if (!player) return;
                    try {
                        if (qualityCode === 'auto') {
                            if (typeof player.setPlaybackQualityRange === 'function') {
                                player.setPlaybackQualityRange('auto', 'highres');
                            }
                        } else {
                            if (typeof player.setPlaybackQualityRange === 'function') {
                                player.setPlaybackQualityRange(qualityCode, qualityCode);
                            }
                            if (typeof player.setPlaybackQuality === 'function') {
                                player.setPlaybackQuality(qualityCode);
                            }
                        }
                    } catch (e) {}
                }

                function ensureAudioOverlay(show) {
                    let overlay = document.getElementById('__ft_audio_overlay');
                    const container = document.querySelector('#player-container-id, #player, .player-container');
                    const v = document.querySelector('video');
                    if (!show) {
                        if (overlay) overlay.remove();
                        if (v) v.style.opacity = '';
                        return;
                    }
                    if (v) v.style.opacity = '0';
                    if (!overlay && container) {
                        overlay = document.createElement('div');
                        overlay.id = '__ft_audio_overlay';
                        overlay.style.cssText =
                            'position:absolute;inset:0;z-index:20;pointer-events:none;' +
                            'display:flex;flex-direction:column;align-items:center;justify-content:center;' +
                            'background:#0F0F0F;color:#E4E4E7;font-family:sans-serif;text-align:center;padding:16px;';
                        overlay.innerHTML =
                            '<div style="font-size:15px;font-weight:600;letter-spacing:0.3px;">Audio Only</div>' +
                            '<div style="font-size:12px;color:#A1A1AA;margin-top:4px;">Data Saver Active (144p stream hidden)</div>';
                        if (getComputedStyle(container).position === 'static') {
                            container.style.position = 'relative';
                        }
                        container.appendChild(overlay);
                    }
                }

                function applyCssFilters() {
                    const styleId = '__ft_filters_style';
                    // Always hide YouTube's "Open App" prompt in the top bar
                    let rules =
                        'ytm-open-app-button-renderer,' +
                        'ytm-mobile-topbar-renderer a[href^="intent://"],' +
                        'ytm-mobile-topbar-renderer a[href*="play.google.com"],' +
                        'ytm-mobile-topbar-renderer a[href*="open_app"],' +
                        'ytm-mobile-topbar-renderer button[aria-label="Open App"],' +
                        'header a[href^="intent://"],' +
                        '.open-app-button' +
                        '{ display: none !important; }\n';

                    // DOM fallback for dynamic "Open App" pill button in mobile topbar
                    const topBar = document.querySelector('ytm-mobile-topbar-renderer, header, #header-bar, .mobile-topbar-header');
                    if (topBar) {
                        const headerControls = topBar.querySelectorAll('a, button, ytm-button-renderer, c3-material-button');
                        for (let i = 0; i < headerControls.length; i++) {
                            const el = headerControls[i];
                            const txt = (el.innerText || el.textContent || '').trim().toLowerCase();
                            const aria = (el.getAttribute('aria-label') || '').trim().toLowerCase();
                            if (txt === 'open app' || aria === 'open app') {
                                el.style.display = 'none';
                            }
                        }
                    }

                    if (window.__ftHideShorts) {
                        rules +=
                            'ytm-reel-shelf-renderer,' +
                            'ytm-shorts-lockup-view-model,' +
                            'ytm-pivot-bar-item-renderer:has(.pivot-shorts),' +
                            'ytm-pivot-bar-item-renderer:has(a[href*="/shorts"]),' +
                            'ytm-rich-section-renderer:has(ytm-reel-shelf-renderer),' +
                            'ytm-rich-item-renderer:has(a[href^="/shorts/"]),' +
                            'ytm-video-with-context-renderer:has(a[href^="/shorts/"])' +
                            '{ display: none !important; }\n';
                    }
                    if (window.__ftHideComments) {
                        rules +=
                            'ytm-comment-section-renderer,' +
                            'ytm-comments-entry-point-header-renderer,' +
                            'ytm-comments-entry-point-teaser-renderer,' +
                            'ytm-comments-entry-point-renderer,' +
                            'ytm-comment-teaser-renderer,' +
                            'ytm-video-metadata-carousel-view-model,' +
                            'video-metadata-carousel-view-model,' +
                            'ytm-item-section-renderer[section-identifier*="comment"],' +
                            'ytm-engagement-panel-section-list-renderer[target-id*="comment"],' +
                            '[class*="comments-entry-point"],' +
                            '[class*="comment-teaser"]' +
                            '{ display: none !important; }\n';
                    }
                    if (window.__ftHideRelated) {
                        rules +=
                            'ytm-item-section-renderer[section-identifier="related-items"],' +
                            'ytm-single-column-watch-next-results-renderer ytm-item-section-renderer:not([section-identifier*="comment"]) ytm-video-with-context-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-video-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-playlist-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-radio-renderer' +
                            '{ display: none !important; }\n';
                    }

                    // Mini-player docked mode: display only the live 16:9 video edge-to-edge
                    rules +=
                        'html.__ft_mini_player, html.__ft_mini_player body { overflow: hidden !important; background: #000 !important; }\n' +
                        'html.__ft_mini_player ytm-mobile-topbar-renderer,' +
                        'html.__ft_mini_player header,' +
                        'html.__ft_mini_player #header-bar,' +
                        'html.__ft_mini_player ytm-single-column-watch-next-results-renderer,' +
                        'html.__ft_mini_player ytm-pivot-bar-renderer,' +
                        'html.__ft_mini_player .player-controls-content,' +
                        'html.__ft_mini_player .ytp-chrome-top,' +
                        'html.__ft_mini_player .ytp-chrome-bottom' +
                        '{ display: none !important; }\n' +
                        'html.__ft_mini_player #player-container-id,' +
                        'html.__ft_mini_player #player,' +
                        'html.__ft_mini_player .player-container,' +
                        'html.__ft_mini_player #movie_player' +
                        '{ position: fixed !important; inset: 0 !important; width: 100vw !important; height: 100vh !important; max-height: 100vh !important; margin: 0 !important; padding: 0 !important; z-index: 99999 !important; background: #000 !important; }\n' +
                        'html.__ft_mini_player video' +
                        '{ width: 100% !important; height: 100% !important; object-fit: cover !important; left: 0 !important; top: 0 !important; }\n';

                    let styleEl = document.getElementById(styleId);
                    if (!rules) {
                        if (styleEl) styleEl.remove();
                    } else {
                        if (!styleEl) {
                            styleEl = document.createElement('style');
                            styleEl.id = styleId;
                            (document.head || document.documentElement).appendChild(styleEl);
                        }
                        if (styleEl.textContent !== rules) {
                            styleEl.textContent = rules;
                        }
                    }

                    // DOM fallback for obfuscated/carousel mobile Comments teaser cards
                    if (!window.__ftHideComments) {
                        document.querySelectorAll('[data-ft-hidden-comment="1"]').forEach(function(el) {
                            el.style.display = '';
                            el.removeAttribute('data-ft-hidden-comment');
                        });
                    } else if (location.pathname.indexOf('/watch') === 0) {
                        const candidates = document.querySelectorAll(
                            'ytm-item-section-renderer, ytm-slim-video-metadata-section-renderer > *, ytm-watch-metadata-carousel-view-model, [class*="carousel"], [class*="entry-point"]'
                        );
                        for (let i = 0; i < candidates.length; i++) {
                            const el = candidates[i];
                            if (el.getAttribute('data-ft-hidden-comment') === '1') continue;
                            if (el.querySelector('video, ytm-slim-owner-renderer, ytm-slim-video-information-renderer, ytm-slim-video-action-bar-renderer')) continue;
                            const headerEl = el.querySelector('h2, h3, [role="heading"], span, div');
                            const rawText = (el.innerText || '').trim();
                            const firstLine = rawText.split('\n')[0].trim();
                            if (/^comments(\s+[\d.,kmb]+)?$/i.test(firstLine) ||
                                (headerEl && /^comments(\s+[\d.,kmb]+)?$/i.test((headerEl.innerText || '').trim()))) {
                                el.style.display = 'none';
                                el.setAttribute('data-ft-hidden-comment', '1');
                            }
                        }
                    }
                }

                let lastQualityKey = '';

                function applySettingsToVideo() {
                    const mode = window.__ftMode || 'normal';
                    const v = document.querySelector('video');
                    const player = getPlayer();
                    const isAd = Boolean(player && player.classList && player.classList.contains('ad-showing'));

                    if (v) {
                        v.loop = !isAd && Boolean(window.__ftLoop);
                        const targetSpeed = isAd ? 1.0 : (Number(window.__ftSpeed) || 1.0);
                        if (Math.abs(v.playbackRate - targetSpeed) > 0.01) {
                            try { v.playbackRate = targetSpeed; } catch (e) {}
                        }
                    }

                    let desiredQuality = window.__ftQuality || 'auto';
                    if (mode === 'audio_only') {
                        if (v) v.muted = false;
                        ensureAudioOverlay(true);
                        desiredQuality = 'tiny';
                    } else if (mode === 'video_only') {
                        ensureAudioOverlay(false);
                        if (v) v.muted = true;
                        desiredQuality = 'medium';
                    } else {
                        ensureAudioOverlay(false);
                        if (v) v.muted = false;
                    }

                    // Only change player quality when mode/quality/URL changes and never during an ad
                    if (player && !isAd) {
                        const qKey = mode + '|' + desiredQuality + '|' + location.href;
                        if (qKey !== lastQualityKey) {
                            lastQualityKey = qKey;
                            if (desiredQuality !== 'auto' || mode === 'normal') {
                                setPlayerQuality(player, desiredQuality);
                            }
                        }
                    }

                    applyCssFilters();
                }

                window.__ftResetPullTouch = function() {
                    lastUserTouchMs = 0;
                    autoResumeTimestamps = [];
                    if (!window.__ftUserPaused) {
                        const v = document.querySelector('video');
                        if (v && v.paused && !v.ended) {
                            v.play().catch(function(){});
                        }
                    }
                };

                let lastSkipTapMs = 0;

                function isElementVisible(el) {
                    if (!el || el.disabled) return false;
                    const style = window.getComputedStyle(el);
                    if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') <= 0.1) {
                        return false;
                    }
                    const rect = el.getBoundingClientRect();
                    return rect.width > 12 && rect.height > 12;
                }

                function findClickableSkipButton() {
                    const knownSelectors = [
                        '.ytp-skip-ad-button',
                        '.ytp-ad-skip-button',
                        '.ytp-ad-skip-button-modern',
                        '.ytp-ad-skip-button-slot button',
                        '.ytp-skip-ad-button-container button',
                        'button[id^="skip-button"]',
                        '#movie_player button[class*="skip"]'
                    ];
                    for (let i = 0; i < knownSelectors.length; i++) {
                        const list = document.querySelectorAll(knownSelectors[i]);
                        for (let j = 0; j < list.length; j++) {
                            const btn = list[j];
                            if (!isElementVisible(btn)) continue;
                            const txt = (btn.innerText || btn.textContent || btn.getAttribute('aria-label') || '').trim();
                            // Wait while countdown is still running (e.g. "5", "Skip in 3")
                            if (/^\d+$/.test(txt) || /skip\s+in\s+\d+/i.test(txt)) continue;
                            return btn;
                        }
                    }

                    // Fallback: scan visible buttons inside player whose label is literally "Skip" / "Skip Ad" / "Skip Ads"
                    const playerRoot = document.querySelector('#movie_player, .html5-video-player, #player-container-id, #player') || document;
                    const allBtns = playerRoot.querySelectorAll('button, [role="button"]');
                    for (let i = 0; i < allBtns.length; i++) {
                        const btn = allBtns[i];
                        if (!isElementVisible(btn)) continue;
                        const txt = (btn.innerText || btn.textContent || '').trim();
                        const aria = (btn.getAttribute('aria-label') || '').trim();
                        if (/^skip(\s+ads?)?$/i.test(txt) || /^skip(\s+ads?)?$/i.test(aria)) {
                            return btn;
                        }
                    }
                    return null;
                }

                function tryAutoSkipAd() {
                    if (!window.__ftAutoSkipAds) return;
                    const now = Date.now();
                    if (now - lastSkipTapMs < 1100) return;

                    const btn = findClickableSkipButton();
                    if (!btn) return;

                    lastSkipTapMs = now;
                    const rect = btn.getBoundingClientRect();
                    const cx = rect.left + rect.width / 2;
                    const cy = rect.top + rect.height / 2;
                    const vw = window.innerWidth || document.documentElement.clientWidth || 1;
                    const vh = window.innerHeight || document.documentElement.clientHeight || 1;

                    // 1. Trigger a real trusted native Android touch tap on the Skip button
                    if (window.$BRIDGE_NAME && typeof window.$BRIDGE_NAME.tapAt === 'function' &&
                        cx > 0 && cy > 0 && cx < vw && cy < vh) {
                        try {
                            window.$BRIDGE_NAME.tapAt(cx / vw, cy / vh);
                        } catch (e) {}
                    }

                    // 2. Also fire JS click events as fallback
                    try {
                        ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(type) {
                            btn.dispatchEvent(new MouseEvent(type, {
                                bubbles: true,
                                cancelable: true,
                                view: window,
                                clientX: cx,
                                clientY: cy
                            }));
                        });
                        btn.click();
                    } catch (e) {}

                    // 3. Screen-off / background guarantee: if the clickable Skip button is still
                    //    present on an active ad 350ms later, advance the ad video to its end.
                    setTimeout(function() {
                        if (!window.__ftAutoSkipAds) return;
                        const adShowing = document.querySelector('#movie_player.ad-showing, .html5-video-player.ad-showing');
                        if (!adShowing || !findClickableSkipButton()) return;
                        const v = document.querySelector('video');
                        if (v && isFinite(v.duration) && v.duration > 0) {
                            try {
                                v.currentTime = v.duration;
                                if (v.paused) v.play().catch(function(){});
                            } catch (e) {}
                        }
                    }, 350);
                }

                function preventIdlePause() {
                    if (!window.__ftNoIdlePause) return;
                    const v = document.querySelector('video');
                    if (v && !v.paused && !v.ended) {
                        try { window._lact = Date.now(); } catch (e) {}
                    }
                    const dialogs = document.querySelectorAll(
                        'ytm-confirm-dialog-renderer, yt-confirm-dialog-renderer, tp-yt-paper-dialog, dialog, .ytm-dialog-container'
                    );
                    for (let i = 0; i < dialogs.length; i++) {
                        const dlg = dialogs[i];
                        const txt = (dlg.innerText || dlg.textContent || '').toLowerCase();
                        if (txt.includes('continue watching') || txt.includes('still watching') || txt.includes('video paused')) {
                            const buttons = dlg.querySelectorAll('button, c3-material-button, yt-button-renderer');
                            for (let j = 0; j < buttons.length; j++) {
                                const b = buttons[j];
                                const label = (b.innerText || b.getAttribute('aria-label') || '').trim().toLowerCase();
                                if (label === 'yes' || label === 'continue' || label === 'ok' || label.includes('continue')) {
                                    try { b.click(); } catch (e) {}
                                    if (v && v.paused) {
                                        try { v.play().catch(function(){}); } catch (e) {}
                                    }
                                    return;
                                }
                            }
                        }
                    }
                }

                // Web Audio Equalizer + Volume Boost (Bypass Volume)
                let ftAudioCtx = null;
                let ftBass = null;
                let ftMid = null;
                let ftTreble = null;
                let ftGain = null;
                let ftLimiter = null;

                const EQ_PRESETS = {
                    flat:  [0, 0, 0],
                    bass:  [7, 0, 1],
                    vocal: [-2, 5, 2],
                    rock:  [5, -1, 5],
                    soft:  [-3, 1, -4]
                };

                function ensureAudioGraph(v) {
                    if (!v) return false;
                    // Only attach to MSE blob streams or elements without cross-origin restrictions
                    if (v.src && v.src.indexOf('blob:') !== 0 && v.src.indexOf(location.origin) !== 0) {
                        return false;
                    }
                    try {
                        const AudioCtx = window.AudioContext || window.webkitAudioContext;
                        if (!AudioCtx) return false;
                        if (!ftAudioCtx) {
                            ftAudioCtx = new AudioCtx();
                            ftBass = ftAudioCtx.createBiquadFilter();
                            ftBass.type = 'lowshelf';
                            ftBass.frequency.value = 120;

                            ftMid = ftAudioCtx.createBiquadFilter();
                            ftMid.type = 'peaking';
                            ftMid.frequency.value = 1000;
                            ftMid.Q.value = 1.0;

                            ftTreble = ftAudioCtx.createBiquadFilter();
                            ftTreble.type = 'highshelf';
                            ftTreble.frequency.value = 6000;

                            ftGain = ftAudioCtx.createGain();
                            ftGain.gain.value = 1.0;

                            ftLimiter = ftAudioCtx.createDynamicsCompressor();
                            ftLimiter.threshold.value = -2;
                            ftLimiter.knee.value = 6;
                            ftLimiter.ratio.value = 12;
                            ftLimiter.attack.value = 0.003;
                            ftLimiter.release.value = 0.15;

                            ftBass.connect(ftMid);
                            ftMid.connect(ftTreble);
                            ftTreble.connect(ftGain);
                            ftGain.connect(ftLimiter);
                            ftLimiter.connect(ftAudioCtx.destination);
                        }
                        if (!v.__ftSourceNode) {
                            v.__ftSourceNode = ftAudioCtx.createMediaElementSource(v);
                            v.__ftSourceNode.connect(ftBass);
                        }
                        if (ftAudioCtx.state === 'suspended') {
                            ftAudioCtx.resume().catch(function(){});
                        }
                        return true;
                    } catch (e) {
                        return false;
                    }
                }

                function applyAudioFx() {
                    const v = document.querySelector('video');
                    if (!v) return;
                    if (!window.__ftAudioFxEnabled) {
                        if (ftAudioCtx && ftBass && ftMid && ftTreble && ftGain) {
                            ftBass.gain.value = 0;
                            ftMid.gain.value = 0;
                            ftTreble.gain.value = 0;
                            ftGain.gain.value = 1.0;
                            if (ftAudioCtx.state === 'suspended' && !v.paused) {
                                ftAudioCtx.resume().catch(function(){});
                            }
                        }
                        return;
                    }
                    if (!ensureAudioGraph(v)) return;
                    const gains = EQ_PRESETS[window.__ftEqPreset] || EQ_PRESETS.flat;
                    ftBass.gain.value = gains[0];
                    ftMid.gain.value = gains[1];
                    ftTreble.gain.value = gains[2];
                    const boost = Math.max(1.0, Math.min(2.5, Number(window.__ftVolumeBoost) || 1.0));
                    ftGain.gain.value = boost;
                }

                let lastFullscreen = false;
                function syncFullscreen() {
                    const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
                    const player = getPlayer();
                    const playerFs = Boolean(player && player.classList && player.classList.contains('ytp-fullscreen'));
                    const bodyFs = Boolean(document.body && document.body.classList && (
                        document.body.classList.contains('fullscreen') ||
                        document.body.classList.contains('watch-fullscreen')
                    ));
                    const isFs = Boolean(fsEl || playerFs || bodyFs);
                    if (isFs !== lastFullscreen) {
                        lastFullscreen = isFs;
                        if (window.$BRIDGE_NAME && typeof window.$BRIDGE_NAME.notifyFullscreen === 'function') {
                            window.$BRIDGE_NAME.notifyFullscreen(isFs);
                        }
                    }
                }

                document.addEventListener('fullscreenchange', syncFullscreen, false);
                document.addEventListener('webkitfullscreenchange', syncFullscreen, false);

                window.__ftApplyConfig = function(
                    mode, quality, loop, speed,
                    hideShorts, hideComments, hideRelated,
                    autoSkipAds, noIdlePause,
                    audioFxEnabled, eqPreset, volumeBoost
                ) {
                    window.__ftMode = mode || 'normal';
                    window.__ftQuality = quality || 'auto';
                    window.__ftLoop = Boolean(loop);
                    window.__ftSpeed = Number(speed) || 1.0;
                    window.__ftHideShorts = Boolean(hideShorts);
                    window.__ftHideComments = Boolean(hideComments);
                    window.__ftHideRelated = Boolean(hideRelated);
                    window.__ftAutoSkipAds = Boolean(autoSkipAds);
                    window.__ftNoIdlePause = Boolean(noIdlePause);
                    window.__ftAudioFxEnabled = Boolean(audioFxEnabled);
                    window.__ftEqPreset = eqPreset || 'flat';
                    window.__ftVolumeBoost = Number(volumeBoost) || 1.0;
                    applySettingsToVideo();
                    applyAudioFx();
                    syncState();
                };

                let tickCount = 0;
                setInterval(function() {
                    attachVideoListeners();
                    applySettingsToVideo();
                    applyAudioFx();
                    tryAutoSkipAd();
                    preventIdlePause();
                    syncFullscreen();
                    tickCount++;
                    if (location.href !== lastUrl || document.title !== lastTitle) {
                        lastUrl = location.href;
                        lastTitle = document.title;
                        if (window.$BRIDGE_NAME) {
                            window.$BRIDGE_NAME.notifyNavigation(lastUrl, lastTitle || 'FreeTube');
                        }
                        syncState();
                    } else if (tickCount % 3 === 0) {
                        const v = document.querySelector('video');
                        if (v && !v.paused && !v.ended) syncState();
                    }
                }, 800);

                window.__ftPlay = function() {
                    window.__ftUserPaused = false;
                    autoResumeTimestamps = [];
                    const v = document.querySelector('video');
                    if (!v) return;
                    v.play().catch(function(){});
                    setTimeout(function() {
                        const vid = document.querySelector('video');
                        if (vid && vid.paused && !vid.ended && !window.__ftUserPaused) {
                            vid.play().catch(function(){});
                        }
                    }, 220);
                    setTimeout(function() {
                        const vid = document.querySelector('video');
                        if (vid && vid.paused && !vid.ended && !window.__ftUserPaused) {
                            vid.play().catch(function(){});
                        }
                    }, 550);
                };
                window.__ftPause = function() {
                    window.__ftUserPaused = true;
                    const v = document.querySelector('video');
                    if (v) v.pause();
                };
                window.__ftToggle = function() {
                    const v = document.querySelector('video');
                    if (!v) return;
                    if (v.paused) {
                        window.__ftPlay();
                    } else {
                        window.__ftPause();
                    }
                };
                window.__ftOnScreenOff = function() {
                    if (window.__ftUserPaused) return;
                    const v = document.querySelector('video');
                    if (v && v.paused && !v.ended) {
                        v.play().catch(function(){});
                    }
                };
                window.__ftSeekTo = function(posMs) {
                    const v = document.querySelector('video');
                    if (!v) return;
                    const sec = Math.max(0, posMs / 1000.0);
                    if (isFinite(v.duration) && v.duration > 0) {
                        v.currentTime = Math.min(v.duration, sec);
                    } else {
                        v.currentTime = sec;
                    }
                    syncState();
                };
                window.__ftSeekBy = function(deltaSec) {
                    const v = document.querySelector('video');
                    if (!v) return;
                    const target = Math.max(0, (v.currentTime || 0) + deltaSec);
                    if (isFinite(v.duration) && v.duration > 0) {
                        v.currentTime = Math.min(v.duration, target);
                    } else {
                        v.currentTime = target;
                    }
                    syncState();
                };
                window.__ftNext = function() {
                    const nextBtn =
                        document.querySelector('button[aria-label="Next video"]') ||
                        document.querySelector('button[aria-label="Next"]') ||
                        document.querySelector('.ytp-next-button') ||
                        document.querySelector('a.ytp-next-button');
                    if (nextBtn) {
                        nextBtn.click();
                        return;
                    }
                    const nextLink = document.querySelector('ytm-compact-video-renderer a[href*="/watch?v="]');
                    if (nextLink) nextLink.click();
                };
                window.__ftPrev = function() {
                    const v = document.querySelector('video');
                    if (v && v.currentTime > 4) {
                        v.currentTime = 0;
                        syncState();
                        return;
                    }
                    const prevBtn =
                        document.querySelector('button[aria-label="Previous video"]') ||
                        document.querySelector('button[aria-label="Previous"]') ||
                        document.querySelector('.ytp-prev-button');
                    if (prevBtn) {
                        prevBtn.click();
                        return;
                    }
                    history.back();
                };
            })();
        """.trimIndent()

        fun buildBrowseFilterJs(hideShorts: Boolean): String = """
            (function() {
                // Prevent browseWebView inline video previews from stealing Chromium media focus
                if (!window.__ftBrowseMediaBlocked) {
                    window.__ftBrowseMediaBlocked = true;
                    try {
                        HTMLMediaElement.prototype.play = function() {
                            try { this.pause(); } catch (e) {}
                            return Promise.resolve();
                        };
                    } catch (e) {}
                }
                document.querySelectorAll('video, audio').forEach(function(m) {
                    try { m.pause(); m.removeAttribute('src'); } catch (e) {}
                });

                var styleId = '__ft_browse_style';
                var rules =
                    'ytm-open-app-button-renderer,' +
                    'ytm-mobile-topbar-renderer a[href^="intent://"],' +
                    'ytm-mobile-topbar-renderer a[href*="play.google.com"],' +
                    'ytm-mobile-topbar-renderer a[href*="open_app"],' +
                    'ytm-mobile-topbar-renderer button[aria-label="Open App"],' +
                    'header a[href^="intent://"],' +
                    '.open-app-button,' +
                    'ytm-video-preview-renderer,' +
                    'ytm-inline-playback-renderer video' +
                    '{ display: none !important; }\n';
                if ($hideShorts) {
                    rules +=
                        'ytm-reel-shelf-renderer,' +
                        'ytm-shorts-lockup-view-model,' +
                        'ytm-pivot-bar-item-renderer:has(.pivot-shorts),' +
                        'ytm-pivot-bar-item-renderer:has(a[href*="/shorts"]),' +
                        'ytm-rich-section-renderer:has(ytm-reel-shelf-renderer),' +
                        'ytm-rich-item-renderer:has(a[href^="/shorts/"]),' +
                        'ytm-video-with-context-renderer:has(a[href^="/shorts/"]) { display: none !important; }\n';
                }
                var el = document.getElementById(styleId);
                if (!el) {
                    el = document.createElement('style');
                    el.id = styleId;
                    (document.head || document.documentElement).appendChild(el);
                }
                el.textContent = rules;
            })();
        """.trimIndent()
    }
}
