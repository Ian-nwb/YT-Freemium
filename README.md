# FreeTube

Minimalist native Android Kotlin YouTube client with background & screen-off playback, data-saver modes, and on-device MP3/MP4 downloads. Zero third-party ads, zero trackers—only YouTube's native web experience.

## Features
- **Background & Screen-Off Playback:** Keeps audio playing when switching apps or locking the screen via a foreground media service.
- **Lock-Screen Media Controls:** Video artwork, live scrubbable seekbar, Previous / -10s / Play-Pause / +10s / Next, and headphone unplug auto-pause.
- **Data Saver Play Modes:** Switch between **Normal**, **Audio Only** (144p hidden stream), and **Video Only** (muted 360p).
- **Default Quality Lock:** Lock preferred playback quality (`Auto`, `360p`, `480p`, `720p`, `1080p`).
- **Fullscreen Swipe Gestures:** Swipe up/down on the left for brightness and on the right for volume (toggleable on/off), with floating controls automatically hidden in fullscreen.
- **Touch Lock (Screen Lock):** Lock the screen during playback to prevent accidental taps in bed or in a pocket (can be disabled completely in Controls & Focus).
- **Equalizer & Volume Boost (Bypass Volume):** Toggleable Web Audio 3-band EQ (`Flat`, `Bass Boost`, `Vocal`, `Rock`, `Late Night`) and volume boost up to `250%` with a soft limiter.
- **Custom Start Page & Share-to-FreeTube:** Launch directly into **Home**, **Subscriptions**, **Search**, or **Downloads**, and share any YouTube link from other apps straight into FreeTube.
- **Focus Filters:** Optional toggles to hide **Shorts**, **Comments**, and **Related Videos**.
- **Auto Skip Ads:** Automatically clicks YouTube's Skip button as soon as it becomes available (for 1-of-2 or single skippable ads), while waiting naturally for unskippable ads.
- **No "Still Watching?" Pause:** Optional toggle (on by default) that prevents YouTube's idle "Video paused. Continue watching?" prompt from interrupting playback.
- **Playback Controls:** One-tap **Loop**, **Auto Picture-in-Picture (PiP)** + **1-Tap Mini Player**, **Speed Presets** (`0.75×`–`2×`), and **Sleep Timer** (`15m`, `30m`, `60m`, or `End of track`).
- **On-Device MP3 & MP4 Downloads:** Powered locally by `yt-dlp` + `FFmpeg` (single videos & full playlists), saved to `Downloads/FreeTube/` with an in-app **Offline Downloads Library**.

## Build
Requires JDK 17+, Gradle 8.8+, and Android SDK 35.

```bash
gradle assembleRelease
```

APKs are generated under `app/build/outputs/apk/release/` (including the smaller `arm64-v8a` split for 64-bit Android devices).
