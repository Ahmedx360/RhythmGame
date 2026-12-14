from __future__ import annotations

import time
from pathlib import Path
from typing import Any

import pygame

from controller_config import (
    ACTIONS, LANE_ACTIONS, SetupMenu, action_for, config_path, describe,
    load_bindings, save_bindings,
)
from game_core import chord_lanes
from gamepad import Gamepads
from judge import Judge
from visuals import VISIBLE_SECONDS, Visuals

WIDTH, HEIGHT = 1000, 760
FPS = 120
LEAD_IN = 2.0          # countdown before the music starts
OFFSET_STEP = 0.01     # per press of [ or ]
OFFSET_LIMIT = 0.30
LANE_NAMES = ("LEFT", "MIDDLE", "RIGHT")
LANE_KEYS = (
    (pygame.K_a, pygame.K_LEFT),
    (pygame.K_s, pygame.K_DOWN),
    (pygame.K_d, pygame.K_RIGHT),
)
LANE_COLORS = ((90, 170, 255), (190, 130, 255), (255, 120, 180))
BACKGROUND = (16, 10, 40)
PANEL = (44, 26, 88)
TEXT = (240, 236, 255)
MUTED = (160, 148, 200)
PERFECT = (255, 221, 115)
GOOD = (100, 225, 215)
MISS = (255, 105, 135)
FAR_TEXT_Y = 190       # height of the judgement text
MESSAGE_COLORS = {
    "PERFECT": PERFECT, "GREAT": GOOD, "GOOD": GOOD, "HOLD!": PERFECT,
    "MISS": MISS, "RELEASED": MISS,
}


# Fixed controls for the setup screen, so bad bindings can never lock it.
MENU_KEYS = {
    pygame.K_UP: "up", pygame.K_DOWN: "down", pygame.K_LEFT: "left",
    pygame.K_RIGHT: "right", pygame.K_RETURN: "select",
    pygame.K_DELETE: "clear", pygame.K_BACKSPACE: "clear",
    pygame.K_ESCAPE: "back", pygame.K_F1: "back",
}
MENU_BUTTONS = {
    "dpup": "up", "dpdown": "down", "dpleft": "left", "dpright": "right",
    "lefty-": "up", "lefty+": "down", "leftx-": "left", "leftx+": "right",
    "a": "select", "x": "clear", "b": "back", "start": "back",
}


def _format_time(seconds: float) -> str:
    value = max(0, int(seconds))
    return f"{value // 60:02d}:{value % 60:02d}"


def draw_text(screen, value, font, color, center) -> None:
    surface = font.render(value, True, color)
    screen.blit(surface, surface.get_rect(center=center))


def draw_setup_menu(screen, menu: SetupMenu, connected: bool) -> None:
    """The controller button setup screen, shared with the home screen."""
    width, height = screen.get_size()
    center_x = width // 2
    title, medium, small = (pygame.font.Font(None, size) for size in (48, 30, 23))
    screen.fill(BACKGROUND)
    draw_text(screen, "CONTROLLER BUTTONS", title, TEXT, (center_x, 55))
    status = "Controller connected" if connected else "No controller detected"
    draw_text(screen, status, small, GOOD if connected else MISS, (center_x, 95))
    draw_text(screen, "Button 1", small, MUTED, (center_x + 40, 135))
    draw_text(screen, "Button 2", small, MUTED, (center_x + 220, 135))
    labels = [label for _, label in ACTIONS] + ["Reset to defaults", "Done"]
    for row, label in enumerate(labels):
        y = 175 + row * 42
        selected = row == menu.row
        if selected:
            pygame.draw.rect(screen, PANEL, (center_x - 320, y - 19, 640, 38),
                             border_radius=8)
        draw_text(screen, label, medium, TEXT if selected else MUTED, (center_x - 190, y))
        if row >= len(ACTIONS):
            continue
        for slot, name in enumerate(menu.bindings[ACTIONS[row][0]]):
            x = center_x + 40 + slot * 180
            active = selected and slot == menu.slot
            if active:
                pygame.draw.rect(screen, LANE_COLORS[0], (x - 80, y - 17, 160, 34),
                                 2, border_radius=7)
            if active and menu.capturing:
                text, color = "Press a button...", PERFECT
            else:
                text, color = describe({"one": [name]}, "one"), TEXT
            draw_text(screen, text, small, color, (x, y))
    draw_text(screen, menu.message, small, PERFECT, (center_x, height - 90))
    draw_text(screen, "D-pad / arrows: move    A / Enter: change    X / Delete: clear",
              small, MUTED, (center_x, height - 55))
    draw_text(screen, "B / Esc: close", small, MUTED, (center_x, height - 28))


def run_game(
    audio_path: Path,
    chart: dict[str, Any],
    screen: pygame.Surface | None = None,
    pads: Gamepads | None = None,
    timing_offset: float = 0.0,
) -> dict[str, Any]:
    """Play a chart synchronized to the audio playback clock.

    Called with no ``screen`` it opens and closes its own window. The app
    passes its window and controllers in, and gets control back when the
    player leaves the song. Returns the statistics of the last run, the
    timing correction, and whether the whole window was closed.
    """
    own_window = screen is None
    if own_window:
        pygame.init()
        screen = pygame.display.set_mode((WIDTH, HEIGHT), pygame.RESIZABLE)
    pygame.display.set_caption("RhythmGame")
    clock = pygame.time.Clock()

    try:
        if not pygame.mixer.get_init():
            pygame.mixer.init(frequency=44100, size=-16, channels=2, buffer=512)
        pygame.mixer.music.load(str(audio_path))
        pygame.mixer.music.set_volume(0.85)
    except pygame.error as exc:
        if own_window:
            pygame.quit()
        raise RuntimeError(
            "This audio file could not be opened for playback. "
            f"Check that it is a valid MP3 and try again.\n\n{exc}"
        ) from exc

    font_title = pygame.font.Font(None, 48)
    font_large = pygame.font.Font(None, 46)
    font_medium = pygame.font.Font(None, 30)
    font_small = pygame.font.Font(None, 23)
    font_tiny = pygame.font.Font(None, 19)

    notes = chart["notes"]
    duration = float(chart["metadata"]["duration"])
    bpm = chart["metadata"].get("bpm")
    difficulty = chart["metadata"].get("difficulty", "Unknown")
    chords = chord_lanes(notes)
    hold_count = sum(1 for note in notes if note["duration"] > 0)
    judge = Judge(notes)
    visuals = Visuals()

    started = False
    paused = False
    finished = False
    last_song_time = 0.0
    music_started = False
    clock_origin = 0.0      # perf_counter value that corresponds to song time 0
    message_seen = 0
    message_until = 0
    lane_flash_until = [0.0, 0.0, 0.0]
    running = True
    window_closed = False
    own_pads = pads is None
    pads = pads or Gamepads()
    bindings_file = config_path()
    bindings = load_bindings(bindings_file)
    menu: SetupMenu | None = None

    def reset_song() -> None:
        nonlocal started, paused, finished, last_song_time, music_started
        nonlocal message_seen, message_until
        judge.reset()
        pygame.mixer.music.stop()
        started = False
        paused = False
        finished = False
        music_started = False
        last_song_time = 0.0
        message_seen = message_until = 0

    def current_song_time() -> float:
        """Audio position in seconds; negative during the count-in."""
        nonlocal last_song_time, finished, music_started, clock_origin
        if not started:
            return 0.0
        if paused:
            return last_song_time
        if finished:
            return duration

        now = time.perf_counter()
        estimate = now - clock_origin
        if not music_started:
            if estimate >= 0:
                pygame.mixer.music.play()
                music_started = True
                clock_origin = now
                estimate = 0.0
        else:
            position_ms = pygame.mixer.music.get_pos()
            if position_ms >= 0:
                # The mixer position moves in buffer-sized steps. Follow it
                # gently with a smooth timer so notes do not judder.
                drift = position_ms / 1000.0 - estimate
                correction = drift if abs(drift) > 0.08 else drift * 0.05
                clock_origin -= correction
                estimate += correction
            elif not pygame.mixer.music.get_busy():
                finished = True
                estimate = duration
        last_song_time = max(last_song_time, estimate)
        return min(last_song_time, duration)

    def start_song() -> None:
        nonlocal started, paused, finished, last_song_time, music_started
        nonlocal clock_origin
        started = True
        paused = False
        finished = False
        music_started = False
        last_song_time = -LEAD_IN
        clock_origin = time.perf_counter() + LEAD_IN

    def press_lane(lane: int, source: str, song_time: float) -> None:
        lane_flash_until[lane] = pygame.time.get_ticks() / 1000.0 + 0.16
        judge.press(lane, source, song_time - timing_offset)

    def release(source: str, song_time: float) -> None:
        judge.release(source, song_time - timing_offset, paused=paused)

    def toggle_play(song_time: float) -> None:
        """Start, pause, resume or replay, depending on the current state."""
        nonlocal paused, clock_origin, last_song_time
        if finished:
            reset_song()
            start_song()
        elif not started:
            start_song()
        elif paused:
            if music_started:
                pygame.mixer.music.unpause()
            clock_origin = time.perf_counter() - last_song_time
            paused = False
            judge.resume(last_song_time - timing_offset)
        else:
            last_song_time = song_time
            pygame.mixer.music.pause()
            paused = True

    def shift_timing(step: float) -> None:
        nonlocal timing_offset
        timing_offset = round(
            max(-OFFSET_LIMIT, min(OFFSET_LIMIT, timing_offset + step)), 2
        )

    def open_menu() -> None:
        nonlocal menu
        menu = SetupMenu(bindings)

    def close_menu() -> None:
        nonlocal menu
        if menu.changed and not save_bindings(bindings_file, bindings):
            judge.message = "COULD NOT SAVE BUTTONS"
            judge.message_count += 1
        menu = None

    def on_button(name: str, song_time: float) -> None:
        nonlocal running
        if menu is not None:
            if menu.capturing:
                menu.capture(name)
            elif name in MENU_BUTTONS:
                menu.command(MENU_BUTTONS[name], time.perf_counter())
            return
        action = action_for(bindings, name)
        playing = started and not paused and not finished
        if action in LANE_ACTIONS:
            if playing:
                press_lane(LANE_ACTIONS.index(action), f"pad:{name}", song_time)
            elif paused:
                judge.keep_down(LANE_ACTIONS.index(action), f"pad:{name}")
        elif action == "start":
            toggle_play(song_time)
        elif not playing:  # these never interrupt a song by accident
            if action == "offset_down":
                shift_timing(-OFFSET_STEP)
            elif action == "offset_up":
                shift_timing(OFFSET_STEP)
            elif action == "setup":
                open_menu()
            elif action == "quit":
                running = False

    def draw_playfield(chart_time: float, seconds: float) -> None:
        layout = visuals.background(screen)
        if not started:
            return
        # Hold ribbons go underneath every orb.
        running_holds = set(judge.active.values())
        first = 0
        for index, note in enumerate(notes):
            head = note["time"] - chart_time
            if head > VISIBLE_SECONDS:
                break
            if not note["duration"]:
                continue
            active = index in running_holds
            if active or not judge.judged[index]:
                visuals.trail(screen, note["lane_index"], head,
                              head + note["duration"], active)
        visible = [
            (index, note) for index, note in enumerate(notes)
            if not judge.judged[index]
            and -0.2 <= note["time"] - chart_time <= VISIBLE_SECONDS
        ]
        for _, note in visible:
            used = chords.get(note["time"])
            if used and note["lane_index"] == used[0]:
                visuals.chord_link(screen, used, note["time"] - chart_time)
        for _, note in reversed(visible):     # nearest orbs are drawn last
            visuals.orb(screen, note["lane_index"], note["time"] - chart_time)
        for lane in range(3):
            left = lane_flash_until[lane] - seconds
            if lane in judge.active:
                visuals.pad_burst(screen, lane, seconds, 1.0)
            elif left > 0:
                visuals.pad_burst(screen, lane, seconds, left / 0.16)

    def draw_hud(song_time: float, chart_time: float, now_ticks: int) -> None:
        width, height = screen.get_size()
        center_x = width // 2
        layout = visuals.layout
        pygame.draw.rect(screen, (50, 34, 96), (0, 0, width, 5))
        progress = max(0.0, min(1.0, song_time / max(0.01, duration)))
        pygame.draw.rect(screen, (90, 225, 255), (0, 0, int(width * progress), 5))
        draw_text(screen, audio_path.stem[:40], font_medium, TEXT, (center_x, 34))
        bpm_label = f"{bpm:.0f} BPM" if isinstance(bpm, (int, float)) else ""
        draw_text(screen, f"{difficulty}   {bpm_label}", font_tiny, MUTED, (center_x, 58))
        draw_text(screen, "SCORE", font_tiny, MUTED, (90, 34))
        draw_text(screen, f"{judge.score:,}", font_title, TEXT, (90, 62))
        draw_text(screen, "ACCURACY", font_tiny, MUTED, (width - 90, 34))
        draw_text(screen, f"{judge.accuracy:.1f}%", font_title, TEXT, (width - 90, 62))
        if judge.combo > 1:
            draw_text(screen, str(judge.combo), font_title, TEXT, (90, 130))
            draw_text(screen, "COMBO", font_tiny, MUTED, (90, 156))
        if now_ticks < message_until:
            draw_text(screen, judge.message, font_large,
                      MESSAGE_COLORS.get(judge.message, MISS), (center_x, FAR_TEXT_Y))
        for lane in range(3):
            x = layout.point(lane, 0.0)[0]
            controls = (
                describe(bindings, LANE_ACTIONS[lane]) if pads.connected
                else ("A / Left", "S / Down", "D / Right")[lane]
            )
            draw_text(screen, controls, font_tiny, MUTED, (x, layout.hit_y + 82))
        draw_text(screen, f"{_format_time(song_time)} / {_format_time(duration)}",
                  font_tiny, MUTED, (center_x, height - 22))
        draw_text(screen, f"Timing {timing_offset * 1000:+.0f} ms   [ / ]",
                  font_tiny, MUTED, (width - 115, height - 22))

    def draw_overlay(song_time: float) -> None:
        width, height = screen.get_size()
        center_x, mid = width // 2, height // 2

        def line(text, font, color, dy):
            draw_text(screen, text, font, color, (center_x, mid + dy))

        if not started or paused or finished:
            overlay = pygame.Surface((width, height), pygame.SRCALPHA)
            overlay.fill((8, 4, 24, 190))
            screen.blit(overlay, (0, 0))
            back = "ESC: close" if own_window else "ESC: back to menu"
            if not started:
                line("READY?", font_title, TEXT, -70)
                line("Press SPACE to start the song", font_medium, GOOD, -18)
                line("Tap the orbs on the pads with A / S / D or the arrow keys",
                     font_small, MUTED, 24)
                if hold_count:
                    line("Keep the key down for long ribbons", font_small, MUTED, 50)
                line(f"{len(notes)} notes  •  {hold_count} holds", font_small, TEXT, 88)
                hint = (
                    f"Controller: {describe(bindings, 'start')} to start, "
                    f"{describe(bindings, 'setup')} to change buttons"
                    if pads.connected else "F1: controller button setup"
                )
                line(hint, font_small, GOOD if pads.connected else MUTED, 122)
                line(back, font_small, MUTED, 156)
            elif paused:
                line("PAUSED", font_title, TEXT, -20)
                line("Press SPACE to resume", font_medium, GOOD, 30)
                line(back, font_small, MUTED, 70)
            else:
                line("SONG COMPLETE", font_title, TEXT, -100)
                line(f"{judge.score:,}", font_title, PERFECT, -50)
                line(f"Accuracy {judge.accuracy:.1f}%   Perfect {judge.perfect}   "
                     f"Good {judge.good}   Miss {judge.misses}", font_small, TEXT, 6)
                line(f"Max combo: {judge.max_combo}", font_medium, GOOD, 46)
                line(f"SPACE: play again   •   {back}", font_small, MUTED, 96)
        if started and not paused and song_time < 0:
            line(str(int(-song_time) + 1), font_title, TEXT, -90)

    try:
        while running:
            clock.tick(FPS)
            now_ticks = pygame.time.get_ticks()
            song_time = current_song_time()

            if menu is not None:
                menu.tick(time.perf_counter())

            for event in pygame.event.get():
                kind, button = pads.handle(event)
                if event.type == pygame.QUIT:
                    running = False
                    window_closed = True
                elif kind == "press":
                    on_button(button, song_time)
                elif kind == "release":
                    release(f"pad:{button}", song_time)
                elif kind == "removed":
                    if started and not paused and not finished:
                        toggle_play(song_time)  # pause until it is back
                    for name in [s for lane in judge.held for s in lane if s.startswith("pad:")]:
                        release(name, song_time)
                elif event.type == pygame.KEYUP:
                    release(f"key:{event.key}", song_time)
                elif event.type == pygame.KEYDOWN:
                    playing = started and not paused and not finished
                    if menu is not None:
                        if event.key in MENU_KEYS:
                            menu.command(MENU_KEYS[event.key], time.perf_counter())
                    elif event.key == pygame.K_ESCAPE:
                        running = False
                    elif event.key == pygame.K_SPACE:
                        toggle_play(song_time)
                    elif event.key == pygame.K_F1 and not playing:
                        open_menu()
                    elif event.key == pygame.K_LEFTBRACKET:
                        shift_timing(-OFFSET_STEP)
                    elif event.key == pygame.K_RIGHTBRACKET:
                        shift_timing(OFFSET_STEP)
                    elif event.key == pygame.K_r and finished:
                        reset_song()
                    else:
                        for lane, keys in enumerate(LANE_KEYS):
                            if event.key in keys and playing:
                                press_lane(lane, f"key:{event.key}", song_time)
                            elif event.key in keys and paused:
                                judge.keep_down(lane, f"key:{event.key}")

                if menu is not None and menu.closed:
                    close_menu()

            # What the player hears right now, after their latency correction.
            chart_time = song_time - timing_offset

            if started and not paused and not finished:
                judge.update(chart_time)
                if (music_started and not pygame.mixer.music.get_busy()
                        and song_time >= duration - 0.25):
                    finished = True
            if finished and (judge.active or not all(judge.judged)):
                judge.finish()
            if judge.message_count != message_seen:
                message_seen = judge.message_count
                message_until = now_ticks + 520

            draw_playfield(chart_time, now_ticks / 1000.0)
            draw_hud(song_time, chart_time, now_ticks)
            draw_overlay(song_time)
            if menu is not None:
                draw_setup_menu(screen, menu, pads.connected)
            pygame.display.flip()
    finally:
        if menu is not None:
            close_menu()
        if own_pads:
            pads.close()
        pygame.mixer.music.stop()
        pygame.mixer.music.unload()
        if own_window:
            pygame.quit()
    return {
        "hits": judge.hits, "misses": judge.misses, "perfect": judge.perfect,
        "good": judge.good, "score": judge.score, "max_combo": judge.max_combo,
        "timing_offset": timing_offset, "window_closed": window_closed,
    }
