"""Neon perspective graphics for the player, drawn entirely in code."""

from __future__ import annotations

import math

import pygame

DEPTH = 2.6              # how much farther the top of a lane is than the pads
VISIBLE_SECONDS = 1.6    # how long a note takes to travel down a lane
FAR_Y = 118
HOLD_COLORS = (
    ((150, 70, 255), (60, 170, 255)),
    ((170, 80, 255), (60, 235, 255)),
    ((255, 70, 160), (255, 175, 70)),
)
TEXT = (240, 236, 255)
MUTED = (160, 148, 200)


def _lerp(a, b, t):
    return tuple(int(x + (y - x) * t) for x, y in zip(a, b))


class Layout:
    """Where things go for a given window size."""

    def __init__(self, width: int, height: int) -> None:
        self.width, self.height = width, height
        self.center = width / 2
        self.hit_y = height - 150
        self.spread = min(285.0, width * 0.29)
        far_scale = 1.0 / (1.0 + DEPTH)
        self.horizon = (FAR_Y - self.hit_y * far_scale) / (1.0 - far_scale)
        self.unit = min(1.0, self.spread / 285.0)

    def scale(self, remaining: float) -> float:
        """Perspective size of something ``remaining`` seconds from the pads."""
        depth = 1.0 + remaining / VISIBLE_SECONDS * DEPTH
        return 1.0 / max(0.55, depth)

    def point(self, lane: int, remaining: float) -> tuple[float, float, float]:
        s = self.scale(remaining)
        return (
            self.center + (lane - 1) * self.spread * s,
            self.horizon + (self.hit_y - self.horizon) * s,
            s,
        )


def _glow(radius: int, color, strength: float = 1.0) -> pygame.Surface:
    """A soft round light, meant to be added onto the screen."""
    surface = pygame.Surface((radius * 2, radius * 2))
    for r in range(radius, 0, -2):
        level = (1 - r / radius) ** 1.6 * strength
        pygame.draw.circle(surface, [min(255, int(c * level)) for c in color],
                           (radius, radius), r)
    return surface


def _orb(radius: int = 64) -> pygame.Surface:
    surface = pygame.Surface((radius * 2, radius * 2), pygame.SRCALPHA)
    steps = radius
    for i in range(steps):
        t = i / (steps - 1)
        r = radius * (1 - t * 0.93)
        color = _lerp((92, 8, 140), (240, 70, 255), min(1.0, t * 1.5))
        # The bright centre drifts down-right, like light leaving a glass ball.
        pygame.draw.circle(surface, color, (radius + t * radius * 0.08,
                                            radius + t * radius * 0.14), r)
    pygame.draw.circle(surface, (255, 150, 255, 200), (radius, radius), radius, 3)
    shine = pygame.Surface((radius * 2, radius * 2), pygame.SRCALPHA)
    pygame.draw.ellipse(shine, (255, 225, 255, 170),
                        (radius * 0.42, radius * 0.22, radius * 0.72, radius * 0.44))
    pygame.draw.ellipse(shine, (255, 255, 255, 235),
                        (radius * 0.55, radius * 0.32, radius * 0.3, radius * 0.18))
    surface.blit(shine, (0, 0))
    return surface


class Visuals:
    """Caches the artwork and draws the playfield."""

    def __init__(self) -> None:
        self._size = None
        self._orb = _orb()
        self._orbs: dict[int, pygame.Surface] = {}
        self._halos: dict[int, pygame.Surface] = {}
        self.layout: Layout = Layout(1000, 760)

    # -- static scenery -------------------------------------------------
    def _build(self, size: tuple[int, int]) -> None:
        width, height = size
        self._size = size
        self.layout = lay = Layout(width, height)

        background = pygame.Surface(size)
        for y in range(height):
            t = y / height
            color = _lerp((14, 8, 40), (52, 20, 92), math.sin(min(1.0, t * 1.15) * math.pi))
            pygame.draw.line(background, color, (0, y), (width, y))
        for x, color in ((0.08, (0, 70, 120)), (0.92, (90, 10, 100)), (0.5, (30, 25, 90))):
            glow = _glow(int(height * 0.55), color, 0.9)
            background.blit(glow, glow.get_rect(center=(width * x, height * 0.55)),
                            special_flags=pygame.BLEND_RGB_ADD)
        pygame.draw.line(background, (90, 70, 170), (0, lay.hit_y + 4),
                         (width, lay.hit_y + 4), 1)

        rails = pygame.Surface(size, pygame.SRCALPHA)
        for lane in range(3):
            far = lay.point(lane, VISIBLE_SECONDS)
            near = lay.point(lane, 0.0)
            def edge(offset, p):
                return (p[0] + offset * p[2] * lay.unit, p[1])
            pygame.draw.polygon(rails, (18, 6, 44, 190), [
                edge(-50, far), edge(50, far), edge(50, near), edge(-50, near)])
            for side in (-1, 1):
                for offset, width_px, color in (
                    (56, 9, (120, 60, 200, 55)), (52, 5, (150, 80, 220, 130)),
                    (50, 2, (205, 150, 255, 235)), (34, 1, (140, 100, 210, 110)),
                ):
                    pygame.draw.line(rails, color, edge(side * offset, far),
                                     edge(side * offset, near), width_px)
            pygame.draw.line(rails, (200, 190, 255, 90), far[:2], near[:2], 7)
            pygame.draw.line(rails, (245, 245, 255, 215), far[:2], near[:2], 2)
        # Lanes fade in out of the distance.
        fade = pygame.Surface((width, 90), pygame.SRCALPHA)
        for y in range(90):
            pygame.draw.line(fade, (255, 255, 255, int(255 * y / 89)), (0, y), (width, y))
        rails.blit(fade, (0, FAR_Y - 2), special_flags=pygame.BLEND_RGBA_MULT)
        background.blit(rails, (0, 0))
        for lane in range(3):
            self._pad(background, lane)
        self._background = background
        self._layer = pygame.Surface(size, pygame.SRCALPHA)

    def _pad(self, surface: pygame.Surface, lane: int) -> None:
        lay = self.layout
        x, y, _ = lay.point(lane, 0.0)
        u = lay.unit

        def oval(color, rx, ry, dy=0.0, width=0):
            pygame.draw.ellipse(surface, color,
                                (x - rx * u, y + (dy - ry) * u, 2 * rx * u, 2 * ry * u),
                                width)

        oval((12, 4, 32), 100, 46, 34)
        oval((48, 20, 108), 95, 43, 24)
        pygame.draw.rect(surface, (48, 20, 108), (x - 95 * u, y, 190 * u, 24 * u))
        oval((96, 52, 190), 95, 43, 24, 2)
        oval((74, 34, 150), 95, 43)
        oval((160, 105, 245), 95, 43, 0, 2)
        oval((38, 16, 90), 76, 33)
        oval((120, 70, 205), 64, 27)
        oval((235, 200, 255), 50, 21)
        oval((150, 60, 210), 42, 17)
        oval((190, 90, 230), 30, 12)

    def background(self, screen: pygame.Surface) -> Layout:
        if screen.get_size() != self._size:
            self._build(screen.get_size())
        screen.blit(self._background, (0, 0))
        return self.layout

    # -- moving things ----------------------------------------------------
    def orb(self, screen: pygame.Surface, lane: int, remaining: float) -> None:
        x, y, s = self.layout.point(lane, remaining)
        radius = max(6, int(43 * s * self.layout.unit))
        image = self._orbs.get(radius)
        if image is None:
            image = self._orbs[radius] = pygame.transform.smoothscale(
                self._orb, (radius * 2, radius * 2))
            self._halos[radius] = _glow(int(radius * 1.7), (170, 30, 210), 0.75)
        center = (round(x), round(y - radius * 0.25))
        halo = self._halos[radius]
        screen.blit(halo, halo.get_rect(center=center), special_flags=pygame.BLEND_RGB_ADD)
        screen.blit(image, image.get_rect(center=center))

    def trail(self, screen: pygame.Surface, lane: int, head: float, tail: float,
              active: bool) -> None:
        """The ribbon of a hold note, from ``head`` to ``tail`` seconds away."""
        head, tail = max(0.0 if active else -0.2, head), min(VISIBLE_SECONDS, tail)
        if tail <= head:
            return
        lay = self.layout
        near_color, far_color = HOLD_COLORS[lane]
        layer = self._layer
        segments = 16
        points = [lay.point(lane, head + (tail - head) * i / segments)
                  for i in range(segments + 1)]
        xs = [p[0] for p in points]
        bounds = pygame.Rect(min(xs) - 60, points[-1][1] - 30,
                             max(xs) - min(xs) + 120, points[0][1] - points[-1][1] + 60)
        layer.fill((0, 0, 0, 0), bounds)
        for half, alpha, white in ((30, 75, 0.0), (19, 245 if active else 215, 0.0),
                                   (3, 235, 0.85)):
            for i, (a, b) in enumerate(zip(points, points[1:])):
                color = _lerp(near_color, far_color, i / (segments - 1))
                color = _lerp(color, (255, 255, 255),
                              min(1.0, white + (0.18 if active else 0.0)))
                wa, wb = half * a[2] * lay.unit, half * b[2] * lay.unit
                pygame.draw.polygon(layer, (*color, alpha), [
                    (a[0] - wa, a[1]), (a[0] + wa, a[1]),
                    (b[0] + wb, b[1]), (b[0] - wb, b[1])])
        x, y, s = points[-1]
        r = 19 * s * lay.unit
        pygame.draw.ellipse(layer, (*far_color, 245), (x - r, y - r * 0.5, 2 * r, r))
        screen.blit(layer, bounds, bounds)

    def chord_link(self, screen, lanes: list[int], remaining: float) -> None:
        first = self.layout.point(lanes[0], remaining)
        last = self.layout.point(lanes[-1], remaining)
        lift = 10 * first[2]
        pygame.draw.line(screen, (225, 205, 255), (first[0], first[1] - lift),
                         (last[0], last[1] - lift), max(2, int(6 * first[2])))

    def pad_burst(self, screen: pygame.Surface, lane: int, seconds: float,
                  power: float) -> None:
        """Blue light and a glass dome over a pad that is being played."""
        lay = self.layout
        x, y, _ = lay.point(lane, 0.0)
        u = lay.unit
        power = max(0.0, min(1.0, power))
        add = pygame.BLEND_RGB_ADD

        width, height = int(170 * u), int(190 * u)
        beam = pygame.Surface((width, height))
        # Nested, fainter-at-the-edge columns give the light a soft outline.
        for share in (1.0, 0.82, 0.64, 0.46, 0.28):
            column = pygame.Surface((width, height))
            for row in range(height):
                t = row / height                      # brightest at the bottom
                half = width / 2 * share * (0.62 + 0.38 * t)
                level = t ** 1.8 * 0.14 * power
                pygame.draw.line(
                    column, (int(30 * level), int(200 * level), int(255 * level)),
                    (width / 2 - half, row), (width / 2 + half, row))
            beam.blit(column, (0, 0), special_flags=add)
        screen.blit(beam, (x - width / 2, y - height + 8), special_flags=add)
        core = _glow(int(70 * u), (50, 190, 255), power)
        core = pygame.transform.smoothscale(core, (int(170 * u), int(80 * u)))
        screen.blit(core, core.get_rect(center=(x, y)), special_flags=add)
        ring = pygame.Rect(0, 0, 134 * u, 60 * u)
        ring.center = (x, y)
        pygame.draw.ellipse(screen, _lerp((60, 40, 140), (190, 255, 255), power), ring, 4)

        dome = pygame.Surface((int(132 * u), int(132 * u)), pygame.SRCALPHA)
        r = dome.get_width() / 2
        pygame.draw.circle(dome, (120, 190, 255, int(55 * power)), (r, r), r)
        pygame.draw.circle(dome, (210, 235, 255, int(170 * power)), (r, r), r, 2)
        pygame.draw.arc(dome, (255, 255, 255, int(220 * power)),
                        (r * 0.3, r * 0.2, r * 1.4, r * 1.4), 1.7, 2.8, 4)
        screen.blit(dome, dome.get_rect(center=(x, y - 34 * u)))

        spark = _glow(max(3, int(6 * u)), (120, 230, 255), power)
        for i in range(14):                           # rising sparks
            phase = (seconds * (0.9 + (i % 5) * 0.17) + i * 0.137) % 1.0
            if phase > 0.85:
                continue
            sx = x + math.sin(i * 2.39) * 48 * u
            sy = y - phase * 120 * u
            screen.blit(spark, spark.get_rect(center=(sx, sy)), special_flags=add)
