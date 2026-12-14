from youtube_player import PlaybackBridge, _player_html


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
    bridge = PlaybackBridge()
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


def test_player_html_uses_iframe_api_and_start_point():
    html = _player_html("dQw4w9WgXcQ", 12.5)
    assert "https://www.youtube.com/iframe_api" in html
    assert "dQw4w9WgXcQ" in html
    assert "12.5" in html
    assert "player.getCurrentTime()" in html
    assert "player.seekTo(START_SECONDS, true)" in html
