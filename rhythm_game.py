"""RhythmGame: pick a song, generate its chart and play it, in one window."""

from __future__ import annotations

import json
import math
import threading
import time
from pathlib import Path
from typing import Any, Callable

import pygame

from controller_config import SetupMenu, config_path, describe, load_bindings, save_bindings
from game_core import find_chart_path, load_chart, parse_chart
from game_player import (
    BACKGROUND, GOOD, HEIGHT, MENU_BUTTONS, MENU_KEYS, MISS, MUTED, PANEL, PERFECT, TEXT,
    WIDTH, draw_setup_menu, draw_text, run_game,
)
from gamepad import Gamepads
from visuals import Visuals

AUDIO_TYPES = (".mp3", ".wav", ".ogg", ".flac")
DIFFICULTIES = ("Easy", "Normal", "Hard", "Very Hard")
NOTE_AMOUNTS = (("Fewer", 0.75), ("Normal", 0.52), ("More", 0.30))


def chart_path_for(song: Path) -> Path:
    return song.with_name(f"{song.stem}.chart.json")


def generate_chart(song: Path, options: dict[str, Any],
                   report: Callable[[str], None] = lambda text: None) -> tuple[dict, bool]:
    """Build a chart for ``song`` and save it beside the file.

    Returns the chart and whether it could be saved.
    """
    # Imported here because loading the audio libraries takes a few seconds.
    report("Loading audio tools...")
    import librosa

    from chart_generator import SR, make_chart

    report("Reading the song...")
    audio, rate = librosa.load(str(song), sr=SR, mono=True)
    from ai_analysis import run_advanced_analysis
    advanced = run_advanced_analysis(audio, rate, source_path=song, report=report)
    report("Finding notes, holds and musical patterns...")
    data = make_chart(
        audio, rate, **options,
        beat_times=advanced.beat_times,
        downbeat_times=advanced.downbeat_times,
        stem_evidence=advanced.stem_evidence,
        analysis_backends=advanced.backends,
    )
    try:
        chart_path_for(song).write_text(json.dumps(data, indent=2), encoding="utf-8")
        saved = True
    except OSError:
        saved = False
    return parse_chart(data), saved


class Job:
    """Chart generation on a background thread, so the window stays alive."""

    def __init__(self, song: Path, options: dict[str, Any]) -> None:
        self.status = "Starting..."
        self.result: tuple[dict, bool] | None = None
        self.error: str | None = None
        self.done = False
        self._thread = threading.Thread(
            target=self._run, args=(song, options), daemon=True)
        self._thread.start()

    def _run(self, song: Path, options: dict[str, Any]) -> None:
        try:
            self.result = generate_chart(
                song, options, lambda text: setattr(self, "status", text))
        except Exception as exc:  # shown to the player instead of crashing
            self.error = str(exc) or type(exc).__name__
        self.done = True


def ask_for_song() -> Path | None:
    import tkinter as tk
    from tkinter import filedialog

    root = tk.Tk()
    root.withdraw()
    try:
        name = filedialog.askopenfilename(
            parent=root,
            title="Choose a song",
            filetypes=[("Audio", " ".join(f"*{s}" for s in AUDIO_TYPES)),
                       ("All files", "*.*")],
        )
    finally:
        root.destroy()
    return Path(name) if name else None


class App:
    def __init__(self) -> None:
        pygame.init()
        self.screen = pygame.display.set_mode((WIDTH, HEIGHT), pygame.RESIZABLE)
        self.clock = pygame.time.Clock()
        self.pads = Gamepads()
        self.visuals = Visuals()
        self.bindings_file = config_path()
        self.setup: SetupMenu | None = None
        self.running = True
        self.song: Path | None = None
        self.job: Job | None = None
        self.message = ""
        self.row = 0
        self.difficulty = 1
        self.holds = True
        self.chords = True
        self.amount = 1
        self.bpm = ""            # empty means detect automatically
        self.timing_offset = 0.0
        self._row_rects: list[pygame.Rect] = []

    # -- what is on screen -------------------------------------------------
    def rows(self) -> list[tuple[str, str, str]]:
        """(identifier, label, value) for the current screen."""
        if self.job is not None:
            return [("cancel", "Cancel", "")]
        if self.song is None:
            return [("open", "Open a song", ""), ("setup", "Controller buttons", ""),
                    ("exit", "Quit", "")]
        rows = [
            ("difficulty", "Difficulty", DIFFICULTIES[self.difficulty]),
            ("holds", "Hold notes", "On" if self.holds else "Off"),
            ("chords", "Chords", "On" if self.chords else "Off"),
            ("amount", "Note amount", NOTE_AMOUNTS[self.amount][0]),
            ("bpm", "BPM", self.bpm or "Auto"),
            ("generate", "Generate and play", ""),
        ]
        if self.saved_chart() is not None:
            rows.append(("saved", "Play saved chart", ""))
        rows.append(("back", "Choose another song", ""))
        return rows

    def saved_chart(self) -> Path | None:
        if self.song is None:
            return None
        try:
            return find_chart_path(self.song)
        except FileNotFoundError:
            return None

    # -- actions ------------------------------------------------------------
    def choose_song(self, path: Path | None) -> None:
        if path is None:
            return
        if path.suffix.lower() not in AUDIO_TYPES:
            self.message = "Choose an MP3, WAV, OGG or FLAC file."
            return
        if not path.is_file():
            self.message = "That file could not be found."
            return
        self.song, self.message, self.bpm = path, "", ""
        self.row = [r[0] for r in self.rows()].index("generate")

    def options(self) -> dict[str, Any]:
        bpm = None
        if self.bpm:
            bpm = float(self.bpm)
            if not 40 <= bpm <= 250:
                raise ValueError("BPM must be between 40 and 250.")
        return {
            "difficulty": DIFFICULTIES[self.difficulty],
            "holds": self.holds,
            "chords": self.chords,
            "density": NOTE_AMOUNTS[self.amount][1],
            "bpm_override": bpm,
        }

    def play(self, chart: dict) -> None:
        try:
            result = run_game(self.song, chart, self.screen, self.pads, self.timing_offset)
        except Exception as exc:
            self.message = str(exc).splitlines()[0]
            return
        self.timing_offset = result["timing_offset"]
        self.screen = pygame.display.get_surface()
        if result["window_closed"]:
            self.running = False

    def change(self, step: int) -> None:
        """Left or right on the selected row."""
        key = self.rows()[self.row][0]
        if key == "difficulty":
            self.difficulty = (self.difficulty + step) % len(DIFFICULTIES)
        elif key == "holds":
            self.holds = not self.holds
        elif key == "chords":
            self.chords = not self.chords
        elif key == "amount":
            self.amount = (self.amount + step) % len(NOTE_AMOUNTS)
        elif key == "bpm":
            current = int(float(self.bpm)) if self.bpm else 120 - step
            self.bpm = str(max(40, min(250, current + step)))

    def select(self) -> None:
        key = self.rows()[self.row][0]
        if key == "open":
            try:
                self.choose_song(ask_for_song())
            except Exception as exc:
                self.message = f"No file window ({exc}). Drag a song onto this one."
        elif key == "setup":
            self.setup = SetupMenu(load_bindings(self.bindings_file))
        elif key == "exit":
            self.running = False
        elif key == "back":
            self.back()
        elif key == "cancel":
            self.back()
        elif key == "generate":
            try:
                options = self.options()
            except ValueError as exc:
                self.message = str(exc)
                return
            self.message = ""
            self.job = Job(self.song, options)
            self.row = 0
        elif key == "saved":
            try:
                chart = load_chart(self.saved_chart())
            except Exception as exc:
                self.message = str(exc)
                return
            self.message = ""
            self.play(chart)
        else:
            self.change(1)

    def back(self) -> None:
        if self.job is not None:   # the thread finishes on its own, unused
            self.job = None
            self.row = [r[0] for r in self.rows()].index("generate")
        elif self.song is not None:
            self.song, self.row, self.message = None, 0, ""
        else:
            self.running = False

    def command(self, command: str) -> None:
        count = len(self.rows())
        if command in ("up", "down"):
            self.row = (self.row + (1 if command == "down" else -1)) % count
        elif command in ("left", "right"):
            self.change(1 if command == "right" else -1)
        elif command == "select":
            self.select()
        elif command == "back":
            self.back()

    # -- input --------------------------------------------------------------
    def setup_input(self, command: str | None, button: str | None) -> None:
        if button is not None and self.setup.capturing:
            self.setup.capture(button)
        elif command is not None:
            self.setup.command(command, time.perf_counter())
        if self.setup.closed:
            if self.setup.changed and not save_bindings(self.bindings_file, self.setup.bindings):
                self.message = "Could not save the buttons."
            self.setup = None

    def handle(self, event) -> None:
        kind, button = self.pads.handle(event)
        if event.type == pygame.QUIT:
            self.running = False
        elif event.type == pygame.DROPFILE and self.job is None:
            self.choose_song(Path(event.file))
        elif kind == "press":
            if self.setup is not None:
                self.setup_input(MENU_BUTTONS.get(button), button)
            elif button == "start":
                self.command("select")
            elif button == "y" and self.job is None:
                self.setup = SetupMenu(load_bindings(self.bindings_file))
            elif button in MENU_BUTTONS:
                self.command(MENU_BUTTONS[button])
        elif event.type == pygame.KEYDOWN:
            if self.setup is not None:
                self.setup_input(MENU_KEYS.get(event.key), None)
            elif event.key == pygame.K_SPACE:
                self.command("select")
            elif event.key == pygame.K_F1 and self.job is None:
                self.setup = SetupMenu(load_bindings(self.bindings_file))
            elif self.rows()[self.row][0] == "bpm" and event.unicode.isdigit():
                self.bpm = (self.bpm + event.unicode)[-3:]
            elif self.rows()[self.row][0] == "bpm" and event.key == pygame.K_BACKSPACE:
                self.bpm = self.bpm[:-1]
            elif event.key in MENU_KEYS:
                self.command(MENU_KEYS[event.key])
        elif event.type in (pygame.MOUSEMOTION, pygame.MOUSEBUTTONDOWN) and self.setup is None:
            for index, rect in enumerate(self._row_rects[:len(self.rows())]):
                if not rect.collidepoint(event.pos):
                    continue
                self.row = index
                if event.type == pygame.MOUSEBUTTONDOWN and event.button == 1:
                    if self.rows()[index][2]:      # a setting: left or right half
                        self.change(-1 if event.pos[0] < rect.centerx + 60 else 1)
                    else:
                        self.select()

    # -- drawing ------------------------------------------------------------
    def draw(self) -> None:
        if self.setup is not None:
            draw_setup_menu(self.screen, self.setup, self.pads.connected)
            return
        layout = self.visuals.background(self.screen)
        width, height = self.screen.get_size()
        center = width // 2
        title, medium, small = (pygame.font.Font(None, size) for size in (64, 34, 23))
        shade = pygame.Surface((width, height), pygame.SRCALPHA)
        shade.fill((10, 5, 28, 175))
        self.screen.blit(shade, (0, 0))

        now = time.perf_counter()
        for lane in range(3):              # orbs drifting down behind the menu
            phase = (now * 0.45 + lane * 0.37) % 1.0
            self.visuals.orb(self.screen, lane, (1.0 - phase) * 1.6)

        draw_text(self.screen, "RHYTHMGAME", title, TEXT, (center, 62))
        subtitle = self.song.name[:60] if self.song else "Drop a song here, or open one"
        draw_text(self.screen, subtitle, small, GOOD if self.song else MUTED, (center, 108))

        rows = self.rows()
        self.row = min(self.row, len(rows) - 1)
        top = 160 if len(rows) > 4 else height // 2 - 40
        step = min(58, (height - top - 120) // max(len(rows), 1))
        if self.job is not None:
            top = height // 2 + 60
            draw_text(self.screen, self.job.status, medium, TEXT, (center, height // 2 - 40))
            for i in range(10):
                angle = now * 5 - i * 0.55
                point = (center + math.cos(angle) * 30, height // 2 + 15 + math.sin(angle) * 30)
                pygame.draw.circle(self.screen, (235, 80, 255), point, max(2, 8 - i // 2 - 1))

        self._row_rects = []
        for index, (key, label, value) in enumerate(rows):
            rect = pygame.Rect(0, 0, 500, step - 8)
            rect.center = (center, top + index * step)
            self._row_rects.append(rect)
            selected = index == self.row
            panel = pygame.Surface(rect.size, pygame.SRCALPHA)
            color = (130, 70, 220, 235) if selected else (*PANEL, 205)
            pygame.draw.rect(panel, color, panel.get_rect(), border_radius=14)
            self.screen.blit(panel, rect)
            if selected:
                pygame.draw.rect(self.screen, (215, 170, 255), rect, 2, border_radius=14)
            if value:
                draw_text(self.screen, label, medium, TEXT, (rect.x + 120, rect.centery))
                shown = f"<  {value}  >" if selected else value
                draw_text(self.screen, shown, medium, PERFECT, (rect.right - 120, rect.centery))
            else:
                draw_text(self.screen, label, medium, TEXT, rect.center)

        draw_text(self.screen, self.message[:100], small, MISS, (center, height - 68))
        hint = (
            f"Controller: D-pad move, A choose, B back, "
            f"{describe(load_bindings(self.bindings_file), 'setup')} buttons"
            if self.pads.connected else "Arrows move   Enter choose   Esc back   F1 controller setup"
        )
        draw_text(self.screen, hint, small, MUTED, (center, height - 36))

    def step(self) -> None:
        """One frame."""
        if self.setup is not None:
            self.setup.tick(time.perf_counter())
        for event in pygame.event.get():
            self.handle(event)
            if not self.running:
                return
        if self.job is not None and self.job.done:
            job, self.job = self.job, None
            self.row = [r[0] for r in self.rows()].index("generate")
            if job.error:
                self.message = job.error
            else:
                chart, saved = job.result
                self.message = "" if saved else "The chart could not be saved next to the song."
                self.play(chart)
                if not self.running:
                    return
        self.draw()
        pygame.display.flip()

    def run(self, song: Path | None = None) -> None:
        try:
            self.choose_song(song)
            while self.running:
                self.clock.tick(60)
                pygame.display.set_caption("RhythmGame")
                self.step()
        finally:
            self.pads.close()
            pygame.quit()
