# YouTube video mode

RhythmGame can play a pre-charted song while the official YouTube embedded player
streams its music video inside the game window. The existing local MP3 generator
and player remain available from the first menu.

## Configure the video list

Edit youtube_videos.txt beside RhythmGame.exe and add one YouTube URL per line:

    https://www.youtube.com/watch?v=VIDEO_ID
    https://youtu.be/VIDEO_ID

Lines beginning with # are comments. Blank lines are ignored and duplicate video
IDs are removed.

For a video that contains an intro before the song begins, specify the video
start point in seconds. Chart time 0.0 will line up with this point:

    https://youtu.be/VIDEO_ID | 13.4

You can also provide an exact title override. This is useful if YouTube title
lookup is unavailable or if you prefer a shorter chart filename:

    My Song Title | https://youtu.be/VIDEO_ID | 13.4

## Add pre-generated charts

Place your chart JSON files in the same folder as the game executable. RhythmGame
looks up the title returned by YouTube's public oEmbed metadata and tries these
names, in order:

    Exact YouTube video title.chart.json
    Exact YouTube video title.json

The optional title override in the playlist is used as the chart title as well.
The normal RhythmGame chart format is supported, including taps, chords, and
hold notes. You do not need to include the MP3 used to generate the chart.

Windows does not permit several characters in filenames (< > : " / \ | ? *).
RhythmGame removes those characters when it builds the expected chart filename.
Use the exact title override form when you need to control the filename.

## Playback and synchronization

The game embeds a Chromium browser widget using Qt WebEngine and loads
YouTube's official IFrame player inside the RhythmGame window. No separate
Edge browser window is launched. The game does not download, extract, or save
YouTube media.

The chart clock comes from the embedded player's reported current playback
position, not a separate timer or the frame rate. During buffering or pause, the
chart clock stops advancing. When START_SECONDS is set, the chart clock is:

    chart_time = youtube_current_time - START_SECONDS

This makes the chart's 0.0-second origin match the selected point in the video.
Use [ and ] to adjust the in-game judgement offset in 10 ms increments.

## Requirements and limitations

- The YouTube mode is currently supported by the Windows desktop build.
- The Windows package includes Qt WebEngine and its Chromium runtime. A separate
  Microsoft Edge installation is not required.
- An internet connection is required.
- Videos must be public and allow embedding. Some videos are restricted by the
  owner, region, age, or account settings and may not play.
- YouTube controls are hidden during gameplay; use Space to start/pause/replay
  and Esc to return to the playlist.
- Video title lookup uses YouTube's public oEmbed endpoint. If it fails, the
  playlist title override provides a deterministic title/chart filename.
