"""Worker entry point for the optional Windows AI sidecar."""
from __future__ import annotations

import argparse
from pathlib import Path

import librosa

from ai_analysis import run_advanced_analysis_local, save_analysis


def main() -> int:
    parser = argparse.ArgumentParser(description="RhythmGame AI analysis worker")
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    audio, sample_rate = librosa.load(str(args.source), sr=22050, mono=True)
    analysis = run_advanced_analysis_local(
        audio, sample_rate, args.source,
        report=lambda message: print(message, flush=True),
    )
    save_analysis(args.output, analysis)
    print(analysis.backends.get("status", "AI analysis complete"), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
