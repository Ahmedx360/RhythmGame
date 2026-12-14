"""Scoring rules for taps and holds, independent of graphics and input devices."""

from __future__ import annotations

from typing import Any

from game_core import find_hit, rate_hit

MISS_WINDOW = 0.20
RELEASE_WINDOW = 0.18   # letting go this close to a hold's end still counts
RESUME_GRACE = 0.7      # time to press a held lane again after unpausing
HOLD_BONUS = 500
HOLD_POINTS_PER_SECOND = 300


class Judge:
    """Tracks every note of one play-through.

    A hold counts twice: once for its start and once for keeping it down.
    ``source`` identifies the key or button, so a lane stays held while any of
    its inputs is still down.
    """

    def __init__(self, notes: list[dict[str, Any]]) -> None:
        self.notes = notes
        self.reset()

    def reset(self) -> None:
        self.judged = [False] * len(self.notes)
        self.held: list[set[str]] = [set(), set(), set()]
        self.active: dict[int, int] = {}       # lane -> index of the running hold
        self.grace: dict[int, float] = {}
        self.score = self.combo = self.max_combo = 0
        self.hits = self.misses = self.perfect = self.good = 0
        self.message = ""
        self.message_count = 0                  # changes whenever message does

    @property
    def accuracy(self) -> float:
        return 100.0 * self.hits / max(1, self.hits + self.misses)

    def _say(self, message: str) -> None:
        self.message = message
        self.message_count += 1

    def _success(self, points: int, message: str) -> None:
        self.hits += 1
        self.combo += 1
        self.max_combo = max(self.max_combo, self.combo)
        self.score += points
        self._say(message)

    def _fail(self, message: str = "MISS") -> None:
        self.misses += 1
        self.combo = 0
        self._say(message)

    def press(self, lane: int, source: str, now: float) -> None:
        self.held[lane].add(source)
        if lane in self.active:
            self.grace.pop(lane, None)          # pressed again after a pause
            return
        index = find_hit(self.notes, self.judged, lane, now)
        if index is None:
            if now >= 0:                        # count-in taps are harmless
                self._fail()
            return
        self.judged[index] = True
        note = self.notes[index]
        name, points = rate_hit(note["time"] - now)
        if name == "PERFECT":
            self.perfect += 1
        else:
            self.good += 1
        self._success(points, name)
        if note.get("duration", 0.0) > 0:
            self.active[lane] = index

    def keep_down(self, lane: int, source: str) -> None:
        """Remember an input pressed while paused, without judging it."""
        self.held[lane].add(source)

    def release(self, source: str, now: float, paused: bool = False) -> None:
        for lane, sources in enumerate(self.held):
            if source not in sources:
                continue
            sources.discard(source)
            if not sources and lane in self.active and not paused and lane not in self.grace:
                self._end_hold(lane, now)

    def _end_hold(self, lane: int, now: float) -> None:
        note = self.notes[self.active.pop(lane)]
        self.grace.pop(lane, None)
        end = note["time"] + note["duration"]
        kept = max(0.0, min(now, end) - note["time"])
        self.score += int(kept * HOLD_POINTS_PER_SECOND)
        if now >= end - RELEASE_WINDOW:
            self._success(HOLD_BONUS, "HOLD!")
        else:
            self._fail("RELEASED")

    def resume(self, now: float) -> None:
        """Give the player a moment to grab running holds again."""
        for lane in self.active:
            if not self.held[lane]:
                self.grace[lane] = now + RESUME_GRACE

    def update(self, now: float) -> None:
        for lane, index in list(self.active.items()):
            note = self.notes[index]
            if now >= note["time"] + note["duration"]:
                self._end_hold(lane, now)
            elif lane in self.grace and now > self.grace[lane]:
                self._end_hold(lane, now)
        for index, note in enumerate(self.notes):
            if note["time"] + MISS_WINDOW >= now:
                break
            if not self.judged[index]:
                self.judged[index] = True
                self._fail()

    def finish(self) -> None:
        """Close the run when the audio ends."""
        for lane in list(self.active):
            note = self.notes[self.active[lane]]
            self._end_hold(lane, note["time"] + note["duration"] if self.held[lane] else 0.0)
        for index, done in enumerate(self.judged):
            if not done:
                self.judged[index] = True
                self._fail()
