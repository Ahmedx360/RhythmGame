"""Whole-song structure: how intense each bar is, where sections change, which bars are fills.

This is the first of the two passes over a song. The chart builder (second pass)
uses it to spend notes where the music is busy, keep calm parts open for
holds, and mark fills and section starts for streams and chord accents.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

from rhythm_analysis import Features

BEATS_PER_BAR = 4
MIN_SECTION_BARS = 4
RATE_RANGE = (0.3, 1.75)      # a hand-made chart runs from 1/3 of its average in quiet parts to 1.6x in loud ones
RATE_SLOPE = 0.45             # per unit of intensity (a robust z-score); measured: ln(rate) ~ 0.45 * loudness z


@dataclass
class Section:
    first_bar: int
    last_bar: int              # inclusive
    start: float
    end: float
    energy: float              # mean bar intensity (robust z-score)
    label: str                 # "calm", "steady" or "intense"


@dataclass
class Structure:
    first_bar: int
    starts: np.ndarray         # start time of every bar, plus the end of the last one
    intensity: np.ndarray      # per bar, robust z-score of loudness, activity, bass, brightness
    rate: np.ndarray           # per bar note-rate multiplier, averaging 1 over audible bars
    section_index: np.ndarray  # per bar
    sections: list[Section]

    def _row(self, bar: int) -> int:
        return int(np.clip(bar - self.first_bar, 0, len(self.intensity) - 1))

    def rate_of(self, bar: int) -> float:
        return float(self.rate[self._row(bar)])

    def intensity_of(self, bar: int) -> float:
        return float(self.intensity[self._row(bar)])

    def section_of(self, bar: int) -> int:
        return int(self.section_index[self._row(bar)])

    def is_section_start(self, bar: int) -> bool:
        section = self.sections[self.section_of(bar)]
        return bar == section.first_bar and section.first_bar > self.first_bar

    def bar_at(self, time: float) -> int:
        return int(np.clip(np.searchsorted(self.starts, time, side="right") - 1,
                           0, len(self.intensity) - 1)) + self.first_bar

    def describe(self) -> list[dict]:
        return [{"start": round(s.start, 2), "end": round(s.end, 2),
                 "label": s.label, "energy": round(s.energy, 2)} for s in self.sections]


def beat_time(beats: np.ndarray, position: np.ndarray) -> np.ndarray:
    """Time of a (fractional) beat position, extrapolating past either end."""
    position = np.asarray(position, dtype=float)
    period = float(np.median(np.diff(beats))) if len(beats) > 1 else 0.5
    inside = np.interp(position, np.arange(len(beats)), beats)
    before = beats[0] + position * period
    after = beats[-1] + (position - (len(beats) - 1)) * period
    return np.where(position < 0, before, np.where(position > len(beats) - 1, after, inside))


def _robust_z(values: np.ndarray, floor: float) -> np.ndarray:
    spread = max(1.4826 * float(np.median(np.abs(values - np.median(values)))), floor)
    return (values - np.median(values)) / spread


def _median3(values: np.ndarray) -> np.ndarray:
    if len(values) < 3:
        return values
    padded = np.pad(values, 1, mode="edge")
    return np.median(np.lib.stride_tricks.sliding_window_view(padded, 3), axis=1)


def _novelty(similarity: np.ndarray, half: int) -> np.ndarray:
    """Checkerboard-kernel novelty: high where the bars before and after differ."""
    n = len(similarity)
    novelty = np.zeros(n)
    for i in range(half, n - half + 1):
        before = similarity[i - half:i, i - half:i].mean()
        after = similarity[i:i + half, i:i + half].mean()
        across = similarity[i - half:i, i:i + half].mean()
        novelty[i] = before + after - 2.0 * across
    return novelty


def _boundaries(bar_vectors: np.ndarray) -> list[int]:
    """Bar rows where a new section starts (never row 0)."""
    n = len(bar_vectors)
    if n < 2 * MIN_SECTION_BARS:
        return []
    vectors = (bar_vectors - bar_vectors.mean(axis=0)) / np.maximum(bar_vectors.std(axis=0), 1e-6)
    squared = ((vectors[:, None, :] - vectors[None, :, :]) ** 2).sum(axis=2)
    similarity = np.exp(-squared / max(float(np.median(squared)), 1e-9))
    novelty = _novelty(similarity, half=min(4, max(2, n // 6)))
    threshold = novelty.mean() + 0.8 * novelty.std()
    found: list[int] = []
    for i in np.argsort(-novelty):
        if novelty[i] < threshold or novelty[i] <= 0:
            break
        if i < MIN_SECTION_BARS or n - i < MIN_SECTION_BARS:
            continue
        if all(abs(i - other) >= MIN_SECTION_BARS for other in found):
            found.append(int(i))
    return sorted(found)


def analyze_structure(features: Features, beats: np.ndarray, downbeat: int) -> Structure:
    """Measure every bar of the song and split it into sections."""
    first_bar = (0 - downbeat) // BEATS_PER_BAR
    last_bar = (len(beats) - 1 - downbeat) // BEATS_PER_BAR
    bars = np.arange(first_bar, last_bar + 1)
    starts = beat_time(beats, downbeat + BEATS_PER_BAR * np.arange(first_bar, last_bar + 2))
    frame = np.clip(np.searchsorted(features.times, starts), 0, len(features.times))

    activity = (features.percussive_bands if features.percussive_bands is not None else features.bands).sum(axis=0) + (features.harmonic_onset if features.harmonic_onset is not None else 0.0)
    chroma = np.zeros((len(bars), features.chroma.shape[0]))
    loud, active, bass, bright = (np.zeros(len(bars)) for _ in range(4))
    for row in range(len(bars)):
        a, b = int(frame[row]), max(int(frame[row + 1]), int(frame[row]) + 1)
        b = min(b, len(features.times))
        a = min(a, b - 1)
        loud[row] = np.log(float(features.rms[a:b].mean()) + 1e-4)
        active[row] = np.log(float(activity[a:b].mean()) + 1e-3)
        bass[row] = np.log(float(features.low_energy[a:b].mean()) + 1e-4)
        bright[row] = float(features.brightness[a:b].mean())
        mean = features.chroma[:, a:b].mean(axis=1)
        chroma[row] = mean / max(float(np.linalg.norm(mean)), 1e-9)

    # Loudness leads: a chorus is first of all louder than a verse.
    intensity = (0.45 * _robust_z(loud, 0.15) + 0.30 * _robust_z(active, 0.15)
                 + 0.15 * _robust_z(bass, 0.15) + 0.10 * _robust_z(bright, 0.05))
    intensity = np.clip(_median3(intensity), -2.5, 2.5)

    audible = np.exp(loud) >= 0.15 * float(np.median(np.exp(loud)))
    rate = np.clip(np.exp(RATE_SLOPE * intensity), *RATE_RANGE)
    if audible.any():
        rate /= float(rate[audible].mean())

    shape = np.column_stack([_robust_z(loud, 0.15), _robust_z(active, 0.15),
                             _robust_z(bass, 0.15), _robust_z(bright, 0.05), 1.5 * chroma])
    cuts = [0] + _boundaries(shape) + [len(bars)]
    section_index = np.zeros(len(bars), dtype=int)
    sections: list[Section] = []
    for k, (a, b) in enumerate(zip(cuts[:-1], cuts[1:])):
        section_index[a:b] = k
        energy = float(intensity[a:b].mean())
        label = "calm" if energy <= -0.35 else "intense" if energy >= 0.35 else "steady"
        sections.append(Section(int(bars[a]), int(bars[b - 1]), float(starts[a]),
                                float(starts[b]), energy, label))
    return Structure(first_bar, starts, intensity, rate, section_index, sections)


def find_fills(structure: Structure, counts: dict[int, int]) -> set[int]:
    """Bars that end a phrase with a burst of extra notes (drum rolls, run-ups).

    A bar is busy when it holds clearly more attacks than the bars just before
    it in the same section, so a roll is found even inside a section that
    later grows much denser.
    """
    fills: set[int] = set()
    for section in structure.sections:
        for bar in range(section.first_bar, section.last_bar + 1):
            ends_phrase = (bar - section.first_bar) % 4 == 3 or bar == section.last_bar
            earlier = [counts[b] for b in range(max(section.first_bar, bar - 4), bar)
                       if b in counts]
            if not ends_phrase or len(earlier) < 2 or bar not in counts:
                continue
            typical = float(np.median(earlier))
            if counts[bar] >= max(1.25 * typical, typical + 2):
                fills.add(bar)
    return fills
