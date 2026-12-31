# YT Freemium

> Unofficial. Not made by, affiliated with, or endorsed by YouTube or Google. Formerly called FreeTube.

Minimalist native Android Kotlin YouTube client with background & screen-off playback, data-saver modes, and on-device M4A/MP3/MP4 downloads. Zero third-party ads, zero trackers—only YouTube's native web experience.

## Features
- **Native App Shell:** Native top bar, bottom navigation (Home, Shorts, Subscriptions, You), pull-to-refresh, offline screen, and a search screen with suggestions and history. The website's own header and tab bar are hidden.
- **Live Mini Player:** Pull the video down (or press Back) to keep watching in a floating player while you browse. Drag it to any corner, double-tap to resize, push it off the side to tuck it away, or throw it down to close.
- **SponsorBlock:** Skips sponsors, self-promotion, subscribe reminders, intros and end cards. Uses [SponsorBlock](https://sponsor.ajay.app) data, licensed CC BY-NC-SA 4.0.
- **Offline Player:** Downloads play in the background with a queue, lock-screen controls, thumbnails, fullscreen, and resume where you left off.
- **Mobile Data Profile:** Use 480p, 360p or Audio Only automatically on mobile data.
- **Queue:** Hold any video and choose **Play next** or **Add to queue**. Reorder or remove videos from the floating button's **Queue**.
- **Movable Button:** Drag the floating button wherever it is out of your way.
- **Long-Press to Download:** Hold a video to play, queue, download or share it.
- **Daily Shorts Limit:** 15, 30 or 60 minutes a day.
- **Downloads Page:** Up to 3 downloads at once, each with its own percentage, time left, cancel and retry.
- **Light, Dark or System Theme:** Applies to the app and to YouTube's pages.
- **Rotation:** Turn the phone sideways for fullscreen and upright to leave it, like the YouTube app.
- **No Preview Autoplay:** Stops videos from playing by themselves in the feed (toggle in the floating button).
- **Background & Screen-Off Playback:** Keeps audio playing when switching apps or locking the screen via a foreground media service.
- **Lock-Screen Media Controls:** Video artwork, live scrubbable seekbar, Previous / -10s / Play-Pause / +10s / Next, and headphone unplug auto-pause.
- **Data Saver Play Modes:** Switch between **Normal**, **Audio Only** (144p hidden stream), and **Video Only** (muted 360p).
- **Default Quality Lock:** Lock preferred playback quality (`Auto`, `360p`, `480p`, `720p`, `1080p`).
- **Fullscreen Swipe Gestures:** Swipe up/down on the left for brightness and on the right for volume (off by default). Swipe up on the video for fullscreen and down for the mini player, with floating controls automatically hidden in fullscreen.
- **Touch Lock (Screen Lock):** Lock the screen during playback to prevent accidental taps in bed or in a pocket (off by default; turn on Screen Lock in Controls & Focus).
- **Equalizer & Volume Boost (Bypass Volume):** Toggleable Web Audio 3-band EQ (`Flat`, `Bass Boost`, `Vocal`, `Rock`, `Late Night`) and volume boost up to `250%` with a soft limiter.
- **Custom Start Page & Share to YT Freemium:** Launch directly into **Home**, **Subscriptions**, **Search**, or **Downloads**, and share any YouTube link from other apps straight into YT Freemium.
- **Focus Filters:** Optional toggles to hide **Shorts**, community **Posts**, **Comments**, and **Related Videos**.
- **Auto Skip Ads:** Automatically clicks YouTube's Skip button as soon as it becomes available (for 1-of-2 or single skippable ads), while waiting naturally for unskippable ads.
- **No "Still Watching?" Pause:** Optional toggle (on by default) that prevents YouTube's idle "Video paused. Continue watching?" prompt from interrupting playback.
- **Playback Controls:** One-tap **Loop**, **Auto Picture-in-Picture (PiP)** + **1-Tap Mini Player**, **Speed Presets** (`0.75×`–`2×`), and **Sleep Timer** (`15m`, `30m`, `60m`, or `End of track`).
- **On-Device M4A, MP3 & MP4 Downloads:** Powered locally by `yt-dlp` + `FFmpeg` (single videos & full playlists), saved to `Music/YT Freemium` and `Movies/YT Freemium` with an in-app **Offline Downloads Library**.

## Build
Requires JDK 17+, Gradle 8.8+, and Android SDK 35.

```bash
gradle assembleRelease
```

APKs are generated under `app/build/outputs/apk/release/` (including the smaller `arm64-v8a` split for 64-bit Android devices).

### Signing
Releases need one permanent signing key, or Android refuses to install an update over the old version. Create it once, keep a backup, and add it as a repository secret named `KEYSTORE_BASE64`:

```bash
keytool -genkeypair -keystore freetube-release.jks -alias freetube -keyalg RSA -keysize 2048 -validity 10000 -storepass freetube_release_pass -keypass freetube_release_pass -dname "CN=FreeTube"
gh secret set KEYSTORE_BASE64 --body "$(base64 -w0 freetube-release.jks)"
```
