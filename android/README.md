# RhythmGame for Android

This is a native Android player port of the existing RhythmGame desktop project.
It deliberately does **not** include chart generation.

## Supported features

- Play local MP3 files with the matching pre-generated RhythmGame chart.
- Stream public, embeddable YouTube videos through the official YouTube IFrame
  Player API and play the matching pre-generated chart.
- Full-screen portrait note highway with three glowing touch targets, two-finger
  chords, hold ribbons, a floating YouTube video panel, animated tap-pop effects,
  score, accuracy and combo HUD.
- Arcade-style home menu, profile, collection/songbook, difficulty and speed
  selection, results screen, options, shop-style local theme gallery, challenges
  and achievements.
- Easy, Normal and Hard judging windows; playback speed, volume, theme, haptic,
  visual effects and calibration settings.
- Device-local player progression with XP, levels, gems, daily/mission rewards,
  favorites and local leaderboards.
- Combo score multipliers: x2 at 15 combo, x4 at 30, and x8 at 90. A miss
  or an unmatched tap in an empty lane resets the combo and multiplier.
- Player-hosted multiplayer room mode (this feature branch): connect directly
  to a Windows PC room host, choose a shared library song, prepare matching
  charts, play a synchronized battle, and view the score ranking before
  returning to the room. Every player must have the track and chart locally.
- Main menu, song select, results, player settings and a device-local leaderboard.
- Local top-ten per song and an all-song high-score table. Each player keeps
  their best score for each song. Scores never leave the device.
- Existing `.chart.json` files are used directly; no conversion is required.

The Python/Streamlit chart generator, Librosa analysis, Pygame desktop window,
Qt WebEngine host, and desktop controller configuration are not included.

## Prepare your song library

Create a folder on the phone with your MP3s and chart files together. For
example:

```text
Music/RhythmGame/
  Song One.mp3
  Song One.chart.json
  Song Two.mp3
  Song Two.chart.json
  My YouTube Video.chart.json
  youtube_videos.txt
```

The app asks you to select this folder using Android's folder picker. It then
matches an MP3 to `Song Name.chart.json`, with `Song Name.json` accepted as a
fallback. A local track without a matching chart is not playable in this
generator-free edition.

### Use a Google Drive folder

Install and sign in to the Google Drive Android app, then open Collection in
RhythmGame and tap **CONNECT GOOGLE DRIVE**. In Android's folder picker, choose
**Google Drive → My Drive → Rhythm files** (the folder shared in the setup
instructions) and tap **Use this folder**. The app requests read-only access
and persists the folder grant, so you do not need to reconnect every time the
game starts.

Keep `youtube_videos.txt` and the matching chart JSON files directly inside
that selected folder. Use the Collection refresh button after changing the
playlist or uploading charts in Drive. RhythmGame reads the playlist and
streams chart JSON through Android's Storage Access Framework; it does not
download a second copy into the app's private storage. Google Drive must be
available as a document provider on the device, and the device needs network
access when Drive has not cached a file locally.

After connecting the folder, RhythmGame imports `youtube_videos.txt` and all
top-level `.json` chart files into its private on-device storage. It checks for
changes at app startup, when Collection is opened/refreshed, and periodically
in the background (about every six hours when Android's network/battery
scheduler permits). Only new or changed files are downloaded; unchanged charts
are left alone. The local playlist and charts remain usable when Drive is
temporarily offline. Use the refresh icon in Collection to force an immediate
check. Cached files are app-private and are removed if the app is uninstalled.

### Built-in library packaged inside the APK

You can also include a default YouTube list and charts in the Android build.
Upload your files directly into this tracked branch folder:

`android/app/src/main/assets/default_library/`

Put `youtube_videos.txt` and its matching top-level `.chart.json` or `.json`
chart files there. Android packages everything in this assets folder into the
APK automatically. The game reads the bundled playlist and charts even before
Google Drive is connected, and merges bundled playlist entries with Drive
entries by YouTube video ID. If the same ID is in both sources, the Drive
entry overrides the bundled title/start time. Chart lookup prefers a Drive
download when present and otherwise uses the bundled chart. This is a read-only
starter library contained in the installed APK; upload new files to this branch
folder and rebuild the APK to distribute an updated built-in library.

For YouTube, the app resolves the public video title with YouTube oEmbed and
looks for `Video Title.chart.json` or `Video Title.json` in the selected
folder. A title override in the playlist is useful when the returned video
title does not match your chart filename.

## YouTube playlist format

Put a UTF-8 `youtube_videos.txt` file in the selected folder. One entry per
line:

```text
https://www.youtube.com/watch?v=VIDEO_ID
https://youtu.be/VIDEO_ID | 13.4
My Exact Chart Title | https://youtu.be/VIDEO_ID | 13.4
```

The optional number is the video start position in seconds. Chart time 0.0 is
aligned to that point in the YouTube video. Blank lines, comments beginning
with `#`, and duplicate video IDs are ignored.

You can also add a YouTube URL directly from the app. Public, embeddable videos
are required. The app does not download or extract YouTube media. Playback is
subject to YouTube's region, age, account, embedding and network restrictions.

## Build

1. Install Android Studio and an Android SDK platform for API 36.
2. Open the `android/` folder in Android Studio.
3. Allow Gradle to sync and download the AndroidX Media3 and DocumentFile
   dependencies.
4. Connect an Android device or start an emulator, then Run the `app`
   configuration.

The project uses JDK 17, Android Gradle Plugin 8.13.2, Kotlin 2.2.20, and
AndroidX Media3 1.11.1. Media3 is used for local MP3 playback; its documented
player lifecycle is create, prepare, play, and release.

## Arcade menus

The title screen follows the arcade-style menu layout from the supplied reference
video. The central Play button opens Collection; Shop, Challenge and Leaderboard
are also available from the home screen. Profile, Achievements and Shop remain
available through the page header.

- Collection has Free, Purchased and Favorite tabs. The Free tab lists charted
  MP3 and YouTube tracks. Purchased is an explanatory offline-only empty state.
  Favorite stores selections on this device.
- Songbook offers Easy, Normal and Hard, a 0.6x–1.5x speed slider, a local
  leaderboard shortcut, and four selectable visual themes.
- Results show score, accuracy-based stars, best combo, hit rate, grade, local
  rank and locally awarded gems/XP, with Replay, Random Song, Home and Songbook.
- Options controls volume, vibration, hit effects, HD particle detail, shake,
  timing calibration, tutorial and English language.
- Achievements and Challenge use Daily and Mission/Milestone views. Completed
  tasks can be claimed for XP and gems. Progress is stored locally.
- The leaderboard shows local scores and the current player's personal records.
  There is no online/global ranking service.

## Touch controls

Gameplay is designed for a touchscreen. No Windows keyboard, hardware
keyboard, or mouse is required.

- Tap one of the three glowing targets when a bubble reaches the gold hit line.
- Use two or three fingers at once to hit chords.
- Keep a finger pressed on a lane until its hold ribbon ends.
- Each finger is tracked independently, so simultaneous lanes and holds work.
- Tap the round menu button in the upper-right corner for Play/Pause, Restart,
  ±10 ms timing correction, and Back to Song Select.
- The main menu opens Play, Leaderboard, Settings and Music Library. The
  results screen offers Replay, Song Select, Leaderboard and Main Menu.
- A successful tap triggers a short expanding ring and particle pop effect.
- The multiplier advances from x1 to x2 (15 combo), x4 (30 combo), and x8
  (90 combo). Missing a note resets the combo and multiplier.


Leaderboard records and the player name are saved locally with Android
SharedPreferences. The leaderboard is single-device only and does not use
accounts, online rankings, or multiplayer.

The Android player has no A/S/D or arrow-key gameplay bindings. Bluetooth/Xbox
controller remapping is not included in this first port.


## Player-hosted multiplayer (feature/online-multiplayer-p2p)

Start the separate Windows multiplayer host from the bundle published with this
branch. Open MULTIPLAYER from the Android home menu. The first phone creates
the room; the host selects a song and shares the six-digit room code. Other
players join with the Windows PC's LAN IP, TCP port 8765, and room code.
Up to eight players can join.

Each player must have the selected track and matching chart in their own
Collection. Local MP3 filenames/charts must match on every phone; YouTube
tracks must be in each player's playlist and their matching chart must be
cached or bundled. The Windows host coordinates room state and ranking only;
it does not transfer audio/video. Internet play requires manual TCP port
forwarding and a reachable public address. No NAT traversal or relay is
included yet.
