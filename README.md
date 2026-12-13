# RhythmGame — MP3 Chart Lab

A first tooling milestone for a Tap Tap Revenge-style rhythm game: upload a song, analyze its rhythm, inspect a generated three-lane chart, and export JSON/CSV for the game runtime.

## Windows executable (no Python installation required)

1. Open the repository's **Actions** tab.
2. Select **Build Windows executable** and open the latest successful run.
3. Download the `RhythmGameChartLab-Windows-x64` artifact.
4. Extract the ZIP to a folder.
5. Double-click `RhythmGameChartLab.exe`.

The executable starts a local Streamlit server and opens the app in your browser. Keep the console window open while using the app; press **Ctrl+C** there to stop it. Keep the EXE and its `_internal` folder together.

The build is a Windows x64 application. It bundles Python, the chart generator, audio dependencies, and FFmpeg. The audio analysis runs locally on your PC.

## Windows rhythm-game test player

The standalone **RhythmGame Player** runs generated charts against their original MP3 files.

1. Put the MP3 and chart JSON in the same folder. The preferred matching names are:
   - `My Song.mp3`
   - `My Song.chart.json`
2. Run the player and choose the MP3 in the file dialog. It automatically loads the matching JSON beside it. A plain `My Song.json` is also accepted as a fallback.
3. Press **Space** to start or pause the song.
4. Tap **A / S / D** for left / middle / right. The **Left / Down / Right** arrow keys work too.
5. The game shows falling notes, Perfect / Great / Good / Miss feedback, score, combo, and accuracy. Press **Space** after the song to replay; press **Esc** to close.

### Download the Windows player

Open the repository's **Actions** tab, select **Build Windows rhythm game player**, open the latest successful run, and download the `RhythmGamePlayer-Windows-x64` artifact. Extract the ZIP completely, then run `RhythmGamePlayer.exe`. Keep the EXE and its `_internal` folder together. No Python installation is required.

### Run the player from source

```bash
python -m pip install -r game-requirements.txt
python game_launcher.py
```

The player uses the MP3 playback clock to schedule notes, so falling-note timing is not tied to the computer's frame rate. The initial test build supports three tap lanes; holds, swipes, and chart editing are not implemented yet.

## Build the EXE yourself

The Windows packaging workflow is `.github/workflows/build-windows.yml`. It builds on a Windows GitHub Actions runner, smoke-tests the frozen executable, and uploads a ZIP artifact. Pushes to `feature/mp3-chart-generator` trigger a build; it can also be started manually from the Actions tab.

## Run from source

Python 3.10–3.12 recommended.

```bash
python -m venv .venv
# Windows PowerShell:
.venv\Scripts\Activate.ps1
# macOS/Linux:
# source .venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt
streamlit run app.py
```

## GitHub checks

The Python checks workflow compiles the Python files and runs the automated test suite. The Windows packaging workflow builds and smoke-tests the packaged application.

## Chart algorithm

1. Decode audio to mono at 22,050 Hz.
2. Separate harmonic and percussive components with HPSS and calculate spectral-flux onset strength on the percussive signal.
3. Estimate tempo and beat phase, then calculate quarter-, eighth-, or sixteenth-note grid positions.
4. Select local onset peaks. Peaks close to the subdivision grid are marked as grid-supported; stronger off-grid transients are retained to preserve syncopation.
5. Apply difficulty-specific minimum spacing to keep charts playable.
6. Assign a lane using *new* low-, mid-, and high-frequency spectral energy at each transient, rather than the total sustained energy of the song.
7. Export versioned JSON and CSV notes.

The lane assignment is heuristic: bass-heavy hits tend toward the left lane, mid-band hits toward the middle, and treble/percussive hits toward the right. It does not yet identify semantic kick/snare/hi-hat classes.

## Chart format

```json
{
  "format": "rhythmgame-chart",
  "version": 2,
  "metadata": {
    "bpm": 120.0,
    "lane_count": 3,
    "note_count": 2
  },
  "notes": [
    {
      "time": 0.5,
      "lane": "left",
      "lane_index": 0,
      "confidence": 0.82,
      "beat": 1.0,
      "source_grid_time": 0.5
    }
  ]
}
```

Times are seconds from the start of the decoded audio. Schedule note arrival against the audio playback clock, not frame count, so charts stay synchronized when frame rate fluctuates. Treat generated charts as drafts: automatic beat tracking can be wrong on syncopated, ambient, live, or tempo-changing music. Use the BPM override and timing offset controls to correct the first pass.

## Current scope

- Three tap lanes; hold notes and swipes are not implemented.
- One global tempo; tempo changes and downbeat/bar labeling are future improvements.
- No in-browser chart editing yet.
- The repository contains the analyzer and CI checks, not the full rhythm-game client.
