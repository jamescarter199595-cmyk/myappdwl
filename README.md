# Video Grabber (Android)

Paste a link (or Share a link from any browser/app) → the app downloads it, picking 720p
(or the closest quality below it) automatically. Saved to **Movies/VideoGrabber**.

## Build the APK
### Option A – Android Studio
1. Install Android Studio (Koala or newer). File → Open → select this folder.
2. Wait for Gradle sync, then Build → Build APK(s). Or press ▶ with a phone connected.

### Option B – no PC setup (GitHub Actions)
1. Create a GitHub repo and upload this folder's contents.
2. Actions tab → "Build APK" → Run workflow.
3. Download `VideoGrabber-debug-apk` from the run, unzip, install the .apk.

## Using it
- **Normal links** (YouTube-like pages, social sites, direct .mp4, .m3u8): paste → Download.
- **Needs a login**: tap *Login / Browse*, sign in once. Cookies are saved automatically and reused.
- **Site not supported**: tap *Capture from page*, open the page, press play, then *Auto pick*
  (or *Detected* to choose a stream manually).
- **Encrypted HLS (AES-128)** is handled automatically (yt-dlp + ffmpeg).
- **Update engine** regularly – sites change and yt-dlp ships fixes weekly.

## New in v1.1
- **History** screen: ▶ Play / Open every finished download, remove entries.
- **Format**: Video (MP4), Audio (MP3) or Audio (M4A).
- **Save folder**: pick any folder (SD card, USB drive) via the system picker; default is Movies/Music/Download → VideoGrabber.
- **Full course**: paste a playlist/course link and tap *Full course*, or open the course page in the built-in
  browser (log in first) and tap *📚 Course*. Videos go into a folder named after the playlist (001_, 002_ …);
  PDFs/PPT/DOC/XLS linked on the page go into *Course PDFs*. You can also paste a direct PDF link.
- Requires Android 10+ (minSdk 29).

## Limits
DRM-protected streams (Widevine/PlayReady/FairPlay – Netflix, Prime, Disney+, Hotstar, etc.) cannot be
downloaded; the app will tell you. No downloader can guarantee 100% of sites.
