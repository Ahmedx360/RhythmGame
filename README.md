# RhythmGame — MP3 Chart Lab

A three-lane rhythm game that builds its charts from your songs. The older browser-based **Chart Lab** is still here for inspecting and exporting charts.

## The game (generator and player in one)

```bash
pip install -r game-requirements.txt
python game_launcher.py            # or: python game_launcher.py "My Song.mp3"
```

Open a song or drag it onto the window, choose difficulty, hold notes, chords, note amount and BPM, then **Generate and play**. The chart is saved beside the song as `My Song.chart.json`, and **Play saved chart** replays it. Generating again overwrites that file.

Notes are orbs sliding down three lanes onto pads. A ribbon behind an orb is a **hold**: press when the orb reaches the pad and keep the key down until the ribbon ends. Linked orbs are pressed together.

On Windows, run the **Build Windows RhythmGame app** workflow and download `RhythmGame-Windows-x64`.

## Chart Lab executable (optional)

1. Open the repository's **Actions** tab.
2. Select **Build Windows executable** and open the latest successful run.
3. Download the `RhythmGameChartLab-Windows-x64` artifact.
4. Extract the ZIP to a folder.
5. Double-click `RhythmGameChartLab.exe`.

The executable starts a local Streamlit server and opens the app in your browser. Keep the console window open while using the app; press **Ctrl+C** there to stop it. Keep the EXE and its `_internal` folder together.

The build is a Windows x64 application. It bundles Python, the chart generator, audio dependencies, and FFmpeg. The audio analysis runs locally on your PC.

## Playing

1. Press **Space** (controller: **Menu**) to start or pause.
2. Tap **A / S / D** or **Left / Down / Right** as each orb reaches its pad. Keep the key down for a ribbon. Press both keys for linked orbs.
3. If hits feel early or late, press **[** or **]** to shift by 10 ms. Press **]** if the music sounds later than the notes (common with Bluetooth audio).
4. After the song, **Space** replays it and **Esc** returns to the menu.

### Xbox controller

Plug in or pair the controller before or after opening the player.

| Action | Default buttons |
|---|---|
| Left / middle / right lane | D-pad Left / Down / Right, or X / A / B |
| Start / pause | Menu |
| Timing -10 / +10 ms (before playing or paused) | LB / RB |
| Button setup (before playing or paused) | Y (keyboard: F1) |
| Quit (before playing or paused) | View |

In button setup, pick an action with the D-pad, press **A**, then press the button you want. Any button, trigger or stick direction works, and each action can have two. If the button was already in use, the two actions swap. **X** clears a slot, **B** closes. Your choices are saved to `%APPDATA%\RhythmGame\controller.json`.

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

## Optional GPU-assisted analyzer (experimental branch)

This branch can use two optional inference engines alongside the existing Librosa analyzer:

- **Demucs 6-stem (`htdemucs_6s`)** separates drums, bass and guitar. RhythmGame extracts onset evidence from those stems and fuses it with the original mix and existing HPSS/SuperFlux analysis. It deliberately ignores the piano stem because the upstream project warns that it is not reliable.
- **Beat This!** supplies beat and downbeat timestamps through its `File2Beats` API. The existing tempo/phase tracker remains the fallback, and an explicit BPM override takes precedence over neural beat estimates.
- The chart generator still makes the final decisions about note candidates, timing, lanes, phrases, chords, holds and difficulty. AI models provide evidence; they do not directly create notes.

The AI dependencies are **not** bundled into the standard executable. Extract the Windows build ZIP to a writable folder, install Python 3.11 x64 with the Python Launcher, then run:

```powershell
powershell -ExecutionPolicy Bypass -File .\install-ai-analysis.ps1
```

This creates a separate `.rhythmgame-ai` environment beside the game. The installer selects CUDA 12.8 PyTorch wheels (or falls back to standard wheels). A current NVIDIA driver is needed for CUDA. The normal game continues to work with the original analyzer if the optional environment is missing.

Demucs runs first, then Beat This, so their model allocations do not overlap on the GPU. The current GPU attempt uses a 7-second separation segment (the Demucs CLI requires an integer) and retries on CPU if CUDA fails. The first run downloads model weights; successful analysis results are cached locally for later chart generations. AI diagnostics are appended to `%LOCALAPPDATA%\\RhythmGame\\logs\\ai-analysis.log` (open it with `Win + R` by pasting `%LOCALAPPDATA%\\RhythmGame\\logs`). The log records CUDA detection, Demucs command output and exit codes, CPU fallback attempts, extracted stems, Beat This results, and cache hits.

## Chart algorithm

1. Decode audio to mono at 22,050 Hz and calculate long- and short-window spectrograms.
2. Apply harmonic-percussive source separation (HPSS) to the long spectrogram. Percussive novelty helps isolate drum and pick attacks; harmonic novelty, chroma and pitch features help follow articulated guitar, piano and other pitched phrases. The analysis retains the original mixed-spectrum evidence so separation errors do not erase useful attacks.
3. Run multi-resolution SuperFlux on the mixed, harmonic and percussive spectrograms. Fuse their onset curves, while retaining separate low, mid and high role strengths for lane assignment.
4. Estimate tempo from low/mid periodicity, then build a beat map that follows slow tempo drift. Detect swing and, assuming 4/4, the first beat of the bar.
5. First detect clear audio attacks; then make a second, beat-informed pass to recover quieter attacks near plausible subdivisions. Require local novelty and frequency-band confirmation to avoid filling empty beats with noise.
6. Select notes using local intensity, beat accents and syncopation. Similar bars retain a recognizable motif, but stronger new accents can change the pattern instead of forcing exact repetition.
7. For swung Hard and Very Hard sections, analyze a mixed grid containing both sixteenths and triplets rather than switching the entire bar to triplets.
8. Choose lanes using separate percussive and harmonic roles. Phrase logic recognizes same-lane rolls, alternating streams, melodic staircases, six/eight-note runs and repeated three-note arpeggio cycles confirmed by harmonic chroma.
9. Add two-note chords on strong downbeats and syncopated offbeats when multiple frequency bands support a layered accent. Rare three-lane chords require strong evidence across all three bands on a downbeat and are disabled by default for two-thumb play. The Chart Lab switch **Allow 3-note chords (3-finger mode)** enables them when desired.
10. Turn sustained harmonic sounds into hold notes (duration in seconds, 0 for a tap). Easy plays nothing else during a hold; Normal, Hard and Very Hard allow a few notes in the other lanes.

| Difficulty | Target notes/second | Finest rhythm |
|---|---:|---|
| Easy | about 1.4 | eighths |
| Normal | about 2.6 | eighths |
| Hard | about 5.0 | sixteenths |
| Very Hard | about 6.2 | sixteenths |

Sparse music yields fewer notes than the target. When the optional AI runtime is installed, stem-specific attack maps contribute instrument-role evidence and Beat This supplies another beat/downbeat estimate. Separation can still leak between sources, so the original mix and HPSS evidence remain part of the decision. The first run is much slower because it downloads the models; later runs reuse the local analysis cache.

## Chart format

```json
{
  "format": "rhythmgame-chart",
  "version": 3,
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
      "source_grid_time": 0.5,
      "chord": false,
      "duration": 0.0
    }
  ]
}
```

Times are seconds from the start of the decoded audio. Schedule note arrival against the audio playback clock, not frame count, so charts stay synchronized when frame rate fluctuates. Treat generated charts as drafts: automatic beat tracking can be wrong on syncopated, ambient, live, or tempo-changing music. Use the BPM override and timing offset controls to correct the first pass.

## Current scope

- Three lanes with taps, holds and two-note chords; no swipes.
- One base tempo with slow-drift tracking; abrupt tempo changes and time signatures other than 4/4 are not handled.
- No chart editing yet.


## YouTube video mode

RhythmGame can stream videos from a configurable YouTube playlist while playing pre-generated charts. The Windows game embeds Chromium through Qt WebEngine; it does not open a separate Edge browser window. See [YOUTUBE-STREAMING.md](YOUTUBE-STREAMING.md) for playlist syntax, chart filenames, start-time alignment, requirements, and limitations. Edit `youtube_videos.txt` beside the game executable to add your videos.

## Song-structure pass (chart generator)

Besides the neural beats and stems, the generator listens to the whole song once before it writes any note (`song_structure.py`): every bar gets an intensity from loudness, attack activity, bass and brightness, bars are grouped into calm, steady and intense sections, and the note budget follows that curve (about a third of the average rate in quiet parts, up to 1.7x in loud ones). It also:

- corrects tempo octave errors (very fast songs, e.g. 220 BPM, were read at half tempo; Beat This! half-time output is checked the same way) and nudges the beat grid onto the hits actually heard;
- finds fill bars (a burst of attacks at a phrase end) and shapes fast runs there into same-lane rolls (Hard and up) or waves that never cross the screen in one step;
- places chords after and before pauses, as hand-made charts do, and limits each bar to what is audible in it.
