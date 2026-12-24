"""Comparison of a rally list with the scout file of the same match, rally by rally.

A scout rally is known from its serve to its last contact. It ended some time after that and before
the scout wrote the point (see scout.py), so no line gives its end. From this follow the rules here:

- A prediction touches a rally when it covers at least TOUCH_MS of the time from the serve to the last
  contact, or starts within START_LIMITS_MS[-1] of the serve and ends after it. Between the last
  contact and the point the teams already celebrate. A prediction that lies only there has not found
  the rally: an analyzer that reported the pauses instead of the rallies would find every one.
- Predictions and rallies are paired one to one, in the order of play, so that the paired ones share as
  much time as possible. What is left over tells the kind of error. A rally whose only predictions belong
  to other rallies is joined with them, and a prediction whose only rallies have another one is a piece
  of a split rally. So every rally and every prediction is counted exactly once.
- A prediction that touches nothing is extra, unless it lies in a stretch about which the file does not
  tell what was played.
- Only the start has an error. For the end the file proves two things: a prediction that ends before
  the last contact ends too early, and one that ends after the point was written ends too late. By more
  than ENDS_TOLERANCE_MS such an end differs, or a list of blips at the serves would agree, and so would
  one rally that never ends.
- The file can know the serve of a rally and not its length, because the last contact has no second. Then
  play is proven only for the second of the serve. A prediction that touches no rally and lies between this
  serve and its point is unclear, and so is the rally: nobody can tell a late start from the celebration
  after a rally that was missed. Both are wrong, so the starts differ.

The shift. The times of the file can be those of another upload of the video. A wrong offset can make
a bad analysis look good, because whoever tries many offsets finds one that fits by chance. So:
- compare() uses the offset it is given and nothing here applies another one.
- look_for_shift() also counts the starts that fit at the best offset far from the one in question.
  Chance alone brings that many, and an offset stands out only when it brings twice as much.
- A shifted file and an analyzer that starts every rally late by the same time look the same from here.
  Only the video tells them apart, so a suggested offset always comes with that sentence.
- An offset that puts a rally outside the video is refused, because it would hide missed rallies.

No ratio is computed at any sample size.
"""
from __future__ import annotations

import math
from collections import Counter
from dataclasses import dataclass
from typing import Any, NamedTuple, Sequence

import numpy as np

from .official import Rally as Prediction
from .scout import Rally, Scout

FOUND, JOINED, SPLIT, MISSED, NOT_COMPARED = "FOUND", "JOINED", "SPLIT", "MISSED", "NOT_COMPARED"
EXTRA, UNCLEAR = "EXTRA", "UNCLEAR"
BEFORE, BETWEEN, AFTER = "beforeFirstServe", "betweenSets", "afterLastPoint"

SECOND_MS = 1_000  # the resolution of the file
TOUCH_MS = 1_000
START_LIMITS_MS = (1_000, 2_000)
# The scout types a contact up to a second or two after it.
ENDS_TOLERANCE_MS = 2_000

# An offset is suggested when it fits at least this many serves and half of all, twice as many as any
# offset further away than FAR_MS, and half as many again as the offset in use. Without the half, an
# analyzer that reports what follows a rally would get the offset that hides it.
MIN_FITS = 10
FAR_MS = 10_000
# No recording is a day apart from its scout file. Larger offsets are neither accepted nor looked at.
MAX_OFFSET_MS = 86_400_000
# A smaller set can miss half of its starts by chance.
MIN_SET = 5

COLUMNS = ("set", "order", "start", "start_ms", "status", "predicted_start_ms", "predicted_end_ms", "start_error_ms", "winner")


class _Placed(NamedTuple):
    """A scout rally on the timeline of the predictions."""
    row: int
    start: int
    # The end of the second of the last contact: up to here the file proves play. Without a second for that
    # contact it is the end of the second of the serve.
    play_end: int
    # The end of the second in which the point was written, or None.
    written: int | None
    # None, or how long the rally can have lasted when its last contact has no second.
    open_until: float | None


def _place(scout: Scout, offset_ms: int) -> list[_Placed]:
    rows = [(row, rally) for row, rally in enumerate(scout.rallies) if rally.start_s is not None]
    placed = []
    for (row, rally), after in zip(rows, [*(rally.start_s for _, rally in rows[1:]), None]):
        proven, open_until = rally.last_contact_s, None
        if proven is None:
            latest = after if rally.written_s is None else rally.written_s
            proven, open_until = rally.start_s, math.inf if latest is None else latest * SECOND_MS + offset_ms
        placed.append(_Placed(row, rally.start_s * SECOND_MS + offset_ms, (proven + 1) * SECOND_MS + offset_ms,
                              None if rally.written_s is None else (rally.written_s + 1) * SECOND_MS + offset_ms, open_until))
    return placed


def outside_video(scout: Scout, offset_ms: int, duration_ms: int | None) -> tuple[int, int]:
    """How many rallies start before the video, and how many are still played after its end."""
    placed = _place(scout, offset_ms)
    return (sum(rally.start < -SECOND_MS for rally in placed),
            0 if duration_ms is None else sum(rally.play_end - SECOND_MS > duration_ms + SECOND_MS for rally in placed))


class Row(NamedTuple):
    rally: Rally
    # On the timeline of the predictions; None: the file does not tell when the rally started.
    start_ms: int | None
    status: str
    # The one paired with the rally, or for a joined rally the one that covers most of it.
    prediction: Prediction | None
    # Whether a prediction lies in it that is paired with no rally, so that it is in pieces. A joined rally can be that too.
    in_pieces: bool = False

    @property
    def start_error_ms(self) -> int | None:
        """Predicted minus scouted start of a found rally. A joined or split one has no start of its own."""
        return self.prediction.start_ms - self.start_ms if self.status == FOUND else None


class Seen(NamedTuple):
    prediction: Prediction
    status: str
    # For an extra one: the set it lies in, or BEFORE, BETWEEN or AFTER.
    where: int | str | None = None
    # An extra one that starts after the last contact of a rally and before its point was written.
    after_last_contact: bool = False


class Sides(NamedTuple):
    """Winners, or servers, of the found rallies against the scout file. None: nothing to compare."""
    person: tuple[int, int] | None  # (agree, compared)
    analyzer: tuple[int, int] | None
    # Found rallies that the prediction, or the scout file, names no side for.
    not_predicted: int
    in_doubt: int
    not_compared: str | None

    @property
    def agrees(self) -> bool | None:
        shares = [share for share in (self.person, self.analyzer) if share is not None]
        return all(agree == compared for agree, compared in shares) if shares else None


@dataclass(frozen=True)
class Comparison:
    scout: Scout
    offset_ms: int
    rows: tuple[Row, ...]
    seen: tuple[Seen, ...]

    def count(self, status: str, set_number: int | None = None) -> int:
        return sum(row.status == status and set_number in (None, row.rally.set_number) for row in self.rows)

    def predicted(self, status: str, where: int | str | None = None) -> int:
        return sum(seen.status == status and where in (None, seen.where) for seen in self.seen)

    def start_errors(self, set_number: int | None = None) -> list[int]:
        return [row.start_error_ms for row in self.rows if row.status == FOUND and set_number in (None, row.rally.set_number)]

    def starts_within(self, limit_ms: int) -> int:
        return sum(abs(error) <= limit_ms for error in self.start_errors())

    def ends(self) -> dict[str, int]:
        """What the file proves about the ends of the found rallies."""
        counts = dict.fromkeys(("beforeLastContact", "afterPointWritten", "between", "pointTimeUnknown", "lastContactUnknown", "beyondTolerance"), 0)
        for row in self.rows:
            if row.status != FOUND:
                continue
            end, rally = row.prediction.end_ms - self.offset_ms, row.rally
            early = 0 if rally.last_contact_s is None else rally.last_contact_s * SECOND_MS - end
            late = 0 if rally.written_s is None else end - (rally.written_s + 1) * SECOND_MS
            counts["beforeLastContact" if early > 0 else "afterPointWritten" if late > 0 else "pointTimeUnknown" if rally.written_s is None
                   else "lastContactUnknown" if rally.last_contact_s is None else "between"] += 1
            counts["beyondTolerance"] += max(early, late) > ENDS_TOLERANCE_MS
        return counts

    def sides(self, field: str) -> Sides:
        """Compare `field` ("winner" or "server") of the found rallies."""
        found = [row for row in self.rows if row.status == FOUND]
        named = [row for row in found if getattr(row.prediction, field) is not None]
        usable = [row for row in named if getattr(row.rally, field) is not None]

        def share(from_person: bool) -> tuple[int, int] | None:
            same = [getattr(row.prediction, field) == getattr(row.rally, field) for row in usable
                    if (field == "winner" and row.prediction.winner_from_person) == from_person]
            return (sum(same), len(same)) if same else None

        reason = None if usable else (
            "no rally was found" if not found else f"the predictions name no {field}" if not named
            else f"the scout file leaves the {field} of these rallies in doubt")
        return Sides(share(True), share(False), len(found) - len(named), len(named) - len(usable), reason)

    def checks(self) -> dict[str, bool]:
        """Every comparison that could be made, and whether it agrees."""
        made = {"rallies": all(row.status in (FOUND, NOT_COMPARED, UNCLEAR) for row in self.rows), "extra predictions": not self.predicted(EXTRA)}
        errors, unclear = self.start_errors(), self.count(UNCLEAR)
        if errors or unclear:
            # No prediction starts near the serve of an unclear rally.
            made["starts"] = not unclear and self.starts_within(START_LIMITS_MS[-1]) == len(errors)
        if any(row.status == FOUND and (row.rally.last_contact_s is not None or row.rally.written_s is not None) for row in self.rows):
            made["ends"] = not self.ends()["beyondTolerance"]
        made.update((f"{field}s", agrees) for field in ("winner", "server") if (agrees := self.sides(field).agrees) is not None)
        return made

    @property
    def agrees(self) -> bool:
        return all(self.checks().values())

    def _tally(self, set_number: int | None = None) -> dict[str, Any]:
        errors = self.start_errors(set_number)
        return {
            "rallies": sum(set_number in (None, row.rally.set_number) for row in self.rows),
            **{name: self.count(status, set_number) for name, status in (
                ("found", FOUND), ("missed", MISSED), ("joined", JOINED), ("split", SPLIT), ("unclear", UNCLEAR), ("notCompared", NOT_COMPARED))},
            "extra": self.predicted(EXTRA, set_number), "medianStartErrorMs": _median(errors)}

    def summary(self) -> dict[str, int]:
        """The counts that tell two offsets apart."""
        limit = START_LIMITS_MS[-1]
        return {**{name: self.count(status) for name, status in (("found", FOUND), ("missed", MISSED), ("joined", JOINED), ("split", SPLIT))},
                "extra": self.predicted(EXTRA), f"startsWithin{limit}Ms": self.starts_within(limit)}

    def to_dict(self) -> dict[str, Any]:
        """The same facts as the text output. What was not compared is null, with the reason beside it."""
        def sides(field: str) -> dict[str, Any]:
            result = self.sides(field)
            return {**{name: None if share is None else {"agree": share[0], "compared": share[1]}
                       for name, share in (("fromPerson", result.person), ("fromAnalyzer", result.analyzer))},
                    "notPredicted": result.not_predicted, "inDoubtInScoutFile": result.in_doubt, "notCompared": result.not_compared}

        errors = np.abs(self.start_errors())
        return {
            "agrees": self.agrees,
            "differences": [name for name, agrees in self.checks().items() if not agrees],
            "sets": [{"set": entry.number, "home": entry.home, "away": entry.away, **self._tally(entry.number)} for entry in self.scout.sets],
            "total": self._tally(),
            "predictions": {
                "counted": len(self.seen),
                **{name: self.predicted(status) for name, status in (
                    ("found", FOUND), ("joined", JOINED), ("split", SPLIT), ("extra", EXTRA), ("unclear", UNCLEAR))},
                # The rallies that "split" lie in. A joined one can be among them, and then it is not in the total of the split ones.
                "splitRallies": sum(row.in_pieces for row in self.rows),
                "splitRalliesAlsoJoined": sum(row.in_pieces and row.status == JOINED for row in self.rows),
                "extraOutsideSets": {where: self.predicted(EXTRA, where) for where in (BEFORE, BETWEEN, AFTER)},
                "extraAfterLastContact": sum(seen.after_last_contact for seen in self.seen)},
            "startError": {
                "compared": len(errors), "medianAbsMs": _median(errors),
                "p90AbsMs": float(np.percentile(errors, 90)) if len(errors) else None,
                "medianMs": _median(self.start_errors()), "fileResolutionMs": SECOND_MS,
                **{f"within{limit}Ms": self.starts_within(limit) if len(errors) else None for limit in START_LIMITS_MS}},
            "ends": {**self.ends(), "toleranceMs": ENDS_TOLERANCE_MS} if len(errors) else None,
            "winners": sides("winner"), "servers": sides("server"),
        }

    def csv_rows(self) -> list[list[Any]]:
        """One line for each rally of the scout file, under COLUMNS. An empty cell is a value that does not exist."""
        return [["" if value is None else value for value in (
            row.rally.set_number, row.rally.point, None if row.start_ms is None else clock(row.start_ms), row.start_ms, row.status,
            row.prediction and row.prediction.start_ms, row.prediction and row.prediction.end_ms, row.start_error_ms, row.rally.winner)]
            for row in self.rows]


def clock(ms: int) -> str:
    """H:MM:SS as a player shows it."""
    seconds = max(ms, 0) // 1_000
    return f"{seconds // 3600}:{seconds // 60 % 60:02d}:{seconds % 60:02d}"


def _median(values: Sequence[float]) -> float | None:
    return float(np.median(values)) if len(values) else None


def compare(scout: Scout, predictions: Sequence[Prediction], offset_ms: int = 0) -> Comparison:
    """Compare the counted rallies of one video with its scout file. No two predictions may share time.
    `offset_ms` is added to every time of the scout file."""
    ordered = sorted(predictions, key=lambda prediction: (prediction.start_ms, prediction.end_ms))
    placed = _place(scout, offset_ms)
    shared = _shared_time(placed, ordered)
    pairs = _pair(len(placed), len(ordered), shared)
    paired_with = {prediction: rally for rally, prediction in pairs.items()}
    # Leftovers that touch something make the pair at the other end a joined or a split one.
    joining = {prediction for rally, prediction in shared if rally not in pairs}
    split = {rally for rally, prediction in shared if prediction not in paired_with}
    touching = {prediction for _, prediction in shared}
    alone = [prediction for index, prediction in enumerate(ordered) if index not in touching]

    rows = [Row(rally, None, NOT_COMPARED, None) for rally in scout.rallies]
    for index, rally in enumerate(placed):
        if index in pairs:
            prediction = pairs[index]
            status = JOINED if prediction in joining else SPLIT if index in split else FOUND
        else:
            prediction = max((other for touched, other in shared if touched == index), key=lambda other: shared[index, other], default=None)
            status = JOINED if prediction is not None else UNCLEAR if _may_hold(rally, alone) else MISSED
        rows[rally.row] = Row(scout.rallies[rally.row], rally.start, status, None if prediction is None else ordered[prediction], index in split)

    def look_at(index: int, prediction: Prediction) -> Seen:
        if index in paired_with:
            return Seen(prediction, rows[placed[paired_with[index]].row].status)
        if index in touching:
            return Seen(prediction, SPLIT)
        if _in_stretch(prediction, scout, offset_ms):
            return Seen(prediction, UNCLEAR)
        return Seen(prediction, EXTRA, _where(prediction, scout, placed), any(
            rally.written is not None and rally.open_until is None and rally.play_end <= prediction.start_ms < rally.written for rally in placed))

    return Comparison(scout, offset_ms, tuple(rows), tuple(look_at(index, prediction) for index, prediction in enumerate(ordered)))


def _shared_time(placed: Sequence[_Placed], ordered: Sequence[Prediction]) -> dict[tuple[int, int], int]:
    """(rally, prediction) -> the shared time in ms plus 1, for each pair that touches."""
    shared = {}
    first = 0
    for index, rally in enumerate(placed):
        while first < len(ordered) and ordered[first].end_ms <= rally.start:
            first += 1
        for other in range(first, len(ordered)):
            prediction = ordered[other]
            if prediction.start_ms > max(rally.play_end, rally.start + START_LIMITS_MS[-1]):
                break
            overlap = min(prediction.end_ms, rally.play_end) - max(prediction.start_ms, rally.start)
            if overlap >= TOUCH_MS or abs(prediction.start_ms - rally.start) <= START_LIMITS_MS[-1]:
                shared[index, other] = max(overlap, 0) + 1
    return shared


def _pair(rallies: int, predictions: int, shared: dict[tuple[int, int], int]) -> dict[int, int]:
    """Rally -> prediction, one to one and in the same order, with the largest total of shared time.

    Rallies share no time with each other and predictions neither, so the best pairing keeps the order."""
    best = [[0] * (predictions + 1) for _ in range(rallies + 1)]
    for rally in range(1, rallies + 1):
        for prediction in range(1, predictions + 1):
            pair = shared.get((rally - 1, prediction - 1))
            skip = max(best[rally - 1][prediction], best[rally][prediction - 1])
            best[rally][prediction] = skip if pair is None else max(skip, best[rally - 1][prediction - 1] + pair)
    pairs = {}
    rally, prediction = rallies, predictions
    while rally and prediction:
        if best[rally][prediction] == best[rally - 1][prediction]:
            rally -= 1
        elif best[rally][prediction] == best[rally][prediction - 1]:
            prediction -= 1
        else:
            rally, prediction = rally - 1, prediction - 1
            pairs[rally] = prediction
    return pairs


def _lies_in(prediction: Prediction, start: float, end: float) -> bool:
    """Whether a prediction covers TOUCH_MS of a time, or lies in it with all of its own when it is shorter."""
    return min(prediction.end_ms, end) - max(prediction.start_ms, start) >= min(TOUCH_MS, prediction.end_ms - prediction.start_ms)


def _may_hold(rally: _Placed, alone: Sequence[Prediction]) -> bool:
    """Whether a prediction that touches no rally lies where a rally of unknown length may still have been played."""
    return rally.open_until is not None and any(_lies_in(prediction, rally.start, rally.open_until) for prediction in alone)


def _in_stretch(prediction: Prediction, scout: Scout, offset_ms: int) -> bool:
    return any(_lies_in(prediction, -math.inf if stretch.start_s is None else stretch.start_s * SECOND_MS + offset_ms,
                        math.inf if stretch.end_s is None else stretch.end_s * SECOND_MS + offset_ms) for stretch in scout.stretches)


def _where(prediction: Prediction, scout: Scout, placed: Sequence[_Placed]) -> int | str:
    """The set whose first serve and last point enclose the middle of a prediction."""
    # Twice the middle, in whole numbers: a broken list can hold a time that fits no float.
    middle = prediction.start_ms + prediction.end_ms
    if middle < 2 * placed[0].start:
        return BEFORE
    ends: dict[int, tuple[int, int]] = {}
    for rally in placed:
        number = scout.rallies[rally.row].set_number
        ends[number] = ends.get(number, (rally.start,))[0], rally.written or rally.play_end
    for number, (start, end) in ends.items():
        if 2 * start <= middle <= 2 * end:
            return number
    return BETWEEN if middle < 2 * placed[-1].start else AFTER


@dataclass(frozen=True)
class Shift:
    """What the starts say about the offset between the file and the video."""
    offset_ms: int
    serves: int
    # Serves with a prediction that starts within START_LIMITS_MS[-1], at the offset in use.
    fits: int
    # The best count at an offset more than FAR_MS away from the suggested one, or from the one in use.
    fits_elsewhere: int
    # Sets of which less than half fit the offset in use.
    sets_against_offset: tuple[int, ...]
    suggested_offset_ms: int | None = None
    suggested_fits: int | None = None
    # Sets of which less than half fit the suggested offset.
    sets_against: tuple[int, ...] = ()

    @property
    def stands_out(self) -> bool:
        """Whether the starts fit the offset in use better than chance."""
        return self.fits >= MIN_FITS and self.fits >= 2 * self.fits_elsewhere

    def to_dict(self) -> dict[str, Any]:
        return {"serves": self.serves, "startsThatFit": self.fits, "startsThatFitElsewhere": self.fits_elsewhere,
                "fitWithinMs": START_LIMITS_MS[-1], "standsOut": self.stands_out if self.suggested_offset_ms is None else False,
                "setsAgainstOffset": list(self.sets_against_offset),
                "suggestedOffsetMs": self.suggested_offset_ms, "startsThatFitSuggested": self.suggested_fits,
                "setsAgainstSuggestion": None if self.suggested_offset_ms is None else list(self.sets_against)}


def look_for_shift(scout: Scout, predictions: Sequence[Prediction], offset_ms: int, duration_ms: int | None = None) -> Shift:
    """Count the starts that fit at `offset_ms` and look for one offset that fits far more of them.

    Offsets are tried in whole seconds, the resolution of the file, and only where every rally lies in the video."""
    rallies = [rally for rally in scout.rallies if rally.start_s is not None]
    serves = [rally.start_s * SECOND_MS for rally in rallies]
    starts = sorted(prediction.start_ms for prediction in predictions)
    fitting_here = _fits(serves, starts, offset_ms)
    here, against_here = sum(error is not None for error in fitting_here), _sets_against(rallies, fitting_here)
    reach = START_LIMITS_MS[-1] // SECOND_MS
    # Filtered before numpy sees them: a broken list can hold a time that fits no integer type.
    gaps = [start - serve for start in starts for serve in serves if abs(start - serve) <= MAX_OFFSET_MS]
    if not gaps:
        return Shift(offset_ms, len(serves), here, 0, against_here)

    seconds = np.rint(np.array(gaps) / SECOND_MS).astype(np.int64)
    lowest = int(seconds.min()) - reach
    offsets = np.arange(lowest, int(seconds.max()) + reach + 1)
    # How many pairs of a serve and a start lie within the reach of each offset. A start can be near two
    # serves, so this is never less than the number of serves that fit.
    votes = np.convolve(np.bincount(seconds - lowest, minlength=len(offsets)), np.ones(2 * reach + 1, dtype=np.int64), "same")
    allowed = offsets * SECOND_MS + serves[0] >= -SECOND_MS
    if duration_ms is not None:
        latest = max(rally.start_s if rally.last_contact_s is None else rally.last_contact_s for rally in rallies) * SECOND_MS
        allowed &= offsets * SECOND_MS + latest <= duration_ms + SECOND_MS
    offsets, votes = offsets[allowed] * SECOND_MS, votes[allowed]

    def best(away_from: int | None) -> tuple[int, int | None]:
        """The largest number of fits, and its offset. Leaves out the offsets near `away_from`."""
        most, at = 0, None
        for index in np.argsort(-votes, kind="stable"):
            if votes[index] <= most:
                break
            candidate = int(offsets[index])
            if away_from is None or abs(candidate - away_from) > FAR_MS:
                count = sum(error is not None for error in _fits(serves, starts, candidate))
                if count > most:
                    most, at = count, candidate
        return most, at

    _, candidate = best(None)
    if candidate is not None:
        # The middle of the starts that fit, not the edge of the reach.
        errors = [error for error in _fits(serves, starts, candidate) if error is not None]
        centred = candidate + round(float(np.median(errors)) / SECOND_MS) * SECOND_MS
        candidate = centred if centred in offsets else candidate
        fitting = _fits(serves, starts, candidate)
        fits = sum(error is not None for error in fitting)
        elsewhere = best(candidate)[0]
        if (abs(candidate - offset_ms) >= START_LIMITS_MS[-1] and fits >= max(MIN_FITS, len(serves) / 2, 2 * elsewhere)
                and 2 * fits >= 3 * here):
            return Shift(offset_ms, len(serves), here, elsewhere, against_here, candidate, fits, _sets_against(rallies, fitting))
    return Shift(offset_ms, len(serves), here, best(offset_ms)[0], against_here)


def _sets_against(rallies: Sequence[Rally], fitting: Sequence[int | None]) -> tuple[int, ...]:
    """The sets of which less than half of the serves fit an offset. The clock can differ there: the video was cut."""
    size = Counter(rally.set_number for rally in rallies)
    fit_in = Counter(rally.set_number for rally, error in zip(rallies, fitting) if error is not None)
    return tuple(number for number in sorted(size) if size[number] >= MIN_SET and 2 * fit_in[number] < size[number])


def _fits(serves: Sequence[int], starts: Sequence[int], offset_ms: int) -> list[int | None]:
    """For each serve the error of the prediction that starts near it, or None. No start is used twice."""
    errors: list[int | None] = []
    position = 0
    for serve in serves:
        while position < len(starts) and starts[position] < serve + offset_ms - START_LIMITS_MS[-1]:
            position += 1
        if position < len(starts) and starts[position] <= serve + offset_ms + START_LIMITS_MS[-1]:
            errors.append(starts[position] - serve - offset_ms)
            position += 1
        else:
            errors.append(None)
    return errors
