from __future__ import annotations

import time
from pathlib import Path
from typing import Any

import pygame

from controller_config import (
    ACTIONS, LANE_ACTIONS, SetupMenu, action_for, config_path, describe,
    load_bindings, save_bindings,
)
from game_core import HIT_WINDOW, chord_lanes, find_hit, rate_hit
from gamepad import Gamepads

WIDTH, HEIGHT = 1000, 760
FPS = 120
NOTE_SPEED = 360.0
LEAD_IN = 2.0          # countdown before the music starts
OFFSET_STEP = 0.01     # per press of [ or ]
OFFSET_LIMIT = 0.30
MISS_WINDOW = 0.20
LANE_NAMES = ("LEFT", "MIDDLE", "RIGHT")
LANE_KEYS = (
    (pygame.K_a, pygame.K_LEFT),
    (pygame.K_s, pygame.K_DOWN),
    (pygame.K_d, pygame.K_RIGHT),
)
LANE_COLORS = ((60, 190, 255), (180, 130, 255), (255, 110, 150))
BACKGROUND = (12, 14, 25)
PANEL = (22, 27, 45)
TEXT = (238, 242, 255)
MUTED = (142, 153, 180)
PERFECT = (255, 221, 115)
GOOD = (100, 225, 175)
MISS = (255, 105, 125)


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


def run_game(audio_path: Path, chart: dict[str, Any]) -> dict[str, int]:
    """Play a chart synchronized to the MP3 playback clock.

    Returns the hit statistics of the last run when the window is closed.
    """
    pygame.init()
    pygame.display.set_caption("RhythmGame — Chart Test Player")
    screen = pygame.display.set_mode((WIDTH, HEIGHT), pygame.RESIZABLE)
    clock = pygame.time.Clock()

    try:
        if not pygame.mixer.get_init():
            pygame.mixer.init(frequency=44100, size=-16, channels=2, buffer=512)
        pygame.mixer.music.load(str(audio_path))
        pygame.mixer.music.set_volume(0.85)
    except pygame.error as exc:
        pygame.quit()
        raise RuntimeError(
            "Windows could not open this MP3 for playback. "
            f"Check that it is a valid MP3 and try again.\n\n{exc}"
        ) from exc

    font_title = pygame.font.Font(None, 48)
    font_large = pygame.font.Font(None, 42)
    font_medium = pygame.font.Font(None, 30)
    font_small = pygame.font.Font(None, 23)
    font_tiny = pygame.font.Font(None, 19)

    notes = chart["notes"]
    duration = float(chart["metadata"]["duration"])
    bpm = chart["metadata"].get("bpm")
    difficulty = chart["metadata"].get("difficulty", "Unknown")
    judged = [False] * len(notes)
    chords = chord_lanes(notes)

    started = False
    paused = False
    finished = False
    last_song_time = 0.0
    music_started = False
    clock_origin = 0.0      # perf_counter value that corresponds to song time 0
    timing_offset = 0.0     # player's latency correction, kept across replays
    score = 0
    combo = 0
    max_combo = 0
    hit_count = 0
    miss_count = 0
    perfect_count = 0
    good_count = 0
    judgement_text = ""
    judgement_color = TEXT
    judgement_until = 0
    lane_flash_until = [0.0, 0.0, 0.0]
    running = True
    pads = Gamepads()
    bindings_file = config_path()
    bindings = load_bindings(bindings_file)
    menu: SetupMenu | None = None

    def reset_song() -> None:
        nonlocal started, paused, finished, last_song_time, music_started
        nonlocal score, combo, max_combo, hit_count, miss_count
        nonlocal perfect_count, good_count, judgement_text, judgement_until
        for index in range(len(judged)):
            judged[index] = False
        pygame.mixer.music.stop()
        started = False
        paused = False
        finished = False
        music_started = False
        last_song_time = 0.0
        score = combo = max_combo = hit_count = miss_count = 0
        perfect_count = good_count = 0
        judgement_text = ""
        judgement_until = 0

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

    def register_hit(lane: int, song_time: float) -> None:
        nonlocal score, combo, max_combo, hit_count
        nonlocal perfect_count, good_count, miss_count, judgement_text
        nonlocal judgement_color, judgement_until

        lane_flash_until[lane] = pygame.time.get_ticks() / 1000.0 + 0.13
        note_index = find_hit(notes, judged, lane, song_time)

        if note_index is None:
            if song_time < 0:
                return  # tapping along during the count-in is harmless
            miss_count += 1
            combo = 0
            judgement_text = "MISS"
            judgement_color = MISS
            judgement_until = pygame.time.get_ticks() + 520
            return

        judged[note_index] = True
        hit_count += 1
        combo += 1
        max_combo = max(max_combo, combo)

        judgement_text, points = rate_hit(notes[note_index]["time"] - song_time)
        score += points
        if judgement_text == "PERFECT":
            perfect_count += 1
            judgement_color = PERFECT
        else:
            good_count += 1
            judgement_color = GOOD
        judgement_until = pygame.time.get_ticks() + 520

    def draw_text(value, font, color, center) -> None:
        surface = font.render(value, True, color)
        screen.blit(surface, surface.get_rect(center=center))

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
        nonlocal menu, judgement_text, judgement_color, judgement_until
        if menu.changed and not save_bindings(bindings_file, bindings):
            judgement_text = "COULD NOT SAVE BUTTONS"
            judgement_color = MISS
            judgement_until = pygame.time.get_ticks() + 2000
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
                register_hit(LANE_ACTIONS.index(action), song_time - timing_offset)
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

    def draw_menu(width: int, height: int) -> None:
        center_x = width // 2
        screen.fill(BACKGROUND)
        draw_text("CONTROLLER BUTTONS", font_title, TEXT, (center_x, 55))
        status = "Controller connected" if pads.connected else "No controller detected"
        draw_text(status, font_small, GOOD if pads.connected else MISS, (center_x, 95))
        draw_text("Button 1", font_small, MUTED, (center_x + 40, 135))
        draw_text("Button 2", font_small, MUTED, (center_x + 220, 135))
        labels = [label for _, label in ACTIONS] + ["Reset to defaults", "Done"]
        for row, label in enumerate(labels):
            y = 175 + row * 42
            selected = row == menu.row
            if selected:
                pygame.draw.rect(screen, PANEL, (center_x - 320, y - 19, 640, 38),
                                 border_radius=8)
            draw_text(label, font_medium, TEXT if selected else MUTED, (center_x - 190, y))
            if row >= len(ACTIONS):
                continue
            for slot, name in enumerate(bindings[ACTIONS[row][0]]):
                x = center_x + 40 + slot * 180
                active = selected and slot == menu.slot
                if active:
                    pygame.draw.rect(screen, LANE_COLORS[0], (x - 80, y - 17, 160, 34),
                                     2, border_radius=7)
                if active and menu.capturing:
                    text, color = "Press a button...", PERFECT
                else:
                    text = describe({"one": [name]}, "one")
                    color = TEXT
                draw_text(text, font_small, color, (x, y))
        draw_text(menu.message, font_small, PERFECT, (center_x, height - 90))
        draw_text("D-pad / arrows: move    A / Enter: change    X / Delete: clear",
                  font_small, MUTED, (center_x, height - 55))
        draw_text("B / Esc: close", font_small, MUTED, (center_x, height - 28))

    try:
        while running:
            clock.tick(FPS)
            width, height = screen.get_size()
            center_x = width // 2
            now_ticks = pygame.time.get_ticks()
            now_seconds = now_ticks / 1000.0
            song_time = current_song_time()
            # What the player hears right now, after their latency correction.
            chart_time = song_time - timing_offset

            if menu is not None:
                menu.tick(time.perf_counter())

            for event in pygame.event.get():
                kind, button = pads.handle(event)
                if event.type == pygame.QUIT:
                    running = False
                elif kind == "press":
                    on_button(button, song_time)
                elif kind == "removed":
                    if started and not paused and not finished:
                        toggle_play(song_time)  # pause until it is back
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
                    elif playing:
                        for lane, keys in enumerate(LANE_KEYS):
                            if event.key in keys:
                                register_hit(lane, song_time - timing_offset)
                                break

                if menu is not None and menu.closed:
                    close_menu()

            chart_time = song_time - timing_offset

            if started and not paused and not finished:
                for index, note in enumerate(notes):
                    if not judged[index] and chart_time > note["time"] + MISS_WINDOW:
                        judged[index] = True
                        miss_count += 1
                        combo = 0
                        judgement_text = "MISS"
                        judgement_color = MISS
                        judgement_until = now_ticks + 520

                if (music_started and not pygame.mixer.music.get_busy()
                        and song_time >= duration - 0.25):
                    finished = True

            if finished and not all(judged):
                # Notes still waiting when the audio ends count as missed.
                miss_count += judged.count(False)
                judged[:] = [True] * len(judged)
                combo = 0

            screen.fill(BACKGROUND)
            pygame.draw.rect(screen, PANEL, (0, 0, width, 88))
            draw_text("RHYTHMGAME", font_small, MUTED, (105, 25))
            draw_text(audio_path.stem[:34], font_title, TEXT, (center_x, 47))
            bpm_label = f"{bpm:.1f} BPM" if isinstance(bpm, (int, float)) else "BPM —"
            draw_text(bpm_label, font_small, MUTED, (width - 105, 26))
            draw_text(f"{difficulty} chart", font_tiny, MUTED, (width - 105, 55))

            bar_x, bar_y, bar_w = 45, 103, width - 90
            pygame.draw.rect(screen, (43, 49, 70), (bar_x, bar_y, bar_w, 7), border_radius=4)
            progress = min(1.0, song_time / max(0.01, duration))
            pygame.draw.rect(
                screen, (90, 193, 255),
                (bar_x, bar_y, int(bar_w * progress), 7), border_radius=4,
            )

            lane_width = min(190, max(110, (width - 100 - 28) // 3))
            lane_gap = 14
            play_width = lane_width * 3 + lane_gap * 2
            play_left = (width - play_width) // 2
            lane_centers = [
                play_left + i * (lane_width + lane_gap) + lane_width // 2
                for i in range(3)
            ]
            hit_y = min(height - 105, max(440, int(height * 0.80)))
            top_y = 145

            for lane in range(3):
                lane_x = play_left + lane * (lane_width + lane_gap)
                pygame.draw.rect(
                    screen, (21, 27, 45),
                    (lane_x, top_y, lane_width, hit_y - top_y + 55),
                    border_radius=15,
                )
                pygame.draw.rect(
                    screen, LANE_COLORS[lane],
                    (lane_x, top_y, lane_width, 4), border_radius=2,
                )
                draw_text(LANE_NAMES[lane], font_small, LANE_COLORS[lane],
                          (lane_centers[lane], hit_y + 78))
                controls = (
                    describe(bindings, LANE_ACTIONS[lane]) if pads.connected
                    else ("A / Left", "S / Down", "D / Right")[lane]
                )
                draw_text(controls, font_tiny, MUTED, (lane_centers[lane], hit_y + 101))

                flash = now_seconds < lane_flash_until[lane]
                ring_color = TEXT if flash else LANE_COLORS[lane]
                pygame.draw.line(
                    screen, ring_color,
                    (lane_x + 12, hit_y), (lane_x + lane_width - 12, hit_y), 4,
                )
                pygame.draw.circle(screen, ring_color, (lane_centers[lane], hit_y), 24, 3)

            if started:
                visible_seconds = (hit_y - top_y + 60) / NOTE_SPEED
                # Keep falling notes inside the lanes, clear of the score bar.
                screen.set_clip(pygame.Rect(0, top_y, width, height - top_y))
                for shared_time, used in chords.items():
                    remaining = shared_time - chart_time
                    waiting = any(
                        not judged[i] for i, n in enumerate(notes)
                        if n["time"] == shared_time
                    )
                    if waiting and -0.24 <= remaining <= visible_seconds:
                        y = int(hit_y - remaining * NOTE_SPEED)
                        pygame.draw.line(
                            screen, TEXT, (lane_centers[used[0]], y),
                            (lane_centers[used[-1]], y), 6,
                        )
                for index, note in enumerate(notes):
                    if judged[index]:
                        continue
                    remaining = note["time"] - chart_time
                    if remaining > visible_seconds or remaining < -0.24:
                        continue
                    lane = note["lane_index"]
                    x = lane_centers[lane]
                    y = hit_y - remaining * NOTE_SPEED
                    note_rect = pygame.Rect(0, 0, 82, 25)
                    note_rect.center = (x, int(y))
                    pygame.draw.rect(screen, LANE_COLORS[lane], note_rect, border_radius=9)
                    pygame.draw.rect(
                        screen, (245, 248, 255), note_rect.inflate(-10, -8),
                        1, border_radius=6,
                    )
                screen.set_clip(None)

            accuracy = (hit_count / max(1, hit_count + miss_count)) * 100
            draw_text(f"SCORE  {score:,}", font_small, TEXT, (center_x - 260, 137))
            draw_text(f"COMBO  {combo}", font_small, TEXT, (center_x, 137))
            draw_text(f"ACCURACY  {accuracy:.1f}%", font_small, TEXT,
                      (center_x + 260, 137))

            if judgement_text and now_ticks < judgement_until:
                draw_text(judgement_text, font_large, judgement_color, (center_x, hit_y - 72))

            if not started or paused or finished:
                overlay = pygame.Surface((width, height), pygame.SRCALPHA)
                overlay.fill((5, 7, 15, 195))
                screen.blit(overlay, (0, 0))
                if not started:
                    draw_text("READY?", font_title, TEXT, (center_x, height // 2 - 58))
                    draw_text("Press SPACE to start the song", font_medium, GOOD,
                              (center_x, height // 2))
                    draw_text("Hit LEFT / MIDDLE / RIGHT with A / S / D (or arrow keys)",
                              font_small, MUTED, (center_x, height // 2 + 42))
                    draw_text(f"{len(notes)} notes  •  {difficulty}  •  {bpm_label}",
                              font_small, TEXT, (center_x, height // 2 + 84))
                    hint = (
                        f"Controller: {describe(bindings, 'start')} to start, "
                        f"{describe(bindings, 'setup')} to change buttons"
                        if pads.connected else "F1: controller button setup"
                    )
                    draw_text(hint, font_small, GOOD if pads.connected else MUTED,
                              (center_x, height // 2 + 118))
                elif paused:
                    draw_text("PAUSED", font_title, TEXT, (center_x, height // 2 - 20))
                    draw_text("Press SPACE to resume", font_medium, GOOD,
                              (center_x, height // 2 + 30))
                else:
                    draw_text("SONG COMPLETE", font_title, TEXT, (center_x, height // 2 - 100))
                    draw_text(f"{score:,}", font_title, PERFECT, (center_x, height // 2 - 35))
                    draw_text(
                        f"Accuracy {accuracy:.1f}%   Perfect {perfect_count}   "
                        f"Good {good_count}   Miss {miss_count}",
                        font_small, TEXT, (center_x, height // 2 + 18),
                    )
                    draw_text(f"Max combo: {max_combo}", font_medium, GOOD,
                              (center_x, height // 2 + 60))
                    draw_text("Press SPACE to play again  •  ESC to close",
                              font_small, MUTED, (center_x, height // 2 + 110))

            if started and not paused and song_time < 0:
                draw_text(str(int(-song_time) + 1), font_title, TEXT,
                          (center_x, height // 2 - 90))
            draw_text(f"{_format_time(song_time)} / {_format_time(duration)}",
                      font_tiny, MUTED, (center_x, height - 22))
            draw_text(f"Timing {timing_offset * 1000:+.0f} ms   [ / ]",
                      font_tiny, MUTED, (width - 115, height - 22))
            if menu is not None:
                draw_menu(width, height)
            pygame.display.flip()
    finally:
        if menu is not None:
            close_menu()
        pads.close()
        pygame.mixer.music.stop()
        pygame.mixer.music.unload()
        pygame.quit()
    return {
        "hits": hit_count, "misses": miss_count, "perfect": perfect_count,
        "good": good_count, "score": score, "max_combo": max_combo,
    }
