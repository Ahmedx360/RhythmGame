from __future__ import annotations

import json
from pathlib import Path

import librosa
import pandas as pd
import streamlit as st

from ai_analysis import run_advanced_analysis
from audio_io import uploaded_audio_path
from chart_generator import LANES, make_chart


st.set_page_config(page_title="RhythmGame Chart Lab", page_icon="🎵", layout="wide")
st.title("🎵 RhythmGame — MP3 Chart Lab")
st.write(
    "Turn a song into a harmonic/percussive-aware, beat-aligned three-lane chart. "
    "The result is editable/exportable data, not a final hand-authored chart."
)
st.info(
    "The analyzer separates transient percussion from sustained guitar and "
    "melodic energy, then tracks local rhythmic activity and longer note "
    "phrases. It is still an assistive draft: listen and adjust the chart "
    "before using it in a game."
)

uploaded = st.file_uploader(
    "Choose an MP3 or audio file",
    type=["mp3", "wav", "ogg", "flac", "m4a"],
)
if uploaded:
    st.audio(uploaded)
    with st.expander("Chart generation settings", expanded=True):
        c1, c2, c3 = st.columns(3)
        difficulty = c1.selectbox("Difficulty", ["Easy", "Normal", "Hard", "Very Hard"], index=1)
        subdivisions = c2.selectbox(
            "Finest grid per beat",
            [1, 2, 4],
            index=2,
            help="1 = quarter notes, 2 = eighths, 4 = sixteenths. "
            "Easy and Normal never go finer than eighths.",
        )
        density = c3.slider(
            "Note threshold",
            0.15,
            0.90,
            0.52,
            0.01,
            help="Lower values create more notes; higher values are sparser.",
        )
        c4, c5, c6 = st.columns(3)
        bpm_override_text = c4.text_input(
            "BPM override (blank = automatic)",
            "",
            help="If the detected tempo is half or double the real one, enter it here.",
        )
        offset_ms = c5.slider(
            "Timing offset (ms)",
            -250,
            250,
            0,
            5,
            help="Positive values move notes later.",
        )
        holds = c6.checkbox(
            "Hold notes",
            value=True,
            help="Long notes where the music sustains.",
        )
        chords = c6.checkbox(
            "Two-note chords on big accents",
            value=True,
            help="Playable with two thumbs.",
        )

        st.markdown("**Three-lane chord option**")
        three_note_chords = st.checkbox(
            "Allow 3-bubble rows (3-finger mode)",
            value=False,
            help=(
                "OFF by default: generated charts remain playable with two thumbs. "
                "Turn ON to allow all three lanes to be hit simultaneously."
            ),
        )
        st.caption(
            "When enabled, the generator may create simultaneous left + middle + "
            "right notes. Leave this off for two-thumb play."
        )

    if st.button("Analyze song and generate chart", type="primary"):
        try:
            with st.spinner("Analyzing the song with the available audio engines…"):
                with uploaded_audio_path(uploaded) as source_path:
                    audio, sample_rate = librosa.load(str(source_path), sr=22050, mono=True)
                    advanced = run_advanced_analysis(
                        audio, sample_rate, source_path=source_path,
                        report=lambda message: st.write(message),
                    )
                    bpm_override = (
                        float(bpm_override_text) if bpm_override_text.strip() else None
                    )
                    chart = make_chart(
                        audio, sample_rate, difficulty, subdivisions, bpm_override,
                        offset_ms, density, chords, holds,
                        beat_times=advanced.beat_times,
                        downbeat_times=advanced.downbeat_times,
                        stem_evidence=advanced.stem_evidence,
                        analysis_backends=advanced.backends,
                        allow_three_note_chords=three_note_chords,
                    )
                    st.session_state["chart"] = chart
                    st.session_state["audio_name"] = uploaded.name
        except Exception as exc:
            st.error(f"Could not analyze this file: {exc}")

if "chart" in st.session_state:
    chart = st.session_state["chart"]
    metadata = chart["metadata"]
    st.subheader("Generated chart")
    m1, m2, m3, m4 = st.columns(4)
    m1.metric("Detected BPM", metadata["bpm"])
    m2.metric("Notes", metadata["note_count"])
    m3.metric("Duration", f'{metadata["duration"]:.1f}s')
    m4.metric("Difficulty", metadata["difficulty"])
    feel = "swing / triplet" if metadata["swing"] else "straight"
    tempo = "drifting tempo (followed)" if metadata["tempo_drifts"] else "steady tempo"
    st.caption(f"Detected feel: {feel}, {tempo}.")

    notes_df = pd.DataFrame(chart["notes"])
    if not notes_df.empty:
        st.dataframe(
            notes_df[["time", "lane", "duration", "chord", "confidence", "beat", "source_grid_time"]],
            use_container_width=True,
            hide_index=True,
        )
        lane_counts = notes_df["lane"].value_counts().reindex(LANES, fill_value=0)
        st.bar_chart(lane_counts)
    else:
        st.warning(
            "No notes passed the current threshold. Try lowering onset "
            "sensitivity or changing subdivisions."
        )

    base_name = Path(st.session_state.get("audio_name", "song")).stem
    st.download_button(
        "Download chart JSON",
        json.dumps(chart, indent=2),
        file_name=f"{base_name}.chart.json",
        mime="application/json",
    )
    if not notes_df.empty:
        csv_bytes = notes_df[
            ["time", "lane", "lane_index", "confidence", "beat", "source_grid_time"]
        ].to_csv(index=False).encode("utf-8")
        st.download_button(
            "Download notes CSV",
            csv_bytes,
            file_name=f"{base_name}.notes.csv",
            mime="text/csv",
        )
