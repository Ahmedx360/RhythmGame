import numpy as np
import pytest

from chart_generator import LANES, make_chart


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
    assert chart["version"] == 2
    assert chart["metadata"]["bpm"] == 120.0
    assert chart["metadata"]["lane_count"] == 3
    assert chart["metadata"]["note_count"] == len(chart["notes"])
    assert chart["notes"]
    assert all(note["lane"] in LANES for note in chart["notes"])
    assert all(0 <= note["lane_index"] < 3 for note in chart["notes"])
    assert all(0 <= note["time"] <= chart["metadata"]["duration"] for note in chart["notes"])
    assert [note["time"] for note in chart["notes"]] == sorted(
        note["time"] for note in chart["notes"]
    )


def test_rejects_unsupported_subdivision():
    with pytest.raises(ValueError, match="Subdivisions"):
        make_chart(_rhythmic_audio(), 22050, subdivisions=3)
