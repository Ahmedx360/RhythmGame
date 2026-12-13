from __future__ import annotations

import argparse
import json
import os
import sys
import tempfile
from pathlib import Path

from game_core import find_chart_path, load_chart


def run_self_test() -> int:
    """Smoke-test chart discovery, parsing, and the packaged Pygame import."""
    os.environ.setdefault("SDL_VIDEODRIVER", "dummy")
    os.environ.setdefault("SDL_AUDIODRIVER", "dummy")

    import pygame

    import game_player  # noqa: F401  (fails here if the package is incomplete)

    pygame.init()
    try:
        with tempfile.TemporaryDirectory(prefix="rhythmgame-smoke-") as folder:
            audio_path = Path(folder) / "smoke.mp3"
            chart_path = Path(folder) / "smoke.chart.json"
            audio_path.write_bytes(b"not decoded by the smoke test")
            chart_path.write_text(
                json.dumps({
                    "format": "rhythmgame-chart",
                    "version": 2,
                    "metadata": {"duration": 5, "bpm": 120, "difficulty": "Normal"},
                    "notes": [
                        {"time": 1.0, "lane": "left", "lane_index": 0},
                        {"time": 2.0, "lane": "middle", "lane_index": 1},
                        {"time": 3.0, "lane": "right", "lane_index": 2},
                    ],
                }),
                encoding="utf-8",
            )
            assert find_chart_path(audio_path) == chart_path
            loaded = load_chart(chart_path)
            assert len(loaded["notes"]) == 3
            assert loaded["notes"][2]["lane"] == "right"
        if sys.stdout is not None:
            print(f"RhythmGame Player smoke test passed (Pygame {pygame.version.ver}).")
        return 0
    finally:
        pygame.quit()


def main() -> int:
    parser = argparse.ArgumentParser(description="RhythmGame chart test player")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        return run_self_test()

    import tkinter as tk
    from tkinter import filedialog, messagebox

    root = tk.Tk()
    root.withdraw()
    root.update()
    try:
        audio_name = filedialog.askopenfilename(
            parent=root,
            title="Choose the MP3 you want to play",
            filetypes=[("MP3 audio", "*.mp3"), ("All files", "*.*")],
        )
        if not audio_name:
            return 0

        audio_path = Path(audio_name)
        try:
            chart_path = find_chart_path(audio_path)
            chart = load_chart(chart_path)
        except Exception as exc:
            messagebox.showerror(
                "Chart not found or invalid",
                f"{exc}\n\nChoose an MP3 with its matching chart JSON in the same folder.\n"
                "Example: song.mp3 + song.chart.json",
                parent=root,
            )
            return 1

        root.destroy()
        from game_player import run_game

        run_game(audio_path, chart)
        return 0
    except Exception as exc:
        try:
            error_root = tk.Tk()
            error_root.withdraw()
            messagebox.showerror("RhythmGame Player", str(exc), parent=error_root)
            error_root.destroy()
        except Exception:
            if sys.stderr is not None:
                print(f"RhythmGame Player error: {exc}", file=sys.stderr)
        return 1
    finally:
        try:
            root.destroy()
        except Exception:
            pass


if __name__ == "__main__":
    raise SystemExit(main())
