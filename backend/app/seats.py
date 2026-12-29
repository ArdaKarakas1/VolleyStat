"""The join engine: who gets a seat of a team or of an open match, and in which order (docs/API_V1.md, section 10).

A pool has starter and substitute seats. People come through a link. While a seat is free, a person holds it for ten
seconds and decides. Everybody after that waits in one queue, and a seat that comes free goes to its head. A pool
of a team and a pool of an open match follow the same rules; what differs stands in PoolKind.

Every function gets a connection and a Moment. The engine reads no clock and keeps nothing in memory, so what it does
depends on the rows and on those values alone. A function that writes runs in the caller's write transaction. The
writer lock lets one of them run at a time, so two people never get the same seat.

The transitions of an attempt. "Protected" means that a request which arrived before the deadline is still on its way
through the server; it keeps the attempt open for a few seconds at most (Moment.protected).

    T1   none      claim, a seat is free and nobody waits           -> HOLDING, a starter seat first
    T2   none      claim, no seat is free and somebody decides      -> WAITING
    T3   none      claim, every seat has a holder                   -> refused, no row
    T4   WAITING   a poll                                           -> a heartbeat (flush_heartbeats)
    T5   WAITING   a seat is free, lowest queue number              -> OFFERED, with the type of that seat
    T6   OFFERED   the phone shows the offer in time                -> HOLDING; T6b too late -> SKIPPED
    T7   OFFERED   the phone never answered                         -> SKIPPED
    T8   HOLDING   ACCEPT in time                                   -> JOINED; T8b at the holder limit -> CLOSED (LIMIT);
                                                                       T8c too late -> EXPIRED (NO_DECISION)
    T9   HOLDING   REJECT, or the person leaves                     -> REJECTED
    T10  HOLDING   T10a no answer until the end of the grace        -> EXPIRED (NO_DECISION)
                   T10b the only phone reported its zero            -> EXPIRED (TIME_UP) at the end of the ten seconds
    T11  WAITING, OFFERED   the person leaves                       -> LEFT
    T12  WAITING   no heartbeat for 30 seconds                      -> DROPPED
    T13  WAITING   no seat is free and nobody decides               -> CLOSED (FULL)
    T14  any open  the attempt's own link ended                     -> CLOSED with the reason of the link
    T15  any       the team, the open match or the account is gone  -> the row goes with it
    T16  closed    a day later                                      -> the row goes (sweep)
    T17  closed    an ACCEPT                                        -> stays closed, and remembers that it came

What holds after every settle(): the holders and the deciding people of a type are never more than its seats, no seat
is free while somebody waits, and nobody waits without somebody who decides. The seat type of an attempt never changes
once it has one, and no closed attempt opens again.
"""
from __future__ import annotations

import logging
from collections import Counter
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Collection, Iterable, Mapping, NoReturn, Protocol

from . import links
from .db import new_id
from .errors import fail
from .jointypes import AttemptView, LinkView, Moment, Snapshot

log = logging.getLogger(__name__)

STARTER, SUBSTITUTE = "STARTER", "SUBSTITUTE"
SEAT_TYPES = (STARTER, SUBSTITUTE)
# The states of an attempt that is not over. The people who are offered a seat or hold one decide on it.
OPEN = ("WAITING", "OFFERED", "HOLDING")

# The owner's numbers. People who wait for one pool, open attempts of one person, teams and coming open matches a
# person has a seat in.
QUEUE_LIMIT = 200
OPEN_ATTEMPTS = 3
TEAM_HOLDER_LIMIT = 20
OPEN_MATCH_HOLDER_LIMIT = 10
# A closed attempt can say this long how it ended.
ATTEMPT_LIFE = 24 * 3600

# Written out, because SQLite uses the index of the open attempts only for a condition it can compare with it.
_IS_OPEN = "state IN ('WAITING', 'OFFERED', 'HOLDING')"

# What an attempt says when its link ended. A full pool ends its queue by itself (T13), so FULL is not here.
_REASON_OF_LINK = {"RENEWED": "LINK_RENEWED", "CLOSED": "LINK_CLOSED", "EXPIRED": "LINK_EXPIRED",
                   "CANCELLED": "MATCH_CANCELLED", "PLAYED": "MATCH_PLAYED", "ORGANISER_GONE": "ORGANISER_GONE"}
# The state in which a repeated decision finds the attempt that the first one closed.
_REACHED = {"ACCEPT": "JOINED", "REJECT": "REJECTED", "TIMEOUT": "EXPIRED"}


class Move(Protocol):
    userId: str
    seat: str


@dataclass(frozen=True)
class Outcome:
    """What a request did to its attempt, and what its route answers once the transaction committed.

    A refusal that closes the attempt, or that says how it ended, comes back as an Outcome with a `code`: its writes
    stay. `changed` speaks of the request's own writes only. What a settle() of the same transaction changed stands in
    db.changed_pools.
    """

    status: int
    attempt_id: str
    changed: bool
    code: str | None = None
    message: str = ""
    details: Mapping[str, Any] = field(default_factory=dict)


# --- the two kinds of pool ------------------------------------------------------------------------------

class PoolKind:
    """What a team and an open match do differently: where the holders stand, how many pools a person may hold a seat
    in, how many substitute seats there may be, and what the answers show. No rule of the queue is here."""

    # seat_pools.kind, and the kind of the links that lead into such a pool
    kind: str
    link_kind: str
    limit_code: str
    limit_message: str
    limit_scope: str
    limit: int
    substitutes_max: int

    def at_limit(self, db, user_id: str, moment: Moment) -> bool:
        """Whether the person holds a seat in as many pools of this kind as one may."""
        raise NotImplementedError

    def limit_details(self) -> dict[str, Any]:
        return {"scope": self.limit_scope, "limit": self.limit}

    def insert_holder(self, db, pool, user_id: str, seat: str, joined_at: str) -> None:
        raise NotImplementedError

    def move_holder(self, db, pool, user_id: str, seat: str, still_to_move: Iterable[str] = ()) -> None:
        """Give a holder a seat of the other type. `still_to_move` names the holders whose own move of the same change
        comes later."""
        raise NotImplementedError

    def not_a_holder(self, user_id: str) -> NoReturn:
        """Refuse a move of somebody who has no seat."""
        raise NotImplementedError

    def refer(self, pool) -> dict[str, str]:
        """The id of what the pool belongs to, for the person who is in it already."""
        raise NotImplementedError

    def target(self, db, pool) -> dict[str, Any]:
        """What the link leads to, as every answer about an attempt shows it."""
        raise NotImplementedError

    def team_facts(self, db, pool) -> tuple[str | None, str | None, int | None]:
        """The team, its captain, and how many members joined since the captain last looked. All None otherwise."""
        return None, None, None


class _TeamPool(PoolKind):
    kind, link_kind = "TEAM", links.TEAM_INVITE
    limit_code, limit_scope, limit = "TEAM_LIMIT_REACHED", "MEMBER", TEAM_HOLDER_LIMIT
    limit_message = "This account is a member of the most teams it may join"
    substitutes_max = 6

    def at_limit(self, db, user_id, moment):
        return db.execute("SELECT COUNT(*) FROM memberships WHERE user_id=?", (user_id,)).fetchone()[0] >= self.limit

    def insert_holder(self, db, pool, user_id, seat, joined_at):
        db.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,?,'MEMBER',?,?)",
                   (pool["team_id"], user_id, seat, joined_at))

    def move_holder(self, db, pool, user_id, seat, still_to_move=()):
        db.execute("UPDATE memberships SET seat=? WHERE team_id=? AND user_id=?", (seat, pool["team_id"], user_id))

    def not_a_holder(self, user_id):
        fail("NOT_A_TEAM_MEMBER", "This account is not a member of the team", 422, userId=user_id)

    def refer(self, pool):
        return {"teamId": pool["team_id"]}

    def target(self, db, pool):
        team = db.execute("SELECT id, name, tag, match_weekday, match_time, logo IS NOT NULL AS has_logo, logo_version"
                          " FROM teams WHERE id=?", (pool["team_id"],)).fetchone()
        return {"kind": self.kind, "poolId": pool["id"], "team": {
            "id": team["id"], "name": team["name"], "tag": team["tag"],
            "logoVersion": team["logo_version"] if team["has_logo"] else None,
            "schedule": ({"weekday": team["match_weekday"], "time": team["match_time"]}
                         if team["match_weekday"] is not None else None)}}

    def team_facts(self, db, pool):
        captain = db.execute("SELECT user_id, joins_seen_at FROM memberships WHERE team_id=? AND role='CAPTAIN'",
                             (pool["team_id"],)).fetchone()
        if captain is None:
            return pool["team_id"], None, None
        new_joins = db.execute("SELECT COUNT(*) FROM memberships WHERE team_id=:team AND user_id<>:captain"
                               " AND (:seen IS NULL OR joined_at > :seen)",
                               {"team": pool["team_id"], "captain": captain["user_id"],
                                "seen": captain["joins_seen_at"]}).fetchone()[0]
        return pool["team_id"], captain["user_id"], new_joins


class _OpenMatchPool(PoolKind):
    kind, link_kind = "OPEN_MATCH", links.OPEN_MATCH
    limit_code, limit_scope, limit = "OPEN_MATCH_LIMIT", "JOINED", OPEN_MATCH_HOLDER_LIMIT
    limit_message = "This account has a seat in the most open matches it may join"
    substitutes_max = 12

    def at_limit(self, db, user_id, moment):
        # A cancelled match and one whose day has passed no longer count.
        today = datetime.fromtimestamp(moment.now, links.MATCH_DAY).date().isoformat()
        return db.execute("SELECT COUNT(*) FROM open_match_players p JOIN open_matches o ON o.match_id = p.match_id"
                          " JOIN matches m ON m.id = p.match_id"
                          " WHERE p.user_id=? AND o.cancelled_at IS NULL AND m.played_on >= ?",
                          (user_id, today)).fetchone()[0] >= self.limit

    def insert_holder(self, db, pool, user_id, seat, joined_at):
        db.execute("INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at) VALUES(?,?,?,?,?)",
                   (pool["match_id"], user_id, seat, self._smaller_side(db, pool, seat), joined_at))

    def move_holder(self, db, pool, user_id, seat, still_to_move=()):
        side = self._smaller_side(db, pool, seat, without={user_id, *still_to_move})
        db.execute("UPDATE open_match_players SET seat=?, proposed_side=? WHERE match_id=? AND user_id=?",
                   (seat, side, pool["match_id"], user_id))

    @staticmethod
    def _smaller_side(db, pool, seat, without=frozenset()):
        """The side with fewer players of this seat type, A when both have as many. Without the players who are about
        to move: they leave their place, so counting them could fill one side with more than its six."""
        sides = Counter(row["proposed_side"] for row in db.execute(
            "SELECT user_id, proposed_side FROM open_match_players WHERE match_id=? AND seat=?", (pool["match_id"], seat))
            if row["user_id"] not in without)
        return "A" if sides["A"] <= sides["B"] else "B"

    def not_a_holder(self, user_id):
        fail("NOT_A_PLAYER", "This account is not a player of the open match", 422, userId=user_id)

    def refer(self, pool):
        return {"matchId": pool["match_id"]}

    def target(self, db, pool):
        match = db.execute("SELECT m.id, m.name, m.played_on, m.venue, u.display_name AS organiser FROM matches m"
                           " JOIN open_matches o ON o.match_id = m.id LEFT JOIN users u ON u.id = o.organiser_user_id"
                           " WHERE m.id=?", (pool["match_id"],)).fetchone()
        # The server stores no start time of an open match yet.
        return {"kind": self.kind, "poolId": pool["id"], "openMatch": {
            "id": match["id"], "name": match["name"], "organiserName": match["organiser"], "playedOn": match["played_on"],
            "startTime": None, "venue": match["venue"]}}


TEAM, OPEN_MATCH = _TeamPool(), _OpenMatchPool()
KINDS: Mapping[str, PoolKind] = {kind.kind: kind for kind in (TEAM, OPEN_MATCH)}


# --- reading a pool -------------------------------------------------------------------------------------

def _pool(db, pool_id: str):
    return db.execute("SELECT * FROM seat_pools WHERE id=?", (pool_id,)).fetchone()


def pool_of(db, team_id: str):
    """The row of a team's pool. Every team has one."""
    return db.execute("SELECT * FROM seat_pools WHERE team_id=?", (team_id,)).fetchone()


def _seats(pool) -> dict[str, int]:
    return {STARTER: pool["starter_seats"], SUBSTITUTE: pool["substitute_seats"]}


def holders_by_type(db, pool_id: str) -> dict[str, int]:
    """The number of holders of each seat type."""
    counts = dict.fromkeys(SEAT_TYPES, 0)
    counts.update((row["seat"], row["holders"]) for row in db.execute(
        "SELECT seat, COUNT(*) AS holders FROM pool_holders WHERE pool_id=? GROUP BY seat", (pool_id,)))
    return counts


def _open_attempts(db, pool_id: str) -> list:
    return db.execute(f"SELECT * FROM join_attempts WHERE pool_id=? AND {_IS_OPEN} ORDER BY queue_no", (pool_id,)).fetchall()


def _deciding(attempts) -> dict[str, int]:
    """The number of people of each seat type who are offered a seat or hold one."""
    return {seat: sum(1 for attempt in attempts if attempt["seat"] == seat) for seat in SEAT_TYPES}


def find_attempt(db, attempt_id: str):
    """The row of an attempt, open or closed, or None."""
    return db.execute("SELECT * FROM join_attempts WHERE id=?", (attempt_id,)).fetchone()


def _link_end(db, attempt, now: float) -> tuple[str, float] | None:
    """The attempt's reason and the closing arrival when its own link ended, else None.

    A link that closed because the pool is full ends nothing: a person may still decide on a seat that comes free in
    the same moment, and T13 ends the queue.
    """
    link = db.execute("SELECT * FROM share_links WHERE token_hash=?", (attempt["link_hash"],)).fetchone()
    end = ("CLOSED", now) if link is None else links.end_of(link, now)
    return None if end is None or end[0] == "FULL" else (_REASON_OF_LINK[end[0]], end[1])


# --- writing an attempt ---------------------------------------------------------------------------------

def _close(db, attempt, state: str, reason: str | None, moment: Moment, session: str | None = None,
           late_accept_at: float | None = None) -> None:
    db.execute("UPDATE join_attempts SET state=?, reason=?, closed_at=?, due_at=NULL, decided_session=?, late_accept_at=?"
               " WHERE id=?", (state, reason, moment.now, session, late_accept_at, attempt["id"]))


def _hold(moment: Moment) -> dict[str, float]:
    """The times of a hold that starts now. The clock looks again when the grace is over."""
    expires_at = moment.now + moment.settings.hold
    grace_until = expires_at + moment.settings.grace
    return {"hold_started_at": moment.now, "expires_at": expires_at, "grace_until": grace_until, "due_at": grace_until}


def _done(attempt, changed: bool) -> Outcome:
    return Outcome(200, attempt["id"], changed)


def _not_now(attempt, code: str, message: str) -> Outcome:
    return Outcome(409, attempt["id"], False, code, message, {"state": attempt["state"]})


def _over(attempt, state: str, reason: str | None, changed: bool, accept_at: float | None = None) -> Outcome:
    """409 ATTEMPT_CLOSED: how the attempt ended. `accept_at` is the arrival of an ACCEPT, whose person also learns
    whether it was too late or arrived in time and was judged too late."""
    details: dict[str, Any] = {"state": state, "reason": reason}
    if state == "SKIPPED":
        details["offerWindowS"] = round(attempt["offer_deadline"] - attempt["offered_at"])
    if accept_at is not None:
        # Only these two ends had a deadline that an ACCEPT could meet.
        deadline = {"TIME_UP": attempt["expires_at"], "NO_DECISION": attempt["grace_until"]}.get(reason)
        details["lateAccept"] = deadline is not None and accept_at >= deadline
        details["acceptArrivedInTime"] = deadline is not None and accept_at < deadline
    return Outcome(409, attempt["id"], changed, "ATTEMPT_CLOSED", "The attempt is over", details)


# --- the requests of a person who joins -----------------------------------------------------------------

def claim(db, pool, link, user_id: str, session: str, arrival: float, moment: Moment) -> Outcome:
    """Give the person a free seat to decide on, or a place in the queue (T1, T2).

    The caller settled the pool in this transaction and read `link` after that. `session` is the start of the hash of
    the session's token. `arrival` is when the claim reached the server, and never later than moment.now.

    A person with an open attempt in this pool gets that attempt back (200). From another session the attempt remembers
    that a second phone looks at it. A claim never takes an offer: only a phone that shows the offer says so. A refusal
    raises and leaves no trace.
    """
    kind, now = KINDS[pool["kind"]], moment.now
    links.refuse_unless_live(db, link, now)
    if db.execute("SELECT 1 FROM pool_holders WHERE pool_id=? AND user_id=?", (pool["id"], user_id)).fetchone():
        fail("ALREADY_MEMBER", "This account has a seat here already", 409, kind=kind.link_kind, **kind.refer(pool))
    if db.execute("SELECT 1 FROM pool_blocks WHERE pool_id=? AND user_id=?", (pool["id"], user_id)).fetchone():
        fail("JOIN_BLOCKED", "This account can not join here", 403)
    mine = db.execute(f"SELECT * FROM join_attempts WHERE user_id=? AND {_IS_OPEN}", (user_id,)).fetchall()
    for attempt in mine:
        if attempt["pool_id"] == pool["id"]:
            other = attempt["opened_session"] != session and not attempt["other_session"]
            if other:
                db.execute("UPDATE join_attempts SET other_session=1 WHERE id=?", (attempt["id"],))
            return _done(attempt, other)
    if len(mine) >= OPEN_ATTEMPTS:
        fail("ATTEMPT_LIMIT", "This account waits or decides in the most places it may", 409, limit=OPEN_ATTEMPTS)
    if kind.at_limit(db, user_id, moment):
        fail(kind.limit_code, kind.limit_message, 409, **kind.limit_details())

    attempts, holders, seats = _open_attempts(db, pool["id"]), holders_by_type(db, pool["id"]), _seats(pool)
    deciding = _deciding(attempts)
    waiting = sum(1 for attempt in attempts if attempt["state"] == "WAITING")
    seat = next((seat for seat in SEAT_TYPES if seats[seat] > holders[seat] + deciding[seat]), None)
    if seat is not None and not waiting:
        row = {"state": "HOLDING", "seat": seat, "seen_at": now, **_hold(moment)}
    elif seat is None and not sum(deciding.values()):
        fail("SEATS_FULL", "Every seat is taken", 409, kind=kind.link_kind, **_team_name(db, pool))
    elif waiting >= QUEUE_LIMIT:
        fail("QUEUE_FULL", "The queue is full", 409, waiting=QUEUE_LIMIT)
    else:
        row = {"state": "WAITING", "seat": None, "seen_at": now, "due_at": now + moment.settings.heartbeat}
    db.execute("UPDATE seat_pools SET queue_seq = queue_seq + 1 WHERE id=?", (pool["id"],))
    attempt_id = _new_attempt(db, pool, user_id=user_id, link_hash=link["token_hash"], arrived_at=arrival,
                              opened_session=session, **row)
    return Outcome(201, attempt_id, True)


def _team_name(db, pool) -> dict[str, str]:
    """The name of the team for a refusal that a person without a seat reads. An open match has no such name."""
    team = db.execute("SELECT name FROM teams WHERE id=?", (pool["team_id"],)).fetchone()
    return {} if team is None else {"teamName": team["name"]}


def _new_attempt(db, pool, **row) -> str:
    row = {"id": new_id(), "pool_id": pool["id"], **row}
    db.execute(f"INSERT INTO join_attempts({', '.join(row)}, queue_no) VALUES({', '.join('?' * len(row))},"
               " (SELECT queue_seq FROM seat_pools WHERE id=?))", (*row.values(), pool["id"]))
    return row["id"]


def acknowledge(db, attempt, arrival: float, moment: Moment) -> Outcome:
    """The person's phone shows the offer: the ten seconds start (T6). An ack that comes after the offer ended skips
    the attempt (T6b)."""
    if attempt["state"] not in OPEN:
        return _over(attempt, attempt["state"], attempt["reason"], False)
    end = _link_end(db, attempt, moment.now)
    if end is not None:
        return _end_with_link(db, attempt, end, moment)
    if attempt["state"] == "WAITING":
        return _not_now(attempt, "NOT_OFFERED", "No seat is offered to this attempt")
    if attempt["state"] == "HOLDING":
        return _done(attempt, False)
    if arrival < attempt["offer_deadline"]:
        times = _hold(moment)
        db.execute("UPDATE join_attempts SET state='HOLDING', hold_started_at=?, expires_at=?, grace_until=?, due_at=?"
                   " WHERE id=?", (*times.values(), attempt["id"]))
        return _done(attempt, True)
    if moment.protected(attempt["id"], attempt["offer_deadline"]):
        # An earlier ack of the same person arrived in time and is still on its way. That one takes the offer.
        return _done(attempt, False)
    _close(db, attempt, "SKIPPED", None, moment)
    return _over(attempt, "SKIPPED", None, True)


def decide(db, attempt, decision: str, session: str, arrival: float, moment: Moment) -> Outcome:
    """The person answers ACCEPT or REJECT, or the phone reports the end of its countdown (TIMEOUT).

    An ACCEPT counts by its arrival, however late its transaction runs. A TIMEOUT closes nothing here: the settle() at
    the end of the transaction does, once the ten seconds of the server are over too.
    """
    accept_at = arrival if decision == "ACCEPT" else None
    if attempt["state"] not in OPEN:
        return _decide_again(db, attempt, decision, accept_at)
    end = _link_end(db, attempt, moment.now)
    if end is not None and not (attempt["state"] == "HOLDING" and arrival < end[1]):
        ended = _end_with_link(db, attempt, end, moment, accept_at)
        if ended.changed:
            return ended
    if attempt["state"] != "HOLDING":
        return _not_now(attempt, "NOT_DECIDING", "This attempt holds no seat to decide on")
    if decision == "REJECT":
        _close(db, attempt, "REJECTED", None, moment, session)
        return _done(attempt, True)
    if decision == "TIMEOUT":
        return _done(attempt, _report_timeout(db, attempt))

    # The hold ends with its grace or with its link, whichever came first.
    deadline = attempt["grace_until"] if end is None else min(attempt["grace_until"], end[1])
    if arrival >= deadline:
        if moment.protected(attempt["id"], deadline):
            # An earlier decision of the same person arrived in time and is still on its way. This one must not take
            # the seat away from it, and it does not join in its place either.
            return _done(attempt, False)
        _close(db, attempt, "EXPIRED", "NO_DECISION", moment, late_accept_at=arrival)
        return _over(attempt, "EXPIRED", "NO_DECISION", True, accept_at)
    pool = _pool(db, attempt["pool_id"])
    kind = KINDS[pool["kind"]]
    if kind.at_limit(db, attempt["user_id"], moment):
        _close(db, attempt, "CLOSED", "LIMIT", moment, session)
        return Outcome(409, attempt["id"], True, kind.limit_code, kind.limit_message, kind.limit_details())
    kind.insert_holder(db, pool, attempt["user_id"], attempt["seat"], links.iso_time(moment.now))
    _close(db, attempt, "JOINED", None, moment, session)
    return _done(attempt, True)


def _end_with_link(db, attempt, end: tuple[str, float], moment: Moment, accept_at: float | None = None) -> Outcome:
    """Close an attempt whose link ended, as the clock would a moment later (T14). A hold stays while a decision that
    arrived before the end is on its way."""
    reason, closed_at = end
    if attempt["state"] == "HOLDING" and moment.protected(attempt["id"], closed_at):
        return _done(attempt, False)
    _close(db, attempt, "CLOSED", reason, moment, late_accept_at=accept_at)
    return _over(attempt, "CLOSED", reason, True, accept_at)


def _decide_again(db, attempt, decision: str, accept_at: float | None) -> Outcome:
    """A decision on a closed attempt. A repeat gets 200. An ACCEPT is remembered once, so the person can be told that
    it came too late (T17)."""
    if attempt["state"] == _REACHED[decision]:
        return _done(attempt, False)
    first = accept_at is not None and attempt["late_accept_at"] is None
    if first:
        db.execute("UPDATE join_attempts SET late_accept_at=? WHERE id=?", (accept_at, attempt["id"]))
    return _over(attempt, attempt["state"], attempt["reason"], first, accept_at)


def _report_timeout(db, attempt) -> bool:
    """Store that a phone's countdown ended. While no second phone looks at the attempt, nothing more can come from the
    person, so the clock looks at the end of the ten seconds and not of the grace."""
    if attempt["timeout_reported"]:
        return False
    due_at = attempt["due_at"] if attempt["other_session"] else min(attempt["due_at"], attempt["expires_at"])
    db.execute("UPDATE join_attempts SET timeout_reported=1, due_at=? WHERE id=?", (due_at, attempt["id"]))
    return True


def leave(db, attempt, session: str, arrival: float, moment: Moment) -> bool:
    """The person gives the attempt up, whatever its link or its deadline says (T9, T11). Returns whether it was open.
    `arrival` decides nothing: a wish to leave is never too late."""
    if attempt["state"] not in OPEN:
        return False
    _close(db, attempt, "REJECTED" if attempt["state"] == "HOLDING" else "LEFT", None, moment, session)
    return True


# --- the pool ------------------------------------------------------------------------------------------

def settle(db, pool_id: str, moment: Moment) -> bool:
    """Bring the pool to the state it must have at moment.now, and return whether anybody's state changed.

    First every attempt whose time or whose link ended closes. Then the free seats go to the head of the queue. In the
    end a full pool closes its link and its queue. Every write that can change a pool calls this before it commits, and
    the clock calls it for a pool whose time came. A second call at the same moment changes nothing.
    """
    pool = _pool(db, pool_id)
    if pool is None:
        return False
    now, changed = moment.now, False
    link = links.live_of_pool(db, pool_id)
    if link is not None and link["expires_at"] <= now:
        links.close(db, link, "EXPIRED", now)
        link, changed = None, True

    still_open = []
    for attempt in _open_attempts(db, pool_id):
        end = _time_is_up(attempt, moment) or _link_is_up(db, attempt, moment)
        if end is None:
            still_open.append(attempt)
        else:
            _close(db, attempt, *end, moment)
            changed = True

    seats, holders, deciding = _seats(pool), holders_by_type(db, pool_id), _deciding(still_open)
    waiting = [attempt for attempt in still_open if attempt["state"] == "WAITING"]
    for attempt in waiting:
        seat = next((seat for seat in SEAT_TYPES if seats[seat] > holders[seat] + deciding[seat]), None)
        if seat is not None:
            deadline = now + moment.settings.offer_ack
            db.execute("UPDATE join_attempts SET state='OFFERED', seat=?, offered_at=?, offer_deadline=?, due_at=?"
                       " WHERE id=?", (seat, now, deadline, deadline, attempt["id"]))
            deciding[seat] += 1
        elif not sum(deciding.values()):
            _close(db, attempt, "CLOSED", "FULL", moment)
        else:
            break
        changed = True

    for seat in SEAT_TYPES:
        if holders[seat] + deciding[seat] > seats[seat]:
            # No request leads here. Whoever has a seat keeps it, and nobody else gets one.
            log.error("Pool %s has %s %s seats for %s holders and %s deciding people",
                      pool_id, seats[seat], seat, holders[seat], deciding[seat])
    if link is not None and sum(holders.values()) == sum(seats.values()):
        links.close(db, link, "FULL", now)
        changed = True
    if changed:
        db.changed_pools.add(pool_id)
    return changed


def _time_is_up(attempt, moment: Moment) -> tuple[str, str | None] | None:
    """The state and reason of an attempt whose own deadline passed, else None (T7, T10, T12).

    A silence keeps everybody whose message could not arrive. The person whose phone reported its zero has sent the
    last message there is, so a silence does not keep that hold.
    """
    now, state = moment.now, attempt["state"]

    def passed(deadline):
        return deadline <= now and not moment.protected(attempt["id"], deadline)

    if state == "HOLDING":
        if attempt["timeout_reported"] and not attempt["other_session"] and passed(attempt["expires_at"]):
            return "EXPIRED", "TIME_UP"
        if not moment.silent and passed(attempt["grace_until"]):
            return "EXPIRED", "NO_DECISION"
    elif moment.silent:
        return None
    elif state == "OFFERED":
        if passed(attempt["offer_deadline"]):
            return "SKIPPED", None
    elif moment.last_seen(attempt["id"], attempt["seen_at"]) + moment.settings.heartbeat <= now:
        return "DROPPED", None
    return None


def _link_is_up(db, attempt, moment: Moment) -> tuple[str, str] | None:
    """The state and reason of an attempt whose link ended, else None (T14).

    A hold whose person decided before the end stays until that decision is judged. The clock looks again when it can
    no longer come. That moves nobody's view, so it does not count as a change.
    """
    end = _link_end(db, attempt, moment.now)
    if end is None:
        return None
    reason, closed_at = end
    if attempt["state"] == "HOLDING" and moment.protected(attempt["id"], closed_at):
        due_at = closed_at + moment.settings.protect_max
        if due_at < attempt["due_at"]:
            db.execute("UPDATE join_attempts SET due_at=? WHERE id=?", (due_at, attempt["id"]))
        return None
    return "CLOSED", reason


def check_substitute_count(count: int, upper: int) -> None:
    """422 SEATS_INVALID (SUBSTITUTES_RANGE) for a substitute count outside 0..upper. Nothing is read or written."""
    if not 0 <= count <= upper:
        fail("SEATS_INVALID", "The substitute seats are outside the allowed range", 422, reason="SUBSTITUTES_RANGE")


def change_seats(db, pool, substitute_seats: int, moves: Iterable[Move], upper: int, moment: Moment) -> bool:
    """Set the substitute count of the pool and move holders between the two types, checked on the final state.

    Returns whether the count or a seat changed. The pool is settled first, so a hold whose time has passed no longer
    stands in the way. The caller settles it again afterwards, which offers a new seat at once.

    Nothing is written before every check passes:
    1. the count lies in 0..upper (422 SEATS_INVALID, SUBSTITUTES_RANGE);
    2. every moved person holds a seat of the pool (422 NOT_A_TEAM_MEMBER or NOT_A_PLAYER, details.userId);
    3. after the moves the holders of each type fit its seats (409 SEATS_BELOW_HOLDERS with details.seat, details.holders
       and details.seats), together with the people who decide on a seat of that type (409 SEATS_IN_USE, with
       details.deciding as well). The starter type is checked first. Its count never changes, so only moves fail it.
    Then only the seat of the moved holders and seat_pools.substitute_seats change. In an open match a moved player also
    gets a new proposed side. A move to the seat a holder already holds, and the count the pool already has, write
    nothing, so the same body twice changes nothing.
    """
    settle(db, pool["id"], moment)
    check_substitute_count(substitute_seats, upper)
    kind = KINDS[pool["kind"]]
    current = {row["user_id"]: row["seat"] for row in db.execute(
        "SELECT user_id, seat FROM pool_holders WHERE pool_id=?", (pool["id"],))}
    final = dict(current)
    for move in moves:
        if move.userId not in current:
            kind.not_a_holder(move.userId)
        # The person stands in the order of the moves from here on.
        del final[move.userId]
        final[move.userId] = move.seat
    seats, holders = {STARTER: pool["starter_seats"], SUBSTITUTE: substitute_seats}, Counter(final.values())
    deciding = _deciding(_open_attempts(db, pool["id"]))
    for seat in SEAT_TYPES:
        if holders[seat] > seats[seat]:
            fail("SEATS_BELOW_HOLDERS", "More holders than seats of this type", 409,
                 seat=seat, holders=holders[seat], seats=seats[seat])
        if holders[seat] + deciding[seat] > seats[seat]:
            fail("SEATS_IN_USE", "Somebody decides on a seat of this type right now", 409,
                 seat=seat, holders=holders[seat], deciding=deciding[seat], seats=seats[seat])
    moved = [user_id for user_id, seat in final.items() if seat != current[user_id]]
    for index, user_id in enumerate(moved):
        kind.move_holder(db, pool, user_id, final[user_id], still_to_move=moved[index + 1:])
    if substitute_seats != pool["substitute_seats"]:
        db.execute("UPDATE seat_pools SET substitute_seats=? WHERE id=?", (substitute_seats, pool["id"]))
    return bool(moved) or substitute_seats != pool["substitute_seats"]


# --- the clock ------------------------------------------------------------------------------------------

def due_pools(db, now: float) -> list[str]:
    """The pools the clock must settle: those with an attempt whose time came, and those whose live link ended."""
    # Two plain statements, each on an index that holds open rows only. Joined into one, or with DISTINCT, SQLite reads
    # the attempts of the whole last day instead.
    due = [row["pool_id"] for row in db.execute("SELECT pool_id FROM join_attempts WHERE due_at <= ?", (now,))]
    due += [row["pool_id"] for row in db.execute(
        "SELECT pool_id FROM share_links WHERE expires_at <= ? AND pool_id IS NOT NULL AND closed_at IS NULL", (now,))]
    return list(dict.fromkeys(due))


def flush_heartbeats(db, seen: Mapping[str, float], heartbeat: float) -> None:
    """Store the newest heartbeats of the people who wait: attempt id -> arrival. A person who no longer waits has a
    deadline of another kind, so nothing is written for them."""
    db.executemany("UPDATE join_attempts SET seen_at = MAX(seen_at, :at), due_at = MAX(seen_at, :at) + :heartbeat"
                   " WHERE id = :id AND state = 'WAITING'",
                   [{"at": at, "heartbeat": heartbeat, "id": attempt} for attempt, at in seen.items()])


def recover(db, moment: Moment, renewed: Collection[str] = ()) -> list[str]:
    """Move the deadlines of every open attempt after a pause of the server, and return the pools that have one.

    Nobody loses a place for a message that could not arrive: who waits gets a new half minute, an offer gets ten
    seconds, and a decision that was made during the pause gets two more seconds to arrive. The countdown on the phone
    kept running, so no hold gets longer than that. The upper bounds matter only when the computer's clock was set
    back: without them a hold would last as long as the clock went back. An offer in `renewed` keeps its deadline.
    """
    now, settings = moment.now, moment.settings
    pools = [row["pool_id"] for row in db.execute(f"SELECT DISTINCT pool_id FROM join_attempts WHERE {_IS_OPEN}")]
    db.execute("UPDATE join_attempts SET seen_at=:now, due_at=:now + :heartbeat WHERE state='WAITING'",
               {"now": now, "heartbeat": settings.heartbeat})
    offers = [row["id"] for row in db.execute("SELECT id FROM join_attempts WHERE state='OFFERED'")]
    db.executemany("UPDATE join_attempts SET offered_at=:now, offer_deadline=:now + :offer, due_at=:now + :offer"
                   " WHERE id=:id",
                   [{"now": now, "offer": settings.recovery_offer, "id": offer} for offer in offers if offer not in renewed])
    db.execute("UPDATE join_attempts SET expires_at=MIN(expires_at, :now + :hold),"
               " grace_until=MIN(MAX(grace_until, :now + :grace), :now + :hold + :grace) WHERE state='HOLDING'",
               {"now": now, "hold": settings.hold, "grace": settings.grace})
    db.execute("UPDATE join_attempts SET due_at=CASE WHEN timeout_reported AND NOT other_session"
               " THEN MIN(grace_until, expires_at) ELSE grace_until END WHERE state='HOLDING'")
    return pools


def sweep(db, now: float) -> int:
    """Delete the attempts that closed a day ago. Returns how many went (T16)."""
    return db.execute("DELETE FROM join_attempts WHERE closed_at <= ?", (now - ATTEMPT_LIFE,)).rowcount


# --- the published state --------------------------------------------------------------------------------

def _view(attempt) -> AttemptView:
    return AttemptView(**{name: attempt[name] for name in AttemptView.__dataclass_fields__})


def snapshot(db, pool_id: str, now: float, keep_closed: float = 600.0, include: str | None = None) -> Snapshot | None:
    """Everything the answers about this pool are built from, or None when the pool is gone.

    Of the closed attempts it holds the newest one of each person, for `keep_closed` seconds. `include` names an
    attempt of the pool that must be in it, for a person who asks about an older one.
    """
    pool = _pool(db, pool_id)
    if pool is None:
        return None
    kind, opened = KINDS[pool["kind"]], _open_attempts(db, pool_id)
    # With MAX() the other columns come from the row that has the maximum.
    closed = db.execute("SELECT *, MAX(closed_at) FROM join_attempts WHERE pool_id=? AND closed_at > ? GROUP BY user_id",
                        (pool_id, now - keep_closed)).fetchall()
    attempts = {attempt["id"]: _view(attempt) for attempt in (*opened, *closed)}
    if include is not None and include not in attempts:
        asked = find_attempt(db, include)
        if asked is not None and asked["pool_id"] == pool_id:
            attempts[include] = _view(asked)
    link = links.newest_of_pool(db, pool_id)
    end = None if link is None else links.end_of(link, now)
    team_id, captain_id, new_joins = kind.team_facts(db, pool)
    return Snapshot(
        pool_id=pool_id, kind=pool["kind"], version=pool["queue_version"], seats=_seats(pool),
        holders=holders_by_type(db, pool_id), deciding=_deciding(opened),
        waiting=tuple(attempt["id"] for attempt in opened if attempt["state"] == "WAITING"), attempts=attempts,
        open_people=frozenset(attempt["user_id"] for attempt in opened),
        link=None if link is None else LinkView(link["token_hash"], "LIVE" if end is None else "CLOSED",
                                                None if end is None else end[0], link["expires_at"]),
        target=kind.target(db, pool), team_id=team_id, captain_id=captain_id, new_joins=new_joins)
