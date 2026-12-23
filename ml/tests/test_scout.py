"""Tests of the reader of scout files. Every file is generated (scout_files.py): no real one is in the
repository, and nothing here says how well the reader copes with the files of a real scout."""
import dataclasses

import pytest

from scout_files import NAMES, Match, full_match, line, sequence
from volleystat_ml import scout
from volleystat_ml.scout import AWAY, HOME, ScoutError, Stretch, read


def texts(match):
    """The findings of a match as (line number, text)."""
    return [tuple(finding) for finding in read(match.data()).findings]


def problems(data):
    with pytest.raises(ScoutError) as refused:
        read(data)
    assert all("\n" not in problem for problem in refused.value.problems)
    return refused.value.problems


def small(**options):
    """HOME wins 3-1 (HAHH) and 3-0 (HHH)."""
    return Match("HAHH", "HHH", **options)


# --- a file that is right -----------------------------------------------------------------

def test_every_rally_of_a_five_set_match_is_read_with_its_place_and_sides():
    match = full_match()
    read_match = read(match.data())
    assert len(read_match.rallies) == 206 == sum(entry.home + entry.away for entry in read_match.sets)
    assert [tuple(entry) for entry in read_match.sets] == [(1, 25, 20), (2, 23, 25), (3, 25, 17), (4, 19, 25), (5, 15, 12)]
    for found, made in zip(read_match.rallies, match.rallies, strict=True):
        assert dataclasses.astuple(found) == (made["set"], made["home"] + made["away"], match.number(made["serve"]), made["start"],
                                              made["last"], made["written"], made["server"], made["winner"])
    assert (read_match.findings, read_match.stretches, read_match.points_without_rally, read_match.camera_lines) == ((), (), 0, 1)


@pytest.mark.parametrize("newline", ["\n", "\r\n"])
@pytest.mark.parametrize("encoding, names", [
    ("cp1252", ("Zo\u2026e", "\u201cGe\u201d", "F\u0152", "B\u00fc", "H\u00c5", "R\u00a0S")),
    ("cp1250", ("Zo\u2026e", "Ge\u0142", "F\u0165", "B\u0171", "H\u0159", "R\u015f")),
    ("cp1251", ("\u0416\u2026", "\u0410", "\u0411", "\u0412", "\u0413", "\u042f")),
    ("cp1253", ("\u0396\u2026", "\u0391", "\u0392", "\u0393", "\u0394", "\u03a9")),
    ("cp1254", NAMES),
    ("utf-8", ("H\u00c5\u2026", "\u011e", "\u0130", "\u0085", "\u2028", "\u7403")),
    ("utf-8-sig", NAMES),
    ("utf-16", NAMES),
    # The second byte of these letters is a backslash, a bracket or a bar.
    ("cp932", ("\u30bd\u30bc", "\u8868", "\u30fc", "\u30dd", "\u80fd", "\u5341")),
    ("cp936", ("\u8bd5", "\u4e02", "\u4e05", "\u7403", "\u961f", "\u9986")),
    ("cp949", ("\ubc30\uad6c", "\uac02", "\ud300", "\uc2ec", "\ud310", "\uad00")),
])
def test_no_code_page_changes_the_rallies(encoding, names, newline):
    match = small()
    match.names = names
    assert read(match.data(encoding, newline)) == read(small().data())


def test_a_byte_that_no_code_page_defines_is_no_obstacle():
    data = small().data().replace(b"KUMSAL", b"\x81\x8d\x8f\x90\x9d\x85\x0b\x0c\x1c")
    assert read(data) == read(small().data())


def test_no_name_is_kept_or_reported():
    """Neither the result nor any message of a file with many breaks holds text of the file."""
    match = small()
    match.table = [(3, 0), (3, 0), (3, 2)]
    match.change(match.rallies[2]["point"], code="*p09:01")
    match.lines.insert(8, line("*Zorlu KUMSAL", 1, 50))
    found = read(match.data())
    assert found.findings and found.stretches
    broken = small()
    broken.change(broken.rallies[1]["serve"], second="KUMSAL")
    broken.change(broken.rallies[2]["serve"], set_number="Zorlu")
    broken.lines[broken.rallies[3]["serve"]] = "*05SM-;KUMSAL GEZER"
    said = repr(found) + "\n".join(problems(broken.data()))
    for name in NAMES:
        for part in (name, name.split()[0].strip("\u2026"), name.split()[-1]):
            assert part not in said and part.encode("cp1254").decode("latin-1") not in said


def test_the_result_can_not_hold_text():
    """The types keep it out: whatever is added later has to pass this test."""
    allowed = {"int", "int | None", "str | None"}
    assert {field.type for field in dataclasses.fields(scout.Rally)} <= allowed
    found = read(full_match().data())
    assert {rally.server for rally in found.rallies} | {rally.winner for rally in found.rallies} == {HOME, AWAY}


# --- files that can not be used -----------------------------------------------------------

@pytest.mark.parametrize("data", [b"", b"set,home,away\n1,25,20\n", b"\x00" * 100, small().data().replace(b"[3SCOUT]", b"[3LINES]"),
                                  small().data().replace(b"[3DATAVOLLEYSCOUT]", b"[3OTHER]"), b"[3SCOUT]\n"])
def test_another_kind_of_file_is_refused(data):
    [problem] = problems(data)
    assert problem.startswith("is not a Data Volley scout file: it has no section [3")


def test_a_file_without_video_times_is_refused_with_that_reason():
    [problem] = problems(small(timed=False).data())
    assert problem.startswith("holds no video time: no serve, contact or point of it is linked to a second of a video")


def test_a_file_whose_serves_have_no_time_is_refused():
    match = small()
    for rally in match.rallies:
        match.change(rally["serve"], second="")
    assert problems(match.data()) == ["holds no video time for any serve, so its rallies have no start"]


def test_a_file_without_a_rally_is_refused():
    match = small()
    match.lines = match.lines[:4]
    assert problems(match.data()) == ["holds no rally: no point line of it follows a serve line"]
    match.lines = []
    assert problems(match.data()) == ["holds no rally: no point line of it follows a serve line"]


def test_two_matches_in_one_file_are_refused():
    match = small()
    [problem] = problems(match.data() + b"[3SCOUT]\r\n" + "\r\n".join(match.lines).encode())
    assert problem == f"line {len(match.head()) + len(match.lines) + 1}: the section [3SCOUT] starts a second time"


def test_a_damaged_line_is_refused():
    match = small()
    index = match.rallies[3]["serve"]
    match.lines[index] = match.lines[index][:20]
    assert problems(match.data()) == [
        f"line {match.number(index)}: is cut short, so the file is damaged: it has 8 fields, and the video second is field 13"]


@pytest.mark.parametrize("change, reason", [
    ({"set_number": ""}, "holds no set number in field 9"),
    ({"set_number": "12"}, "holds no set number in field 9"),
    ({"second": "61.5"}, "the video second in field 13 is not a whole number"),
    ({"second": "1:01"}, "the video second in field 13 is not a whole number"),
])
def test_a_field_that_is_no_number_is_refused(change, reason):
    match = small()
    index = match.rallies[1]["serve"]
    match.change(index, **change)
    assert problems(match.data()) == [f"line {match.number(index)}: {reason}"]


def test_serves_whose_times_run_backwards_are_refused():
    match = small()
    before, after = match.rallies[3], match.rallies[4]
    match.change(after["serve"], second=before["start"] - 5)
    assert problems(match.data()) == [
        f"line {match.number(after['serve'])}: the serve is at second {before['start'] - 5} of the video, but the serve of line "
        f"{match.number(before['serve'])} before it is at second {before['start']}: the times run backwards"]


def test_two_serves_in_the_same_second_are_refused():
    match = small()
    match.change(match.rallies[4]["serve"], second=match.rallies[3]["start"])
    assert "the times run backwards" in problems(match.data())[0]


def test_one_jump_back_is_one_problem():
    """Behind the jump the times run forward again, so the lines after it are not named."""
    match = full_match()
    for rally in match.rallies[100:]:
        for index in range(rally["serve"], rally["point"] + 1):
            match.change(index, second=int(match.lines[index].split(";")[12]) - 2_500)
    assert len(problems(match.data())) == 1


def test_sets_out_of_order_are_refused():
    match = small()
    index = match.rallies[5]["serve"]
    # Every line of a rally goes back; it is one problem.
    for number in range(index, match.rallies[5]["point"] + 1):
        match.change(number, set_number=1)
    assert problems(match.data()) == [f"line {match.number(index)}: goes back from set 2 to set 1, so the lines are not in the order of play"]


def test_a_second_video_file_is_refused():
    match = small()
    for rally in match.rallies[4:]:
        for index in range(rally["serve"], rally["point"] + 1):
            match.change(index, video=2)
    [problem] = problems(match.data())
    assert problem.startswith(f"line {match.number(match.rallies[4]['serve'])}: the times of this line belong to another video file")


def test_a_long_list_of_problems_is_cut():
    match = full_match()
    for rally in match.rallies[:50]:
        match.change(rally["serve"], second="x")
    found = problems(match.data())
    assert len(found) == scout.MAX_PROBLEMS + 1 and found[-1] == "and 30 more problem(s) of these kinds"


# --- warnings: the score ------------------------------------------------------------------

def test_a_point_that_goes_to_the_other_side_than_the_score_puts_two_winners_in_doubt():
    match = small()
    rally = match.rallies[3]
    match.change(rally["point"], code="ap03:01")
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["point"]), "gives the point to AWAY, but only the score of HOME rises: a wrong letter, or a correction of the "
                                       "point before; the winners of this point and of the one before it are not used")]
    assert [entry.winner for entry in found.rallies] == [HOME, AWAY, None, None, HOME, HOME, HOME]


def test_points_without_a_line_are_counted_and_their_time_is_a_stretch():
    match = small()
    gone, after = match.rallies[1], match.rallies[2]
    # The whole second rally is missing: 1-0 is followed by 2-1.
    del match.lines[gone["serve"]:gone["point"] + 2]
    shift = gone["point"] + 2 - gone["serve"]
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(after["point"] - shift), "the score goes from 1-0 to 2-1: 1 point(s) before this one have no line")]
    assert (len(found.rallies), found.points_without_rally) == (6, 1)
    # AWAY serves after a point of HOME, because it won the point that is missing. That puts nobody in doubt.
    assert [(rally.server, rally.winner) for rally in found.rallies[:2]] == [(HOME, HOME), (AWAY, HOME)]
    assert found.stretches == (Stretch(match.rallies[0]["written"], after["start"]),)


def test_a_file_that_starts_inside_a_set_says_so():
    match = small()
    match.lines = match.lines[match.rallies[2]["serve"]:]
    found = read(match.data())
    assert found.findings[0].text == "the score goes from 0-0 to 2-1: 2 point(s) before this one have no line"
    assert found.stretches == (Stretch(None, match.rallies[2]["start"]),) and found.points_without_rally == 2


def test_a_missing_point_line_does_not_join_two_rallies():
    """The second rally keeps its serve and loses its point line. The next serve began the rally of the next
    point, whichever side served, and what was played before it is a stretch."""
    match = small()
    second, third = match.rallies[1], match.rallies[2]
    del match.lines[second["point"]:second["point"] + 2]
    found = read(match.data())
    assert [(rally.point, rally.start_s, rally.last_contact_s, rally.server, rally.winner) for rally in found.rallies[:3]] == [
        (1, 40, 41, HOME, HOME), (3, third["start"], third["last"], AWAY, HOME), (4, 133, 138, HOME, HOME)]
    assert (len(found.rallies), found.points_without_rally) == (6, 1)
    assert found.stretches == (Stretch(match.rallies[0]["written"], third["start"]),)
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(second["serve"]), f"a serve without a point before the serve of line {match.number(third['serve'] - 2)}, where the score "
                                        "misses 1 point(s): it began another rally; it is not compared"),
        (match.number(third["point"] - 2), "the score goes from 1-0 to 2-1: 1 point(s) before this one have no line")]


def test_a_missing_point_line_between_two_serves_of_one_side():
    match = small()
    first, second = match.rallies[4], match.rallies[5]
    del match.lines[first["point"]:first["point"] + 2]
    found = read(match.data())
    assert [(rally.point, rally.start_s, rally.server) for rally in found.rallies[4:]] == [(2, second["start"], HOME), (3, 403, HOME)]
    assert found.stretches == (Stretch(match.rallies[3]["written"], second["start"]),)


def test_lines_missing_from_one_serve_through_the_next_leave_the_rally_without_a_place():
    """One serve is left for two rallies. The pause between them shows that the contacts are not from the
    rally of this serve, so nothing tells where the rally of the point began."""
    match = full_match()
    first, second = match.rallies[20], match.rallies[21]
    del match.lines[first["serve"] + 1:second["serve"] + 1]
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (205, 1)
    rally = found.rallies[20]
    assert (rally.point, rally.start_s, rally.last_contact_s, rally.written_s, rally.server, rally.winner) == (
        22, None, None, second["written"], None, second["winner"])
    assert found.stretches == (Stretch(match.rallies[19]["written"], second["written"]),)
    assert found.findings[0] == (match.number(first["serve"]), "the score misses 1 point(s) here, and more than 10 s pass between two lines of this "
                                 "rally: its lines can belong to two rallies; it is not compared")


@pytest.mark.parametrize("contacts", [0, 1])
def test_a_long_wait_for_the_point_line_also_shows_two_rallies(contacts):
    match = small()
    first, second = match.rallies[1], match.rallies[2]
    # Left are the serve of the second rally, optionally with a contact, and the point line of the third one.
    match.lines[first["serve"] + 1:second["point"]] = [line("a05RQ+", 1, first["start"] + 2)] * contacts
    found = read(match.data())
    assert (found.rallies[1].point, found.rallies[1].start_s) == (3, None)
    assert found.stretches == (Stretch(match.rallies[0]["written"], second["written"]),)
    # A point line without a second hides that wait, and then the stretch lasts until the next serve.
    match.change(match.lines.index(next(text for text in match.lines if text.startswith("*p02:01"))), second="")
    found = read(match.data())
    assert found.rallies[1].start_s is None and found.stretches == (Stretch(match.rallies[0]["written"], match.rallies[3]["start"]),)


def test_ten_seconds_between_two_lines_are_still_one_rally():
    match = small()
    gone, rally = match.rallies[1], match.rallies[2]
    match.lines[rally["serve"] + 1:rally["point"]] = [line("*05RQ+", 1, rally["start"] + 10)]
    match.change(rally["serve"] + 2, second=rally["start"] + 20)
    for index in range(rally["serve"] + 3, len(match.lines)):
        text = match.lines[index].split(";")[12]
        if text:
            match.change(index, second=int(text) + 60)
    del match.lines[gone["serve"]:gone["point"] + 2]
    found = read(match.data())
    assert (found.rallies[1].start_s, found.rallies[1].last_contact_s) == (rally["start"], rally["start"] + 10)
    index = match.lines.index(line("*05RQ+", 1, rally["start"] + 10))
    for changed, second in ((index, rally["start"] + 11), (index + 1, rally["start"] + 21)):
        before = match.lines[changed]
        match.change(changed, second=second)
        assert read(match.data()).rallies[1].start_s is None
        match.lines[changed] = before


def test_a_touch_that_was_typed_late_does_not_make_a_pause_longer():
    """The pause is measured from the latest line, 8 s after the serve, and not from the one written after it."""
    match = small()
    first, rally = match.rallies[1], match.rallies[2]
    match.lines[rally["serve"] + 1:rally["point"]] = [line("*05RQ+", 1, rally["start"] + 8), line("a06EQ+", 1, rally["start"] + 7)]
    match.change(rally["serve"] + 3, second=rally["start"] + 18)
    del match.lines[first["serve"]:first["point"] + 2]
    found = read(match.data())
    assert (found.rallies[1].start_s, found.rallies[1].last_contact_s) == (rally["start"], rally["start"] + 7)


def test_a_pause_where_the_score_is_in_doubt_shows_two_rallies():
    """The score of the last point does not rise by one point for its side, so nothing says how many points are missing."""
    match = small()
    rally = match.rallies[3]
    match.lines[rally["serve"] + 1:rally["point"]] = [line("a05RQ+", 1, rally["start"] + 1)]
    match.change(rally["serve"] + 2, code="ap01:02", second=rally["start"] + 11)
    match.table[0] = (1, 2)
    assert read(match.data()).rallies[3].start_s == rally["start"]
    # Without a second in the point line nothing shows a pause, and no point is missing.
    match.change(rally["serve"] + 2, second="")
    assert read(match.data()).rallies[3].start_s == rally["start"]
    match.change(rally["serve"] + 2, second=rally["start"] + 12)
    found = read(match.data())
    assert (found.rallies[3].start_s, found.rallies[3].written_s) == (None, rally["start"] + 12)
    assert (match.number(rally["serve"]), "the score is in doubt here, and more than 10 s pass between two lines of this rally: its lines can "
                                          "belong to two rallies; it is not compared") in found.findings


def test_a_stretch_has_a_length():
    """A sanction in the second of the point before it, and a rally whose only times are one second."""
    match = small()
    rally = match.rallies[1]
    match.lines.insert(rally["point"] + 1, line("ap01:02", 1, rally["written"]))
    for after in match.rallies[2:4]:
        match.change(after["point"] + 1, code=f"*p{after['home']:02d}:02")
    match.table[0] = (3, 2)
    found = read(match.data())
    assert (found.points_without_rally, found.stretches) == (1, ())
    found = read(with_contacts("", written=100).data())
    assert (found.rallies[0].start_s, found.rallies[0].last_contact_s, found.stretches) == (100, None, ())


def test_a_corrected_score_can_hide_a_missing_rally_too():
    """2-1 becomes 1-4: one point was moved, and one more was played than the lines show."""
    match = small()
    del match.lines[match.rallies[3]["serve"] + 1:match.rallies[3]["point"]]
    match.change(match.rallies[3]["serve"] + 1, code="ap01:04", second=163)
    match.table[0] = (1, 4)
    found = read(match.data())
    assert found.findings[1].text == ("the score goes from 2-1 to 1-4: a correction, and 1 point(s) before this one have no line; the winners of this "
                                      "point and of the one before it are not used")
    assert (found.rallies[3].point, found.rallies[3].start_s, found.points_without_rally) == (5, None, 1)
    assert Stretch(match.rallies[2]["written"], 163) in found.stretches


def test_points_without_rally_are_counted_from_the_score():
    """A point that is taken back and given to the other side in two lines is the point of the rally before
    them. A replayed point has two rallies, and that hides no other point without one."""
    match = small()
    rally, after = match.rallies[2], match.rallies[3]
    match.lines[rally["point"] + 1:rally["point"] + 1] = [line("ap01:01", 1, rally["written"] + 1), line("ap01:02", 1, rally["written"] + 2)]
    match.change(after["serve"] + 2, code="a07SM-")
    match.change(after["point"] + 2, code="*p02:02")
    match.table[0] = (2, 2)
    found = read(match.data())
    assert (len(found.rallies), [tuple(entry)[1:] for entry in found.sets], found.points_without_rally) == (7, [(2, 2), (3, 0)], 0)
    # The next point without a rally is a sanction again.
    match.lines.insert(rally["point"] + 3, line("ap01:03", 1, rally["written"] + 3))
    match.change(after["point"] + 3, code="*p02:03")
    match.table[0] = (2, 3)
    assert read(match.data()).points_without_rally == 1

    match = small()
    rally = match.rallies[2]
    # The third point is taken back and played again, and the last point of the set has no serve line.
    again = [line("ap01:01", 1, rally["written"] + 1), line("a05SM-", 1, rally["written"] + 12), line("*p02:01", 1, rally["written"] + 16)]
    match.lines[rally["point"] + 1:rally["point"] + 1] = again
    del match.lines[match.rallies[3]["serve"] + 3]
    found = read(match.data())
    assert [entry.point for entry in found.rallies[:5]] == [1, 2, 3, 3, 1] and found.points_without_rally == 1
    # Given back later, the point stands for a sanction and not for the rally that was played again.
    match.lines.insert(match.rallies[3]["point"] + 4, line("*p04:01", 1, 150))
    match.table[0] = (4, 1)
    assert read(match.data()).points_without_rally == 2

    # A point key that was hit by mistake and taken back leaves nothing, and neither does the point of a rally that is taken back after it.
    match = small()
    last = match.rallies[3]
    match.lines[last["point"] + 1:last["point"] + 1] = [line("*p04:01", 1, last["written"] + 1), line("*p03:01", 1, last["written"] + 2)]
    assert read(match.data()).points_without_rally == 0
    match.lines.insert(last["point"] + 3, line("*p02:01", 1, last["written"] + 3))
    match.table[0] = (2, 1)
    assert read(match.data()).points_without_rally == 0
    match.lines[last["point"] + 3] = line("*p04:01", 1, last["written"] + 3)
    match.table[0] = (4, 1)
    assert read(match.data()).points_without_rally == 1

    # A score that was typed wrong and put right with the next rally takes no rally away.
    match = small()
    match.change(match.rallies[1]["point"], code="ap02:02")
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 0)
    # Nor does a rally that is played for a point which goes to the other side: 2-1 becomes 1-2.
    match = small()
    match.change(match.rallies[3]["point"], code="ap01:02")
    match.lines.insert(match.rallies[3]["point"] + 1, line("*p02:02", 1, match.rallies[3]["written"] + 1))
    match.table[0] = (2, 2)
    assert read(match.data()).points_without_rally == 1
    # A rally without a serve line is not in the list of rallies, whatever was taken back before it.
    match = small()
    rally, after = match.rallies[2], match.rallies[3]
    match.lines[after["serve"]] = line("ap01:01", 1, rally["written"] + 1)
    match.change(after["point"], code="*p02:01")
    match.table[0] = (2, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (6, 1)


@pytest.mark.parametrize("typed", ["*p01:01", "ap01:00", "*p00:01", "ap02:02"])
def test_a_wrong_score_that_the_next_rally_puts_right_leaves_no_point_without_a_rally(typed):
    """After 1-1 comes a wrong score instead of 2-1, and then 3-1. Every point has its rally."""
    match = small()
    match.change(match.rallies[2]["point"], code=typed)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 0)
    assert "a correction" in " ".join(finding.text for finding in found.findings)


def test_a_rally_whose_point_was_not_counted_stands_for_one_point_only():
    """The second point is written as 1-0 again, and the next line says 3-1: one more point than there are rallies."""
    match = small()
    match.change(match.rallies[1]["point"], code="ap01:00")
    match.change(match.rallies[2]["point"], code="*p03:01")
    match.change(match.rallies[3]["point"], code="*p04:01")
    match.table[0] = (4, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 1)
    # A rally without a serve line is not in the list, so the point that the line gives has none, and the one before it has.
    match = small()
    match.change(match.rallies[1]["point"], code="ap01:00")
    del match.lines[match.rallies[2]["serve"]]
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (6, 1)
    # Once a rally has given its point to a jump of the score, it can not give it to a sanction as well.
    match = small()
    match.change(match.rallies[1]["point"], code="ap01:00")
    index = match.rallies[2]["serve"]
    match.lines.insert(index, line("*p02:01", 1, match.rallies[1]["written"] + 1))
    match.lines.insert(index + 1, line("*p03:01", 1, match.rallies[1]["written"] + 2))
    match.change(match.rallies[2]["point"] + 2, code="*p04:01")
    match.change(match.rallies[3]["point"] + 2, code="*p05:01")
    match.table[0] = (5, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 2)


def test_points_that_are_taken_back_and_given_again_at_once_have_their_rallies():
    """Two lines take the last two points back, and one line gives both again: 2-1, 1-1, 1-0 and 2-1."""
    match = small()
    rally, after = match.rallies[2], match.rallies[3]
    again = [line(code, 1, rally["written"] + 1 + number) for number, code in enumerate(("ap01:01", "*p01:00", "*p02:01"))]
    match.lines[rally["point"] + 1:rally["point"] + 1] = again
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 0)
    # A point that is taken back in a line of its own and comes back with the next rally: 2-1, 1-1 and 3-1.
    match = small()
    match.lines.insert(rally["point"] + 1, again[0])
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 0)
    # The rally that took its place is a replay when the score rises by one again, and a later jump is another point.
    match.change(after["point"] + 1, code="*p02:01")
    match.lines.insert(after["point"] + 2, line("*p04:01", 1, after["written"] + 1))
    match.table[0] = (4, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 2)


def test_a_rally_gives_its_point_to_one_jump_of_the_score():
    """Each time the set has one or two points more than it has rallies."""
    # 2-1 is taken back to 1-1, and a line without a rally says 3-1.
    match = small()
    rally, after = match.rallies[2], match.rallies[3]
    match.lines[rally["point"] + 1:rally["point"] + 1] = [line("ap01:01", 1, rally["written"] + 1), line("*p03:01", 1, rally["written"] + 2)]
    match.change(after["point"] + 2, code="*p04:01")
    match.table[0] = (4, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 1)
    # The second rally adds no point. The score jumps in a line without a rally and again with the third rally.
    match = small()
    match.change(match.rallies[1]["point"], code="ap01:00")
    match.change(rally["point"], code="*p04:01")
    match.change(after["point"], code="*p05:01")
    match.lines.insert(rally["serve"], line("*p02:01", 1, match.rallies[1]["written"] + 1))
    match.table[0] = (5, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 2)
    # The second line says 2-2 instead of 1-1 and the third one is right. So no rally lost its point, and 4-1 is one too many.
    match = small()
    match.change(match.rallies[1]["point"], code="ap02:02")
    match.change(after["point"], code="*p04:01")
    match.table[0] = (4, 1)
    found = read(match.data())
    assert (len(found.rallies), found.points_without_rally) == (7, 1)


def test_a_doubtful_first_point_of_a_set_leaves_the_set_before_alone():
    match = small()
    match.change(match.rallies[4]["point"], code="ap01:00")
    found = read(match.data())
    assert "gives the point to AWAY, but only the score of HOME rises" in found.findings[0].text
    assert [(entry.point, entry.winner) for entry in found.rallies[3:6]] == [(4, HOME), (1, None), (2, HOME)]


def test_a_corrected_score_puts_two_winners_in_doubt():
    match = small()
    # 1-1 became 2-1, and the scout moves the last point: 1-2.
    match.change(match.rallies[3]["point"], code="ap01:02")
    match.table[0] = (1, 2)
    found = read(match.data())
    # The other finding is the final score of 1-2.
    assert found.findings[1] == (match.number(match.rallies[3]["point"]),
                                 "the score goes from 2-1 to 1-2: a correction; the winners of this point and of the one before it "
                                 "are not used")
    assert [rally.winner for rally in found.rallies[:4]] == [HOME, AWAY, None, None]


def test_a_score_that_is_put_right_between_two_rallies_is_no_point():
    match = small()
    # The second point is given to HOME (2-0), and a line of its own turns the score into 1-1.
    match.change(match.rallies[1]["point"], code="*p02:00")
    index = match.rallies[1]["point"] + 1
    match.lines.insert(index, line("ap01:01", 1, match.rallies[1]["written"] + 2))
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(index), "the score goes from 2-0 to 1-1: a correction; the winners of this point and of the one before it are not used")]
    assert (len(found.rallies), found.points_without_rally, found.stretches) == (7, 0, ())
    assert [(rally.server, rally.winner) for rally in found.rallies[:3]] == [(HOME, HOME), (HOME, None), (AWAY, HOME)]


def test_a_point_line_that_is_there_twice_counts_once():
    match = small()
    index = match.rallies[1]["point"]
    match.lines.insert(index + 1, match.lines[index])
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [(match.number(index + 1), "repeats the point before it, and was ignored")]
    assert len(found.rallies) == 7 and found.stretches == ()


def test_the_set_table_and_the_point_lines_must_agree():
    match = small()
    match.table[0] = (4, 1)
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.head().index("[3SET]") + 2,
         "the set table says 4-1 for set 1, but its last point line says 3-1; what was played after that line is not known")]
    assert found.stretches == (Stretch(match.rallies[3]["written"], match.rallies[4]["start"]),)


def test_a_file_that_stops_before_the_match_ends_says_so():
    match = small()
    match.table = [(3, 1), (3, 0), (1, 3)]
    found = read(match.data())
    assert found.findings[0].text == "the set table goes on with set 3, but the file holds no line of it"
    assert found.stretches == (Stretch(match.rallies[-1]["written"], None),)


def test_without_a_set_table_nobody_knows_whether_the_match_went_on():
    match = small()
    match.table = [(0, 0), (0, 0)]
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [
        "the file has no set table, so it does not tell whether the match went on after this line"]
    assert found.stretches == (Stretch(match.rallies[-1]["written"], None),)


def test_the_set_table_can_hold_spaces_and_sets_that_were_not_played():
    """The programs write a score as "25-20", "25 -20" and " 4- 8", and 0-0 for a set that nobody played."""
    match = Match(sequence(25, 20), sequence(8, 25))
    for final in (b"%d -%d", b" %d- %d", b"%2d - %2d"):
        data = match.data().replace(b" 25-20 ", final % (25, 20)).replace(b" 8-25 ", final % (8, 25))
        assert data != match.data() and read(data) == read(match.data())
        [finding] = read(data.replace(final % (8, 25), final % (9, 25))).findings
        assert finding.text.startswith("the set table says 9-25 for set 2, but its last point line says 8-25")
    for empty in (b"0-0", b" 0- 0", b"00-00"):
        rows = b"".join(b"True;%s;%s;%s;%s;0;\r\n" % ((empty,) * 4) for _ in range(3))
        found = read(match.data().replace(b"[3PLAYERS-H]", rows + b"[3PLAYERS-H]"))
        assert (found.findings, found.stretches) == ((), ())


def test_a_set_without_any_end_is_open():
    match = small()
    match.table = [(3, 1), (0, 0)]
    match.lines.pop()
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [
        "nothing says that set 2 ended here; what was played after this line is not known"]
    assert found.stretches == (Stretch(match.rallies[-1]["written"], None),)


def test_a_set_that_is_missing_in_the_middle_is_named():
    match = Match("HHH", "AAA", "HHH")
    first, last = match.rallies[3]["serve"] - 4, match.rallies[6]["serve"] - 4
    del match.lines[first:last]
    found = read(match.data())
    assert [finding.text for finding in found.findings] == ["set 3 starts here, and the file holds no line of set 2"]
    assert found.stretches == (Stretch(match.rallies[2]["written"], match.rallies[6]["start"]),)


def test_an_end_line_of_another_set_and_a_set_that_goes_on_are_named():
    match = small()
    end = match.rallies[3]["point"] + 2
    match.change(end, code="**2set")
    assert [tuple(finding) for finding in read(match.data()).findings] == [(match.number(end), "ends set 2, but set 1 was being played")]
    match = small()
    match.lines.insert(match.rallies[2]["serve"], line("**1set", 2, 100))
    assert texts(match) == [(match.number(match.rallies[2]["serve"] + 1), "set 1 goes on after the line that ended it")]


# --- warnings: impossible sets ------------------------------------------------------------

@pytest.mark.parametrize("scores", [
    [(25, 20), (23, 25), (25, 17), (19, 25), (15, 12)],   # indoor
    [(21, 15), (21, 19), (21, 23), (15, 21)],              # sets to 21
    [(21, 18), (19, 21), (17, 15)],                        # the deciding set goes on past its target
    [(25, 23), (32, 30), (24, 26)],                        # no set tells the target exactly
    [(25, 20)], [(26, 24)], [(15, 5)],                     # one set
    [(25, 20), (25, 20), (25, 20), (25, 20)],              # a training match that goes on after 3-0
    [(25, 20), (20, 25), (25, 17), (19, 25), (15, 12), (15, 11)],  # a golden set after 3-2
    [(25, 20), (20, 25), (25, 17), (19, 25), (12, 15), (15, 11)],  # and after 2-3
    [(25, 20), (25, 18), (25, 17), (15, 12)],              # after 3-0
    [(25, 20), (20, 25), (25, 17), (25, 22), (13, 15)],    # after 3-1
    # The two short sets do not vote on where the others end.
    [(25, 20), (24, 26), (26, 24), (24, 26), (15, 10), (15, 11)],
])
def test_sets_of_any_competition_are_possible(scores):
    match = Match(*(sequence(*score) for score in scores))
    assert texts(match) == []


@pytest.mark.parametrize("scores, wrong", [
    ([(25, 20), (25, 24)], [(2, 25)]),            # a lead of one
    ([(25, 20), (21, 15), (25, 18)], [(2, 25)]),  # too short
    ([(25, 20), (27, 20), (25, 18)], [(2, 25)]),  # it was over at 25-20
    ([(25, 20), (20, 25), (28, 20)], [(3, 25)]),  # a deciding set is never longer than the others
    ([(25, 20), (20, 25), (15, 14)], [(3, 25)]),
    ([(25, 20), (25, 18), (15, 10)], [(3, 25)]),  # short, and it neither decided the match nor followed its end
    ([(25, 20), (25, 18), (18, 25), (15, 10)], [(4, 25)]),
    ([(25, 20), (20, 25), (25, 17), (19, 25), (15, 14), (15, 14)], [(5, 25), (6, 25)]),
])
def test_a_set_that_no_rule_ends_there_is_only_a_warning(scores, wrong):
    match = Match(*(sequence(*score) for score in scores))
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [
        f"set {number} ends {scores[number - 1][0]}-{scores[number - 1][1]}, which is not a final score where a set goes to {target} "
        "points with a lead of 2" for number, target in wrong]
    assert len(found.rallies) == sum(map(sum, scores)) and found.stretches == ()


# --- warnings: the serve ------------------------------------------------------------------

def test_the_winner_serves_next():
    match = small()
    rally = match.rallies[2]
    match.change(rally["serve"], code="*05SM-")
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"]), "HOME serves, but AWAY won the point before; the server here and the winner there are not used")]
    assert [(entry.server, entry.winner) for entry in found.rallies[:4]] == [(HOME, HOME), (HOME, None), (None, HOME), (HOME, HOME)]


def test_a_correction_explains_a_changed_server():
    match = small()
    # The second point was given to HOME (2-0) and is corrected with the next one (2-1).
    match.change(match.rallies[1]["point"], code="*p02:00")
    found = read(match.data())
    assert len(found.findings) == 1 and "a correction" in found.findings[0].text
    assert [(entry.server, entry.winner) for entry in found.rallies[:3]] == [(HOME, HOME), (HOME, None), (AWAY, None)]


def test_a_point_without_a_rally_is_a_sanction_or_a_gap():
    match = small()
    rally = match.rallies[1]
    # The second point has only its line, and the server after it is not judged.
    del match.lines[rally["serve"]:rally["point"]]
    match.change(match.rallies[2]["serve"] - (rally["point"] - rally["serve"]), code="*05SM-")
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"]), "a point without a rally: a sanction, a correction, or a rally that was not scouted; it is not compared")]
    assert (len(found.rallies), found.points_without_rally) == (6, 1)
    assert found.stretches == (Stretch(match.rallies[0]["written"], rally["written"]),)


def test_a_rally_without_its_serve_line_is_not_placed():
    match = full_match()
    index = next(number for number, rally in enumerate(match.rallies) if number and rally["point"] - rally["serve"] > 4)
    rally = match.rallies[index]
    del match.lines[rally["serve"]]
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["point"] - 1), "the rally of this point has no serve line, so its start is not known; it is not compared")]
    assert len(found.rallies) == 205 and found.stretches == (Stretch(match.rallies[index - 1]["written"], rally["written"]),)


def test_a_replayed_rally_is_a_stretch_in_front_of_the_rally_that_counts():
    match = small()
    rally = match.rallies[2]
    match.lines[rally["serve"]:rally["serve"]] = [line("a05SM-", 1, rally["start"] - 8), line("*03RQ+", 1, rally["start"] - 7)]
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"]), f"a serve without a point before the serve of line {match.number(rally['serve'] + 2)}: the rally was "
                                       "replayed, or the line was written twice; it is not compared")]
    assert found.stretches == (Stretch(rally["start"] - 8, rally["start"]),)
    assert (found.rallies[2].start_s, found.rallies[2].last_contact_s, len(found.rallies)) == (rally["start"], rally["last"], 7)


def test_a_serve_of_the_other_side_is_a_contact_with_a_wrong_letter():
    match = small()
    rally = match.rallies[2]
    match.lines.insert(rally["serve"] + 1, line("*05SM-", 1, rally["start"] + 1))
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"] + 1), "a serve of HOME in the rally that AWAY served; it was read as another contact")]
    assert (found.rallies[2].start_s, found.rallies[2].server) == (rally["start"], AWAY)


def test_a_wrong_side_serve_that_is_the_last_line_of_a_rally_proves_play():
    match = small()
    rally = match.rallies[2]
    match.lines.insert(rally["serve"] + 2, line("*05SM-", 1, rally["last"] + 1))
    found = read(match.data())
    assert "it was read as another contact" in found.findings[0].text
    assert (found.rallies[2].start_s, found.rallies[2].last_contact_s) == (rally["start"], rally["last"] + 1)


def test_a_wrong_side_serve_in_front_of_the_right_one_does_not_begin_the_rally():
    """AWAY won the point before, so the serve of AWAY began the rally. The line in front of it may be a typing
    error or a rally that was replayed, and nothing tells which."""
    match = small()
    rally = match.rallies[2]
    match.lines[rally["serve"]:rally["serve"]] = [line("*05SM-", 1, rally["start"] - 6), line("a05RQ+", 1, rally["start"] - 5)]
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"]), f"a serve of HOME before the serve of line {match.number(rally['serve'] + 2)}, in the rally that AWAY served; "
                                       "it is not compared")]
    assert (found.rallies[2].start_s, found.rallies[2].last_contact_s, found.rallies[2].server) == (rally["start"], rally["last"], AWAY)
    assert found.rallies[1].winner == AWAY and found.stretches == (Stretch(rally["start"] - 6, rally["start"]),)


def test_the_last_serve_of_the_side_that_must_serve_counts_when_the_other_side_serves_in_between():
    """AWAY must serve and serves twice, because the rally was replayed. A wrong letter stands between the two."""
    match = small()
    rally = match.rallies[2]
    match.lines[rally["serve"]:rally["serve"]] = [line("a05SM-", 1, rally["start"] - 8), line("*05SM-", 1, rally["start"] - 6)]
    found = read(match.data())
    first, last = match.number(rally["serve"]), match.number(rally["serve"] + 2)
    assert [tuple(finding) for finding in found.findings] == [
        (first, f"a serve without a point before the serve of line {last}: the rally was replayed, or the line was written twice; it is not compared"),
        (first + 1, f"a serve of HOME before the serve of line {last}, in the rally that AWAY served; it is not compared")]
    assert (found.rallies[2].start_s, found.rallies[2].last_contact_s, found.rallies[2].server) == (rally["start"], rally["last"], AWAY)
    assert found.stretches == (Stretch(rally["start"] - 8, rally["start"]),) and len(found.rallies) == 7


@pytest.mark.parametrize("before", [6, 10])
def test_two_sides_that_serve_with_nothing_to_tell_them_apart_leave_the_rally_without_a_place(before):
    match = small()
    rally = match.rallies[0]
    match.lines.insert(rally["serve"], line("a05SM-", 1, rally["start"] - before))
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"] + 1), f"both sides serve in this rally, first in line {match.number(rally['serve'])}, and nothing tells which "
                                           "serve began it; it is not compared")]
    assert (found.rallies[0].start_s, found.rallies[0].server, found.rallies[0].winner) == (None, None, HOME)
    assert found.stretches == (Stretch(rally["start"] - before, rally["written"]),)
    # The rally after it is judged as always.
    assert (found.rallies[1].start_s, found.rallies[1].server, len(found.rallies)) == (76, HOME, 7)


def test_a_serve_after_a_pause_began_a_rally_of_its_own():
    """Nobody knows who serves first in a set. 11 s after the line before it, the second serve can not be a
    contact with a wrong letter, so it began the rally."""
    match = small()
    rally = match.rallies[0]
    match.lines.insert(rally["serve"], line("a05SM-", 1, rally["start"] - 11))
    found = read(match.data())
    assert (found.rallies[0].start_s, found.rallies[0].server) == (rally["start"], HOME)
    assert found.stretches == (Stretch(rally["start"] - 11, rally["start"]),)
    # A contact in between fills the pause, and a serve without a second does not show one.
    match.lines.insert(rally["serve"] + 1, line("*05RQ+", 1, rally["start"] - 8))
    assert read(match.data()).rallies[0].start_s is None
    del match.lines[rally["serve"] + 1]
    match.change(rally["serve"], second="")
    found = read(match.data())
    assert found.rallies[0].start_s is None and found.stretches == (Stretch(None, rally["written"]),)


def test_a_serve_of_the_other_side_after_a_pause_is_no_contact():
    """HOME must serve and serves. 11 s later AWAY serves as well, and the score has one point for both."""
    match = small()
    rally = match.rallies[1]
    match.lines.insert(rally["serve"] + 1, line("a05SM-", 1, rally["start"] + 11))
    match.change(rally["point"] + 1, second=rally["start"] + 14)
    found = read(match.data())
    assert (found.rallies[1].start_s, found.rallies[1].server) == (None, None)
    assert found.stretches == (Stretch(rally["start"], rally["start"] + 14),)
    # 10 s are no pause: the rally has its place, and the wrong letter is a contact.
    match.change(rally["serve"] + 1, second=rally["start"] + 10)
    found = read(match.data())
    assert (found.rallies[1].start_s, found.rallies[1].last_contact_s, found.rallies[1].server) == (rally["start"], rally["start"] + 10, HOME)


def test_after_a_doubtful_score_no_side_is_the_one_that_must_serve():
    match = small()
    rally = match.rallies[2]
    match.change(rally["point"], code="ap02:01")
    match.lines.insert(rally["serve"] + 1, line("*05SM-", 1, rally["start"] + 1))
    found = read(match.data())
    assert (found.rallies[2].start_s, found.rallies[2].server, found.rallies[2].winner) == (None, None, None)


def test_a_contact_that_was_typed_before_its_serve_belongs_to_the_rally():
    match = small()
    rally = match.rallies[1]
    match.lines.insert(rally["serve"], line("a05RQ+", 1, rally["start"] + 1))
    found = read(match.data())
    assert found.findings == () and (found.rallies[1].start_s, found.rallies[1].last_contact_s) == (rally["start"], rally["start"] + 1)


def test_a_serve_after_the_last_point_of_a_set_is_a_stretch():
    match = small()
    match.lines.insert(match.rallies[3]["point"] + 1, line("*05SM-", 1, match.rallies[3]["written"] + 10))
    found = read(match.data())
    assert [finding.text for finding in found.findings] == ["a serve without a point at the end of set 1; it is not compared"]
    assert found.stretches == (Stretch(match.rallies[3]["written"] + 10, match.rallies[4]["start"]),)


def test_contacts_after_the_last_point_of_a_set_are_a_stretch():
    match = small()
    last = match.rallies[3]
    match.lines.insert(last["point"] + 1, line("a05RQ+", 1, last["written"] + 12))
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(last["point"] + 1), "contacts without a serve or a point at the end of set 1; they are not compared")]
    assert found.stretches == (Stretch(last["written"], match.rallies[4]["start"]),)


# --- warnings: times ----------------------------------------------------------------------

def test_a_serve_without_a_second_leaves_its_rally_unplaced():
    match = small()
    rally = match.rallies[2]
    match.change(rally["serve"], second="")
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"]), "the serve has no video second, so the rally is not compared")]
    assert (found.rallies[2].start_s, found.rallies[2].winner) == (None, HOME) and len(found.rallies) == 7
    assert found.stretches == (Stretch(match.rallies[1]["written"], rally["written"]),)
    # The next one in a row starts its stretch at the time of the point before it.
    match.change(match.rallies[3]["serve"], second="")
    found = read(match.data())
    assert found.stretches == (Stretch(match.rallies[1]["written"], rally["written"]), Stretch(rally["written"], match.rallies[3]["written"]))


def test_a_file_that_places_no_rally_is_refused_with_the_reason():
    match = Match("HAHH", "HHH")
    for rally in match.rallies:
        match.change(rally["serve"], second="")
    match.lines.insert(match.rallies[0]["serve"], line("a05SM-", 1, 38))
    match.change(match.rallies[0]["serve"] + 1, second=40)
    assert problems(match.data()) == ["holds no rally with a place in the video: every serve has no video second or is in doubt"]


def test_a_clip_with_one_rally_is_no_file_with_one_second():
    match = Match("H")
    found = read(match.data())
    assert [rally.start_s for rally in found.rallies] == [40]


@pytest.mark.parametrize("second", [0, -1, 77])
def test_a_file_with_one_second_for_every_line_holds_no_usable_time(second):
    match = small()
    for index, text in enumerate(match.lines):
        if text.split(";")[12]:
            match.change(index, second=second)
    assert problems(match.data()) == [f"holds no usable video time: each of its 7 serves is at second {second} of the video"]
    # Another problem of the same file keeps its line.
    match.change(match.rallies[1]["serve"], set_number="x")
    assert problems(match.data()) == [f"line {match.number(match.rallies[1]['serve'])}: holds no set number in field 9",
                                      f"holds no usable video time: each of its 6 serves is at second {second} of the video"]


def with_contacts(*contacts, written=112, after=140):
    """HOME serves at second 100 and wins, with a contact line for each of these seconds, and serves again at `after`."""
    match = Match("HH", start=100)
    first, second = match.rallies
    head, tail = match.lines[:first["serve"] + 1], match.lines[second["serve"]:]
    match.lines = [*head, *(line("a05RQ+", 1, contact) for contact in contacts), line("*p01:00", 1, written)]
    start = len(match.lines)
    match.lines += tail
    for index in range(start, len(match.lines)):
        match.change(index, second=int(match.lines[index].split(";")[12]) - second["start"] + after)
    return match


def test_contacts_without_a_second_leave_the_length_of_the_rally_open():
    """The second of the serve or of an earlier contact must not stand in for the last contact."""
    for contacts in (("",), ("", ""), (103, ""), (103, 104, "", "")):
        match = with_contacts(*contacts)
        found = read(match.data())
        assert (found.rallies[0].start_s, found.rallies[0].last_contact_s, found.rallies[0].written_s) == (100, None, 112)
        assert found.stretches == (Stretch(100, 112),)
        [finding] = found.findings
        assert finding.text == "the last contact of 1 rally(s) has no video second, so the file does not tell how long they were played"
        # The line of that last contact, right in front of the point.
        assert match.lines[finding.line - match.number(0)].startswith("a05RQ+") and match.lines[finding.line - match.number(0) + 1].startswith("*p01")
    # Without a second for the point nothing ends the doubt before the next serve.
    assert read(with_contacts("", written="").data()).stretches == (Stretch(100, 140),)
    # A contact in the middle that has none leaves nothing open.
    found = read(with_contacts(103, "", 105).data())
    assert (found.rallies[0].last_contact_s, found.findings, found.stretches) == (105, (), ())


def test_contacts_without_a_second_are_one_warning_for_the_file():
    match = full_match()
    long = [rally for rally in match.rallies if rally["point"] - rally["serve"] > 2]
    for rally in match.rallies:
        for index in range(rally["serve"] + 1, rally["point"]):
            match.change(index, second="")
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [
        f"the last contact of {len(long)} rally(s) has no video second, so the file does not tell how long they were played"]
    assert found.findings[0].line == match.number(long[0]["point"] - 2)
    assert sum(entry.last_contact_s is None for entry in found.rallies) == len(long) == len(found.stretches)
    # A serve without any contact was over at once, and that is known.
    assert all(entry.last_contact_s == made["start"] for entry, made in zip(found.rallies, match.rallies) if made not in long)
    assert found.stretches == tuple(Stretch(rally["start"], rally["written"]) for rally in long)


@pytest.mark.parametrize("contacts, written, last, said", [
    # Two seconds are the slack of the typing, three are not.
    ((98, 101), 112, 101, None), ((97, 101), 112, 101, "outside its rally"), ((101, 114), 112, 112, None), ((101, 115), 112, None, "outside its rally"),
    ((105, 103), 112, 103, None), ((105, 102), 112, 102, "the times run backwards"),
    # Play does not end before the serve or after the point, whatever the last contact says.
    ((99,), 112, 100, None), ((97,), 112, None, "outside its rally"), ((105, 113), 112, 112, None),
    # No two contacts of a rally are more than half a minute apart: the clock of the video jumped.
    ((105, 135), 140, 135, None), ((105, 136, 137), 140, None, "31 s after the line before it"), ((131,), 140, None, "31 s after the line before it"),
])
def test_what_the_last_contact_proves(contacts, written, last, said):
    found = read(with_contacts(*contacts, written=written, after=200).data())
    assert (found.rallies[0].start_s, found.rallies[0].last_contact_s, found.rallies[0].written_s) == (100, last, written)
    assert len(found.findings) == bool(said) and all(said in finding.text for finding in found.findings)
    assert found.stretches == (() if last is not None else (Stretch(100, written),))


def test_a_jump_of_the_clock_inside_a_rally_is_named():
    match = full_match()
    number, rally = next((index, rally) for index, rally in enumerate(match.rallies) if index > 60 and rally["point"] - rally["serve"] > 6)
    for index in range(rally["serve"] + 3, len(match.lines)):
        text = match.lines[index].split(";")[12]
        if text:
            match.change(index, second=int(text) + 600)
    found = read(match.data())
    [finding] = found.findings
    assert finding.line == match.number(rally["serve"] + 3) and "s after the line before it" in finding.text
    assert (found.rallies[number].start_s, found.rallies[number].last_contact_s) == (rally["start"], None)
    assert found.stretches == (Stretch(rally["start"], rally["written"] + 600),) and len(found.rallies) == 206


def test_equal_seconds_are_no_contradiction():
    """A point in the second of its own serve, and a point in the second of the next serve."""
    match = small()
    rally, after = match.rallies[1], match.rallies[2]
    match.change(rally["point"], second=rally["start"])
    found = read(match.data())
    assert found.findings == () and found.rallies[1].written_s == rally["start"]
    match.change(rally["point"], second=after["start"])
    found = read(match.data())
    assert found.findings == () and found.rallies[1].written_s == after["start"]
    # A contact in the second of the next serve is one: two rallies would be played at once.
    match = small()
    match.lines.insert(rally["point"], line("a05AQ+", 1, after["start"]))
    match.change(rally["point"] + 1, second="")
    found = read(match.data())
    assert "the time of that contact is not used" in found.findings[0].text and found.rallies[1].last_contact_s is None


def test_a_stretch_starts_at_the_last_time_that_is_known():
    """After a rally without a point time it is the last contact, and after a point time that lies behind the
    next serve it is what the rally of that serve tells."""
    match = small()
    rally, after = match.rallies[3], match.rallies[4]
    match.change(rally["point"], second="")
    match.lines.insert(rally["point"] + 1, line("a05RQ+", 1, ""))
    assert read(match.data()).stretches == (Stretch(rally["last"], after["start"]),)
    match = small()
    early, last = match.rallies[2], match.rallies[3]
    match.change(early["point"], second=last["written"] + 15)
    match.lines.insert(last["point"] + 1, line("a05RQ+", 1, ""))
    found = read(match.data())
    assert found.rallies[2].written_s is None and found.stretches == (Stretch(last["written"], match.rallies[4]["start"]),)


def test_no_stretch_is_empty_or_runs_backwards():
    match = small()
    rally = match.rallies[2]
    # The line of a serve that was replayed carries a second after the one that counts.
    match.lines.insert(rally["serve"], line("a05SM-", 1, rally["start"] + 1))
    assert read(match.data()).stretches == ()
    match.change(rally["serve"], second=rally["start"])
    assert read(match.data()).stretches == ()


def test_a_wild_point_time_does_not_stretch_the_doubt_over_the_next_rally():
    match = small()
    rally, after = match.rallies[2], match.rallies[3]
    match.change(rally["serve"], second="")
    match.change(rally["point"], second=after["start"] + 600)
    found = read(match.data())
    assert found.rallies[2].written_s is None and found.stretches == (Stretch(match.rallies[1]["written"], after["start"]),)
    # A time before everything that is known does not end the doubt at all.
    match.change(rally["point"], second=0)
    assert read(match.data()).stretches == (Stretch(match.rallies[1]["written"], after["start"]),)
    # Two such rallies in a row, each with a later time.
    match.change(rally["point"], second=700)
    match.change(after["serve"], second="")
    match.change(after["point"], second=900)
    assert read(match.data()).stretches == (Stretch(match.rallies[1]["written"], match.rallies[4]["start"]),)


def test_a_wild_contact_time_is_not_used():
    match = full_match()
    rally = next(rally for rally in match.rallies if rally["point"] - rally["serve"] > 5)
    index = rally["serve"] + 1
    for second in (rally["start"] - 30, rally["written"] + 30):
        match.change(index, second=second)
        assert texts(match) == [(match.number(index), f"the contact is at second {second}, outside its rally; its time is not used")]
    assert read(match.data()).rallies == read(full_match().data()).rallies


def test_a_contact_that_was_added_later_does_not_make_the_play_longer():
    match = small()
    rally = match.rallies[0]
    match.lines[rally["serve"] + 1:rally["point"]] = [line("a03RQ+", 1, rally["start"] + 9), line("a04EQ+", 1, rally["start"] + 2),
                                                      line("a05AQ+", 1, rally["start"] + 1)]
    match.change(match.lines.index(next(text for text in match.lines if text.startswith("*p01"))), second=rally["start"] + 12)
    found = read(match.data())
    # One second back is nothing: the lines of one touch are typed in any order.
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["serve"] + 2), f"the contact is at second {rally['start'] + 2}, after one at second {rally['start'] + 9}: the times "
                                           "run backwards")]
    assert found.rallies[0].last_contact_s == rally["start"] + 1


def test_a_point_time_that_can_not_be_right_is_not_used():
    match = small()
    rally, after = match.rallies[1], match.rallies[2]
    match.change(rally["point"], second=rally["start"] - 1)
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(rally["point"]), f"the point is at second {rally['start'] - 1}, before second {rally['start']} of its serve; its time is "
                                       "not used")]
    assert (found.rallies[1].written_s, found.rallies[1].last_contact_s) == (None, rally["last"])
    match.change(rally["point"], second=after["start"] + 1)
    found = read(match.data())
    assert [tuple(finding) for finding in found.findings] == [
        (match.number(after["serve"]), f"the serve is at second {after['start']}, before second {after['start'] + 1} of the point ahead of it; "
                                       "the time of that point is not used")]
    assert found.rallies[1].written_s is None


@pytest.mark.parametrize("ahead, reason", [
    (1, "the serve is at second 105, and a contact ahead of it at second 106; the time of that contact is not used"),
    (40, "the contact is at second 145, 69 s after the line before it: the clock of the video jumped, lines are missing, or this time is wrong; "
         "how long the rally was played is not known")])
def test_a_contact_time_after_the_next_serve_is_not_used(ahead, reason):
    match = small()
    rally, after = match.rallies[1], match.rallies[2]
    match.lines.insert(rally["point"], line("a05AQ+", 1, after["start"] + ahead))
    match.change(rally["point"] + 1, second="")
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [reason]
    # The time of the last contact is not known then, and no other time stands in for it.
    assert (found.rallies[1].last_contact_s, found.rallies[1].written_s) == (None, None)
    assert found.stretches == (Stretch(rally["start"], after["start"]),)


# --- other codes --------------------------------------------------------------------------

def test_unknown_players_are_contacts_and_other_codes_are_no_play():
    match = small()
    rally = match.rallies[0]
    match.lines[rally["serve"]:rally["point"]] = [
        line("*$$SM-", 1, rally["start"]), line("a~~RQ+", 1, rally["start"] + 1), line("*~3AQ#", 1, rally["start"] + 2),
        line("a$$&H=", 1, rally["start"] + 3), line("aT", 1, rally["start"] + 3), line("*c05:06", 1, rally["start"] + 3), line("*P05", 1, rally["start"] + 3)]
    match.change(rally["serve"] + 7, second=rally["start"] + 5)
    found = read(match.data())
    assert found.findings == () and (found.rallies[0].start_s, found.rallies[0].last_contact_s) == (rally["start"], rally["start"] + 2)


def test_unknown_codes_are_counted_once_and_never_shown():
    match = small()
    match.lines[8:8] = [line("KUMSAL", 1, 41), line("*?", 1, 41)]
    assert texts(match) == [(match.number(8), "a code that this reader does not know; 2 such line(s) were ignored")]


def test_only_lines_with_a_path_count_as_cameras():
    data = small().data()
    assert read(data).camera_lines == 1
    section = b"[3VIDEO]\r\n\r\nCamera\r\nCamera0=C:\\a.mp4\r\nCamera1=C:\\b.mp4\r\n[3SCOUT]"
    start, end = data.index(b"[3VIDEO]"), data.index(b"[3SCOUT]") + len(b"[3SCOUT]")
    assert read(data[:start] + section + data[end:]).camera_lines == 2


def test_blank_lines_and_the_marks_at_the_end_of_old_files_are_nothing():
    match = small()
    match.lines[6:6] = ["", "   "]
    assert read(match.data() + b"\x00\r\n\x1a").rallies[0].winner == HOME
    assert texts(match) == []
