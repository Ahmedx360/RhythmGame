"""YouTube IFrame playback hosted in an embedded Qt WebEngine Chromium view.

The game never extracts or downloads a YouTube media stream. Qt WebEngine
provides the embedded Chromium surface; YouTube renders the official IFrame
player, while a loopback HTTP bridge relays its playback clock to the game.
"""

from __future__ import annotations

import ctypes
from ctypes import wintypes
from dataclasses import dataclass
import json
import math
import os
import sys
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


def _required_chromium_flags(existing: str) -> str:
    """Merge the runtime's stability flags without disabling GPU rendering.

    Hardware video decode is disabled separately from GPU compositing. This
    avoids driver-specific DXVA decoder failures while keeping Chromium's
    accelerated page compositor available for the embedded video surface.
    """
    required = (
        "--no-proxy-server",
        "--autoplay-policy=no-user-gesture-required",
        "--disable-background-timer-throttling",
        "--disable-direct-composition",
        "--disable-accelerated-video-decode",
    )
    flags = existing.split()
    present = {flag.split("=", 1)[0] for flag in flags}
    for flag in required:
        if flag not in present:
            flags.append(flag)
            present.add(flag)
    return " ".join(flags)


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
      autoplay: 1, controls: 0, disablekb: 1, fs: 0, playsinline: 1,
      rel: 0, iv_load_policy: 3, modestbranding: 1, enablejsapi: 1,
      origin: window.location.origin, start: Math.floor(START_SECONDS)
    },
    events: {
      onReady: function () {
        ready = true;
        player.setVolume(100);
        player.seekTo(START_SECONDS, true);
        player.playVideo();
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


class YouTubePlayer:
    """Display YouTube inside the game using its bundled Chromium widget."""

    GWL_STYLE = -16
    GWL_EXSTYLE = -20
    WS_CHILD = 0x40000000
    WS_VISIBLE = 0x10000000
    WS_CLIPSIBLINGS = 0x04000000
    WS_CLIPCHILDREN = 0x02000000
    WS_OVERLAPPEDWINDOW = 0x00CF0000
    WS_POPUP = 0x80000000
    WS_EX_NOACTIVATE = 0x08000000
    SWP_NOSIZE = 0x0001
    SWP_NOMOVE = 0x0002
    SWP_NOZORDER = 0x0004
    SWP_NOACTIVATE = 0x0010
    SWP_FRAMECHANGED = 0x0020
    SW_SHOW = 5

    def __init__(self, video_id: str, start_seconds: float = 0.0) -> None:
        if sys.platform != "win32":
            raise RuntimeError(
                "Embedded YouTube playback is currently supported by the Windows build."
            )

        self.video_id = video_id
        self.start_seconds = max(0.0, float(start_seconds))
        self.bridge = PlaybackBridge()
        self._user32 = _load_user32_api()
        self._configure_win32_api()

        self._server = _PlaylistServer(("127.0.0.1", 0), _RequestHandler)
        self._server.bridge = self.bridge
        self._server.video_id = self.video_id
        self._server.start_seconds = self.start_seconds
        self._server_thread = threading.Thread(
            target=self._server.serve_forever,
            name="RhythmGameYouTubeHTTP",
            daemon=True,
        )
        self._server_thread.start()

        self._qt_app = None
        self._view = None
        self._hwnd = 0
        self._last_rect: tuple[int, int, int, int] | None = None
        try:
            port = int(self._server.server_address[1])
            url = _wait_for_local_server(port)
            self._create_chromium_view(url)
        except Exception:
            self.close()
            raise

    def _configure_win32_api(self) -> None:
        """Declare pointer-safe Win32 calls used to attach the Qt view."""
        user32 = self._user32

        get_style = getattr(user32, "GetWindowLongPtrW", user32.GetWindowLongW)
        set_style = getattr(user32, "SetWindowLongPtrW", user32.SetWindowLongW)
        get_style.argtypes = [wintypes.HWND, ctypes.c_int]
        get_style.restype = ctypes.c_ssize_t
        set_style.argtypes = [wintypes.HWND, ctypes.c_int, ctypes.c_ssize_t]
        set_style.restype = ctypes.c_ssize_t
        self._get_window_long = get_style
        self._set_window_long = set_style

        user32.SetParent.argtypes = [wintypes.HWND, wintypes.HWND]
        user32.SetParent.restype = wintypes.HWND
        user32.SetWindowPos.argtypes = [
            wintypes.HWND, wintypes.HWND, ctypes.c_int, ctypes.c_int,
            ctypes.c_int, ctypes.c_int, wintypes.UINT,
        ]
        user32.SetWindowPos.restype = wintypes.BOOL
        user32.IsWindow.argtypes = [wintypes.HWND]
        user32.IsWindow.restype = wintypes.BOOL
        user32.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
        user32.ShowWindow.restype = wintypes.BOOL
        user32.SetForegroundWindow.argtypes = [wintypes.HWND]
        user32.SetForegroundWindow.restype = wintypes.BOOL

    def _create_chromium_view(self, url: str) -> None:
        """Create QWebEngineView without starting an external browser process."""
        try:
            from PySide6.QtCore import QUrl, Qt
            from PySide6.QtGui import QColor
            from PySide6.QtWidgets import QApplication
            from PySide6.QtWebEngineCore import QWebEngineSettings
            from PySide6.QtWebEngineWidgets import QWebEngineView
        except ImportError as exc:
            raise RuntimeError(
                "The embedded Chromium component is missing. Reinstall the "
                "RhythmGame package; it includes Qt WebEngine."
            ) from exc

        # These flags must be present before Chromium's processes are started.
        # In particular, local bridge traffic must bypass system proxies. The
        # software video decoder is used because error 5 points to an HTML5
        # playback failure; page compositing remains GPU accelerated.
        chromium_flags = os.environ.get("QTWEBENGINE_CHROMIUM_FLAGS", "")
        os.environ["QTWEBENGINE_CHROMIUM_FLAGS"] = (
            _required_chromium_flags(chromium_flags)
        )

        self._qt_app = QApplication.instance()
        if self._qt_app is None:
            # Qt WebEngine uses GPU-backed rendering; sharing OpenGL contexts
            # must be enabled before QApplication is created.
            QApplication.setAttribute(
                Qt.ApplicationAttribute.AA_ShareOpenGLContexts, True
            )
            self._qt_app = QApplication(["RhythmGame"])
        self._qt_app.setQuitOnLastWindowClosed(False)

        view = QWebEngineView()
        view.setWindowTitle("RhythmGame YouTube")
        view.setWindowFlags(
            Qt.WindowType.FramelessWindowHint | Qt.WindowType.Tool
        )
        view.setAttribute(Qt.WidgetAttribute.WA_NativeWindow, True)
        view.setAttribute(Qt.WidgetAttribute.WA_ShowWithoutActivating, True)
        view.setFocusPolicy(Qt.FocusPolicy.NoFocus)

        settings = view.settings()
        settings.setAttribute(
            QWebEngineSettings.WebAttribute.JavascriptEnabled, True
        )
        settings.setAttribute(
            QWebEngineSettings.WebAttribute.PlaybackRequiresUserGesture, False
        )
        settings.setAttribute(
            QWebEngineSettings.WebAttribute.FullScreenSupportEnabled, False
        )
        view.page().setBackgroundColor(QColor("#080416"))
        view.resize(360, 202)
        view.load(QUrl(url))

        self._view = view
        # Force Qt to create and initialize the native browser window while it
        # is off-screen. attach() then reparents that already-visible HWND into
        # the Pygame window, avoiding a flash of a separate browser window.
        self._hwnd = int(view.winId())
        view.setGeometry(-32000, -32000, 360, 202)
        view.show()
        self.process_events()

    def _set_window_position(
        self, rect: tuple[int, int, int, int], frame_changed: bool = False
    ) -> None:
        if not self._hwnd or not self._user32.IsWindow(self._hwnd):
            return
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
        """Attach the embedded Chromium widget to the Pygame native window."""
        if self._view is None or not parent_hwnd:
            raise RuntimeError("Could not attach the embedded Chromium view.")

        parent_style = int(self._get_window_long(parent_hwnd, self.GWL_STYLE))
        if not (parent_style & self.WS_CLIPCHILDREN):
            self._set_window_long(
                parent_hwnd, self.GWL_STYLE, parent_style | self.WS_CLIPCHILDREN
            )
            self._user32.SetWindowPos(
                wintypes.HWND(parent_hwnd), wintypes.HWND(0), 0, 0, 0, 0,
                self.SWP_NOMOVE | self.SWP_NOSIZE | self.SWP_NOZORDER
                | self.SWP_NOACTIVATE | self.SWP_FRAMECHANGED,
            )

        style = int(self._get_window_long(self._hwnd, self.GWL_STYLE))
        style &= ~(self.WS_OVERLAPPEDWINDOW | self.WS_POPUP)
        style |= (
            self.WS_CHILD | self.WS_VISIBLE |
            self.WS_CLIPSIBLINGS | self.WS_CLIPCHILDREN
        )
        self._set_window_long(self._hwnd, self.GWL_STYLE, style)

        exstyle = int(self._get_window_long(self._hwnd, self.GWL_EXSTYLE))
        self._set_window_long(
            self._hwnd, self.GWL_EXSTYLE, exstyle | self.WS_EX_NOACTIVATE
        )

        ctypes.set_last_error(0)
        self._user32.SetParent(
            wintypes.HWND(self._hwnd), wintypes.HWND(parent_hwnd)
        )
        error = ctypes.get_last_error()
        if error:
            raise ctypes.WinError(error)

        self.resize(rect)
        # The QWidget was shown off-screen during initialization, so Qt's
        # visible state is already set. Show the reparented child HWND directly
        # rather than asking Qt to recreate it as a top-level window.
        self._user32.ShowWindow(self._hwnd, self.SW_SHOW)
        self._user32.SetForegroundWindow(wintypes.HWND(parent_hwnd))
        self.process_events()

    def resize(self, rect: tuple[int, int, int, int]) -> None:
        """Resize only when the embedded player geometry actually changes.

        The game loop calls this every frame. Reissuing native SetWindowPos
        calls at 120 Hz needlessly invalidates the Chromium video surface and
        can produce visible flashes while the video is otherwise playing.
        """
        normalized = tuple(int(value) for value in rect)
        x, y, width, height = normalized
        previous = self._last_rect
        if previous == normalized:
            return

        if self._view is not None and (
            previous is None or previous[2:] != normalized[2:]
        ):
            self._view.resize(max(1, width), max(1, height))

        self._set_window_position((x, y, width, height))
        self._last_rect = normalized

    def process_events(self) -> None:
        """Pump Qt/Chromium events from the existing Pygame UI thread."""
        if self._qt_app is not None:
            self._qt_app.processEvents()

    def play(self) -> None:
        self.bridge.send("play")

    def pause(self) -> None:
        self.bridge.send("pause")

    def restart(self) -> None:
        self.bridge.send("restart", self.start_seconds)

    def snapshot(self) -> PlaybackSnapshot:
        return self.bridge.snapshot()

    def close(self) -> None:
        view = getattr(self, "_view", None)
        if view is not None:
            try:
                view.stop()
                view.hide()
                view.close()
                view.deleteLater()
                self._view = None
                app = getattr(self, "_qt_app", None)
                if app is not None:
                    app.processEvents()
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

    def __enter__(self) -> "YouTubePlayer":
        return self

    def __exit__(self, *_exc) -> None:
        self.close()
