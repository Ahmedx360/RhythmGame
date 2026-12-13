# RhythmGame — MP3 Chart Lab

A first tooling milestone for a Tap Tap Revenge-style rhythm game: upload a song, analyze its rhythm, inspect a generated three-lane chart, and export JSON/CSV for the game runtime.

## Run locally

Python 3.10–3.12 recommended.

\`\`\`bash
python -m venv .venv
# Windows PowerShell:
.venv\\Scripts\\Activate.ps1
# macOS/Linux:
# source .venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt
streamlit run app.py
\`\`\`

Open the local URL printed by Streamlit (usually http://localhost:8501), upload an MP3, choose difficulty/grid/sensitivity, then click **Analyze song and generate chart**.

## GitHub checks

Every push to \`main\` or a \`feature/**\` branch, and every pull request targeting \`main\`, runs the workflow in \`.github/workflows/ci.yml\`. It compiles the Python files and runs the automated test suite.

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

\`\`\`json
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
\`\`\`

Times are seconds from the start of the decoded audio. Schedule note arrival against the audio playback clock, not frame count, so charts stay synchronized when frame rate fluctuates. Treat generated charts as drafts: automatic beat tracking can be wrong on syncopated, ambient, live, or tempo-changing music. Use the BPM override and timing offset controls to correct the first pass.

## Current scope

- Three tap lanes; hold notes and swipes are not implemented.
- One global tempo; tempo changes and downbeat/bar labeling are future improvements.
- No in-browser chart editing yet.
- The repository contains the analyzer and CI checks, not the full rhythm-game client.
