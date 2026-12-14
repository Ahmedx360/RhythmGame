from pathlib import Path

import pytest

from youtube_playlist import (
    PlaylistConfigError,
    find_chart_for_title,
    load_playlist,
    parse_playlist_text,
    safe_chart_stem,
    youtube_video_id,
)


def test_extracts_watch_and_short_links():
    assert youtube_video_id("https://www.youtube.com/watch?v=dQw4w9WgXcQ") == "dQw4w9WgXcQ"
    assert youtube_video_id("https://youtu.be/9bZkp7q19f0?t=42") == "9bZkp7q19f0"
    assert youtube_video_id("https://youtube.com/shorts/aqz-KE-bpKQ") == "aqz-KE-bpKQ"


def test_rejects_non_youtube_links():
    with pytest.raises(ValueError, match="Only youtube.com"):
        youtube_video_id("https://example.com/watch?v=dQw4w9WgXcQ")


def test_parses_one_link_per_line_and_removes_duplicate_ids():
    entries = parse_playlist_text(
        "# playlist\n"
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ\n"
        "https://youtu.be/dQw4w9WgXcQ\n"
    )
    assert len(entries) == 1
    assert entries[0].video_id == "dQw4w9WgXcQ"
    assert entries[0].start_seconds == 0


def test_parses_optional_title_and_video_start():
    entries = parse_playlist_text(
        "My Exact Video Title | https://youtu.be/9bZkp7q19f0 | 18.75\n"
    )
    assert entries[0].title_override == "My Exact Video Title"
    assert entries[0].display_title == "My Exact Video Title"
    assert entries[0].start_seconds == pytest.approx(18.75)


def test_parses_video_url_with_start_time_only():
    entries = parse_playlist_text(
        "https://youtu.be/9bZkp7q19f0 | 8.5\n"
    )
    assert entries[0].start_seconds == pytest.approx(8.5)
    assert entries[0].title_override is None


def test_rejects_invalid_start_time():
    with pytest.raises(PlaylistConfigError, match="Line 1"):
        parse_playlist_text("Song | https://youtu.be/9bZkp7q19f0 | -3\n")


def test_missing_playlist_is_an_empty_library(tmp_path: Path):
    assert load_playlist(tmp_path / "missing.txt") == []


def test_filename_sanitizing_removes_windows_reserved_characters():
    assert safe_chart_stem('A/B: "Song"?') == "AB Song"
    assert safe_chart_stem("  ") == "YouTube video"


def test_chart_lookup_prefers_generator_filename_then_plain_json(tmp_path: Path):
    preferred = tmp_path / "Video Title.chart.json"
    fallback = tmp_path / "Other Title.json"
    preferred.write_text("{}", encoding="utf-8")
    fallback.write_text("{}", encoding="utf-8")
    assert find_chart_for_title(tmp_path, "Video Title") == preferred
    assert find_chart_for_title(tmp_path, "Other Title") == fallback


def test_chart_lookup_explains_expected_names(tmp_path: Path):
    with pytest.raises(FileNotFoundError, match="Title.chart.json"):
        find_chart_for_title(tmp_path, "Title")
