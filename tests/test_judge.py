from judge import Judge


def _note(time, lane, duration=0.0):
    return {"time": time, "lane_index": lane, "duration": duration}


def test_hold_kept_to_the_end_counts_twice():
    judge = Judge([_note(1.0, 0, 1.0)])
    judge.press(0, "k", 1.0)
    assert judge.active == {0: 0}
    judge.update(2.0)
    assert (judge.hits, judge.misses, judge.combo, judge.message) == (2, 0, 2, "HOLD!")


def test_letting_go_early_breaks_the_combo():
    judge = Judge([_note(1.0, 0, 1.0)])
    judge.press(0, "k", 1.0)
    judge.release("k", 1.4)
    assert (judge.hits, judge.misses, judge.combo, judge.message) == (1, 1, 0, "RELEASED")


def test_letting_go_just_before_the_end_is_fine():
    judge = Judge([_note(1.0, 0, 1.0)])
    judge.press(0, "k", 1.0)
    judge.release("k", 1.9)
    assert (judge.hits, judge.misses) == (2, 0)


def test_lane_stays_held_while_any_of_its_buttons_is_down():
    judge = Judge([_note(1.0, 1, 1.0)])
    judge.press(1, "pad:a", 1.0)
    judge.press(1, "pad:dpdown", 1.2)
    judge.release("pad:a", 1.4)
    assert judge.active and judge.misses == 0


def test_hold_survives_a_pause_if_pressed_again():
    judge = Judge([_note(1.0, 2, 2.0)])
    judge.press(2, "k", 1.0)
    judge.release("k", 1.5, paused=True)
    judge.resume(1.5)
    judge.press(2, "k", 1.9)
    judge.update(3.0)
    assert (judge.hits, judge.misses) == (2, 0)


def test_hold_is_lost_if_not_grabbed_again_after_a_pause():
    judge = Judge([_note(1.0, 2, 3.0)])
    judge.press(2, "k", 1.0)
    judge.release("k", 1.5, paused=True)
    judge.resume(1.5)
    judge.update(2.5)
    assert not judge.active and judge.misses == 1


def test_missed_and_stray_notes():
    judge = Judge([_note(1.0, 0), _note(5.0, 1)])
    judge.press(0, "k", -1.0)            # during the count-in
    assert judge.misses == 0
    judge.update(1.5)
    assert judge.misses == 1
    judge.press(2, "k", 2.0)
    assert judge.misses == 2
    judge.finish()
    assert judge.misses == 3 and all(judge.judged)


def test_hold_grabbed_during_the_pause_keeps_running():
    judge = Judge([_note(1.0, 0, 2.0)])
    judge.press(0, "k", 1.0)
    judge.release("k", 1.5, paused=True)
    judge.keep_down(0, "k")
    judge.resume(1.5)
    judge.update(3.0)
    assert (judge.hits, judge.misses) == (2, 0)
