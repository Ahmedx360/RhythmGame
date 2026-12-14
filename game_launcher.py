"""Entry point for the packaged RhythmGame app."""

from __future__ import annotations

import argparse
import os
import sys
import tempfile
import traceback
from pathlib import Path


def run_self_test() -> None:
    """Exercise chart loading, core artwork, and YouTube config parsing."""
    os.environ.setdefault("SDL_VIDEODRIVER", "dummy")
    os.environ.setdefault("SDL_AUDIODRIVER", "dummy")

    import numpy as np
    import pygame
    import soundfile

    from game_core import find_chart_path, load_chart
    from rhythm_game import generate_chart
    from visuals import Visuals
    from youtube_playlist import parse_playlist_text, safe_chart_stem

    entries = parse_playlist_text(
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ\n"
        "Sample track | https://youtu.be/9bZkp7q19f0 | 12.5\n"
    )
    assert len(entries) == 2 and entries[1].start_seconds == 12.5
    assert safe_chart_stem('A/B: "Song"?') == "AB Song"

    rate = 44100
    audio = np.zeros(rate * 12, dtype=np.float32)
    t = np.arange(rate) / rate
    for second in range(1, 11):
        tone = 0.5 * np.sin(2 * np.pi * (330 + 30 * second) * t[:int(0.8 * rate)])
        start = second * rate
        audio[start:start + len(tone)] += tone * np.minimum(
            1.0, t[:len(tone)] / 0.008
        )

    pygame.init()
    try:
        screen = pygame.display.set_mode((1000, 760))
        pygame.mixer.init()
        with tempfile.TemporaryDirectory(prefix="rhythmgame-smoke-") as folder:
            song = Path(folder) / "smoke.mp3"
            soundfile.write(song, audio, rate)
            chart, saved = generate_chart(song, {"difficulty": "Normal"})
            assert saved and chart["notes"], "no chart was generated"
            assert any(note["duration"] > 0 for note in chart["notes"]), "no hold notes"
            assert load_chart(find_chart_path(song))["notes"] == chart["notes"]
            pygame.mixer.music.load(str(song))
            visuals = Visuals()
            visuals.background(screen)
            visuals.orb(screen, 0, 0.5)
            visuals.trail(screen, 2, 0.1, 0.9, True)
            visuals.pad_burst(screen, 1, 0.0, 1.0)
            pygame.mixer.music.unload()
    finally:
        pygame.quit()


def main() -> int:
    parser = argparse.ArgumentParser(description="RhythmGame")
    parser.add_argument("song", nargs="?", type=Path, help="audio file to open")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    # A windowed Windows build has no console, so failures go to this file.
    log = Path(
        os.environ.get("RHYTHMGAME_LOG")
        or Path(tempfile.gettempdir()) / "rhythmgame-error.log"
    )
    try:
        if args.self_test:
            run_self_test()
            log.write_text("self-test passed\n", encoding="utf-8")
            if sys.stdout is not None:
                print("RhythmGame self-test passed.")
            return 0

        if args.song is not None:
            # Preserve the existing drag/open-a-local-song startup workflow.
            from rhythm_game import App

            App().run(args.song)
        else:
            from youtube_mode import ModeMenu

            ModeMenu().run()
        return 0
    except Exception:
        report = traceback.format_exc()
        log.write_text(report, encoding="utf-8")
        if sys.stderr is not None:
            print(report, file=sys.stderr)
        if not args.self_test:
            try:
                import tkinter as tk
                from tkinter import messagebox

                root = tk.Tk()
                root.withdraw()
                messagebox.showerror(
                    "RhythmGame", f"{report[-800:]}\nSaved to {log}"
                )
                root.destroy()
            except Exception:
                pass
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
