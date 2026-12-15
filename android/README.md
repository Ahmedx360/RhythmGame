# RhythmGame for Android

This is a native Android player port of the existing RhythmGame desktop project.
It deliberately does **not** include chart generation.

## Supported features

- Play local MP3 files with the matching pre-generated RhythmGame chart.
- Stream public, embeddable YouTube videos through the official YouTube IFrame
  Player API and play the matching pre-generated chart.
- Three lanes, taps, two-finger chords, holds, scoring, accuracy, combo,
  pause/resume, replay and timing correction.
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

## Touch controls

Gameplay is designed for a touchscreen. No Windows keyboard, hardware
keyboard, or mouse is required.

- Tap the left, middle, or right lane when a note reaches the hit line.
- Use two or three fingers at once to hit chords.
- Keep a finger pressed on the lane until a hold ribbon ends.
- Each finger is tracked independently, so simultaneous lanes and holds work.
- Use the on-screen Play/Pause and Restart controls; the timing buttons adjust
  judgement by 10 ms.

The Android player has no A/S/D or arrow-key gameplay bindings. Bluetooth/Xbox
controller remapping is not included in this first port.
