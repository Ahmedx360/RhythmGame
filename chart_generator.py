"""Turn analysed audio into a playable three-lane chart."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

import numpy as np

from holds import apply_holds, hold_end, sustain_seconds
from rhythm_analysis import (
    HOP, MAX_TEMPO, Features, StemEvidence, analyze, beat_map, double_time,
    estimate_tempo, find_downbeat, is_swung, refine_beats,
)
from song_structure import Structure, analyze_structure, find_fills

SR = 22050
LANES = ("left", "middle", "right")


@dataclass(frozen=True)
class Level:
    notes_per_second: float  # target in an average-intensity section
    min_gap: float           # seconds between any two hits
    steps_per_beat: int      # finest rhythm this level uses
    jack_gap: float          # same-lane repeats faster than this are avoided
    chords_per_bar: float
    follow: float = 1.0      # share of a bar's audible attacks the chart may use
    rolls: bool = False      # fast fills may use same-lane rolls


LEVELS = {
    "Easy": Level(1.4, 0.34, 2, 0.60, 0.0, 0.45),
    "Normal": Level(2.6, 0.22, 2, 0.34, 0.25, 0.65),
    "Hard": Level(5.0, 0.09, 4, 0.17, 1.15, 0.85, True),
    "Very Hard": Level(6.2, 0.09, 4, 0.17, 1.30, 1.0, True),
}


@dataclass
class Candidate:
    time: float
    grid_time: float | None
    beat: float               # position in beats, counted from the first downbeat
    bar: int
    slot: int                 # position inside the bar, in twelfths of a beat
    strength: float           # loudness of the attack relative to its section
    bands: np.ndarray         # low / mid / high attack strength
    pitch: float
    score: float = 0.0
    lane: int | None = None
    chord: bool = field(default=False)
    hold_end: float | None = None  # where the sound stops, if it sustains
    hold: float = 0.0              # seconds the player keeps the lane pressed
    harmonic_bands: np.ndarray | None = None
    percussive_bands: np.ndarray | None = None
    chroma: np.ndarray | None = None
    stem_roles: np.ndarray | None = None  # bass / guitar / drums evidence


def _window_max(features: Features, values: np.ndarray, time: float,
                radius: float) -> np.ndarray:
    low = np.searchsorted(features.times, time - radius)
    high = max(low + 1, np.searchsorted(features.times, time + radius, side="right"))
    low = min(low, len(features.times) - 1)
    return values[..., low:high].max(axis=-1)


def _window_mean(features: Features, values: np.ndarray, time: float,
                 radius: float) -> np.ndarray:
    low = min(max(0, np.searchsorted(features.times, time - radius)),
              len(features.times) - 1)
    high = max(low + 1, np.searchsorted(features.times, time + radius, side="right"))
    high = min(high, len(features.times))
    return values[..., low:high].mean(axis=-1)


def _onset_envelope(features: Features) -> np.ndarray:
    """Fuse mixed-audio novelty with instrument-specific attacks."""
    onset = np.asarray(features.onset, dtype=np.float32)
    band_peak = np.max(features.bands, axis=0)
    onset_scale = max(float(np.percentile(onset, 95)), 1e-9)
    band_scale = max(float(np.percentile(band_peak, 95)), 1e-9)
    mixed = 0.82 * (onset / onset_scale) + 0.18 * (band_peak / band_scale)
    stems = features.stem_evidence or {}
    weights = {"drums": 0.38, "guitar": 0.37, "bass": 0.20, "other": 0.05}
    fused = [
        weights[name] * evidence.onset / max(float(np.percentile(evidence.onset, 95)), 1e-9)
        for name, evidence in stems.items()
        if name in weights and len(evidence.onset) == len(features.times)
        and len(evidence.times) == len(features.times)
    ]
    return (0.72 * mixed + 0.28 * np.sum(fused, axis=0)).astype(np.float32) if fused else mixed


def _align_stems(features: Features, stems: dict[str, StemEvidence] | None) -> dict[str, StemEvidence]:
    """Align separated-stem evidence to the original mix's frame timestamps."""
    aligned: dict[str, StemEvidence] = {}
    if not stems:
        return aligned
    target = features.times
    for name, evidence in stems.items():
        times = np.asarray(evidence.times, dtype=np.float64).reshape(-1)
        onset = np.asarray(evidence.onset, dtype=np.float32).reshape(-1)
        bands = np.asarray(evidence.bands, dtype=np.float32)
        if name not in {"drums", "guitar", "bass", "other"} or len(times) < 2:
            continue
        if len(onset) != len(times) or bands.shape != (3, len(times)):
            continue
        if not (np.isfinite(times).all() and np.isfinite(onset).all() and np.isfinite(bands).all()):
            continue
        order = np.argsort(times)
        times, onset, bands = times[order], onset[order], bands[:, order]
        unique = np.concatenate(([True], np.diff(times) > 0))
        times, onset, bands = times[unique], onset[unique], bands[:, unique]
        if len(times) < 2:
            continue
        aligned[name] = StemEvidence(
            times=target.astype(np.float32, copy=True),
            onset=np.interp(target, times, onset, left=0.0, right=0.0).astype(np.float32),
            bands=np.stack([np.interp(target, times, row, left=0.0, right=0.0) for row in bands]).astype(np.float32),
        )
    return aligned


def _onset_peaks(features: Features) -> list[tuple[float, float]]:
    """First pass: detect clear transient peaks against adaptive local levels."""
    env = _onset_envelope(features)
    wide = max(1, int(4.0 * features.fps))
    block = max(1, wide // 4)
    loud = float(np.percentile(env, 97))
    local = np.array([
        np.percentile(env[max(0, i - wide):min(len(env), i + wide)], 95)
        for i in range(0, len(env), block)
    ])
    reference = np.maximum(np.repeat(local, block)[:len(env)], 0.25 * loud)

    silence = 0.04 * float(np.percentile(features.rms, 95))
    radius = max(1, int(round(0.04 * features.fps)))
    noise_floor = max(0.045, 1.8 * float(np.median(env)))
    peaks: list[tuple[float, float]] = []
    for i in range(1, len(env) - 1):
        if env[i] < env[max(0, i - radius):i + radius + 1].max():
            continue
        if env[i] <= env[i - 1] or env[i] <= env[i + 1]:
            continue
        audible = features.rms[i:min(len(features.rms), i + radius * 2)].max() > silence
        background = env[max(0, i - radius * 4):min(len(env), i + radius * 4 + 1)].mean()
        if not audible or env[i] <= max(background * 1.18, noise_floor):
            continue
        if env[i] - np.percentile(
            env[max(0, i - radius * 3):min(len(env), i + radius * 3 + 1)], 55
        ) < noise_floor * 0.15:
            continue
        peaks.append((float(features.times[i]), float(env[i] / max(reference[i], 1e-9))))
    return peaks


def _grid_rescue(
    features: Features,
    grid: np.ndarray,
    existing: list[tuple[float, float]],
    floor: float,
    step: float,
) -> list[tuple[float, float]]:
    """Second pass: recover quieter attacks close to plausible beat subdivisions.

    Recovery requires both a local novelty peak and corroboration from at least
    one frequency band, so quiet rhythmic details are added without filling
    every empty grid position.
    """
    env = _onset_envelope(features)
    fps = features.fps
    radius = max(1, int(round(min(0.06, max(0.025, step * 0.20)) * fps)))
    wide = max(1, int(4.0 * fps))
    loud = float(np.percentile(env, 97))
    band_scale = np.maximum(np.percentile(features.bands, 95, axis=1), 1e-9)
    used = [time for time, _ in existing]
    rescued: list[tuple[float, float]] = []

    for target in grid:
        if target < 0.03 or target > features.duration - 0.04:
            continue
        if any(abs(time - target) < max(0.04, step * 0.28) for time in used):
            continue

        center = int(np.searchsorted(features.times, target))
        low = max(1, center - radius)
        high = min(len(env) - 1, center + radius + 1)
        if high <= low:
            continue
        peak_index = low + int(np.argmax(env[low:high]))
        peak = float(env[peak_index])
        if peak < env[peak_index - 1] or peak < env[peak_index + 1]:
            continue

        local_low = max(0, peak_index - wide)
        local_high = min(len(env), peak_index + wide + 1)
        reference = max(
            float(np.percentile(env[local_low:local_high], 95)),
            0.25 * loud,
            1e-9,
        )
        strength = peak / reference
        background = float(
            env[max(0, peak_index - radius * 4):
                min(len(env), peak_index + radius * 4 + 1)].mean()
        )
        band_support = float(np.max(features.bands[:, peak_index] / band_scale))
        if strength < floor * 0.70:
            continue
        if peak <= max(background * 1.22, 0.045):
            continue
        if band_support < max(0.12, floor * 0.40):
            continue

        event_time = float(features.times[peak_index])
        if any(abs(time - event_time) < max(0.04, step * 0.24) for time in used):
            continue
        rescued.append((event_time, strength))
        used.append(event_time)

    return rescued

def _grid_fractions(subdivisions: int, swung: bool) -> list[float]:
    """Build a mixed rhythmic vocabulary for the current feel and difficulty."""
    if swung and subdivisions > 1:
        if subdivisions == 2:
            return [0.0, 2.0 / 3.0]
        return [0.0, 0.25, 1.0 / 3.0, 0.5, 2.0 / 3.0, 0.75]
    return [k / subdivisions for k in range(subdivisions)]

def _candidates(features: Features, beats: np.ndarray, downbeat: int,
                subdivisions: int, swung: bool, floor: float) -> list[Candidate]:
    """Detect attacks, then refine weak events against the musical grid."""
    fractions = _grid_fractions(subdivisions, swung)
    intervals = np.diff(beats)
    grid = np.array([
        beats[i] + f * intervals[i]
        for i in range(len(intervals)) for f in fractions
    ])
    positions = np.array([
        i + f for i in range(len(intervals)) for f in fractions
    ])
    if grid.size == 0:
        return []
    step = float(np.median(intervals)) * min(np.diff(fractions + [1.0]))

    first_pass = _onset_peaks(features)
    second_pass = _grid_rescue(features, grid, first_pass, floor, step)
    peaks = (
        [(time, strength, False) for time, strength in first_pass]
        + [(time, strength, True) for time, strength in second_pass]
    )

    best: dict[tuple[int, int], Candidate] = {}
    for time, strength, recovered in peaks:
        threshold = floor * (0.70 if recovered else 1.0)
        if strength < threshold or time < 0.03 or time > features.duration - 0.04:
            continue
        index = int(np.argmin(np.abs(grid - time)))
        error = abs(grid[index] - time)
        adjacent_gaps = []
        if index > 0:
            adjacent_gaps.append(float(grid[index] - grid[index - 1]))
        if index + 1 < len(grid):
            adjacent_gaps.append(float(grid[index + 1] - grid[index]))
        local_step = min(adjacent_gaps) if adjacent_gaps else step
        on_grid = error <= min(0.06, local_step * 0.34)
        if not on_grid and strength < max(0.7, floor * 2):
            continue
        position = float(positions[index])
        if not on_grid:
            position = float(np.interp(time, beats, np.arange(len(beats))))
        relative = position - downbeat
        twelfth = int(round(relative * 12))
        bar, slot = divmod(twelfth, 48)

        # Sixteenths are useful in fast metal riffs, but weak separation
        # artifacts can create ghost notes between real eighth-note attacks.
        is_sixteenth = slot % 6 == 3
        if (
            not swung
            and subdivisions >= 4
            and is_sixteenth
            and strength < max(0.25, floor * 1.25)
        ):
            continue

        # Once an onset is accepted as belonging to the musical grid, use
        # that grid time consistently instead of retaining small detector jitter.
        note_time = float(grid[index]) if on_grid else time
        candidate = Candidate(
            time=note_time,
            grid_time=float(grid[index]) if on_grid else None,
            beat=relative,
            bar=bar,
            slot=slot,
            strength=strength,
            bands=_window_max(features, features.bands, time, 0.02),
            pitch=float(_window_max(features, features.pitch, time + 0.05, 0.02)),
            stem_roles=np.asarray([
                _window_max(features, features.stem_evidence[name].onset, time, 0.02)[()]
                if features.stem_evidence and name in features.stem_evidence else 0.0
                for name in ("bass", "guitar", "drums")
            ], dtype=np.float32),
            harmonic_bands=_window_max(
                features,
                features.harmonic_bands if features.harmonic_bands is not None else features.bands,
                time,
                0.02,
            ),
            percussive_bands=_window_max(
                features,
                features.percussive_bands if features.percussive_bands is not None else features.bands,
                time,
                0.02,
            ),
            chroma=_window_mean(features, features.chroma, time, 0.035),
        )
        key = (bar, slot)
        if key not in best or strength > best[key].strength:
            best[key] = candidate

    for candidate in best.values():
        if candidate.slot == 0:
            weight = 1.48
        elif candidate.slot % 24 == 0:
            weight = 1.30
        elif candidate.slot % 12 == 0:
            weight = 1.18
        elif candidate.slot % 6 == 0:
            weight = 1.10
        elif swung and candidate.slot % 12 in (4, 8):
            weight = 1.04
        else:
            weight = 0.94
        if candidate.grid_time is None:
            weight *= 0.82
        # Give clear off-beat attacks a modest lift: they add groove without
        # allowing weak syncopation to displace the song's main accents.
        if candidate.slot % 12 in (4, 6, 8) and candidate.strength > 0.65:
            weight += 0.08
        candidate.score = min(candidate.strength, 1.35) * weight
    return sorted(best.values(), key=lambda c: c.time)

def _bar_groups(features: Features, candidates: list[Candidate]) -> dict[int, int]:
    """Map each bar to the first earlier bar that sounds the same."""
    bars = sorted({c.bar for c in candidates})
    rhythm, harmony = {}, {}
    for bar in bars:
        members = [c for c in candidates if c.bar == bar]
        vector = np.zeros((48, 4))
        for c in members:
            vector[c.slot] = [min(c.strength, 1.3), *np.minimum(c.bands, 3.0) / 3.0]
        rhythm[bar] = vector.ravel() / max(np.linalg.norm(vector), 1e-9)
        low = np.searchsorted(features.times, members[0].time)
        high = max(low + 1, np.searchsorted(features.times, members[-1].time + 0.2))
        low = min(low, features.chroma.shape[1] - 1)
        mean = features.chroma[:, low:high].mean(axis=1)
        harmony[bar] = mean / max(np.linalg.norm(mean), 1e-9)

    groups: dict[int, int] = {}
    leaders: list[int] = []
    for bar in bars:
        match = next((
            other for other in leaders
            if float(rhythm[bar] @ rhythm[other]) > 0.86
            and float(harmony[bar] @ harmony[other]) > 0.92
        ), None)
        if match is None:
            leaders.append(bar)
        groups[bar] = bar if match is None else match
    return groups


def _select(features: Features, candidates: list[Candidate], groups: dict[int, int],
            level: Level, rate_scale: float,
            structure: Structure | None = None,
            fills: set[int] | None = None) -> list[Candidate]:
    """Choose the notes to play, bar by bar, within the difficulty's budget."""
    if not candidates:
        return []
    typical_loudness = float(np.percentile(features.rms, 70)) or 1.0
    activity_curve = (
        features.percussive_onset
        if features.percussive_onset is not None
        else features.onset
    )
    typical_activity = max(float(np.percentile(activity_curve, 75)), 1e-6)
    by_bar: dict[int, list[Candidate]] = {}
    for c in candidates:
        by_bar.setdefault(c.bar, []).append(c)

    finest = 12 // level.steps_per_beat
    chosen: list[Candidate] = []
    patterns: dict[int, set[int]] = {}
    carry = 0.0
    for bar in sorted(by_bar):
        members = by_bar[bar]
        start, end = members[0].time, members[-1].time
        span = max((end - start) * (len(members) + 1) / len(members), 0.5)
        inside = (features.times >= start) & (features.times <= start + span)
        loudness = float(features.rms[inside].mean()) if inside.any() else 0.0
        attack_activity = (
            float(np.percentile(activity_curve[inside], 80))
            if inside.any() else 0.0
        )
        loudness_factor = max(loudness / typical_loudness, 0.05) ** 0.5
        attack_factor = max(attack_activity / typical_activity, 0.05) ** 0.5
        # Heavy, compressed mixes may have nearly constant RMS even when the
        # drums/riff become much busier. Let transient activity raise the note
        # budget locally instead of relying on loudness alone.
        intensity = float(np.clip(
            0.68 * loudness_factor + 0.32 * attack_factor,
            0.55,
            1.30,
        ))
        if structure is not None:
            # Whole-song pass: the bar's place in the song (quiet verse versus
            # loud chorus) sets the budget; a hand-made chart swings from a
            # third of its average rate to 1.7x. The local measure above keeps
            # a small say so a sudden break inside a section is still followed.
            intensity = float(np.clip(
                structure.rate_of(bar) ** 0.8 * intensity ** 0.2, 0.3, 1.75))
        if fills and bar in fills:
            intensity *= 1.25
        carry += level.notes_per_second * rate_scale * intensity * span
        budget = int(round(carry))
        # Never ask for more notes than the bar has audible attacks (a
        # hand-made chart takes about two thirds of them).
        audible = sum(1 for c in members if c.strength >= 0.5)
        budget = min(budget, int(round(level.follow * audible)) + 1)

        # A bar that repeats an earlier one reuses that bar's rhythm.
        remembered = patterns.get(groups[bar], set())
        def rank_candidate(c: Candidate) -> tuple[float, float]:
            motif = 0.10 if c.slot in remembered else 0.0
            syncopation = (
                0.06 * min(c.strength, 1.0)
                if c.slot % 12 in (4, 6, 8) else 0.0
            )
            return c.score + motif + syncopation, c.strength

        # Repeated sections keep a recognizable motif, but strong new accents
        # can win; this avoids copying an entire bar mechanically.
        ranked = sorted(members, key=rank_candidate, reverse=True)
        picked: list[Candidate] = []
        for c in ranked:
            if len(picked) >= max(budget, 1):
                break
            # Sixteenth-only positions between eighth-note anchors must have
            # clear transient evidence. This suppresses low-confidence HPSS
            # residue at empty subdivisions while preserving strong fast riffs.
            if (
                level.steps_per_beat >= 4
                and c.slot % 6 == 3
                and c.strength < 0.42
            ):
                continue
            # Off-level subdivisions (e.g. 16ths on Normal) are never charted.
            swing_slot = c.slot % 12 in (4, 8)
            if c.grid_time is not None and c.slot % finest and not swing_slot:
                continue
            neighbours = picked + chosen[-4:]
            if all(abs(c.time - other.time) >= level.min_gap - 0.004
                   for other in neighbours):
                picked.append(c)
        carry = float(np.clip(carry - len(picked), -2.0, 2.0))
        patterns.setdefault(groups[bar], {c.slot for c in picked})
        chosen.extend(sorted(picked, key=lambda c: c.time))
    return chosen


def _lane_preferences(notes: list[Candidate]) -> np.ndarray:
    """Map transient, percussive and harmonic roles into stable lane identities."""
    raw = np.stack([c.bands for c in notes])
    harmonic = np.stack([
        c.harmonic_bands if c.harmonic_bands is not None else c.bands
        for c in notes
    ])
    percussive = np.stack([
        c.percussive_bands if c.percussive_bands is not None else c.bands
        for c in notes
    ])

    def normalize_roles(values: np.ndarray) -> np.ndarray:
        scale = np.maximum(np.percentile(values, 80, axis=0), 1e-6)
        return np.clip(values / scale, 0.0, 4.0) ** 2

    attack_roles = normalize_roles(raw)
    harmonic_roles = normalize_roles(harmonic)
    percussive_roles = normalize_roles(percussive)
    # Percussion establishes the attack's rhythmic role, the blended spectrum
    # keeps broad attack context, and harmonic energy adds melodic identity.
    relative = 0.10 * percussive_roles + 0.62 * attack_roles + 0.28 * harmonic_roles
    semantic = np.stack([
        c.stem_roles if c.stem_roles is not None else np.zeros(3, dtype=np.float32)
        for c in notes
    ])
    if np.any(semantic > 1e-6):
        # bass -> left, guitar -> middle, drums -> right; keep the mix evidence too.
        semantic_roles = normalize_roles(semantic)
        relative = 0.56 * relative + 0.44 * semantic_roles
    preference = relative / np.maximum(relative.sum(axis=1, keepdims=True), 1e-9)

    previous_pitch = notes[0].pitch
    melodic_lane = 1
    for i, note in enumerate(notes):
        if preference[i, 1] >= preference[i, 0] and preference[i, 1] >= preference[i, 2]:
            step = note.pitch - previous_pitch
            if step > 0.08:
                melodic_lane = min(2, melodic_lane + 1)
            elif step < -0.08:
                melodic_lane = max(0, melodic_lane - 1)
            previous_pitch = note.pitch
            preference[i] *= 0.4
            preference[i, melodic_lane] += 0.6
    return preference

def _pattern_preferences(
    notes: list[Candidate],
    preference: np.ndarray,
    level: Level,
) -> np.ndarray:
    """Recognize musical phrases and bias lanes toward reference-like archetypes.

    Stable instrument figures become same-lane streams; alternating roles
    become two-lane streams; clearly changing melodies can become staircases
    or trills. These are evidence-based preferences, not forced note creation.
    """
    result = np.asarray(preference, dtype=np.float64).copy()
    if len(notes) < 4:
        return result

    max_gap = 0.34 if level.steps_per_beat >= 4 else 0.58
    for start in range(len(notes) - 3):
        group = notes[start:start + 4]
        gaps = np.diff([note.time for note in group])
        if (
            np.any(gaps <= 0)
            or float(gaps.max()) > max_gap
            or float(np.std(gaps) / max(np.mean(gaps), 1e-9)) > 0.38
        ):
            continue

        bands = np.maximum(
            np.stack([
                0.68 * np.asarray(note.bands, dtype=np.float64)
                + 0.32 * np.asarray(
                    note.harmonic_bands
                    if note.harmonic_bands is not None else note.bands,
                    dtype=np.float64,
                )
                for note in group
            ]),
            1e-7,
        )
        profiles = bands / np.maximum(np.linalg.norm(bands, axis=1, keepdims=True), 1e-9)
        profile_consistency = float(np.mean([
            profiles[i] @ profiles[i + 1] for i in range(3)
        ]))
        roles = [int(np.argmax(note.bands)) for note in group]
        role_counts = np.bincount(roles, minlength=3)
        dominant_role = int(np.argmax(role_counts))
        pitches = np.asarray([note.pitch for note in group], dtype=np.float64)
        movement = np.diff(pitches)
        pitch_range = float(np.ptp(pitches))

        monotonic_contour = (
            (np.all(movement > 0.10) or np.all(movement < -0.10))
            and pitch_range >= 0.32
        )
        alternating_pitch = (
            movement[0] * movement[1] < 0
            and movement[1] * movement[2] < 0
            and float(np.min(np.abs(movement))) >= 0.07
            and pitch_range >= 0.14
        )

        targets: list[int] | None = None
        bonus = 0.0

        # A stable repeated instrument role is a stream/jack. Do not force
        # lane changes just because several notes arrive quickly in succession.
        stable_stream = (
            not monotonic_contour
            and not alternating_pitch
            and role_counts[dominant_role] >= 3
            and profile_consistency >= 0.70
            and pitch_range <= 0.72
        )
        if stable_stream:
            targets, bonus = [dominant_role] * 4, 0.90

        # A distinct rising/falling phrase should travel across the pads.
        if targets is None and monotonic_contour:
            if np.all(movement > 0):
                targets, bonus = [0, 1, 2, 1], 0.70
            else:
                targets, bonus = [2, 1, 0, 1], 0.70

        if targets is None and alternating_pitch:
            targets = [0, 2, 0, 2] if movement[0] > 0 else [2, 0, 2, 0]
            bonus = 0.78

        # Alternating spectral roles create a readable two-lane response stream.
        if targets is None:
            if roles[0] == roles[2] and roles[1] == roles[3] and roles[0] != roles[1]:
                # The three frequency roles already correspond to the three
                # pads; do not force every two-role figure onto the outer pads.
                targets = list(roles)
                bonus = 0.78

        # Fallback for rapid, evenly spaced figures with unreliable timbre/pitch.
        if targets is None and level.steps_per_beat >= 4 and float(np.mean(gaps)) <= 0.17:
            other_lane = 2 if dominant_role == 0 else 0
            targets = [dominant_role, other_lane, dominant_role, other_lane]
            bonus = 0.52

        if targets is not None:
            for offset, lane in enumerate(targets):
                row = result[start + offset]
                row *= 1.0 - bonus
                row[lane] += bonus

    # Longer 6/8-note phrases catch guitar runs and drum rolls that do not
    # fit neatly into a single four-note window. Only coherent, nearly even
    # runs receive this phrase-level bias.
    for width in (6, 8):
        if len(notes) < width:
            continue
        max_gap = 0.42 if level.steps_per_beat >= 4 else 0.68
        for start in range(len(notes) - width + 1):
            group = notes[start:start + width]
            gaps = np.diff([note.time for note in group])
            if (
                np.any(gaps <= 0)
                or float(gaps.max()) > max_gap
                or float(np.std(gaps) / max(np.mean(gaps), 1e-9)) > 0.32
            ):
                continue

            bands = np.maximum(
                np.stack([
                    0.68 * np.asarray(note.bands, dtype=np.float64)
                    + 0.32 * np.asarray(
                        note.harmonic_bands
                        if note.harmonic_bands is not None else note.bands,
                        dtype=np.float64,
                    )
                    for note in group
                ]),
                1e-7,
            )
            profiles = bands / np.maximum(
                np.linalg.norm(bands, axis=1, keepdims=True), 1e-9
            )
            profile_consistency = float(np.mean([
                profiles[i] @ profiles[i + 1] for i in range(width - 1)
            ]))
            roles = [int(np.argmax(row)) for row in bands]
            role_counts = np.bincount(roles, minlength=3)
            dominant_role = int(np.argmax(role_counts))
            pitches = np.asarray([note.pitch for note in group], dtype=np.float64)
            movement = np.diff(pitches)
            pitch_range = float(np.ptp(pitches))

            targets: list[int] | None = None
            bonus = 0.0
            stable_stream = (
                role_counts[dominant_role] >= int(np.ceil(width * 0.75))
                and profile_consistency >= 0.68
                and pitch_range <= 0.72
            )
            monotonic_run = (
                (np.all(movement > 0.08) or np.all(movement < -0.08))
                and pitch_range >= 0.32
            )
            alternating_run = (
                np.all(movement[:-1] * movement[1:] < 0)
                and float(np.min(np.abs(movement))) >= 0.06
                and pitch_range >= 0.14
            )
            alternating_roles = (
                len(set(roles[:2])) == 2
                and all(roles[i] == roles[i % 2] for i in range(width))
            )

            if stable_stream and not monotonic_run and not alternating_run:
                targets, bonus = [dominant_role] * width, 0.48
            elif monotonic_run:
                contour = [0, 1, 2, 1] if np.all(movement > 0) else [2, 1, 0, 1]
                targets, bonus = [contour[i % 4] for i in range(width)], 0.44
            elif alternating_run:
                start_lane = 0 if movement[0] > 0 else 2
                targets = [start_lane if i % 2 == 0 else 2 - start_lane
                           for i in range(width)]
                bonus = 0.44
            elif alternating_roles and profile_consistency >= 0.58:
                targets, bonus = roles, 0.42

            if targets is not None:
                for offset, lane in enumerate(targets):
                    row = result[start + offset]
                    row *= 1.0 - bonus
                    row[lane] += bonus

    # A recurring three-note contour repeated twice is a guitar arpeggio
    # cycle, not a generic same-lane stream. Harmonic-only chroma confirms
    # that the second triplet repeats the first despite changes in distortion
    # and percussion level.
    for start in range(len(notes) - 5):
        group = notes[start:start + 6]
        gaps = np.diff([note.time for note in group])
        if (
            np.any(gaps <= 0)
            or float(gaps.max()) > (0.42 if level.steps_per_beat >= 4 else 0.68)
            or float(np.std(gaps) / max(np.mean(gaps), 1e-9)) > 0.32
        ):
            continue
        if not all(note.chroma is not None for note in group):
            continue

        chroma = np.stack([np.asarray(note.chroma, dtype=np.float64) for note in group])
        norms = np.maximum(np.linalg.norm(chroma, axis=1), 1e-9)
        repeated_chroma = float(np.mean([
            np.dot(chroma[i], chroma[i + 3]) / (norms[i] * norms[i + 3])
            for i in range(3)
        ]))
        pitches = np.asarray([note.pitch for note in group], dtype=np.float64)
        first_moves = np.diff(pitches[:3])
        second_moves = np.diff(pitches[3:])
        rising_cycle = (
            np.all(first_moves > 0.045)
            and np.all(second_moves > 0.045)
            and min(float(np.ptp(pitches[:3])), float(np.ptp(pitches[3:]))) >= 0.10
        )
        falling_cycle = (
            np.all(first_moves < -0.045)
            and np.all(second_moves < -0.045)
            and min(float(np.ptp(pitches[:3])), float(np.ptp(pitches[3:]))) >= 0.10
        )
        if repeated_chroma < 0.58 or not (rising_cycle or falling_cycle):
            continue

        targets = (
            [0, 1, 2, 0, 1, 2]
            if rising_cycle else [2, 1, 0, 2, 1, 0]
        )
        for offset, lane in enumerate(targets):
            row = result[start + offset]
            row *= 0.34
            row[lane] += 0.66

    return result / np.maximum(result.sum(axis=1, keepdims=True), 1e-9)

def _best_path(times: np.ndarray, preference: np.ndarray, level: Level,
               bias: np.ndarray) -> list[int]:
    """Choose lanes while preserving same-lane streams when audio supports them."""
    scores = {(None, None): (0.0, [])}
    for i, time in enumerate(times):
        gap = time - times[i - 1] if i else 99.0
        following: dict[tuple, tuple[float, list[int]]] = {}
        for (older, last), (total, path) in scores.items():
            for lane in range(3):
                cost = 1.0 - preference[i, lane] + bias[lane]
                stream_lock = (
                    i > 0
                    and lane == last
                    and gap <= level.jack_gap * 1.6
                    and preference[i, lane] >= 0.72
                    and preference[i - 1, lane] >= 0.72
                )
                if lane == last:
                    if stream_lock:
                        cost += 0.02
                    elif gap < level.jack_gap:
                        cost += 2.0
                    elif gap < 1.0:
                        cost += 0.15
                    if older == last and gap < 1.0 and not stream_lock:
                        cost += 1.2
                elif last is not None and abs(lane - last) == 2 and gap < 0.2:
                    cost += 0.35
                key = (last, lane)
                if key not in following or total + cost < following[key][0]:
                    following[key] = (total + cost, path + [lane])
        scores = following
    return min(scores.values(), key=lambda item: item[0])[1]

def _repeat_patterns(
    notes: list[Candidate],
    lanes: list[int],
    groups: dict[int, int],
    level: Level,
    preference: np.ndarray | None = None,
) -> list[int]:
    """Reuse repeated-bar motifs without breaking intentional same-lane streams."""
    memory: dict[tuple[int, int], int] = {}
    result: list[int] = []
    for i, (note, lane) in enumerate(zip(notes, lanes)):
        key = (groups[note.bar], note.slot)
        wanted = memory.get(key, lane)
        near = i and note.time - notes[i - 1].time < level.jack_gap
        three = (
            i > 1 and result[-1] == result[-2] == wanted
            and note.time - notes[i - 2].time < 1.0
        )
        stream_lock = (
            preference is not None
            and i > 0
            and wanted == result[-1]
            and preference[i, wanted] >= 0.72
            and preference[i - 1, wanted] >= 0.72
        )
        if ((near and result[-1] == wanted) or three) and not stream_lock:
            wanted = lane if lane != result[-1] else (result[-1] + 1) % 3
        result.append(wanted)
        memory.setdefault(key, wanted)
    return result

def _assign_lanes(notes: list[Candidate], groups: dict[int, int], level: Level) -> None:
    preference = _lane_preferences(notes)
    preference = _pattern_preferences(notes, preference, level)
    times = np.array([c.time for c in notes])
    bias = np.zeros(3)
    best: tuple[float, list[int]] | None = None
    indices = np.arange(len(notes))

    for attempt in range(24):
        lanes = _repeat_patterns(
            notes,
            _best_path(times, preference, level, bias),
            groups,
            level,
            preference,
        )
        share = np.bincount(lanes, minlength=3) / len(lanes)
        spread = float(share.max() - share.min())
        acoustic_cost = float(np.mean(1.0 - preference[indices, lanes]))
        # Musical phrase fit dominates; a small balance penalty prevents
        # unmotivated lane collapse without flattening real streams.
        underrepresented = float(np.maximum(0.16 - share, 0.0).sum())
        objective = acoustic_cost + 0.55 * spread + 4.0 * underrepresented
        if best is None or objective < best[0]:
            best = (objective, lanes)
        if spread <= 0.18:
            break
        bias += 1.8 / (attempt + 4) * (share - 1 / 3)

    for note, lane in zip(notes, best[1]):
        note.lane = lane

MOTIFS = (
    (0, 1, 2, 1),
    (0, 1, 0, 1, 2, 1, 2, 1),
    (1, 0, 1, 2),
    (2, 0, 1, 0),
    (0, 2, 1, 0),
)
ROLL_LENGTH = 6


def _shape_streams(notes: list[Candidate], fill_bars: set[int], max_gap: float = 0.30,
                   min_run: int = 4, rolls: bool = False) -> int:
    """Turn fast runs inside fills into readable rolls, stairs and waves.

    In hand-made charts a fast run is often the same lane four to six times
    (3.4x more common than chance) and otherwise a repeating wave that never
    crosses the screen in one step. Returns the number of runs shaped.
    """
    shaped, i = 0, 0
    while i < len(notes):
        if notes[i].bar not in fill_bars or notes[i].hold:
            i += 1
            continue
        j = i
        while (j + 1 < len(notes) and notes[j + 1].bar in fill_bars
               and not notes[j + 1].hold
               and notes[j + 1].time - notes[j].time <= max_gap):
            j += 1
        run = notes[i:j + 1]
        if len(run) >= min_run and rolls and (run[0].bar + shaped) % 3 == 0:
            length = min(len(run), ROLL_LENGTH)
            lane = run[0].lane
            for note in run[:length]:
                note.lane = lane
            for step, note in enumerate(run[length:]):
                note.lane = (lane + 1 + step % 2) % 3 if lane != 1 else 2 * (step % 2)
            shaped += 1
        elif len(run) >= min_run:
            motif = MOTIFS[(run[0].bar * 7 + shaped) % len(MOTIFS)]
            falling = run[-1].pitch - run[0].pitch < -0.15
            previous = notes[i - 1].lane if i else None
            offset = next((k for k in range(len(motif))
                           if previous is None
                           or (2 - motif[k] if falling else motif[k]) != previous), 0)
            for step, note in enumerate(run):
                lane = motif[(offset + step) % len(motif)]
                note.lane = 2 - lane if falling else lane
            shaped += 1
        i = j + 1
    return shaped


PHRASE_REST = 0.6  # seconds of silence that end or start a phrase


def _add_chords(
    notes: list[Candidate], preference: np.ndarray, level: Level,
    allow_three_note_chords: bool = False,
) -> list[Candidate]:
    """Add layered doubles and rare full-lane accents when the spectrum agrees.

    Two-lane chords need a strong accent or a second active band. A three-lane
    chord is reserved for a strong downbeat with evidence across all three
    frequency bands, avoiding arbitrary triples on ordinary notes.
    """
    if not notes or level.chords_per_bar <= 0:
        return notes

    bars = len({c.bar for c in notes})
    budget = int(np.ceil(bars * level.chords_per_bar))
    raw = np.stack([np.maximum(c.bands, 0.0) for c in notes])
    # Hand-made charts put chords right after a pause and just before one
    # (44-53% of notes after a 0.6-0.8 s gap are chords, against 26% overall),
    # and not because the note is louder. Phrase edges therefore get a lift.
    def phrase_edge(i: int) -> float:
        after_rest = i > 0 and notes[i].time - notes[i - 1].time >= PHRASE_REST
        before_rest = (i + 1 < len(notes)
                       and notes[i + 1].time - notes[i].time >= PHRASE_REST)
        return (1.4 if after_rest else 0.0) + (1.0 if before_rest else 0.0)

    order = sorted(
        range(len(notes)),
        key=lambda i: (notes[i].strength * (0.55 + 0.15 * float(raw[i].sum()))
                       + 0.35 * phrase_edge(i)),
        reverse=True,
    )

    extra: list[Candidate] = []
    used_budget = 0
    for i in order:
        if used_budget >= budget:
            break
        note = notes[i]
        if note.chord:
            continue

        band_levels = np.sort(raw[i])
        strongest = float(band_levels[-1])
        second = float(band_levels[-2])
        weakest = float(band_levels[0])
        layered = strongest > 0.0 and second >= max(0.24, 0.38 * strongest)
        on_downbeat = note.slot % 12 == 0
        rhythmic_subdivision = note.slot % 6 == 0 or note.slot % 12 in (4, 8)

        # All three instrument bands must contribute to a full chord. This
        # mirrors the rare broad accents in the reference gameplay, not a
        # blanket conversion of every loud note into a triple.
        full_lane_accent = (
            allow_three_note_chords
            and on_downbeat
            and note.strength >= 0.78
            and weakest >= max(0.42, 0.46 * strongest)
            and second >= max(0.50, 0.58 * strongest)
        )
        if on_downbeat:
            if note.strength < 0.62:
                continue
        elif not (layered and rhythmic_subdivision and note.strength >= 0.52):
            continue

        before = note.time - notes[i - 1].time if i else 99.0
        after = notes[i + 1].time - note.time if i + 1 < len(notes) else 99.0
        if min(before, after) < max(0.075, level.min_gap * 0.72):
            continue
        if any(
            other.hold and other.time - 0.01 <= note.time
            <= other.time + other.hold + level.jack_gap
            for other in notes
        ):
            continue

        needed = 2 if full_lane_accent else 1
        if used_budget + needed > budget:
            full_lane_accent = False
            needed = 1

        free = [lane for lane in range(3) if lane != note.lane]
        partner = max(free, key=lambda lane: preference[i, lane])
        extra.append(Candidate(**{**note.__dict__, "lane": partner, "chord": True}))
        note.chord = True

        if full_lane_accent and needed == 2:
            third = next(lane for lane in free if lane != partner)
            extra.append(Candidate(**{**note.__dict__, "lane": third, "chord": True}))
        used_budget += needed

    return sorted(
        notes + extra,
        key=lambda c: (c.time, -1 if c.lane is None else c.lane),
    )

def make_chart(
    audio: np.ndarray,
    sr: int,
    difficulty: str = "Normal",
    subdivisions: int = 4,
    bpm_override: float | None = None,
    offset_ms: float = 0.0,
    density: float = 0.52,
    chords: bool = True,
    holds: bool = True,
    beat_times: np.ndarray | None = None,
    downbeat_times: np.ndarray | None = None,
    stem_evidence: dict[str, StemEvidence] | None = None,
    analysis_backends: dict[str, str] | None = None,
    allow_three_note_chords: bool = False,
) -> dict[str, Any]:
    """Generate a three-lane chart from an audio waveform.

    ``subdivisions`` is the finest grid detected; each difficulty may use a
    coarser one. ``density`` is the note threshold: lower values give more notes.
    """
    if difficulty not in LEVELS:
        raise ValueError(f"Unknown difficulty: {difficulty}")
    if subdivisions not in (1, 2, 4):
        raise ValueError("Subdivisions must be 1, 2, or 4.")
    if not 0.05 <= float(density) <= 1.0:
        raise ValueError("Onset sensitivity must be between 0.05 and 1.0.")
    if not np.isfinite(float(offset_ms)):
        raise ValueError("Timing offset must be a finite number.")

    y = np.asarray(audio, dtype=np.float32).reshape(-1)
    if y.size == 0 or sr <= 0:
        raise ValueError("Audio data is empty or the sample rate is invalid.")
    if not np.isfinite(y).all():
        raise ValueError("Audio contains invalid non-finite samples.")
    if y.size / sr < 2.0:
        raise ValueError("Please upload at least two seconds of audio.")

    features = analyze(y, sr)
    features.stem_evidence = _align_stems(features, stem_evidence)
    if float(np.max(np.abs(y))) < 1e-4 or float(_onset_envelope(features).max()) <= 1e-6:
        raise ValueError("No clear rhythmic onsets were found in this audio.")

    # Stationary pitched audio can create tiny FFT leakage peaks despite
    # containing no rhythm. Ignore the start/end padding and check whether the
    # sustained body has meaningful loudness or pitch movement.
    edge = max(1, int(0.15 * features.fps))
    rms_body = features.rms[edge:-edge] if len(features.rms) > 2 * edge else features.rms
    pitch_body = features.pitch[edge:-edge] if len(features.pitch) > 2 * edge else features.pitch
    rms_ratio = (
        float(np.percentile(rms_body, 90))
        / max(float(np.percentile(rms_body, 15)), 1e-9)
    )
    pitch_spread = float(
        np.percentile(pitch_body, 90) - np.percentile(pitch_body, 10)
    )
    if rms_ratio < 1.02 and pitch_spread < 0.035:
        raise ValueError("No clear rhythmic onsets were found in this audio.")

    # A single start transient is not enough to establish a playable rhythm.
    primary_peaks = _onset_peaks(features)
    if (
        len(primary_peaks) < 3
        or primary_peaks[-1][0] - primary_peaks[0][0] < 0.25
    ):
        raise ValueError("No clear rhythmic onsets were found in this audio.")

    bpm, estimated_bpm = estimate_tempo(features, bpm_override)
    beats, variable = beat_map(features, bpm)
    used_neural_beats = False
    if bpm_override is None and beat_times is not None:
        external_beats = np.asarray(beat_times, dtype=np.float64).reshape(-1)
        external_beats = np.unique(external_beats[
            np.isfinite(external_beats) & (external_beats >= 0.0)
            & (external_beats < features.duration)
        ])
        intervals = np.diff(external_beats)
        if intervals.size >= 7:
            median_interval = float(np.median(intervals))
            sane = intervals[(intervals >= 0.55 * median_interval) & (intervals <= 1.45 * median_interval)]
            neural_bpm = 60.0 / median_interval if median_interval > 0 else 0.0
            if sane.size >= 6 and 40.0 <= neural_bpm <= MAX_TEMPO and len(external_beats) >= 8:
                beats = external_beats
                if double_time(features, neural_bpm):
                    # Beat This! sometimes tracks every second beat of a very
                    # fast song; the envelope signature of that mistake is the
                    # same one the built-in tracker corrects.
                    beats = np.sort(np.concatenate(
                        [beats, (beats[:-1] + beats[1:]) / 2.0]))
                    neural_bpm *= 2.0
                bpm = estimated_bpm = float(neural_bpm)
                variable = bool(np.std(sane) / max(float(np.mean(sane)), 1e-9) > 0.025)
                used_neural_beats = True

    if not used_neural_beats:
        # Second tempo pass: pull the grid onto the strong hits actually heard.
        hits = np.array([t for t, strength in _onset_peaks(features) if strength >= 0.8])
        beats = refine_beats(beats, hits)
    downbeat = find_downbeat(features, beats)
    if used_neural_beats and downbeat_times is not None:
        external_downbeats = np.asarray(downbeat_times, dtype=np.float64).reshape(-1)
        external_downbeats = np.unique(external_downbeats[
            np.isfinite(external_downbeats) & (external_downbeats >= 0.0)
            & (external_downbeats < features.duration)
        ])
        beat_indices = [int(np.argmin(np.abs(beats - value))) for value in external_downbeats]
        aligned = [
            index % 4 for index, value in zip(beat_indices, external_downbeats)
            if abs(float(beats[index] - value)) < 0.22 * max(60.0 / bpm, 1e-9)
        ]
        if aligned:
            downbeat = max(set(aligned), key=aligned.count)
    swung = is_swung(features, beats)

    level = LEVELS[difficulty]
    density = float(density)
    floor = 0.04 + 0.3 * density
    rate_scale = float(np.clip(1.0 + (0.52 - density) * 1.2, 0.4, 1.6))
    candidates = _candidates(features, beats, downbeat, subdivisions, swung, floor)
    if not candidates:
        raise ValueError("No clear rhythmic onsets were found in this audio.")
    groups = _bar_groups(features, candidates)
    structure = analyze_structure(features, beats, downbeat)
    audible_counts: dict[int, int] = {}
    for time, strength in primary_peaks:
        if strength >= 0.5:
            bar = structure.bar_at(time)
            audible_counts[bar] = audible_counts.get(bar, 0) + 1
    fills = find_fills(structure, audible_counts)
    if holds:
        for c in candidates:
            c.hold_end = hold_end(c.time, sustain_seconds(features, c.time), beats)
            if c.hold_end is not None:
                c.score *= 1.25  # a long note is worth keeping over a short hit
    selected = _select(features, candidates, groups, level, rate_scale, structure, fills)
    if selected:
        _assign_lanes(selected, groups, level)
        stream_count = _shape_streams(selected, fills, rolls=level.rolls)
        if holds:
            apply_holds(selected, difficulty)
        if chords:
            selected = _add_chords(
                selected, _lane_preferences(selected), level,
                allow_three_note_chords=allow_three_note_chords,
            )

    duration = features.duration
    offset_seconds = float(offset_ms) / 1000.0
    notes = []
    for c in selected:
        chart_time = min(duration, max(0.0, c.time + offset_seconds))
        notes.append({
            "time": round(chart_time, 4),
            "lane": LANES[c.lane],
            "lane_index": int(c.lane),
            "confidence": round(min(1.0, c.strength), 3),
            "beat": round(c.beat, 3),
            "source_grid_time": None if c.grid_time is None else round(c.grid_time, 4),
            "chord": c.chord,
            "duration": round(max(0.0, min(c.hold, duration - chart_time)), 4),
        })

    return {
        "format": "rhythmgame-chart",
        "version": 3,
        "metadata": {
            "duration": round(duration, 3),
            "bpm": round(bpm, 2),
            "estimated_bpm": round(estimated_bpm, 2),
            "beat_phase": round(float(beats[0]), 4) if len(beats) else 0.0,
            "tempo_drifts": variable,
            "swing": swung,
            "offset_ms": float(offset_ms),
            "difficulty": difficulty,
            "subdivisions_per_beat": int(subdivisions),
            "lane_count": 3,
            "note_count": len(notes),
            "hold_count": sum(1 for n in notes if n["duration"] > 0),
            "analysis_passes": 4,
            "sections": [
                {"start": round(sec.start, 2), "end": round(sec.end, 2),
                 "energy": round(sec.energy, 2), "label": sec.label}
                for sec in structure.sections
            ],
            "fill_count": len(fills),
            "stream_count": stream_count if selected else 0,
            "onset_method": "HPSS harmonic/percussive + multi-resolution SuperFlux + beat-grid recovery",
            "lane_patterning": "4/6/8-note streams, repeated three-note arpeggio cycles, alternating rolls and melodic staircases",
            "chord_method": (
                "multi-band doubles with optional evidence-gated full-lane accents"
                if allow_three_note_chords else "multi-band doubles; full-lane accents disabled"
            ),
            "three_note_chords_enabled": bool(allow_three_note_chords),
            "lane_evidence": "percussive and harmonic spectral roles with harmonic chroma cycle matching",
            "harmonic_percussive_separation": True,
            "section_activity": "local RMS and percussive attack density",
            "beat_tracker": (analysis_backends or {}).get("beat_tracker", "built-in tempo/phase tracker"),
            "source_separation": (analysis_backends or {}).get("source_separation", "built-in HPSS"),
            "analysis_device": (analysis_backends or {}).get("device", "CPU"),
            "ai_analysis_status": (analysis_backends or {}).get("status", "optional AI runtime not installed"),
            "generator": "RhythmGame music-phrase pattern v9 (song-structure pass) + optional Demucs/Beat This fusion",
        },
        "notes": notes,
    }
