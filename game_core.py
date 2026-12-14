from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

LANES = ("left", "middle", "right")
LANE_INDEX = {name: index for index, name in enumerate(LANES)}


HIT_WINDOW = 0.19
PERFECT_WINDOW = 0.075
GREAT_WINDOW = 0.135


class ChartLoadError(ValueError):
    """Raised when a chart file is missing or does not match the game format."""


def find_chart_path(audio_path: str | Path) -> Path:
    """Find the chart beside an MP3, preferring the generator's .chart.json name.

    For track.mp3 the primary expected chart is track.chart.json.
    track.json is accepted as a convenient fallback.
    """
    audio_file = Path(audio_path).expanduser()
    candidates = (
        audio_file.with_name(f"{audio_file.stem}.chart.json"),
        audio_file.with_suffix(".json"),
    )
    for candidate in candidates:
        if candidate.is_file():
            return candidate

    expected = " or ".join(f'"{path.name}"' for path in candidates)
    raise FileNotFoundError(
        f"No chart JSON was found beside {audio_file.name}. "
        f"Expected {expected} in the same folder."
    )


def load_chart(chart_path: str | Path) -> dict[str, Any]:
    """Load and normalize a versioned RhythmGame chart JSON file."""
    path = Path(chart_path)
    try:
        with path.open("r", encoding="utf-8-sig") as chart_file:
            data = json.load(chart_file)
    except json.JSONDecodeError as exc:
        raise ChartLoadError(f"The chart JSON is not valid: {exc}") from exc
    except OSError as exc:
        raise ChartLoadError(f"Could not read chart file: {exc}") from exc
    return parse_chart(data)


def parse_chart(data: Any) -> dict[str, Any]:
    """Validate and normalize chart data that is already in memory."""
    if not isinstance(data, dict):
        raise ChartLoadError("The chart must be a JSON object.")
    chart_format = data.get("format")
    if chart_format not in (None, "rhythmgame-chart"):
        raise ChartLoadError(f"Unsupported chart format: {chart_format}")
    raw_notes = data.get("notes")
    if not isinstance(raw_notes, list):
        raise ChartLoadError('The chart must contain a "notes" array.')
    if not raw_notes:
        raise ChartLoadError("The chart contains no notes.")

    notes: list[dict[str, Any]] = []
    for index, raw_note in enumerate(raw_notes):
        if not isinstance(raw_note, dict):
            raise ChartLoadError(f"Note {index + 1} is not an object.")

        try:
            note_time = float(raw_note["time"])
        except (KeyError, TypeError, ValueError) as exc:
            raise ChartLoadError(f"Note {index + 1} has no valid time.") from exc
        if not math.isfinite(note_time) or note_time < 0:
            raise ChartLoadError(f"Note {index + 1} has an invalid time.")

        lane_name = raw_note.get("lane")
        lane_index = raw_note.get("lane_index")
        if isinstance(lane_name, str) and lane_name in LANE_INDEX:
            lane_index = LANE_INDEX[lane_name]
        elif isinstance(lane_index, int) and 0 <= lane_index < len(LANES):
            lane_name = LANES[lane_index]
        else:
            raise ChartLoadError(
                f'Note {index + 1} must use lane "left", "middle", or "right".'
            )

        try:
            hold = float(raw_note.get("duration") or 0.0)
        except (TypeError, ValueError) as exc:
            raise ChartLoadError(f"Note {index + 1} has an invalid duration.") from exc
        if not math.isfinite(hold) or hold < 0:
            raise ChartLoadError(f"Note {index + 1} has an invalid duration.")

        notes.append({
            "time": note_time,
            "duration": hold,
            "lane": lane_name,
            "lane_index": lane_index,
            "confidence": float(raw_note.get("confidence", 1.0)),
        })

    notes.sort(key=lambda note: note["time"])
    metadata = data.get("metadata")
    if not isinstance(metadata, dict):
        metadata = {}
    try:
        duration = float(metadata.get("duration"))
    except (TypeError, ValueError):
        duration = notes[-1]["time"] + 3.0
    if not math.isfinite(duration) or duration <= 0:
        duration = notes[-1]["time"] + 3.0
    last_end = max(note["time"] + note["duration"] for note in notes)
    duration = max(duration, notes[-1]["time"] + 0.25, last_end)

    return {
        "format": "rhythmgame-chart",
        "version": data.get("version", 1),
        "metadata": {
            **metadata,
            "duration": duration,
            "bpm": metadata.get("bpm"),
            "difficulty": metadata.get("difficulty", "Unknown"),
            "note_count": len(notes),
        },
        "notes": notes,
    }


def find_hit(
    notes: list[dict[str, Any]], judged: list[bool], lane: int, song_time: float
) -> int | None:
    """Return the note a key press belongs to, or None for a stray press.

    The earliest waiting note wins, so a slightly late press on a fast repeat
    is not handed to the following note. ``notes`` must be sorted by time.
    """
    for index, note in enumerate(notes):
        if note["time"] > song_time + HIT_WINDOW:
            break
        if (
            not judged[index]
            and note["lane_index"] == lane
            and note["time"] >= song_time - HIT_WINDOW
        ):
            return index
    return None


def rate_hit(error_seconds: float) -> tuple[str, int]:
    """Return the judgement name and points for a timing error."""
    error = abs(error_seconds)
    if error <= PERFECT_WINDOW:
        return "PERFECT", 1000
    if error <= GREAT_WINDOW:
        return "GREAT", 700
    return "GOOD", 400


def chord_lanes(notes: list[dict[str, Any]]) -> dict[float, list[int]]:
    """Map each time shared by two or more notes to the lanes it uses."""
    lanes: dict[float, list[int]] = {}
    for note in notes:
        lanes.setdefault(note["time"], []).append(note["lane_index"])
    return {time: sorted(used) for time, used in lanes.items() if len(used) > 1}
