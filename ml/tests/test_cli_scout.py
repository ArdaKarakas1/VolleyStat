"""Tests of `python -m volleystat_ml check-scout`. Every scout file and every rally here is generated, so
these tests prove the plumbing and say nothing about any analyzer."""
import csv
import hashlib
import json
import os
import shutil
import subprocess
from pathlib import Path

import pytest

from scout_files import NAMES, Match, full_match, line
from test_cli import assert_unusable, run, write_json
from test_cli_official import server_list


def scout_file(tmp_path, match, name="Zorlu-KUMSAL.dvw"):
    path = tmp_path / name
    path.write_bytes(match.data())
    return path


def small():
    """HOME wins 3-1 (HAHH) and 3-0 (HHH)."""
    return Match("HAHH", "HHH")


def spans(match, shift=0):
    """The rallies of a match as a good analysis reports them."""
    return [(rally["start"] * 1_000 + 300 + shift, (rally["last"] + 2) * 1_000 + shift) for rally in match.rallies]


def segment_document(intervals, **extra):
    return {"analyzer": {"id": "motion-baseline", "version": "0.2", "kind": "BASELINE"}, "mock": False, "videoId": "V1",
            "durationMs": 20_000_000, "status": "OK",
            "rallies": [{"startMs": start, "endMs": end, "proposedWinner": "UNKNOWN", "confidence": None,
                         "uncertaintyReasons": ["NO_WINNER_MODEL"]} for start, end in intervals], **extra}


def listed(match, **changes):
    """The rallies of a match in the server's list, each with the winner that a person chose. `changes` maps
    the number of a rally to the fields that differ."""
    return [{"id": f"r{index}", "sequence": index, "startMs": start, "endMs": end, "origin": "ANALYZER", "status": "VERIFIED",
             "proposedWinner": "UNKNOWN", "confidence": None, "winner": rally["winner"], "uncertaintyReasons": ["NO_WINNER_MODEL"],
             **changes.get(f"r{index}", {})} for index, (rally, (start, end)) in enumerate(zip(match.rallies, spans(match)))]


def check(capsys, scouted, pred, *options):
    return run(capsys, "check-scout", "--scout", scouted, "--pred", pred, *options)


def as_json(capsys, scouted, pred, *options, code=0):
    found, out, err = check(capsys, scouted, pred, "--json", *options)
    assert (found, err) == (code, "")
    return json.loads(out)


# --- the text output ----------------------------------------------------------------------

def test_a_good_analysis_of_a_five_set_match(tmp_path, capsys):
    match = full_match()
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match)))
    code, out, err = check(capsys, scout_file(tmp_path, match), pred)
    assert (code, err) == (0, "")
    assert out.splitlines() == [
        "Check against a Data Volley scout file",
        "scout file: 206 rallies in 5 set(s) (25-20, 23-25, 25-17, 19-25, 15-12); HOME is the team that the file marks with *",
        "  the file names no video id, so this command can not tell whether it belongs to this video",
        "  it holds the path of 1 video(s), which is not shown because a path can carry names",
        "rallies: proposed by the analyzer motion-baseline 0.2, status OK",
        "rallies counted: 206",
        "winners: 0 from a person, 0 from the analyzer, 206 unknown",
        "offset: 0 ms, the times are used as the file gives them",
        "set 1, 25-20: rallies 45, found 45, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "set 2, 23-25: rallies 48, found 48, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "set 3, 25-17: rallies 42, found 42, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "set 4, 19-25: rallies 44, found 44, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "set 5, 15-12: rallies 27, found 27, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "whole file: rallies 206, found 206, missed 0, joined 0, split 0, extra 0; median start error +300 ms",
        "predictions: 206, of which 206 found a rally",
        "start error over 206 found rallies: median 300 ms, p90 300 ms; within 1000 ms 206/206, within 2000 ms 206/206",
        "  the file gives whole seconds, so up to 1000 ms of each error can come from the file",
        "ends: no error is given, because the file does not hold the end of a rally. Of the 206 found ones 0 end before the last contact "
        "and 0 after the point was written; for the other 206 the file can not tell",
        "winners: not compared, the predictions name no winner",
        "servers: not compared, the predictions name no server",
        "offset check: at 0 ms 206 of 206 serves have a prediction that starts within 2000 ms",
        out.splitlines()[21],
        "result: no difference in the 4 comparison(s) that could be made",
        "never compared: winners, servers",
        "No agreement here proves that a rally ends in the right place. 'evaluate' checks that against gold labels.",
    ]
    assert out.splitlines()[21].startswith("  the best offset more than 10000 ms away from it fits ")
    assert out.splitlines()[21].endswith(", so this one is no chance hit, and no other single offset fits the whole file better")
    assert "%" not in out


def test_every_kind_of_error_is_counted_in_its_set(tmp_path, capsys):
    match = full_match()
    good = spans(match)
    long = next(index for index in range(150, 200) if good[index][1] - good[index][0] > 8_000)
    middle = sum(good[long]) // 2
    predictions = [(5_000, 9_000), *good[:10], *good[11:20], (good[20][0], good[21][1]), *good[22:long],
                   (good[long][0], middle - 200), (middle + 200, good[long][1]), *good[long + 1:]]
    # In the pause after rally 30, and after the last contact of rally 40.
    predictions += [(match.rallies[30]["written"] * 1_000 + 2_000, match.rallies[30]["written"] * 1_000 + 5_000)]
    pred = write_json(tmp_path / "pred.json", segment_document(predictions))
    code, out, err = check(capsys, scout_file(tmp_path, match), pred)
    assert (code, err) == (1, "")
    lines = out.splitlines()
    assert "set 1, 25-20: rallies 45, found 42, missed 1, joined 2, split 0, extra 1; median start error +300 ms" in lines
    assert "whole file: rallies 206, found 202, missed 1, joined 2, split 1, extra 2; median start error +300 ms" in lines
    where = lines.index("predictions: 207, of which 202 found a rally")
    assert lines[where + 1:where + 4] == [
        "  joined: 1 prediction(s) run over 2 rallies", "  split: 2 predictions are pieces of 1 rally",
        "  extra: 2 touch no rally: 1 inside the sets, 1 before the first serve, 0 between the sets, 0 after the last point"]
    assert "result: 2 of the 4 comparisons that could be made differ: rallies, extra predictions" in lines


def test_a_shift_is_suggested_with_what_speaks_against_it(tmp_path, capsys):
    match = full_match()
    scouted = scout_file(tmp_path, match)
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match, 5_000)))
    code, out, _ = check(capsys, scouted, pred)
    lines = out.splitlines()
    where = lines.index("offset check: at 0 ms 0 of 206 serves have a prediction that starts within 2000 ms")
    assert code == 1 and lines[where + 1].startswith("  the start errors point to a constant shift: --offset-ms 5000 fits 206, and the best offset ")
    assert lines[where + 2].startswith("  now: found ") and lines[where + 2].endswith("; 0 of the found ones start within 2000 ms")
    assert lines[where + 3] == "  with it: found 206, missed 0, joined 0, split 0, extra 0; 206 of the found ones start within 2000 ms"
    assert lines[where + 4] == (
        "  it was not applied. An analysis that starts every rally 5000 ms late looks the same as a shifted file. Look up one serve early "
        "in the video and one near the end, and give the offset only if both show it")

    code, out, _ = check(capsys, scouted, pred, "--offset-ms", 5_000)
    lines = out.splitlines()
    where = lines.index("offset: 5000 ms, given on the command line and added to every time of the file")
    assert code == 0
    assert lines[where + 1] == ("  it counts only when a person measured it at a serve in the video; an offset that was chosen because it agrees "
                                "best proves nothing")
    assert lines[where + 2].startswith("  without it: found ") and lines[where + 2].endswith("; 0 of the found ones start within 2000 ms")

    # A negative offset, and an analysis that would have to be 5 s early.
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "right.json", segment_document(spans(match))), "--offset-ms", "5000")
    assert code == 1 and "--offset-ms 0 fits 206" in out and "starts every rally 5000 ms early" in out
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "early.json", segment_document(spans(match, -20_000))), "--offset-ms", "-20000")
    assert code == 0
    # Nobody starts every rally a minute late, so that sentence is left out.
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "far.json", segment_document(spans(match, 60_000))))
    assert "--offset-ms 60000 fits 206" in out and "it was not applied. Look up one serve early" in out


def test_a_set_that_does_not_follow_the_shift_is_named(tmp_path, capsys):
    match = full_match()
    moved = [(start + 60_000 * (rally["set"] == 5), end + 60_000 * (rally["set"] == 5)) for rally, (start, end) in zip(match.rallies, spans(match, 5_000))]
    code, out, _ = check(capsys, scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(moved)))
    assert code == 1 and "less than half of the serves of set(s) 5 follow it, so it is not one shift for the whole file" in out
    # With the suggested offset the first four sets agree, and the output still names the fifth one.
    code, out, _ = check(capsys, scout_file(tmp_path, match), tmp_path / "pred.json", "--offset-ms", 5_000)
    lines = out.splitlines()
    where = next(number for number, text in enumerate(lines) if text.startswith("offset check: at 5000 ms "))
    assert code == 1 and lines[where + 1] == ("  less than half of the serves of set(s) 5 do: the video may have been cut inside the match, or the "
                                              "analysis found little there")
    assert lines[where + 2].endswith(", so this one is no chance hit, and no other single offset fits the whole file better")
    shift = as_json(capsys, scout_file(tmp_path, match), tmp_path / "pred.json", "--offset-ms", 5_000, code=1)["shift"]
    assert (shift["setsAgainstOffset"], shift["setsAgainstSuggestion"], shift["applied"], shift["caution"]) == ([5], None, None, None)


def test_a_file_of_another_match_does_not_stand_out(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document(spans(full_match(seed=99, start=75))))
    code, out, _ = check(capsys, scout_file(tmp_path, full_match()), pred)
    assert code == 1 and "no offset stands out, and the starts do not show that the two files belong together" in out


def test_ends_that_the_file_proves_wrong_are_a_difference(tmp_path, capsys):
    """Every start is right. One list has a blip at each serve, and the other one has a rally that never ends."""
    match = full_match()
    scouted = scout_file(tmp_path, match)
    starts = [rally["start"] * 1_000 for rally in match.rallies]
    late = zip(starts, [*(start - 1 for start in starts[1:]), starts[-1] + 60_000])
    for name, intervals, before, after in (("blips", [(start, start + 1) for start in starts], True, False), ("endless", list(late), False, True)):
        pred = write_json(tmp_path / f"{name}.json", segment_document(intervals))
        code, out, _ = check(capsys, scouted, pred)
        lines = out.splitlines()
        assert code == 1 and "result: 1 of the 4 comparisons that could be made differ: ends" in lines
        ends = as_json(capsys, scouted, pred, code=1)["ends"]
        assert (ends["beforeLastContact"] > 100, ends["afterPointWritten"] == 206) == (before, after)
        assert (f"  of the ends that are proven wrong, {ends['beyondTolerance']} are off by more than 2000 ms, and only those count as a difference") in lines
    # A few ends that are a second early are named and do not decide.
    pred = write_json(tmp_path / "near.json", segment_document([(start, end - 3_000 if end - start > 5_000 else end) for start, end in spans(match)]))
    code, out, _ = check(capsys, scouted, pred)
    assert code == 0 and "  of the ends that are proven wrong, 0 are off by more than 2000 ms, and only those count as a difference" in out.splitlines()


def test_pieces_of_a_rally_that_is_joined_as_well_are_counted(tmp_path, capsys):
    """The prediction of a short rally swallows the long rally after it, except for its last second."""
    match = full_match()
    good, predictions, swallowed, index = spans(match), [], 0, 0
    while index < len(good):
        rally, after = match.rallies[index], match.rallies[min(index + 1, 205)]
        if after["last"] - after["start"] > rally["last"] - rally["start"] + 5:
            predictions += [(good[index][0], after["last"] * 1_000), (after["last"] * 1_000, good[index + 1][1])]
            swallowed, index = swallowed + 1, index + 2
        else:
            predictions.append(good[index])
            index += 1
    scouted, pred = scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(predictions))
    code, out, _ = check(capsys, scouted, pred)
    document = as_json(capsys, scouted, pred, code=1)
    counts, total = document["predictions"], document["total"]
    assert code == 1 and swallowed > 20
    assert (total["split"], counts["split"], counts["splitRallies"], counts["splitRalliesAlsoJoined"]) == (0, *[swallowed] * 3)
    assert f"  split: {swallowed} predictions are pieces of {swallowed} rallies, {swallowed} of them joined with another one as well" in out.splitlines()
    # One more rally is only in pieces.
    index = next(index for index, (start, end) in enumerate(predictions) if (start, end) in good and end - start > 9_000)
    start, end = predictions[index]
    predictions[index:index + 1] = [(start, start + 4_000), (start + 5_000, end)]
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "more.json", segment_document(predictions)))
    assert (f"  split: {swallowed + 2} predictions are pieces of {swallowed + 1} rallies, {swallowed} of them joined with another one as well"
            in out.splitlines())


def test_a_late_analysis_of_a_file_whose_contacts_have_no_second(tmp_path, capsys):
    match = full_match()
    for rally in match.rallies:
        for index in range(rally["serve"] + 1, rally["point"]):
            match.change(index, second="")
    right = write_json(tmp_path / "right.json", segment_document(spans(match)))
    code, out, _ = check(capsys, scout_file(tmp_path, match), right)
    assert code == 0 and "0 end before the last contact and 0 after the point was written; for the other 206 the file can not tell" in out
    late = [(start + 2_400, end) for start, end in spans(match) if end > start + 2_400]
    scouted, pred = scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(late))
    code, out, _ = check(capsys, scouted, pred)
    total = as_json(capsys, scouted, pred, code=1)["total"]
    lines = out.splitlines()
    assert code == 1 and total["found"] == total["extra"] == 0 and total["unclear"] > 150
    assert "starts after the last contact" not in out and "start after the last contact" not in out
    assert f"whole file: rallies 206, found 0, missed {total['missed']}, joined 0, split 0, unclear {total['unclear']}, extra 0; median start error not available" in lines
    assert (f"unclear rallies: {total['unclear']} have no prediction that starts within 2000 ms of their serve. One lies where they may still have been "
            "played, and the file does not tell whether it found them late or follows them") in lines
    assert "result: 2 of the 3 comparisons that could be made differ: rallies, starts" in lines
    assert "never compared: ends, winners, servers" in lines


def test_a_file_without_point_times_says_for_how_many_ends_it_can_not_tell(tmp_path, capsys):
    match = full_match()
    for rally in match.rallies:
        match.change(rally["point"], second="")
    code, out, _ = check(capsys, scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(spans(match))))
    assert code == 0 and "0 end before the last contact and 0 after the point was written; for the other 206 the file can not tell" in out


def test_without_a_duration_the_end_of_the_video_is_not_checked(tmp_path, capsys):
    """The video ends after set 1, and nothing in the rally list says so."""
    match = full_match()
    scouted, first = scout_file(tmp_path, match), [span for span, rally in zip(spans(match), match.rallies) if rally["set"] == 1]
    pred = write_json(tmp_path / "pred.json", segment_document(first, durationMs=None))
    said = "the rally list gives no video duration, so rallies after the end of the video can not be told from missed ones"
    code, out, _ = check(capsys, scouted, pred)
    assert code == 1 and f"  {said}" in out.splitlines()
    document = as_json(capsys, scouted, pred, code=1)
    assert (document["videoDurationMs"], document["videoEndNotCompared"]) == (None, said)
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match)))
    document = as_json(capsys, scouted, pred)
    assert (document["videoDurationMs"], document["videoEndNotCompared"]) == (20_000_000, None) and said not in check(capsys, scouted, pred)[1]


def test_warnings_are_printed_with_their_lines_and_do_not_stop_the_check(tmp_path, capsys):
    match = small()
    del match.lines[match.rallies[1]["serve"]]
    number = match.number(match.rallies[1]["point"] - 1)
    predictions = spans(match)
    pred = write_json(tmp_path / "pred.json", segment_document(predictions))
    code, out, _ = check(capsys, scout_file(tmp_path, match), pred)
    lines = out.splitlines()
    where = lines.index("  warnings: 1")
    assert lines[where - 1] == "  1 point(s) of the score have no rally in the file"
    assert lines[where + 1].startswith(f"    line {number}: ") and lines[where + 1].endswith("; it is not compared")
    # The analysis is right, and the prediction for the rally that the file can not place is no error.
    assert code == 0
    assert "  unclear: 1 lie where the file does not tell what was played, and are not counted as wrong" in lines


def test_many_warnings_are_cut_in_the_text_and_complete_in_json(tmp_path, capsys):
    match = full_match()
    for rally in match.rallies[:30]:
        match.change(rally["serve"], second="")
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match)[30:]))
    scouted = scout_file(tmp_path, match)
    code, out, _ = check(capsys, scouted, pred)
    assert code == 0 and out.count("    line ") == 20 and "    and 10 more, all of them in the output of --json" in out
    assert "whole file: rallies 206, found 176, missed 0, joined 0, split 0, not compared 30, extra 0;" in out
    assert "not compared: 30 rallies, because the file does not tell when they started; the warnings name the lines" in out
    assert len(as_json(capsys, scouted, pred)["scout"]["warnings"]) == 30


# --- the list of the server ---------------------------------------------------------------

def test_the_rally_list_of_the_server_is_read_as_check_result_reads_it(tmp_path, capsys):
    match = full_match()
    other = {"HOME": "AWAY", "AWAY": "HOME"}
    rallies = listed(match, r0={"winner": other[match.rallies[0]["winner"]]}, r1={"status": "PROPOSED", "winner": None},
                     r2={"status": "PROPOSED", "winner": None, "proposedWinner": match.rallies[2]["winner"]},
                     r3={"status": "REJECTED", "winner": None})
    pred = write_json(tmp_path / "list.json", server_list(rallies, videoDurationMs=20_000_000))
    code, out, _ = check(capsys, scout_file(tmp_path, match), pred)
    assert code == 1
    for expected in (
            "rallies: rally list of the server, version 4", "  the list names no video, so this command can not tell whether it belongs to this match",
            "rallies counted: 205 of the 206 in the list; 1 rejected by a person and left out, 0 made by a person",
            "winners: 203 from a person, 1 from the analyzer, 1 unknown", "  where the winners of a person agree, that says nothing about the analyzer",
            "winners of the found rallies: 202/203 from a person, 1/1 from the analyzer are those of the file; not compared: 1 without a predicted winner",
            "result: 2 of the 5 comparisons that could be made differ: rallies, winners"):
        assert expected in out.splitlines()
    assert "whole file: rallies 206, found 205, missed 1," in out


def test_swapped_sides_are_pointed_out(tmp_path, capsys):
    match = small()
    other = {"HOME": "AWAY", "AWAY": "HOME"}
    pred = write_json(tmp_path / "list.json", server_list(listed(match, **{
        f"r{index}": {"winner": other[rally["winner"]]} for index, rally in enumerate(match.rallies)})))
    code, out, _ = check(capsys, scout_file(tmp_path, match), pred)
    assert code == 1 and "0/7 from a person are those of the file" in out
    assert "  more differ than agree: check that HOME is the same team in both files" in out
    # Exactly half is not more.
    match = Match("HAHH", "HHHA")
    pred = write_json(tmp_path / "half.json", server_list(listed(match, **{
        f"r{index}": {"winner": other[rally["winner"]]} for index, rally in enumerate(match.rallies) if index % 2})))
    code, out, _ = check(capsys, scout_file(tmp_path, match), pred)
    assert code == 1 and "4/8 from a person are those of the file" in out and "more differ than agree" not in out


def test_a_server_is_compared_where_the_prediction_names_one(tmp_path, capsys):
    match = small()
    document = segment_document(spans(match))
    for rally, made in zip(document["rallies"], match.rallies):
        rally["servingSide"] = made["server"]
    document["rallies"][2]["servingSide"] = "UNKNOWN"
    scouted = scout_file(tmp_path, match)
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "pred.json", document))
    assert code == 0 and "servers of the found rallies: 6/6 from the analyzer are those of the file; not compared: 1 without a predicted server" in out
    document["rallies"][2]["servingSide"] = "home"
    assert_unusable(check(capsys, scouted, write_json(tmp_path / "pred.json", document)), "rallies[2]: servingSide must be HOME, AWAY, UNKNOWN or null")


def test_the_server_is_read_from_the_list_of_the_server_too(tmp_path, capsys):
    match = small()
    scouted = scout_file(tmp_path, match)
    rallies = listed(match, **{f"r{index}": {"servingSide": rally["server"]} for index, rally in enumerate(match.rallies)}, r7={})
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "list.json", server_list(rallies)))
    # A person chose the winners. The servers are still the analyzer's.
    assert code == 0 and "servers of the found rallies: 7/7 from the analyzer are those of the file" in out
    assert "winners of the found rallies: 7/7 from a person are those of the file" in out
    rallies[3]["servingSide"] = {"HOME": "AWAY", "AWAY": "HOME"}[rallies[3]["servingSide"]]
    code, out, _ = check(capsys, scouted, write_json(tmp_path / "list.json", server_list(rallies)))
    assert code == 1 and "6/7 from the analyzer" in out and out.count("differ: servers") == 1
    rallies[3]["servingSide"] = "left"
    assert_unusable(check(capsys, scouted, write_json(tmp_path / "list.json", server_list(rallies))),
                    "rallies[3]: servingSide must be HOME, AWAY, UNKNOWN or null, found 'left'")


# --- JSON and CSV -------------------------------------------------------------------------

def test_json_holds_the_same_facts(tmp_path, capsys):
    match = full_match()
    scouted, pred = scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(spans(match, 5_000)[1:]))
    document = as_json(capsys, scouted, pred, code=1)
    assert document["scout"] == {"rallies": 206, "pointsWithoutRally": 0, "cameraLines": 1, "warnings": []}
    assert (document["offsetMs"], document["withoutOffset"], document["withoutOffsetNotCompared"]) == (0, None, "no offset was given")
    assert (document["agrees"], document["differences"]) == (False, ["rallies", "extra predictions", "starts", "ends"])
    assert [(entry["set"], entry["home"], entry["away"], entry["rallies"]) for entry in document["sets"]] == [
        (1, 25, 20, 45), (2, 23, 25, 48), (3, 25, 17, 42), (4, 19, 25, 44), (5, 15, 12, 27)]
    assert (document["winners"]["fromPerson"], document["winners"]["fromAnalyzer"], document["winners"]["notCompared"]) == (
        None, None, "the predictions name no winner")
    shift = document["shift"]
    assert (shift["serves"], shift["startsThatFit"], shift["suggestedOffsetMs"], shift["startsThatFitSuggested"]) == (206, 0, 5_000, 205)
    assert shift["withSuggestion"] == {"found": 205, "missed": 1, "joined": 0, "split": 0, "extra": 0, "startsWithin2000Ms": 205}
    # Whoever reads only the JSON gets the caution of the text as well.
    assert shift["applied"] is False and shift["setsAgainstOffset"] == [1, 2, 3, 4, 5]
    assert shift["caution"] == (
        "it was not applied. An analysis that starts every rally 5000 ms late looks the same as a shifted file. Look up one serve early "
        "in the video and one near the end, and give the offset only if both show it")
    # The name of a scout file is usually made of the names of the teams, so only its digest is given.
    assert document["inputs"] == {"scout": {"sha256": hashlib.sha256(match.data()).hexdigest()},
                                  "pred": {"file": str(pred), "sha256": hashlib.sha256(pred.read_bytes()).hexdigest()}}
    document = as_json(capsys, scouted, pred, "--offset-ms", "5000", code=1)
    assert (document["differences"], document["offsetMs"], document["shift"]["suggestedOffsetMs"]) == (["rallies"], 5_000, None)
    assert document["withoutOffset"]["startsWithin2000Ms"] == 0 and document["withoutOffsetNotCompared"] is None


def test_a_csv_line_for_every_rally(tmp_path, capsys):
    match = small()
    good = spans(match)
    pred = write_json(tmp_path / "pred.json", segment_document([good[0], (good[2][0], good[3][1]), *good[4:]]))
    out = tmp_path / "rallies.csv"
    code, text, _ = check(capsys, scout_file(tmp_path, match), pred, "--out", out)
    assert code == 1 and f"wrote {out}" in text.splitlines()
    rows = list(csv.reader(out.read_text(encoding="utf-8").splitlines()))
    assert rows[0] == ["set", "order", "start", "start_ms", "status", "predicted_start_ms", "predicted_end_ms", "start_error_ms", "winner"]
    assert rows[1] == ["1", "1", "0:00:40", "40000", "FOUND", "40300", str(good[0][1]), "300", "HOME"]
    second = match.rallies[1]["start"]
    assert rows[2] == ["1", "2", f"0:0{second // 60}:{second % 60:02d}", str(second * 1_000), "MISSED", "", "", "", "AWAY"]
    assert [row[4] for row in rows[1:]] == ["FOUND", "MISSED", "JOINED", "JOINED", "FOUND", "FOUND", "FOUND"]
    assert [row[5:8] for row in rows[3:5]] == [[str(good[2][0]), str(good[3][1]), ""]] * 2
    assert [row[:2] for row in rows[4:6]] == [["1", "4"], ["2", "1"]]
    # The offset is in the times, which are those of the video.
    pred = write_json(tmp_path / "late.json", segment_document(spans(match, 5_000)))
    second_file = tmp_path / "late.csv"
    assert check(capsys, scout_file(tmp_path, match), pred, "--offset-ms", 5_000, "--out", second_file)[0] == 0
    assert list(csv.reader(second_file.read_text(encoding="utf-8").splitlines()))[1][2:5] == ["0:00:45", "45000", "FOUND"]


def test_an_existing_file_is_never_overwritten(tmp_path, capsys):
    match = small()
    scouted, pred = scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(spans(match)))
    out = tmp_path / "rallies.csv"
    out.write_text("mine", encoding="utf-8")
    assert_unusable(check(capsys, scouted, pred, "--out", out), "File exists")
    assert out.read_text(encoding="utf-8") == "mine"
    assert_unusable(check(capsys, scouted, pred, "--out", tmp_path), "is a directory")
    assert_unusable(check(capsys, scouted, pred, "--out", tmp_path / "none" / "rallies.csv"), "the folder does not exist")


# --- names --------------------------------------------------------------------------------

def test_no_name_comes_out(tmp_path, capsys):
    """Not in the text, the JSON, the CSV or an error, and not the file name either."""
    match = small()
    match.table = [(3, 0), (3, 0), (3, 2)]
    match.lines.insert(8, line("KUMSAL GEZER", 1, 41))
    match.lines.insert(5, line("Bora", 1, "", "Dalga"))
    scouted, pred = scout_file(tmp_path, match), write_json(tmp_path / "pred.json", segment_document(spans(match)))
    said = []
    for options in ((), ("--json",), ("--out", tmp_path / "rallies.csv"), ("--offset-ms", "-39000"), ("--offset-ms", "-60000")):
        said += check(capsys, scouted, pred, *options)[1:]
    said.append((tmp_path / "rallies.csv").read_text(encoding="utf-8"))
    for bad in ({"second": "Fener"}, {"set_number": "KUMSAL"}):
        broken = small()
        broken.change(broken.rallies[1]["serve"], **bad)
        said += check(capsys, scout_file(tmp_path, broken), pred)[1:]
    (tmp_path / "Zorlu-KUMSAL.dvw").write_bytes("Zorlu KUMSAL GEZER Fener".encode())
    said += check(capsys, tmp_path / "Zorlu-KUMSAL.dvw", pred)[1:]
    said += check(capsys, tmp_path / "Zorlu-missing.dvw", pred)[1:]
    said += check(capsys, tmp_path, pred)[1:]
    text = "\n".join(said)
    assert text.count("error: ") == 6
    for name in (*NAMES, "Zorlu", "KUMSAL", "GEZER", "Fener", "Bora", "Dalga", "Hakem"):
        assert name not in text and name.encode("cp1254").decode("latin-1") not in text


def test_a_scout_path_in_the_wrong_place_does_not_come_out(tmp_path, capsys):
    """A path with a space and no quotes falls apart, and a scout file can be given for another option."""
    match = small()
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match)))
    scouted = scout_file(tmp_path, match, "Zorlu - KUMSAL.DVW")
    pieces = str(scouted).split(" ")
    for options, reason in (
            (("--scout", *pieces, "--pred", pred), "check-scout was given 2 argument(s) that belong to no option; put a path that holds a space in quotes"),
            (("--scout", scouted, "--pred", pred, "--offset-ms", scouted),
             "argument --offset-ms: must be a whole number, at least -86400000 and at most 86400000, got a .dvw file"),
            (("--scout", scouted, "--pred", pred, f"--json={scouted}"), "argument --json: ignored explicit argument a .dvw file"),
            (("--scout", scouted, "--pred", scouted), "--pred: is a scout file (.dvw), but the rally list belongs here"),
            (("--scout", scouted, "--pred", pred, "--out", scouted), "--out: is a scout file (.dvw), but a CSV file is written here")):
        result = run(capsys, "check-scout", *options)
        assert_unusable(result, f"error: {reason}")
        assert not any(name in result[2] for name in ("Zorlu", "KUMSAL"))
    assert scouted.read_bytes() == match.data()
    code, out, err = run(capsys, tmp_path / "Zorlu's KUMSAL.dvw")
    assert (code, out) == (2, "") and "invalid choice: a .dvw file (choose from" in err and "KUMSAL" not in err
    # Other commands go on naming what they do not know.
    assert_unusable(run(capsys, "validate-labels", pred, "KUMSAL.json"), "error: unrecognized arguments: KUMSAL.json")


def test_no_scout_file_can_be_committed():
    """The repository is public, and the programs write the ending in both cases."""
    root = Path(__file__).resolve().parents[2]
    if not (root / ".git").exists() or not shutil.which("git"):
        pytest.skip("not a git work tree")
    for name in ("a.dvw", "A.DVW", "b/c d.Dvw"):
        assert subprocess.run(["git", "-C", root, "check-ignore", "-q", "--no-index", f"ml/{name}"], check=False).returncode == 0
    assert subprocess.run(["git", "-C", root, "check-ignore", "-q", "--no-index", "ml/dvw.py"], check=False).returncode == 1


# --- input that can not be used -----------------------------------------------------------

def test_a_file_without_video_times_is_refused(tmp_path, capsys):
    pred = write_json(tmp_path / "pred.json", segment_document(spans(small())))
    assert_unusable(check(capsys, scout_file(tmp_path, Match("HAHH", "HHH", timed=False)), pred),
                    "error: --scout: holds no video time: no serve, contact or point of it is linked to a second of a video")


def test_every_problem_of_the_scout_file_has_its_line(tmp_path, capsys):
    match = small()
    for index in (1, 4):
        match.change(match.rallies[index]["serve"], second="x")
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match)))
    code, out, err = check(capsys, scout_file(tmp_path, match), pred)
    assert (code, out) == (2, "")
    assert err.splitlines() == [f"{start}--scout: line {match.number(match.rallies[index]['serve'])}: the video second in field 13 is not a whole number"
                                for start, index in (("error: ", 1), ("", 4))]


def test_rallies_outside_the_video_are_refused_and_not_called_missed(tmp_path, capsys):
    match = full_match()
    scouted = scout_file(tmp_path, match)
    last = match.rallies[-1]["last"]
    pred = write_json(tmp_path / "pred.json", segment_document(spans(match, -30_000), durationMs=(last - 28) * 1_000))
    result = check(capsys, scouted, pred)
    assert_unusable(result, "error: --scout: with an offset of 0 ms ", f"rallies are played after the end of the video ({(last - 28) * 1_000} ms). The file belongs "
                    "to another video, its times are shifted, or the video shows only a part of the match; the starts of the predictions point to "
                    "--offset-ms -30000, which fits 206 of 206 serves, but only a serve that a person looks up in the video can confirm it")
    assert check(capsys, scouted, pred, "--offset-ms", "-30000")[0] == 0
    document = as_json(capsys, scouted, pred, "--offset-ms", "-30000")
    assert document["withoutOffset"] is None and "after the end of the video" in document["withoutOffsetNotCompared"]
    assert_unusable(check(capsys, scouted, pred, "--offset-ms", "-100000"), "of its 206 rallies start before the video")


@pytest.mark.parametrize("offset", ["1.5", "x", "86400001", "-86400001"])
def test_an_offset_that_is_none_is_refused(tmp_path, capsys, offset):
    assert_unusable(check(capsys, tmp_path / "a.dvw", tmp_path / "b.json", "--offset-ms", offset), "argument --offset-ms: must be a whole number")


def test_predictions_are_refused_as_in_check_result(tmp_path, capsys):
    match = small()
    scouted = scout_file(tmp_path, match)
    for document, reason in (
            (segment_document(spans(match), mock=True), "a mock result is not a measurement"),
            (segment_document([(1_000, 5_000), (4_000, 9_000)]), "overlap"),
            (server_list([]), "the rally list is empty"),
            ([], "expected an object with videoId and rallies[]")):
        assert_unusable(check(capsys, scouted, write_json(tmp_path / "pred.json", document)), reason)
    assert_unusable(check(capsys, scouted, tmp_path / "missing.json"), "No such file")


def test_a_time_that_fits_no_float_is_no_crash(tmp_path, capsys):
    match = small()
    good = spans(match)
    for far in (10**320, 10**4000):
        pred = write_json(tmp_path / "pred.json", segment_document([*good, (good[-1][1] + 1, far), (far + 1, far + 2)]))
        code, out, err = check(capsys, scout_file(tmp_path, match), pred)
        assert (code, err) == (1, "") and "  extra: 2 touch no rally: 0 inside the sets, 0 before the first serve, 0 between the sets, 2 after the last point" in out
        assert as_json(capsys, scout_file(tmp_path, match), pred, code=1)["predictions"]["extra"] == 2


@pytest.mark.skipif(not hasattr(os, "mkfifo"), reason="needs a named pipe")
def test_the_scout_file_is_read_once(tmp_path, capsys):
    """A pipe gives its bytes only once, so the digest is that of the bytes that were compared."""
    import threading
    match = small()
    pipe = tmp_path / "scout.pipe"
    os.mkfifo(pipe)
    writer = threading.Thread(target=lambda: pipe.write_bytes(match.data()))
    writer.start()
    document = as_json(capsys, pipe, write_json(tmp_path / "pred.json", segment_document(spans(match))))
    writer.join()
    assert document["inputs"]["scout"]["sha256"] == hashlib.sha256(match.data()).hexdigest()
