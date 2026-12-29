"""The label files and official results of the first measurement stay valid.

The tests read small text files only. They need no video and no network, and they do
not measure the segmenter: measurements/tv_2009_2010/README.md has the commands for that.
"""
import hashlib
import json
from datetime import date
from pathlib import Path

import pytest

from volleystat_ml import cli, official

FOLDER = Path(__file__).resolve().parent.parent / "measurements" / "tv_2009_2010"
FILES = {"M2009": ("M2009.labels.json", 4_652_060), "M2010": ("M2010_set3.labels.json", 6_335_350)}
UNSURE = {"OUTER_LIMIT", "ESTIMATE"}
SCORES = {"M2009": [(12, 25), (21, 25), (18, 25)], "M2010": [(25, 15), (14, 25), (15, 25), (18, 25)]}
# Rallies whose winner was taken from the side that serves next, not from the picture.
NEXT_SERVER = {("M2009", 1): [3, 4, 6, 7, 9, 10], ("M2009", 2): list(range(40, 46)), ("M2010", 3): list(range(1, 40))}
# The numbers in README.md hold for these bytes. Whoever changes a label on purpose runs its
# commands again, corrects the documents and writes the new sum here.
SHA256 = {
    "M2009.labels.json": "b2a80a59c6c6d63eb7fff723a5dc8edae5903673349d95e0d13cf144ebc36aaa",
    "M2009.official.json": "2c3ab4beac9aba15b233153ee40584b8eba33c2f0b6a0d6fc6aa1e7fbe07c14f",
    "M2010.official.json": "6ba5ea7eb412a8c135bc703b5184aa116b2ab957c3df7607c0a25f82b1bc7a77",
    "M2010_set3.labels.json": "acc44077e227941d3a9112b6e3d28771dc6342e7c2dd177af450101c265b9904",
}


def labels(video):
    return json.loads((FOLDER / FILES[video][0]).read_text(encoding="utf-8"))


def rallies(video, set_number):
    return [rally for rally in labels(video)["rallies"] if rally["setNumber"] == set_number]


def official_file(video):
    return json.loads((FOLDER / f"{video}.official.json").read_text(encoding="utf-8"))


@pytest.mark.parametrize("name", SHA256)
def test_the_file_is_the_one_the_numbers_were_made_with(name):
    # A checkout may turn the line ends into CRLF; the numbers do not depend on that.
    content = (FOLDER / name).read_bytes().replace(b"\r\n", b"\n")
    assert hashlib.sha256(content).hexdigest() == SHA256[name]


@pytest.mark.parametrize("video", FILES)
def test_validate_labels_accepts_the_file(video, capsys):
    name, duration_ms = FILES[video]
    assert cli.main(["validate-labels", str(FOLDER / name), "--duration-ms", str(duration_ms)]) == 0
    assert capsys.readouterr().out.strip().endswith(": valid")


def test_the_files_hold_the_stated_number_of_rallies():
    assert [len(rallies("M2009", number)) for number in (1, 2, 3)] == [37, 46, 18]
    assert len(labels("M2009")["rallies"]) == 101
    assert len(rallies("M2010", 3)) == len(labels("M2010")["rallies"]) == 40


@pytest.mark.parametrize("video", FILES)
def test_the_official_scores_are_the_published_ones(video):
    assert [(result["home"], result["away"]) for result in official_file(video)["sets"]] == SCORES[video]


@pytest.mark.parametrize("video", FILES)
def test_the_winner_of_a_rally_serves_the_next_one(video):
    played = labels(video)["rallies"]
    for rally, following in zip(played, played[1:]):
        if (following["setNumber"], following["sequence"]) == (rally["setNumber"], rally["sequence"] + 1):
            assert following["servingSide"] == rally["winningSide"], following["rallyId"]


def test_a_winner_that_was_not_seen_says_where_it_comes_from():
    stated = {}
    for video in FILES:
        for rally in labels(video)["rallies"]:
            assert rally["rallyId"] == f"{video}-S{rally['setNumber']}-P{rally['sequence']:02d}"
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
    readme = (FOLDER / "README.md").read_text(encoding="utf-8")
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


@pytest.mark.parametrize("video, both_sure", [("M2009", 75), ("M2010", 25)])
def test_the_stated_number_of_rallies_has_two_sure_borders(video, both_sure):
    borders = [(rally["startBoundaryStatus"], rally["endBoundaryStatus"]) for rally in labels(video)["rallies"]]
    assert borders.count(("SURE", "SURE")) == both_sure


@pytest.mark.parametrize("video", FILES)
def test_no_label_claims_that_a_person_confirmed_it(video):
    assert "No person confirmed these labels" in labels(video)["notes"]
    for rally in labels(video)["rallies"]:
        assert rally["reviewStatus"] == "UNREVIEWED"
        assert "groundTruthStatus" not in rally


@pytest.mark.parametrize("video", FILES)
def test_check_result_can_read_the_official_file(video):
    assert all(result["points"] is None for result in official_file(video)["sets"])
    result = official.read_result(official_file(video), today=date(2026, 12, 23))
    assert result.video_id == video == labels(video)["videoId"]
