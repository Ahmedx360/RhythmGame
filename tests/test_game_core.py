import json
from pathlib import Path

import pytest

from game_core import ChartLoadError, find_chart_path, load_chart


def make_chart(path: Path, notes=None):
    payload = {
        "format": "rhythmgame-chart",
        "version": 2,
        "metadata": {"duration": 20.0, "bpm": 112.35, "difficulty": "Normal"},
        "notes": notes if notes is not None else [
            {"time": 1.0, "lane": "left", "lane_index": 0, "confidence": 0.8},
            {"time": 2.0, "lane": "middle", "lane_index": 1, "confidence": 0.9},
            {"time": 3.0, "lane": "right", "lane_index": 2, "confidence": 1.0},
        ],
    }
    path.write_text(json.dumps(payload), encoding="utf-8")


def test_finds_generator_chart_name_next_to_mp3(tmp_path):
    audio = tmp_path / "song.mp3"
    expected = tmp_path / "song.chart.json"
    audio.write_bytes(b"")
    make_chart(expected)
    assert find_chart_path(audio) == expected


def test_prefers_chart_json_when_both_candidates_exist(tmp_path):
    audio = tmp_path / "song.mp3"
    preferred = tmp_path / "song.chart.json"
    fallback = tmp_path / "song.json"
    audio.write_bytes(b"")
    make_chart(preferred)
    make_chart(fallback)
    assert find_chart_path(audio) == preferred


def test_falls_back_to_plain_same_basename_json(tmp_path):
    audio = tmp_path / "song.mp3"
    expected = tmp_path / "song.json"
    audio.write_bytes(b"")
    make_chart(expected)
    assert find_chart_path(audio) == expected


def test_explains_missing_chart(tmp_path):
    audio = tmp_path / "missing.mp3"
    audio.write_bytes(b"")
    with pytest.raises(FileNotFoundError, match="missing.chart.json"):
        find_chart_path(audio)


def test_loads_and_sorts_three_lane_chart(tmp_path):
    chart_path = tmp_path / "song.chart.json"
    make_chart(chart_path, notes=[
        {"time": 3.0, "lane": "right", "lane_index": 2},
        {"time": 1.0, "lane": "left", "lane_index": 0},
        {"time": 2.0, "lane": "middle", "lane_index": 1},
    ])
    chart = load_chart(chart_path)
    assert [note["time"] for note in chart["notes"]] == [1.0, 2.0, 3.0]
    assert [note["lane"] for note in chart["notes"]] == ["left", "middle", "right"]
    assert chart["metadata"]["bpm"] == 112.35
    assert chart["metadata"]["note_count"] == 3


def test_rejects_invalid_lane(tmp_path):
    chart_path = tmp_path / "bad.chart.json"
    make_chart(chart_path, notes=[{"time": 1.0, "lane": "up"}])
    with pytest.raises(ChartLoadError, match="lane"):
        load_chart(chart_path)


def test_rejects_non_finite_time(tmp_path):
    chart_path = tmp_path / "bad.chart.json"
    make_chart(chart_path, notes=[{"time": float("nan"), "lane": "left"}])
    with pytest.raises(ChartLoadError, match="invalid time"):
        load_chart(chart_path)
