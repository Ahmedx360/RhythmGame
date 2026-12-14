"""Xbox (and other SDL-supported) controller input for the Pygame player."""

from __future__ import annotations

import pygame
from pygame._sdl2 import controller

PRESS_AT = 0.6     # share of full travel at which a trigger or stick counts
RELEASE_AT = 0.4   # lower than PRESS_AT so a wobbling stick does not repeat

_BUTTONS = {
    getattr(pygame, f"CONTROLLER_BUTTON_{constant}"): name
    for constant, name in (
        ("A", "a"), ("B", "b"), ("X", "x"), ("Y", "y"),
        ("BACK", "back"), ("GUIDE", "guide"), ("START", "start"),
        ("LEFTSTICK", "leftstick"), ("RIGHTSTICK", "rightstick"),
        ("LEFTSHOULDER", "leftshoulder"), ("RIGHTSHOULDER", "rightshoulder"),
        ("DPAD_UP", "dpup"), ("DPAD_DOWN", "dpdown"),
        ("DPAD_LEFT", "dpleft"), ("DPAD_RIGHT", "dpright"),
    )
}
_STICKS = {
    getattr(pygame, f"CONTROLLER_AXIS_{constant}"): name
    for constant, name in (
        ("LEFTX", "leftx"), ("LEFTY", "lefty"),
        ("RIGHTX", "rightx"), ("RIGHTY", "righty"),
    )
}
_TRIGGERS = {
    pygame.CONTROLLER_AXIS_TRIGGERLEFT: "lefttrigger",
    pygame.CONTROLLER_AXIS_TRIGGERRIGHT: "righttrigger",
}


class Gamepads:
    """Keeps controllers open and turns their events into input names."""

    def __init__(self) -> None:
        controller.init()
        self._open: dict[int, controller.Controller] = {}
        self._held: set[tuple[int, str]] = set()
        for index in range(controller.get_count()):
            self._add(index)

    @property
    def connected(self) -> bool:
        return bool(self._open)

    def _add(self, index: int) -> None:
        if not controller.is_controller(index):
            return
        pad = controller.Controller(index)
        self._open[pad.as_joystick().get_instance_id()] = pad

    def handle(self, event) -> tuple[str, str | None]:
        """Return (kind, input name): "press", "release", "removed" or ""."""
        if event.type == pygame.CONTROLLERDEVICEADDED:
            self._add(event.device_index)
        elif event.type == pygame.CONTROLLERDEVICEREMOVED:
            pad = self._open.pop(event.instance_id, None)
            if pad is not None:
                pad.quit()
                self._held = {h for h in self._held if h[0] != event.instance_id}
                return "removed", None
        elif event.type == pygame.CONTROLLERBUTTONDOWN:
            name = _BUTTONS.get(event.button)
            if name:
                return "press", name
        elif event.type == pygame.CONTROLLERBUTTONUP:
            name = _BUTTONS.get(event.button)
            if name:
                return "release", name
        elif event.type == pygame.CONTROLLERAXISMOTION:
            return self._axis(event.instance_id, event.axis, event.value / 32767.0)
        return "", None

    def _axis(self, pad: int, axis: int, value: float) -> tuple[str, str | None]:
        if axis in _TRIGGERS:
            directions = ((_TRIGGERS[axis], value),)
        elif axis in _STICKS:
            directions = ((_STICKS[axis] + "-", -value), (_STICKS[axis] + "+", value))
        else:
            return "", None
        pressed = released = None
        for name, amount in directions:
            key = (pad, name)
            if amount >= PRESS_AT and key not in self._held:
                self._held.add(key)
                pressed = name
            elif amount <= RELEASE_AT and key in self._held:
                self._held.discard(key)
                released = name
        if pressed:
            return "press", pressed
        return ("release", released) if released else ("", None)

    def close(self) -> None:
        for pad in self._open.values():
            pad.quit()
        self._open.clear()
        controller.quit()
