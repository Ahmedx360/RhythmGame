import numpy as np

from ai_analysis import AdvancedAnalysis, _log, _log_path, load_analysis, save_analysis
from rhythm_analysis import StemEvidence


def test_advanced_analysis_cache_round_trip(tmp_path):
    evidence = StemEvidence(
        times=np.arange(10, dtype=np.float32) * 0.01,
        onset=np.linspace(0.0, 1.0, 10, dtype=np.float32),
        bands=np.ones((3, 10), dtype=np.float32),
    )
    expected = AdvancedAnalysis(
        beat_times=np.array([0.0, 0.5, 1.0, 1.5], dtype=np.float32),
        downbeat_times=np.array([0.0, 2.0], dtype=np.float32),
        stem_evidence={"guitar": evidence, "bass": evidence},
        backends={
            "beat_tracker": "Beat This! (CPU)",
            "source_separation": "Demucs 6S (CPU)",
            "device": "CPU",
            "status": "ready",
        },
    )
    path = tmp_path / "analysis.npz"
    save_analysis(path, expected)
    actual = load_analysis(path)
    assert np.array_equal(actual.beat_times, expected.beat_times)
    assert np.array_equal(actual.downbeat_times, expected.downbeat_times)
    assert actual.backends == expected.backends
    assert np.array_equal(actual.stem_evidence["guitar"].onset, evidence.onset)
    assert actual.stem_evidence["bass"].bands.shape == (3, 10)


def test_empty_analysis_reports_optional_backends_as_missing():
    empty = AdvancedAnalysis.empty("optional AI runtime not installed")
    assert empty.beat_times is None
    assert empty.downbeat_times is None
    assert empty.stem_evidence == {}
    assert "not installed" in empty.backends["status"]


def test_diagnostic_log_is_written_under_local_app_data(tmp_path, monkeypatch):
    monkeypatch.setenv("LOCALAPPDATA", str(tmp_path))
    _log("Demucs CUDA attempt failed: test diagnostic")
    path = _log_path()
    assert path == tmp_path / "RhythmGame" / "logs" / "ai-analysis.log"
    contents = path.read_text(encoding="utf-8")
    assert "Demucs CUDA attempt failed: test diagnostic" in contents
    assert contents.endswith("\n")
