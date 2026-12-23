"""Strict reader of a Data Volley scout file (.dvw): its rallies and their place in the video.

A scout codes a match touch by touch. Each line of the section [3SCOUT] is one code with the set,
the clock and, when the file was linked to a video, the second of that video. The reader takes four
kinds of lines (serves, other contacts, points and set ends), the table [3SET] and the number of
camera lines in [3VIDEO]. It gives one Rally for each point that has a serve line.

What the times mean:
- They are whole seconds.
- The line of the serve is a good start of the rally.
- The line of the point was written when the scout pressed the key, some seconds after the ball was
  down. The end of a rally is in no line. It lies somewhere from the last contact to that line.

Names. The file is full of them: players, teams, coaches, referees, halls, and a video path that can
carry any of them. A finding or an error gives the number of a line and never its text, no field of
the result can hold text from the file, and nothing here repeats a player number either.

The file is checked against the rules of the game, because nothing else says whether it is whole.
Two kinds of breaks:
- ScoutError, the file is unusable: a rally could stand in the wrong place or twice, or it can not be
  told what a line says. Then a missed rally would say something about the file and not about the
  analysis.
- Finding, a warning with its line: the other rallies stay right. What the break puts in doubt is
  None, and a time about which the file does not tell what was played is a Stretch, so that nobody
  counts a prediction there as wrong.
"""
from __future__ import annotations

import codecs
import re
from dataclasses import dataclass, replace
from typing import Iterator, NamedTuple, Sequence

from . import official

HOME, AWAY = official.SIDES
SIDE_OF = {"*": HOME, "a": AWAY}
OTHER = {HOME: AWAY, AWAY: HOME}

# The scout types while the ball is in play, so lines that belong together can be this far out of order.
SLACK_S = 2
# More lines than this repeat one cause, such as a file of another program.
MAX_PROBLEMS = 20

_READ = ("3DATAVOLLEYSCOUT", "3SET", "3VIDEO", "3SCOUT")
_SECTION = re.compile(r"\[(3[A-Z-]+)\]")
_WHO = r"([*a])[0-9$~]{2}"
_SERVE = re.compile(_WHO + "S")
_CONTACT = re.compile(_WHO + "[REABDF]")
_POINT = re.compile(r"([*a])p([0-9]{1,3}):([0-9]{1,3})")
_SET_END = re.compile(r"\*\*([1-9])set")
# Setter, rotation, substitution, timeout, and the point that the program adds by itself.
_WITHOUT_CONTACT = re.compile(r"[*a](?:P|z|c|T|\$\$&)")
_FINAL = re.compile(r" *([0-9]{1,3}) *- *([0-9]{1,3}) *")

# Fields of a scout line, counted from 0.
_SET_FIELD, _FILE_FIELD, _SECOND_FIELD = 8, 11, 12


class ScoutError(Exception):
    """The file can not be used. `problems` lists every finding, without any text of the file."""

    def __init__(self, problems: Sequence[str]):
        super().__init__("\n".join(problems))
        self.problems = list(problems)


class Finding(NamedTuple):
    line: int
    text: str


class Stretch(NamedTuple):
    """A time about which the file does not tell what was played. None: open on this side."""
    start_s: int | None
    end_s: int | None


class SetScore(NamedTuple):
    number: int
    # The last score in the point lines.
    home: int
    away: int


@dataclass(frozen=True)
class Rally:
    set_number: int
    # The number of the point in its set, which is the sum of the score after the rally.
    point: int
    # The line of the serve.
    line: int
    # None: the serve has no video second.
    start_s: int | None
    last_contact_s: int | None
    # When the point was written, always after the end of the rally.
    written_s: int | None
    # None: the file contradicts itself about it.
    server: str | None
    winner: str | None


@dataclass(frozen=True)
class Scout:
    rallies: tuple[Rally, ...]
    sets: tuple[SetScore, ...]
    stretches: tuple[Stretch, ...]
    findings: tuple[Finding, ...]
    # Points of the score that have no serve line: a sanction, or a rally that was not scouted.
    points_without_rally: int
    camera_lines: int


def read(data: bytes) -> Scout:
    """The rallies in the bytes of a scout file. Raises ScoutError with every reason not to use it."""
    lines = _lines(data)
    sections: dict[str, list[tuple[int, str]]] = {}
    twice: list[str] = []
    content: list[tuple[int, str]] | None = None
    for number, line in enumerate(lines, start=1):
        header = _SECTION.fullmatch(line.rstrip(" "))
        if header is None:
            if content is not None:
                content.append((number, line))
        else:
            if header[1] in sections and header[1] in _READ:
                twice.append(f"line {number}: the section [{header[1]}] starts a second time")
            content = sections.setdefault(header[1], [])
    missing = [name for name in ("3DATAVOLLEYSCOUT", "3SCOUT") if name not in sections]
    if missing:
        raise ScoutError(["is not a Data Volley scout file: it has no section " + " and no section ".join(f"[{name}]" for name in missing)])
    if twice:
        # Two matches in one file, or one that was pasted together: every rally could be there twice.
        raise ScoutError(twice[:MAX_PROBLEMS])

    match = _Match(_final_scores(sections.get("3SET", [])))
    for number, line in sections["3SCOUT"]:
        # Old files end with a NUL or an end-of-file mark.
        if line.strip(" \t\0\x1a"):
            match.take(number, line)
    return match.result(sum("=" in line for _, line in sections.get("3VIDEO", [])))


def _lines(data: bytes) -> list[str]:
    """The lines of the file with one character for each byte.

    A file is in the code page of the computer that wrote it and does not always name it. Everything
    the reader looks at is ASCII, and in the Windows code pages, those of two bytes included, and in
    UTF-8 no letter contains the byte of a line end or of a semicolon. So the bytes are split and the
    text is never decoded: no byte is undefined, and no letter turns into a line end, as 0x85 does in
    str.splitlines().
    """
    if data.startswith((codecs.BOM_UTF16_LE, codecs.BOM_UTF16_BE)):
        data = data.decode("utf-16", "replace").encode("ascii", "replace")
    data = data.removeprefix(codecs.BOM_UTF8)
    return [line.rstrip(b"\r").decode("latin-1") for line in data.split(b"\n")]


def _final_scores(table: Sequence[tuple[int, str]]) -> dict[int, tuple[int, int, int]]:
    """Set number -> (line, HOME, AWAY) for each row of [3SET] that carries a final score."""
    scores = {}
    for set_number, (line, text) in enumerate(table, start=1):
        fields = text.split(";")
        final = _FINAL.fullmatch(fields[4]) if len(fields) > 4 else None
        if final:
            scores[set_number] = line, int(final[1]), int(final[2])
    return scores


class _Serve(NamedTuple):
    line: int
    side: str
    second: int | None


class _Set:
    """One set while its lines are read."""

    def __init__(self, number: int, line: int):
        self.number = number
        self.line = line  # the last point, or the first line while there is none
        self.home = self.away = 0
        # The side that must serve next; None when the file does not settle it.
        self.next_server: str | None = None
        self.end_line_seen = False
        self.closed = False


class _Match:
    """Takes the lines of [3SCOUT] in order and builds the rallies."""

    def __init__(self, final_scores: dict[int, tuple[int, int, int]]):
        self.final_scores = final_scores
        self.problems: list[str] = []
        self.findings: list[Finding] = []
        self.rallies: list[Rally] = []
        self.sets: list[_Set] = []
        self.stretches: list[Stretch] = []
        # Where a stretch began whose end is the next serve with a second.
        self.open: list[int | None] = []
        self.points_without_rally = 0
        self.serves: list[_Serve] = []
        self.contacts: list[tuple[int, int | None]] = []
        # The latest second that the lines so far have given, and the last serve that had one.
        self.known: int | None = None
        self.last_start: tuple[int, int] | None = None
        self.video_files: dict[str, int] = {}
        self.unknown_codes: list[int] = []
        self.went_back_to: int | None = None
        self.timed = False

    def note(self, line: int, text: str) -> None:
        self.findings.append(Finding(line, text))

    # --- lines ------------------------------------------------------------------------------

    def take(self, line: int, text: str) -> None:
        fields = text.split(";")
        code = fields[0]
        set_end = _SET_END.match(code)
        if set_end:
            self._end_set(line, int(set_end[1]))
            return
        serve, contact, point = _SERVE.match(code), _CONTACT.match(code), _POINT.match(code)
        if not (serve or contact or point):
            if not _WITHOUT_CONTACT.match(code):
                self.unknown_codes.append(line)
            return
        if len(fields) <= _SECOND_FIELD:
            self.problems.append(f"line {line}: is cut short, so the file is damaged: it has {len(fields)} fields, "
                                 f"and the video second is field {_SECOND_FIELD + 1}")
            return
        set_text, second_text = fields[_SET_FIELD].strip(" "), fields[_SECOND_FIELD].strip(" ")
        if not re.fullmatch("[1-9]", set_text):
            self.problems.append(f"line {line}: holds no set number in field {_SET_FIELD + 1}")
            return
        if not re.fullmatch("(?:-?[0-9]{1,6})?", second_text):
            self.problems.append(f"line {line}: the video second in field {_SECOND_FIELD + 1} is not a whole number")
            return
        second = int(second_text) if second_text else None
        if second is not None:
            self.timed = True
            if fields[_FILE_FIELD].strip(" "):
                self.video_files.setdefault(fields[_FILE_FIELD].strip(" "), line)
        if not self._enter_set(line, int(set_text), bool(contact)):
            return
        if serve:
            self.serves.append(_Serve(line, SIDE_OF[serve[1]], second))
        elif contact:
            self.contacts.append((line, second))
        else:
            self._point(line, SIDE_OF[point[1]], int(point[2]), int(point[3]), second)

    def _enter_set(self, line: int, number: int, contact: bool) -> bool:
        current = self.sets[-1] if self.sets else None
        if current is not None and number < current.number:
            if number != self.went_back_to:
                self.went_back_to = number
                self.problems.append(f"line {line}: goes back from set {current.number} to set {number}, so the lines are not in "
                                     "the order of play")
            return False
        if current is None or number > current.number:
            if current is not None:
                self._finish_set()
            before = current.number if current is not None else 0
            if number > before + 1:
                self.note(line, f"set {number} starts here, and the file holds no line of "
                                + ", ".join(f"set {absent}" for absent in range(before + 1, number)))
                self.open.append(self.known)
            self.sets.append(_Set(number, line))
        elif current.end_line_seen and not contact:
            current.end_line_seen = False
            self.note(line, f"set {number} goes on after the line that ended it")
        return True

    def _end_set(self, line: int, number: int) -> None:
        if self.sets and self.sets[-1].number == number:
            self.sets[-1].end_line_seen = True
        else:
            self.note(line, f"ends set {number}, but " + (f"set {self.sets[-1].number} was being played" if self.sets
                                                          else "no line of a set comes before it"))

    # --- points -----------------------------------------------------------------------------

    def _point(self, line: int, side: str, home: int, away: int, second: int | None) -> None:
        current = self.sets[-1]
        rise = {HOME: home - current.home, AWAY: away - current.away}
        serves, contacts, self.serves, self.contacts = self.serves, self.contacts, [], []
        if not (any(rise.values()) or serves or contacts):
            self.note(line, "repeats the point before it, and was ignored")
            return
        old = f"{current.home}-{current.away}"
        current.home, current.away, current.line = home, away, line
        expected, current.next_server = current.next_server, None

        missing = 0
        doubt = None
        if min(rise.values()) < 0 or not any(rise.values()):
            doubt = f"the score goes from {old} to {home}-{away}: a correction"
        else:
            missing = sum(rise.values()) - 1
            if missing:
                self.note(line, f"the score goes from {old} to {home}-{away}: {missing} point(s) before this one have no line")
            if not rise[side]:
                doubt = f"gives the point to {side}, but only the score of {OTHER[side]} rises: a wrong letter, or a correction of the point before"
        winner = None if doubt else side
        if doubt:
            # Which point was wrong is not written. It is this one or, more likely, the one before it.
            self.note(line, f"{doubt}; the winners of this point and of the one before it are not used")
            self._forget_last_winner(current.number)
            if not serves and not contacts and sum(rise.values()) <= 0:
                # Only the score was put right, between two rallies.
                return
        if missing:
            self.points_without_rally += missing
            self.open.append(self.known)

        if not serves:
            self.note(line, ("the rally of this point has no serve line, so its start is not known" if contacts else
                             "a point without a rally: a sanction, a correction, or a rally that was not scouted")
                      + "; it is not compared")
            self.points_without_rally += 1
            self.open.append(self.known)
            if second is not None:
                self._close(second)
                self._saw(second)
            return
        serve = self._serve_of(serves, contacts, expected)
        server: str | None = serve.side
        # A corrected score, or a point without a line, says by itself why another side serves.
        if expected not in (None, serve.side) and not doubt and not missing:
            self.note(serve.line, f"{serve.side} serves, but {expected} won the point before; the server here and the winner "
                                  "there are not used")
            server = None
            self._forget_last_winner(current.number)
        current.next_server = winner
        self._add_rally(serve, contacts, line, second, server, winner)

    def _forget_last_winner(self, set_number: int) -> None:
        if self.rallies and self.rallies[-1].set_number == set_number:
            self.rallies[-1] = replace(self.rallies[-1], winner=None)

    def _serve_of(self, serves: list[_Serve], contacts: list[tuple[int, int | None]], expected: str | None) -> _Serve:
        """The serve that began the rally of a point. Serves that did not are reported.

        Without a point between them only the same side can serve again: the rally was replayed, or the
        code was typed twice. A serve of the other side is a contact with a wrong letter."""
        side = expected if any(serve.side == expected for serve in serves) else serves[0].side
        own = [serve for serve in serves if serve.side == side]
        for serve in serves:
            if serve.side != side:
                self.note(serve.line, f"a serve of {serve.side} in the rally that {side} served; it was read as another contact")
                contacts.append((serve.line, serve.second))
        for serve in own[:-1]:
            self.note(serve.line, f"a serve without a point before the serve of line {own[-1].line}: the rally was replayed, or the "
                                  "line was written twice; it is not compared")
            self.open.append(self.known if serve.second is None else serve.second)
        # A contact before the last serve belongs to the replayed rally.
        contacts[:] = sorted(contact for contact in contacts if contact[0] > own[-1].line or contact[0] < own[0].line)
        return own[-1]

    def _add_rally(self, serve: _Serve, contacts: list[tuple[int, int | None]], point_line: int, written: int | None,
                   server: str | None, winner: str | None) -> None:
        start = serve.second
        last: int | None = None
        if start is None:
            self.note(serve.line, "the serve has no video second, so the rally is not compared")
            self.open.append(self.known)
            if written is not None:
                self._close(written)
                self._saw(written)
        else:
            if self.last_start is not None and start <= self.last_start[1]:
                self.problems.append(f"line {serve.line}: the serve is at second {start} of the video, but the serve of line "
                                     f"{self.last_start[0]} before it is at second {self.last_start[1]}: the times run backwards")
            self.last_start = serve.line, start
            self._close(start)
            before = self.rallies[-1] if self.rallies else None
            if before is not None and before.written_s is not None and before.written_s > start:
                self.note(serve.line, f"the serve is at second {start}, before second {before.written_s} of the point ahead of it; "
                                      "the time of that point is not used")
                self.rallies[-1] = before = replace(before, written_s=None)
            if before is not None and before.last_contact_s is not None and before.last_contact_s >= start:
                self.note(serve.line, f"the serve is at second {start}, and a contact ahead of it at second {before.last_contact_s}; "
                                      "the time of that contact is not used")
                self.rallies[-1] = replace(before, last_contact_s=before.start_s)
            if written is not None and written < start:
                self.note(point_line, f"the point is at second {written}, before second {start} of its serve; its time is not used")
                written = None
            last = self._last_contact(serve, contacts, written)
            self.known = start
            self._saw(last)
            if written is not None:
                self._saw(written)
        current = self.sets[-1]
        self.rallies.append(Rally(current.number, current.home + current.away, serve.line, start, last, written, server, winner))

    def _last_contact(self, serve: _Serve, contacts: Sequence[tuple[int, int | None]], written: int | None) -> int:
        """The second of the last contact line. It proves play up to there, so a contact in front of it
        with a later second, which the scout added afterwards, does not count."""
        last = serve.second
        for line, second in contacts:
            if second is None:
                continue
            if second < serve.second - SLACK_S or written is not None and second > written + SLACK_S:
                self.note(line, f"the contact is at second {second}, outside its rally; its time is not used")
                continue
            if second < last - SLACK_S:
                self.note(line, f"the contact is at second {second}, after one at second {last}: the times run backwards")
            last = second
        # Within the slack a contact can lie before the serve or after the point, but play did not.
        last = max(last, serve.second)
        return last if written is None else min(last, written)

    # --- time -------------------------------------------------------------------------------

    def _saw(self, second: int) -> None:
        self.known = second if self.known is None else max(self.known, second)

    def _close(self, second: int) -> None:
        for start in self.open:
            if start is None or start < second:
                self.stretches.append(Stretch(start, second))
        self.open = []

    # --- the end ----------------------------------------------------------------------------

    def _finish_set(self) -> None:
        current = self.sets[-1]
        for serve in self.serves:
            self.note(serve.line, f"a serve without a point at the end of set {current.number}; it is not compared")
            self.open.append(self.known if serve.second is None else serve.second)
        if self.contacts and not self.serves:
            self.note(self.contacts[0][0], f"contacts without a serve or a point at the end of set {current.number}; they are not compared")
            self.open.append(self.known)
        self.serves, self.contacts = [], []
        final = self.final_scores.get(current.number)
        if final is not None and final[1:] != (current.home, current.away):
            self.note(final[0], f"the set table says {final[1]}-{final[2]} for set {current.number}, but its last point line says "
                                f"{current.home}-{current.away}; what was played after that line is not known")
            self.open.append(self.known)
        elif final is None and not current.end_line_seen:
            self.note(current.line, f"nothing says that set {current.number} ended here; what was played after this line is not known")
            self.open.append(self.known)
        else:
            current.closed = True

    def result(self, camera_lines: int) -> Scout:
        if self.sets:
            self._finish_set()
            later = [(number, final[0]) for number, final in self.final_scores.items() if number > self.sets[-1].number]
            if later:
                self.note(later[0][1], "the set table goes on with " + ", ".join(f"set {number}" for number, _ in later)
                          + ", but the file holds no line of it")
                self.open.append(self.known)
            elif not self.final_scores:
                self.note(self.sets[-1].line, "the file has no set table, so it does not tell whether the match went on after this line")
                self.open.append(self.known)
        self.stretches += [Stretch(start, None) for start in self.open]
        if self.unknown_codes:
            self.note(self.unknown_codes[0], f"a code that this reader does not know; {len(self.unknown_codes)} such line(s) were ignored")
        self._refuse()
        self.findings += _unlikely_scores([entry for entry in self.sets if entry.closed])
        return Scout(tuple(self.rallies), tuple(SetScore(entry.number, entry.home, entry.away) for entry in self.sets),
                     tuple(self.stretches), tuple(sorted(self.findings)), self.points_without_rally, camera_lines)

    def _refuse(self) -> None:
        problems = self.problems
        if not problems and not self.rallies:
            problems = ["holds no rally: no point line of it follows a serve line"]
        elif not problems and not self.timed:
            problems = ["holds no video time: no serve, contact or point of it is linked to a second of a video, so its rallies "
                        "have no place in the video"]
        elif not problems and all(rally.start_s is None for rally in self.rallies):
            problems = ["holds no video time for any serve, so its rallies have no start"]
        if len(self.video_files) > 1:
            # The second file starts at 0 again, and the lines do not say how long the first one was.
            problems = problems + [f"line {line}: the times of this line belong to another video file than those before it, and this "
                                   "command compares one video" for line in list(self.video_files.values())[1:]]
        if problems:
            left = len(problems) - MAX_PROBLEMS
            raise ScoutError(problems[:MAX_PROBLEMS] + ([f"and {left} more problem(s) of these kinds"] if left > 0 else []))


def _unlikely_scores(sets: Sequence[_Set]) -> Iterator[Finding]:
    """Sets that ended with a score at which no set ends.

    The file does not name the rules of its competition. A set that was won by more than two points
    ended exactly at the target, so the sets tell it: the target that explains most of them counts.
    The rallies are not in doubt, so this is a warning: a training set can end anywhere.
    """
    if not sets:
        return
    wins = [entry.home > entry.away for entry in sets]
    last = sets[-1]
    decides = (last.number > 1 and [entry.number for entry in sets] == list(range(1, last.number + 1))
               and 2 * sum(wins[:-1]) == last.number - 1)
    regular = sets[:-1] if decides else sets

    def is_final(entry: _Set, target: int) -> bool:
        return official.Rules(set_target=target, deciding_set_target=target).is_final(entry.number, entry.home, entry.away)

    targets = sorted({max(entry.home, entry.away) for entry in regular}, reverse=True)
    target = min(targets, key=lambda points: sum(not is_final(entry, points) for entry in regular))
    for entry in sets:
        # The deciding set is shorter in most competitions, and nothing in the file tells by how much.
        possible = range(1, target + 1) if decides and entry is last else [target]
        if not any(is_final(entry, points) for points in possible):
            yield Finding(entry.line, f"set {entry.number} ends {entry.home}-{entry.away}, which is not a final score where a set goes to "
                                      f"{target} points with a lead of {official.WIN_BY}")
