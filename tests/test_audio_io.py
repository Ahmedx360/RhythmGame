from pathlib import Path

import numpy as np
import pytest

import audio_io


class FakeUpload:
    name = "track.mp3"

    def getvalue(self):
        return b"fake mp3 payload"


def test_upload_is_closed_and_readable_before_decoder_opens_it(monkeypatch):
    seen_path = None

    def fake_load(path, sr, mono):
        nonlocal seen_path
        audio_path = Path(path)
        seen_path = audio_path
        assert audio_path.exists()
        assert audio_path.read_bytes() == b"fake mp3 payload"
        # Opening it again is the important Windows regression check.
        with audio_path.open("rb") as audio_file:
            assert audio_file.read() == b"fake mp3 payload"
        assert sr == 22050
        assert mono is True
        return np.ones(32, dtype=np.float32), sr

    monkeypatch.setattr(audio_io.librosa, "load", fake_load)

    audio, sample_rate = audio_io.load_uploaded_audio(FakeUpload())

    assert audio.size == 32
    assert sample_rate == 22050
    assert seen_path is not None
    assert not seen_path.exists()


def test_empty_upload_is_rejected_before_decode(monkeypatch):
    class EmptyUpload:
        name = "empty.mp3"

        def getvalue(self):
            return b""

    def fail_if_called(*args, **kwargs):
        pytest.fail("Decoder must not be called for an empty upload.")

    monkeypatch.setattr(audio_io.librosa, "load", fail_if_called)

    with pytest.raises(ValueError, match="empty"):
        audio_io.load_uploaded_audio(EmptyUpload())


def test_zero_length_decoded_audio_is_rejected(monkeypatch):
    monkeypatch.setattr(
        audio_io.librosa,
        "load",
        lambda *args, **kwargs: (np.array([], dtype=np.float32), 22050),
    )

    with pytest.raises(ValueError, match="no decodable samples"):
        audio_io.load_uploaded_audio(FakeUpload())
