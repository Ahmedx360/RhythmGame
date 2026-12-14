import pytest

import ctypes

from youtube_player import (
    PlaybackBridge, _PlaylistServer, _RequestHandler, _load_user32_api,
    _player_html, _wait_for_local_server,
)


def test_local_server_health_check_waits_for_listening_server():
    import threading
    from urllib.request import urlopen

    server = _PlaylistServer(("127.0.0.1", 0), _RequestHandler)
    server.bridge = PlaybackBridge()
    server.video_id = "dQw4w9WgXcQ"
    server.start_seconds = 2.5
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        player_url = _wait_for_local_server(server.server_address[1], timeout=1.0)
        with urlopen(player_url, timeout=1.0) as response:
            page = response.read().decode("utf-8")
        assert response.status == 200
        assert "dQw4w9WgXcQ" in page
        assert "2.5" in page
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=1.0)


def test_local_server_health_check_reports_unreachable_port():
    import socket

    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]

    with pytest.raises(RuntimeError, match="could not start its local YouTube server"):
        _wait_for_local_server(port, timeout=0.15)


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
    assert "autoplay: 1" in html
    assert "player.playVideo()" in html



def test_resize_skips_unchanged_native_window_geometry():
    from youtube_player import YouTubePlayer

    class FakeView:
        def __init__(self):
            self.resize_calls = []

        def resize(self, width, height):
            self.resize_calls.append((width, height))

    player = object.__new__(YouTubePlayer)
    player._view = FakeView()
    player._last_rect = None
    positioned = []
    player._set_window_position = lambda rect: positioned.append(rect)

    rect = (120, 8, 360, 202)
    player.resize(rect)
    player.resize(rect)
    player.resize(rect)

    assert player._view.resize_calls == [(360, 202)]
    assert positioned == [rect]


def test_resize_updates_only_when_geometry_changes():
    from youtube_player import YouTubePlayer

    class FakeView:
        def __init__(self):
            self.resize_calls = []

        def resize(self, width, height):
            self.resize_calls.append((width, height))

    player = object.__new__(YouTubePlayer)
    player._view = FakeView()
    player._last_rect = None
    positioned = []
    player._set_window_position = lambda rect: positioned.append(rect)

    player.resize((120, 8, 360, 202))
    player.resize((140, 8, 360, 202))
    player.resize((140, 8, 400, 225))

    assert player._view.resize_calls == [(360, 202), (400, 225)]
    assert positioned == [
        (120, 8, 360, 202),
        (140, 8, 360, 202),
        (140, 8, 400, 225),
    ]



def test_required_chromium_flags_use_software_video_decode_but_keep_gpu():
    from youtube_player import _required_chromium_flags

    flags = _required_chromium_flags("--some-existing-flag")
    values = set(flags.split())

    assert "--some-existing-flag" in values
    assert "--disable-accelerated-video-decode" in values
    assert "--disable-direct-composition" in values
    assert "--disable-gpu" not in values


def test_required_chromium_flags_do_not_duplicate_existing_flags():
    from youtube_player import _required_chromium_flags

    flags = _required_chromium_flags(
        "--disable-direct-composition --disable-accelerated-video-decode"
    )
    values = flags.split()

    assert values.count("--disable-direct-composition") == 1
    assert values.count("--disable-accelerated-video-decode") == 1
