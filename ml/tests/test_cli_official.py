"""Tests of `python -m volleystat_ml check-result`. Every score and every rally here is made up,
so these tests prove the plumbing and say nothing about any analyzer."""
import hashlib
import json
import os

import pytest

from test_cli import assert_unusable, run, write_json
from test_official import AGREES, BORDER, FIVE_SETS, OTHER_PLAY, PENALTY, REPLAYED, SMALL, result, sequence

LETTER = {"H": "HOME", "A": "AWAY"}


def official_file(tmp_path, *scores, name="official.json", **options):
    return write_json(tmp_path / name, result(*scores, **options))


def small_file(tmp_path, **options):
    """HOME wins 3-1 (AHHH) and 3-0 (HHH); set n lasts from n * 1,000,000 ms for 900,000 ms."""
    return official_file(tmp_path, (3, 1), (3, 0), rules=SMALL, **{"points": True, "intervals": True, **options})


def spans(count, start):
    return [(start + index * 9_000, start + index * 9_000 + 6_000) for index in range(count)]


def segment_document(*groups, **extra):
    """What 'segment' writes, with `groups` of (number of rallies, start of the first one)."""
    return {"analyzer": {"id": "motion-baseline", "version": "0.2", "kind": "BASELINE"}, "mock": False, "videoId": "V1",
            "durationMs": 7_000_000, "status": "OK",
            "rallies": [{"startMs": start, "endMs": end, "proposedWinner": "UNKNOWN", "confidence": None,
                         "uncertaintyReasons": ["NO_WINNER_MODEL"]} for group in groups for start, end in spans(*group)], **extra}


def listed(letters, start, **change):
    """Rallies of the server's list whose winners a person chose. "?" is a rally that nobody answered."""
    return [{"id": f"r{begin}", "sequence": 1, "startMs": begin, "endMs": end, "origin": "ANALYZER",
             "status": "PROPOSED" if letter == "?" else "VERIFIED", "proposedWinner": "UNKNOWN", "confidence": None,
             "winner": LETTER.get(letter), "terminalAction": None, "scorer": None, "uncertaintyReasons": ["NO_WINNER_MODEL"],
             "scoreAfter": None, **change} for letter, (begin, end) in zip(letters, spans(len(letters), start))]


def server_list(rallies, version=4, **extra):
    """The answer of GET /v1/analyses/{jobId}/rallies (docs/API_V1.md, section 4)."""
    return {"rallies": rallies, "rallyListVersion": version, "listConfirmed": False, "videoDurationMs": 7_000_000,
            "matches": [], "rules": {"setsToWin": 3, "setTarget": 25, "decidingSetTarget": 15, "winBy": 2, "decidingSetNumber": 5}, **extra}


def check(capsys, official, pred, *options):
    return run(capsys, "check-result", "--result", official, "--pred", pred, *options)


def as_json(capsys, official, pred, code=0):
    found, out, err = check(capsys, official, pred, "--json")
    assert (found, err) == (code, "")
    return json.loads(out)


# --- the output of segment ---------------------------------------------------------------

def test_a_five_set_match_is_compared_set_by_set(tmp_path, capsys):
    official = official_file(tmp_path, *FIVE_SETS, points=True, intervals=True)
    counts = [home + away for home, away in FIVE_SETS]
    pred = write_json(tmp_path / "pred.json", segment_document(
        *((count, number * 1_000_000) for number, count in enumerate(counts, start=1)), (4, 100_000)))
    code, out, err = check(capsys, official, pred)
    assert (code, err) == (1, "")
    lines = out.splitlines()
    assert lines[:6] == [
        "Check against the official result, video V1",
        "official result: 3-2 in sets (25-20, 23-25, 32-30, 19-25, 15-13), HOME first, read on 2026-11-20 at https://example.org/match/1",
        "rules: 3 set(s) win the match; a set ends at 25, set 5 at 15, with a lead of 2",
        "rallies: proposed by the analyzer motion-baseline 0.2, status OK",
        "rallies counted: 231",
        "winners: 0 from a person, 0 from the analyzer, 231 unknown",
    ]
    assert "set 3, 32-30: official points 62, rallies 62, difference 0" in lines
    assert "set 5, 15-13: official points 28, rallies 28, difference 0" in lines
    assert "rallies outside every set: 4" in lines
    assert "whole match: official points 227, rallies 231, difference +4" in lines
    assert f"  at least 4 rallies are {REPLAYED}, or show {OTHER_PLAY}" in lines
    assert lines[lines.index("rallies outside every set: 4") + 1] == (
        f"  the official result does not describe them; one that lies near a set can still belong to it {BORDER}")
    assert "closest" not in out
    assert "  winners per side: not compared, 45 of 45 rallies have no winner" in lines
    assert "  order: not compared, 45 of 45 rallies have no winner" in lines
    assert "result: 1 of the 6 comparisons that could be made differ: whole match count" in lines
    assert "never compared: winners per side, order" in lines
    assert lines[-1].startswith("No agreement here proves that a rally starts and ends in the right place.")
    # Counts only: no ratio and no percentage at any sample size.
    assert "%" not in out and "0." not in out.replace("motion-baseline 0.2", "")


def test_a_serving_side_is_read_from_both_kinds_of_rally_list(tmp_path, capsys):
    """This command does not compare who serves. A value that no component writes is refused all the same."""
    official = small_file(tmp_path)
    proposed = segment_document((4, 1_000_000), (3, 2_000_000))
    answered = server_list(listed("AHHH", 1_000_000) + listed("HHH", 2_000_000))
    for document in (proposed, answered):
        for side in ("HOME", "AWAY", "UNKNOWN", None):
            document["rallies"][1]["servingSide"] = side
            assert check(capsys, official, write_json(tmp_path / "pred.json", document))[0] == 0
        document["rallies"][1]["servingSide"] = "home"
        assert_unusable(check(capsys, official, write_json(tmp_path / "pred.json", document)),
                        "rallies[1]: servingSide must be HOME, AWAY, UNKNOWN or null, found 'home'")


def test_equal_counts_leave_with_code_0_and_say_what_they_do_not_prove(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), (3, 2_000_000)))
    code, out, _ = check(capsys, small_file(tmp_path), pred)
    assert code == 0
    assert out.count("  the count agrees; a missed and an extra rally can still cancel each other, and the boundaries were not checked\n") == 3
    assert "result: no difference in the 3 comparison(s) that could be made\n" in out
    assert "a person" not in out.replace("0 from a person", "")


def test_a_long_tail_after_set_point_is_named_and_proves_no_missed_rally(tmp_path, capsys):
    # Three moving stretches and three rallies. The last ball was noted at 32 s, but the motion goes on until 36.1 s.
    document = result((3, 0), rules={"setsToWin": 1, "setTarget": 3, "decidingSetTarget": 3})
    document["sets"][0].update(startMs=4_000, endMs=32_000)
    official = write_json(tmp_path / "official.json", document)
    proposed = segment_document(durationMs=40_000)
    proposed["rallies"] = [{"startMs": start, "endMs": end, "proposedWinner": "UNKNOWN"}
                           for start, end in ((3_900, 10_100), (15_900, 24_100), (29_900, 36_100))]
    pred = write_json(tmp_path / "pred.json", proposed)
    code, out, _ = check(capsys, official, pred)
    assert code == 1
    assert ("set 1, 3-0: official points 3, rallies 2, difference -1\n"
            f"  at least 1 rally was missed, merged or counted outside this set {BORDER}, {PENALTY}\n") in out
    assert ("  the closest rally outside the sets runs from 29900 to 36100 ms; its middle lies 1000 ms after the end of this set\n"
            "rallies outside every set: 1\n  the official result does not describe them; ") in out
    assert f"whole match: official points 3, rallies 3, difference 0\n  {AGREES}; the counts of the single sets differ\n" in out
    assert "extra" not in out.replace(AGREES, "") and out.count("at least") == 1
    written = as_json(capsys, official, pred, code=1)
    assert written["sets"][0]["closestRallyOutside"] == {
        "startMs": 29_900, "endMs": 36_100, "middleBeforeSet": False, "distanceMs": 1_000}
    assert written["ralliesOutsideSetsMeaning"].startswith("the official result does not describe them; ")
    # The first rally can lie outside in the same way.
    document["sets"][0].update(startMs=8_000, endMs=36_100)
    assert "from 3900 to 10100 ms; its middle lies 1000 ms before the start of this set\n" in check(
        capsys, write_json(tmp_path / "late_start.json", document), pred)[1]


def test_one_rally_too_many_is_a_difference_of_the_side_that_won_it(tmp_path, capsys):
    document = segment_document((5, 1_000_000), (3, 2_000_000))
    for rally, letter in zip(document["rallies"], "AHHHAHHH"):
        rally["proposedWinner"] = LETTER[letter]
    pred = write_json(tmp_path / "pred.json", document)
    code, out, _ = check(capsys, small_file(tmp_path), pred)
    assert code == 1
    assert ("  winners per side: HOME 3, AWAY 2; official HOME 3, AWAY 1\n"
            "  order: not compared, 4 points and 5 rallies: sequences of different length are not aligned\n") in out
    first = as_json(capsys, small_file(tmp_path), pred, code=1)["sets"][0]
    assert first["winners"] == {"home": 3, "away": 2, "agrees": False}
    assert (first["order"], first["orderNotCompared"]) == (None, "4 points and 5 rallies: sequences of different length are not aligned")


def test_without_intervals_the_text_says_that_sets_can_cancel(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document((7, 1_000_000)))
    code, out, _ = check(capsys, small_file(tmp_path, intervals=False), pred)
    assert code == 0
    assert "single sets: not compared, the sets are compared only when each has an interval, and there is none for set(s) 1, 2\n" in out
    assert "; without the sets, errors in different sets can cancel each other too\n" in out
    assert "set 1, " not in out and "outside" not in out


def test_an_analyzer_that_found_nothing_is_compared_as_an_empty_list(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document(status="NO_SEPARATION"))
    code, out, _ = check(capsys, small_file(tmp_path), pred)
    assert code == 1
    assert "motion-baseline 0.2, status NO_SEPARATION\n" in out
    assert "whole match: official points 7, rallies 0, difference -7\n" in out
    assert "  winners per side: not compared, there is no rally\n" in out


def test_winners_that_the_analyzer_proposed_are_compared(tmp_path, capsys):
    document = segment_document((4, 1_000_000), (3, 2_000_000))
    for rally, letter in zip(document["rallies"], "AHHHHHA"):
        rally["proposedWinner"] = LETTER[letter]
    del document["analyzer"], document["status"]
    code, out, _ = check(capsys, small_file(tmp_path), write_json(tmp_path / "pred.json", document))
    assert code == 1
    assert "rallies: proposed by the analyzer (not named)\n" in out
    assert "winners: 0 from a person, 7 from the analyzer, 0 unknown\n" in out
    assert "  winners per side: HOME 3, AWAY 1; the same as the official points\n  order: 4/4 winners are the official ones (4/4 from the analyzer)\n" in out
    assert "  winners per side: HOME 2, AWAY 1; official HOME 3, AWAY 0\n  order: 2/3 winners are the official ones (2/3 from the analyzer)\n" in out
    assert "    first difference at point 3: officially HOME, but AWAY in the rally from 2018000 to 2024000 ms\n" in out
    assert "never compared" not in out


def test_the_output_of_segment_on_a_synthetic_clip_is_checked_end_to_end(clips, tmp_path, capsys):
    pred = tmp_path / "pred.json"
    assert run(capsys, "segment", clips.moving_box, "--video-id", "V1", "--out", pred, "--quiet")[0] == 0
    # The clip holds three moving stretches. A match of one set that ends at 3 has three points.
    one_set = {"setsToWin": 1, "setTarget": 3, "decidingSetTarget": 3}
    document = result((3, 0), points=True, rules=one_set)
    document["sets"][0].update(startMs=4_000, endMs=36_000)
    code, out, _ = check(capsys, write_json(tmp_path / "three.json", document), pred)
    assert code == 0
    assert "set 1, 3-0: official points 3, rallies 3, difference 0\n" in out and "rallies outside every set: 0\n" in out
    # A fourth point has no rally in the clip.
    document["sets"][0].update(away=1, points="AHHH")
    code, out, _ = check(capsys, write_json(tmp_path / "four.json", document), pred)
    assert code == 1
    assert "set 1, 3-1: official points 4, rallies 3, difference -1\n  at least 1 rally was missed or merged" in out
    # An interval that ends after the clip was noted on another timeline.
    document["sets"][0]["endMs"] = 40_001
    assert_unusable(check(capsys, write_json(tmp_path / "late.json", document), pred),
                    "late.json: $.sets[0]: endMs (40001) is after the end of the video (40000 ms)")


# --- the rally list of the server --------------------------------------------------------

def test_a_reviewed_list_leaves_rejected_rallies_out_and_names_who_said_what(tmp_path, capsys):
    rallies = (listed("AH", 1_000_000) + listed("??", 1_100_000, proposedWinner="HOME")
               + listed("H", 2_000_000, origin="USER") + listed("HH", 2_100_000)
               # Rejected: neither its proposal nor its place counts.
               + listed("?", 2_200_000, status="REJECTED", proposedWinner="AWAY"))
    rallies[3]["status"] = "UNRESOLVED"
    pred = write_json(tmp_path / "list.json", server_list(rallies))
    code, out, err = check(capsys, small_file(tmp_path), pred)
    assert (code, err) == (0, "")
    assert ("rallies: rally list of the server, version 4\n"
            "  the list names no video, so this command can not tell whether it belongs to this match\n"
            "rallies counted: 7 of the 8 in the list; 1 rejected by a person and left out, 1 made by a person\n"
            "  a person worked on this list, and it does not say which rallies were moved or merged: "
            "its counts describe the list, not the analyzer alone\n"
            "winners: 5 from a person, 2 from the analyzer, 0 unknown\n"
            "  where the winners of a person agree, that says nothing about the analyzer\n") in out
    assert "set 2, 3-0: official points 3, rallies 3, difference 0\n" in out
    assert "  order: 4/4 winners are the official ones (2/2 from a person, 2/2 from the analyzer)\n" in out


def test_a_persons_winner_wins_over_the_proposal(tmp_path, capsys):
    rallies = listed("AHHH", 1_000_000, proposedWinner="AWAY") + listed("HHH", 2_000_000, proposedWinner="AWAY")
    document = as_json(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", server_list(rallies)))
    assert document["prediction"]["winners"] == {"fromPerson": 7, "fromAnalyzer": 0, "unknown": 0}
    assert document["wholeMatch"]["order"]["fromPerson"] == {"agree": 7, "compared": 7}
    assert document["wholeMatch"]["order"]["fromAnalyzer"] is None


def test_an_untouched_list_is_not_said_to_carry_a_persons_work(tmp_path, capsys):
    pred = write_json(tmp_path / "list.json", server_list(listed("????", 1_000_000) + listed("???", 2_000_000), version=0))
    code, out, _ = check(capsys, small_file(tmp_path), pred)
    assert code == 0 and "worked on this list" not in out and "winners of a person" not in out
    assert "winners: 0 from a person, 0 from the analyzer, 7 unknown\n" in out
    assert "moved" not in out
    assert as_json(capsys, small_file(tmp_path), pred)["prediction"]["personWorkedOnList"] is False


def test_a_list_whose_version_moved_on_without_a_trace_may_only_have_a_new_rule(tmp_path, capsys):
    # A moved rally leaves no other trace than the version, and so does a new rule for the match, which touches no rally.
    pred = write_json(tmp_path / "list.json", server_list(listed("????", 1_000_000) + listed("???", 2_000_000), version=1))
    code, out, _ = check(capsys, small_file(tmp_path), pred)
    assert code == 0 and "a person worked on this list" not in out
    assert ("  the version of this list moved on after the analysis, and the list does not say why: a person may have moved or "
            "merged rallies, taken an answer back, or changed only the rule of the match\n") in out
    assert as_json(capsys, small_file(tmp_path), pred)["prediction"]["personWorkedOnList"] is None


@pytest.mark.parametrize("change", [
    {"status": "REJECTED"}, {"status": "UNRESOLVED"}, {"status": "VERIFIED", "winner": "HOME"}, {"origin": "USER"},
    {"status": "REJECTED", "origin": "USER"}])
@pytest.mark.parametrize("version", [0, 3])
def test_every_trace_of_a_person_shows_that_a_person_worked_on_the_list(tmp_path, capsys, change, version):
    rallies = listed("????", 1_000_000) + listed("???", 2_000_000) + listed("?", 2_500_000, **change)
    pred = write_json(tmp_path / "list.json", server_list(rallies, version=version))
    prediction = as_json(capsys, small_file(tmp_path), pred, code=0 if change.get("status") == "REJECTED" else 1)["prediction"]
    assert prediction["personWorkedOnList"] is True
    assert "  a person worked on this list, and it does not say which" in check(capsys, small_file(tmp_path), pred)[1]
    # A rally that a person made and rejected again is left out and is not counted a second time as made.
    rejected = change.get("status") == "REJECTED"
    assert (prediction["rejectedByPerson"], prediction["madeByPerson"]) == (int(rejected), int("origin" in change and not rejected))


def test_an_empty_list_is_no_finding_because_the_analysis_did_not_run_to_its_end(tmp_path, capsys):
    # The answer for a job that is queued, was cancelled or has failed. A run that finds no rally fails as well.
    pred = write_json(tmp_path / "list.json", server_list([], version=0))
    assert_unusable(check(capsys, small_file(tmp_path), pred),
                    "list.json: the rally list is empty, so the analysis has not finished, has failed or was cancelled; "
                    "GET /v1/analyses/{jobId} tells which")
    # A person who rejected every rally left a list that can be compared.
    rejected = write_json(tmp_path / "rejected.json", server_list(listed("??", 1_000_000, status="REJECTED")))
    code, out, _ = check(capsys, small_file(tmp_path), rejected)
    assert code == 1 and "rallies counted: 0 of the 2 in the list; 2 rejected by a person" in out


def test_rallies_that_share_time_are_refused_in_both_formats(tmp_path, capsys):
    # The first rally is listed twice and fills the place of a missed one.
    document = segment_document((4, 1_000_000), (3, 2_000_000))
    document["rallies"][2] = dict(document["rallies"][0])
    message = "rallies[2]: startMs (1000000) is before endMs (1006000) of rallies[0]; rallies must not overlap"
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "pred.json", document)), f"pred.json: {message}")
    rallies = listed("AHHH", 1_000_000) + listed("HHH", 2_000_000)
    rallies[3].update(startMs=1_009_000, endMs=1_015_000)
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", server_list(rallies))),
                    "list.json: rallies[3]: startMs (1009000) is before endMs (1015000) of rallies[1]")
    # A rejected rally does not count, and rallies may touch. The places in the message are those of the file.
    rallies[1].update(status="REJECTED", winner=None)
    rallies[2]["startMs"] = rallies[3]["endMs"]
    assert check(capsys, small_file(tmp_path), write_json(tmp_path / "touch.json", server_list(rallies)))[0] == 1
    rallies[2]["startMs"] -= 1
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "share.json", server_list(rallies))),
                    "rallies[2]: startMs (1014999) is before endMs (1015000) of rallies[3]")


def test_an_interval_after_the_end_of_the_listed_video_is_refused(tmp_path, capsys):
    pred = write_json(tmp_path / "list.json", server_list(listed("AHHH", 1_000_000), videoDurationMs=2_899_999))
    assert_unusable(check(capsys, small_file(tmp_path), pred), "$.sets[1]: endMs (2900000) is after the end of the video (2899999 ms)")


def test_a_list_that_names_its_video_must_name_this_one(tmp_path, capsys):
    rallies = listed("AHHH", 1_000_000) + listed("HHH", 2_000_000)
    right = write_json(tmp_path / "right.json", server_list(rallies, videoId="V1"))
    code, out, _ = check(capsys, small_file(tmp_path), right)
    assert code == 0 and "names no video" not in out
    assert as_json(capsys, small_file(tmp_path), right)["videoIdCompared"] is True
    wrong = write_json(tmp_path / "wrong.json", server_list(rallies, videoId="V2"))
    assert_unusable(check(capsys, small_file(tmp_path), wrong), "is about video 'V2'", "describes video 'V1'")


@pytest.mark.parametrize("change, message", [
    ({"status": "DONE"}, "status must be PROPOSED or VERIFIED or UNRESOLVED or REJECTED, found 'DONE'"),
    ({"status": ["VERIFIED"]}, "status must be PROPOSED or VERIFIED or UNRESOLVED or REJECTED, found ['VERIFIED']"),
    ({"winner": "UNKNOWN"}, "winner must be HOME or AWAY or null, found 'UNKNOWN'"),
    ({"proposedWinner": None}, "proposedWinner must be HOME or AWAY or UNKNOWN, found None"),
    ({"origin": "PHONE"}, "origin must be ANALYZER or USER, found 'PHONE'"),
    ({"winner": None}, "a rally has a winner exactly when its status is VERIFIED, found VERIFIED and null"),
    ({"status": "UNRESOLVED"}, "a rally has a winner exactly when its status is VERIFIED, found UNRESOLVED and HOME"),
    ({"startMs": 1.5}, "startMs and endMs must be whole milliseconds"),
    ({"endMs": True}, "startMs and endMs must be whole milliseconds"),
    ({"uncertaintyReasons": ["MOCK_DATA"]}, "carries MOCK_DATA, so the list comes from a mock analyzer"),
])
def test_a_list_with_a_rally_that_can_not_be_read_is_refused(tmp_path, capsys, change, message):
    rallies = listed("AHHH", 1_000_000)
    rallies[2].update(change)
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", server_list(rallies))),
                    "list.json: rallies[2]", message)


@pytest.mark.parametrize("key", ["status", "origin", "proposedWinner", "winner"])
def test_a_list_whose_rally_lacks_a_key_is_refused(tmp_path, capsys, key):
    rallies = listed("AHHH", 1_000_000)
    del rallies[0][key]
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", server_list(rallies))),
                    f"rallies[0]: {key} must be ", "found no such key")


def test_one_of_the_two_list_keys_is_enough_to_recognise_the_servers_answer(tmp_path, capsys):
    rallies = listed("AHHH", 1_000_000) + listed("HHH", 2_000_000)
    document = server_list(rallies)
    del document["listConfirmed"]
    assert check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", document))[0] == 0
    for key in ("rallyListVersion", "listConfirmed"):
        # Without its rallies only the keys of the list tell the two formats apart.
        part = write_json(tmp_path / f"{key}.json", {"videoId": "V1", "rallies": None, key: 0})
        assert_unusable(check(capsys, small_file(tmp_path), part), "save the whole answer of GET /v1/analyses/{jobId}/rallies")


def test_a_part_of_the_answer_and_an_impossible_interval_are_refused(tmp_path, capsys):
    rallies = listed("AHHH", 1_000_000)
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "part.json", {"rallies": rallies})),
                    "save the whole answer of GET /v1/analyses/{jobId}/rallies")
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "text.json", server_list(["r1"]))),
                    "rallies[0]: expected an object")
    rallies[1]["endMs"] = rallies[1]["startMs"]
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "empty.json", server_list(rallies))),
                    "does not satisfy 0 <= start < end")


# --- input that can not be used ----------------------------------------------------------

def test_each_problem_of_the_result_file_is_one_line_with_the_file_name(tmp_path, capsys):
    document = result((25, 24), (25, 20), (25, 20), points=True)
    document["sets"][1]["points"] = "H" * 25 + "A" * 19
    document["source"]["url"] = "somewhere"
    official = write_json(tmp_path / "official.json", document)
    code, out, err = check(capsys, official, write_json(tmp_path / "pred.json", segment_document()))
    assert (code, out) == (2, "")
    lines = err.splitlines()
    assert len(lines) == 3 and lines[0].startswith(f"error: {official}: $.source.url: ")
    assert lines[1].startswith(f"{official}: $.sets[0]: 25-24 is not a final score")
    assert lines[2] == f"{official}: $.sets[1].points: holds 25 H and 19 A, but the set ended 25-20"


def test_a_sequence_with_a_wrong_count_stops_the_command(tmp_path, capsys):
    document = result((25, 20), (25, 20), (25, 20), points=True)
    document["sets"][2]["points"] = sequence(25, 21)
    assert_unusable(check(capsys, write_json(tmp_path / "official.json", document),
                          write_json(tmp_path / "pred.json", segment_document())),
                    "$.sets[2].points: holds 25 H and 21 A, but the set ended 25-20")


def test_the_two_files_must_name_the_same_video(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document(videoId="V2"))
    assert_unusable(check(capsys, small_file(tmp_path), pred), "is about video 'V2'", "describes video 'V1'")


@pytest.mark.parametrize("change, message", [
    ({"mock": True}, "is the output of a mock analyzer"), ({"durationMs": "long"}, "durationMs must be whole milliseconds, found 'long'"),
    ({"durationMs": 0}, "durationMs must be whole milliseconds, found 0"), ({"rallies": None}, "expected an object with videoId and rallies[]"),
])
def test_an_analyzer_output_that_can_not_be_read_is_refused(tmp_path, capsys, change, message):
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "pred.json", segment_document(**change))), message)


@pytest.mark.parametrize("text", ["\ud800", "V1\nresult: no difference", "V1\x1b[2K"])
@pytest.mark.parametrize("name, change", [
    ("videoId", lambda text: {"videoId": text}), ("status", lambda text: {"status": text}),
    ("the id of the analyzer", lambda text: {"analyzer": {"id": text, "version": "1"}}),
    ("the version of the analyzer", lambda text: {"analyzer": {"id": "a", "version": text}}),
])
def test_text_that_would_forge_a_line_or_can_not_be_printed_is_refused(tmp_path, capsys, name, change, text):
    pred = write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), (3, 2_000_000), **change(text)))
    assert_unusable(check(capsys, small_file(tmp_path), pred), f"{name} must be text of printable characters, found {text!r}")


def test_a_list_that_names_its_video_with_unprintable_text_and_a_status_that_is_no_text_are_refused(tmp_path, capsys):
    listing = server_list(listed("AHHH", 1_000_000), videoId="V1\n")
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", listing)),
                    r"videoId must be text of printable characters, found 'V1\n'")
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), status=5))),
                    "status must be text of printable characters, found 5")


def test_a_key_that_is_written_twice_is_refused_in_both_files(tmp_path, capsys):
    # json.loads would keep the last value and drop the first one without a word.
    pred = write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), (3, 2_000_000)))
    official = small_file(tmp_path)
    twice = tmp_path / "twice.json"
    twice.write_text(official.read_text(encoding="utf-8").replace('"away": 1', '"away": 1, "home": 3', 1), encoding="utf-8")
    assert_unusable(check(capsys, twice, pred), "twice.json: not usable JSON: the key 'home' is written more than once in one object")
    twice.write_text(pred.read_text(encoding="utf-8")[:-1] + ', "rallies": []}', encoding="utf-8")
    assert_unusable(check(capsys, official, twice), "twice.json: not usable JSON: the key 'rallies' is written more than once")
    # The name of the key is escaped, so it can not break the line.
    twice.write_text(r'{"a\nb": 1, "a\nb": 2}', encoding="utf-8")
    assert_unusable(check(capsys, twice, pred), r"the key 'a\nb' is written more than once")


def test_a_file_that_is_no_utf_8_text_is_refused(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document())
    other = tmp_path / "utf16.json"
    other.write_text(pred.read_text(encoding="utf-8"), encoding="utf-16")
    assert_unusable(check(capsys, small_file(tmp_path), other), "utf16.json: the file is not UTF-8 text (byte 0: ")
    # A byte-order mark is no error.
    other.write_text(json.dumps(segment_document((4, 1_000_000), (3, 2_000_000))), encoding="utf-8-sig")
    assert check(capsys, small_file(tmp_path), other)[0] == 0


def test_files_that_are_missing_or_no_json_are_refused(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document())
    text = tmp_path / "text.json"
    text.write_text("25-20", encoding="utf-8")
    assert_unusable(check(capsys, tmp_path / "missing.json", pred), "missing.json")
    assert_unusable(check(capsys, text, pred), "text.json: not valid JSON")
    assert_unusable(check(capsys, small_file(tmp_path), text), "text.json: not valid JSON")
    assert_unusable(check(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", [])), "expected an object with videoId and rallies[]")
    assert_unusable(run(capsys, "check-result", "--pred", pred), "--result")


# --- a video that does not hold the whole match ------------------------------------------

def test_a_partial_video_compares_only_the_sets_with_an_interval(tmp_path, capsys):
    document = result((3, 1), (3, 0), points=True, intervals=True, rules=SMALL, videoHoldsWholeMatch=False)
    document["sets"][0].update(startMs=None, endMs=None)
    official = write_json(tmp_path / "official.json", document)
    pred = write_json(tmp_path / "list.json", server_list(listed("H", 1_000_000) + listed("HHH", 2_000_000)))
    code, out, _ = check(capsys, official, pred)
    assert code == 0
    assert "set 1, 3-1: not compared, the set has no interval, and the video does not hold the whole match\n" in out
    assert "set 2, 3-0: official points 3, rallies 3, difference 0\n" in out
    assert "rallies outside the compared sets: 1\n" in out
    assert "whole match: not compared, the result file states that the video does not hold the whole match\n" in out
    written = as_json(capsys, official, pred)
    assert written["videoHoldsWholeMatch"] is False
    assert (written["wholeMatch"]["rallies"], written["wholeMatch"]["difference"], written["sets"][0]["rallies"]) == (None, None, None)


def test_a_partial_video_without_any_interval_is_refused(tmp_path, capsys):
    official = small_file(tmp_path, intervals=False, videoHoldsWholeMatch=False)
    assert_unusable(check(capsys, official, write_json(tmp_path / "pred.json", segment_document())),
                    "$.videoHoldsWholeMatch: is false and no set has startMs and endMs, so nothing can be compared")


# --- JSON output -------------------------------------------------------------------------

def test_json_carries_the_inputs_and_the_facts_of_the_text(tmp_path, capsys):
    official = small_file(tmp_path, points=False)
    pred = write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), (2, 2_000_000)))
    document = as_json(capsys, official, pred, code=1)
    assert document["videoId"] == "V1" and document["videoIdCompared"] is True and document["videoHoldsWholeMatch"] is True
    assert document["source"] == {"url": "https://example.org/match/1", "retrievedOn": "2026-11-20"}
    assert document["rules"] == SMALL
    assert document["prediction"] == {
        "kind": "ANALYZER_OUTPUT", "analyzer": {"id": "motion-baseline", "version": "0.2"}, "analyzerStatus": "OK",
        "rallyListVersion": None, "personWorkedOnList": False, "ralliesInFile": 6,
        "rejectedByPerson": 0, "madeByPerson": 0, "ralliesCounted": 6, "winners": {"fromPerson": 0, "fromAnalyzer": 0, "unknown": 6}}
    assert document["agrees"] is False and document["differences"] == ["set 2 count", "whole match count"]
    second = document["sets"][1]
    assert (second["set"], second["points"], second["rallies"], second["difference"], second["countAgrees"]) == (2, 3, 2, -1, False)
    assert second["meaning"].startswith("at least 1 rally was missed or merged")
    assert (second["winners"], second["winnersNotCompared"]) == (None, "2 of 2 rallies have no winner")
    assert (second["order"], second["orderNotCompared"]) == (None, "the result file gives no point-by-point sequence")
    assert document["wholeMatch"]["difference"] == -1 and document["ralliesOutsideSets"] == 0
    assert document["inputs"] == {
        name: {"file": str(path), "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
        for name, path in (("result", official), ("pred", pred))}


@pytest.mark.skipif(not os.path.isdir("/dev/fd"), reason="needs /dev/fd")
def test_the_digest_is_that_of_the_compared_bytes_when_the_file_can_be_read_only_once(tmp_path, capsys):
    data = write_json(tmp_path / "pred.json", segment_document((4, 1_000_000), (3, 2_000_000))).read_bytes()
    # What the shell passes for --pred <(command). A second read finds no bytes.
    reader, writer = os.pipe()
    try:
        os.write(writer, data)
        os.close(writer)
        document = as_json(capsys, small_file(tmp_path), f"/dev/fd/{reader}")
    finally:
        os.close(reader)
    assert document["wholeMatch"]["rallies"] == 7
    assert document["inputs"]["pred"] == {"file": f"/dev/fd/{reader}", "sha256": hashlib.sha256(data).hexdigest()}


def test_json_of_a_reviewed_list_says_that_no_video_id_was_compared(tmp_path, capsys):
    rallies = listed("AHH?", 1_000_000) + listed("HHH", 2_000_000) + listed("?", 2_500_000, status="REJECTED")
    document = as_json(capsys, small_file(tmp_path), write_json(tmp_path / "list.json", server_list(rallies)))
    assert document["videoIdCompared"] is False
    assert document["prediction"] == {
        "kind": "SERVER_RALLY_LIST", "analyzer": None, "analyzerStatus": None, "rallyListVersion": 4,
        "personWorkedOnList": True, "ralliesInFile": 8, "rejectedByPerson": 1, "madeByPerson": 0, "ralliesCounted": 7,
        "winners": {"fromPerson": 6, "fromAnalyzer": 0, "unknown": 1}}
    assert document["sets"][0]["winners"] is None and document["sets"][1]["winners"] == {"home": 3, "away": 0, "agrees": True}
