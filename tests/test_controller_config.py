from controller_config import (
    ACTIONS, SetupMenu, action_for, assign, default_bindings, load_bindings,
    save_bindings,
)


def test_defaults_do_not_share_buttons():
    names = [name for slots in default_bindings().values() for name in slots if name]
    assert len(names) == len(set(names))


def test_taking_a_used_button_swaps_the_two():
    bindings = default_bindings()
    assert assign(bindings, "lane_left", 0, "a")
    assert bindings["lane_left"][0] == "a"
    assert bindings["lane_middle"][1] == "dpleft"
    assert action_for(bindings, "a") == "lane_left"


def test_start_and_setup_cannot_lose_their_only_button():
    bindings = default_bindings()
    assert not assign(bindings, "start", 0, None)
    bindings = default_bindings()
    assert assign(bindings, "lane_left", 1, None)
    assert not assign(bindings, "lane_left", 1, "y")
    assert bindings == {**default_bindings(), "lane_left": ["dpleft", None]}


def test_saved_bindings_round_trip(tmp_path):
    path = tmp_path / "folder" / "controller.json"
    bindings = default_bindings()
    assign(bindings, "lane_right", 0, "righttrigger")
    assert save_bindings(path, bindings)
    assert load_bindings(path) == bindings


def test_broken_or_missing_file_gives_defaults(tmp_path):
    path = tmp_path / "controller.json"
    assert load_bindings(path) == default_bindings()
    for text in ("{oops", "[1]", '{"start": [null, null]}', '{"start": 5}'):
        path.write_text(text, encoding="utf-8")
        assert load_bindings(path) == default_bindings()


def test_menu_rebinds_the_selected_slot():
    menu = SetupMenu(default_bindings())
    menu.command("down", 0.0)
    menu.command("select", 0.0)
    menu.capture("lefttrigger")
    assert menu.bindings["lane_middle"][0] == "lefttrigger"
    assert menu.changed and not menu.capturing


def test_menu_capture_times_out_and_done_closes():
    menu = SetupMenu(default_bindings())
    menu.command("select", 0.0)
    menu.tick(SetupMenu.CAPTURE_SECONDS + 1)
    assert not menu.capturing and not menu.changed
    for _ in range(len(ACTIONS) + 1):
        menu.command("down", 10.0)
    menu.command("select", 10.0)
    assert menu.closed
