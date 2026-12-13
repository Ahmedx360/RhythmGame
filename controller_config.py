"""Controller button bindings and the setup-menu logic (no Pygame needed)."""

from __future__ import annotations

import json
import os
from pathlib import Path

SLOTS = 2
ACTIONS = (
    ("lane_left", "Left lane"),
    ("lane_middle", "Middle lane"),
    ("lane_right", "Right lane"),
    ("start", "Start / pause"),
    ("offset_down", "Timing -10 ms"),
    ("offset_up", "Timing +10 ms"),
    ("setup", "Button setup"),
    ("quit", "Quit game"),
)
LANE_ACTIONS = ("lane_left", "lane_middle", "lane_right")
# These must never be left without a button, or a pad user gets stuck.
ESSENTIAL = ("start", "setup")
DEFAULT_BINDINGS: dict[str, list[str | None]] = {
    "lane_left": ["dpleft", "x"],
    "lane_middle": ["dpdown", "a"],
    "lane_right": ["dpright", "b"],
    "start": ["start", None],
    "offset_down": ["leftshoulder", None],
    "offset_up": ["rightshoulder", None],
    "setup": ["y", None],
    "quit": ["back", None],
}
INPUT_NAMES = {
    "a": "A", "b": "B", "x": "X", "y": "Y",
    "back": "View", "start": "Menu", "guide": "Guide",
    "leftshoulder": "LB", "rightshoulder": "RB",
    "lefttrigger": "LT", "righttrigger": "RT",
    "leftstick": "L-stick click", "rightstick": "R-stick click",
    "dpup": "D-pad Up", "dpdown": "D-pad Down",
    "dpleft": "D-pad Left", "dpright": "D-pad Right",
    "leftx-": "L-stick Left", "leftx+": "L-stick Right",
    "lefty-": "L-stick Up", "lefty+": "L-stick Down",
    "rightx-": "R-stick Left", "rightx+": "R-stick Right",
    "righty-": "R-stick Up", "righty+": "R-stick Down",
}


def default_bindings() -> dict[str, list[str | None]]:
    return {action: list(slots) for action, slots in DEFAULT_BINDINGS.items()}


def config_path() -> Path:
    override = os.environ.get("RHYTHMGAME_CONFIG")
    if override:
        return Path(override)
    base = os.environ.get("APPDATA")
    root = Path(base) / "RhythmGame" if base else Path.home() / ".config" / "rhythmgame"
    return root / "controller.json"


def load_bindings(path: Path) -> dict[str, list[str | None]]:
    """Read saved bindings, falling back to the defaults if unusable."""
    try:
        saved = json.loads(path.read_text(encoding="utf-8"))
        bindings = default_bindings()
        used: set[str] = set()
        for action, _ in ACTIONS:
            slots = saved.get(action, bindings[action])
            if not isinstance(slots, list):
                return default_bindings()
            clean = []
            for name in (slots + [None] * SLOTS)[:SLOTS]:
                valid = isinstance(name, str) and name in INPUT_NAMES and name not in used
                clean.append(name if valid else None)
                if valid:
                    used.add(name)
            bindings[action] = clean
        if any(not any(bindings[action]) for action in ESSENTIAL):
            return default_bindings()
        return bindings
    except (OSError, ValueError, AttributeError):
        return default_bindings()


def save_bindings(path: Path, bindings: dict[str, list[str | None]]) -> bool:
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(bindings, indent=2), encoding="utf-8")
        return True
    except OSError:
        return False


def action_for(bindings: dict[str, list[str | None]], name: str) -> str | None:
    for action, slots in bindings.items():
        if name in slots:
            return action
    return None


def describe(bindings: dict[str, list[str | None]], action: str) -> str:
    names = [INPUT_NAMES[name] for name in bindings[action] if name]
    return " / ".join(names) or "—"


def assign(
    bindings: dict[str, list[str | None]], action: str, slot: int, name: str | None
) -> bool:
    """Bind ``name`` to one slot, swapping with whoever held it before.

    Returns False, changing nothing, if an essential action would end up with
    no button at all.
    """
    updated = {key: list(slots) for key, slots in bindings.items()}
    previous = updated[action][slot]
    if name is not None:
        for slots in updated.values():
            for index, held in enumerate(slots):
                if held == name:
                    slots[index] = previous
    updated[action][slot] = name
    if any(not any(updated[key]) for key in ESSENTIAL):
        return False
    bindings.update(updated)
    return True


class SetupMenu:
    """State of the button-setup screen.

    Rows are the actions followed by "Reset to defaults" and "Done".
    """

    RESET_ROW = len(ACTIONS)
    DONE_ROW = len(ACTIONS) + 1
    CAPTURE_SECONDS = 5.0

    def __init__(self, bindings: dict[str, list[str | None]]) -> None:
        self.bindings = bindings
        self.row = 0
        self.slot = 0
        self.capture_until: float | None = None
        self.message = ""
        self.closed = False
        self.changed = False

    @property
    def capturing(self) -> bool:
        return self.capture_until is not None

    def tick(self, now: float) -> None:
        if self.capture_until is not None and now > self.capture_until:
            self.capture_until = None
            self.message = "No button pressed. Nothing changed."

    def command(self, command: str, now: float) -> None:
        """Handle up, down, left, right, select, clear or back."""
        if self.capturing:
            if command == "back":
                self.capture_until = None
                self.message = ""
            return
        self.message = ""
        if command == "up":
            self.row = (self.row - 1) % (self.DONE_ROW + 1)
        elif command == "down":
            self.row = (self.row + 1) % (self.DONE_ROW + 1)
        elif command in ("left", "right"):
            self.slot = (self.slot + 1) % SLOTS
        elif command == "back":
            self.closed = True
        elif command == "select":
            if self.row == self.DONE_ROW:
                self.closed = True
            elif self.row == self.RESET_ROW:
                self.bindings.update(default_bindings())
                self.changed = True
                self.message = "Default buttons restored."
            else:
                self.capture_until = now + self.CAPTURE_SECONDS
        elif command == "clear" and self.row < len(ACTIONS):
            self._apply(None)

    def capture(self, name: str) -> None:
        if self.capturing:
            self.capture_until = None
            self._apply(name)

    def _apply(self, name: str | None) -> None:
        if assign(self.bindings, ACTIONS[self.row][0], self.slot, name):
            self.changed = True
        else:
            self.message = "Start and Button setup each need at least one button."
