"""YouTube song library and video-clock gameplay mode for RhythmGame."""

from __future__ import annotations

import math
import sys
import threading
import time
from pathlib import Path
from typing import Any

import pygame

from controller_config import (
    LANE_ACTIONS, SetupMenu, action_for, config_path, load_bindings,
    save_bindings,
)
from game_core import chord_lanes, load_chart
from game_player import (
    BACKGROUND, GOOD, HEIGHT, LANE_KEYS, MENU_BUTTONS, MENU_KEYS, MISS,
    MUTED, PANEL, PERFECT, TEXT, WIDTH, draw_setup_menu, draw_text,
)
from gamepad import Gamepads
from judge import Judge
from visuals import VISIBLE_SECONDS, Visuals
from youtube_player import YouTubePlayer
from youtube_playlist import (
    PlaylistConfigError, PlaylistEntry, find_chart_for_title, load_playlist,
    resolve_video_title,
)


VIDEO_HEADER = 250
VIDEO_WIDTH = 360
VIDEO_HEIGHT = 202
FPS = 120
OFFSET_STEP = 0.01
OFFSET_LIMIT = 0.30


def game_directory() -> Path:
    """Folder beside the EXE in a frozen build, or beside the source files."""
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent


class TrackJob:
    """Resolve a video title and load its matching pre-generated chart off-thread."""

    def __init__(self, entry: PlaylistEntry, directory: Path) -> None:
        self.entry = entry
        self.directory = directory
        self.result: tuple[str, dict[str, Any], Path] | None = None
        self.error: str | None = None
        self.done = False
        self._thread = threading.Thread(
            target=self._run, name="RhythmGameChartLookup", daemon=True
        )
        self._thread.start()

    def _run(self) -> None:
        try:
            title = resolve_video_title(self.entry)
            chart_path = find_chart_for_title(self.directory, title)
            chart = load_chart(chart_path)
            self.result = (title, chart, chart_path)
            self.entry.resolved_title = title
        except Exception as exc:
            self.error = str(exc) or type(exc).__name__
        finally:
            self.done = True


class ModeMenu:
    """Launcher menu for the existing local-song mode and YouTube library."""

    def __init__(self, initial_song: Path | None = None) -> None:
        pygame.init()
        self.screen = pygame.display.set_mode((WIDTH, HEIGHT), pygame.RESIZABLE)
        pygame.display.set_caption("RhythmGame")
        self.clock = pygame.time.Clock()
        self.pads = Gamepads()
        self.visuals = Visuals()
        self.directory = game_directory()
        self.playlist_path = self.directory / "youtube_videos.txt"
        self.entries: list[PlaylistEntry] = []
        self.playlist_error = ""
        try:
            self.entries = load_playlist(self.playlist_path)
        except PlaylistConfigError as exc:
            self.playlist_error = str(exc)
        self.mode = "home"
        self.row = 0
        self.message = ""
        self.job: TrackJob | None = None
        self.title_threads: list[threading.Thread] = []
        self.setup: SetupMenu | None = None
        self.bindings_file = config_path()
        self.running = True
        self.launch_local = False
        self.initial_song = initial_song
        self._row_rects: list[tuple[int, pygame.Rect]] = []
        self.timing_offset = 0.0
        self._start_title_lookups()

    def _start_title_lookups(self) -> None:
        """Resolve URL-only playlist titles in the background for the song list."""
        for entry in self.entries:
            if entry.title_override:
                continue

            def lookup(item: PlaylistEntry = entry) -> None:
                resolve_video_title(item)

            thread = threading.Thread(
                target=lookup, name=f"YouTubeTitle-{entry.video_id}", daemon=True
            )
            thread.start()
            self.title_threads.append(thread)

    def rows(self) -> list[tuple[str, str, str]]:
        if self.job is not None and not self.job.done:
            return [("cancel", "Preparing selected video and chart…", "")]
        if self.mode == "home":
            return [
                ("local", "Local songs  ·  generator and player", ""),
                ("youtube", "YouTube video library", ""),
                ("setup", "Controller buttons", ""),
                ("exit", "Quit", ""),
            ]
        if self.playlist_error:
            return [("playlist_error", self.playlist_error, ""), ("back", "Back", "")]
        if not self.entries:
            return [
                ("playlist_empty", "No videos configured yet", ""),
                ("back", "Back", ""),
            ]
        return [
            (f"track:{index}", entry.display_title, "YOUTUBE")
            for index, entry in enumerate(self.entries)
        ] + [("back", "Back", "")]

    def _select_track(self, index: int) -> None:
        if not 0 <= index < len(self.entries):
            return
        self.message = "Looking up the YouTube title and matching chart…"
        self.job = TrackJob(self.entries[index], self.directory)
        self.row = 0

    def select(self) -> None:
        rows = self.rows()
        if not rows:
            return
        key = rows[self.row][0]
        if key == "local":
            self.launch_local = True
            self.running = False
        elif key == "youtube":
            self.mode = "youtube"
            self.row = 0
            self.message = ""
        elif key == "setup":
            self.setup = SetupMenu(load_bindings(self.bindings_file))
        elif key == "exit":
            self.running = False
        elif key == "back":
            self.mode = "home"
            self.row = 0
            self.message = ""
        elif key == "cancel":
            self.job = None
            self.message = ""
        elif key.startswith("track:"):
            self._select_track(int(key.partition(":")[2]))
        elif key == "playlist_empty":
            self.message = (
                f"Add YouTube links to {self.playlist_path.name}, then restart the game."
            )
        elif key == "playlist_error":
            self.message = self.playlist_error

    def command(self, command: str) -> None:
        count = len(self.rows())
        if command in ("up", "down") and count:
            self.row = (self.row + (1 if command == "down" else -1)) % count
        elif command == "select":
            self.select()
        elif command == "back":
            if self.job is not None:
                self.job = None
                self.message = ""
            elif self.mode == "youtube":
                self.mode = "home"
                self.row = 0
            else:
                self.running = False

    def _setup_input(self, command: str | None, button: str | None) -> None:
        assert self.setup is not None
        if button is not None and self.setup.capturing:
            self.setup.capture(button)
        elif command is not None:
            self.setup.command(command, time.perf_counter())
        if self.setup.closed:
            if self.setup.changed and not save_bindings(
                self.bindings_file, self.setup.bindings
            ):
                self.message = "Could not save the controller buttons."
            self.setup = None

    def handle(self, event) -> None:
        kind, button = self.pads.handle(event)
        if event.type == pygame.QUIT:
            self.running = False
            return

        if self.setup is not None:
            if kind == "press":
                self._setup_input(MENU_BUTTONS.get(button), button)
            elif event.type == pygame.KEYDOWN:
                self._setup_input(MENU_KEYS.get(event.key), None)
            return

        if kind == "press":
            if button == "start":
                self.command("select")
            elif button == "y" and self.job is None:
                self.setup = SetupMenu(load_bindings(self.bindings_file))
            elif button in MENU_BUTTONS:
                self.command(MENU_BUTTONS[button])
        elif event.type == pygame.KEYDOWN:
            if event.key == pygame.K_ESCAPE:
                self.command("back")
            elif event.key in (pygame.K_RETURN, pygame.K_SPACE):
                self.command("select")
            elif event.key == pygame.K_F1 and self.job is None:
                self.setup = SetupMenu(load_bindings(self.bindings_file))
            elif event.key in MENU_KEYS:
                self.command(MENU_KEYS[event.key])
        elif event.type in (pygame.MOUSEMOTION, pygame.MOUSEBUTTONDOWN):
            for row_index, rect in self._row_rects:
                if rect.collidepoint(event.pos):
                    self.row = row_index
                    if event.type == pygame.MOUSEBUTTONDOWN and event.button == 1:
                        self.select()
                    break

    def _draw(self) -> None:
        if self.setup is not None:
            draw_setup_menu(self.screen, self.setup, self.pads.connected)
            return

        self.visuals.background(self.screen)
        width, height = self.screen.get_size()
        center = width // 2
        title = pygame.font.Font(None, 64)
        medium = pygame.font.Font(None, 31)
        small = pygame.font.Font(None, 22)
        for lane in range(3):
            phase = (time.perf_counter() * 0.45 + lane * 0.37) % 1.0
            self.visuals.orb(self.screen, lane, (1.0 - phase) * 1.6)

        heading = "YOUTUBE LIBRARY" if self.mode == "youtube" else "RHYTHMGAME"
        draw_text(self.screen, heading, title, TEXT, (center, 62))
        if self.mode == "youtube":
            subtitle = "Choose a video · chart JSON files stay beside the game"
        else:
            subtitle = "Play local songs or stream a YouTube music video"
        draw_text(self.screen, subtitle, small, MUTED, (center, 108))

        rows = self.rows()
        self.row = min(self.row, max(0, len(rows) - 1))
        top = 160
        step = min(56, max(36, (height - top - 105) // max(1, min(len(rows), 9))))
        visible_count = max(1, (height - top - 105) // step)
        first = max(0, min(self.row - visible_count // 2, len(rows) - visible_count))
        self._row_rects = []

        for visible_index, row_index in enumerate(
            range(first, min(len(rows), first + visible_count))
        ):
            key, label, value = rows[row_index]
            rect = pygame.Rect(0, 0, min(690, width - 48), step - 7)
            rect.center = (center, top + visible_index * step + step // 2)
            self._row_rects.append((row_index, rect))
            selected = row_index == self.row
            panel = pygame.Surface(rect.size, pygame.SRCALPHA)
            color = (130, 70, 220, 235) if selected else (*PANEL, 205)
            pygame.draw.rect(panel, color, panel.get_rect(), border_radius=13)
            self.screen.blit(panel, rect)
            if selected:
                pygame.draw.rect(
                    self.screen, (215, 170, 255), rect, 2, border_radius=13
                )
            shown = label[:64]
            if value:
                draw_text(
                    self.screen, shown, medium, TEXT,
                    (rect.x + rect.width // 2 - 65, rect.centery),
                )
                draw_text(
                    self.screen, value, small,
                    GOOD if selected else MUTED,
                    (rect.right - 62, rect.centery),
                )
            else:
                draw_text(self.screen, shown, medium, TEXT, rect.center)

        if self.job is not None and not self.job.done:
            self.message = "Resolving video title and loading chart…"
        elif self.job is not None and self.job.done:
            self.message = self.job.error or ""
        draw_text(self.screen, self.message[:110], small, MISS, (center, height - 68))
        if self.mode == "youtube":
            hint = (
                f"Playlist: {self.playlist_path.name}   ·   Charts: "
                "Video title.chart.json or Video title.json"
            )
        else:
            hint = "Arrows move   Enter choose   Esc back   F1 controller setup"
        draw_text(self.screen, hint[:110], small, MUTED, (center, height - 35))

    def _video_rect(self, size: tuple[int, int]) -> tuple[int, int, int, int]:
        width, _height = size
        video_width = min(VIDEO_WIDTH, max(240, width - 32))
        video_height = round(video_width * 9 / 16)
        return ((width - video_width) // 2, 8, video_width, video_height)

    def _play_selected_track(
        self, entry: PlaylistEntry, title: str, chart: dict[str, Any]
    ) -> None:
        player: YouTubePlayer | None = None
        try:
            player = YouTubePlayer(entry.video_id, entry.start_seconds)
            window = pygame.display.get_wm_info()
            parent_hwnd = window.get("window")
            if not parent_hwnd:
                raise RuntimeError("Could not attach the YouTube player to the game window.")
            player.attach(parent_hwnd, self._video_rect(self.screen.get_size()))
            self.timing_offset = run_youtube_game(
                self.screen, self.pads, chart, title, player,
                timing_offset=self.timing_offset,
            )
        except Exception as exc:
            self.message = str(exc).splitlines()[0][:110]
        finally:
            if player is not None:
                player.close()
        self.screen = pygame.display.get_surface() or self.screen
        pygame.display.set_caption("RhythmGame")
        self.job = None
        self.row = 0

    def step(self) -> None:
        if self.setup is not None:
            self.setup.tick(time.perf_counter())
        for event in pygame.event.get():
            self.handle(event)
            if not self.running:
                return

        if self.job is not None and self.job.done:
            job = self.job
            self.job = None
            if job.error:
                self.message = job.error
            elif job.result is not None:
                title, chart, _path = job.result
                self._play_selected_track(job.entry, title, chart)
                if not self.running:
                    return

        self._draw()
        pygame.display.flip()

    def run(self) -> None:
        try:
            while self.running and not self.launch_local:
                self.clock.tick(60)
                self.step()
        finally:
            self.pads.close()
            pygame.quit()

        if self.launch_local:
            from rhythm_game import App

            App().run(self.initial_song)


def _video_error_text(error_code: int | None) -> str:
    if error_code is None:
        return ""
    explanations = {
        2: "YouTube rejected the video ID.",
        5: "YouTube could not decode this video in the embedded player.",
        100: "This YouTube video is private, deleted, or unavailable.",
        101: "The video owner does not allow embedded playback.",
        150: "The video owner does not allow embedded playback.",
        153: "YouTube did not receive the required player origin information.",
    }
    return explanations.get(error_code, f"YouTube player error {error_code}.")


def run_youtube_game(
    screen: pygame.Surface,
    pads: Gamepads,
    chart: dict[str, Any],
    title: str,
    video: YouTubePlayer,
    timing_offset: float = 0.0,
) -> float:
    """Play the existing three-lane chart against the embedded YouTube clock."""
    clock = pygame.time.Clock()
    surface_size = screen.get_size()
    width, height = surface_size
    header_height = min(VIDEO_HEADER, max(170, height // 2))
    playfield = screen.subsurface(
        (0, header_height, width, max(1, height - header_height))
    )

    notes = chart["notes"]
    metadata = chart["metadata"]
    duration = float(metadata["duration"])
    bpm = metadata.get("bpm")
    difficulty = metadata.get("difficulty", "Unknown")
    chords = chord_lanes(notes)
    hold_count = sum(1 for note in notes if note["duration"] > 0)
    judge = Judge(notes)
    visuals = Visuals()
    bindings = load_bindings(config_path())

    # The YouTube player starts as soon as its iframe is ready. Start the
    # chart session now, but keep chart time at zero until telemetry confirms
    # that the video is actually PLAYING.
    started = True
    paused = False
    finished = False
    awaiting_playback_start = True
    running = True
    last_song_time = 0.0
    message_seen = 0
    message_until = 0
    lane_flash_until = [0.0, 0.0, 0.0]

    font_title = pygame.font.Font(None, 45)
    font_large = pygame.font.Font(None, 42)
    font_medium = pygame.font.Font(None, 27)
    font_small = pygame.font.Font(None, 21)
    font_tiny = pygame.font.Font(None, 18)

    def song_time() -> tuple[float, int]:
        nonlocal last_song_time, finished, awaiting_playback_start
        snapshot = video.snapshot()
        state = snapshot.player_state
        if state == 1:
            awaiting_playback_start = False
            last_song_time = max(0.0, snapshot.time_seconds - video.start_seconds)
        elif state == 0 and started and not paused and not awaiting_playback_start:
            finished = True
            last_song_time = duration
        return min(last_song_time, duration), state

    def toggle_play() -> None:
        nonlocal started, paused, finished, last_song_time, awaiting_playback_start
        # Ignore an early Space press while YouTube is still initializing;
        # otherwise the first frame could immediately pause the new session.
        if awaiting_playback_start and not paused:
            return
        if finished:
            judge.reset()
            finished = False
            started = True
            paused = False
            awaiting_playback_start = True
            last_song_time = 0.0
            video.restart()
        elif not started:
            started = True
            paused = False
            awaiting_playback_start = True
            last_song_time = 0.0
            video.play()
        elif paused:
            paused = False
            video.play()
            judge.resume(last_song_time - timing_offset)
        else:
            paused = True
            video.pause()

    def shift_timing(step: float) -> None:
        nonlocal timing_offset
        timing_offset = round(
            max(-OFFSET_LIMIT, min(OFFSET_LIMIT, timing_offset + step)), 2
        )

    def press_lane(lane: int, source: str, current_time: float) -> None:
        lane_flash_until[lane] = time.perf_counter() + 0.16
        judge.press(lane, source, current_time - timing_offset)

    def release(source: str, current_time: float) -> None:
        judge.release(source, current_time - timing_offset, paused=paused)

    def on_controller_button(name: str, current_time: float, state: int) -> None:
        action = action_for(bindings, name)
        playing = started and not paused and not finished and state == 1
        if action in LANE_ACTIONS:
            lane = LANE_ACTIONS.index(action)
            if playing:
                press_lane(lane, f"pad:{name}", current_time)
            elif paused:
                judge.keep_down(lane, f"pad:{name}")
        elif action == "start":
            toggle_play()
        elif action == "offset_down" and not playing:
            shift_timing(-OFFSET_STEP)
        elif action == "offset_up" and not playing:
            shift_timing(OFFSET_STEP)
        elif action == "quit" and not playing:
            nonlocal_running[0] = False

    nonlocal_running = [True]
    pygame.display.set_caption(f"RhythmGame — {title}")
    try:
        while running and nonlocal_running[0]:
            clock.tick(FPS)
            # Qt WebEngine owns Chromium's UI/render event plumbing. Pump it
            # alongside Pygame so the embedded browser stays responsive.
            video.process_events()
            now_ticks = pygame.time.get_ticks()
            current_time, player_state = song_time()
            player_error = _video_error_text(video.snapshot().error_code)

            current_size = screen.get_size()
            if current_size != surface_size:
                surface_size = current_size
                width, height = surface_size
                header_height = min(VIDEO_HEADER, max(170, height // 2))
                playfield = screen.subsurface(
                    (0, header_height, width, max(1, height - header_height))
                )
            else:
                width, height = current_size
            video_width = min(VIDEO_WIDTH, max(240, width - 32))
            video_height = round(video_width * 9 / 16)
            video.resize(((width - video_width) // 2, 8, video_width, video_height))

            for event in pygame.event.get():
                kind, button = pads.handle(event)
                if event.type == pygame.QUIT:
                    running = False
                elif kind == "press" and button:
                    on_controller_button(button, current_time, player_state)
                elif kind == "release" and button:
                    release(f"pad:{button}", current_time)
                elif kind == "removed":
                    if started and not paused and not finished:
                        paused = True
                        video.pause()
                elif event.type == pygame.KEYUP:
                    release(f"key:{event.key}", current_time)
                elif event.type == pygame.KEYDOWN:
                    playing = (
                        started and not paused and not finished and player_state == 1
                    )
                    if event.key == pygame.K_ESCAPE:
                        running = False
                    elif event.key == pygame.K_SPACE:
                        toggle_play()
                    elif event.key == pygame.K_LEFTBRACKET and not playing:
                        shift_timing(-OFFSET_STEP)
                    elif event.key == pygame.K_RIGHTBRACKET and not playing:
                        shift_timing(OFFSET_STEP)
                    else:
                        for lane, keys in enumerate(LANE_KEYS):
                            if event.key in keys and playing:
                                press_lane(lane, f"key:{event.key}", current_time)
                            elif event.key in keys and paused:
                                judge.keep_down(lane, f"key:{event.key}")

            current_time, player_state = song_time()
            chart_time = current_time - timing_offset
            playing_now = started and not paused and not finished and player_state == 1
            if playing_now:
                judge.update(chart_time)
            if finished and (judge.active or not all(judge.judged)):
                judge.finish()

            if judge.message_count != message_seen:
                message_seen = judge.message_count
                message_until = now_ticks + 520

            screen.fill(BACKGROUND)
            layout = visuals.background(playfield)
            running_holds = set(judge.active.values())
            for index, note in enumerate(notes):
                head = note["time"] - chart_time
                if head > VISIBLE_SECONDS:
                    break
                if note["duration"]:
                    active = index in running_holds
                    if active or not judge.judged[index]:
                        visuals.trail(
                            playfield, note["lane_index"], head,
                            head + note["duration"], active,
                        )

            visible = [
                (index, note) for index, note in enumerate(notes)
                if not judge.judged[index]
                and -0.2 <= note["time"] - chart_time <= VISIBLE_SECONDS
            ]
            for _, note in visible:
                linked = chords.get(note["time"])
                if linked and note["lane_index"] == linked[0]:
                    visuals.chord_link(
                        playfield, linked, note["time"] - chart_time
                    )
            for _, note in reversed(visible):
                visuals.orb(
                    playfield, note["lane_index"], note["time"] - chart_time
                )

            for lane in range(3):
                remaining = lane_flash_until[lane] - time.perf_counter()
                if lane in judge.active:
                    visuals.pad_burst(
                        playfield, lane, now_ticks / 1000.0, 1.0
                    )
                elif remaining > 0:
                    visuals.pad_burst(
                        playfield, lane, now_ticks / 1000.0, remaining / 0.16
                    )

            progress = max(0.0, min(1.0, current_time / max(0.01, duration)))
            pygame.draw.rect(screen, (50, 34, 96), (0, 0, width, 5))
            pygame.draw.rect(
                screen, (90, 225, 255), (0, 0, int(width * progress), 5)
            )
            draw_text(screen, "SCORE", font_tiny, MUTED, (82, 34))
            draw_text(screen, f"{judge.score:,}", font_title, TEXT, (82, 62))
            draw_text(screen, "ACCURACY", font_tiny, MUTED, (width - 82, 34))
            draw_text(
                screen, f"{judge.accuracy:.1f}%", font_title, TEXT,
                (width - 82, 62),
            )
            draw_text(screen, title[:48], font_medium, TEXT, (width // 2, 222))
            bpm_label = f"{bpm:.0f} BPM" if isinstance(bpm, (int, float)) else ""
            draw_text(
                screen, f"{difficulty}   {bpm_label}", font_tiny, MUTED,
                (width // 2, 242),
            )
            if judge.combo > 1:
                draw_text(screen, str(judge.combo), font_title, TEXT, (82, 132))
                draw_text(screen, "COMBO", font_tiny, MUTED, (82, 157))
            if now_ticks < message_until:
                draw_text(
                    screen, judge.message, font_large,
                    {"PERFECT": PERFECT, "GREAT": GOOD, "GOOD": GOOD,
                     "HOLD!": PERFECT, "MISS": MISS, "RELEASED": MISS}.get(
                        judge.message, MISS
                    ),
                    (width // 2, header_height + 30),
                )

            for lane in range(3):
                x = layout.point(lane, 0.0)[0]
                controls = (
                    ("A / Left", "S / Down", "D / Right")[lane]
                )
                draw_text(
                    screen, controls, font_tiny, MUTED,
                    (x, header_height + layout.hit_y + 82),
                )
            minutes = int(current_time) // 60
            seconds = int(current_time) % 60
            total_minutes = int(duration) // 60
            total_seconds = int(duration) % 60
            draw_text(
                screen, f"{minutes:02d}:{seconds:02d} / "
                f"{total_minutes:02d}:{total_seconds:02d}",
                font_tiny, MUTED, (width // 2, height - 22),
            )
            draw_text(
                screen, f"Timing {timing_offset * 1000:+.0f} ms   [ / ]",
                font_tiny, MUTED, (width - 130, height - 22),
            )

            if (not started or paused or finished or player_error
                    or (started and not paused and player_state != 1)):
                overlay = pygame.Surface((width, height), pygame.SRCALPHA)
                overlay.fill((8, 4, 24, 165))
                screen.blit(overlay, (0, header_height))
                center_y = header_height + max(60, (height - header_height) // 2)
                if player_error:
                    message = player_error
                elif not started:
                    message = "Press SPACE to start the video and chart"
                elif paused:
                    message = "PAUSED  ·  Press SPACE to resume"
                elif finished:
                    message = (
                        f"SONG COMPLETE  ·  {judge.accuracy:.1f}% accuracy  ·  "
                        "SPACE to replay"
                    )
                else:
                    message = "WAITING FOR YOUTUBE…"
                draw_text(screen, message[:75], font_medium, TEXT, (width // 2, center_y))
                if not started:
                    draw_text(
                        screen, f"{len(notes)} notes  ·  {hold_count} holds",
                        font_small, MUTED, (width // 2, center_y + 42),
                    )

            pygame.display.flip()
    finally:
        video.pause()
        pygame.display.set_caption("RhythmGame")

    return timing_offset
