"""The label files and official results of the measurements stay valid.

The tests read small text files only. They need no video and no network, and they do
not measure a rally finder: README.md in each folder of measurements/ has the commands for that.
"""
import hashlib
import json
from datetime import date
from pathlib import Path

import pytest

from volleystat_ml import cli, official

MEASUREMENTS = Path(__file__).resolve().parent.parent / "measurements"
TV, FIXED = MEASUREMENTS / "tv_2009_2010", MEASUREMENTS / "fixed_camera_1"
FILES = {"M2009": (TV / "M2009.labels.json", 4_652_060), "M2010": (TV / "M2010_set3.labels.json", 6_335_350),
         "FIXED1": (FIXED / "FIXED1.labels.json", 6_876_440)}
TV_MATCHES = ("M2009", "M2010")
UNSURE = {"OUTER_LIMIT", "ESTIMATE"}
SCORES = {"M2009": [(12, 25), (21, 25), (18, 25)], "M2010": [(25, 15), (14, 25), (15, 25), (18, 25)]}
# HOME first. The file of this match ends before a fifth set, so the match has no result here.
FIXED_SETS = {1: (25, 18), 2: (19, 25), 3: (25, 15), 4: (22, 25)}
# Rallies whose winner was taken from the side that serves next, not from the picture.
NEXT_SERVER = {("M2009", 1): [3, 4, 6, 7, 9, 10], ("M2009", 2): list(range(40, 46)), ("M2010", 3): list(range(1, 40))}
# The numbers in README.md hold for these bytes. Whoever changes a label on purpose runs its
# commands again, corrects the documents and writes the new sum here.
SHA256 = {
    "fixed_camera_1/FIXED1.labels.json": "c55e973d04a099751bc71d697aa8c33a2ba4c55b777f97164a5a42468d653c05",
    "fixed_camera_1/FIXED1_set1.official.json": "51a53ea89684713ee97eace4066f9d69c2ac25bcdfcf6a75a8607ebf1251f8b5",
    "fixed_camera_1/FIXED1_set2.official.json": "b850b99b33db29f45e78dd7addcca405cd527fe774ec6aab3c36c28a5e756463",
    "fixed_camera_1/FIXED1_set3.official.json": "7c539056f1cea7491810c5b52191c3745a3d8c5277efe12e44ac3b2d309b4695",
    "fixed_camera_1/FIXED1_set4.official.json": "edde9db372f23d4eb019e9aa2abb4ca1c99e57845a42d64d43d1d76c448ca752",
    "tv_2009_2010/M2009.labels.json": "b2a80a59c6c6d63eb7fff723a5dc8edae5903673349d95e0d13cf144ebc36aaa",
    "tv_2009_2010/M2009.official.json": "2c3ab4beac9aba15b233153ee40584b8eba33c2f0b6a0d6fc6aa1e7fbe07c14f",
    "tv_2009_2010/M2010.official.json": "6ba5ea7eb412a8c135bc703b5184aa116b2ab957c3df7607c0a25f82b1bc7a77",
    "tv_2009_2010/M2010_set3.labels.json": "acc44077e227941d3a9112b6e3d28771dc6342e7c2dd177af450101c265b9904",
}


def labels(video):
    return json.loads(FILES[video][0].read_text(encoding="utf-8"))


def rallies(video, set_number):
    return [rally for rally in labels(video)["rallies"] if rally["setNumber"] == set_number]


def official_file(video):
    return json.loads((TV / f"{video}.official.json").read_text(encoding="utf-8"))


def fixed_set_file(set_number):
    return json.loads((FIXED / f"FIXED1_set{set_number}.official.json").read_text(encoding="utf-8"))


@pytest.mark.parametrize("name", SHA256)
def test_the_file_is_the_one_the_numbers_were_made_with(name):
    # A checkout may turn the line ends into CRLF; the numbers do not depend on that.
    content = (MEASUREMENTS / name).read_bytes().replace(b"\r\n", b"\n")
    assert hashlib.sha256(content).hexdigest() == SHA256[name]


@pytest.mark.parametrize("video", FILES)
def test_validate_labels_accepts_the_file(video, capsys):
    path, duration_ms = FILES[video]
    assert cli.main(["validate-labels", str(path), "--duration-ms", str(duration_ms)]) == 0
    assert capsys.readouterr().out.strip().endswith(": valid")


def test_the_files_hold_the_stated_number_of_rallies():
    assert [len(rallies("M2009", number)) for number in (1, 2, 3)] == [37, 46, 18]
    assert len(labels("M2009")["rallies"]) == 101
    assert len(rallies("M2010", 3)) == len(labels("M2010")["rallies"]) == 40
    # Sets 1 and 2 were used to build the finder, sets 3 and 4 were the one sealed test.
    assert [len(rallies("FIXED1", number)) for number in (1, 2, 3, 4)] == [44, 44, 40, 47]
    assert len(labels("FIXED1")["rallies"]) == 88 + 87


@pytest.mark.parametrize("video", TV_MATCHES)
def test_the_official_scores_are_the_published_ones(video):
    assert [(result["home"], result["away"]) for result in official_file(video)["sets"]] == SCORES[video]


@pytest.mark.parametrize("video", FILES)
def test_the_winner_of_a_rally_serves_the_next_one(video):
    played = labels(video)["rallies"]
    for rally, following in zip(played, played[1:]):
        if (following["setNumber"], following["sequence"]) == (rally["setNumber"], rally["sequence"] + 1):
            # A replayed rally gives no point, so the same side serves again.
            expected = rally["servingSide"] if rally["winningSide"] == "UNKNOWN" else rally["winningSide"]
            assert following["servingSide"] == expected, following["rallyId"]


@pytest.mark.parametrize("video", FILES)
def test_the_id_of_a_rally_names_its_video_set_and_place(video):
    for rally in labels(video)["rallies"]:
        assert rally["rallyId"] == f"{video}-S{rally['setNumber']}-P{rally['sequence']:02d}"


def test_a_winner_that_was_not_seen_says_where_it_comes_from():
    stated = {}
    for video in TV_MATCHES:
        for rally in labels(video)["rallies"]:
            assert (rally["observationStatus"] == "INFERRED") == (rally["rallyId"] == "M2009-S2-P15"), rally["rallyId"]
            if "winnerEvidence" in rally:
                stated.setdefault(rally["winnerEvidence"], []).append((video, rally["setNumber"], rally["sequence"]))
    by_rule = [(video, number, sequence) for (video, number), points in NEXT_SERVER.items() for sequence in points]
    assert stated == {"RULE_CONSTRAINT": by_rule, "SCOREBOARD": [("M2009", 2, 15)]}


@pytest.mark.parametrize("video, set_number", [("M2009", 1), ("M2009", 2), ("M2010", 3)])
def test_counts_and_winners_of_a_complete_set_equal_the_official_score(video, set_number):
    played = rallies(video, set_number)
    result = official_file(video)["sets"][set_number - 1]
    winners = [rally["winningSide"] for rally in played]
    assert (winners.count("HOME"), winners.count("AWAY")) == (result["home"], result["away"])
    assert [rally["sequence"] for rally in played] == list(range(1, len(played) + 1))
    # The noted interval of the set is the first serve and the last dead ball of the labels.
    assert (result["startMs"], result["endMs"]) == (played[0]["startMs"], played[-1]["endMs"])


def test_the_missing_points_of_2009_set_3_are_stated():
    result = official_file("M2009")
    points = result["sets"][2]["home"] + result["sets"][2]["away"]
    present = [rally["sequence"] for rally in rallies("M2009", 3)]
    assert sorted(set(range(1, points + 1)) - set(present)) == list(range(10, 35))
    # The file must not claim the set as a whole: check-result would call the 25 points missed.
    assert result["videoHoldsWholeMatch"] is False
    assert result["sets"][2]["startMs"] is None and result["sets"][2]["endMs"] is None
    readme = (TV / "README.md").read_text(encoding="utf-8")
    assert "3. setin 10. sayıdan 34. sayıya kadar olan 25 sayısı yoktur" in readme


@pytest.mark.parametrize("video", FILES)
def test_borders_are_ordered_and_do_not_overlap(video):
    previous_end = 0
    for rally in labels(video)["rallies"]:
        assert previous_end < rally["startMs"] < rally["endMs"], rally["rallyId"]
        previous_end = rally["endMs"]


@pytest.mark.parametrize("video", FILES)
def test_an_unsure_border_says_so_and_carries_its_interval(video):
    for rally in labels(video)["rallies"]:
        unsure = []
        for side in ("start", "end"):
            status, interval = rally[f"{side}BoundaryStatus"], rally.get(f"{side}IntervalMs")
            assert status in UNSURE | {"SURE"}, rally["rallyId"]
            assert (interval is not None) == (status in UNSURE), rally["rallyId"]
            if interval is not None:
                earliest, latest = interval
                assert earliest <= rally[f"{side}Ms"] <= latest, rally["rallyId"]
                if status == "OUTER_LIMIT":
                    assert rally[f"{side}Ms"] == (earliest if side == "start" else latest), rally["rallyId"]
                unsure.append(side)
        assert bool(unsure) == bool(rally["uncertaintyReason"]), rally["rallyId"]


@pytest.mark.parametrize("video, both_sure", [("M2009", 75), ("M2010", 25), ("FIXED1", 96)])
def test_the_stated_number_of_rallies_has_two_sure_borders(video, both_sure):
    borders = [(rally["startBoundaryStatus"], rally["endBoundaryStatus"]) for rally in labels(video)["rallies"]]
    assert borders.count(("SURE", "SURE")) == both_sure


@pytest.mark.parametrize("video", FILES)
def test_no_label_claims_that_a_person_confirmed_it(video):
    assert "No person confirmed these labels" in labels(video)["notes"]
    for rally in labels(video)["rallies"]:
        assert rally["reviewStatus"] == "UNREVIEWED"
        assert "groundTruthStatus" not in rally


@pytest.mark.parametrize("video", TV_MATCHES)
def test_check_result_can_read_the_official_file(video):
    assert all(result["points"] is None for result in official_file(video)["sets"])
    result = official.read_result(official_file(video), today=date(2026, 12, 23))
    assert result.video_id == video == labels(video)["videoId"]


@pytest.mark.parametrize("set_number", FIXED_SETS)
def test_a_set_of_the_fixed_camera_match_has_the_rallies_of_its_score(set_number):
    played = rallies("FIXED1", set_number)
    winners = [rally["winningSide"] for rally in played]
    assert (winners.count("HOME"), winners.count("AWAY")) == FIXED_SETS[set_number]
    assert [rally["sequence"] for rally in played] == list(range(1, len(played) + 1))
    # The one rally without a winner was replayed.
    unknown = [rally for rally in played if rally["winningSide"] == "UNKNOWN"]
    assert [rally["rallyId"] for rally in unknown] == (["FIXED1-S1-P14"] if set_number == 1 else [])
    assert all("REPLAY_NO_POINT_GIVEN" in rally["uncertaintyReason"] for rally in unknown)


@pytest.mark.parametrize("set_number", FIXED_SETS)
def test_a_set_of_the_fixed_camera_match_ends_with_its_last_rally_and_not_before(set_number):
    rules, home, away = official.Rules(), 0, 0
    for rally in rallies("FIXED1", set_number):
        assert not rules.is_over(set_number, home, away), rally["rallyId"]
        home, away = home + (rally["winningSide"] == "HOME"), away + (rally["winningSide"] == "AWAY")
    assert rules.is_final(set_number, home, away)


def test_the_first_serve_changes_sides_from_set_to_set():
    assert [rallies("FIXED1", number)[0]["servingSide"] for number in FIXED_SETS] == ["AWAY", "HOME", "AWAY", "HOME"]


def test_the_fixed_camera_labels_say_where_a_winner_comes_from():
    stated = {}
    for rally in labels("FIXED1")["rallies"]:
        assert rally["observationStatus"] == "OBSERVED" and rally["startBoundaryStatus"] == "SURE", rally["rallyId"]
        assert rally["endBoundaryStatus"] in ("SURE", "ESTIMATE"), rally["rallyId"]
        stated.setdefault(rally["winnerEvidence"], []).append(rally["rallyId"])
    assert {evidence: len(found) for evidence, found in stated.items()} == {"SCOREBOARD": 155, "VIDEO": 17, "RULE_CONSTRAINT": 3}
    assert stated["RULE_CONSTRAINT"] == ["FIXED1-S1-P30", "FIXED1-S2-P29", "FIXED1-S4-P44"]
    estimated = [sum(rally["endBoundaryStatus"] == "ESTIMATE" for rally in rallies("FIXED1", number)) for number in FIXED_SETS]
    assert estimated == [22, 31, 16, 10]


@pytest.mark.parametrize("set_number", FIXED_SETS)
def test_check_result_can_read_the_score_of_one_set(set_number):
    document, played = fixed_set_file(set_number), rallies("FIXED1", set_number)
    result = official.read_result(document, today=date(2026, 12, 23))
    assert result.video_id == "FIXED1" == labels("FIXED1")["videoId"]
    # One file for one set: check-result refuses a match that nobody won, and this one stands at 2-2.
    assert result.rules == official.Rules(1, 25, 25) and document["videoHoldsWholeMatch"] is False
    (only,) = document["sets"]
    assert (only["home"], only["away"]) == FIXED_SETS[set_number] and only["points"] is None
    # The noted interval of the set is the first serve and the last dead ball of the labels.
    assert (only["startMs"], only["endMs"]) == (played[0]["startMs"], played[-1]["endMs"])


def test_no_file_claims_a_result_of_the_fixed_camera_match():
    won = [home > away for home, away in FIXED_SETS.values()]
    assert won.count(True) == won.count(False) == 2 < official.Rules().sets_to_win
    assert sorted(path.name for path in FIXED.glob("*.official.json")) == [f"FIXED1_set{number}.official.json" for number in FIXED_SETS]
    assert "maçın sonucunu yazmaz" in (FIXED / "README.md").read_text(encoding="utf-8")
