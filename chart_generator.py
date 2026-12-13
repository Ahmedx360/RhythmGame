from __future__ import annotations

from typing import Any

import librosa
import numpy as np

SR = 22050
HOP = 256
LANES = ("left", "middle", "right")
DIFFICULTY_MIN_GAP = {"Easy": 0.34, "Normal": 0.23, "Hard": 0.15}


def _local_peaks(values: np.ndarray, min_distance: int) -> list[int]:
    """Return strong local maxima, preferring the strongest peak in each window."""
    if values.size < 3:
        return []
    candidates = [
        i for i in range(1, len(values) - 1)
        if values[i] >= values[i - 1] and values[i] > values[i + 1]
    ]
    candidates.sort(key=lambda i: float(values[i]), reverse=True)
    chosen: list[int] = []
    for index in candidates:
        if all(abs(index - other) >= min_distance for other in chosen):
            chosen.append(index)
    return sorted(chosen)


def _tempo_and_phase(
    onset_env: np.ndarray,
    sr: int,
    hop_length: int,
    bpm_override: float | None,
) -> tuple[float, float]:
    """Estimate BPM and the beat-grid phase, with a safe fallback."""
    tempo, beat_frames = librosa.beat.beat_track(
        onset_envelope=onset_env,
        sr=sr,
        hop_length=hop_length,
        units="frames",
    )
    estimated = float(np.asarray(tempo).reshape(-1)[0])
    if not np.isfinite(estimated) or not 40.0 <= estimated <= 240.0:
        estimated = 120.0

    bpm = estimated if bpm_override is None else float(bpm_override)
    if not 40.0 <= bpm <= 240.0:
        raise ValueError("BPM must be between 40 and 240.")

    beat_times = librosa.frames_to_time(
        beat_frames, sr=sr, hop_length=hop_length
    )
    beat_seconds = 60.0 / bpm
    phase = float(beat_times[0] % beat_seconds) if len(beat_times) else 0.0
    return bpm, phase


def _lane_flux(audio: np.ndarray, sr: int, hop_length: int) -> np.ndarray:
    """Measure newly arriving energy in bass, mid and treble bands.

    Positive spectral change is used instead of total energy so sustained bass
    notes are less likely to dominate every lane assignment.
    """
    spectrum = np.abs(
        librosa.stft(audio, n_fft=2048, hop_length=hop_length)
    ).astype(np.float32)
    positive_flux = np.maximum(spectrum[:, 1:] - spectrum[:, :-1], 0.0)
    positive_flux = np.pad(positive_flux, ((0, 0), (1, 0)))
    frequencies = librosa.fft_frequencies(sr=sr, n_fft=2048)
    bands = (
        (frequencies >= 35) & (frequencies < 160),
        (frequencies >= 160) & (frequencies < 2200),
        (frequencies >= 2200) & (frequencies < min(10000, sr / 2)),
    )
    return np.stack(
        [np.sum(positive_flux[band] ** 2, axis=0) for band in bands],
        axis=0,
    )


def make_chart(
    audio: np.ndarray,
    sr: int,
    difficulty: str = "Normal",
    subdivisions: int = 2,
    bpm_override: float | None = None,
    offset_ms: float = 0.0,
    density: float = 0.52,
) -> dict[str, Any]:
    """Generate a draft three-lane chart from an audio waveform.

    The algorithm detects transient peaks, aligns near-grid hits to the
    estimated beat subdivision, retains only stronger off-grid events, applies
    difficulty spacing, and classifies each transient by its spectral flux.
    """
    if difficulty not in DIFFICULTY_MIN_GAP:
        raise ValueError(f"Unknown difficulty: {difficulty}")
    if subdivisions not in (1, 2, 4):
        raise ValueError("Subdivisions must be 1, 2, or 4.")
    if not 0.05 <= float(density) <= 1.0:
        raise ValueError("Onset sensitivity must be between 0.05 and 1.0.")
    if not np.isfinite(float(offset_ms)):
        raise ValueError("Timing offset must be a finite number.")

    y = np.asarray(audio, dtype=np.float32).reshape(-1)
    if y.size == 0 or sr <= 0:
        raise ValueError("Audio data is empty or the sample rate is invalid.")
    duration = float(y.size / sr)
    if duration < 2.0:
        raise ValueError("Please upload at least two seconds of audio.")

    _, percussive = librosa.effects.hpss(y)
    onset_env = librosa.onset.onset_strength(
        y=percussive, sr=sr, hop_length=HOP
    ).astype(np.float32)
    if onset_env.size < 4 or float(np.max(onset_env)) <= 1e-8:
        raise ValueError("No clear rhythmic onsets were found in this audio.")

    reference = max(float(np.percentile(onset_env, 98)), 1e-8)
    normalized = onset_env / reference
    peak_distance = max(1, int(round(0.085 * sr / HOP)))
    peak_frames = _local_peaks(normalized, peak_distance)
    peak_floor = float(density)
    strong_off_grid_floor = min(0.98, peak_floor + 0.18)

    bpm, phase = _tempo_and_phase(
        onset_env, sr, HOP, bpm_override
    )
    beat_seconds = 60.0 / bpm
    grid_step = beat_seconds / subdivisions
    grid = np.arange(max(0.0, phase), duration, grid_step, dtype=np.float64)
    frame_times = librosa.frames_to_time(
        np.arange(len(normalized)), sr=sr, hop_length=HOP
    )

    candidates: list[tuple[float, float, float | None]] = []
    for frame in peak_frames:
        strength = float(normalized[frame])
        if strength < peak_floor:
            continue
        onset_time = float(frame_times[frame])
        if onset_time < 0.08 or onset_time > duration - 0.04:
            continue

        grid_time: float | None = None
        if grid.size:
            nearest_grid = float(grid[int(np.argmin(np.abs(grid - onset_time)))])
            if abs(nearest_grid - onset_time) <= min(0.14, grid_step * 0.32):
                grid_time = nearest_grid
        if grid_time is not None or strength >= strong_off_grid_floor:
            candidates.append((onset_time, strength, grid_time))

    candidates.sort(key=lambda item: item[0])
    min_gap = DIFFICULTY_MIN_GAP[difficulty]
    selected: list[tuple[float, float, float | None]] = []
    for candidate in candidates:
        if not selected or candidate[0] - selected[-1][0] >= min_gap:
            selected.append(candidate)
        elif candidate[1] > selected[-1][1]:
            selected[-1] = candidate

    band_flux = _lane_flux(y, sr, HOP)
    notes = []
    previous_lane = -1
    offset_seconds = float(offset_ms) / 1000.0

    for index, (onset_time, strength, grid_time) in enumerate(selected):
        frame = min(
            band_flux.shape[1] - 1,
            max(0, int(round(onset_time * sr / HOP))),
        )
        energies = band_flux[:, frame].astype(np.float64)
        if float(np.max(energies)) <= 1e-12:
            lane_index = index % len(LANES)
        else:
            adjusted = energies.copy()
            if previous_lane >= 0:
                adjusted[previous_lane] *= 0.94
            lane_index = int(np.argmax(adjusted))
        previous_lane = lane_index

        chart_time = min(duration, max(0.0, onset_time + offset_seconds))
        notes.append({
            "time": round(chart_time, 4),
            "lane": LANES[lane_index],
            "lane_index": lane_index,
            "confidence": round(min(1.0, strength), 3),
            "beat": round(chart_time / beat_seconds, 3),
            "source_grid_time": (
                round(grid_time, 4) if grid_time is not None else None
            ),
        })

    return {
        "format": "rhythmgame-chart",
        "version": 2,
        "metadata": {
            "duration": round(duration, 3),
            "bpm": round(bpm, 2),
            "estimated_bpm": round(
                _tempo_and_phase(onset_env, sr, HOP, None)[0], 2
            ),
            "beat_phase": round(phase, 4),
            "offset_ms": float(offset_ms),
            "difficulty": difficulty,
            "subdivisions_per_beat": int(subdivisions),
            "lane_count": 3,
            "note_count": len(notes),
            "generator": "RhythmGame transient-grid v2",
        },
        "notes": notes,
    }
