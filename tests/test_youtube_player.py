import pytest

import ctypes

from youtube_player import PlaybackBridge, _load_user32_api, _player_html


def test_load_user32_api_uses_last_error_support(monkeypatch):
    calls = []
    sentinel = object()

    def fake_loader(name, *, use_last_error):
        calls.append((name, use_last_error))
        return sentinel

    monkeypatch.setattr(ctypes, "WinDLL", fake_loader, raising=False)

    assert _load_user32_api() is sentinel
    assert calls == [("user32", True)]


def test_bridge_sequences_playback_commands():
    bridge = PlaybackBridge()
    bridge.send("restart", 15.5)
    command = bridge.command_payload()
    assert command == {"sequence": 1, "action": "restart", "seek": 15.5}

    bridge.send("pause")
    command = bridge.command_payload()
    assert command["sequence"] == 2
    assert command["action"] == "pause"


def test_bridge_accepts_playback_clock_telemetry():
    bridge = PlaybackBridge(clock=lambda: 100.0)
    bridge.update({
        "time": 24.125,
        "state": 1,
        "title": "Example video",
        "error": None,
    })
    snapshot = bridge.snapshot()
    assert snapshot.time_seconds == 24.125
    assert snapshot.player_state == 1
    assert snapshot.video_title == "Example video"
    assert snapshot.error_code is None


def test_bridge_ignores_invalid_playback_positions():
    bridge = PlaybackBridge()
    bridge.update({"time": "not-a-time", "state": "bad"})
    snapshot = bridge.snapshot()
    assert snapshot.time_seconds == 0
    assert snapshot.player_state == -1


def test_bridge_interpolates_clock_and_freezes_after_missing_heartbeats():
    now = [100.0]
    bridge = PlaybackBridge(clock=lambda: now[0])
    bridge.update({
        "sample": 1,
        "time": 24.125,
        "state": 1,
        "rate": 1.0,
    })

    now[0] = 100.075
    assert bridge.snapshot().time_seconds == pytest.approx(24.2)
    assert bridge.snapshot().player_state == 1

    now[0] = 100.7
    snapshot = bridge.snapshot()
    assert snapshot.player_state == -1
    assert snapshot.time_seconds == pytest.approx(24.325)


def test_bridge_ignores_out_of_order_telemetry_but_accepts_restart():
    bridge = PlaybackBridge(clock=lambda: 50.0)
    bridge.update({"sample": 2, "time": 80.0, "state": 2})
    bridge.update({"sample": 1, "time": 20.0, "state": 2})
    assert bridge.snapshot().time_seconds == 80.0

    # A later sample is allowed to move backwards when the video is restarted.
    bridge.update({"sample": 3, "time": 0.0, "state": 1})
    assert bridge.snapshot().time_seconds == 0.0


def test_player_html_uses_iframe_api_and_start_point():
    html = _player_html("dQw4w9WgXcQ", 12.5)
    assert "https://www.youtube.com/iframe_api" in html
    assert "dQw4w9WgXcQ" in html
    assert "12.5" in html
    assert "player.getCurrentTime()" in html
    assert "player.getPlaybackRate()" in html
    assert "telemetrySequence++" in html
    assert "player.seekTo(START_SECONDS, true)" in html
