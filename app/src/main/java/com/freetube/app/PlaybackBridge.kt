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
    private val onVideoEnded: () -> Unit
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
                } catch (e) {}

                // 2. Block visibilitychange / pagehide / freeze events
                const blockedEvents = new Set([
                    'visibilitychange',
                    'webkitvisibilitychange',
                    'pagehide',
                    'freeze'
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

                document.addEventListener('visibilitychange', function(e) {
                    e.stopImmediatePropagation();
                }, true);

                // 3. State & settings
                let lastUrl = location.href;
                let lastTitle = document.title;
                let attachedVideo = null;

                window.__ftMode = window.__ftMode || 'normal';
                window.__ftQuality = window.__ftQuality || 'auto';
                window.__ftLoop = Boolean(window.__ftLoop);
                window.__ftSpeed = window.__ftSpeed || 1.0;
                window.__ftHideShorts = Boolean(window.__ftHideShorts);
                window.__ftHideComments = Boolean(window.__ftHideComments);
                window.__ftHideRelated = Boolean(window.__ftHideRelated);
                window.__ftAutoSkipAds = (window.__ftAutoSkipAds !== undefined) ? Boolean(window.__ftAutoSkipAds) : true;
                window.__ftNoIdlePause = (window.__ftNoIdlePause !== undefined) ? Boolean(window.__ftNoIdlePause) : true;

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

                function attachVideoListeners() {
                    const v = document.querySelector('video');
                    if (v && v !== attachedVideo) {
                        attachedVideo = v;
                        ['play', 'playing', 'pause', 'loadedmetadata', 'durationchange', 'seeked', 'ratechange'].forEach(function(evt) {
                            v.addEventListener(evt, syncState, false);
                        });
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
                    let rules = '';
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
                            'ytm-item-section-renderer[section-identifier="comments-entry-point"],' +
                            'ytm-engagement-panel-section-list-renderer[target-id="engagement-panel-comments-section"]' +
                            '{ display: none !important; }\n';
                    }
                    if (window.__ftHideRelated) {
                        rules +=
                            'ytm-item-section-renderer[section-identifier="related-items"],' +
                            'ytm-single-column-watch-next-results-renderer ytm-item-section-renderer:not([section-identifier="comments-entry-point"]) ytm-video-with-context-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-video-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-playlist-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-radio-renderer' +
                            '{ display: none !important; }\n';
                    }

                    let styleEl = document.getElementById(styleId);
                    if (!rules) {
                        if (styleEl) styleEl.remove();
                        return;
                    }
                    if (!styleEl) {
                        styleEl = document.createElement('style');
                        styleEl.id = styleId;
                        (document.head || document.documentElement).appendChild(styleEl);
                    }
                    if (styleEl.textContent !== rules) {
                        styleEl.textContent = rules;
                    }
                }

                function applySettingsToVideo() {
                    const mode = window.__ftMode || 'normal';
                    const v = document.querySelector('video');
                    const player = getPlayer();

                    if (v) {
                        v.loop = Boolean(window.__ftLoop);
                        const targetSpeed = Number(window.__ftSpeed) || 1.0;
                        if (Math.abs(v.playbackRate - targetSpeed) > 0.01) {
                            try { v.playbackRate = targetSpeed; } catch (e) {}
                        }
                    }

                    if (mode === 'audio_only') {
                        if (v) v.muted = false;
                        ensureAudioOverlay(true);
                        setPlayerQuality(player, 'tiny');
                    } else if (mode === 'video_only') {
                        ensureAudioOverlay(false);
                        if (v) v.muted = true;
                        setPlayerQuality(player, 'medium');
                    } else {
                        ensureAudioOverlay(false);
                        if (v) v.muted = false;
                        setPlayerQuality(player, window.__ftQuality || 'auto');
                    }

                    applyCssFilters();
                }

                function tryAutoSkipAd() {
                    if (!window.__ftAutoSkipAds) return;
                    const selectors = [
                        '.ytp-skip-ad-button',
                        '.ytp-ad-skip-button',
                        '.ytp-ad-skip-button-modern',
                        'button.ytp-ad-skip-button-slot',
                        'button[id^="skip-button"]',
                        '#movie_player button[aria-label*="Skip"]'
                    ];
                    for (let i = 0; i < selectors.length; i++) {
                        const btn = document.querySelector(selectors[i]);
                        if (!btn || btn.disabled) continue;
                        const style = window.getComputedStyle(btn);
                        const visible = btn.offsetParent !== null &&
                            style.display !== 'none' &&
                            style.visibility !== 'hidden' &&
                            parseFloat(style.opacity || '1') > 0.1;
                        if (visible) {
                            try { btn.click(); } catch (e) {}
                            break;
                        }
                    }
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

                window.__ftApplyConfig = function(mode, quality, loop, speed, hideShorts, hideComments, hideRelated, autoSkipAds, noIdlePause) {
                    window.__ftMode = mode || 'normal';
                    window.__ftQuality = quality || 'auto';
                    window.__ftLoop = Boolean(loop);
                    window.__ftSpeed = Number(speed) || 1.0;
                    window.__ftHideShorts = Boolean(hideShorts);
                    window.__ftHideComments = Boolean(hideComments);
                    window.__ftHideRelated = Boolean(hideRelated);
                    window.__ftAutoSkipAds = Boolean(autoSkipAds);
                    window.__ftNoIdlePause = Boolean(noIdlePause);
                    applySettingsToVideo();
                    syncState();
                };

                let tickCount = 0;
                setInterval(function() {
                    attachVideoListeners();
                    applySettingsToVideo();
                    tryAutoSkipAd();
                    preventIdlePause();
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
                    const v = document.querySelector('video');
                    if (v) v.play().catch(function(){});
                };
                window.__ftPause = function() {
                    const v = document.querySelector('video');
                    if (v) v.pause();
                };
                window.__ftToggle = function() {
                    const v = document.querySelector('video');
                    if (!v) return;
                    if (v.paused) v.play().catch(function(){}); else v.pause();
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
    }
}
