"""Tests of the comparison of a rally list with a scout file. Every rally here is made up."""
import random

import pytest

from scout_files import Match, full_match, line
from volleystat_ml import scout_check
from volleystat_ml.official import Rally as Prediction
from volleystat_ml.scout import AWAY, HOME, Rally, Scout, SetScore, Stretch, read
from volleystat_ml.scout_check import AFTER, BEFORE, BETWEEN, EXTRA, FOUND, JOINED, MISSED, NOT_COMPARED, SPLIT, UNCLEAR, compare, look_for_shift


def scouted(*rallies, stretches=()):
    """A scout file with rallies of (serve, last contact, point written) in seconds and optionally the set."""
    counts = {}
    made = []
    for number, (start, last, written, *rest) in enumerate(rallies):
        set_number = rest[0] if rest else 1
        counts[set_number] = counts.get(set_number, 0) + 1
        made.append(Rally(set_number, counts[set_number], number + 1, start, last, written, HOME, HOME))
    return Scout(tuple(made), tuple(SetScore(number, count, 0) for number, count in counts.items()), tuple(stretches), (), 0, 0)


def spans(*pairs):
    return [Prediction(start, end) for start, end in pairs]


def statuses(comparison):
    return [row.status for row in comparison.rows], [seen.status for seen in comparison.seen]


# Three rallies: 100 to 110 s, 140 to 141 s (a serve error) and 170 to 185 s.
THREE = scouted((100, 110, 114), (140, 140, 143), (170, 185, 190))


# --- pairing ------------------------------------------------------------------------------

def test_a_right_analysis_finds_every_rally():
    result = compare(THREE, spans((100_200, 111_000), (140_400, 142_000), (171_500, 187_000)))
    assert statuses(result) == ([FOUND] * 3, [FOUND] * 3)
    assert result.start_errors() == [200, 400, 1_500]
    assert result.checks() == {"rallies": True, "extra predictions": True, "starts": True, "ends": True} and result.agrees


def test_the_order_of_the_predictions_in_the_file_does_not_matter():
    predictions = spans((100_200, 111_000), (140_400, 142_000), (171_500, 187_000), (200_000, 210_000))
    assert compare(THREE, predictions[::-1]) == compare(THREE, predictions)


@pytest.mark.parametrize("prediction, status", [
    # One second of the time from the serve to the last contact is enough, less is not.
    ((110_000, 130_000), FOUND), ((110_001, 130_000), MISSED), ((90_000, 101_000), FOUND), ((90_000, 100_999), MISSED),
    # So is a start within two seconds of the serve, if the prediction ends after the serve.
    ((98_000, 100_001), FOUND), ((97_999, 100_001), MISSED), ((98_000, 100_000), MISSED), ((102_000, 102_300), FOUND),
    ((102_001, 102_300), MISSED),
])
def test_what_touches_a_rally(prediction, status):
    result = compare(scouted((100, 110, 114)), spans(prediction))
    assert statuses(result) == ([status], [FOUND if status == FOUND else EXTRA])


def test_the_whole_second_of_the_file_counts_for_a_serve_error():
    """The serve can have been struck at 140.9 s, and the file says 140."""
    result = compare(scouted((140, 140, 143)), spans((141_900, 143_500)))
    assert statuses(result) == ([FOUND], [FOUND]) and result.start_errors() == [1_900]
    assert statuses(compare(scouted((140, 140, 143)), spans((142_000, 143_500)))) == ([FOUND], [FOUND])
    assert statuses(compare(scouted((140, 140, 143)), spans((142_001, 143_500)))) == ([MISSED], [EXTRA])


def test_a_rally_in_two_joined_predictions_belongs_to_the_one_that_covers_more():
    """Both predictions are the ones of a neighbour, so none is left for the rally between them."""
    for border, covers in ((144_000, 1), (146_000, 0)):
        match = scouted((100, 120, 124), (140, 149, 154), (170, 190, 194))
        predictions = spans((100_000, border), (border + 1, 191_000))
        result = compare(match, predictions)
        assert statuses(result) == ([JOINED] * 3, [JOINED] * 2)
        assert [row.prediction for row in result.rows] == [predictions[0], predictions[covers], predictions[1]]


def test_what_follows_the_last_contact_does_not_find_the_rally():
    """An analyzer that reports the celebrations overlaps every rally up to its point line. It found none."""
    result = compare(THREE, spans((111_200, 125_000), (143_100, 150_000), (186_500, 195_000)))
    assert statuses(result) == ([MISSED] * 3, [EXTRA] * 3)
    assert [seen.after_last_contact for seen in result.seen] == [True, True, True]
    # The second of the last contact ends at 111 s.
    assert [seen.after_last_contact for seen in compare(THREE, spans((111_000, 125_000))).seen] == [True]


def test_one_prediction_over_two_rallies_joins_them():
    result = compare(THREE, spans((100_000, 142_000), (170_000, 186_000)))
    assert statuses(result) == ([JOINED, JOINED, FOUND], [JOINED, FOUND])
    assert [row.prediction for row in result.rows][:2] == spans((100_000, 142_000)) * 2
    # A joined rally has no start of its own.
    assert [row.start_error_ms for row in result.rows] == [None, None, 0]
    assert result.checks()["rallies"] is False


def test_several_predictions_in_one_rally_split_it():
    result = compare(THREE, spans((100_000, 111_000), (140_000, 142_000), (170_000, 174_000), (176_000, 180_000), (181_000, 186_000)))
    assert statuses(result) == ([FOUND, FOUND, SPLIT], [FOUND, FOUND, SPLIT, SPLIT, SPLIT])
    # The one that covers most of the rally is named.
    assert result.rows[2].prediction == Prediction(181_000, 186_000) and result.rows[2].start_error_ms is None


def test_a_prediction_that_runs_into_the_next_rally_does_not_join_it_when_that_one_has_its_own():
    result = compare(THREE, spans((100_000, 141_200), (141_300, 144_000), (170_000, 186_000)))
    assert statuses(result) == ([FOUND] * 3, [FOUND] * 3)


def test_no_prediction_is_used_twice():
    """The long prediction covers all three rallies. The rally in the middle has another one, and it takes that."""
    result = compare(THREE, spans((100_000, 140_000), (140_100, 200_000)))
    assert statuses(result) == ([FOUND, JOINED, JOINED], [FOUND, JOINED])
    everything = compare(THREE, spans((0, 300_000)))
    assert statuses(everything) == ([JOINED] * 3, [JOINED])
    assert (everything.count(FOUND), everything.predicted(JOINED)) == (0, 1)


def test_the_pairing_shares_as_much_time_as_possible():
    """The first prediction touches the first rally for a second and covers the second one. Pairing it with
    the first rally would give one more pair and two starts that are far off."""
    result = compare(scouted((100, 110, 114), (120, 130, 134)), spans((110_000, 129_000), (129_500, 134_000)))
    assert statuses(result) == ([JOINED, JOINED], [JOINED, SPLIT])
    # The second prediction is a piece of the second rally, and that one is joined as well.
    document = result.to_dict()
    assert (document["total"]["split"], document["predictions"]["split"]) == (0, 1)
    assert (document["predictions"]["splitRallies"], document["predictions"]["splitRalliesAlsoJoined"]) == (1, 1)
    alone = compare(THREE, spans((100_000, 104_000), (105_000, 111_000), (140_000, 142_000), (170_000, 186_000))).to_dict()["predictions"]
    assert (alone["split"], alone["splitRallies"], alone["splitRalliesAlsoJoined"]) == (2, 1, 0)


def test_every_rally_and_every_prediction_is_counted_once():
    chance = random.Random(3)
    match = read(full_match().data())
    for _ in range(20):
        edges = sorted(chance.sample(range(0, 9_000_000, 100), 300))
        result = compare(match, spans(*zip(edges[::2], edges[1::2])))
        assert sum(result.count(status) for status in (FOUND, JOINED, SPLIT, MISSED, NOT_COMPARED)) == 206 == len(result.rows)
        assert sum(result.predicted(status) for status in (FOUND, JOINED, SPLIT, EXTRA, UNCLEAR)) == 150 == len(result.seen)
        assert result.count(FOUND) == result.predicted(FOUND)
        used = [row.prediction for row in result.rows if row.status in (FOUND, SPLIT)]
        assert len(set(used)) == len(used)
        assert all((seen.where is None) == (seen.status != EXTRA) for seen in result.seen)


def test_no_prediction_misses_everything():
    result = compare(THREE, [])
    assert statuses(result) == ([MISSED] * 3, []) and result.start_errors() == []
    document = result.to_dict()
    # No start was compared, so there is no error: null and not 0.
    assert document["startError"] == {"compared": 0, "medianAbsMs": None, "p90AbsMs": None, "medianMs": None, "fileResolutionMs": 1000,
                                      "within1000Ms": None, "within2000Ms": None}
    assert document["ends"] is None and document["total"]["medianStartErrorMs"] is None
    assert document["winners"]["notCompared"] == "no rally was found"
    assert result.checks() == {"rallies": False, "extra predictions": True}


# --- predictions without a rally ----------------------------------------------------------

def test_extra_predictions_are_placed():
    match = scouted((100, 110, 114, 1), (140, 145, 150, 1), (400, 410, 415, 2), (450, 455, 460, 2))
    result = compare(match, spans((10_000, 20_000), (120_000, 130_000), (200_000, 210_000), (420_000, 430_000), (500_000, 510_000)))
    assert [seen.where for seen in result.seen] == [BEFORE, 1, BETWEEN, 2, AFTER]
    document = result.to_dict()
    assert [entry["extra"] for entry in document["sets"]] == [1, 1] and document["total"]["extra"] == 5
    assert document["predictions"]["extraOutsideSets"] == {"beforeFirstServe": 1, "betweenSets": 1, "afterLastPoint": 1}


def test_a_prediction_where_the_file_is_silent_is_not_called_wrong():
    match = scouted((100, 110, 114), (200, 210, 214), stretches=[Stretch(None, 100), Stretch(114, 160), Stretch(214, None)])
    result = compare(match, spans((50_000, 60_000), (100_000, 111_000), (130_000, 140_000), (159_001, 170_000), (200_000, 211_000), (300_000, 310_000)))
    assert statuses(result)[1] == [UNCLEAR, FOUND, UNCLEAR, EXTRA, FOUND, UNCLEAR]
    assert result.checks()["extra predictions"] is False
    # A short prediction counts with all of its length.
    assert statuses(compare(match, spans((130_000, 130_500), (159_600, 160_100))))[1] == [UNCLEAR, EXTRA]
    # The offset moves the stretches as well.
    assert statuses(compare(match, spans((160_001, 171_000)), 1_000))[1] == [EXTRA]
    assert statuses(compare(match, spans((160_000, 171_000)), 1_000))[1] == [UNCLEAR]


def test_a_rally_without_a_start_is_not_compared_and_not_missed():
    match = Scout((Rally(1, 1, 1, 100, 110, 114, HOME, HOME), Rally(1, 2, 2, None, None, 150, HOME, HOME)), (SetScore(1, 2, 0),),
                  (Stretch(114, 150),), (), 0, 0)
    result = compare(match, spans((100_000, 111_000), (130_000, 140_000)))
    assert statuses(result) == ([FOUND, NOT_COMPARED], [FOUND, UNCLEAR]) and result.agrees
    assert result.csv_rows()[1] == [1, 2, "", "", "NOT_COMPARED", "", "", "", HOME]


def test_an_extra_prediction_belongs_to_a_set_up_to_its_last_point():
    """The last contact of set 1 is at 145 s and its last point at 150 s."""
    match = scouted((100, 110, 114, 1), (140, 145, 150, 1), (400, 410, None, 2))
    result = compare(match, spans((147_000, 150_500), (150_600, 151_400), (151_500, 152_000), (411_100, 411_400)))
    assert [seen.where for seen in result.seen] == [1, 1, BETWEEN, AFTER]


def test_the_place_of_a_prediction_is_exact_at_any_size():
    far = 10**320
    result = compare(THREE, [*spans((100_000, 111_000)), Prediction(300_000, far), Prediction(far + 1, far + 2)])
    assert [seen.where for seen in result.seen] == [None, AFTER, AFTER]
    # The middle of the first one is half a millisecond in front of the first serve.
    assert [seen.where for seen in compare(THREE, spans((90_000, 90_999), (99_000, 99_999))).seen] == [BEFORE, BEFORE]
    match = scouted((100, 110, 114, 1), (400, 410, 415, 2))
    assert [seen.where for seen in compare(match, spans((114_990, 115_010))).seen] == [1]
    assert [seen.where for seen in compare(match, spans((114_990, 115_011))).seen] == [BETWEEN]


def test_what_starts_in_the_second_of_the_point_line_still_follows_the_last_contact():
    result = compare(THREE, spans((114_999, 116_000), (144_000, 145_000)))
    assert [seen.after_last_contact for seen in result.seen] == [True, False]


# --- files with lines that are missing or have no time -------------------------------------

def perfect(match):
    """What an analysis reports that finds every rally from its serve to a second after its last contact."""
    return spans(*((rally["start"] * 1_000 + 300, (rally["last"] + 2) * 1_000) for rally in match.rallies))


def joining(match, index):
    """The same analysis, except that it runs from this rally on into the next one."""
    good = perfect(match)
    return [*good[:index], Prediction(good[index].start_ms, good[index + 1].end_ms), *good[index + 2:]]


def test_a_missing_point_line_blames_the_file_and_not_the_analysis():
    match = Match("HAHH", "HHH")
    good, joined = perfect(match), joining(match, 1)
    del match.lines[match.rallies[1]["point"]:match.rallies[1]["point"] + 2]
    result = compare(read(match.data()), good)
    assert result.agrees and (result.count(FOUND), result.predicted(UNCLEAR)) == (6, 1)
    # The analysis that did join the two rallies does not get away with it.
    result = compare(read(match.data()), joined)
    assert not result.agrees and result.checks()["starts"] is False


def test_many_missing_point_lines_blame_the_file_and_not_the_analysis():
    match = full_match()
    good = perfect(match)
    gone = [index for index, (rally, after) in enumerate(zip(match.rallies, match.rallies[1:]))
            if index % 5 == 0 and rally["set"] == after["set"] and index]
    for index in reversed(gone):
        del match.lines[match.rallies[index]["point"]:match.rallies[index]["point"] + 2]
    result = compare(read(match.data()), good)
    assert len(gone) > 30 and result.agrees
    assert (result.count(FOUND), result.predicted(UNCLEAR), len(result.rows)) == (206 - len(gone), len(gone), 206 - len(gone))


def test_lines_missing_through_the_next_serve_blame_nobody():
    match = full_match()
    good, joined = perfect(match), joining(match, 20)
    del match.lines[match.rallies[20]["serve"] + 1:match.rallies[21]["serve"] + 1]
    result = compare(read(match.data()), good)
    assert result.agrees and (result.count(FOUND), result.count(NOT_COMPARED), result.predicted(UNCLEAR)) == (204, 1, 2)
    result = compare(read(match.data()), joined)
    assert (result.count(FOUND), result.count(NOT_COMPARED), result.predicted(UNCLEAR)) == (204, 1, 1)


def test_two_sides_that_serve_first_in_a_set_blame_nobody():
    match = Match("HAHH", "HHH")
    good, joined = perfect(match), joining(match, 0)
    match.lines.insert(match.rallies[0]["serve"], line("a05SM-", 1, 34))
    result = compare(read(match.data()), good)
    assert result.agrees and (result.count(FOUND), result.count(NOT_COMPARED), result.predicted(UNCLEAR)) == (6, 1, 1)
    assert not compare(read(match.data()), joined).agrees


def untimed(match, keep=lambda rally: False):
    """Take the second from every line between a serve and its point."""
    for rally in match.rallies:
        for index in range(rally["serve"] + 1, rally["point"]):
            if not keep(rally):
                match.change(index, second="")
    return read(match.data())


def test_contacts_without_a_second_do_not_make_a_late_analysis_miss_the_rallies():
    match = full_match()
    good = perfect(match)
    late = [Prediction(entry.start_ms + 2_400, entry.end_ms) for entry in good if entry.end_ms > entry.start_ms + 2_400]
    timed = compare(read(match.data()), late)
    assert (timed.count(FOUND), timed.count(MISSED), timed.predicted(EXTRA)) == (144, 62, 40)
    scout_file = untimed(match)
    result = compare(scout_file, late)
    assert (result.count(FOUND), result.predicted(EXTRA)) == (0, 0)
    assert result.predicted(UNCLEAR) == len(late) == 184 and result.count(UNCLEAR) + result.count(MISSED) == 206
    assert not any(seen.after_last_contact for seen in result.seen)
    # No prediction starts near a serve, whatever it found, so the starts differ.
    assert result.checks()["starts"] is False and result.start_errors() == []
    right = compare(scout_file, good)
    assert right.agrees and right.count(FOUND) == 206
    counted = right.to_dict()["ends"]
    assert counted["lastContactUnknown"] == sum(rally.last_contact_s is None for rally in scout_file.rallies) > 150


def test_a_rally_of_unknown_length_is_missed_only_when_nothing_lies_in_it():
    """The serve is at 100 s, the last contact has no second, and the point was written at 112 s or has no second either."""
    def rows(written, *predictions):
        match = scouted((100, None, written), (140, 150, 154), stretches=[Stretch(100, written or 140)])
        result = compare(match, spans(*predictions, (140_000, 151_000)))
        return statuses(result)[0][0], statuses(result)[1][0], result.checks()["rallies"]

    assert rows(112, (101_900, 110_000)) == (FOUND, FOUND, True)
    assert rows(112, (102_700, 110_000)) == (UNCLEAR, UNCLEAR, True)
    assert rows(112, (111_000, 116_000)) == (UNCLEAR, UNCLEAR, True)
    assert rows(112, (111_001, 116_000)) == (MISSED, EXTRA, False)
    assert rows(112, (111_100, 111_900)) == (UNCLEAR, UNCLEAR, True)
    assert rows(None, (111_001, 116_000)) == (UNCLEAR, UNCLEAR, True)
    assert rows(None, (70_000, 80_000)) == (MISSED, EXTRA, False)
    # The prediction of the next rally starts early. It is not a trace of this one.
    match = scouted((100, None, None), (140, 150, 154), stretches=[Stretch(100, 140)])
    assert statuses(compare(match, spans((138_500, 151_000)))) == ([MISSED, FOUND], [FOUND])
    # Nor is one that follows the next serve, or one that lies in the time of the point and not of the contacts.
    assert statuses(compare(match, spans((140_000, 151_000), (170_000, 180_000)))) == ([MISSED, FOUND], [FOUND, EXTRA])
    match = scouted((100, None, 112), (140, 150, 154), stretches=[Stretch(100, 112)])
    [extra] = compare(match, spans((111_001, 116_000))).seen
    assert (extra.status, extra.after_last_contact) == (EXTRA, False)
    # The offset moves the rally of unknown length with its limits.
    assert statuses(compare(match, spans((152_700, 160_000), (190_000, 201_000)), 50_000)) == ([UNCLEAR, FOUND], [UNCLEAR, FOUND])
    last = Scout((Rally(1, 1, 1, 100, None, None, HOME, HOME),), (SetScore(1, 1, 0),), (Stretch(100, None),), (), 0, 0)
    assert statuses(compare(last, spans((900_000, 910_000)))) == ([UNCLEAR], [UNCLEAR])
    assert compare(last, spans((900_000, 910_000))).csv_rows() == [[1, 1, "0:01:40", 100_000, "UNCLEAR", "", "", "", HOME]]
    assert compare(last, spans((900_000, 910_000))).to_dict()["sets"][0]["unclear"] == 1
    assert statuses(compare(last, [])) == ([MISSED], [])
    assert scout_check.outside_video(last, 0, 99_000) == (0, 0) and scout_check.outside_video(last, 0, 98_999) == (0, 1)


def test_a_jump_of_the_clock_hides_neither_a_false_alarm_nor_a_missed_rally():
    match = full_match()
    number, rally = next((index, rally) for index, rally in enumerate(match.rallies) if index > 60 and rally["point"] - rally["serve"] > 6)
    good = perfect(match)
    for index in range(rally["serve"] + 3, len(match.lines)):
        text = match.lines[index].split(";")[12]
        if text:
            match.change(index, second=int(text) + 600)
    good = [*good[:number + 1], *(Prediction(entry.start_ms + 600_000, entry.end_ms + 600_000) for entry in good[number + 1:])]
    hole = spans(*((rally["last"] * 1_000 + 20_000 + 100_000 * index, rally["last"] * 1_000 + 30_000 + 100_000 * index) for index in range(5)))
    result = compare(read(match.data()), good + hole)
    assert (result.count(FOUND), result.predicted(UNCLEAR), result.predicted(SPLIT)) == (206, 5, 0)
    result = compare(read(match.data()), [*good[:number], *good[number + 1:], hole[0]])
    assert (result.count(FOUND), result.count(UNCLEAR), result.predicted(UNCLEAR)) == (205, 1, 1) and not result.agrees


def test_predictions_after_a_match_whose_table_names_sets_without_points_are_extra():
    match = Match("HAHH", "HHH")
    end = match.rallies[-1]["written"] * 1_000
    data = match.data().replace(b"[3PLAYERS-H]", b"True;0-0;0-0;0-0;0-0;0;\r\n" * 3 + b"[3PLAYERS-H]")
    result = compare(read(data), perfect(match) + spans(*((end + 60_000 * index, end + 60_000 * index + 20_000) for index in range(1, 6))))
    assert (result.predicted(EXTRA, AFTER), result.predicted(UNCLEAR)) == (5, 0) and not result.agrees


# --- errors, ends, sides ------------------------------------------------------------------

def test_start_errors_are_counted_against_both_limits():
    match = scouted(*((100 + 30 * index, 110 + 30 * index, 113 + 30 * index) for index in range(5)))
    result = compare(match, spans(*((100_000 + 30_000 * index + error, 111_000 + 30_000 * index) for index, error in enumerate(
        (-1_000, 1_001, -2_000, 2_001, 0)))))
    start = result.to_dict()["startError"]
    assert (start["within1000Ms"], start["within2000Ms"], start["compared"]) == (2, 4, 5)
    assert (start["medianMs"], start["medianAbsMs"], start["p90AbsMs"]) == (0.0, 1_001.0, pytest.approx(2_000.6))
    assert result.checks() == {"rallies": True, "extra predictions": True, "starts": False, "ends": True}


def test_the_ends_say_only_what_the_file_proves():
    match = scouted((100, 110, 114), (140, 150, 154), (180, 190, 194), (220, 230, 234), (260, 270, None))
    result = compare(match, spans((100_000, 109_999), (140_000, 150_000), (180_000, 195_000), (220_000, 235_001), (260_000, 290_000)))
    assert result.to_dict()["ends"] == {"beforeLastContact": 1, "afterPointWritten": 1, "between": 2, "pointTimeUnknown": 1,
                                        "lastContactUnknown": 0, "beyondTolerance": 0, "toleranceMs": 2_000}
    # The scout types a contact a moment after it, so an end that is wrong by a millisecond does not decide.
    assert result.agrees


@pytest.mark.parametrize("end, beyond", [(108_000, 0), (107_999, 1), (117_000, 0), (117_001, 1)])
def test_an_end_that_is_proven_wrong_by_more_than_the_tolerance_decides(end, beyond):
    """The last contact is in second 110, and the point was written in second 114."""
    result = compare(scouted((100, 110, 114)), spans((100_000, end)))
    assert statuses(result)[0] == [FOUND] and result.ends()["beyondTolerance"] == beyond
    assert result.checks()["ends"] is not bool(beyond) and result.agrees is not bool(beyond)
    # The offset moves both limits.
    assert compare(scouted((100, 110, 114)), spans((105_000, end + 5_000)), 5_000).ends() == result.ends()


def test_an_end_is_compared_only_with_what_the_file_tells():
    match = scouted((100, None, 114), (140, 150, None), (180, None, None), stretches=[Stretch(100, 114), Stretch(180, None)])
    result = compare(match, spans((100_000, 100_500), (140_000, 170_000), (180_000, 900_000)))
    assert result.to_dict()["ends"] == {"beforeLastContact": 0, "afterPointWritten": 0, "between": 0, "pointTimeUnknown": 2,
                                        "lastContactUnknown": 1, "beyondTolerance": 0, "toleranceMs": 2_000}
    assert compare(match, spans((100_000, 118_000), (140_000, 147_000))).ends()["beyondTolerance"] == 2
    # A file that knows neither limit of any found rally leaves nothing to compare.
    assert "ends" not in compare(match, spans((180_000, 900_000))).checks()
    # One of the two limits is enough.
    assert compare(match, spans((100_000, 118_000))).checks()["ends"] is False
    assert compare(match, spans((140_000, 147_000))).checks()["ends"] is False


def test_a_blip_at_every_serve_and_one_unbroken_rally_do_not_agree():
    blips = spans(*((rally.start_s * 1_000, rally.start_s * 1_000 + 1) for rally in FULL.rallies))
    result = compare(FULL, blips)
    assert result.count(FOUND) == 206 and result.ends()["beyondTolerance"] > 100 and not result.agrees
    starts = [rally.start_s * 1_000 for rally in FULL.rallies]
    result = compare(FULL, spans(*zip(starts, [*(start - 1 for start in starts[1:]), starts[-1] + 60_000])))
    assert result.count(FOUND) == 206 and result.ends()["afterPointWritten"] == 206 and not result.agrees
    assert [name for name, agrees in result.checks().items() if not agrees] == ["ends"]


def test_winners_of_a_person_and_of_the_analyzer_are_counted_apart():
    match = scouted(*((100 + 30 * index, 110 + 30 * index, 113 + 30 * index) for index in range(5)))
    match = Scout((*match.rallies, Rally(1, 6, 6, 250, 260, 263, HOME, None)), (SetScore(1, 6, 0),), (), (), 0, 0)
    sides = [(HOME, True), (AWAY, True), (HOME, False), (None, False), (HOME, False), (HOME, False)]
    result = compare(match, [Prediction(100_000 + 30_000 * index, 111_000 + 30_000 * index, side, person)
                             for index, (side, person) in enumerate(sides)])
    winners = result.to_dict()["winners"]
    assert winners == {"fromPerson": {"agree": 1, "compared": 2}, "fromAnalyzer": {"agree": 2, "compared": 2}, "notPredicted": 1,
                       "inDoubtInScoutFile": 1, "notCompared": None}
    assert result.checks()["winners"] is False


def test_winners_of_joined_and_split_rallies_are_not_compared():
    predictions = [Prediction(100_000, 142_000, AWAY), Prediction(170_000, 176_000, AWAY), Prediction(177_000, 186_000, AWAY)]
    assert compare(THREE, predictions).to_dict()["winners"]["notCompared"] == "no rally was found"


def test_servers_are_compared_only_where_the_prediction_names_one():
    without = compare(THREE, spans((100_000, 111_000)))
    assert without.to_dict()["servers"] == {"fromPerson": None, "fromAnalyzer": None, "notPredicted": 1, "inDoubtInScoutFile": 0,
                                            "notCompared": "the predictions name no server"}
    assert "servers" not in without.checks()
    named = compare(THREE, [Prediction(100_000, 111_000, server=HOME), Prediction(140_000, 142_000, server=AWAY), *spans((170_000, 186_000))])
    assert named.to_dict()["servers"]["fromAnalyzer"] == {"agree": 1, "compared": 2} and named.checks()["servers"] is False


def test_a_server_is_never_said_to_come_from_a_person():
    """A person chooses winners. Whoever serves was named by the analyzer, whoever chose the winner."""
    result = compare(THREE, [Prediction(100_000, 111_000, HOME, True, HOME), Prediction(140_000, 142_000, AWAY, True, AWAY)])
    assert result.sides("winner")[:2] == ((1, 2), None) and result.sides("server")[:2] == (None, (1, 2))


def test_a_winner_that_the_file_leaves_in_doubt_is_no_disagreement():
    match = Scout((Rally(1, 1, 1, 100, 110, 114, None, None),), (SetScore(1, 1, 0),), (), (), 0, 0)
    result = compare(match, [Prediction(100_000, 111_000, HOME, server=HOME)])
    assert result.agrees and result.to_dict()["winners"]["notCompared"] == "the scout file leaves the winner of these rallies in doubt"


# --- the offset ---------------------------------------------------------------------------

def test_the_offset_moves_the_file_and_not_the_predictions():
    predictions = spans((105_200, 116_000), (145_400, 147_000), (176_500, 192_000))
    result = compare(THREE, predictions, 5_000)
    assert [row.start_ms for row in result.rows] == [105_000, 145_000, 175_000] and result.start_errors() == [200, 400, 1_500]
    assert result.to_dict()["ends"]["between"] == 3
    assert [seen.prediction for seen in result.seen] == predictions


def test_rallies_outside_the_video_are_counted():
    assert scout_check.outside_video(THREE, 0, None) == (0, 0)
    # A second on each side is the resolution of the file.
    assert scout_check.outside_video(THREE, -101_000, 184_000) == (0, 0)
    assert scout_check.outside_video(THREE, -101_001, 184_000) == (1, 0)
    assert scout_check.outside_video(THREE, 0, 183_999) == (0, 1)
    assert scout_check.outside_video(THREE, 60_000, 184_000) == (0, 2)


def noisy(match, shift=0, seed=5, late=(-300, 900), keep=1.0):
    """What a good analysis reports for a match, on a video whose clock differs by `shift`."""
    chance = random.Random(seed)
    return [Prediction(max(rally.start_s * 1_000 + shift + chance.randint(*late), 0), (rally.last_contact_s + 2) * 1_000 + shift)
            for rally in match.rallies if chance.random() < keep]


FULL = read(full_match().data())


@pytest.mark.parametrize("seconds", [-39, -20, -3, 3, 5, 45, 600, 3_600])
def test_a_constant_shift_is_suggested_and_not_applied(seconds):
    predictions = noisy(FULL, seconds * 1_000)
    shift = look_for_shift(FULL, predictions, 0)
    assert (shift.offset_ms, shift.suggested_offset_ms, shift.suggested_fits, shift.serves) == (0, seconds * 1_000, 206, 206)
    assert shift.fits_elsewhere < 103 and shift.sets_against == ()
    assert compare(FULL, predictions).offset_ms == 0 and not compare(FULL, predictions).agrees
    assert compare(FULL, predictions, shift.suggested_offset_ms).agrees


def test_with_the_right_offset_nothing_points_to_another():
    for offset in (0, 5_000, 5_400, 60_000):
        shift = look_for_shift(FULL, noisy(FULL, offset), offset)
        assert (shift.suggested_offset_ms, shift.fits, shift.stands_out) == (None, 206, True)


def test_a_difference_below_the_resolution_of_the_file_is_no_shift():
    for seconds in (-1, 1):
        assert look_for_shift(FULL, noisy(FULL, seconds * 1_000), 0).suggested_offset_ms is None


def test_a_wrong_offset_is_named_as_wrong():
    shift = look_for_shift(FULL, noisy(FULL), 5_000)
    assert (shift.suggested_offset_ms, shift.fits, shift.stands_out) == (0, 0, False)


def test_a_mediocre_analysis_still_shows_its_shift():
    shift = look_for_shift(FULL, noisy(FULL, 12_000, keep=0.7), 0)
    assert shift.suggested_offset_ms == 12_000 and 103 <= shift.suggested_fits < 206


def test_an_analysis_of_another_match_gets_no_offset():
    """Among thousands of offsets some fit many starts by chance. None of them stands out."""
    other = read(full_match(seed=99, start=75).data())
    shift = look_for_shift(FULL, noisy(other), 0)
    assert (shift.suggested_offset_ms, shift.stands_out) == (None, False)
    assert shift.fits_elsewhere > 10


def test_an_analysis_that_reports_the_pauses_gets_no_offset():
    """A few seconds of offset would turn what follows a rally into the rally itself."""
    after = [Prediction(rally.last_contact_s * 1_000 + 1_500, (rally.written_s + 6) * 1_000) for rally in FULL.rallies]
    shift = look_for_shift(FULL, after, 0)
    assert (shift.suggested_offset_ms, shift.stands_out) == (None, False)


def test_a_match_with_an_even_rhythm_gives_no_offset():
    """Every rally starts 30 s after the one before it, so an offset of 30 s fits all but one of them too."""
    match = scouted(*((100 + 30 * index, 110 + 30 * index, 113 + 30 * index) for index in range(40)))
    shift = look_for_shift(match, noisy(match, 5_000), 0)
    assert (shift.suggested_offset_ms, shift.stands_out) == (None, False) and shift.fits_elsewhere >= 39


def test_a_handful_of_rallies_proves_no_offset():
    match = Scout(FULL.rallies[:9], FULL.sets[:1], (), (), 0, 0)
    assert look_for_shift(match, noisy(match, 5_000), 0).suggested_offset_ms is None
    match = Scout(FULL.rallies[:10], FULL.sets[:1], (), (), 0, 0)
    assert look_for_shift(match, noisy(match, 5_000), 0).suggested_offset_ms == 5_000


def cut_before(set_number):
    """A good analysis of a video whose clock is 5 s ahead of the file, and 70 s from this set on."""
    return [Prediction(entry.start_ms + 65_000 * (rally.set_number >= set_number), entry.end_ms + 65_000 * (rally.set_number >= set_number))
            for entry, rally in zip(noisy(FULL, 5_000), FULL.rallies)]


def test_a_video_that_was_cut_has_no_single_offset():
    # Only set 5 is behind the cut: most serves fit one offset, and the set that does not is named.
    shift = look_for_shift(FULL, cut_before(5), 0)
    assert (shift.suggested_offset_ms, shift.sets_against) == (5_000, (5,))
    # Two sets on one side and three on the other: neither offset is twice as good as the other.
    shift = look_for_shift(FULL, cut_before(4), 0)
    assert (shift.suggested_offset_ms, shift.stands_out) == (None, False) and shift.fits_elsewhere > 60


def test_a_set_that_does_not_follow_the_offset_in_use_is_named():
    """The file fits the video up to set 4, and the clock is a minute off in set 5. An added shift of 5 s
    makes no difference to that once it is given."""
    for offset in (0, 5_000):
        predictions = [Prediction(entry.start_ms + 60_000 * (rally.set_number == 5), entry.end_ms + 60_000 * (rally.set_number == 5))
                       for entry, rally in zip(noisy(FULL, offset), FULL.rallies)]
        shift = look_for_shift(FULL, predictions, offset)
        assert (shift.suggested_offset_ms, shift.stands_out, shift.sets_against_offset) == (None, True, (5,))
        assert shift.to_dict()["setsAgainstOffset"] == [5] and shift.to_dict()["setsAgainstSuggestion"] is None
    # Beside a suggestion both are given: set 5 fits the offset in use, and the others the suggested one.
    predictions = [Prediction(entry.start_ms + 60_000 * (rally.set_number < 5), entry.end_ms + 60_000 * (rally.set_number < 5))
                   for entry, rally in zip(noisy(FULL), FULL.rallies)]
    shift = look_for_shift(FULL, predictions, 0)
    assert (shift.suggested_offset_ms, shift.sets_against, shift.sets_against_offset) == (60_000, (5,), (1, 2, 3, 4))
    assert look_for_shift(FULL, noisy(FULL), 0).sets_against_offset == ()
    assert look_for_shift(FULL, [], 0).sets_against_offset == (1, 2, 3, 4, 5)


@pytest.mark.parametrize("size, named", [(4, ()), (5, (2,))])
def test_a_small_set_is_not_named(size, named):
    first, second = FULL.rallies[:40], FULL.rallies[45:45 + size]
    match = Scout((*first, *second), FULL.sets[:2], (), (), 0, 0)
    predictions = [Prediction(entry.start_ms + 60_000 * (rally.set_number == 2), entry.end_ms + 60_000 * (rally.set_number == 2))
                   for entry, rally in zip(noisy(match, 5_000), match.rallies)]
    shift = look_for_shift(match, predictions, 0)
    assert (shift.suggested_offset_ms, shift.sets_against) == (5_000, named)
    assert look_for_shift(match, predictions, 5_000).sets_against_offset == named


def test_exactly_half_of_a_set_is_enough():
    match = Scout((*FULL.rallies[:40], *FULL.rallies[45:51]), FULL.sets[:2], (), (), 0, 0)
    predictions = [entry for index, entry in enumerate(noisy(match)) if index < 43]
    assert look_for_shift(match, predictions, 0).sets_against_offset == ()
    assert look_for_shift(match, predictions[:-1], 0).sets_against_offset == (2,)


def test_a_suggestion_must_fit_far_more_serves_than_the_offset_in_use():
    """Every start is about 2 s late. An offset of 2 s fits all of them, and none fits more than two thirds."""
    late = look_for_shift(FULL, noisy(FULL, 2_000, late=(-800, 300)), 0)
    assert 3 * late.fits > 2 * 206 and (late.suggested_offset_ms, late.stands_out) == (None, True)
    late = look_for_shift(FULL, noisy(FULL, 2_000, late=(-500, 400)), 0)
    assert 206 / 2 < late.fits < 206 * 2 / 3 and late.suggested_offset_ms == 2_000


@pytest.mark.parametrize("early", [100, 0])
def test_a_shift_of_two_seconds_is_the_smallest_one(early):
    """At 2.0 s the starts fit no serve at the offset in use when they are a hair later than that."""
    predictions = [Prediction(entry.start_s * 1_000 + 2_001 - early, (entry.last_contact_s + 3) * 1_000) for entry in FULL.rallies]
    assert look_for_shift(FULL, predictions, 0).suggested_offset_ms == (None if early else 2_000)


def test_nine_serves_prove_no_offset_even_when_no_other_one_comes_near():
    """The pauses grow, so no far offset fits more than a few of these serves."""
    starts = [100 + 20 * index + 3 * index * index for index in range(10)]
    for count, suggested in ((9, None), (10, 5_000)):
        match = scouted(*((start, start + 5, start + 8) for start in starts[:count]))
        shift = look_for_shift(match, noisy(match, 5_000), 0)
        assert shift.fits_elsewhere <= 4 and shift.suggested_offset_ms == suggested


def test_an_offset_may_put_a_rally_a_second_outside_the_video():
    """That is the resolution of the file. Its first serve is at 40 s."""
    last = FULL.rallies[-1].last_contact_s
    late = noisy(FULL, 20_000, late=(0, 400))
    assert look_for_shift(FULL, late, 0, (last + 19) * 1_000).suggested_offset_ms == 20_000
    # One millisecond less, and the middle of the starts lies at an offset that is not allowed. The one next to it fits them too.
    assert look_for_shift(FULL, late, 0, (last + 19) * 1_000 - 1).suggested_offset_ms == 19_000
    for seconds in (-41, -42):
        assert look_for_shift(FULL, noisy(FULL, seconds * 1_000, late=(0, 400)), 0).suggested_offset_ms == -41_000


def test_an_offset_that_puts_a_rally_outside_the_video_is_not_looked_at():
    first, last = FULL.rallies[0].start_s, FULL.rallies[-1].last_contact_s
    late = noisy(FULL, 20_000)
    assert look_for_shift(FULL, late, 0, (last + 20) * 1_000).suggested_offset_ms == 20_000
    assert look_for_shift(FULL, late, 0, (last + 10) * 1_000).suggested_offset_ms is None
    early = [entry for entry in noisy(FULL, -(first + 30) * 1_000) if entry.start_ms > 0]
    assert look_for_shift(FULL, early, 0).suggested_offset_ms is None


def test_no_prediction_gives_no_shift():
    shift = look_for_shift(FULL, [], 0)
    assert (shift.fits, shift.fits_elsewhere, shift.suggested_offset_ms, shift.stands_out) == (0, 0, None, False)


def test_a_time_that_no_video_has_does_not_stop_the_search():
    """The rally list is only checked for its order, so a broken one can hold any whole number."""
    for far in (10**12, 10**30):
        shift = look_for_shift(FULL, [*noisy(FULL, 5_000), Prediction(far, far + 5_000)], 0)
        assert (shift.suggested_offset_ms, shift.suggested_fits) == (5_000, 206)
        assert look_for_shift(FULL, spans((far, far + 5_000)), 0).fits_elsewhere == 0


def test_a_start_fits_one_serve_only():
    match = scouted((100, 100, 101), (103, 103, 104))
    assert look_for_shift(match, spans((101_500, 102_500)), 0).fits == 1
    assert look_for_shift(match, spans((101_500, 102_500), (103_000, 104_000)), 0).fits == 2


def test_the_clock_reads_as_in_a_player():
    assert [scout_check.clock(ms) for ms in (0, 59_999, 60_000, 3_599_000, 7_325_900, -400)] == [
        "0:00:00", "0:00:59", "0:01:00", "0:59:59", "2:02:05", "0:00:00"]
