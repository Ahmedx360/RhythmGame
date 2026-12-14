"""Official YouTube IFrame player hosted in a child Edge window on Windows.

The game never extracts or downloads a YouTube media stream. The video is
rendered by YouTube's embedded player; this module only relays its playback
clock to the rhythm engine over a loopback HTTP connection.
"""

from __future__ import annotations

import ctypes
from ctypes import wintypes
from dataclasses import dataclass
import json
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse
from urllib.request import ProxyHandler, build_opener


@dataclass(frozen=True)
class PlaybackSnapshot:
    time_seconds: float
    player_state: int
    error_code: int | None
    video_title: str


class PlaybackBridge:
    """Thread-safe, ordered playback telemetry shared with the iframe.

    YouTube reports its playback position periodically. The bridge interpolates
    briefly between reports so the 120 Hz game loop does not judge against a
    clock that is up to one polling interval old. Old/out-of-order HTTP samples
    are ignored, and a missing browser heartbeat eventually pauses the chart.
    """

    MAX_CLOCK_EXTRAPOLATION = 0.20
    STALE_AFTER = 0.50

    def __init__(self, clock=None) -> None:
        self._lock = threading.Lock()
        self._clock = clock or time.monotonic
        self._time_seconds = 0.0
        self._player_state = -1
        self._error_code: int | None = None
        self._video_title = ""
        self._received_at = self._clock()
        self._playback_rate = 1.0
        self._last_sample_sequence = -1
        self._sequence = 0
        self._action = ""
        self._seek_seconds = 0.0

    def update(self, payload: dict) -> None:
        try:
            position = float(payload.get("time", 0.0))
            state = int(payload.get("state", -1))
            error = payload.get("error")
            error_code = int(error) if error is not None else None
            raw_sample = payload.get("sample")
            sample = int(raw_sample) if raw_sample is not None else None
            playback_rate = float(payload.get("rate", 1.0))
        except (TypeError, ValueError, OverflowError):
            return

        if not math.isfinite(position) or not (0.0 <= position < 1_000_000.0):
            return
        if not math.isfinite(playback_rate) or not (0.0 < playback_rate <= 4.0):
            playback_rate = 1.0
        title = payload.get("title", "")
        received_at = self._clock()

        with self._lock:
            # ThreadingHTTPServer may handle overlapping telemetry POSTs on
            # different workers. Do not let an older sample move the clock back.
            if sample is not None:
                if sample < 0 or sample <= self._last_sample_sequence:
                    return
                self._last_sample_sequence = sample
            self._time_seconds = position
            self._player_state = state
            self._error_code = error_code
            self._video_title = title[:300] if isinstance(title, str) else ""
            self._received_at = received_at
            self._playback_rate = playback_rate

    def send(self, action: str, seek_seconds: float | None = None) -> None:
        with self._lock:
            self._sequence += 1
            self._action = action
            if seek_seconds is not None:
                self._seek_seconds = max(0.0, float(seek_seconds))

    def command_payload(self) -> dict:
        with self._lock:
            return {
                "sequence": self._sequence,
                "action": self._action,
                "seek": self._seek_seconds,
            }

    def snapshot(self) -> PlaybackSnapshot:
        with self._lock:
            elapsed = max(0.0, self._clock() - self._received_at)
            state = self._player_state
            position = self._time_seconds
            if state == 1:
                position += min(elapsed, self.MAX_CLOCK_EXTRAPOLATION) * self._playback_rate
                if elapsed > self.STALE_AFTER:
                    state = -1
            return PlaybackSnapshot(
                position, state, self._error_code, self._video_title,
            )


def _player_html(video_id: str, start_seconds: float) -> str:
    video_json = json.dumps(video_id)
    start_json = json.dumps(float(start_seconds))
    return """<!doctype html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>RhythmGame YouTube</title>
<style>
html, body, #player { margin:0; padding:0; width:100%; height:100%; overflow:hidden;
  background:#080416; }
body { user-select:none; }
#status { position:absolute; inset:0; display:flex; align-items:center;
  justify-content:center; color:#e8ddff; font:16px Segoe UI, sans-serif;
  background:#080416; pointer-events:none; z-index:2; }
</style>
</head>
<body>
<div id="player"></div><div id="status">Connecting to YouTube…</div>
<script>
const VIDEO_ID = __VIDEO_ID__;
const START_SECONDS = __START_SECONDS__;
let player = null;
let ready = false;
let lastSequence = 0;
let telemetrySequence = 0;
let lastError = null;

function telemetry() {
  if (!ready || !player) return;
  let current = 0;
  let state = -1;
  let title = "";
  let rate = 1;
  try {
    current = player.getCurrentTime() || 0;
    state = player.getPlayerState();
    title = (player.getVideoData() || {}).title || "";
    rate = player.getPlaybackRate() || 1;
  } catch (e) {}
  const sample = telemetrySequence++;
  fetch("/telemetry", {
    method: "POST",
    cache: "no-store",
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify({
      sample: sample, time: current, state: state, rate: rate,
      title: title, error: lastError
    })
  }).catch(() => {});
}

async function pollCommands() {
  if (!ready || !player) return;
  try {
    const response = await fetch("/state", {cache: "no-store"});
    const command = await response.json();
    if (!command || command.sequence <= lastSequence) return;
    lastSequence = command.sequence;
    if (command.action === "play") player.playVideo();
    else if (command.action === "pause") player.pauseVideo();
    else if (command.action === "restart") {
      player.seekTo(START_SECONDS, true);
      player.playVideo();
    } else if (command.action === "seek") {
      player.seekTo(Number(command.seek) || 0, true);
    }
  } catch (e) {}
}

function onYouTubeIframeAPIReady() {
  player = new YT.Player("player", {
    width: "100%",
    height: "100%",
    videoId: VIDEO_ID,
    playerVars: {
      autoplay: 0, controls: 0, disablekb: 1, fs: 0, playsinline: 1,
      rel: 0, iv_load_policy: 3, modestbranding: 1, enablejsapi: 1,
      origin: window.location.origin, start: Math.floor(START_SECONDS)
    },
    events: {
      onReady: function () {
        ready = true;
        player.setVolume(100);
        player.seekTo(START_SECONDS, true);
        document.getElementById("status").style.display = "none";
        telemetry();
      },
      onStateChange: function () { telemetry(); },
      onError: function (event) {
        lastError = Number(event.data);
        document.getElementById("status").style.display = "flex";
        document.getElementById("status").textContent =
          "YouTube could not play this video (error " + lastError + ")";
        telemetry();
      }
    }
  });
}
window.onYouTubeIframeAPIReady = onYouTubeIframeAPIReady;
const api = document.createElement("script");
api.src = "https://www.youtube.com/iframe_api";
document.head.appendChild(api);
setInterval(telemetry, 33);
setInterval(pollCommands, 100);
</script>
</body>
</html>""".replace("__VIDEO_ID__", video_json).replace(
        "__START_SECONDS__", start_json
    )


class _PlaylistServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    address_family = __import__("socket").AF_INET


class _RequestHandler(BaseHTTPRequestHandler):
    server: _PlaylistServer

    def log_message(self, _format: str, *_args) -> None:
        return

    def _reply(self, status: int, body: bytes, content_type: str) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        route = urlparse(self.path).path
        if route == "/player":
            body = _player_html(
                self.server.video_id, self.server.start_seconds
            ).encode("utf-8")
            self._reply(200, body, "text/html; charset=utf-8")
        elif route == "/state":
            body = json.dumps(
                self.server.bridge.command_payload()
            ).encode("utf-8")
            self._reply(200, body, "application/json; charset=utf-8")
        elif route == "/health":
            self._reply(200, b'{"ok":true}', "application/json")
        else:
            self._reply(404, b"Not found", "text/plain; charset=utf-8")

    def do_POST(self) -> None:
        if urlparse(self.path).path != "/telemetry":
            self._reply(404, b"Not found", "text/plain; charset=utf-8")
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > 8192:
                raise ValueError("invalid payload size")
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
            if not isinstance(payload, dict):
                raise ValueError("invalid telemetry")
            self.server.bridge.update(payload)
        except (ValueError, UnicodeDecodeError, json.JSONDecodeError):
            self._reply(400, b'{"ok":false}', "application/json")
            return
        self._reply(204, b"", "application/json")


def _wait_for_local_server(port: int, timeout: float = 5.0) -> str:
    """Wait until the embedded-player bridge responds on the IPv4 loopback."""
    url = f"http://127.0.0.1:{int(port)}/health"
    deadline = time.monotonic() + max(0.1, timeout)
    last_error: Exception | None = None
    # urllib follows Windows proxy environment settings by default. Local
    # loopback health checks must always connect directly to this process.
    local_opener = build_opener(ProxyHandler({}))
    while time.monotonic() < deadline:
        try:
            with local_opener.open(url, timeout=0.35) as response:
                if response.status == 200 and response.read(64) == b'{"ok":true}':
                    return url.rsplit("/", 1)[0] + "/player"
                last_error = RuntimeError(
                    f"Unexpected local bridge health response: HTTP {response.status}"
                )
        except (OSError, TimeoutError) as exc:
            last_error = exc
        time.sleep(0.05)

    detail = str(last_error) if last_error else "no response received"
    raise RuntimeError(
        f"RhythmGame could not start its local YouTube server on "
        f"127.0.0.1:{port}. {detail}"
    )


def _load_user32_api():
    """Load user32 with last-error support for reliable Win32 diagnostics."""
    loader = getattr(ctypes, "WinDLL", None)
    if loader is None:
        raise RuntimeError("The Windows user32 API is unavailable on this platform.")
    return loader("user32", use_last_error=True)


def _find_edge_executable() -> Path | None:
    candidates = []
    for variable in ("PROGRAMFILES(X86)", "PROGRAMFILES", "LOCALAPPDATA"):
        root = os.environ.get(variable)
        if root:
            candidates.append(
                Path(root) / "Microsoft" / "Edge" / "Application" / "msedge.exe"
            )
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


class YouTubePlayer:
    """Display the official YouTube iframe in an Edge child window of Pygame."""

    WM_CLOSE = 0x0010
    GWL_STYLE = -16
    WS_CHILD = 0x40000000
    WS_VISIBLE = 0x10000000
    WS_CLIPSIBLINGS = 0x04000000
    WS_OVERLAPPEDWINDOW = 0x00CF0000
    WS_POPUP = 0x80000000
    GWL_EXSTYLE = -20
    WS_EX_NOACTIVATE = 0x08000000
    SWP_NOZORDER = 0x0004
    SWP_NOACTIVATE = 0x0010
    SWP_FRAMECHANGED = 0x0020
    SW_SHOW = 5

    def __init__(self, video_id: str, start_seconds: float = 0.0) -> None:
        if sys.platform != "win32":
            raise RuntimeError(
                "Embedded YouTube playback is currently supported by the Windows build."
            )
        edge = _find_edge_executable()
        if edge is None:
            raise RuntimeError(
                "Microsoft Edge was not found. Install Microsoft Edge, then restart RhythmGame."
            )

        self.video_id = video_id
        self.start_seconds = max(0.0, float(start_seconds))
        self.bridge = PlaybackBridge()
        # The Win32 API handle must exist before its function signatures are
        # configured below. use_last_error=True enables ctypes.get_last_error().
        self._user32 = _load_user32_api()
        self._user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
        self._user32.GetWindowTextLengthW.restype = ctypes.c_int
        self._user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
        self._user32.GetWindowTextW.restype = ctypes.c_int
        self._user32.IsWindowVisible.argtypes = [wintypes.HWND]
        self._user32.IsWindowVisible.restype = wintypes.BOOL
        self._user32.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
        self._user32.ShowWindow.restype = wintypes.BOOL
        self._user32.SetForegroundWindow.argtypes = [wintypes.HWND]
        self._user32.SetForegroundWindow.restype = wintypes.BOOL
        self._enum_proc_type = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
        self._user32.EnumWindows.argtypes = [self._enum_proc_type, wintypes.LPARAM]
        self._user32.EnumWindows.restype = wintypes.BOOL
        # Declare HWND arguments as pointer-sized to avoid 64-bit truncation.
        self._user32.SetParent.argtypes = [wintypes.HWND, wintypes.HWND]
        self._user32.SetParent.restype = wintypes.HWND
        self._user32.SetWindowPos.argtypes = [wintypes.HWND, wintypes.HWND, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int, wintypes.UINT]
        self._user32.SetWindowPos.restype = wintypes.BOOL
        self._user32.IsWindow.argtypes = [wintypes.HWND]
        self._user32.IsWindow.restype = wintypes.BOOL
        self._user32.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
        self._user32.PostMessageW.restype = wintypes.BOOL
        self._server = _PlaylistServer(("127.0.0.1", 0), _RequestHandler)
        self._server.bridge = self.bridge
        self._server.video_id = self.video_id
        self._server.start_seconds = self.start_seconds
        self._server_thread = threading.Thread(
            target=self._server.serve_forever, name="RhythmGameYouTubeHTTP",
            daemon=True,
        )
        self._server_thread.start()

        startupinfo = None
        if os.name == "nt":
            startupinfo = subprocess.STARTUPINFO()
            startupinfo.dwFlags |= subprocess.STARTF_USESHOWWINDOW
            startupinfo.wShowWindow = 0

        try:
            port = int(self._server.server_address[1])
            # Do not open Edge until the local HTTP service actually responds.
            # This prevents an opaque "127.0.0.1 refused" browser page when
            # server startup fails, and identifies the exact failing port.
            url = _wait_for_local_server(port)
            self._profile = Path(tempfile.mkdtemp(prefix="rhythmgame-edge-"))
            args = [
                str(edge),
                f"--app={url}",
                f"--user-data-dir={self._profile}",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-session-crashed-bubble",
                "--disable-background-timer-throttling",
                "--autoplay-policy=no-user-gesture-required",
                # Some Windows installs configure a global proxy/PAC script.
                # The embedded player must connect directly to its local bridge.
                "--no-proxy-server",
            ]
            self._process = subprocess.Popen(
                args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL, startupinfo=startupinfo,
            )
            self._hwnd = self._wait_for_window(20.0)
        except Exception:
            self.close()
            raise

    def _window_title(self, hwnd: int) -> str:
        length = self._user32.GetWindowTextLengthW(hwnd)
        buffer = ctypes.create_unicode_buffer(max(1, length + 1))
        self._user32.GetWindowTextW(hwnd, buffer, len(buffer))
        return buffer.value

    def _wait_for_window(self, timeout: float) -> int:
        deadline = time.monotonic() + timeout
        found: list[int] = []

        def visit(hwnd, _lparam):
            if not self._user32.IsWindowVisible(hwnd):
                return True
            title = self._window_title(hwnd)
            if title == "RhythmGame YouTube":
                found.append(int(hwnd))
                return False
            return True

        callback = self._enum_proc_type(visit)
        while time.monotonic() < deadline:
            found.clear()
            self._user32.EnumWindows(callback, 0)
            if found:
                return found[0]
            if self._process.poll() is not None:
                break
            time.sleep(0.1)
        raise RuntimeError(
            "Microsoft Edge started but its YouTube player window could not be located."
        )

    def _set_window_position(
        self, rect: tuple[int, int, int, int], frame_changed: bool = False
    ) -> None:
        x, y, width, height = rect
        flags = self.SWP_NOZORDER | self.SWP_NOACTIVATE
        if frame_changed:
            flags |= self.SWP_FRAMECHANGED
        if not self._user32.SetWindowPos(
            wintypes.HWND(self._hwnd), wintypes.HWND(0), int(x), int(y),
            max(1, int(width)), max(1, int(height)), flags,
        ):
            raise ctypes.WinError(ctypes.get_last_error())

    def attach(self, parent_hwnd: int, rect: tuple[int, int, int, int]) -> None:
        """Make the Edge app window a child of the Pygame window."""
        get_style = getattr(self._user32, "GetWindowLongPtrW",
                            self._user32.GetWindowLongW)
        set_style = getattr(self._user32, "SetWindowLongPtrW",
                            self._user32.SetWindowLongW)
        get_style.argtypes = [wintypes.HWND, ctypes.c_int]
        get_style.restype = ctypes.c_ssize_t
        set_style.argtypes = [wintypes.HWND, ctypes.c_int, ctypes.c_ssize_t]
        set_style.restype = ctypes.c_ssize_t

        style = int(get_style(self._hwnd, self.GWL_STYLE))
        style &= ~(self.WS_OVERLAPPEDWINDOW | self.WS_POPUP)
        style |= self.WS_CHILD | self.WS_VISIBLE | self.WS_CLIPSIBLINGS
        set_style(self._hwnd, self.GWL_STYLE, style)

        get_exstyle = getattr(self._user32, "GetWindowLongPtrW",
                              self._user32.GetWindowLongW)
        set_exstyle = getattr(self._user32, "SetWindowLongPtrW",
                              self._user32.SetWindowLongW)
        exstyle = int(get_exstyle(self._hwnd, self.GWL_EXSTYLE))
        set_exstyle(
            self._hwnd, self.GWL_EXSTYLE, exstyle | self.WS_EX_NOACTIVATE
        )

        ctypes.set_last_error(0)
        self._user32.SetParent(
            wintypes.HWND(self._hwnd), wintypes.HWND(parent_hwnd)
        )
        error = ctypes.get_last_error()
        if error:
            raise ctypes.WinError(error)
        self._set_window_position(rect, frame_changed=True)
        self._user32.ShowWindow(self._hwnd, self.SW_SHOW)
        self._user32.SetForegroundWindow(wintypes.HWND(parent_hwnd))

    def resize(self, rect: tuple[int, int, int, int]) -> None:
        if self._user32.IsWindow(self._hwnd):
            self._set_window_position(rect)

    def play(self) -> None:
        self.bridge.send("play")

    def pause(self) -> None:
        self.bridge.send("pause")

    def restart(self) -> None:
        self.bridge.send("restart", self.start_seconds)

    def snapshot(self) -> PlaybackSnapshot:
        return self.bridge.snapshot()

    def close(self) -> None:
        hwnd = getattr(self, "_hwnd", 0)
        if hwnd and getattr(self, "_user32", None) is not None:
            try:
                if self._user32.IsWindow(hwnd):
                    self._user32.PostMessageW(hwnd, self.WM_CLOSE, 0, 0)
            except Exception:
                pass
        server = getattr(self, "_server", None)
        if server is not None:
            try:
                server.shutdown()
                server.server_close()
            except Exception:
                pass
        thread = getattr(self, "_server_thread", None)
        if thread is not None and thread.is_alive():
            thread.join(timeout=1.0)
        process = getattr(self, "_process", None)
        if process is not None:
            try:
                process.wait(timeout=2.0)
            except subprocess.TimeoutExpired:
                # The window has been asked to close; only terminate our isolated
                # Edge process if it is still the process we launched.
                try:
                    process.terminate()
                    process.wait(timeout=2.0)
                except (OSError, subprocess.TimeoutExpired):
                    pass
        profile = getattr(self, "_profile", None)
        if profile is not None:
            shutil.rmtree(profile, ignore_errors=True)

    def __enter__(self) -> "YouTubePlayer":
        return self

    def __exit__(self, *_exc) -> None:
        self.close()
