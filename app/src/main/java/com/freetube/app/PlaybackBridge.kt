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
    private val onFullscreenChanged: (isFullscreen: Boolean) -> Unit,
    private val onVideoSize: (width: Int, height: Int) -> Unit,
    private val onOpenBrowse: (url: String) -> Unit,
    private val canAutoResume: () -> Boolean,
    private val onSegmentSkipped: (category: String) -> Unit,
    private val onCovered: (covered: Boolean) -> Unit,
    private val onVideoHeld: (url: String, title: String) -> Unit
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

    @JavascriptInterface
    fun notifyVideoSize(width: Int, height: Int) {
        if (width > 0 && height > 0) onVideoSize(width, height)
    }

    /** A channel, playlist or search link was tapped on the watch page. */
    @JavascriptInterface
    fun openBrowse(url: String) {
        onOpenBrowse(url)
    }

    @JavascriptInterface
    fun notifyCovered(covered: Boolean) {
        onCovered(covered)
    }

    @JavascriptInterface
    fun notifySkipped(category: String) {
        onSegmentSkipped(category)
    }

    /** A related video was held on the watch page. */
    @JavascriptInterface
    fun onLongPress(url: String, title: String) {
        onVideoHeld(url, title)
    }

    /** False while a phone or VoIP call is using the audio. */
    @JavascriptInterface
    fun mayAutoResume(): Boolean = canAutoResume()

    private fun cleanTitle(raw: String): String {
        return raw.replace(" - YouTube", "").trim().ifEmpty { "YT Freemium" }
    }

    companion object {
        const val BRIDGE_NAME = "FreeTubeBridge"

        /**
         * JS string expression: hides the website's own header and tab bar (the app draws native
         * ones), closes the gap they leave, and drops browser-only affordances.
         */
        private const val SHELL_CSS_JS =
            "'ytm-mobile-topbar-renderer, .mobile-topbar-header-background, ytm-pivot-bar-renderer" +
                "{ display: none !important; }\\n" +
                "ytm-cinematic-container-renderer, #player-cinematics-container { display: none !important; }\\n" +
                "ytm-app { padding-top: 0 !important; padding-bottom: 0 !important; }\\n" +
                ".rich-grid-sticky-header ytm-feed-filter-chip-bar-renderer:not(.filter-chip-bar-out) { top: 0 !important; }\\n" +
                "@media (orientation: portrait) { ytm-engagement-panel { top: 56.25vw !important; } }\\n" +
                "ytm-related-chip-cloud-renderer { top: calc(48px + 56.25vw) !important; }\\n" +
                ".player-container.sticky-player { top: 0 !important; }\\n" +
                "* { -webkit-tap-highlight-color: transparent !important; }\\n" +
                "a, button, img, h2, h3, h4 { -webkit-touch-callout: none; -webkit-user-select: none; user-select: none; }\\n'"

        /** Holding a video in the feed or next to the player. Both pages use it. */
        private const val LONG_PRESS_JS = """
            (function() {
                const target = '%TARGET%';
                if (!window[target]) return;
                function videoTitle(link) {
                    const card = link.closest(
                        'ytm-media-item, ytm-rich-item-renderer, ytm-video-with-context-renderer, ytm-shorts-lockup-view-model'
                    ) || link;
                    const head = card.querySelector('h3, h4, [role="heading"]');
                    return ((head && head.innerText) || link.getAttribute('aria-label') || '').trim();
                }

                // Long-press on a video: the app shows play, queue and download options
                let pressTimer = 0;
                let pressed = false;
                let pressX = 0;
                let pressY = 0;
                document.addEventListener('touchstart', function(e) {
                    pressed = false;
                    clearTimeout(pressTimer);
                    if (e.touches.length !== 1 || !e.target.closest) return;
                    const link = e.target.closest('a[href^="/watch"], a[href^="/shorts/"]');
                    if (!link) return;
                    pressX = e.touches[0].clientX;
                    pressY = e.touches[0].clientY;
                    pressTimer = setTimeout(function() {
                        pressed = true;
                        window[target].onLongPress(new URL(link.href, location.origin).href, videoTitle(link));
                    }, 480);
                }, { passive: true, capture: true });
                document.addEventListener('touchmove', function(e) {
                    const t = e.touches[0];
                    if (Math.abs(t.clientX - pressX) > 10 || Math.abs(t.clientY - pressY) > 10) clearTimeout(pressTimer);
                }, { passive: true, capture: true });
                ['touchend', 'touchcancel'].forEach(function(evt) {
                    document.addEventListener(evt, function(e) {
                        clearTimeout(pressTimer);
                        if (pressed && e.cancelable) e.preventDefault();
                    }, { passive: false, capture: true });
                });
                document.addEventListener('contextmenu', function(e) {
                    if (e.target.closest && e.target.closest('a[href]')) e.preventDefault();
                }, true);
                document.addEventListener('click', function(e) {
                    if (!pressed) return;
                    pressed = false;
                    e.preventDefault();
                    e.stopImmediatePropagation();
                }, true);
            })();
        """

        val BACKGROUND_PLAY_JS: String = """
            (function() {
                if (window.top !== window || location.hostname.indexOf('youtube.com') === -1) return;
                if (window.__freetubeInjected) return;
                window.__freetubeInjected = true;
                ${LONG_PRESS_JS.replace("%TARGET%", BRIDGE_NAME)}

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
                let holdUntilMs = 0;
                let contentPage = '';
                let contentPos = 0;
                let contentDur = 0;
                window.__ftUserPaused = false;

                function isAdShowing() {
                    return Boolean(document.querySelector('#movie_player.ad-showing, .html5-video-player.ad-showing'));
                }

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
                    let posMs = (v && isFinite(v.currentTime)) ? Math.floor(v.currentTime * 1000) : 0;
                    let durMs = (v && isFinite(v.duration) && v.duration > 0) ? Math.floor(v.duration * 1000) : 0;
                    // An ad plays in the same element: keep showing the video's own time, not the ad's
                    const page = location.pathname + '|' + (new URLSearchParams(location.search).get('v') || '');
                    if (isAdShowing()) {
                        posMs = page === contentPage ? contentPos : 0;
                        durMs = page === contentPage ? contentDur : 0;
                    } else {
                        contentPage = page;
                        contentPos = posMs;
                        contentDur = durMs;
                    }
                    const speed = (v && isFinite(v.playbackRate)) ? v.playbackRate : 1.0;
                    if (window.$BRIDGE_NAME) {
                        window.$BRIDGE_NAME.notifyPlayback(
                            playing,
                            document.title || 'YT Freemium',
                            location.href,
                            posMs,
                            durMs,
                            speed
                        );
                    }
                }

                function onEndedHandler() {
                    const v = document.querySelector('video');
                    // An ad reaching its end is not the end of the track
                    if (isAdShowing()) {
                        syncState();
                        return;
                    }
                    if (window.__ftStopAtEnd) {
                        // Sleep timer "End of track": also hold back YouTube's autoplay of the next video
                        window.__ftUserPaused = true;
                        holdUntilMs = Date.now() + 15000;
                    } else if (window.__ftLoop && v) {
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

                // YouTube moves on to the next video by itself, but now and then its countdown never
                // finishes, or the next video opens and stays paused. This steps in only then.
                const NEXT_AFTER_MS = 13000;
                let endedId = '';
                let endedAt = 0;
                let nextTries = 0;
                let movedAt = 0;
                let lastNudge = 0;
                let lastPlayerTouchMs = 0;
                let autoplayOn = true;
                origDocAdd.call(document, 'touchstart', function(e) {
                    const box = document.querySelector('#player-container-id, .player-container, video');
                    const t = e.touches[0];
                    if (box && t && t.clientY <= box.getBoundingClientRect().bottom) lastPlayerTouchMs = Date.now();
                }, { passive: true, capture: true });

                function keepAutoplayGoing() {
                    const v = document.querySelector('video');
                    const now = Date.now();
                    if (!v || location.pathname !== '/watch' || window.__ftClosed || window.__ftStopAtEnd || window.__ftLoop) {
                        endedAt = movedAt = 0;
                        // Meant to stop here, also once the sleep timer has switched itself off
                        if (v && v.ended) endedId = new URLSearchParams(location.search).get('v') || '';
                        return;
                    }
                    const id = new URLSearchParams(location.search).get('v') || '';
                    const toggle = document.querySelector('.ytwAutonavToggleButtonHost, .ytp-autonav-toggle-button');
                    if (toggle) {
                        const on = toggle.getAttribute('aria-pressed') || toggle.getAttribute('aria-checked');
                        if (on) autoplayOn = on === 'true';
                    }
                    if (v.ended && !isAdShowing() && endedId !== id) {
                        endedId = id;
                        endedAt = now;
                        nextTries = 0;
                    }
                    if (!v.ended && !v.paused && endedId === id) {
                        // Watched again
                        endedId = '';
                        endedAt = 0;
                    }
                    if (endedAt) {
                        const inPlaylist = new URLSearchParams(location.search).has('list');
                        if (id !== endedId) {
                            endedAt = 0;
                            endedId = '';
                            movedAt = now;
                        } else if (lastPlayerTouchMs > endedAt || (!autoplayOn && !inPlaylist)) {
                            // Cancelled, or not wanted in the first place
                            endedAt = 0;
                        } else if (now - endedAt > NEXT_AFTER_MS + nextTries * 6000) {
                            nextTries++;
                            if (nextTries === 1) window.__ftNext(); else openFirstRelated();
                            if (nextTries >= 2) {
                                movedAt = now;
                                endedAt = 0;
                            }
                        }
                    }
                    if (movedAt) {
                        const bridge = window.$BRIDGE_NAME;
                        const allowed = !bridge || typeof bridge.mayAutoResume !== 'function' || bridge.mayAutoResume();
                        if (now - movedAt > 30000 || window.__ftUserPaused || (v.currentTime > 1 && !v.paused && !isAdShowing())) {
                            movedAt = 0;
                        } else if (v.paused && !v.ended && allowed && now - movedAt > 3000 && now - lastNudge > 3000) {
                            lastNudge = now;
                            const player = getPlayer();
                            try { if (player && typeof player.playVideo === 'function') player.playVideo(); } catch (e) {}
                            v.play().catch(function(){});
                        }
                    }
                }
                function openFirstRelated() {
                    const now = new URLSearchParams(location.search).get('v');
                    const link = Array.from(document.querySelectorAll('ytm-app a[href^="/watch?v="]')).find(function(a) {
                        return new URLSearchParams(a.getAttribute('href').split('?')[1]).get('v') !== now;
                    });
                    if (link) window.__ftOpen(link.getAttribute('href'));
                }

                // As in the YouTube app, the comments and the description close when pulled down from
                // anywhere, once they are scrolled to the top. YouTube's own page only does this on
                // the thin line above them.
                const PULLABLE = 'ytm-engagement-panel';
                const pullable = new WeakSet();
                function closePanel(panel) {
                    const button = panel.querySelector(
                        '.engagement-panel-section-list-header-button.close-button button,' +
                        '[class*="ytVideoTitleHeaderViewModelHeaderB"] button, .ytWebScrimHiddenButton'
                    );
                    if (button) button.click();
                    return Boolean(button);
                }
                function openPanel() {
                    return Array.from(document.querySelectorAll(PULLABLE)).find(function(p) {
                        const b = p.getBoundingClientRect();
                        return b.height > 80 && b.top < innerHeight - 40 && getComputedStyle(p).visibility !== 'hidden';
                    });
                }
                window.__ftClosePanel = function() {
                    const panel = openPanel();
                    return Boolean(panel && closePanel(panel));
                };
                function makePanelsPullable() {
                    document.querySelectorAll(PULLABLE).forEach(function(panel) {
                        if (pullable.has(panel)) return;
                        pullable.add(panel);
                        let startX = 0, startY = 0, pull = 0, phase = '', sheet = null, points = [];
                        const letGo = function(close) {
                            phase = '';
                            const moved = sheet;
                            if (!moved) return;
                            moved.style.transition = 'transform 200ms ease-out';
                            moved.style.transform = close ? 'translateY(100%)' : 'translateY(0)';
                            setTimeout(function() {
                                if (close) closePanel(panel);
                                setTimeout(function() {
                                    moved.style.transition = '';
                                    moved.style.transform = '';
                                }, close ? 350 : 0);
                            }, 210);
                        };
                        panel.addEventListener('touchstart', function(e) {
                            phase = '';
                            if (e.touches.length !== 1) return;
                            const target = e.target;
                            // Text fields need their own drags, and the thin line already works
                            if (target.closest('input, textarea, [contenteditable="true"], .engagement-panel-drag-container,' +
                                ' .engagement-panel-section-list-header-wrapper')) return;
                            for (let el = target; el && el !== panel; el = el.parentElement) {
                                if (el.scrollTop > 0) return;
                            }
                            sheet = panel.querySelector('.engagement-panel-section-list-background') || panel;
                            startX = e.touches[0].clientX;
                            startY = e.touches[0].clientY;
                            points = [];
                            phase = 'maybe';
                        }, { passive: true });
                        panel.addEventListener('touchmove', function(e) {
                            if (!phase) return;
                            if (e.touches.length !== 1) {
                                if (phase === 'pulling') letGo(false);
                                phase = '';
                                return;
                            }
                            const dx = e.touches[0].clientX - startX;
                            const dy = e.touches[0].clientY - startY;
                            if (phase === 'maybe') {
                                if (dy <= 0 || dy < Math.abs(dx) || !e.cancelable) { phase = ''; return; }
                                phase = 'pulling';
                                startY += Math.min(dy, 12);
                                sheet.style.transition = 'none';
                            }
                            e.preventDefault();
                            pull = Math.max(0, e.touches[0].clientY - startY);
                            sheet.style.transform = 'translateY(' + pull + 'px)';
                            points.push([e.timeStamp, pull]);
                            if (points.length > 6) points.shift();
                        }, { passive: false });
                        panel.addEventListener('touchend', function() {
                            if (phase !== 'pulling') { phase = ''; return; }
                            const first = points[0], last = points[points.length - 1];
                            const speed = last[0] > first[0] ? (last[1] - first[1]) / (last[0] - first[0]) : 0;
                            letGo(pull > sheet.offsetHeight * 0.25 || (pull > 30 && speed > 0.5));
                        }, { passive: true });
                        panel.addEventListener('touchcancel', function() {
                            if (phase === 'pulling') letGo(false);
                            phase = '';
                        }, { passive: true });
                    });
                }

                // Opens a video inside the already loaded page, which skips a full reload
                window.__ftOpen = function(path) {
                    if (!document.querySelector('ytm-app')) return false;
                    window.__ftClosed = false;
                    window.__ftUserPaused = false;
                    holdUntilMs = 0;
                    lastUserTouchMs = 0;
                    const id = new URLSearchParams(path.split('?')[1] || '').get('v');
                    if (id && location.pathname === '/watch' && new URLSearchParams(location.search).get('v') === id) {
                        window.__ftOldTitle = '';
                        window.scrollTo(0, 0);
                        window.__ftPlay();
                        return true;
                    }
                    const head = document.querySelector('ytm-slim-video-metadata-section-renderer h2');
                    window.__ftOldTitle = head ? head.innerText : '';
                    const link = document.createElement('a');
                    link.href = path;
                    document.querySelector('ytm-app').appendChild(link);
                    link.click();
                    link.remove();
                    return true;
                };
                window.__ftClose = function() {
                    window.__ftClosed = true;
                    window.__ftPause();
                };

                function onVideoPlayHandler() {
                    if (window.__ftClosed) {
                        // The player was closed; the page is only kept to open the next video faster
                        const kept = document.querySelector('video');
                        if (kept) kept.pause();
                        return;
                    }
                    if (Date.now() < holdUntilMs) {
                        if (Date.now() - lastUserTouchMs > 1300) {
                            const held = document.querySelector('video');
                            if (held) held.pause();
                            return;
                        }
                        holdUntilMs = 0;
                    }
                    window.__ftUserPaused = false;
                    if (window.__ftMode !== 'video_only') undoAutoplayMute(document.querySelector('video'), getPlayer());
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
                    if (window.__ftClosed || window.__ftUserPaused || (now - lastUserTouchMs < 1300)) {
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
                            const bridge = window.$BRIDGE_NAME;
                            const allowed = !bridge || typeof bridge.mayAutoResume !== 'function' || bridge.mayAutoResume();
                            if (vid && vid.paused && !vid.ended && !window.__ftUserPaused && allowed) {
                                vid.play().catch(function(){});
                            }
                        }, 120);
                    }
                    syncState();
                }

                function syncVideoSize() {
                    const v = document.querySelector('video');
                    if (v && v.videoWidth > 0 && window.$BRIDGE_NAME) {
                        window.$BRIDGE_NAME.notifyVideoSize(v.videoWidth, v.videoHeight);
                    }
                }

                // SponsorBlock: [[start, end, category], ...] for one video, set by the app
                let segVideo = '';
                let segments = [];
                window.__ftSetSegments = function(id, list) {
                    if (id === segVideo && list.length === segments.length) return;
                    segVideo = id;
                    segments = list.map(function(s) { return { from: s[0], to: s[1], what: s[2], done: false }; });
                };
                function skipSegment() {
                    if (!segments.length || isAdShowing()) return;
                    const v = document.querySelector('video');
                    if (!v || v.seeking || v.paused) return;
                    if (new URLSearchParams(location.search).get('v') !== segVideo) return;
                    for (let i = 0; i < segments.length; i++) {
                        const s = segments[i];
                        // Each part is skipped once, so seeking back into it plays it
                        if (s.done || v.currentTime < s.from || v.currentTime > s.to - 0.5) continue;
                        s.done = true;
                        const end = isFinite(v.duration) ? Math.min(s.to, v.duration - 0.2) : s.to;
                        if (end > v.currentTime) {
                            v.currentTime = end;
                            if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.notifySkipped(s.what);
                        }
                        return;
                    }
                }

                function attachVideoListeners() {
                    const v = document.querySelector('video');
                    if (v && v !== attachedVideo) {
                        attachedVideo = v;
                        ['loadedmetadata', 'durationchange', 'seeked', 'ratechange'].forEach(function(evt) {
                            v.addEventListener(evt, syncState, false);
                        });
                        ['loadedmetadata', 'resize'].forEach(function(evt) {
                            v.addEventListener(evt, syncVideoSize, false);
                        });
                        syncVideoSize();
                        v.addEventListener('play', onVideoPlayHandler, false);
                        v.addEventListener('playing', onVideoPlayHandler, false);
                        v.addEventListener('pause', onVideoPauseHandler, false);
                        v.addEventListener('ended', onEndedHandler, false);
                        v.addEventListener('timeupdate', skipSegment, false);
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
                                player.setPlaybackQualityRange('auto', 'auto');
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
                        // youtube.com enforces Trusted Types, so innerHTML throws here
                        const head = document.createElement('div');
                        head.style.cssText = 'font-size:15px;font-weight:600;';
                        head.textContent = 'Audio only';
                        const sub = document.createElement('div');
                        sub.style.cssText = 'font-size:12px;color:#A1A1AA;margin-top:4px;';
                        sub.textContent = 'Data saver is on';
                        overlay.appendChild(head);
                        overlay.appendChild(sub);
                        if (getComputedStyle(container).position === 'static') {
                            container.style.position = 'relative';
                        }
                        container.appendChild(overlay);
                    }
                }

                function applyCssFilters() {
                    if (!document.documentElement) return;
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
                        '{ display: none !important; }\n' + $SHELL_CSS_JS;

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
                            'grid-shelf-view-model:has(a[href^="/shorts/"]),' +
                            'ytm-rich-section-renderer:has(a[href^="/shorts/"]),' +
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
                            'yt-video-metadata-carousel-view-model:has(comments-entry-point-teaser-view-model),' +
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
                            '.related-items-container,' +
                            'ytm-single-column-watch-next-results-renderer ytm-item-section-renderer:not([section-identifier*="comment"]) ytm-video-with-context-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-video-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-playlist-renderer,' +
                            'ytm-single-column-watch-next-results-renderer ytm-compact-radio-renderer' +
                            '{ display: none !important; }\n';
                    }

                    rules += '.ytp-unmute, .ytp-unmute-popup-container { display: none !important; }\n' +
                        '#player-container-id:fullscreen, #player-container-id:fullscreen #player,' +
                        '#player-container-id:fullscreen #movie_player' +
                        '{ width: 100vw !important; height: 100vh !important; max-height: none !important; }\n' +
                        '#player-container-id:fullscreen video' +
                        '{ position: fixed !important; left: 0 !important; top: 0 !important; width: 100vw !important; height: 100vh !important; object-fit: contain !important; }\n';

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
                let qualityLimited = false;
                let lastCssKey = '';
                let cssAge = 0;
                let lastSpeedKey = '';
                let mutedByMode = false;

                // YouTube starts videos muted behind a "Tap to unmute" button when they begin without
                // a tap on its own page. Turn the sound on, but leave a mute the user sets alone.
                let muteSrc = null;
                let muteUntil = 0;
                function undoAutoplayMute(v, player) {
                    if (!v) return;
                    if (v.src !== muteSrc) {
                        muteSrc = v.src;
                        muteUntil = Date.now() + 8000;
                    }
                    if (!v.muted) return;
                    const prompting = Array.from(document.querySelectorAll('.ytp-unmute')).some(function(el) {
                        return el.style.display !== 'none';
                    });
                    const justTouched = Date.now() - lastUserTouchMs < 1300;
                    if (!prompting && (Date.now() > muteUntil || justTouched)) return;
                    try { if (player && typeof player.unMute === 'function') player.unMute(); } catch (e) {}
                    v.muted = false;
                }

                // Only undo a mute that Video Only mode set, never one the user chose
                function releaseModeMute(v) {
                    if (mutedByMode && v) {
                        v.muted = false;
                        mutedByMode = false;
                    }
                }

                function applySettingsToVideo() {
                    const mode = window.__ftMode || 'normal';
                    const v = document.querySelector('video');
                    const player = getPlayer();
                    const isAd = Boolean(player && player.classList && player.classList.contains('ad-showing'));

                    if (v) {
                        v.loop = !isAd && Boolean(window.__ftLoop) && !window.__ftStopAtEnd;
                        const targetSpeed = isAd ? 1.0 : (Number(window.__ftSpeed) || 1.0);
                        // Apply once per video/setting so YouTube's own speed menu keeps working
                        const speedKey = targetSpeed + '|' + isAd + '|' + v.src;
                        if (speedKey !== lastSpeedKey) {
                            lastSpeedKey = speedKey;
                            try { v.playbackRate = targetSpeed; } catch (e) {}
                        }
                    }

                    if (mode !== 'video_only') undoAutoplayMute(v, player);

                    let desiredQuality = window.__ftQuality || 'auto';
                    if (mode === 'audio_only') {
                        releaseModeMute(v);
                        ensureAudioOverlay(true);
                        desiredQuality = 'tiny';
                    } else if (mode === 'video_only') {
                        ensureAudioOverlay(false);
                        if (v) { v.muted = true; mutedByMode = true; }
                        desiredQuality = 'medium';
                    } else {
                        ensureAudioOverlay(false);
                        releaseModeMute(v);
                    }

                    // Setting the quality makes YouTube drop what it has already loaded, so do it once per
                    // video. The address is no guide: opening the comments changes it too. On Auto,
                    // YouTube is left alone unless a limit has to be lifted.
                    if (player && !isAd) {
                        const id = new URLSearchParams(location.search).get('v') || location.pathname;
                        const qKey = desiredQuality + '|' + id;
                        if (qKey !== lastQualityKey) {
                            lastQualityKey = qKey;
                            if (desiredQuality !== 'auto') {
                                qualityLimited = true;
                                setPlayerQuality(player, desiredQuality);
                            } else if (qualityLimited) {
                                qualityLimited = false;
                                setPlayerQuality(player, 'auto');
                            }
                        }
                    }

                    // Scanning the page is the slow part, so do it on changes and every few seconds
                    const cssKey = location.href + window.__ftHideShorts + window.__ftHideComments + window.__ftHideRelated;
                    // YouTube can rebuild the page head, which drops our styles
                    const lost = !document.getElementById('__ft_filters_style');
                    if (lost || cssKey !== lastCssKey || ++cssAge >= 4) {
                        lastCssKey = cssKey;
                        cssAge = 0;
                        applyCssFilters();
                    }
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
                        const box = dlg.getBoundingClientRect();
                        if (box.width < 40 || box.height < 40) continue;
                        // No text matching, so it works in every language: a dialog that shows up
                        // over a paused video long after the last touch can only be the idle prompt
                        if (!v || !v.paused || v.ended || window.__ftUserPaused) continue;
                        if (Date.now() - lastUserTouchMs < 60000) continue;
                        const buttons = dlg.querySelectorAll('button');
                        if (!buttons.length) continue;
                        try { buttons[buttons.length - 1].click(); } catch (e) {}
                        v.play().catch(function(){});
                        return;
                    }
                }

                // Web Audio Equalizer + Volume Boost (Bypass Volume)
                let ftAudioCtx = null;
                let ftFx = null;

                const EQ_PRESETS = {
                    flat:  [0, 0, 0],
                    bass:  [7, 0, 1],
                    vocal: [-2, 5, 2],
                    rock:  [5, -1, 5],
                    soft:  [-3, 1, -4]
                };

                // Boosted sound can pass full volume, and cutting off those peaks is what crackled. So the
                // signal is turned down first, loud passages are eased back by the limiter, and whatever
                // still peaks is rounded off instead of cut.
                window.__ftBuildFx = function(ctx) {
                    const filter = function(type, hz) {
                        const f = ctx.createBiquadFilter();
                        f.type = type;
                        f.frequency.value = hz;
                        return f;
                    };
                    const fx = {
                        pre: ctx.createGain(),
                        bass: filter('lowshelf', 120),
                        mid: filter('peaking', 1000),
                        treble: filter('highshelf', 6000),
                        gain: ctx.createGain()
                    };
                    fx.mid.Q.value = 1.0;

                    const limiter = ctx.createDynamicsCompressor();
                    limiter.threshold.value = -9;
                    limiter.knee.value = 9;
                    limiter.ratio.value = 14;
                    limiter.attack.value = 0.002;
                    limiter.release.value = 0.2;
                    // The limiter adds its own make-up volume; __ftSetFx sets how much of it stays
                    const trim = fx.trim = ctx.createGain();

                    const soft = ctx.createWaveShaper();
                    const curve = new Float32Array(4097);
                    for (let i = 0; i < curve.length; i++) {
                        const x = (i / 2048) - 1;
                        const a = Math.abs(x);
                        const y = a < 0.7 ? a : 0.7 + 0.28 * Math.tanh((a - 0.7) / 0.28);
                        curve[i] = x < 0 ? -y : y;
                    }
                    soft.curve = curve;

                    [fx.pre, fx.bass, fx.mid, fx.treble, fx.gain, limiter, trim, soft, ctx.destination]
                        .reduce(function(from, to) { from.connect(to); return to; });
                    return fx;
                };
                window.__ftSetFx = function(fx, gains, boost, at) {
                    const loudest = Math.max(0, gains[0], gains[1], gains[2]);
                    const values = [
                        [fx.pre.gain, Math.pow(10, -loudest * 0.7 / 20)],
                        [fx.bass.gain, gains[0]], [fx.mid.gain, gains[1]], [fx.treble.gain, gains[2]],
                        [fx.gain.gain, boost],
                        // Even out with the original volume, or fill the room the limiter made
                        [fx.trim.gain, loudest > 0 || boost > 1 ? 0.95 : 0.7]
                    ];
                    // Sliding to a new value avoids the click of a sudden jump
                    values.forEach(function(v) {
                        if (v[0].__ftTarget === v[1]) return;
                        v[0].__ftTarget = v[1];
                        if (at === undefined) v[0].value = v[1]; else v[0].setTargetAtTime(v[1], at, 0.04);
                    });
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
                            // The default asks for the smallest buffer, which runs dry on a busy phone
                            // and crackles. A tenth of a second is safe and still in sync with the picture.
                            ftAudioCtx = new AudioCtx({ latencyHint: 0.1 });
                            ftFx = window.__ftBuildFx(ftAudioCtx);
                        }
                        if (!v.__ftSourceNode) {
                            v.__ftSourceNode = ftAudioCtx.createMediaElementSource(v);
                            v.__ftSourceNode.connect(ftFx.pre);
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
                        if (ftAudioCtx && ftFx) {
                            window.__ftSetFx(ftFx, EQ_PRESETS.flat, 1.0, ftAudioCtx.currentTime);
                            if (ftAudioCtx.state === 'suspended' && !v.paused) {
                                ftAudioCtx.resume().catch(function(){});
                            }
                        }
                        return;
                    }
                    if (!ensureAudioGraph(v)) return;
                    const gains = EQ_PRESETS[window.__ftEqPreset] || EQ_PRESETS.flat;
                    const boost = Math.max(1.0, Math.min(2.5, Number(window.__ftVolumeBoost) || 1.0));
                    window.__ftSetFx(ftFx, gains, boost, ftAudioCtx.currentTime);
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
                    audioFxEnabled, eqPreset, volumeBoost, stopAtEnd
                ) {
                    window.__ftStopAtEnd = Boolean(stopAtEnd);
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
                    // The kept page of a closed player has nothing to do
                    if (window.__ftClosed) return;
                    attachVideoListeners();
                    applySettingsToVideo();
                    applyAudioFx();
                    tryAutoSkipAd();
                    preventIdlePause();
                    keepAutoplayGoing();
                    syncFullscreen();
                    syncCovered();
                    tickCount++;
                    if (location.href !== lastUrl || document.title !== lastTitle) {
                        lastUrl = location.href;
                        lastTitle = document.title;
                        if (window.$BRIDGE_NAME) {
                            window.$BRIDGE_NAME.notifyNavigation(lastUrl, lastTitle || 'YT Freemium');
                        }
                        syncState();
                    } else if (tickCount % 3 === 0) {
                        const v = document.querySelector('video');
                        if (v && !v.paused && !v.ended) syncState();
                    }
                }, 800);

                // Rotating the phone: an invisible layer receives one real tap from the app, because
                // fullscreen is refused without one
                window.__ftArmFullscreen = function() {
                    const v = document.querySelector('video');
                    if (!v || document.fullscreenElement) return false;
                    const layer = document.createElement('div');
                    layer.style.cssText = 'position:fixed;inset:0;z-index:2147483647;';
                    ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup'].forEach(function(evt) {
                        layer.addEventListener(evt, function(e) { e.stopPropagation(); }, false);
                    });
                    layer.addEventListener('click', function(e) {
                        e.stopPropagation();
                        layer.remove();
                        lastUserTouchMs = 0;
                        const button = document.querySelector(
                            '#player-control-container button.fullscreen-icon,' +
                            '#player-control-container button[aria-label*="full screen" i],' +
                            '#player-control-container button[aria-label*="fullscreen" i],' +
                            '.ytp-fullscreen-button'
                        );
                        if (button) button.click();
                        setTimeout(function() {
                            if (document.fullscreenElement) return;
                            const box = document.getElementById('player-container-id') || v;
                            box.requestFullscreen().catch(function(){});
                        }, 150);
                    }, false);
                    document.body.appendChild(layer);
                    setTimeout(function() { layer.remove(); }, 1500);
                    return true;
                };

                // Panels and menus that lie over the watch page and slide shut themselves
                const COVERS = 'ytm-engagement-panel, bottom-sheet-container, panel-container,' +
                    ' [role="dialog"]:not(.error-screen-interstitial)';
                window.__ftCovered = function(x, y) {
                    const el = document.elementFromPoint(x * innerWidth, y * innerWidth);
                    return Boolean(el && el.closest && el.closest(COVERS));
                };
                let lastCovered = false;
                function syncCovered() {
                    makePanelsPullable();
                    const covered = Array.from(document.querySelectorAll(COVERS)).some(function(el) {
                        const b = el.getBoundingClientRect();
                        const left = Math.max(b.left, 0);
                        const right = Math.min(b.right, innerWidth);
                        const top = Math.max(b.top, 0);
                        const bottom = Math.min(b.bottom, innerHeight);
                        if (right - left < 80 || bottom - top < 80) return false;
                        // Closed menus keep their size, so check that one is really on top
                        return window.__ftCovered(
                            (left + right) / 2 / innerWidth, (top + bottom) / 2 / innerWidth
                        );
                    });
                    if (covered === lastCovered) return;
                    lastCovered = covered;
                    if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.notifyCovered(covered);
                }
                ['click', 'touchend'].forEach(function(evt) {
                    origDocAdd.call(document, evt, function() {
                        [60, 350, 700].forEach(function(ms) { setTimeout(syncCovered, ms); });
                    }, { passive: true, capture: true });
                });

                // [title, channel] while the player's controls are showing, for the fullscreen overlay
                window.__ftOverlayInfo = function() {
                    // The page hides this block with "visibility"; one hidden-label button outside it stays
                    const own = document.querySelector('#player-control-container .player-controls-content');
                    const bar = document.querySelector('.ytp-chrome-bottom');
                    const movie = document.getElementById('movie_player');
                    const shown = own
                        ? getComputedStyle(own).visibility !== 'hidden' && own.offsetHeight > 0
                        : Boolean(bar && bar.offsetHeight && movie && !movie.classList.contains('ytp-autohide'));
                    if (!shown) return ['', ''];
                    const p = document.getElementById('movie_player');
                    const d = (p && p.getVideoData && p.getVideoData()) || {};
                    return [d.title || document.title.replace(/ - YouTube$/, ''), d.author || ''];
                };

                // Where the video sits on the page, in CSS px: "top,height,viewportWidth"
                window.__ftPlayerRect = function() {
                    const nodes = document.querySelectorAll('#player-container-id, .player-placeholder, video');
                    for (let i = 0; i < nodes.length; i++) {
                        const b = nodes[i].getBoundingClientRect();
                        if (b.height > 60 && b.bottom > 60) {
                            return Math.max(0, b.top) + ',' + b.height + ',' + window.innerWidth;
                        }
                    }
                    return '0,' + (window.innerWidth * 9 / 16) + ',' + window.innerWidth;
                };

                // Channel, playlist and search links leave the player docked and open in the browse surface
                origDocAdd.call(document, 'click', function(e) {
                    const a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
                    if (!a) return;
                    let u;
                    try { u = new URL(a.href, location.origin); } catch (err) { return; }
                    if (u.hostname !== location.hostname && u.hostname !== 'www.youtube.com') return;
                    if (/^\/(watch|shorts|redirect|clip|live)(\/|$)/.test(u.pathname)) return;
                    if (u.pathname === location.pathname) return;
                    if (window.$BRIDGE_NAME && typeof window.$BRIDGE_NAME.openBrowse === 'function') {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        window.$BRIDGE_NAME.openBrowse(u.href);
                    }
                }, true);

                window.__ftPlay = function() {
                    holdUntilMs = 0;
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
                    if (isAdShowing()) { syncState(); return; }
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
                    if (isAdShowing()) return;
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
                    // The class names and list below don't depend on YouTube's language
                    const nextLink = document.querySelector(
                        '.related-items-container a[href^="/watch"], ytm-compact-video-renderer a[href*="/watch?v="]'
                    );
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

        /** Runs at document start in the browse surface. Settings arrive later via __ftBrowseConfig. */
        val BROWSE_JS: String = """
            (function() {
                if (window.top !== window || location.hostname.indexOf('youtube.com') === -1) return;
                if (window.__ftBrowse) return;
                window.__ftBrowse = true;
                window.__ftNoPreview = true;

                const origPlay = HTMLMediaElement.prototype.play;
                HTMLMediaElement.prototype.play = function() {
                    if (window.__ftNoPreview) {
                        try { this.pause(); } catch (e) {}
                        return Promise.resolve();
                    }
                    // Feed previews must never take audio focus from the real player
                    this.muted = true;
                    return origPlay.call(this);
                };

                ${LONG_PRESS_JS.replace("%TARGET%", "FreeTubeBrowse")}
                function videoTitle(link) {
                    const card = link.closest(
                        'ytm-media-item, ytm-rich-item-renderer, ytm-video-with-context-renderer, ytm-shorts-lockup-view-model'
                    ) || link;
                    const head = card.querySelector('h3, h4, [role="heading"]');
                    return ((head && head.innerText) || link.getAttribute('aria-label') || '').trim();
                }

                function isPlayable(path) {
                    return path.indexOf('/watch') === 0 || path.indexOf('/shorts/') === 0;
                }

                document.addEventListener('click', function(e) {
                    const t = e.target && e.target.closest ? e.target : null;
                    if (!t || !window.FreeTubeBrowse) return;
                    if (t.closest('.search-bar-entry-point-primary-button, .topbar-button-search-button')) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        window.FreeTubeBrowse.onSearch();
                        return;
                    }
                    const a = t.closest('a[href]');
                    if (!a) return;
                    let u;
                    try { u = new URL(a.href, location.origin); } catch (err) { return; }
                    if (isPlayable(u.pathname)) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        window.FreeTubeBrowse.onVideoSelected(u.href, videoTitle(a));
                    }
                }, true);

                window.__ftGoTab = function(cls, url) {
                    const tab = document.querySelector('.pivot-bar-item-tab.' + cls);
                    if (tab) { tab.click(); } else { location.href = url; }
                };

                window.__ftBrowseConfig = function(hideShorts, noPreview, hidePosts) {
                    window.__ftNoPreview = noPreview;
                    let rules = $SHELL_CSS_JS +
                        'ytm-open-app-button-renderer, .open-app-button { display: none !important; }\n';
                    if (noPreview) {
                        document.querySelectorAll('video').forEach(function(m) {
                            try { m.pause(); } catch (e) {}
                        });
                        rules +=
                            'ytm-video-preview-renderer, ytm-inline-playback-renderer video,' +
                            '#player, #player-control-container, #player-thumbnail-overlay' +
                            '{ display: none !important; }\n' +
                            '#player-container-id { background: transparent !important; pointer-events: none; }\n' +
                            '#full-screen-content-id { pointer-events: auto; }\n';
                    }
                    // Not on a channel's own Posts tab or a post's page, which would end up empty
                    if (hidePosts && !/\/(posts|community|post)(\/|$)/.test(location.pathname)) {
                        const post = ':is(ytm-backstage-post-thread-renderer, ytm-backstage-post-renderer,' +
                            ' ytm-post-renderer, ytm-shared-post-renderer, a[href^="/post/"], a[href*="/community?lb="])';
                        rules +=
                            'ytm-rich-item-renderer:has(' + post + '),' +
                            'ytm-rich-section-renderer:has(' + post + '),' +
                            'ytm-item-section-renderer:has(ytm-backstage-post-thread-renderer),' +
                            'ytm-backstage-post-thread-renderer, ytm-backstage-post-renderer,' +
                            'ytm-post-renderer, ytm-shared-post-renderer' +
                            '{ display: none !important; }\n';
                    }
                    if (hideShorts) {
                        rules +=
                            'ytm-reel-shelf-renderer, ytm-shorts-lockup-view-model,' +
                            'grid-shelf-view-model:has(a[href^="/shorts/"]),' +
                            'ytm-rich-section-renderer:has(a[href^="/shorts/"]),' +
                            'ytm-rich-section-renderer:has(ytm-reel-shelf-renderer),' +
                            'ytm-rich-section-renderer:has(ytm-shorts-lockup-view-model),' +
                            'ytm-rich-item-renderer:has(a[href^="/shorts/"]),' +
                            'ytm-video-with-context-renderer:has(a[href^="/shorts/"])' +
                            '{ display: none !important; }\n';
                    }
                    let el = document.getElementById('__ft_browse_style');
                    if (!el) {
                        const root = document.head || document.documentElement;
                        if (!root) return;
                        el = document.createElement('style');
                        el.id = '__ft_browse_style';
                        root.appendChild(el);
                    }
                    el.textContent = rules;
                };
                window.__ftBrowseConfig(false, true, false);
            })();
        """.trimIndent()
    }
}
