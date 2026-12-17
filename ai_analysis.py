"""Optional Demucs 6S and Beat This! integration.

The original Librosa HPSS/SuperFlux analyzer remains the guaranteed fallback.
"""
from __future__ import annotations

import hashlib
import json
import datetime
import os
import subprocess
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

import numpy as np

from rhythm_analysis import StemEvidence, analyze_stem

MODEL_ID = "demucs-htdemucs_6s-beat-this-final0-v1"
STEM_ROLES = ("bass", "guitar", "drums")


def _log_path() -> Path:
    root = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / ".cache"))
    return root / "RhythmGame" / "logs" / "ai-analysis.log"


def _log(message: str) -> None:
    """Append diagnostics without interrupting chart generation if logging fails."""
    try:
        path = _log_path()
        path.parent.mkdir(parents=True, exist_ok=True)
        stamp = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
        with path.open("a", encoding="utf-8") as stream:
            stream.write(f"[{stamp}] {message.rstrip()}\n")
    except OSError:
        pass


@dataclass
class AdvancedAnalysis:
    beat_times: np.ndarray | None = None
    downbeat_times: np.ndarray | None = None
    stem_evidence: dict[str, StemEvidence] = field(default_factory=dict)
    backends: dict[str, str] = field(default_factory=dict)

    @classmethod
    def empty(cls, message: str) -> "AdvancedAnalysis":
        return cls(backends={
            "beat_tracker": "built-in tempo and phase tracker",
            "source_separation": "built-in HPSS",
            "device": "CPU",
            "status": message,
        })


def save_analysis(path: Path, analysis: AdvancedAnalysis) -> None:
    """Serialize analysis data without using pickle."""
    payload: dict[str, np.ndarray] = {
        "beat_times": (
            np.asarray(analysis.beat_times, dtype=np.float32)
            if analysis.beat_times is not None else np.empty(0, dtype=np.float32)
        ),
        "downbeat_times": (
            np.asarray(analysis.downbeat_times, dtype=np.float32)
            if analysis.downbeat_times is not None else np.empty(0, dtype=np.float32)
        ),
        "backends_json": np.asarray(json.dumps(analysis.backends)),
    }
    for name, evidence in analysis.stem_evidence.items():
        payload[f"{name}_times"] = np.asarray(evidence.times, dtype=np.float32)
        payload[f"{name}_onset"] = np.asarray(evidence.onset, dtype=np.float32)
        payload[f"{name}_bands"] = np.asarray(evidence.bands, dtype=np.float32)
    path.parent.mkdir(parents=True, exist_ok=True)
    np.savez_compressed(path, **payload)


def load_analysis(path: Path) -> AdvancedAnalysis:
    """Read a cached or worker-produced result without enabling pickle."""
    with np.load(path, allow_pickle=False) as data:
        beat = np.asarray(data["beat_times"], dtype=np.float32)
        downbeat = np.asarray(data["downbeat_times"], dtype=np.float32)
        backends = json.loads(str(data["backends_json"].item()))
        stems: dict[str, StemEvidence] = {}
        for name in STEM_ROLES:
            keys = {f"{name}_times", f"{name}_onset", f"{name}_bands"}
            if keys.issubset(data.files):
                stems[name] = StemEvidence(
                    times=np.asarray(data[f"{name}_times"], dtype=np.float32),
                    onset=np.asarray(data[f"{name}_onset"], dtype=np.float32),
                    bands=np.asarray(data[f"{name}_bands"], dtype=np.float32),
                )
    return AdvancedAnalysis(
        beat_times=beat if beat.size else None,
        downbeat_times=downbeat if downbeat.size else None,
        stem_evidence=stems,
        backends=backends,
    )


def _cache_path(audio: np.ndarray, sr: int) -> Path:
    digest = hashlib.sha256()
    digest.update(MODEL_ID.encode("utf-8"))
    digest.update(str(sr).encode("ascii"))
    digest.update(np.ascontiguousarray(audio, dtype=np.float32).tobytes())
    root = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / ".cache"))
    return root / "RhythmGame" / "analysis-cache" / f"{digest.hexdigest()[:32]}.npz"


def _app_root() -> Path:
    return Path(sys.argv[0]).resolve().parent


def _sidecar_python() -> Path | None:
    root = _app_root() / ".rhythmgame-ai"
    candidates = (root / "Scripts" / "python.exe", root / "bin" / "python")
    return next((path for path in candidates if path.is_file()), None)


def _worker_path() -> Path:
    bundle_root = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
    return bundle_root / "ai_worker.py"


def _run_sidecar(source_path: Path, report: Callable[[str], None]) -> AdvancedAnalysis:
    python, worker = _sidecar_python(), _worker_path()
    _log(f"AI sidecar requested; source={source_path}")
    if python is None or not worker.is_file():
        return AdvancedAnalysis.empty("optional AI runtime not installed; using original analyzer")
    with tempfile.TemporaryDirectory(prefix="rhythmgame-ai-") as folder:
        output = Path(folder) / "advanced-analysis.npz"
        report("Running Demucs 6S and Beat This! in the optional AI environment...")
        completed = subprocess.run(
            [str(python), str(worker), str(source_path), str(output)],
            capture_output=True,
            text=True,
            check=False,
        )
        _log(f"AI worker exit_code={completed.returncode}; output_exists={output.is_file()}")
        if completed.stdout.strip():
            _log("AI worker stdout:\n" + completed.stdout.strip())
        if completed.stderr.strip():
            _log("AI worker stderr:\n" + completed.stderr.strip())
        if completed.returncode != 0 or not output.is_file():
            detail = (completed.stderr or completed.stdout or "AI worker failed").strip()
            return AdvancedAnalysis.empty(
                f"AI worker failed; using original analyzer: {detail[-700:]}"
            )
        try:
            if completed.stdout.strip():
                report(completed.stdout.strip().splitlines()[-1])
            return load_analysis(output)
        except Exception as exc:
            return AdvancedAnalysis.empty(
                f"AI result could not be read; using original analyzer: {exc}"
            )


def run_advanced_analysis(
    audio: np.ndarray,
    sr: int,
    source_path: str | Path | None = None,
    report: Callable[[str], None] = lambda message: None,
) -> AdvancedAnalysis:
    """Use the installed sidecar or optional packages in the current Python."""
    if source_path is None or not Path(source_path).is_file():
        return AdvancedAnalysis.empty("source file unavailable; using original analyzer")
    if _sidecar_python() is not None:
        return _run_sidecar(Path(source_path), report)
    return run_advanced_analysis_local(audio, sr, Path(source_path), report)


def run_advanced_analysis_local(
    audio: np.ndarray,
    sr: int,
    source_path: str | Path,
    report: Callable[[str], None] = lambda message: None,
) -> AdvancedAnalysis:
    """Run Demucs and Beat This sequentially, then cache successful results."""
    y = np.asarray(audio, dtype=np.float32).reshape(-1)
    _log(f"Analysis started; source={source_path}; sample_rate={sr}; samples={len(y)}; duration={len(y)/sr:.2f}s")
    cache_file = _cache_path(y, sr)
    if cache_file.is_file():
        try:
            cached = load_analysis(cache_file)
            if cached.stem_evidence and cached.beat_times is not None:
                report("Loaded cached Demucs/Beat This! analysis.")
                _log(f"Complete cache hit; beat_count={len(cached.beat_times)}; stems={sorted(cached.stem_evidence)}; backends={cached.backends}")
                return cached
            _log(f"Incomplete cache entry; rerunning missing AI stages. beat_count={0 if cached.beat_times is None else len(cached.beat_times)}; stems={sorted(cached.stem_evidence)}")
        except Exception:
            cache_file.unlink(missing_ok=True)

    try:
        import torch
    except Exception as exc:
        _log(f"PyTorch import failed: {type(exc).__name__}: {exc}")
        return AdvancedAnalysis.empty("PyTorch not installed; using original analyzer")

    initial_device = "cuda" if torch.cuda.is_available() else "cpu"
    _log(f"PyTorch={getattr(torch, '__version__', 'unknown')}; CUDA available={torch.cuda.is_available()}; device={initial_device}")
    if initial_device == "cuda":
        try:
            _log(f"CUDA device={torch.cuda.get_device_name(0)}; CUDA runtime={torch.version.cuda}")
        except Exception as exc:
            _log(f"CUDA device query failed: {type(exc).__name__}: {exc}")
    backends = {
        "beat_tracker": "built-in tempo and phase tracker",
        "source_separation": "built-in HPSS",
        "device": initial_device.upper(),
        "status": "optional AI runtime partially available",
    }
    stems: dict[str, StemEvidence] = {}
    beat_times: np.ndarray | None = None
    downbeat_times: np.ndarray | None = None

    # The sidecar installs imageio-ffmpeg so Demucs can open compressed audio on Windows.
    try:
        import imageio_ffmpeg
        ffmpeg = Path(imageio_ffmpeg.get_ffmpeg_exe())
        os.environ["PATH"] = str(ffmpeg.parent) + os.pathsep + os.environ.get("PATH", "")
    except Exception:
        pass

    report(f"Separating drums, bass and guitar with Demucs 6S ({initial_device.upper()})...")
    try:
        import librosa
        import soundfile as sf

        # Demucs' CLI parses --segment as an integer; 7s stays below the model's 7.8s limit.
        attempts = (
            [("cuda", "7"), ("cpu", "7")]
            if initial_device == "cuda" else [("cpu", "7")]
        )
        with tempfile.TemporaryDirectory(prefix="rhythmgame-demucs-") as folder:
            output_root: Path | None = None
            demucs_device = "CPU"
            for attempt_device, segment in attempts:
                attempt_root = Path(folder) / f"separated-{attempt_device}"
                command = [
                    sys.executable, "-c", "import torchcodec_ffmpeg; torchcodec_ffmpeg.install(); import runpy; runpy.run_module('demucs', run_name='__main__')", "-n", "htdemucs_6s",
                    "-d", attempt_device, "--segment", segment,
                    "--overlap", "0.10", "--float32",
                    "-o", str(attempt_root), str(Path(source_path)),
                ]
                _log(f"Demucs command device={attempt_device}; segment={segment}; command={command}")
                completed = subprocess.run(
                    command, capture_output=True, text=True, check=False
                )
                _log(f"Demucs device={attempt_device} exit_code={completed.returncode}")
                if completed.stdout.strip():
                    _log(f"Demucs {attempt_device} stdout:\n{completed.stdout.strip()}")
                if completed.stderr.strip():
                    _log(f"Demucs {attempt_device} stderr:\n{completed.stderr.strip()}")
                if completed.returncode == 0:
                    output_root = attempt_root
                    demucs_device = attempt_device.upper()
                    break
                detail = (completed.stderr or completed.stdout or "Demucs failed").strip()
                report(
                    f"Demucs {attempt_device.upper()} failed; "
                    f"{'trying CPU fallback' if attempt_device == 'cuda' else 'using built-in HPSS'}."
                )
                if detail:
                    report(detail[-400:])

            if output_root is not None:
                for role in STEM_ROLES:
                    matches = list(output_root.rglob(f"{role}.wav"))
                    if not matches:
                        continue
                    samples, stem_sr = sf.read(matches[0], dtype="float32", always_2d=True)
                    mono = samples.mean(axis=1)
                    if stem_sr != sr:
                        mono = librosa.resample(mono, orig_sr=stem_sr, target_sr=sr)
                    if len(mono) > len(y):
                        mono = mono[:len(y)]
                    elif len(mono) < len(y):
                        mono = np.pad(mono, (0, len(y) - len(mono)))
                    stems[role] = analyze_stem(mono, sr, role)
                if stems:
                    backends["source_separation"] = "Demucs htdemucs_6s"
                    backends["device"] = demucs_device
            if not stems:
                _log("Demucs produced no usable stems; retaining built-in HPSS.")
                report("Demucs stems unavailable; retaining original HPSS evidence.")
    except Exception as exc:
        _log(f"Demucs exception: {type(exc).__name__}: {exc}")
        report(f"Demucs unavailable ({exc}); retaining original HPSS evidence.")

    # Beat This runs only after Demucs exits, so their GPU allocations do not overlap.
    report(f"Tracking beats and downbeats with Beat This! ({initial_device.upper()})...")
    try:
        import soundfile as sf
        from beat_this.inference import File2Beats

        with tempfile.TemporaryDirectory(prefix="rhythmgame-beats-") as folder:
            wav_path = Path(folder) / "mono-analysis.wav"
            sf.write(wav_path, y, sr, subtype="PCM_16")
            beat_device = initial_device
            try:
                tracker = File2Beats(checkpoint_path="final0", device=beat_device, dbn=False)
                detected_beats, detected_downbeats = tracker(str(wav_path))
            except Exception as exc:
                if initial_device != "cuda":
                    raise
                report(f"Beat This! GPU failed ({exc}); retrying on CPU...")
                torch.cuda.empty_cache()
                beat_device = "cpu"
                tracker = File2Beats(checkpoint_path="final0", device=beat_device, dbn=False)
                detected_beats, detected_downbeats = tracker(str(wav_path))

        beat_times = np.asarray(detected_beats, dtype=np.float32).reshape(-1)
        downbeat_times = np.asarray(detected_downbeats, dtype=np.float32).reshape(-1)
        beat_times = beat_times[np.isfinite(beat_times)]
        downbeat_times = downbeat_times[np.isfinite(downbeat_times)]
        if len(beat_times) >= 8:
            _log(f"Beat This succeeded on {beat_device}; beats={len(beat_times)}; downbeats={len(downbeat_times)}")
            backends["beat_tracker"] = f"Beat This! ({beat_device.upper()})"
            if beat_device == "cpu":
                backends["device"] = "CPU"
        else:
            beat_times = None
            downbeat_times = None
            report("Beat This! returned too few beats; using the original tracker.")
    except Exception as exc:
        beat_times = None
        downbeat_times = None
        _log(f"Beat This exception: {type(exc).__name__}: {exc}")
        report(f"Beat This! unavailable ({exc}); using original tempo/phase tracker.")

    backends["status"] = (
        "Demucs/Beat This! evidence fused with original HPSS/SuperFlux."
        if stems or beat_times is not None
        else "AI models unavailable; original analyzer used."
    )
    _log(f"Analysis finished; stems={sorted(stems)}; beat_count={0 if beat_times is None else len(beat_times)}; downbeat_count={0 if downbeat_times is None else len(downbeat_times)}; backends={backends}")
    result = AdvancedAnalysis(
        beat_times=beat_times,
        downbeat_times=downbeat_times,
        stem_evidence=stems,
        backends=backends,
    )
    if stems or beat_times is not None:
        try:
            save_analysis(cache_file, result)
        except OSError:
            pass
    return result
