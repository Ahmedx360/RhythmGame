import uuid

import pytest

from matchmaking.server import clean_name, clean_result, normalise_song, valid_player_id
from matchmaking.store import StoreError


def test_player_id_is_normalized_as_uuid():
    value = "A89D6AD0-A24E-4FC4-8DA8-D1F5EFC7B38C"
    assert valid_player_id(value) == value.lower()


def test_invalid_player_identity_is_rejected():
    with pytest.raises(StoreError):
        valid_player_id("not-a-uuid")


def test_player_name_is_trimmed_and_limited():
    assert clean_name("  Player   One  ") == "Player One"
    assert len(clean_name("abcdefghijklmnopqrstuv")) == 16
    assert clean_name("   ") == "PLAYER"


def test_youtube_song_payload_is_sanitized():
    song = normalise_song({
        "key": "youtube:abcdefghijk",
        "title": " Test Song ",
        "kind": "youtube",
        "video_id": "abcdefghijk",
        "url": "https://youtu.be/abcdefghijk",
        "start_seconds": 12.5,
        "unexpected": "ignored",
    })
    assert song == {
        "key": "youtube:abcdefghijk",
        "title": "Test Song",
        "kind": "youtube",
        "video_id": "abcdefghijk",
        "url": "https://youtu.be/abcdefghijk",
        "start_seconds": 12.5,
    }


def test_invalid_song_or_video_id_is_rejected():
    with pytest.raises(StoreError):
        normalise_song({"key": "", "title": "Bad", "kind": "local"})
    with pytest.raises(StoreError):
        normalise_song({
            "key": "youtube:bad",
            "title": "Bad",
            "kind": "youtube",
            "video_id": "too-short",
        })


def test_scores_are_clamped_and_grade_is_normalized():
    result = clean_result({
        "score": -5,
        "accuracy": 150,
        "max_combo": "20",
        "hits": "11",
        "misses": None,
        "grade": "z",
    })
    assert result == {
        "score": 0,
        "accuracy": 100.0,
        "max_combo": 20,
        "hits": 11,
        "misses": 0,
        "grade": "D",
    }
