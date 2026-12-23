"""Tests of the comparison with an official result. Every score, sequence and rally here is made up."""
import importlib
import random
import sys
from datetime import date
from pathlib import Path

import pytest

from volleystat_ml import labels, official
from volleystat_ml.official import Rally, ResultError, Rules, after_the_video, compare, read_result

BACKEND = Path(__file__).resolve().parents[2] / "backend"
SOURCE = {"url": "https://example.org/match/1", "retrievedOn": "2026-11-20"}
FIVE_SETS = [(25, 20), (23, 25), (32, 30), (19, 25), (15, 13)]


def sequence(home, away):
    """A sequence of points that reaches this final score with its last letter and not before."""
    winner, loser, high, low = ("H", "A", home, away) if home > away else ("A", "H", away, home)
    # Level up to the loser's score; the winner takes the rest. Neither side leads by two before that.
    return (loser + winner) * low + winner * (high - low)


def result(*scores, points=False, intervals=False, **fields):
    """An official result file. With `intervals` set n lasts from n * 1,000,000 ms for 900,000 ms."""
    sets = [{"home": home, "away": away, "points": sequence(home, away) if points else None,
             "startMs": number * 1_000_000 if intervals else None,
             "endMs": number * 1_000_000 + 900_000 if intervals else None}
            for number, (home, away) in enumerate(scores, start=1)]
    return {"schemaVersion": "1", "videoId": "V1", "videoHoldsWholeMatch": True, "source": dict(SOURCE), "sets": sets, **fields}


def rallies(letters, start=1_000_000, person=False):
    """One rally for each letter, 9 s apart. "?" is a rally without a winner."""
    return [Rally(start + index * 9_000, start + index * 9_000 + 6_000, official.LETTERS.get(letter), person and letter != "?")
            for index, letter in enumerate(letters)]


def problems(document):
    with pytest.raises(ResultError) as refused:
        read_result(document)
    # Each finding is one line that starts with its place.
    assert all(problem.startswith("$") and "\n" not in problem for problem in refused.value.problems)
    return refused.value.problems


# --- the set and match rules -------------------------------------------------------------

def test_a_five_set_match_with_a_long_set_and_a_close_deciding_set_is_read():
    read = read_result(result(*FIVE_SETS, points=True, intervals=True))
    assert (read.video_id, read.video_holds_whole_match, read.rules) == ("V1", True, Rules(3, 25, 15))
    assert read.sets_won == (3, 2)
    assert [(entry.number, entry.home, entry.away) for entry in read.sets] == [
        (number, *score) for number, score in enumerate(FIVE_SETS, start=1)]
    assert read.sets[2].points == sequence(32, 30) and len(read.sets[2].points) == 62
    assert read.sets[4].interval == (5_000_000, 5_900_000)
    assert (read.source_url, read.retrieved_on) == (SOURCE["url"], SOURCE["retrievedOn"])


def test_points_and_interval_may_be_left_out_like_null():
    document = result((25, 20), (25, 20), (25, 20))
    for entry in document["sets"]:
        del entry["points"], entry["startMs"], entry["endMs"]
    assert read_result(document) == read_result(result((25, 20), (25, 20), (25, 20)))


def test_an_amateur_rule_ends_its_sets_at_its_own_targets():
    rules = {"setsToWin": 2, "setTarget": 21, "decidingSetTarget": 15}
    assert read_result(result((21, 19), (20, 22), (15, 13), rules=rules)).sets_won == (2, 1)
    # The same three sets are no match by the default rule, and 25 points end no set of this one.
    assert len(problems(result((21, 19), (20, 22), (15, 13)))) == 3
    assert problems(result((25, 19), (21, 12), rules=rules)) == [
        "$.sets[0]: 25-19 is not a final score: set 1 ends at 21 points with a lead of 2, and beyond 21 at the first lead of 2"]


def test_a_rule_key_that_is_left_out_takes_the_fivb_value():
    assert read_result(result((25, 20), (25, 20), rules={"setsToWin": 2})).rules == Rules(2, 25, 15)
    assert read_result(result((21, 5), (21, 5), (21, 5), rules={"setTarget": 21})).rules == Rules(3, 21, 15)


@pytest.mark.parametrize("home, away, final", [
    (25, 0, True), (25, 23, True), (26, 24, True), (32, 30, True), (30, 32, True),
    (25, 24, False), (24, 22, False), (26, 23, False), (26, 25, False), (32, 29, False), (33, 30, False), (0, 0, False),
])
def test_a_set_ends_at_the_target_with_a_lead_of_two_and_beyond_it_at_the_first_lead_of_two(home, away, final):
    assert Rules().is_final(1, home, away) is final
    assert Rules().is_final(1, away, home) is final


def test_the_deciding_set_uses_its_own_target():
    assert [Rules().is_final(5, *score) for score in ((15, 13), (13, 15), (17, 15), (15, 14), (25, 20))] == [
        True, True, True, False, False]
    assert not Rules().is_final(4, 15, 13)
    assert problems(result((25, 20), (20, 25), (25, 20), (20, 25), (25, 20))) == [
        "$.sets[4]: 25-20 is not a final score: set 5, the deciding set, ends at 15 points with a lead of 2, "
        "and beyond 15 at the first lead of 2"]


def test_a_set_after_the_match_was_won_is_refused():
    assert problems(result((25, 20), (25, 20), (25, 20), (25, 20))) == [
        "$.sets[3]: HOME had won the match with set 3, so there was no set 4"]
    assert problems(result((20, 25), (20, 25), (20, 25), (25, 20), (1, 0))) == [
        "$.sets[3]: AWAY had won the match with set 3, so there was no set 4",
        "$.sets[4]: AWAY had won the match with set 3, so there was no set 5"]


@pytest.mark.parametrize("scores, home, away", [([], 0, 0), ([(25, 20), (25, 20)], 2, 0), (FIVE_SETS[:4], 2, 2)])
def test_a_match_that_nobody_won_is_refused(scores, home, away):
    assert problems(result(*scores)) == [
        f"$.sets: nobody won the match: HOME has {home} and AWAY {away} of the 3 sets that win it"]


def test_an_unfinished_set_does_not_also_report_a_match_without_a_winner():
    # Who won set 3 is unknown, so nothing is said about the match.
    assert problems(result((25, 20), (25, 20), (24, 20))) == [
        "$.sets[2]: 24-20 is not a final score: set 3 ends at 25 points with a lead of 2, and beyond 25 at the first lead of 2"]


@pytest.fixture(scope="module")
def report():
    """backend/app/report.py, which needs nothing but the standard library."""
    with pytest.MonkeyPatch.context() as patch:
        patch.syspath_prepend(str(BACKEND))
        yield importlib.import_module("app.report")
    for name in [name for name in sys.modules if name == "app" or name.startswith("app.")]:
        del sys.modules[name]


def won_by(letters):
    return [{"status": "VERIFIED", "winner": official.LETTERS[letter]} for letter in letters]


@pytest.mark.parametrize("target", [25, 21, 15])
def test_a_set_ends_at_the_scores_at_which_the_server_ends_it(report, target):
    rules = report.MatchRules(3, target, 15)
    for home in range(target + 10):
        for away in range(target + 10):
            parts, _ = report.running_score(won_by(sequence(home, away)), rules=rules)
            sets = [(entry["home"], entry["away"], entry["complete"]) for part in parts for entry in part["sets"]]
            assert Rules(3, target, 15).is_final(1, home, away) is (sets == [(home, away, True)]), (home, away)


def test_a_match_that_the_server_counts_to_its_end_is_a_valid_result(report):
    assert Rules() == Rules(report.FIVB.sets_to_win, report.FIVB.set_target, report.FIVB.deciding_set_target)
    generator, lengths = random.Random(20261220), set()
    for _ in range(60):
        rules = report.MatchRules(generator.choice((2, 3)), generator.choice((25, 21, 15)), generator.choice((25, 21, 15)))
        share = generator.uniform(0.35, 0.65)
        letters = "".join("H" if generator.random() < share else "A" for _ in range(400))
        parts, after = report.running_score(won_by(letters), rules=rules)
        for part in parts[:-1]:
            assert part["kind"] == "MATCH"
            document = result(*((entry["home"], entry["away"]) for entry in part["sets"]), rules={
                "setsToWin": rules.sets_to_win, "setTarget": rules.set_target, "decidingSetTarget": rules.deciding_set_target})
            for entry in document["sets"]:
                entry["points"] = ""
            for rally in range(part["firstRally"], part["lastRally"] + 1):
                document["sets"][after[rally]["set"] - 1]["points"] += letters[rally - 1]
            assert read_result(document).sets_won == (part["setsWon"]["home"], part["setsWon"]["away"])
            lengths.add((rules.sets_to_win, len(part["sets"])))
    # Matches of every length occurred, so every kind of deciding set did too.
    assert lengths == {(2, 2), (2, 3), (3, 3), (3, 4), (3, 5)}


# --- points, intervals and source --------------------------------------------------------

def test_a_sequence_that_does_not_give_the_score_is_refused():
    document = result((25, 20), (25, 20), (25, 20), points=True)
    document["sets"][1]["points"] = document["sets"][1]["points"][1:]
    assert problems(document) == ["$.sets[1].points: holds 25 H and 19 A, but the set ended 25-20"]
    document["sets"][1]["points"] = ""
    assert problems(document) == ["$.sets[1].points: holds 0 H and 0 A, but the set ended 25-20"]


def test_a_sequence_that_is_over_before_its_last_letter_is_refused():
    document = result((25, 20), (25, 20), (25, 20), points=True)
    # The counts are right, but HOME reaches 25-19 first and AWAY would score after the end of the set.
    document["sets"][0]["points"] = "HA" * 19 + "H" * 6 + "A"
    assert problems(document) == ["$.sets[0].points: the set is over at 25-19 after 44 points, but the sequence has 45"]


def test_other_letters_in_a_sequence_are_refused():
    document = result((25, 20), (25, 20), (25, 20), points=True)
    document["sets"][0]["points"] = document["sets"][0]["points"].lower() + "\n"
    assert problems(document) == [r"$.sets[0].points: must hold only the letters H and A, found '\n', 'a', 'h'"]


def test_overlapping_and_unordered_sets_are_refused_and_touching_ones_are_not():
    document = result((25, 20), (25, 20), (25, 20), intervals=True)
    document["sets"][1]["startMs"] = document["sets"][0]["endMs"]
    assert read_result(document).sets[1].interval == (1_900_000, 2_900_000)
    document["sets"][1]["startMs"] -= 1
    assert problems(document) == ["$.sets[1]: startMs (1899999) is before endMs (1900000) of $.sets[0]; "
                                  "the sets must be in playing order and must not overlap"]
    # Each set is held against the one before it, not only against the first.
    document["sets"][1].update(startMs=2_000_000, endMs=3_000_001)
    assert problems(document) == ["$.sets[2]: startMs (3000000) is before endMs (3000001) of $.sets[1]; "
                                  "the sets must be in playing order and must not overlap"]
    # Set 2 has no interval, and set 3 is noted before set 1.
    document["sets"][1].update(startMs=None, endMs=None)
    document["sets"][2].update(startMs=0, endMs=900_000)
    assert problems(document) == ["$.sets[2]: startMs (0) is before endMs (1900000) of $.sets[0]; "
                                  "the sets must be in playing order and must not overlap"]


@pytest.mark.parametrize("change, message", [
    ({"endMs": None}, "startMs is given without endMs; a set has both or neither"),
    ({"startMs": None}, "endMs is given without startMs; a set has both or neither"),
    ({"endMs": 1_000_000}, "startMs (1000000) must be less than endMs (1000000)"),
])
def test_half_an_interval_and_an_empty_one_are_refused(change, message):
    document = result((25, 20), (25, 20), (25, 20), intervals=True)
    document["sets"][0].update(change)
    assert problems(document) == [f"$.sets[0]: {message}"]


def test_each_set_is_held_against_the_one_before_it():
    # Set 2 is noted before set 1. Set 3 follows set 2, so one line is enough although it also lies before the end of set 1.
    document = result((25, 20), (25, 20), (25, 20), intervals=True)
    document["sets"][1].update(startMs=0, endMs=900_000)
    document["sets"][2].update(startMs=950_000, endMs=1_890_000)
    assert problems(document) == ["$.sets[1]: startMs (0) is before endMs (1900000) of $.sets[0]; "
                                  "the sets must be in playing order and must not overlap"]


def test_an_interval_that_was_noted_in_seconds_is_refused():
    document = result((25, 20), (25, 20), (25, 20), intervals=True)
    document["sets"][0].update(startMs=312, endMs=1_638)
    assert problems(document) == ["$.sets[0]: startMs (312) and endMs (1638) leave 1326 ms for 45 points, less than 1000 ms for each; "
                                  "were they written in seconds?"]
    document["sets"][0].update(startMs=0, endMs=45_000)
    assert read_result(document).sets[0].interval == (0, 45_000)
    document["sets"][0]["endMs"] = 44_999
    assert len(problems(document)) == 1


@pytest.mark.parametrize("url", ["", "example.org/match/1", "ftp://example.org/1", "https://", "https:///match", "a friend told me",
                                 "https://example.org/a b", "https://example.org/a\nb", "https://[1", "https://example.org/\ud800"])
def test_a_source_without_a_web_address_is_refused(url):
    assert problems(result((25, 20), (25, 20), (25, 20), source={**SOURCE, "url": url})) == [
        f"$.source.url: must be the http or https address where the score was read, found {url!r}"]


@pytest.mark.parametrize("day", ["", "20.11.2026", "2026-11-31", "20261120", "2026-W47-5", "2026-11-20T10:00:00", "2026-11-20\n", "٢٠٢٦-١١-٢٠"])
def test_a_retrieval_day_that_is_no_date_is_refused(day):
    assert problems(result((25, 20), (25, 20), (25, 20), source={**SOURCE, "retrievedOn": day})) == [
        f"$.source.retrievedOn: must be a date written YYYY-MM-DD, found {day!r}"]


@pytest.mark.parametrize("day, message", [
    ("2026-12-22", "which is in the future"), ("2099-01-01", "which is in the future"),
    ("0001-01-01", "which is before the web was public"), ("1990-12-31", "which is before the web was public"),
])
def test_a_day_on_which_nobody_can_have_read_the_score_is_refused(day, message):
    document = result((25, 20), (25, 20), (25, 20), source={**SOURCE, "retrievedOn": day})
    with pytest.raises(ResultError) as refused:
        read_result(document, today=date(2026, 12, 20))
    assert refused.value.problems == [f"$.source.retrievedOn: must be the day on which the score was read, found {day}, {message}"]


def test_a_score_read_today_or_in_a_time_zone_where_it_is_tomorrow_is_accepted():
    for day in ("1991-01-01", "2026-12-20", "2026-12-21"):
        document = result((25, 20), (25, 20), (25, 20), source={**SOURCE, "retrievedOn": day})
        assert read_result(document, today=date(2026, 12, 20)).retrieved_on == day
    # Without a day the clock of the computer counts.
    assert "in the future" in problems(result((25, 20), (25, 20), (25, 20), source={**SOURCE, "retrievedOn": "9999-12-31"}))[0]


# --- structure ---------------------------------------------------------------------------

def test_missing_fields_are_named():
    assert problems([]) == ["$: expected object, found array"]
    assert problems({}) == [f"$: missing required field '{name}'"
                            for name in ("schemaVersion", "videoId", "videoHoldsWholeMatch", "source", "sets")]
    document = result((25, 20), (25, 20), (25, 20), source={})
    del document["sets"][0]["away"]
    assert problems(document) == ["$.source: missing required field 'url'", "$.source: missing required field 'retrievedOn'",
                                  "$.sets[0]: missing required field 'away'"]


def test_unknown_keys_are_refused_at_every_level():
    document = result((25, 20), (25, 20), (25, 20), rules={"winBy": 2}, note="x", source={**SOURCE, "site": "x"})
    document["sets"][2]["point"] = "H"
    assert problems(document) == ["$.rules: unknown field 'winBy'", "$.source: unknown field 'site'",
                                  "$.sets[2]: unknown field 'point'", "$: unknown field 'note'"]


@pytest.mark.parametrize("value, message", [
    (True, "expected integer, found boolean"), (25.5, "expected integer, found number"), ("25", "expected integer, found string"),
    (25.0, "must be written as a whole number, found 25.0"), (None, "expected integer, found null"), (-1, "must be at least 0, found -1"),
    (1000, "must be at most 999, found 1000"),
])
def test_a_score_is_a_whole_number(value, message):
    document = result((25, 20), (25, 20), (25, 20))
    document["sets"][0]["home"] = value
    assert problems(document) == [f"$.sets[0].home: {message}"]


def test_scores_whose_difference_python_can_not_print_are_refused():
    # 4300 digits are the longest number that Python turns into text, and the sum of the two has 4301.
    huge = 9 * 10**4299
    found = problems(result((huge + 2, huge), (25, 20), (25, 20)))
    assert [problem.partition(", ")[0] for problem in found] == [f"$.sets[0].{side}: must be at most 999" for side in ("home", "away")]


@pytest.mark.parametrize("place, key", [("rules", "setsToWin"), ("rules", "setTarget"), ("rules", "decidingSetTarget"),
                                        ("sets", "startMs"), ("sets", "endMs"), ("sets", "away")])
@pytest.mark.parametrize("value", [False, 3.0, 3.5])
def test_no_other_number_may_be_a_boolean_or_a_float(place, key, value):
    document = result((25, 20), (25, 20), (25, 20), intervals=True, rules={})
    (document["rules"] if place == "rules" else document["sets"][0])[key] = value
    assert len(problems(document)) == 1 and key in problems(document)[0]


@pytest.mark.parametrize("change, message", [
    ({"schemaVersion": 1}, '$.schemaVersion: must be "1", found 1'), ({"videoId": ""}, "$.videoId: must have at least 1 character(s)"),
    ({"videoHoldsWholeMatch": 1}, "$.videoHoldsWholeMatch: expected boolean, found integer"),
    ({"videoHoldsWholeMatch": None}, "$.videoHoldsWholeMatch: expected boolean, found null"),
    ({"rules": {"setsToWin": 0}}, "$.rules.setsToWin: must be at least 1, found 0"),
    ({"rules": None}, "$.rules: expected object, found null"),
    ({"videoId": "V1\nresult: no difference"}, r"$.videoId: must hold printable characters only, found 'V1\nresult: no difference'"),
    ({"videoId": "\ud800"}, r"$.videoId: must hold printable characters only, found '\ud800'"),
])
def test_the_remaining_fields_are_checked(change, message):
    assert problems(result((25, 20), (25, 20), (25, 20), **change)) == [message]


def test_a_line_break_in_the_name_of_an_unknown_field_does_not_break_the_line():
    assert problems(result((25, 20), (25, 20), (25, 20), **{"a\nb": 25.0})) == [
        r"$: unknown field 'a\nb'", r"$.'a\nb': must be written as a whole number, found 25.0"]


def test_a_video_id_may_hold_letters_of_any_alphabet():
    assert read_result(result((25, 20), (25, 20), (25, 20), videoId="Maç 1 (İzmir)")).video_id == "Maç 1 (İzmir)"


def test_the_schema_is_packaged_and_says_that_it_is_ours():
    schema = labels.load_schema(official.SCHEMA_FILE)
    assert schema["title"] == "VolleyStat Official Result V1"
    assert "not part of the handover package" in schema["description"]


def test_a_partial_video_without_any_interval_leaves_nothing_to_compare():
    assert problems(result((25, 20), (25, 20), (25, 20), videoHoldsWholeMatch=False)) == [
        "$.videoHoldsWholeMatch: is false and no set has startMs and endMs, so nothing can be compared; "
        "note both for each set that the video shows from the first serve to the last ball"]


def test_an_interval_after_the_end_of_the_video_is_found():
    read = read_result(result((25, 20), (25, 20), (25, 20), intervals=True))
    assert after_the_video(read, 3_900_000) == []
    assert after_the_video(read, 2_899_999) == [
        "$.sets[1]: endMs (2900000) is after the end of the video (2899999 ms)",
        "$.sets[2]: endMs (3900000) is after the end of the video (2899999 ms)"]
    assert after_the_video(read_result(result((25, 20), (25, 20), (25, 20))), 1) == []


# --- the comparison ----------------------------------------------------------------------

# Two sets of the shortest match that has more than one: a set ends at 3.
SMALL = {"setsToWin": 2, "setTarget": 3, "decidingSetTarget": 3}


def small(points=True, intervals=True, **fields):
    """HOME wins 3-1 (AHHH) and 3-0 (HHH)."""
    return read_result(result((3, 1), (3, 0), points=points, intervals=intervals, rules=SMALL, **fields))


AGREES = "the count agrees; a missed and an extra rally can still cancel each other, and the boundaries were not checked"
PENALTY = "unless the referee gave a point without a rally (a penalty)"
REPLAYED = "extra, split or replayed (a replayed rally is a legal rally that gives no point)"
BORDER = "(the noted interval or the boundary of a rally can be off)"
OTHER_PLAY = "play that the official result does not describe, such as a golden set"


def test_everything_agrees_when_each_point_has_its_rally():
    check = compare(small(), rallies("AHHH") + rallies("HHH", 2_000_000))
    assert check.agrees and check.outside == 0 and check.whole_not_compared is None
    assert set(check.checks()) == {f"{name} {what}" for name in ("set 1", "set 2", "whole match")
                                   for what in ("count", "winners per side", "order")}
    first, whole = check.sets[0].comparison, check.whole
    assert (first.points, first.rallies, first.difference, first.winners) == (4, 4, 0, (3, 1))
    assert (whole.points, whole.rallies, whole.difference, whole.winners) == (7, 7, 0, (6, 1))
    assert (whole.order.agree, whole.order.compared, whole.order.first_difference) == (7, 7, None)
    # An agreeing count is never called proof.
    for comparison in (first, whole):
        assert comparison.meaning == AGREES
    assert check.outside_meaning is None and {entry.closest_outside for entry in check.sets} == {None}


def test_fewer_rallies_than_points_prove_a_lower_bound_of_missed_or_merged_rallies():
    check = compare(small(), rallies("AH") + rallies("HH", 2_000_000))
    assert [entry.comparison.difference for entry in check.sets] == [-2, -1]
    assert check.sets[0].comparison.meaning == ("at least 2 rallies were missed or merged, unless the referee gave a point "
                                                "without a rally (a penalty)")
    assert check.sets[1].comparison.meaning.startswith("at least 1 rally was missed or merged")
    assert check.sets[0].closest_outside is None
    assert check.whole.difference == -3 and check.whole.meaning == f"at least 3 rallies were missed or merged, {PENALTY}"
    assert not check.agrees


def test_more_rallies_than_points_can_be_replayed_rallies():
    check = compare(small(), rallies("AHHHHH") + rallies("HHHH", 2_000_000))
    assert [entry.comparison.difference for entry in check.sets] == [2, 1]
    assert check.sets[0].comparison.meaning == ("at least 2 rallies are extra, split or replayed (a replayed rally is a legal "
                                                "rally that gives no point)")
    assert check.sets[1].comparison.meaning.startswith("at least 1 rally is extra, split or replayed")
    # Every rally lies in a set, so none of them shows other play.
    assert check.whole.meaning == f"at least 3 rallies are {REPLAYED}"


def test_sets_that_differ_are_not_hidden_by_equal_totals():
    check = compare(small(), rallies("AHH") + rallies("HHHH", 2_000_000))
    # One rally may have been counted in the wrong set, so neither set proves a missed or an extra one.
    assert [entry.comparison.meaning for entry in check.sets] == [
        f"at least 1 rally was missed, merged or counted outside this set {BORDER}, {PENALTY}",
        f"at least 1 rally is {REPLAYED}, or belongs to another set {BORDER}"]
    more = compare(small(), rallies("AHH") + rallies("HHHHH", 2_000_000)).sets[1].comparison.meaning
    assert more == f"at least 2 rallies are {REPLAYED}, or belong to another set {BORDER}"
    assert check.whole.difference == 0 and check.checks()["whole match count"]
    assert check.whole.meaning == f"{AGREES}; the counts of the single sets differ"
    assert check.whole.order is None
    assert check.whole.order_not_compared == "the counts differ inside the sets, so the two sequences may not line up"
    assert not check.agrees


def test_without_intervals_only_the_whole_match_is_compared_and_the_cancelling_is_named():
    check = compare(small(intervals=False), rallies("AHHHHHH"))
    assert check.agrees and check.outside is None
    assert [entry.comparison for entry in check.sets] == [None, None]
    assert check.sets[0].not_compared == ("the sets are compared only when each has an interval, and there is none for set(s) 1, 2")
    assert check.whole.meaning.startswith("the count agrees; ")
    assert check.whole.meaning.endswith("; without the sets, errors in different sets can cancel each other too")
    # The sequences of the sets follow each other.
    assert check.whole.order.agree == check.whole.order.compared == 7


def test_one_set_without_an_interval_stops_the_comparison_of_single_sets():
    document = result((3, 1), (3, 0), intervals=True, rules=SMALL)
    document["sets"][1].update(startMs=None, endMs=None)
    check = compare(read_result(document), rallies("AHHHHHH"))
    assert [entry.comparison for entry in check.sets] == [None, None]
    assert check.sets[0].not_compared.endswith("there is none for set(s) 2")
    assert check.whole.points == 7 and check.agrees


def test_a_rally_belongs_to_the_set_that_holds_its_middle():
    # Set 1 lasts from 1000000 to 1900000 and set 2 from 2000000 to 2900000.
    spans = [(989_999, 1_010_000), (990_000, 1_010_000), (1_895_000, 1_905_000), (1_895_000, 1_905_001),
             (0, 100), (1_999_999, 2_000_001), (2_950_000, 2_960_000)]
    check = compare(small(), [Rally(*span) for span in spans])
    assert [entry.comparison.rallies for entry in check.sets] == [2, 1]
    assert check.outside == 4
    assert check.whole.rallies == 7


def test_a_rally_whose_middle_two_touching_sets_share_counts_once():
    document = result((3, 1), (3, 0), intervals=True, rules=SMALL)
    document["sets"][1]["startMs"] = document["sets"][0]["endMs"]
    check = compare(read_result(document), [Rally(1_899_000, 1_901_000)])
    assert [entry.comparison.rallies for entry in check.sets] == [1, 0] and check.outside == 0


def test_rallies_outside_the_sets_are_counted_apart_and_may_show_other_play():
    check = compare(small(), rallies("AHHH") + rallies("HHH", 2_000_000) + rallies("HH", 100_000))
    assert all(not entry.comparison.difference for entry in check.sets)
    assert check.outside == 2 and check.whole.difference == 2
    assert check.whole.meaning == f"at least 2 rallies are {REPLAYED}, or show {OTHER_PLAY}"
    assert check.outside_meaning == ("the official result does not describe them; one that lies near a set can still belong to it "
                                     + BORDER)
    assert not check.agrees and [name for name, agrees in check.checks().items() if not agrees] == [
        "whole match count", "whole match winners per side"]


def test_a_rally_outside_the_sets_does_not_settle_whether_one_was_missed():
    check = compare(small(), rallies("AHH") + rallies("HHH", 2_000_000) + rallies("H", 100_000))
    assert (check.outside, check.whole.difference) == (1, 0)
    assert check.whole.meaning == f"{AGREES}; the counts of the single sets differ"
    assert check.sets[0].comparison.meaning == f"at least 1 rally was missed, merged or counted outside this set {BORDER}, {PENALTY}"
    # Its middle is at 103000 ms, 897000 ms before set 1. Set 2 lacks no rally, so none is named there.
    assert check.sets[0].closest_outside == official.Stray(Rally(100_000, 106_000, "HOME"), 897_000, True)
    assert check.sets[1].closest_outside is None
    assert not check.agrees


def test_a_long_tail_after_set_point_is_no_proof_of_a_missed_and_an_extra_rally():
    # The motion of the last rally of set 1 goes on after the last ball, so its middle lies 1000 ms after the set.
    document = result((3, 0), (3, 0), points=True, intervals=True, rules=SMALL)
    document["sets"][0].update(startMs=10_000, endMs=60_000)
    document["sets"][1].update(startMs=100_000, endMs=150_000)
    spans = [(10_000, 16_000), (30_000, 36_000), (54_000, 68_000), (100_000, 106_000), (120_000, 126_000), (140_000, 146_000)]
    check = compare(read_result(document), [Rally(*span, "HOME") for span in spans])
    assert [entry.comparison.difference for entry in check.sets] == [-1, 0] and check.outside == 1
    assert check.sets[0].comparison.meaning == f"at least 1 rally was missed, merged or counted outside this set {BORDER}, {PENALTY}"
    assert check.sets[0].closest_outside == official.Stray(Rally(54_000, 68_000, "HOME"), 1_000, False)
    assert check.whole.meaning == f"{AGREES}; the counts of the single sets differ"
    assert "at least" not in check.whole.meaning


def test_a_short_set_names_the_rally_outside_that_lies_closest_to_it():
    # Set 1 ends at 1900000 and set 2 starts at 2000000. A middle can lie half a millisecond off, which is rounded up.
    near_first, near_second = Rally(1_900_000, 1_900_001), Rally(1_980_000, 1_990_000)
    check = compare(small(), [Rally(0, 100), near_second, near_first, Rally(2_950_000, 2_960_000)])
    assert [entry.closest_outside for entry in check.sets] == [(near_first, 1, False), (near_second, 15_000, True)]


@pytest.mark.parametrize("missed, extra, before", [(0, 0, 0), (1, 0, 0), (0, 2, 0), (2, 1, 0), (0, 0, 1), (1, 0, 2), (0, 1, 2), (2, 2, 1)])
def test_the_whole_match_never_proves_more_than_what_happened(missed, extra, before):
    """`before` rallies of set 2 lie before the noted start of that set, `missed` ones are not in the list and `extra` ones are no rally."""
    listed = rallies("AHHH")[missed:] + rallies("HHH", 2_000_000 - 9_000 * before) + rallies("H" * extra, 1_500_000)
    whole = compare(small(), listed).whole
    proven_missed, proven_extra = max(0, missed - extra), max(0, extra - missed)
    assert whole.difference == proven_extra - proven_missed
    proven = proven_missed or proven_extra
    assert whole.meaning.startswith(f"at least {proven} " if proven else AGREES)
    assert ("missed or merged" in whole.meaning, "replayed" in whole.meaning) == (bool(proven_missed), bool(proven_extra))


def test_a_set_with_too_many_rallies_beside_a_set_that_was_not_compared_may_hold_its_rallies():
    document = result((3, 1), (3, 0), intervals=True, rules=SMALL, videoHoldsWholeMatch=False)
    document["sets"][0].update(startMs=None, endMs=None)
    check = compare(read_result(document), rallies("HHHH", 2_000_000))
    assert check.sets[1].comparison.meaning == f"at least 1 rally is {REPLAYED}, or belongs to another set {BORDER}"


def test_a_golden_set_is_play_that_the_official_result_does_not_describe():
    # Set 1 and set 2 are found completely, and three rallies of a golden set follow.
    listed = rallies("AHHH") + rallies("HHH", 2_000_000) + rallies("AAA", 3_000_000)
    whole = compare(small(), listed).whole
    assert (whole.difference, whole.meaning) == (3, f"at least 3 rallies are {REPLAYED}, or show {OTHER_PLAY}")
    assert compare(small(), listed[:-2]).whole.meaning == f"at least 1 rally is {REPLAYED}, or shows {OTHER_PLAY}"
    # Without intervals nothing tells where the other play is.
    whole = compare(small(intervals=False), listed).whole
    assert whole.meaning == (f"at least 3 rallies are {REPLAYED}, or show {OTHER_PLAY}; "
                             "without the sets, errors in different sets can cancel each other too")


def test_a_golden_set_can_be_compared_with_a_file_of_its_own():
    # The way ml/README.md describes: one set to 15 points, and the video holds more than that set.
    document = result((15, 12), points=True, intervals=True, videoHoldsWholeMatch=False,
                      rules={"setsToWin": 1, "setTarget": 15, "decidingSetTarget": 15})
    check = compare(read_result(document), rallies(sequence(15, 12)) + rallies("HHHH", 100_000))
    assert check.agrees and set(check.checks()) == {"set 1 count", "set 1 winners per side", "set 1 order"}
    assert check.outside == 4
    assert check.outside_meaning == f"they were not compared; one that lies near a set can still belong to it {BORDER}"


def test_the_order_of_the_rallies_in_the_file_does_not_matter():
    listed = rallies("AHHH") + rallies("HHH", 2_000_000)
    assert compare(small(), listed[::-1]) == compare(small(), listed)


# --- winners -----------------------------------------------------------------------------

def test_winners_are_compared_only_when_every_counted_rally_of_the_set_has_one():
    check = compare(small(), rallies("AH?H") + rallies("HHH", 2_000_000))
    first, second = (entry.comparison for entry in check.sets)
    assert (first.winners, first.order) == (None, None)
    assert first.winners_not_compared == first.order_not_compared == "1 of 4 rallies have no winner"
    assert second.winners == (3, 0) and second.order.agree == 3
    assert check.whole.winners is None and check.whole.winners_not_compared == "1 of 7 rallies have no winner"
    # What was not compared is no difference either.
    assert check.agrees and "set 1 order" not in check.checks()


def test_a_set_without_a_rally_has_no_winners_to_count():
    check = compare(small(), rallies("AHHH"))
    empty = check.sets[1].comparison
    assert (empty.rallies, empty.difference, empty.winners, empty.order) == (0, -3, None, None)
    assert empty.winners_not_compared == empty.order_not_compared == "there is no rally"
    nothing = compare(small(), [])
    assert nothing.whole.rallies == 0 and nothing.whole.winners is None and not nothing.agrees


def test_winners_per_side_are_compared_even_when_the_count_differs():
    check = compare(small(), rallies("AHH") + rallies("HHH", 2_000_000))
    first = check.sets[0].comparison
    assert first.winners == (2, 1) and first.checks() == {"count": False, "winners per side": False}
    assert first.order_not_compared == "4 points and 3 rallies: sequences of different length are not aligned"


def test_one_rally_too_many_compares_both_sides_and_never_the_order():
    # AWAY has one point more than officially and HOME has the right number, so HOME alone would hide the difference.
    check = compare(small(), rallies("AHHHA") + rallies("HHH", 2_000_000))
    first = check.sets[0].comparison
    assert first.winners == (3, 2) and first.checks() == {"count": False, "winners per side": False}
    assert first.order is None
    assert first.order_not_compared == "4 points and 5 rallies: sequences of different length are not aligned"
    assert check.whole.order is None and check.whole.order_not_compared.startswith("7 points and 8 rallies: ")
    # The same for AWAY: HOME alone differs.
    assert compare(small(), rallies("AHHHH")).sets[0].comparison.checks() == {"count": False, "winners per side": False}


def test_the_order_needs_a_published_sequence():
    check = compare(small(points=False), rallies("AHHH") + rallies("HHH", 2_000_000))
    assert check.agrees and check.whole.winners == (6, 1)
    assert check.sets[0].comparison.order_not_compared == "the result file gives no point-by-point sequence"
    document = result((3, 1), (3, 0), points=True, intervals=True, rules=SMALL)
    document["sets"][1]["points"] = None
    check = compare(read_result(document), rallies("AHHH") + rallies("HHH", 2_000_000))
    assert check.sets[0].comparison.order.compared == 4
    assert check.whole.order_not_compared == "the result file gives no point-by-point sequence for set(s) 2"


def test_equal_counts_per_side_can_hide_a_wrong_order():
    check = compare(small(), rallies("HAHH") + rallies("HHH", 2_000_000))
    first = check.sets[0].comparison
    assert first.checks() == {"count": True, "winners per side": True, "order": False}
    assert (first.order.agree, first.order.compared) == (2, 4)
    number, side, rally = first.order.first_difference
    assert (number, side, rally) == (1, "AWAY", Rally(1_000_000, 1_006_000, "HOME"))
    assert (check.whole.order.agree, check.whole.order.compared) == (5, 7)
    assert not check.agrees


def test_the_order_keeps_a_persons_winners_apart_from_the_analyzers():
    # A person answered the first two rallies of set 1 rightly, the analyzer proposed the others and one is wrong.
    mixed = rallies("AH", person=True) + rallies("AH", 1_100_000) + rallies("HHH", 2_000_000, person=True)
    check = compare(small(), mixed)
    first, second = (entry.comparison.order for entry in check.sets)
    assert (first.person, first.analyzer) == ((2, 2), (1, 2))
    assert first.first_difference[0] == 3
    # No winner of set 2 came from the analyzer: that is no result of 0 out of 0.
    assert (second.person, second.analyzer) == ((3, 3), None)
    assert (check.whole.order.person, check.whole.order.analyzer) == ((5, 5), (1, 2))


# --- a video that does not hold the whole match ------------------------------------------

def test_a_partial_video_is_compared_only_in_the_sets_with_an_interval():
    document = result((3, 1), (3, 0), points=True, intervals=True, rules=SMALL, videoHoldsWholeMatch=False)
    document["sets"][0].update(startMs=None, endMs=None)
    check = compare(read_result(document), rallies("AH") + rallies("HHH", 2_000_000))
    assert check.sets[0].comparison is None
    assert check.sets[0].not_compared == "the set has no interval, and the video does not hold the whole match"
    assert check.sets[1].comparison.difference == 0
    assert check.whole is None
    assert check.whole_not_compared == "the result file states that the video does not hold the whole match"
    # The two rallies of set 1 are outside the compared set, which is no difference here.
    assert check.outside == 2 and check.agrees and set(check.checks()) == {"set 2 count", "set 2 winners per side", "set 2 order"}


def test_a_partial_video_with_every_interval_still_says_nothing_about_the_whole_match():
    check = compare(small(videoHoldsWholeMatch=False), rallies("AHHH") + rallies("HHH", 2_000_000) + rallies("H", 0))
    assert check.whole is None and check.outside == 1 and check.agrees


# --- the dictionary ----------------------------------------------------------------------

def test_what_was_not_compared_is_null_with_its_reason_and_never_zero():
    document = result((3, 1), (3, 0), intervals=True, rules=SMALL, videoHoldsWholeMatch=False)
    document["sets"][0].update(startMs=None, endMs=None)
    written = compare(read_result(document), rallies("???", 2_000_000)).to_dict()
    assert written["agrees"] is True and written["differences"] == []
    left_out, compared = written["sets"]
    assert left_out == {
        "set": 1, "home": 3, "away": 1, "points": 4, "notCompared": "the set has no interval, and the video does not hold the whole match",
        "rallies": None, "difference": None, "countAgrees": None, "meaning": None, "winners": None, "order": None,
        "winnersNotCompared": left_out["notCompared"], "orderNotCompared": left_out["notCompared"], "closestRallyOutside": None}
    assert set(compared) == set(left_out)
    assert (compared["rallies"], compared["difference"], compared["countAgrees"], compared["notCompared"]) == (3, 0, True, None)
    assert (compared["winners"], compared["winnersNotCompared"]) == (None, "3 of 3 rallies have no winner")
    assert (compared["order"], compared["orderNotCompared"]) == (None, "the result file gives no point-by-point sequence")
    whole = written["wholeMatch"]
    assert (whole["points"], whole["rallies"], whole["difference"]) == (7, None, None)
    assert whole["notCompared"] == "the result file states that the video does not hold the whole match"
    assert compare(small(intervals=False), []).to_dict()["ralliesOutsideSets"] is None


def test_the_dictionary_carries_the_facts_of_a_difference():
    written = compare(small(), rallies("HAHH", person=True) + rallies("HHH", 2_000_000)).to_dict()
    assert written["agrees"] is False and written["differences"] == ["set 1 order", "whole match order"]
    first = written["sets"][0]
    assert first["winners"] == {"home": 3, "away": 1, "agrees": True} and first["winnersNotCompared"] is None
    assert first["order"] == {
        "agree": 2, "compared": 4, "agrees": False, "fromPerson": {"agree": 2, "compared": 4}, "fromAnalyzer": None,
        "firstDifference": {"point": 1, "official": "AWAY", "rally": "HOME", "startMs": 1_000_000, "endMs": 1_006_000}}
    assert written["sets"][1]["order"]["firstDifference"] is None
    assert (written["ralliesOutsideSets"], written["ralliesOutsideSetsMeaning"]) == (0, None)


def test_the_dictionary_carries_the_rallies_outside_the_sets():
    check = compare(small(), rallies("AHH") + rallies("HHH", 2_000_000) + rallies("H", 1_950_000))
    written = check.to_dict()
    assert written["sets"][0]["closestRallyOutside"] == {
        "startMs": 1_950_000, "endMs": 1_956_000, "middleBeforeSet": False, "distanceMs": 53_000}
    assert written["sets"][1]["closestRallyOutside"] is None and "closestRallyOutside" not in written["wholeMatch"]
    assert (written["ralliesOutsideSets"], written["ralliesOutsideSetsMeaning"]) == (1, check.outside_meaning)
