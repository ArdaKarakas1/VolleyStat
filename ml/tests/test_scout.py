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


def test_a_contact_time_after_the_next_serve_is_not_used():
    match = small()
    rally, after = match.rallies[1], match.rallies[2]
    match.lines.insert(rally["point"], line("a05AQ+", 1, after["start"] + 40))
    match.change(rally["point"] + 1, second="")
    found = read(match.data())
    assert [finding.text for finding in found.findings] == [
        f"the serve is at second {after['start']}, and a contact ahead of it at second {after['start'] + 40}; the time of that contact is not used"]
    assert (found.rallies[1].last_contact_s, found.rallies[1].written_s) == (rally["start"], None)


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


def test_blank_lines_and_the_marks_at_the_end_of_old_files_are_nothing():
    match = small()
    match.lines[6:6] = ["", "   "]
    assert read(match.data() + b"\x00\r\n\x1a").rallies[0].winner == HOME
    assert texts(match) == []
