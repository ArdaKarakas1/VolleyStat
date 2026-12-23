"""Comparison of a rally list with the official result of the match.

The set scores of a professional match are public. They say how many points each set had, and
a published point-by-point sequence says who won every point. A rally list can be compared with
both although nobody annotated the video. The comparison proves less than an evaluation against
gold labels, and every result here says how much:

- Fewer rallies than points: at least that many rallies were missed or merged. The one other
  cause is a point that the referee gave without a rally (a penalty).
- More rallies than points: at least that many rallies are extra, split or replayed. A replayed
  rally is a legal rally that gives no point.
- As many rallies as points: the count agrees. A missed and an extra rally can still cancel each
  other, and nothing says that a rally starts or ends in the right place.

A rally belongs to the set whose interval holds its middle. Winners are compared only where every
counted rally has one, and the order only where the two sequences have the same length: sequences
of different length are never aligned by guessing. What was not compared is None with a reason,
never 0.

No ratio is computed at any sample size. "45/48 winners are the official ones" is a count over
sequences that were laid side by side by position, and a missed and an extra rally between two
positions shift every pair between them, so the share is not the accuracy of anything.

The official result file has its own schema (schemas/OFFICIAL_RESULT_V1.json), which is not part
of the handover package. read_result() refuses every file that can not be the result of a match
played by its own rules. The rules are those of the server (backend/app/report.py).
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import date
from typing import Any, Iterator, Mapping, NamedTuple, Sequence
from urllib.parse import urlsplit

from . import labels, winner

SCHEMA_FILE = "OFFICIAL_RESULT_V1.json"
HOME, AWAY = SIDES = winner.SIDES
LETTERS = {"H": HOME, "A": AWAY}
WIN_BY = 2


class ResultError(Exception):
    """The file is not the official result of a match. `problems` lists every finding."""

    def __init__(self, problems: Sequence[str]):
        super().__init__("\n".join(problems))
        self.problems = list(problems)


@dataclass(frozen=True)
class Rules:
    """How a set and the match end: the same rules as MatchRules in backend/app/report.py."""
    sets_to_win: int = 3
    set_target: int = 25
    deciding_set_target: int = 15

    @property
    def deciding_set_number(self) -> int:
        return 2 * self.sets_to_win - 1

    def target(self, set_number: int) -> int:
        return self.deciding_set_target if set_number == self.deciding_set_number else self.set_target

    def is_over(self, set_number: int, home: int, away: int) -> bool:
        return max(home, away) >= self.target(set_number) and abs(home - away) >= WIN_BY

    def is_final(self, set_number: int, home: int, away: int) -> bool:
        """Whether a set can end with this score: it is over, and it was not over one point earlier."""
        high, low = max(home, away), min(home, away)
        return self.is_over(set_number, high, low) and not self.is_over(set_number, high - 1, low)


class OfficialSet(NamedTuple):
    number: int
    home: int
    away: int
    # One letter of LETTERS for each point in playing order, or None: no sequence was published.
    points: str | None
    # First serve and last ball on the timeline of the video, or None: nobody noted them.
    interval: tuple[int, int] | None


@dataclass(frozen=True)
class OfficialResult:
    video_id: str
    video_holds_whole_match: bool
    rules: Rules
    sets: tuple[OfficialSet, ...]
    source_url: str
    retrieved_on: str

    @property
    def sets_won(self) -> tuple[int, int]:
        home = sum(entry.home > entry.away for entry in self.sets)
        return home, len(self.sets) - home


def read_result(document: Any) -> OfficialResult:
    """The official result in a parsed JSON file. Raises ResultError with every problem found."""
    problems = labels.structure_problems(document, labels.load_schema(SCHEMA_FILE)) + list(_fractions(document, "$"))
    # The rules below read values of the right type only.
    problems = problems or _rule_problems(document)
    if problems:
        raise ResultError(problems)
    return OfficialResult(
        document["videoId"], document["videoHoldsWholeMatch"], _rules(document),
        tuple(OfficialSet(number, entry["home"], entry["away"], entry.get("points"),
                          None if entry.get("startMs") is None else (entry["startMs"], entry["endMs"]))
              for number, entry in enumerate(document["sets"], start=1)),
        document["source"]["url"], document["source"]["retrievedOn"])


def _rules(document: Mapping[str, Any]) -> Rules:
    given = document.get("rules", {})
    default = Rules()
    return Rules(given.get("setsToWin", default.sets_to_win), given.get("setTarget", default.set_target),
                 given.get("decidingSetTarget", default.deciding_set_target))


def _fractions(value: Any, path: str) -> Iterator[str]:
    """25.0 is an integer to JSON Schema. A score is a whole number and is written as one. The
    schema has no field for any other kind of number, and it reports 25.5 itself."""
    if isinstance(value, float) and value.is_integer():
        yield f"{path}: must be written as a whole number, found {value}"
    elif isinstance(value, dict):
        for key, child in value.items():
            yield from _fractions(child, f"{path}.{key}")
    elif isinstance(value, list):
        for index, child in enumerate(value):
            yield from _fractions(child, f"{path}[{index}]")


def _rule_problems(document: Mapping[str, Any]) -> list[str]:
    rules, sets = _rules(document), document["sets"]
    problems = _source_problems(document["source"])
    won = {HOME: 0, AWAY: 0}
    decided: tuple[str, int] | None = None  # the winner of the match and the set that decided it
    every_set_final = True
    previous: tuple[int, int] | None = None  # the end of the last set with an interval, and its index
    for index, entry in enumerate(sets):
        where, number, home, away = f"$.sets[{index}]", index + 1, entry["home"], entry["away"]
        if decided is not None:
            problems.append(f"{where}: {decided[0]} had won the match with set {decided[1]}, so there was no set {number}")
        else:
            final = rules.is_final(number, home, away)
            every_set_final = every_set_final and final
            if final:
                side = HOME if home > away else AWAY
                won[side] += 1
                if won[side] == rules.sets_to_win:
                    decided = side, number
            else:
                deciding = ", the deciding set," if number == rules.deciding_set_number else ""
                target = rules.target(number)
                problems.append(f"{where}: {home}-{away} is not a final score: set {number}{deciding} ends at {target} "
                                f"points with a lead of {WIN_BY}, and beyond {target} at the first lead of {WIN_BY}")
            problems += _points_problems(where, number, entry, rules, final)

        start, end = entry.get("startMs"), entry.get("endMs")
        if (start is None) != (end is None):
            given, absent = ("startMs", "endMs") if end is None else ("endMs", "startMs")
            problems.append(f"{where}: {given} is given without {absent}; a set has both or neither")
        elif start is not None:
            if start >= end:
                problems.append(f"{where}: startMs ({start}) must be less than endMs ({end})")
            else:
                if previous is not None and start < previous[0]:
                    problems.append(f"{where}: startMs ({start}) is before endMs ({previous[0]}) of $.sets[{previous[1]}]; "
                                    "the sets must be in playing order and must not overlap")
                previous = end, index
    if decided is None and every_set_final:
        problems.append(f"$.sets: nobody won the match: HOME has {won[HOME]} and AWAY {won[AWAY]} of the "
                        f"{rules.sets_to_win} sets that win it")
    if not document["videoHoldsWholeMatch"] and all(entry.get("startMs") is None for entry in sets):
        problems.append("$.videoHoldsWholeMatch: is false and no set has startMs and endMs, so nothing can be compared; "
                        "note both for each set that the video shows from the first serve to the last ball")
    return problems


def _source_problems(source: Mapping[str, str]) -> list[str]:
    problems = []
    url, day = source["url"], source["retrievedOn"]
    try:
        parts = urlsplit(url)
        usable = parts.scheme in ("http", "https") and bool(parts.hostname) and url.isprintable() and " " not in url
    except ValueError:
        usable = False
    if not usable:
        problems.append(f"$.source.url: must be the http or https address where the score was read, found {url!r}")
    try:
        # fromisoformat alone also takes 20261120 and week dates.
        real = re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", day) is not None and bool(date.fromisoformat(day))
    except ValueError:
        real = False
    if not real:
        problems.append(f"$.source.retrievedOn: must be a date written YYYY-MM-DD, found {day!r}")
    return problems


def _points_problems(where: str, number: int, entry: Mapping[str, Any], rules: Rules, final: bool) -> list[str]:
    points = entry.get("points")
    if points is None:
        return []
    strange = sorted(set(points) - set(LETTERS))
    if strange:
        return [f"{where}.points: must hold only the letters H and A, found {', '.join(map(repr, strange))}"]
    home, away = points.count("H"), points.count("A")
    if (home, away) != (entry["home"], entry["away"]):
        return [f"{where}.points: holds {home} H and {away} A, but the set ended {entry['home']}-{entry['away']}"]
    if final:
        home = away = 0
        for position, letter in enumerate(points[:-1], start=1):
            home, away = home + (letter == "H"), away + (letter == "A")
            if rules.is_over(number, home, away):
                return [f"{where}.points: the set is over at {home}-{away} after {position} points, "
                        f"but the sequence has {len(points)}"]
    return []


def after_the_video(result: OfficialResult, duration_ms: int) -> list[str]:
    """The sets whose interval ends after the end of the video. Such an interval was noted on
    another timeline, and every rally would be looked for in the wrong place."""
    return [f"$.sets[{entry.number - 1}]: endMs ({entry.interval[1]}) is after the end of the video ({duration_ms} ms)"
            for entry in result.sets if entry.interval is not None and entry.interval[1] > duration_ms]


class Rally(NamedTuple):
    start_ms: int
    end_ms: int
    # HOME, AWAY or None: neither a person nor the analyzer named a winner.
    winner: str | None = None
    # A person chose the winner. Such a winner says nothing about the analyzer.
    winner_from_person: bool = False


class Order(NamedTuple):
    """Two sequences of the same length, laid side by side."""
    compared: int
    agree: int
    # (agree, compared) of the winners from one source; None when no winner came from it.
    person: tuple[int, int] | None
    analyzer: tuple[int, int] | None
    # The number of the point, the side that won it, and the rally at its place.
    first_difference: tuple[int, str, Rally] | None


@dataclass(frozen=True)
class Comparison:
    """The rallies of one set, or of the whole match, against its official points."""
    home: int
    away: int
    rallies: int
    meaning: str
    # The rallies won by (HOME, AWAY), or None with the reason below.
    winners: tuple[int, int] | None
    winners_not_compared: str | None
    order: Order | None
    order_not_compared: str | None

    @property
    def points(self) -> int:
        return self.home + self.away

    @property
    def difference(self) -> int:
        return self.rallies - self.points

    def checks(self) -> dict[str, bool]:
        """Whether each comparison that could be made agrees."""
        made = {"count": self.difference == 0}
        if self.winners is not None:
            made["winners per side"] = self.winners == (self.home, self.away)
        if self.order is not None:
            made["order"] = self.order.agree == self.order.compared
        return made


_NOT_COMPARED = {"rallies": None, "difference": None, "countAgrees": None, "meaning": None, "winners": None, "order": None}


def _comparison_dict(comparison: Comparison) -> dict[str, Any]:
    checks, order = comparison.checks(), comparison.order

    def share(counts: tuple[int, int] | None) -> dict[str, int] | None:
        return None if counts is None else {"agree": counts[0], "compared": counts[1]}

    return {
        "rallies": comparison.rallies, "difference": comparison.difference, "countAgrees": checks["count"],
        "meaning": comparison.meaning,
        "winners": None if comparison.winners is None else {
            "home": comparison.winners[0], "away": comparison.winners[1], "agrees": checks["winners per side"]},
        "winnersNotCompared": comparison.winners_not_compared,
        "order": None if order is None else {
            "agree": order.agree, "compared": order.compared, "agrees": checks["order"],
            "fromPerson": share(order.person), "fromAnalyzer": share(order.analyzer),
            "firstDifference": None if order.first_difference is None else {
                "point": order.first_difference[0], "official": order.first_difference[1],
                "rally": order.first_difference[2].winner,
                "startMs": order.first_difference[2].start_ms, "endMs": order.first_difference[2].end_ms}},
        "orderNotCompared": comparison.order_not_compared,
    }


class SetCheck(NamedTuple):
    official: OfficialSet
    comparison: Comparison | None
    not_compared: str | None


@dataclass(frozen=True)
class Check:
    sets: tuple[SetCheck, ...]
    # Rallies whose middle lies in no set interval; None when the sets were not compared.
    outside: int | None
    whole: Comparison | None
    whole_not_compared: str | None

    def checks(self) -> dict[str, bool]:
        """Every comparison that could be made, by name, and whether it agrees."""
        named = [(f"set {entry.official.number}", entry.comparison) for entry in self.sets] + [("whole match", self.whole)]
        return {f"{name} {what}": agrees for name, comparison in named if comparison is not None
                for what, agrees in comparison.checks().items()}

    @property
    def agrees(self) -> bool:
        return all(self.checks().values())

    def to_dict(self) -> dict[str, Any]:
        """The same facts as the text output. What was not compared is null, with the reason beside it."""
        def filled(home: int, away: int, comparison: Comparison | None, reason: str | None) -> dict[str, Any]:
            return {"home": home, "away": away, "points": home + away, "notCompared": reason,
                    **(_comparison_dict(comparison) if comparison is not None
                       else {**_NOT_COMPARED, "winnersNotCompared": reason, "orderNotCompared": reason})}

        home, away = (sum(getattr(entry.official, side) for entry in self.sets) for side in ("home", "away"))
        return {
            "agrees": self.agrees,
            "differences": [name for name, agrees in self.checks().items() if not agrees],
            "sets": [{"set": entry.official.number, **filled(entry.official.home, entry.official.away,
                                                             entry.comparison, entry.not_compared)} for entry in self.sets],
            "ralliesOutsideSets": self.outside,
            "wholeMatch": filled(home, away, self.whole, self.whole_not_compared),
        }


def compare(result: OfficialResult, rallies: Sequence[Rally]) -> Check:
    """Compare the counted rallies of one video with the official result.

    The sets are compared one by one when each has an interval, and the whole match always. When
    the video does not hold the whole match, only the sets with an interval are compared.
    """
    ordered = sorted(rallies, key=lambda rally: (rally.start_ms, rally.end_ms))
    without = [entry.number for entry in result.sets if entry.interval is None]
    if result.video_holds_whole_match and without:
        reason = f"the sets are compared only when each has an interval, and there is none for set(s) {', '.join(map(str, without))}"
        return Check(tuple(SetCheck(entry, None, reason) for entry in result.sets), None,
                     _compare_group(result.sets, ordered,
                                    others="without the sets, errors in different sets can cancel each other too"), None)

    groups: dict[int, list[Rally]] = {entry.number: [] for entry in result.sets if entry.interval is not None}
    outside = []
    for rally in ordered:
        number = _set_of(rally, result.sets)
        (outside if number is None else groups[number]).append(rally)
    sets = tuple(
        SetCheck(entry, None, "the set has no interval, and the video does not hold the whole match")
        if entry.interval is None else SetCheck(entry, _compare_group([entry], groups[entry.number]), None)
        for entry in result.sets)
    if not result.video_holds_whole_match:
        return Check(sets, len(outside), None, "the result file states that the video does not hold the whole match")
    # The sets prove more than the totals do: what one set lacks, a surplus elsewhere can not make up for.
    differences = [entry.comparison.difference for entry in sets]
    return Check(sets, len(outside), _compare_group(
        result.sets, ordered, missing=sum(max(0, -difference) for difference in differences),
        surplus=sum(max(0, difference) for difference in differences) + len(outside)), None)


def _set_of(rally: Rally, sets: Sequence[OfficialSet]) -> int | None:
    # Twice the middle of the rally, so that it stays a whole number.
    middle = rally.start_ms + rally.end_ms
    for entry in sets:
        if entry.interval is not None and 2 * entry.interval[0] <= middle <= 2 * entry.interval[1]:
            return entry.number
    return None


def _compare_group(sets: Sequence[OfficialSet], rallies: Sequence[Rally], *, missing: int = 0, surplus: int = 0,
                   others: str | None = None) -> Comparison:
    """Compare rallies in time order with the points of one or more sets. `missing` and `surplus`
    are what the single sets already proved about the same rallies. `others` is added to what the
    count proves."""
    home, away = sum(entry.home for entry in sets), sum(entry.away for entry in sets)
    count, points = len(rallies), home + away
    missing, surplus = max(missing, points - count), max(surplus, count - points)
    unknown = sum(rally.winner is None for rally in rallies)
    # "Every rally has a winner" is also true of no rally at all, which would report 0 won rallies as a finding.
    winners_reason = ("there is no rally" if not rallies
                      else f"{unknown} of {count} rallies have no winner" if unknown else None)
    without_sequence = [entry.number for entry in sets if entry.points is None]
    order_reason = None
    if without_sequence:
        order_reason = ("the result file gives no point-by-point sequence" if len(without_sequence) == len(sets) else
                        f"the result file gives no point-by-point sequence for set(s) {', '.join(map(str, without_sequence))}")
    elif winners_reason is not None:
        order_reason = winners_reason
    elif count != points:
        order_reason = f"{points} points and {count} rallies: sequences of different length are not aligned"
    elif missing or surplus:
        order_reason = "the counts differ inside the sets, so the two sequences do not line up"
    return Comparison(
        home, away, count, _meaning(missing, surplus) + (f"; {others}" if others else ""),
        None if winners_reason else tuple(sum(rally.winner == side for rally in rallies) for side in SIDES), winners_reason,
        None if order_reason else _order("".join(entry.points for entry in sets), rallies), order_reason)


def _meaning(missing: int, surplus: int) -> str:
    proven = []
    if missing:
        proven.append(f"at least {missing} {'rally was' if missing == 1 else 'rallies were'} missed or merged, unless the "
                      "referee gave a point without a rally (a penalty)")
    if surplus:
        proven.append(f"at least {surplus} {'rally is' if surplus == 1 else 'rallies are'} extra, split or replayed "
                      "(a replayed rally is a legal rally that gives no point)")
    return "; ".join(proven) or ("the count agrees; a missed and an extra rally can still cancel each other, and the "
                                 "boundaries were not checked")


def _order(points: str, rallies: Sequence[Rally]) -> Order:
    pairs = [(LETTERS[letter], rally) for letter, rally in zip(points, rallies, strict=True)]

    def share(from_person: bool) -> tuple[int, int] | None:
        same = [side == rally.winner for side, rally in pairs if rally.winner_from_person == from_person]
        return (sum(same), len(same)) if same else None

    first = next(((number, side, rally) for number, (side, rally) in enumerate(pairs, start=1) if side != rally.winner), None)
    return Order(len(pairs), sum(side == rally.winner for side, rally in pairs), share(True), share(False), first)
