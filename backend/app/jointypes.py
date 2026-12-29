"""The plain values that the join engine and the live memory hand to each other (seats.py, joinlive.py).

The engine knows a database connection and a Moment. It reads no clock and no memory of the process, so a test
states the time, the requests in flight and the heartbeats as values. Nothing here changes after it was made.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Mapping


@dataclass(frozen=True)
class JoinSettings:
    """The times and limits of joining. Times are seconds. The server runs with these defaults; tests scale them."""

    # How long a person decides on a seat, and how much later the answer may still reach the server.
    hold: float = 10.0
    grace: float = 2.0
    # The longest time a request that arrived before a deadline keeps that deadline from closing the attempt.
    protect_max: float = 5.0
    # How long the phone of the next person in the queue has to show the offer.
    offer_ack: float = 8.0
    # A waiting person who sends no poll for this long leaves the queue.
    heartbeat: float = 30.0
    # The time an open offer gets after a pause of the server.
    recovery_offer: float = 10.0
    # The longest wait of one poll.
    poll_wait: float = 15.0
    # The clock looks for passed deadlines this often, and the beat notices a pause of the process.
    tick: float = 0.25
    beat: float = 0.25
    # A gap of the beat, or between the two clocks, longer than this is a pause.
    pause_gap: float = 2.0
    # No request from anybody for this long twice in a row is a silence: the network is gone, not one phone.
    silence: float = 3.0
    # How long a write transaction waits for its turn.
    ticket_wait: float = 30.0
    # Requests a second for one attempt of one session, and claims a second for one account.
    per_second: int = 5
    # Waiting polls at once: for one account, for one pool above its seats, and for the whole server.
    polls_per_account: int = 4
    polls_above_seats: int = 200
    polls_per_server: int = 400
    # How long a poll trusts a session it read.
    session_seconds: float = 60.0
    # How long a closed attempt stays in the snapshot of its pool.
    keep_closed: float = 600.0


@dataclass(frozen=True)
class Moment:
    """What the server knew when a write transaction judged the attempts of a pool.

    `now` is read once inside the transaction, and no time in here lies after it.
    """

    now: float
    settings: JoinSettings
    # True while nobody may be closed for a missing message: the network or the server itself was away.
    silent: bool = False
    # attempt id -> the arrivals of the requests on it that are still on their way through the server,
    # without the request that asks.
    arrivals: Mapping[str, tuple[float, ...]] = field(default_factory=dict)
    # attempt id -> the newest heartbeat that no transaction has written yet.
    seen: Mapping[str, float] = field(default_factory=dict)

    def last_seen(self, attempt_id: str, seen_at: float) -> float:
        """The newer of the stored heartbeat and the one that still waits to be written."""
        return max(seen_at, self.seen.get(attempt_id, 0.0))

    def protected(self, attempt_id: str, deadline: float) -> bool:
        """Whether a request that arrived before `deadline` is still on its way, for `protect_max` at most."""
        return (self.now < deadline + self.settings.protect_max
                and any(at < deadline for at in self.arrivals.get(attempt_id, ())))


@dataclass(frozen=True)
class AttemptView:
    """One attempt as a snapshot carries it. The names are those of the columns of join_attempts."""

    id: str
    pool_id: str
    user_id: str
    state: str
    reason: str | None
    seat: str | None
    queue_no: int
    link_hash: str
    offered_at: float | None
    offer_deadline: float | None
    expires_at: float | None
    grace_until: float | None
    decided_session: str | None
    late_accept_at: float | None
    closed_at: float | None


@dataclass(frozen=True)
class LinkView:
    """The newest join link of a pool."""

    token_hash: str
    # LIVE or CLOSED
    state: str
    reason: str | None
    expires_at: float


@dataclass(frozen=True)
class Snapshot:
    """The published state of one pool: every answer to a person who joins or watches is built from it."""

    pool_id: str
    kind: str
    # seat_pools.queue_version. A snapshot replaces only one with a lower version.
    version: int
    # By seat type.
    seats: Mapping[str, int]
    holders: Mapping[str, int]
    deciding: Mapping[str, int]
    # The ids of the waiting attempts in the order of the queue.
    waiting: tuple[str, ...]
    # Every open attempt, and for each person the newest one that closed in the last `keep_closed` seconds.
    attempts: Mapping[str, AttemptView]
    # The user ids with an open attempt.
    open_people: frozenset[str]
    link: LinkView | None
    # What the link leads to, as the answers show it.
    target: Mapping[str, Any]
    # For the pool of a team only.
    team_id: str | None
    captain_id: str | None
    new_joins: int | None
