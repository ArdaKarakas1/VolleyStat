"""The label files and official results of the first measurement stay valid.

The tests read small text files only. They need no video and no network, and they do
not measure the segmenter: measurements/tv_2009_2010/README.md has the commands for that.
"""
import json
from datetime import date
from pathlib import Path

import pytest

from volleystat_ml import cli, official

FOLDER = Path(__file__).resolve().parent.parent / "measurements" / "tv_2009_2010"
FILES = {"M2009": ("M2009.labels.json", 4_652_060), "M2010": ("M2010_set3.labels.json", 6_335_350)}
UNSURE = {"OUTER_LIMIT", "ESTIMATE"}


def labels(video):
    return json.loads((FOLDER / FILES[video][0]).read_text(encoding="utf-8"))


def rallies(video, set_number):
    return [rally for rally in labels(video)["rallies"] if rally["setNumber"] == set_number]


def official_file(video):
    return json.loads((FOLDER / f"{video}.official.json").read_text(encoding="utf-8"))


@pytest.mark.parametrize("video", FILES)
def test_validate_labels_accepts_the_file(video, capsys):
    name, duration_ms = FILES[video]
    assert cli.main(["validate-labels", str(FOLDER / name), "--duration-ms", str(duration_ms)]) == 0
    assert capsys.readouterr().out.strip().endswith(": valid")


def test_the_files_hold_the_stated_number_of_rallies():
    assert [len(rallies("M2009", number)) for number in (1, 2, 3)] == [37, 46, 18]
    assert len(labels("M2009")["rallies"]) == 101
    assert len(rallies("M2010", 3)) == len(labels("M2010")["rallies"]) == 40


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
                unsure.append(side)
        assert bool(unsure) == bool(rally["uncertaintyReason"]), rally["rallyId"]


@pytest.mark.parametrize("video", FILES)
def test_no_label_claims_that_a_person_confirmed_it(video):
    for rally in labels(video)["rallies"]:
        assert rally["reviewStatus"] == "UNREVIEWED"
        assert "groundTruthStatus" not in rally


@pytest.mark.parametrize("video", FILES)
def test_check_result_can_read_the_official_file(video):
    result = official.read_result(official_file(video), today=date(2026, 12, 23))
    assert result.video_id == video == labels(video)["videoId"]
