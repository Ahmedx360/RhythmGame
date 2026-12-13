from __future__ import annotations

import os
import socket
import sys
import threading
import time
import urllib.error
import urllib.request
import webbrowser
from pathlib import Path


def configure_streamlit_environment() -> None:
    """Make frozen PyInstaller builds run in production mode."""
    # Streamlit detects frozen installs as development environments unless
    # explicitly overridden. In that mode it rejects a custom server.port.
    os.environ["STREAMLIT_GLOBAL_DEVELOPMENT_MODE"] = "false"
    os.environ["STREAMLIT_BROWSER_GATHER_USAGE_STATS"] = "false"


def configure_streamlit_runtime():
    """Explicitly disable Streamlit dev mode before the server is constructed."""
    from streamlit import config as st_config

    # PyInstaller bundles are outside site-packages, so Streamlit's automatic
    # development-mode detection defaults to True. Apply a direct config
    # override before App.run validates server.port.
    st_config.set_option("global.developmentMode", False)
    st_config.set_option("browser.gatherUsageStats", False)
    return st_config


def resource_path(relative_path: str) -> Path:
    """Resolve a bundled resource in development and in a PyInstaller build."""
    bundle_root = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return bundle_root / relative_path


def find_available_port(host: str = "127.0.0.1") -> int:
    """Ask Windows for an available local port."""
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind((host, 0))
        return int(sock.getsockname()[1])


def configure_ffmpeg() -> None:
    """Expose the bundled FFmpeg executable to librosa/audioread on Windows."""
    try:
        import imageio_ffmpeg

        ffmpeg_path = Path(imageio_ffmpeg.get_ffmpeg_exe())
        os.environ["PATH"] = str(ffmpeg_path.parent) + os.pathsep + os.environ.get("PATH", "")
    except Exception as exc:
        print(f"Warning: bundled FFmpeg could not be configured: {exc}")


def open_browser_when_ready(url: str, health_url: str) -> None:
    """Open the local app after Streamlit reports that its server is ready."""
    deadline = time.monotonic() + 90.0
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(health_url, timeout=1.0) as response:
                if response.status == 200:
                    webbrowser.open_new_tab(url)
                    print(f"\nRhythmGame Chart Lab is ready: {url}")
                    print("Keep this window open while using the app. Press Ctrl+C to quit.")
                    return
        except (urllib.error.URLError, TimeoutError, OSError):
            time.sleep(0.5)

    print("\nThe local server did not become ready within 90 seconds.")
    print("Check the messages above for the startup error.")


def run_self_test() -> int:
    """Import the critical packages from the frozen bundle for CI validation."""
    import imageio_ffmpeg
    import librosa
    import numpy
    import pandas
    import soundfile
    import streamlit
    from streamlit import config as st_config

    st_config = configure_streamlit_runtime()
    development_mode = st_config.get_option("global.developmentMode")
    if development_mode is not False:
        raise RuntimeError(
            "Streamlit development mode must be disabled in the frozen app."
        )

    print("RhythmGame Chart Lab package smoke test passed.")
    print(f"Streamlit development mode: {development_mode}")
    print(f"Streamlit: {streamlit.__version__}")
    print(f"librosa: {librosa.__version__}")
    print(f"NumPy: {numpy.__version__}")
    print(f"pandas: {pandas.__version__}")
    print(f"SoundFile: {soundfile.__version__}")
    print(f"FFmpeg: {imageio_ffmpeg.get_ffmpeg_exe()}")
    return 0


def main() -> int:
    # Must be set before importing Streamlit. The explicit App.run config
    # below provides a second override at server startup.
    configure_streamlit_environment()

    if "--self-test" in sys.argv:
        return run_self_test()

    app_file = resource_path("app.py")
    if not app_file.is_file():
        raise FileNotFoundError(f"Bundled Streamlit app was not found: {app_file}")

    configure_ffmpeg()

    host = "127.0.0.1"
    port = find_available_port(host)
    url = f"http://{host}:{port}"
    health_url = f"{url}/_stcore/health"

    threading.Thread(
        target=open_browser_when_ready,
        args=(url, health_url),
        name="RhythmGameBrowser",
        daemon=True,
    ).start()

    print("Starting RhythmGame Chart Lab...")
    print("Audio analysis runs locally on this computer.")
    print("Your audio files are not uploaded to a remote service.")

    import streamlit as st

    # Apply this after importing Streamlit but before App.run starts the
    # server and validates the server.port setting.
    configure_streamlit_runtime()
    app = st.App(str(app_file))
    app.run(config={
        "global.developmentMode": False,
        "server.headless": True,
        "server.address": host,
        "server.port": port,
        "browser.gatherUsageStats": False,
        "server.fileWatcherType": "none",
    })
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
