"""Song-structure pass, tempo octave fix, phrase chords and fill shapes."""

from types import SimpleNamespace

import numpy as np
import pytest

from chart_generator import (
    LEVELS, MOTIFS, Candidate, _add_chords, _shape_streams, make_chart,
)
from rhythm_analysis import analyze, double_time, estimate_tempo, refine_beats
from song_structure import analyze_structure, find_fills

RATE = 22050


def _hit(audio, time, frequency, amplitude=0.8, length=0.06):
    n = int(length * RATE)
    t = np.arange(n) / RATE
    burst = amplitude * np.sin(2 * np.pi * frequency * t) * np.hanning(n)
    start = int(time * RATE)
    audio[start:start + n] += burst[:max(0, len(audio) - start)]


def _envelope(bpm, weights, seconds=30.0):
    """Fake onset envelope with bumps at the given fractions of each beat."""
    fps = 86.13
    times = np.arange(int(seconds * fps)) / fps
    onset = np.zeros_like(times)
    beat = 60.0 / bpm
    for k in range(int(seconds / beat)):
        for fraction, weight in weights.items():
            onset += weight * np.exp(-0.5 * ((times - (0.3 + (k + fraction) * beat)) / 0.012) ** 2)
    return SimpleNamespace(onset=onset, times=times)


def _note(time, bar=0, slot=0, strength=1.0, lane=0, pitch=8.0):
    return Candidate(time=time, grid_time=time, beat=time * 2, bar=bar, slot=slot,
                     strength=strength, bands=np.ones(3), pitch=pitch, lane=lane)


def _loud_quiet_loud(bpm=120.0):
    """Eight quiet bars between two loud, busy parts (24 bars in all)."""
    beat = 60.0 / bpm
    audio = np.zeros(int(RATE * (24 * 4 * beat + 3)), dtype=np.float32)
    for bar in range(24):
        quiet = 8 <= bar < 16
        for step in range(8):
            if quiet and step % 4:
                continue
            _hit(audio, 0.5 + bar * 4 * beat + step * beat / 2,
                 80.0 if step % 2 == 0 else 1800.0, 0.2 if quiet else 0.9)
    return audio


def test_a_pure_fast_stream_is_read_as_double_time():
    # Even eighths at 220 BPM look like sixteenths at 110: energy on the sixteenth
    # grid and none on the eighth grid or the beat.
    assert double_time(_envelope(110.0, {0.0: 1.0, 0.25: 1.0, 0.5: 1.0, 0.75: 1.0}), 110.0)


def test_ordinary_grooves_are_not_doubled():
    assert not double_time(_envelope(120.0, {0.0: 1.0, 0.25: 0.3, 0.5: 0.7, 0.75: 0.3}), 120.0)
    assert not double_time(_envelope(110.0, {0.0: 1.0, 0.5: 0.8}), 110.0)
    assert not double_time(_envelope(80.0, {0.0: 1.0, 0.25: 1.0, 0.5: 1.0, 0.75: 1.0}), 80.0)


def test_tempo_of_a_regular_beat_is_unchanged():
    audio = np.zeros(int(RATE * 20), dtype=np.float32)
    for k, time in enumerate(np.arange(0.4, 19.5, 0.5)):
        _hit(audio, time, 90.0 if k % 2 == 0 else 1500.0)
    assert estimate_tempo(analyze(audio, RATE), None)[0] == pytest.approx(120.0, abs=1.0)


def test_tempo_override_accepts_fast_songs():
    audio = np.zeros(int(RATE * 8), dtype=np.float32)
    for time in np.arange(0.4, 7.5, 0.5):
        _hit(audio, time, 120.0)
    assert estimate_tempo(analyze(audio, RATE), 225.0)[0] == 225.0


def test_refine_beats_removes_a_constant_offset_but_never_more_than_the_limit():
    beats = np.arange(0.0, 30.0, 0.5)
    hits = beats[2:-2] + 0.02                       # drums sit 20 ms after the grid
    refined = refine_beats(beats, hits)
    assert np.median(refined[4:-4] - beats[4:-4]) == pytest.approx(0.02, abs=0.004)
    far = refine_beats(beats, beats[2:-2] + 0.05)   # 50 ms: beyond the 35 ms limit
    assert np.max(np.abs(far - beats)) <= 0.035 + 1e-9


def test_structure_finds_the_quiet_middle():
    features = analyze(_loud_quiet_loud(), RATE)
    structure = analyze_structure(features, 0.5 + np.arange(0, 100) * 0.5, 0)
    inside = structure.intensity[10:14]
    outside = np.concatenate([structure.intensity[2:6], structure.intensity[18:22]])
    assert inside.mean() < outside.mean() - 0.5
    assert structure.rate[10:14].mean() < structure.rate[2:6].mean()


def test_busy_parts_get_more_notes_than_quiet_ones():
    chart = make_chart(_loud_quiet_loud(), RATE, difficulty="Hard", bpm_override=120)
    bar = 2.0
    times = np.array([n["time"] for n in chart["notes"]])
    quiet = np.sum((times >= 0.5 + 8 * bar) & (times < 0.5 + 16 * bar))
    loud = len(times) - quiet
    assert loud > 3 * quiet
    assert chart["metadata"]["sections"]


def test_fills_are_bars_with_a_burst_at_a_phrase_end():
    features = analyze(_loud_quiet_loud(), RATE)
    structure = analyze_structure(features, 0.5 + np.arange(0, 100) * 0.5, 0)
    counts = {bar: 8 for bar in range(structure.first_bar, structure.first_bar + 24)}
    burst = structure.sections[0].first_bar + 3
    counts[burst] = 20
    assert burst in find_fills(structure, counts)


def test_chords_open_and_close_phrases():
    level = LEVELS["Hard"]
    times = list(np.arange(0.0, 2.0, 0.25)) + list(np.arange(3.0, 5.0, 0.25))
    notes = [_note(t, bar=int(t // 2), slot=0) for t in times]
    for i, note in enumerate(notes):
        note.lane = i % 3
    preference = np.full((len(notes), 3), 1 / 3)
    result = _add_chords(notes, preference, SimpleNamespace(**{**level.__dict__, "chords_per_bar": 0.34}))
    chord_times = {round(n.time, 2) for n in result if n.chord}
    assert chord_times
    assert chord_times <= {1.75, 3.0}   # last note before the rest, first note after it


def test_hard_rolls_repeat_one_lane_and_easy_shapes_never_do():
    def run(rolls):
        notes = [_note(1.0 + 0.12 * k, bar=0, lane=k % 3) for k in range(8)]
        _shape_streams(notes, {0}, rolls=rolls)
        return [n.lane for n in notes]
    assert any(a == b == c == d for a, b, c, d in zip(*(run(True)[i:] for i in range(4))))
    lanes = run(False)
    assert all(a != b for a, b in zip(lanes, lanes[1:]))


def test_motifs_never_repeat_a_lane_inside_the_run():
    for motif in MOTIFS:
        assert all(a != b for a, b in zip(motif, motif[1:])), motif
    assert (2, 0, 1, 0) in MOTIFS and (0, 2, 1, 0) in MOTIFS


def test_charts_keep_their_chord_and_lane_rules():
    audio = _loud_quiet_loud()
    easy = make_chart(audio, RATE, difficulty="Easy", bpm_override=120)["notes"]
    hard = make_chart(audio, RATE, difficulty="Hard", bpm_override=120)["notes"]
    assert not any(n["chord"] for n in easy)
    assert any(n["chord"] for n in hard)
    by_time = {}
    for n in hard:
        by_time.setdefault(n["time"], []).append(n["lane_index"])
    assert all(len(set(lanes)) == len(lanes) for lanes in by_time.values())
