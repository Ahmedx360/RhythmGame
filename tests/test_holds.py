import numpy as np

from chart_generator import make_chart

RATE = 22050


def _sustained_song(bpm=110, bars=12):
    """A click on every beat, with a two-beat tone at the start of each bar."""
    beat = 60.0 / bpm
    audio = np.zeros(int(RATE * (bars * 4 * beat + 3)), dtype=np.float32)
    random = np.random.default_rng(0)
    starts = []
    for bar in range(bars):
        origin = 1.0 + bar * 4 * beat
        for index in range(4):
            start = int((origin + index * beat) * RATE)
            click = random.standard_normal(2000) * np.exp(-np.arange(2000) / 300)
            audio[start:start + 2000] += 0.4 * click.astype(np.float32)
        t = np.arange(int(2 * beat * RATE)) / RATE
        tone = sum(np.sin(2 * np.pi * 440 * k * t) / k for k in (1, 2, 3))
        tone *= np.minimum(1, t / 0.008) * np.minimum(1, (t[-1] - t) / 0.03)
        start = int(origin * RATE)
        audio[start:start + len(t)] += 0.3 * tone.astype(np.float32)
        starts.append(origin)
    return audio / np.abs(audio).max(), starts, 2 * beat


def test_sustained_tones_become_holds_of_the_right_length():
    audio, starts, length = _sustained_song()
    holds = [n for n in make_chart(audio, RATE, "Normal")["notes"] if n["duration"]]
    assert len(holds) >= 6
    for note in holds:
        assert min(abs(note["time"] - s) for s in starts) < 0.06
        assert abs(note["duration"] - length) < 0.25


def test_nothing_lands_in_a_held_lane():
    audio, _, _ = _sustained_song()
    for level in ("Easy", "Normal", "Hard", "Very Hard"):
        notes = make_chart(audio, RATE, level)["notes"]
        for hold in (n for n in notes if n["duration"]):
            end = hold["time"] + hold["duration"]
            inside = [n for n in notes
                      if n is not hold and hold["time"] <= n["time"] < end + 0.1]
            assert all(n["lane"] != hold["lane"] for n in inside)
            if level == "Easy":
                assert not [n for n in inside if n["time"] < end]


def test_holds_can_be_turned_off():
    audio, _, _ = _sustained_song()
    notes = make_chart(audio, RATE, holds=False)["notes"]
    assert not any(note["duration"] for note in notes)
