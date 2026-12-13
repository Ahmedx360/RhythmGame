from __future__ import annotations

import io
import json
import tempfile
from pathlib import Path

import librosa
import numpy as np
import pandas as pd
import streamlit as st

SR = 22050
HOP = 256
LANES = ["left", "middle", "right"]


def load_audio(upload) -> tuple[np.ndarray, int]:
    """Decode an uploaded MP3 (or other supported audio) to mono float audio."""
    suffix = Path(upload.name).suffix or ".mp3"
    with tempfile.NamedTemporaryFile(suffix=suffix) as tmp:
        tmp.write(upload.getvalue())
        tmp.flush()
        audio, sr = librosa.load(tmp.name, sr=SR, mono=True)
    if audio.size == 0:
        raise ValueError("The uploaded audio contains no decodable samples.")
    return audio, sr


def make_chart(
    audio: np.ndarray,
    sr: int,
    difficulty: str = "Normal",
    subdivisions: int = 2,
    bpm_override: float | None = None,
    offset_ms: float = 0.0,
    density: float = 0.52,
) -> dict:
    """Create a three-lane chart using onset strength, beat tracking and spectral balance.

    Onsets are detected from positive spectral flux, aligned to a beat subdivision
    only when they fall close enough to the grid. A strength threshold and minimum
    spacing keep the chart playable. Low/mid/high spectral energy chooses a lane.
    """
    hop = HOP
    y = audio.astype(np.float32)
    duration = float(len(y) / sr)
    if duration < 2:
        raise ValueError("Please upload at least two seconds of audio.")

    harmonic, percussive = librosa.effects.hpss(y)
    onset_env = librosa.onset.onset_strength(y=percussive, sr=sr, hop_length=hop)
    if onset_env.size < 4 or float(np.max(onset_env)) <= 1e-8:
        raise ValueError("No clear rhythmic onsets were found in this audio.")

    tempo, beat_frames = librosa.beat.beat_track(
        onset_envelope=onset_env, sr=sr, hop_length=hop, units="frames"
    )
    estimated_bpm = float(np.asarray(tempo).reshape(-1)[0])
    if not np.isfinite(estimated_bpm) or estimated_bpm < 40 or estimated_bpm > 240:
        estimated_bpm = 120.0
    bpm = float(bpm_override) if bpm_override else estimated_bpm
    beat_sec = 60.0 / bpm

    onset_frames = librosa.onset.onset_detect(
        onset_envelope=onset_env, sr=sr, hop_length=hop,
        backtrack=False, units="frames"
    )
    onset_times = librosa.frames_to_time(onset_frames, sr=sr, hop_length=hop)
    beat_times = librosa.frames_to_time(beat_frames, sr=sr, hop_length=hop)

    # Candidate grid: beat plus selected subdivisions. Keep the first beat at
    # the detected beat phase; use detected onsets as the timing authority nearby.
    if len(beat_times):
        phase = float(beat_times[0] % beat_sec)
    else:
        phase = 0.0
    step = beat_sec / max(1, int(subdivisions))
    grid = np.arange(max(0.0, phase), duration, step)

    # Normalize onset strength robustly, then retain grid positions with enough
    # local rhythmic energy. A small local max allows slightly early/late attacks.
    env = onset_env.astype(np.float32)
    env_norm = env / max(float(np.percentile(env, 98)), 1e-8)
    frame_times = librosa.frames_to_time(np.arange(len(env)), sr=sr, hop_length=hop)
    threshold = max(0.10, min(0.95, float(density)))
    candidates = []
    for grid_time in grid:
        if grid_time < 0.08 or grid_time > duration - 0.04:
            continue
        nearest = int(np.argmin(np.abs(frame_times - grid_time)))
        radius = max(1, int(round((0.075 * sr) / hop)))
        lo, hi = max(0, nearest - radius), min(len(env_norm), nearest + radius + 1)
        local_idx = lo + int(np.argmax(env_norm[lo:hi]))
        strength = float(env_norm[local_idx])
        actual_time = float(frame_times[local_idx])
        # Require a real onset nearby; beat positions get a slightly lower bar
        # because kick/snare attacks are often broader than a single flux peak.
        distance = abs(actual_time - float(grid_time))
        if strength >= threshold and distance <= max(0.085, step * 0.42):
            candidates.append((actual_time, strength, float(grid_time)))

    # Also allow strong detected onsets between grid points, but only when they
    # are not close to an already selected grid event.
    for frame in onset_frames:
        t = float(librosa.frames_to_time(frame, sr=sr, hop_length=hop))
        if t < 0.08 or t > duration - 0.04:
            continue
        if not any(abs(t - c[0]) < 0.075 for c in candidates):
            idx = min(int(frame), len(env_norm) - 1)
            strength = float(env_norm[idx])
            if strength >= min(0.95, threshold + 0.18):
                candidates.append((t, strength, t))

    candidates.sort(key=lambda x: x[0])
    min_gap = {"Easy": 0.34, "Normal": 0.23, "Hard": 0.15}[difficulty]
    selected = []
    for item in candidates:
        if not selected or item[0] - selected[-1][0] >= min_gap:
            selected.append(item)
        elif item[1] > selected[-1][1]:
            selected[-1] = item

    # Spectral bands for lane assignment: bass -> left, body -> middle,
    # treble/percussion -> right. A mild rotation avoids a permanently fixed
    # lane when two bands have similar energy.
    stft = np.abs(librosa.stft(y, n_fft=2048, hop_length=hop))
    freqs = librosa.fft_frequencies(sr=sr, n_fft=2048)
    bands = [
        (freqs >= 35) & (freqs < 180),
        (freqs >= 180) & (freqs < 2200),
        (freqs >= 2200) & (freqs < 10000),
    ]
    notes = []
    last_lane = -1
    for i, (t, strength, grid_t) in enumerate(selected):
        frame = min(stft.shape[1] - 1, max(0, int(round(t * sr / hop))))
        spectrum = stft[:, frame]
        energies = np.array([float(np.sum(spectrum[band] ** 2)) for band in bands])
        if float(np.max(energies)) <= 1e-12:
            lane = i % 3
        else:
            # Small anti-repeat bias only breaks near-ties; it does not override
            # a clearly dominant frequency band.
            adjusted = energies.copy()
            adjusted[last_lane] *= 0.92 if last_lane >= 0 else 1.0
            lane = int(np.argmax(adjusted))
        last_lane = lane
        t = max(0.0, float(t) + float(offset_ms) / 1000.0)
        notes.append({
            "time": round(t, 4),
            "lane": LANES[lane],
            "lane_index": lane,
            "confidence": round(min(1.0, strength), 3),
            "beat": round(t / beat_sec, 3),
            "source_grid_time": round(grid_t, 4),
        })

    return {
        "format": "rhythmgame-chart",
        "version": 1,
        "metadata": {
            "duration": round(duration, 3),
            "bpm": round(bpm, 2),
            "estimated_bpm": round(estimated_bpm, 2),
            "offset_ms": float(offset_ms),
            "difficulty": difficulty,
            "subdivisions_per_beat": int(subdivisions),
            "lane_count": 3,
            "note_count": len(notes),
            "generator": "RhythmGame onset-grid v1",
        },
        "notes": notes,
    }


st.set_page_config(page_title="RhythmGame Chart Lab", page_icon="🎵", layout="wide")
st.title("🎵 RhythmGame — MP3 Chart Lab")
st.write("Turn a song into a first-pass three-lane tapping chart. The result is editable/exportable data, not a final hand-authored chart.")
st.info("Best results: clear drums and a steady pulse. Automatic beat/onset detection is an assistive draft; listen and adjust the chart before using it in a game.")

uploaded = st.file_uploader("Choose an MP3 or audio file", type=["mp3", "wav", "ogg", "flac", "m4a"])
if uploaded:
    st.audio(uploaded)
    with st.expander("Chart generation settings", expanded=True):
        c1, c2, c3 = st.columns(3)
        difficulty = c1.selectbox("Difficulty", ["Easy", "Normal", "Hard"], index=1)
        subdivisions = c2.selectbox("Grid subdivisions per beat", [1, 2, 4], index=1,
                                    help="1 = quarter notes, 2 = eighth notes, 4 = sixteenth notes.")
        density = c3.slider("Onset sensitivity", 0.15, 0.90, 0.52, 0.01,
                            help="Lower values create more notes; higher values are sparser.")
        c4, c5 = st.columns(2)
        bpm_override_text = c4.text_input("BPM override (blank = automatic)", "")
        offset_ms = c5.slider("Timing offset (ms)", -250, 250, 0, 5,
                              help="Positive values move notes later.")
    if st.button("Analyze song and generate chart", type="primary"):
        try:
            with st.spinner("Analyzing rhythm, beat grid and frequency bands…"):
                audio, sr = load_audio(uploaded)
                bpm_override = float(bpm_override_text) if bpm_override_text.strip() else None
                chart = make_chart(audio, sr, difficulty, subdivisions, bpm_override, offset_ms, density)
                st.session_state["chart"] = chart
                st.session_state["audio_name"] = uploaded.name
        except Exception as exc:
            st.error(f"Could not analyze this file: {exc}")

if "chart" in st.session_state:
    chart = st.session_state["chart"]
    meta = chart["metadata"]
    st.subheader("Generated chart")
    m1, m2, m3, m4 = st.columns(4)
    m1.metric("Detected BPM", meta["bpm"])
    m2.metric("Notes", meta["note_count"])
    m3.metric("Duration", f'{meta["duration"]:.1f}s')
    m4.metric("Difficulty", meta["difficulty"])
    notes_df = pd.DataFrame(chart["notes"])
    if not notes_df.empty:
        st.dataframe(notes_df[["time", "lane", "confidence", "beat"]], use_container_width=True, hide_index=True)
        lane_counts = notes_df["lane"].value_counts().reindex(LANES, fill_value=0)
        st.bar_chart(lane_counts)
    else:
        st.warning("No notes passed the current threshold. Try lowering onset sensitivity or changing subdivisions.")
    base = Path(st.session_state.get("audio_name", "song")).stem
    st.download_button("Download chart JSON", json.dumps(chart, indent=2), file_name=f"{base}.chart.json",
                       mime="application/json")
    if not notes_df.empty:
        csv_bytes = notes_df[["time", "lane", "lane_index", "confidence", "beat"]].to_csv(index=False).encode("utf-8")
        st.download_button("Download notes CSV", csv_bytes, file_name=f"{base}.notes.csv", mime="text/csv")
