"""Audio analysis for chart generation: onsets, beat map, bars and swing."""

from __future__ import annotations

from dataclasses import dataclass

import librosa
import numpy as np

HOP = 256
N_FFT = 2048
SHORT_N_FFT = 512
# Band edges in Hz: kick/bass, snare/voice/melody, hats/cymbals.
BAND_EDGES = (30.0, 180.0, 2500.0, 11025.0)
# Log-flux peaks lead the audible attack slightly; measured on synthetic hits.
ONSET_LATENCY = -0.005


@dataclass
class StemEvidence:
    """Instrument-specific onset evidence on a common frame grid."""
    times: np.ndarray
    onset: np.ndarray
    bands: np.ndarray


@dataclass
class Features:
    sr: int
    duration: float
    times: np.ndarray      # time of each analysis frame
    onset: np.ndarray      # full-band onset strength
    bands: np.ndarray      # (3, frames) low / mid / high onset strength
    rms: np.ndarray        # loudness per frame
    chroma: np.ndarray     # (12, frames)
    pitch: np.ndarray      # spectral centroid of the mid band, in octaves
    spectrum: np.ndarray   # harmonic magnitude up to 3 kHz, used to follow sustains
    tone_level: float      # typical loudest bin, to ignore faint ringing
    percussive_onset: np.ndarray | None = None
    harmonic_onset: np.ndarray | None = None
    percussive_bands: np.ndarray | None = None
    harmonic_bands: np.ndarray | None = None
    stem_evidence: dict[str, StemEvidence] | None = None
    low_energy: np.ndarray | None = None   # loudness below 180 Hz (kick and bass)
    brightness: np.ndarray | None = None   # spectral centroid of the whole mix, in octaves

    @property
    def fps(self) -> float:
        return self.sr / HOP


def _superflux(magnitude: np.ndarray, sr: int, n_fft: int) -> tuple[np.ndarray, np.ndarray]:
    """Calculate SuperFlux novelty at one FFT resolution.

    Frequency-neighbourhood max filtering suppresses vibrato and small pitch
    movements while retaining genuine new attacks.
    """
    upper = min(float(sr) / 2.0, BAND_EDGES[-1])
    mel_basis = librosa.filters.mel(
        sr=sr, n_fft=n_fft, n_mels=96, fmin=30.0, fmax=upper
    )
    log_mel = np.log1p(100.0 * (mel_basis @ magnitude))

    smeared = log_mel.copy()
    smeared[1:] = np.maximum(smeared[1:], log_mel[:-1])
    smeared[:-1] = np.maximum(smeared[:-1], log_mel[1:])
    flux = np.zeros_like(log_mel)
    flux[:, 1:] = np.maximum(log_mel[:, 1:] - smeared[:, :-1], 0.0)

    centers = librosa.mel_frequencies(n_mels=96, fmin=30.0, fmax=upper)
    band_flux = []
    for low, high in zip(BAND_EDGES[:-1], BAND_EDGES[1:]):
        rows = (centers >= low) & (centers < min(high, upper))
        band_flux.append(
            flux[rows].mean(axis=0) if rows.any() else np.zeros(flux.shape[1])
        )
    return flux.mean(axis=0).astype(np.float32), np.stack(band_flux).astype(np.float32)


def _unit_scale(values: np.ndarray) -> np.ndarray:
    """Put novelty envelopes from different FFT sizes on a comparable scale."""
    reference = max(float(np.percentile(values, 95)), 1e-9)
    return values / reference


def analyze(audio: np.ndarray, sr: int) -> Features:
    """Extract separated percussion/harmony, multi-resolution onsets and timbre.

    A long FFT resolves bass and tonal movement, while a short FFT preserves
    sharp attacks. Harmonic-percussive separation then gives the chart builder
    independent evidence for drum-like transients and pitched guitar/synth
    phrases. The full-band novelty remains in the mix so separation artifacts
    cannot erase useful attacks.
    """
    y = np.asarray(audio, dtype=np.float32).reshape(-1)
    magnitude = np.abs(
        librosa.stft(y, n_fft=N_FFT, hop_length=HOP)
    ).astype(np.float32)
    short_magnitude = np.abs(
        librosa.stft(y, n_fft=SHORT_N_FFT, hop_length=HOP)
    ).astype(np.float32)

    # Work on the already-computed spectrogram: this avoids a second STFT/ISTFT
    # round trip and keeps the additional PC-side analysis deterministic.
    harmonic_magnitude, percussive_magnitude = librosa.decompose.hpss(
        magnitude, kernel_size=(31, 21), margin=(1.0, 3.0)
    )

    long_onset, long_bands = _superflux(magnitude, sr, N_FFT)
    short_onset, short_bands = _superflux(short_magnitude, sr, SHORT_N_FFT)
    percussive_onset, percussive_bands = _superflux(
        percussive_magnitude, sr, N_FFT
    )
    harmonic_onset, harmonic_bands = _superflux(
        harmonic_magnitude, sr, N_FFT
    )

    # Keep separate normalized role maps. Percussive evidence is weighted more
    # heavily for note attacks; harmonic evidence still catches articulated
    # guitar/piano changes that are masked by a dense drum mix.
    long_unit = _unit_scale(long_onset)
    short_unit = _unit_scale(short_onset)
    percussive_unit = _unit_scale(percussive_onset)
    harmonic_unit = _unit_scale(harmonic_onset)
    short_high_scale = max(float(np.percentile(short_bands[2], 95)), 1e-9)
    short_high = short_bands[2] / short_high_scale
    short_gate = np.clip(short_high, 0.0, 1.2)
    onset = (
        0.46 * long_unit
        + 0.14 * short_unit * short_gate
        + 0.30 * percussive_unit
        + 0.10 * harmonic_unit
    ).astype(np.float32)

    def normalize_bands(values: np.ndarray) -> np.ndarray:
        scale = np.maximum(np.percentile(values, 95, axis=1), 1e-9)
        return (values / scale[:, None]).astype(np.float32)

    long_roles = normalize_bands(long_bands)
    percussive_roles = normalize_bands(percussive_bands)
    harmonic_roles = normalize_bands(harmonic_bands)
    bands = (
        0.38 * long_roles
        + 0.47 * percussive_roles
        + 0.15 * harmonic_roles
    ).astype(np.float32)

    frequencies = librosa.fft_frequencies(sr=sr, n_fft=N_FFT)
    mid = (frequencies >= 180) & (frequencies < 2500)
    # Harmonic-only pitch/chroma is more stable on distorted guitars and dense
    # mixes because kick/snare/cymbal energy no longer pulls the melody tracker.
    power = harmonic_magnitude[mid] ** 2
    centroid = (frequencies[mid] @ power) / np.maximum(power.sum(axis=0), 1e-9)
    frames = magnitude.shape[1]
    spectrum = harmonic_magnitude[frequencies <= 3000].copy()
    all_power = magnitude ** 2
    brightness = np.log2(np.maximum(
        (frequencies @ all_power) / np.maximum(all_power.sum(axis=0), 1e-9), 50.0))
    low_energy = np.sqrt((magnitude[frequencies < 180.0] ** 2).mean(axis=0))
    return Features(
        spectrum=spectrum,
        tone_level=float(np.percentile(spectrum.max(axis=0), 90)),
        sr=sr,
        duration=len(y) / sr,
        times=np.arange(frames) * HOP / sr - ONSET_LATENCY,
        onset=onset,
        bands=bands,
        rms=librosa.feature.rms(
            S=magnitude, frame_length=N_FFT, hop_length=HOP
        )[0],
        chroma=librosa.feature.chroma_stft(
            S=harmonic_magnitude ** 2, sr=sr, n_fft=N_FFT
        ),
        pitch=np.log2(np.maximum(centroid, 50.0)),
        percussive_onset=percussive_onset.astype(np.float32),
        harmonic_onset=harmonic_onset.astype(np.float32),
        percussive_bands=percussive_roles,
        harmonic_bands=harmonic_roles,
        low_energy=low_energy.astype(np.float32),
        brightness=brightness.astype(np.float32),
    )

def analyze_stem(audio: np.ndarray, sr: int, role: str) -> StemEvidence:
    """Extract onset and low/mid/high-band evidence from a separated stem."""
    if role not in {"drums", "bass", "guitar", "other"}:
        raise ValueError(f"Unsupported stem role: {role}")
    y = np.asarray(audio, dtype=np.float32).reshape(-1)
    if y.size < N_FFT or sr <= 0:
        raise ValueError("Stem is too short or has an invalid sample rate.")
    magnitude = np.abs(librosa.stft(y, n_fft=N_FFT, hop_length=HOP)).astype(np.float32)
    short_magnitude = np.abs(librosa.stft(y, n_fft=SHORT_N_FFT, hop_length=HOP)).astype(np.float32)
    long_onset, long_bands = _superflux(magnitude, sr, N_FFT)
    short_onset, short_bands = _superflux(short_magnitude, sr, SHORT_N_FFT)
    short_weight = {"drums": 0.55, "bass": 0.18, "guitar": 0.34, "other": 0.30}[role]
    onset = ((1.0 - short_weight) * _unit_scale(long_onset)
             + short_weight * _unit_scale(short_onset)).astype(np.float32)

    def normalize_bands(values: np.ndarray) -> np.ndarray:
        scale = np.maximum(np.percentile(values, 95, axis=1), 1e-9)
        return (values / scale[:, None]).astype(np.float32)

    bands = ((1.0 - short_weight) * normalize_bands(long_bands)
             + short_weight * normalize_bands(short_bands)).astype(np.float32)
    times = np.arange(magnitude.shape[1], dtype=np.float32) * HOP / sr - ONSET_LATENCY
    return StemEvidence(times=times, onset=onset, bands=bands)


def _pulse(env: np.ndarray, times: np.ndarray, bpm: float) -> complex:
    """Fourier coefficient of the onset envelope at the beat frequency."""
    return complex(np.dot(env, np.exp(-2j * np.pi * times * bpm / 60.0)))


def _refine_bpm(env: np.ndarray, times: np.ndarray, rough: float) -> float:
    """Search around the rough estimate for the tempo that stays in phase."""
    best = rough
    for span, step in ((0.04, 0.05), (0.002, 0.005)):
        trials = np.arange(best * (1 - span), best * (1 + span), step)
        # Twice the frequency is included so eighth-note patterns reinforce it.
        scores = [abs(_pulse(env, times, b)) + 0.5 * abs(_pulse(env, times, 2 * b))
                  for b in trials]
        best = float(trials[int(np.argmax(scores))])
    # Snap to a whole number only when the evidence is practically identical.
    whole = round(best)
    if abs(_pulse(env, times, whole)) >= 0.98 * abs(_pulse(env, times, best)):
        return float(whole)
    return best


def _rough_tempo(features: Features) -> float:
    """Pick the beat period whose multiples all line up with the drums.

    Only the low and mid bands are used so steady hi-hats do not suggest a
    double tempo. Checking one to four beats together rejects 2:3 and 3:2
    mistakes, and a gentle prior around 120 BPM settles half/double time.
    """
    env = features.bands[0] + features.bands[1]
    env = env - env.mean()
    size = 1 << int(np.ceil(np.log2(2 * len(env))))
    correlation = np.fft.irfft(np.abs(np.fft.rfft(env, size)) ** 2)[:len(env)]
    correlation /= np.maximum(len(env) - np.arange(len(env)), 1)
    lags = np.arange(len(env))
    trials = np.arange(55.0, 215.0, 0.5)
    scores = []
    for bpm in trials:
        period = 60.0 / bpm * features.fps
        values = []
        for beats in (1, 2, 3, 4):
            lag = beats * period
            if lag < len(env) * 0.75:
                near = (lags >= lag * 0.985 - 1) & (lags <= lag * 1.015 + 1)
                values.append(correlation[near].max())
        prior = np.exp(-0.5 * (np.log2(bpm / 120.0) / 0.8) ** 2)
        scores.append(np.mean(values) * prior if values else 0.0)
    return float(trials[int(np.argmax(scores))])


MAX_TEMPO = 250.0


def double_time(features: Features, bpm: float) -> bool:
    """True when ``bpm`` is half the real tempo of a fast, even note stream.

    The tempo search stops at 215 BPM and prefers 120, so a song at 220 BPM is
    heard at 110. The sign of that mistake is an envelope with energy on the
    sixteenth-note grid of the found tempo but almost none on its eighth-note
    grid or on the beat itself: the player's eighth notes have been read as
    sixteenths. Ordinary 16th-note hi-hats do not trigger this because the
    kick and snare put energy on the eighth grid.
    """
    if bpm < 90.0 or bpm * 2.0 > MAX_TEMPO:
        return False
    env = features.onset - features.onset.mean()
    pulse = [abs(_pulse(env, features.times, bpm * k)) for k in (1, 2, 4)]
    return pulse[2] >= 2.0 * pulse[1] and pulse[2] >= 2.0 * pulse[0]


def estimate_tempo(features: Features, override: float | None) -> tuple[float, float]:
    """Return (bpm used, bpm estimated from the audio)."""
    rough = _rough_tempo(features)
    estimated = _refine_bpm(features.onset, features.times, rough)
    if double_time(features, estimated):
        estimated = _refine_bpm(features.onset, features.times, estimated * 2.0)
    if override is None:
        return estimated, estimated
    if not 40.0 <= float(override) <= MAX_TEMPO:
        raise ValueError(f"BPM must be between 40 and {MAX_TEMPO:.0f}.")
    return float(override), estimated


def _sample(values: np.ndarray, times: np.ndarray, at: np.ndarray) -> np.ndarray:
    return np.interp(at, times, values, left=0.0, right=0.0)


def beat_map(features: Features, bpm: float) -> tuple[np.ndarray, bool]:
    """Build beat times that follow slow tempo drift.

    The phase of the pulse is measured in overlapping windows, so the grid stays
    locked even when a performance speeds up or slows down slightly.
    Returns the beat times and whether the tempo noticeably varied.
    """
    mixed_env, times = features.onset, features.times
    if features.percussive_onset is not None:
        # Drum/pick attacks anchor the beat phase. Retain a share of the mixed
        # envelope so guitar-led and drumless sections can still contribute.
        env = (
            0.70 * _unit_scale(features.percussive_onset)
            + 0.30 * _unit_scale(mixed_env)
        )
    else:
        env = mixed_env
    period = 60.0 / bpm
    window, hop = 12.0, 2.0
    centers = np.arange(0.0, features.duration + hop, hop)
    phases, weights = [], []
    for center in centers:
        inside = np.abs(times - center) <= window / 2
        taper = np.cos(np.pi * (times[inside] - center) / (window * 1.1)) ** 2
        value = _pulse(env[inside] * taper, times[inside], bpm)
        phases.append(np.angle(value))
        weights.append(abs(value))
    weight = np.asarray(weights)
    if weight.max() <= 0:
        return np.arange(0.0, features.duration, period), False
    reliable = weight > 0.15 * np.median(weight[weight > 0])
    offsets = -np.unwrap(np.asarray(phases)[reliable]) * period / (2 * np.pi)
    offsets = np.interp(centers, centers[reliable], offsets)
    if offsets.size >= 5:
        padded = np.pad(offsets, 2, mode="edge")
        offsets = np.median(np.lib.stride_tricks.sliding_window_view(padded, 5), axis=1)
    offsets -= np.floor(offsets[0] / period) * period
    variable = bool(np.ptp(offsets) > 0.04)
    if not variable:
        offsets[:] = np.average(offsets, weights=np.where(reliable, weight, 1e-9))

    first = int(np.floor(-offsets[0] / period)) - 1
    last = int(np.ceil((features.duration - offsets[-1]) / period)) + 1
    base = np.arange(first, last + 1) * period
    beats = base + np.interp(base + offsets[0], centers, offsets)

    # The pulse can lock onto the off-beat: keep the shift where drums land.
    accent = features.bands[0] * 1.5 + features.bands[1] + features.onset

    def strength(shift: float) -> float:
        grid = beats + shift * period
        near = [_sample(accent, times, grid + d) for d in (-0.012, 0.0, 0.012)]
        return float(np.max(near, axis=0).sum())

    scores = {shift: strength(shift) for shift in (0.0, 0.25, 0.5, 0.75)}
    shift = max(scores, key=scores.get)
    if scores[shift] > 1.08 * scores[0.0]:
        beats = beats + shift * period - (period if shift > 0.5 else 0.0)
    keep = (beats > -0.05) & (beats < features.duration)
    return np.maximum(beats[keep], 0.0), variable


def find_downbeat(features: Features, beats: np.ndarray) -> int:
    """Pick which of four beat positions starts the bar (assumes 4/4)."""
    if len(beats) < 8:
        return 0
    edges = librosa.time_to_frames(beats, sr=features.sr, hop_length=HOP)
    edges = np.clip(edges, 0, features.chroma.shape[1] - 1)
    harmony = np.stack([
        features.chroma[:, a:max(a + 1, b)].mean(axis=1)
        for a, b in zip(edges[:-1], edges[1:])
    ])
    harmony /= np.maximum(np.linalg.norm(harmony, axis=1, keepdims=True), 1e-9)
    change = np.concatenate([[0.0], 1.0 - np.sum(harmony[1:] * harmony[:-1], axis=1)])
    low = _sample(features.bands[0], features.times, beats[:-1])
    low /= max(float(low.max()), 1e-9)
    change /= max(float(change.max()), 1e-9)
    return int(np.argmax([np.mean((low + 1.5 * change)[k::4]) for k in range(4)]))


def is_swung(features: Features, beats: np.ndarray) -> bool:
    """True when off-beats consistently fall on the last triplet, not halfway."""
    if len(beats) < 8:
        return False

    def energy(fraction: float) -> float:
        grid = beats[:-1] + fraction * np.diff(beats)
        near = [_sample(features.onset, features.times, grid + d)
                for d in (-0.015, 0.0, 0.015)]
        return float(np.percentile(np.max(near, axis=0), 70))

    straight = max(energy(0.5), energy(0.25), energy(0.75))
    return energy(2 / 3) > 1.6 * straight


def refine_beats(beats: np.ndarray, hit_times: np.ndarray,
                 max_shift: float = 0.035, span: int = 8) -> np.ndarray:
    """Second tempo pass: pull the beat grid onto the strong hits actually heard.

    The first pass measures the pulse of the whole onset envelope, which is
    precise on average but can sit a few milliseconds off the drums, and can
    lag when a live performance wanders. Here the median distance between
    strong hits and their nearest beat is measured in a sliding window of
    ``span`` beats and removed. The correction is small by design (at most
    ``max_shift``) and only applied where enough hits agree.
    """
    if len(beats) < span or len(hit_times) < 6:
        return beats
    index = np.clip(np.searchsorted(beats, hit_times), 1, len(beats) - 1)
    before, after = beats[index - 1], beats[index]
    nearest = np.where(hit_times - before < after - hit_times, index - 1, index)
    residual = hit_times - beats[nearest]
    usable = np.abs(residual) <= 0.06
    if usable.sum() < 6:
        return beats
    residual, nearest = residual[usable], nearest[usable]

    shifts = np.full(len(beats), np.nan)
    for i in range(len(beats)):
        near = np.abs(nearest - i) <= span // 2
        if near.sum() >= 5:
            shifts[i] = np.median(residual[near])
    if np.isnan(shifts).all():
        return beats
    known = ~np.isnan(shifts)
    shifts = np.interp(np.arange(len(beats)), np.flatnonzero(known), shifts[known])
    # Smooth, so the grid bends gently instead of jittering from beat to beat.
    padded = np.pad(shifts, 2, mode="edge")
    shifts = np.convolve(padded, np.ones(5) / 5.0, mode="valid")
    return beats + np.clip(shifts, -max_shift, max_shift)
