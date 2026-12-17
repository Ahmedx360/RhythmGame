import os

os.environ.setdefault("SDL_VIDEODRIVER", "dummy")
os.environ.setdefault("SDL_AUDIODRIVER", "dummy")

import pytest

pygame = pytest.importorskip("pygame")

from rhythm_game import App, chart_path_for  # noqa: E402


@pytest.fixture
def app(tmp_path, monkeypatch):
    monkeypatch.setenv("RHYTHMGAME_CONFIG", str(tmp_path / "controller.json"))
    instance = App()
    yield instance
    instance.pads.close()
    pygame.quit()


def test_song_screen_appears_after_choosing_a_file(app, tmp_path):
    song = tmp_path / "Song.mp3"
    song.write_bytes(b"x")
    app.choose_song(song)
    keys = [row[0] for row in app.rows()]
    assert keys[app.row] == "generate" and "saved" not in keys
    chart_path_for(song).write_text("{}", encoding="utf-8")
    assert "saved" in [row[0] for row in app.rows()]
    app.draw()


def test_settings_change_the_generator_options(app, tmp_path):
    song = tmp_path / "Song.mp3"
    song.write_bytes(b"x")
    app.choose_song(song)
    app.row = 0
    app.command("right")
    app.command("down")
    app.command("select")
    assert app.options()["difficulty"] == "Hard"
    app.command("up")
    app.command("right")
    assert app.options()["difficulty"] == "Very Hard"
    assert app.options()["holds"] is False
    app.bpm = "900"
    with pytest.raises(ValueError):
        app.options()


def test_rejects_other_file_types_and_goes_back(app, tmp_path):
    app.choose_song(tmp_path / "picture.png")
    assert app.song is None and app.message
    app.command("back")
    assert not app.running
