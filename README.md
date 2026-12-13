# RhythmGame — MP3 Chart Lab

A first playable tooling milestone for the Tap Tap Revenge-style project: upload a song, analyze its rhythm, inspect a generated three-lane chart, and export JSON/CSV for the game runtime.

## Run locally (Windows / macOS / Linux)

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

Open the local URL printed by Streamlit (usually http://localhost:8501), upload an MP3, choose difficulty/grid/sensitivity, then click **Analyze song and generate chart**.

## How the chart algorithm works

1. Decode audio to mono at 22,050 Hz.
2. Separate harmonic and percussive components (HPSS), then calculate spectral-flux onset strength on the percussive signal.
3. Estimate tempo/beat phase and generate a beat subdivision grid (quarter, eighth, or sixteenth notes).
4. Score each grid point using the strongest nearby onset; keep points above the sensitivity threshold. Strong off-grid onsets can also be retained.
5. Enforce difficulty-specific minimum note spacing.
6. Assign one of three lanes from local low-, mid-, and high-frequency energy (bass / body / treble).
7. Export a versioned JSON chart and a simpler CSV note list.

## Chart format

```json
{
  "format": "rhythmgame-chart",
  "version": 1,
  "metadata": { "bpm": 120.0, "lane_count": 3, "note_count": 2 },
  "notes": [
    { "time": 0.5, "lane": "left", "lane_index": 0, "confidence": 0.82, "beat": 1.0 }
  ]
}
```

Times are seconds from the start of the decoded audio. The game should schedule note arrival against the audio playback clock (not frame count) so charts stay synchronized when FPS fluctuates. Treat exported charts as drafts: automatic beat tracking can be wrong on syncopated, ambient, live, or tempo-changing music. Use the BPM override and timing offset controls to correct the first pass.

## Current scope / next iteration

- Three tap lanes, no holds or swipes yet.
- Single global tempo; tempo changes and downbeat/bar labeling are future improvements.
- This is a chart generator, not the game client or a chart editor.
