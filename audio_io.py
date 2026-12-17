from __future__ import annotations

import tempfile
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator

import librosa
import numpy as np


def load_uploaded_audio(uploaded_file: Any, sample_rate: int = 22050) -> tuple[np.ndarray, int]:
    """Decode a Streamlit upload without keeping its temporary file open.

    Windows does not allow FFmpeg/audioread to reopen a NamedTemporaryFile
    while Python still owns its handle. A TemporaryDirectory gives the
    decoder a normal, closed file path and cleans it up after decoding.
    """
    filename = str(getattr(uploaded_file, "name", "audio.mp3"))
    suffix = Path(filename).suffix.lower()
    if suffix not in {".mp3", ".wav", ".ogg", ".flac", ".m4a"}:
        suffix = ".mp3"

    audio_bytes = uploaded_file.getvalue()
    if not audio_bytes:
        raise ValueError("The uploaded audio file is empty.")

    with tempfile.TemporaryDirectory(prefix="rhythmgame-audio-") as temp_dir:
        audio_path = Path(temp_dir) / f"upload{suffix}"
        # write_bytes closes the file before librosa/FFmpeg tries to open it.
        audio_path.write_bytes(audio_bytes)
        audio, decoded_rate = librosa.load(
            str(audio_path), sr=sample_rate, mono=True
        )

    if audio.size == 0:
        raise ValueError("The uploaded audio contains no decodable samples.")
    return audio, int(decoded_rate)



@contextmanager
def uploaded_audio_path(uploaded_file: Any) -> Iterator[Path]:
    """Expose the original uploaded audio as a closed path for Demucs."""
    filename = str(getattr(uploaded_file, "name", "audio.mp3"))
    suffix = Path(filename).suffix.lower()
    if suffix not in {".mp3", ".wav", ".ogg", ".flac", ".m4a"}:
        suffix = ".mp3"
    audio_bytes = uploaded_file.getvalue()
    if not audio_bytes:
        raise ValueError("The uploaded audio file is empty.")
    with tempfile.TemporaryDirectory(prefix="rhythmgame-source-") as temp_dir:
        path = Path(temp_dir) / f"source{suffix}"
        path.write_bytes(audio_bytes)
        yield path
