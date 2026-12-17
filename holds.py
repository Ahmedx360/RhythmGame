"""Find sustained sounds and turn them into playable hold notes."""

from __future__ import annotations

import numpy as np

from rhythm_analysis import Features

FALL_AT = 0.5        # a sound has ended once it drops below this share of its level
MIN_SECONDS = 0.4    # shorter sustains are charted as taps
MIN_BEATS = 0.8
MAX_BEATS = 4.0
RELEASE_GAP = 0.12   # breathing room between a hold's end and the next hit

# difficulty -> (other notes allowed during a hold, largest share of holds)
RULES = {
    "Easy": (0, 0.20),
    "Normal": (2, 0.22),
    "Hard": (5, 0.25),
    "Very Hard": (5, 0.25),
}


def sustain_seconds(features: Features, time: float) -> float:
    """How long the pitched sound starting at ``time`` keeps ringing."""
    spectrum, times = features.spectrum, features.times
    start = int(np.searchsorted(times, time))
    frames = spectrum.shape[1]
    if start < 6 or start + 16 >= frames:
        return 0.0
    before = spectrum[:, start - 6:start - 1].mean(axis=1)
    after = spectrum[:, start + 4:start + 12].mean(axis=1)

    # Bins that are both new with this attack and sharp peaks (tones, not noise).
    peaks = []
    for k in range(4, spectrum.shape[0] - 13):
        if after[k] < after[k - 1] or after[k] <= after[k + 1]:
            continue
        floor = np.median(after[max(0, k - 12):k + 13])
        if after[k] > 6.0 * floor and after[k] - before[k] > 0.5 * after[k]:
            peaks.append(k)
    peaks = sorted(peaks, key=lambda k: after[k], reverse=True)[:3]
    if not peaks or after[peaks].max() < 0.04 * float(features.tone_level):
        return 0.0

    stop = min(frames, start + int(8.0 * features.fps))
    level = sum(spectrum[k - 1:k + 2, start + 4:stop].max(axis=0) for k in peaks)
    reference = float(np.median(level[:8]))
    low_run = 0
    end = len(level)
    for i in range(8, len(level)):
        low_run = low_run + 1 if level[i] < FALL_AT * reference else 0
        struck_again = i > 14 and level[i] > 1.4 * max(level[i - 6], 1e-9)
        if low_run >= 4 or struck_again:
            end = i - (3 if low_run >= 4 else 0)
            break
    return float(max(0.0, times[start + 4 + end - 1] - time))


def hold_end(time: float, sustain: float, beats: np.ndarray) -> float | None:
    """Snap a sustain to a half-beat end time, or None if too short to hold."""
    if len(beats) < 2:
        return None
    period = float(np.median(np.diff(beats)))
    minimum = max(MIN_SECONDS, MIN_BEATS * period)
    if sustain < minimum:
        return None
    end = time + min(sustain, MAX_BEATS * period)
    halves = np.concatenate([beats, (beats[:-1] + beats[1:]) / 2])
    nearest = float(halves[int(np.argmin(np.abs(halves - end)))])
    if abs(nearest - end) <= 0.3 * period:
        end = nearest
    return end if end - time >= minimum else None


def apply_holds(notes: list, difficulty: str) -> None:
    """Set ``hold`` (seconds) on notes and keep the result playable.

    ``notes`` are time-sorted, lane-assigned candidates with ``hold_end`` set
    where the sound sustains. Only one hold is active at a time, nothing lands
    in the held lane, and lanes are moved where needed to guarantee that.
    """
    allowed_inside, share = RULES[difficulty]
    wanted = sorted(
        (i for i, n in enumerate(notes) if n.hold_end is not None),
        key=lambda i: notes[i].hold_end - notes[i].time, reverse=True,
    )[:int(np.ceil(share * len(notes)))]
    chosen = set(wanted)

    active_lane, active_end, previous_free = None, -1.0, None
    for i, note in enumerate(notes):
        note.hold = 0.0
        if note.time < active_end + RELEASE_GAP:
            if note.lane == active_lane:
                free = [lane for lane in range(3) if lane != active_lane]
                note.lane = free[1] if previous_free == free[0] else free[0]
            previous_free = note.lane
            continue
        if i not in chosen:
            continue
        end = note.hold_end
        inside = 0
        for later in notes[i + 1:]:
            if later.time >= end + RELEASE_GAP:
                break
            inside += 1
            if inside > allowed_inside or later.time - note.time < 0.2:
                end = later.time - RELEASE_GAP
                break
        if end - note.time >= MIN_SECONDS * 0.9:
            note.hold = end - note.time
            active_lane, active_end, previous_free = note.lane, end, None
