import numpy as np
import pytest

from rhythm_analysis import Features, analyze, analyze_stem

from chart_generator import (
    LANES, Candidate, LEVELS, _add_chords, _best_path, _grid_fractions,
    _lane_preferences, _pattern_preferences, _select, make_chart,
)


def test_demucs_stem_features_are_finite_and_aligned():
    evidence = analyze_stem(_rhythmic_audio(duration=3.0), 22050, "guitar")
    assert evidence.onset.ndim == 1
    assert evidence.bands.shape == (3, len(evidence.times))
    assert len(evidence.onset) == len(evidence.times)
    assert np.isfinite(evidence.onset).all()
    assert np.isfinite(evidence.bands).all()


def test_demucs_semantic_roles_map_bass_guitar_and_drums_to_distinct_lanes():
    notes = [_pattern_note(i, 0.5) for i in range(3)]
    notes[0].stem_roles = np.array([1.0, 0.02, 0.02], dtype=np.float32)
    notes[1].stem_roles = np.array([0.02, 1.0, 0.02], dtype=np.float32)
    notes[2].stem_roles = np.array([0.02, 0.02, 1.0], dtype=np.float32)
    preference = _lane_preferences(notes)
    assert np.argmax(preference, axis=1).tolist() == [0, 1, 2]


def test_hard_and_very_hard_have_separate_note_rate_targets():
    assert LEVELS["Hard"].notes_per_second == pytest.approx(5.0)
    assert LEVELS["Very Hard"].notes_per_second == pytest.approx(6.2)
    assert LEVELS["Hard"].min_gap == LEVELS["Very Hard"].min_gap
    assert LEVELS["Hard"].steps_per_beat == LEVELS["Very Hard"].steps_per_beat == 4



def _rhythmic_audio(sample_rate: int = 22050, duration: float = 8.0) -> np.ndarray:
    """Build short pitched transients on a steady half-second pulse."""
    audio = np.zeros(int(sample_rate * duration), dtype=np.float32)
    pulse_length = int(0.09 * sample_rate)
    t = np.arange(pulse_length, dtype=np.float32) / sample_rate
    window = np.hanning(pulse_length).astype(np.float32)
    for beat_index, start_time in enumerate(np.arange(0.5, duration - 0.2, 0.5)):
        start = int(start_time * sample_rate)
        frequency = (90.0, 440.0, 3600.0)[beat_index % 3]
        pulse = 0.9 * np.sin(2 * np.pi * frequency * t) * window
        audio[start:start + pulse_length] += pulse
    return audio


def _pattern_note(index: int, pitch: float, band: int = 1) -> Candidate:
    bands = np.full(3, 0.05, dtype=np.float32)
    bands[band] = 1.0
    return Candidate(
        time=index * 0.12,
        grid_time=index * 0.12,
        beat=index * 0.24,
        bar=0,
        slot=index * 6,
        strength=1.0,
        bands=bands,
        pitch=pitch,
    )


def test_swung_hard_grid_contains_sixteenths_and_triplets():
    fractions = _grid_fractions(4, True)
    assert 0.25 in fractions and 0.5 in fractions
    assert 1.0 / 3.0 in fractions and 2.0 / 3.0 in fractions


def test_rising_melody_gets_a_staircase_lane_shape_even_with_midrange_bias():
    notes = [_pattern_note(i, 0.40 + i * 0.12) for i in range(4)]
    # Acoustic lane preference strongly favors center, but phrase direction
    # should still produce a readable rising/falling contour.
    preference = np.tile([0.01, 0.98, 0.01], (4, 1))
    shaped = _pattern_preferences(notes, preference, LEVELS["Hard"])
    assert np.argmax(shaped, axis=1).tolist() == [0, 1, 2, 1]


def test_very_hard_keeps_hard_phrase_timing_rules():
    notes = [_pattern_note(i, 0.5, band=1) for i in range(4)]
    for i, note in enumerate(notes):
        note.time = i * 0.40
    preference = np.tile([0.80, 0.10, 0.10], (4, 1))

    hard = _pattern_preferences(notes, preference, LEVELS["Hard"])
    very_hard = _pattern_preferences(notes, preference, LEVELS["Very Hard"])
    normal = _pattern_preferences(notes, preference, LEVELS["Normal"])

    assert np.argmax(hard, axis=1).tolist() == [0, 0, 0, 0]
    assert np.argmax(very_hard, axis=1).tolist() == [0, 0, 0, 0]
    assert np.argmax(normal, axis=1).tolist() == [1, 1, 1, 1]


def test_alternating_melody_gets_an_edge_trill_shape():
    notes = [_pattern_note(i, pitch) for i, pitch in enumerate([0.4, 0.7, 0.4, 0.7])]
    shaped = _pattern_preferences(notes, np.full((4, 3), 1.0 / 3.0), LEVELS["Hard"])
    assert np.argmax(shaped, axis=1).tolist() == [0, 2, 0, 2]


def test_alternating_instrument_bands_get_a_response_pattern():
    notes = [_pattern_note(i, 0.5, role) for i, role in enumerate([0, 2, 0, 2])]
    shaped = _pattern_preferences(notes, np.full((4, 3), 1.0 / 3.0), LEVELS["Hard"])
    assert np.argmax(shaped, axis=1).tolist() == [0, 2, 0, 2]




def test_alternating_low_mid_instrument_roles_use_their_actual_lanes():
    notes = [_pattern_note(i, 0.5, role) for i, role in enumerate([0, 1, 0, 1])]
    shaped = _pattern_preferences(
        notes, np.full((4, 3), 1.0 / 3.0), LEVELS["Hard"]
    )
    assert np.argmax(shaped, axis=1).tolist() == [0, 1, 0, 1]


def test_weak_sixteenth_between_eighths_is_rejected_but_strong_one_survives():
    sr = 22050
    times = np.arange(0, 2.0, 256 / sr)
    frames = len(times)
    features = Features(
        sr=sr,
        duration=2.0,
        times=times,
        onset=np.ones(frames, dtype=np.float32),
        bands=np.ones((3, frames), dtype=np.float32),
        rms=np.ones(frames, dtype=np.float32),
        chroma=np.ones((12, frames), dtype=np.float32),
        pitch=np.ones(frames, dtype=np.float32),
        spectrum=np.ones((279, frames), dtype=np.float32),
        tone_level=1.0,
    )

    weak = _pattern_note(0, 0.5)
    weak.time, weak.grid_time, weak.slot, weak.strength = 0.25, 0.25, 3, 0.207
    strong = _pattern_note(0, 0.5)
    strong.time, strong.grid_time, strong.slot, strong.strength = 0.25, 0.25, 3, 0.60

    assert _select(features, [weak], {0: 0}, LEVELS["Hard"], 1.0) == []
    selected = _select(features, [strong], {0: 0}, LEVELS["Hard"], 1.0)
    assert len(selected) == 1 and selected[0] is strong


def test_harmonic_percussive_features_are_exposed_and_finite():
    features = analyze(_rhythmic_audio(duration=3.0), 22050)
    assert features.percussive_onset is not None
    assert features.harmonic_onset is not None
    assert features.percussive_bands.shape == (3, len(features.times))
    assert features.harmonic_bands.shape == (3, len(features.times))
    assert np.isfinite(features.percussive_onset).all()
    assert np.isfinite(features.harmonic_onset).all()


def test_long_stable_guitar_or_drum_roll_keeps_a_lane_stream():
    notes = [_pattern_note(i, 0.50 + (i % 2) * 0.01, band=2) for i in range(8)]
    shaped = _pattern_preferences(
        notes, np.full((8, 3), 1.0 / 3.0), LEVELS["Hard"]
    )
    assert np.argmax(shaped, axis=1).tolist() == [2] * 8


def test_percussive_roles_have_priority_when_mapping_lanes():
    notes = [_pattern_note(0, 0.5), _pattern_note(1, 0.5)]
    notes[0].bands = np.ones(3, dtype=np.float32)
    notes[1].bands = np.ones(3, dtype=np.float32)
    notes[0].harmonic_bands = np.ones(3, dtype=np.float32)
    notes[1].harmonic_bands = np.ones(3, dtype=np.float32)
    notes[0].percussive_bands = np.array([1.0, 0.05, 0.05], dtype=np.float32)
    notes[1].percussive_bands = np.array([0.05, 0.05, 1.0], dtype=np.float32)

    preference = _lane_preferences(notes)
    assert np.argmax(preference, axis=1).tolist() == [0, 2]


def test_repeated_three_note_arpeggio_cycles_across_all_three_lanes():
    pitches = [0.2, 0.4, 0.6, 0.2, 0.4, 0.6]
    notes = [_pattern_note(i, pitch) for i, pitch in enumerate(pitches)]
    for i, note in enumerate(notes):
        note.chroma = np.eye(12, dtype=np.float32)[i % 3]

    shaped = _pattern_preferences(
        notes, np.full((6, 3), 1.0 / 3.0), LEVELS["Hard"]
    )
    assert np.argmax(shaped, axis=1).tolist() == [0, 1, 2, 0, 1, 2]


def test_full_lane_chord_requires_three_band_evidence():
    note = _pattern_note(0, 0.5, band=1)
    note.time = 0.0
    note.slot = 0
    note.strength = 1.0
    note.lane = 1
    note.bands = np.array([1.0, 1.0, 1.0], dtype=np.float32)
    default_result = _add_chords(
        [note], np.full((1, 3), 1.0 / 3.0), LEVELS["Hard"]
    )
    assert len(default_result) == 2
    assert {entry.lane for entry in default_result} == {0, 1}
    assert all(entry.chord for entry in default_result)

    # _add_chords marks the input candidate as part of a chord; use a fresh
    # candidate for the independent three-finger-mode check.
    three_finger_note = Candidate(**{**note.__dict__, "chord": False})
    three_finger_result = _add_chords(
        [three_finger_note], np.full((1, 3), 1.0 / 3.0), LEVELS["Hard"],
        allow_three_note_chords=True,
    )
    assert len(three_finger_result) == 3
    assert {entry.lane for entry in three_finger_result} == {0, 1, 2}


def test_rejects_audio_shorter_than_two_seconds():
    with pytest.raises(ValueError, match="two seconds"):
        make_chart(np.zeros(1000, dtype=np.float32), 22050)


def test_rejects_invalid_bpm_override():
    with pytest.raises(ValueError, match="BPM"):
        make_chart(_rhythmic_audio(), 22050, bpm_override=300)


def test_generates_versioned_three_lane_chart():
    chart = make_chart(
        _rhythmic_audio(),
        22050,
        difficulty="Hard",
        subdivisions=2,
        bpm_override=120,
        density=0.2,
    )

    assert chart["format"] == "rhythmgame-chart"
    assert chart["version"] == 3
    assert chart["metadata"]["bpm"] == 120.0
    assert chart["metadata"]["lane_count"] == 3
    assert chart["metadata"]["analysis_passes"] == 3
    assert chart["metadata"]["harmonic_percussive_separation"] is True
    assert "multi-resolution SuperFlux" in chart["metadata"]["onset_method"]
    assert chart["metadata"]["note_count"] == len(chart["notes"])
    assert chart["notes"]
    assert all(note["lane"] in LANES for note in chart["notes"])
    assert all(0 <= note["lane_index"] < 3 for note in chart["notes"])
    assert all(0 <= note["time"] <= chart["metadata"]["duration"] for note in chart["notes"])
    assert [note["time"] for note in chart["notes"]] == sorted(
        note["time"] for note in chart["notes"]
    )


def test_neural_beat_and_downbeat_times_can_anchor_the_chart():
    audio = _drum_loop(120, bars=8)
    beat_times = np.arange(0.5, 16.0, 0.5, dtype=np.float64)
    downbeat_times = beat_times[::4]
    chart = make_chart(
        audio, 22050, difficulty="Normal", chords=False,
        beat_times=beat_times, downbeat_times=downbeat_times,
        analysis_backends={
            "beat_tracker": "Beat This! (test)",
            "source_separation": "Demucs 6S (test)",
            "device": "CPU", "status": "test input",
        },
    )
    assert chart["metadata"]["bpm"] == pytest.approx(120.0, abs=0.1)
    assert chart["metadata"]["beat_tracker"] == "Beat This! (test)"
    assert chart["metadata"]["source_separation"] == "Demucs 6S (test)"


def test_very_hard_is_an_available_generator_difficulty():
    chart = make_chart(_rhythmic_audio(duration=4.0), 22050, difficulty="Very Hard")
    assert chart["metadata"]["difficulty"] == "Very Hard"
    assert chart["metadata"]["note_count"] == len(chart["notes"])


def test_rejects_unsupported_subdivision():
    with pytest.raises(ValueError, match="Subdivisions"):
        make_chart(_rhythmic_audio(), 22050, subdivisions=3)


def _drum_loop(bpm: float, bars: int = 16, sample_rate: int = 22050) -> np.ndarray:
    """Kick on 1 and 3, snare-like noise on 2 and 4, hats on every eighth."""
    random = np.random.default_rng(0)
    beat = 60.0 / bpm
    audio = np.zeros(int(sample_rate * (bars * 4 * beat + 2)), dtype=np.float32)

    def add(time: float, wave: np.ndarray) -> None:
        start = int(time * sample_rate)
        audio[start:start + len(wave)] += wave.astype(np.float32)

    t = np.arange(int(0.15 * sample_rate)) / sample_rate
    kick = np.sin(2 * np.pi * 60 * t) * np.exp(-t / 0.05)
    snare = 0.6 * random.standard_normal(len(t)) * np.exp(-t / 0.035)
    hat = 0.2 * np.diff(random.standard_normal(len(t) // 3 + 1)) * np.exp(-t[:len(t) // 3] / 0.012)
    for index in range(bars * 4):
        add(0.5 + index * beat, kick if index % 2 == 0 else snare)
        add(0.5 + index * beat, hat)
        add(0.5 + (index + 0.5) * beat, hat)
    return audio


@pytest.mark.parametrize("bpm", [93.6, 127.3])
def test_grid_stays_locked_to_the_music(bpm):
    chart = make_chart(_drum_loop(bpm, bars=32), 22050, difficulty="Hard")
    eighth = 30.0 / bpm
    errors = [
        abs((note["time"] - 0.5) - round((note["time"] - 0.5) / eighth) * eighth)
        for note in chart["notes"]
    ]
    assert chart["metadata"]["bpm"] == pytest.approx(bpm, abs=0.2)
    worst = max(chart["notes"], key=lambda note: abs(
        (note["time"] - 0.5)
        - round((note["time"] - 0.5) / eighth) * eighth
    ))
    assert max(errors) < 0.03, f"worst off-grid note: {worst}"


def test_difficulties_are_clearly_different():
    audio = _drum_loop(120)
    counts = {
        level: make_chart(audio, 22050, difficulty=level, chords=False)["metadata"]["note_count"]
        for level in ("Easy", "Normal", "Hard", "Very Hard")
    }
    assert counts["Easy"] < 0.8 * counts["Normal"]
    # The hard chart cannot exceed the number of real candidate attacks;
    # require a meaningful gap without demanding artificial extra notes.
    assert counts["Normal"] < 0.9 * counts["Hard"]


def test_uses_all_lanes_without_forcing_artificial_lane_changes():
    notes = make_chart(_drum_loop(120), 22050, difficulty="Hard", chords=False)["notes"]
    for lane in LANES:
        # Preserve natural instrument streams; every lane must be represented
        # without forcing perfectly even lane shares.
        assert sum(note["lane"] == lane for note in notes) >= 0.12 * len(notes)
    assert all(note["lane"] in LANES for note in notes)
    assert all(note["lane_index"] in range(3) for note in notes)


def test_stable_instrument_phrase_becomes_a_same_lane_stream():
    notes = [_pattern_note(i, 0.50 + (i % 2) * 0.015, band=1) for i in range(4)]
    shaped = _pattern_preferences(notes, np.full((4, 3), 1.0 / 3.0), LEVELS["Hard"])
    assert np.argmax(shaped, axis=1).tolist() == [1, 1, 1, 1]


def test_dynamic_programming_preserves_evidence_backed_jacks():
    preference = np.tile([0.05, 0.90, 0.05], (5, 1))
    lanes = _best_path(
        np.arange(5, dtype=float) * 0.15,
        preference,
        LEVELS["Hard"],
        np.zeros(3),
    )
    assert lanes == [1, 1, 1, 1, 1]


def test_layered_offbeat_attack_can_become_a_chord():
    notes = [_pattern_note(i, 0.5, band=i % 3) for i in range(4)]
    notes[0].slot = 6
    notes[0].time = 0.12
    notes[0].bands = np.array([1.0, 0.05, 0.9], dtype=np.float32)
    for i in range(1, 4):
        notes[i].time = 0.62 * i
        notes[i].slot = 12 * i + 6
    preference = np.tile([0.55, 0.10, 0.35], (4, 1))
    result = _add_chords(notes, preference, LEVELS["Hard"])
    chord_notes = [note for note in result if note.time == notes[0].time]
    assert len(chord_notes) == 2
    assert len({note.lane for note in chord_notes}) == 2


def test_single_band_offbeat_is_not_promoted_to_a_chord():
    notes = [_pattern_note(i, 0.5, band=1) for i in range(4)]
    notes[0].slot = 6
    for i, note in enumerate(notes):
        note.time = 0.12 + 0.62 * i
        note.slot = 6 + 12 * i
        note.bands = np.array([0.02, 1.0, 0.02], dtype=np.float32)
    preference = np.tile([0.05, 0.90, 0.05], (4, 1))
    result = _add_chords(notes, preference, LEVELS["Hard"])
    assert not any(note.chord for note in result)


def test_chords_use_distinct_lanes_and_are_optional():
    audio = _drum_loop(120)
    notes = make_chart(audio, 22050, difficulty="Hard")["notes"]
    chords = [note for note in notes if note["chord"]]
    assert chords
    for time in {note["time"] for note in chords}:
        lanes = [note["lane"] for note in chords if note["time"] == time]
        assert len(lanes) == len(set(lanes)) == 2

    three_finger_notes = make_chart(
        audio, 22050, difficulty="Hard", allow_three_note_chords=True
    )["notes"]
    three_finger_chords = [note for note in three_finger_notes if note["chord"]]
    assert any(
        len([note for note in three_finger_chords if note["time"] == time]) == 3
        for time in {note["time"] for note in three_finger_chords}
    )
    plain = make_chart(audio, 22050, difficulty="Hard", chords=False)["notes"]
    assert not any(note["chord"] for note in plain)


def test_silent_section_gets_no_notes():
    audio = _drum_loop(120, bars=24)
    audio[22050 * 16:22050 * 32] = 0
    notes = make_chart(audio, 22050)["notes"]
    assert not any(16.1 < note["time"] < 31.9 for note in notes)


def test_rejects_a_sustained_tone():
    tone = 0.3 * np.sin(2 * np.pi * 220 * np.arange(22050 * 6) / 22050)
    with pytest.raises(ValueError, match="onsets"):
        make_chart(tone.astype(np.float32), 22050)
