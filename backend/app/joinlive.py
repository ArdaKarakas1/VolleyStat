"""What the server knows about joining outside the database (docs/API_V1.md, section 10).

The attempts, the seats and the links stand in SQLite, and seats.py decides about them. This module holds what one
running server adds to that, all of it in the memory of the process:

- when each request arrived, and which decisions are still on their way through the server, so a tap that reached
  the server in time counts even when its transaction runs later (ArrivalStamp, moment);
- the published state of every pool, from which the polls answer without a database read (publish, watch);
- the last sign of life of every waiting person, until the clock writes it (heartbeat, tick);
- whether the server itself was stopped or cut off for a while, so nobody loses a place for a message that could
  not arrive (beat, due, run, done).

Nothing in here decides anything, and a restart may forget all of it. It knows the tables only through seats.py. The
numbers and the polls assume one server process for a storage folder, as storagelock.py makes sure of.
"""
from __future__ import annotations

import asyncio
import dataclasses
import itertools
import logging
import re
import threading
import time
from collections import deque
from contextlib import suppress
from typing import Any, Callable, Iterable, TypeVar

import anyio
import anyio.lowlevel
import anyio.to_thread
from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse

from . import accounts, seats
from .bodylimit import App, Receive, Scope, Send
from .db import Connect, Connection
from .jointypes import AttemptView, JoinSettings, Moment, Snapshot
from .writerlock import Ticket

log = logging.getLogger(__name__)

T = TypeVar("T")

# The threads that claims, acks, decisions and leaves write on. They have their own, so a burst of claims leaves the
# shared threads to every other route. One writes and the others wait for its lock, so more would gain nothing.
JOIN_THREADS = 4
# The counters of the requests a second are looked through above this many keys.
RATE_KEYS = 10_000
PRUNE_SECONDS = 60.0
STOP_JOIN_SECONDS = 10.0
THREAD_NAME = "volleystat-queue"

# The requests on one attempt that write. An ack and a decision are judged by their arrival, a DELETE is not. The
# router matches a path the same way, so no spelling of one reaches a route without passing here.
ATTEMPT_PATH = re.compile(r"^/v1/join-attempts/([^/]{1,64})(?:/(ack|decision))?$")


# --- sessions of the polls ------------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class _Session:
    user_id: str
    ends_at: float
    # When the database showed it, on both clocks.
    read_at: float
    read_monotonic: float


class SessionCache:
    """Whose session a token hash is, so that a poll reads no database. Times are seconds since 1970.

    Only the polls read it. Every other route reads the session in the database. An entry is trusted for `seconds`:
    a session that the operator ended from another process stops its polls after that time at the latest. `monotonic`
    is the clock that nobody sets.
    """

    def __init__(self, seconds: float = 60.0, lock: threading.Lock | None = None,
                 monotonic: Callable[[], float] = time.monotonic):
        self._seconds = seconds
        self._monotonic = monotonic
        self._lock = threading.Lock() if lock is None else lock
        self._entries: dict[str, _Session] = {}
        self._generation = 0

    def get(self, token_hash: str, now: float) -> str | None:
        """The user id of a live session, or None when the database has to say it."""
        with self._lock:
            entry = self._entries.get(token_hash)
            if entry is None:
                return None
            if not self._trusted(entry, now):
                del self._entries[token_hash]
                return None
            return entry.user_id

    def generation(self) -> int:
        """Changes with every eviction. Read it before the database, and hand it to put()."""
        with self._lock:
            return self._generation

    def put(self, token_hash: str, user_id: str, ends_at: float, now: float, generation: int | None = None) -> None:
        """Remember a session that the database showed. With `generation` nothing is stored when a session was
        evicted since: a read that began before a logout must not bring the session back."""
        with self._lock:
            if generation is None or generation == self._generation:
                self._entries[token_hash] = _Session(user_id, ends_at, now, self._monotonic())

    def evict(self, token_hash: str) -> None:
        with self._lock:
            self._generation += 1
            self._entries.pop(token_hash, None)

    def evict_user(self, user_id: str, keep: str | None = None) -> None:
        """Forget every session of the account but the one with the token hash `keep`."""
        with self._lock:
            self._generation += 1
            self._entries = {token_hash: entry for token_hash, entry in self._entries.items()
                             if entry.user_id != user_id or token_hash == keep}

    def prune(self, now: float) -> None:
        """Drop the entries that nobody may use any more. A phone that stopped polling never asks for its own."""
        with self._lock:
            self._entries = {token_hash: entry for token_hash, entry in self._entries.items()
                             if self._trusted(entry, now)}

    def _trusted(self, entry: _Session, now: float) -> bool:
        # Both clocks have to agree that the entry is young. The wall clock can be set back and then shows the same
        # minute twice, and the monotonic one stands still while the computer sleeps.
        return (abs(now - entry.read_at) < self._seconds
                and self._monotonic() - entry.read_monotonic < self._seconds and now < entry.ends_at)


# --- the arrival of a request ---------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class Arrival:
    """When a request reached the server, on both clocks."""
    wall: float
    monotonic: float
    # The number of its entry among the requests in flight, for an ack or a decision that was let in.
    entry: int | None
    refused: bool


class ArrivalStamp:
    """The outermost middleware: it stamps a request before anything reads its body.

    A decision counts by the moment it reached the server. The stamp and the entry among the requests in flight are
    made in one step, so whoever looks at the clock later also sees the request. The entry goes when the request
    ends, whichever way it ends.
    """

    def __init__(self, app: App, queue: JoinQueue):
        self.app = app
        self.queue = queue

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        judged = rate_key = None
        match = ATTEMPT_PATH.match(scope["path"])
        if match is not None and scope["method"] == ("POST" if match[2] else "DELETE"):
            judged = match[1] if match[2] else None
            rate_key = ("attempt", match[1], _session_of(scope))
        arrival = self.queue.arrive(judged, rate_key)
        scope.setdefault("state", {}).update(
            arrival=arrival.wall, arrival_monotonic=arrival.monotonic, entry=arrival.entry)
        try:
            if arrival.refused:
                await _too_fast()(scope, receive, send)
            else:
                await self.app(scope, receive, send)
        finally:
            self.queue.depart(arrival.entry)


def _session_of(scope: Scope) -> str:
    """The digest of the token, which stands in memory instead of the token itself. Every request without a usable
    token counts as one session, so nobody gets new places by changing a header that opens nothing."""
    token = accounts.bearer_token(Request(scope))
    return "" if token is None else accounts.digest(token)


def _too_fast() -> JSONResponse:
    # The error handlers of the app stand further inside, so the refusal takes its form here.
    try:
        accounts.too_many((1, "RATE"))
    except HTTPException as refusal:
        return JSONResponse(status_code=refusal.status_code, content={"error": refusal.detail}, headers=refusal.headers)
    raise AssertionError("too_many() always refuses")


# --- the queue ------------------------------------------------------------------------------------------

class _Poll:
    """A poll that waits for a change. It holds no thread and no connection."""

    __slots__ = ("pool_id", "user_id", "key", "loop", "changed", "nudged")

    def __init__(self, pool_id: str, user_id: str, key: tuple, loop: asyncio.AbstractEventLoop):
        self.pool_id, self.user_id, self.key, self.loop = pool_id, user_id, key, loop
        self.changed = asyncio.Event()
        # True once it has to answer although nothing changed for it.
        self.nudged = False


class JoinQueue:
    """The live side of every pool. app.state.queue holds the only one of a server, and the connector knows it as
    its recovery (connect.recovery).

    One small lock guards all of it, the session cache included. Nobody holds that lock across a database call, an
    await or another lock. A writer holds the writer lock first and this one inside it, never the other way round.
    `clock` is anything with time() and monotonic().
    """

    def __init__(self, connect: Connect, settings: JoinSettings, clock=time):
        self.connect = connect
        self.settings = settings
        self.clock = clock
        self._lock = threading.Lock()
        self.sessions = SessionCache(settings.session_seconds, self._lock, clock.monotonic)
        self._join_threads: anyio.lowlevel.RunVar[anyio.CapacityLimiter] = anyio.lowlevel.RunVar("join threads")
        # The acks and decisions in flight: entry -> (attempt id, arrival). A second request on an attempt has its
        # own entry, so the end of the first one leaves it protected.
        self._entries: dict[int, tuple[str, float]] = {}
        self._entry_numbers = itertools.count(1)
        # key -> the last arrivals that were let in, on the monotonic clock.
        self._requests: dict[tuple, deque[float]] = {}
        # attempt id -> the newest heartbeat that is not in the database yet.
        self._heartbeats: dict[str, float] = {}
        # The published pools, and the ways to find one. A deleted pool stays marked: a read that began before the
        # deletion must not bring it back. The ids are random and never come again.
        self._snapshots: dict[str, Snapshot] = {}
        self._pool_of_attempt: dict[str, str] = {}
        self._pool_of_team: dict[str, str] = {}
        self._gone: set[str] = set()
        # The waiting polls by (attempt or team, session): one of each at a time.
        self._polls: dict[tuple, _Poll] = {}
        # Recovery: how often something asked for one, and which of these the last one answered. Two numbers and not
        # a flag, because a pause during a recovery asks for another one. The start of the process asks for the first.
        self._wanted, self._ran, self._running = 1, 0, 0
        # The last beat as (wall, monotonic). None until beat() ran: a server without the beat task would take every
        # quiet moment for a pause.
        self._beat: tuple[float, float] | None = None
        self._run_began = (clock.time(), clock.monotonic())
        # Silence, on the monotonic clock: the last request of any kind, and when all polls were answered since.
        self._last_arrival = clock.monotonic()
        self._quiet_since: float | None = None
        self._silent = False
        # How many of the recoveries that nobody answered yet follow a silence, and the open offers to which a silence
        # already gave new time. `_running` and `_renewing` are what the recovery that runs now makes of them.
        self._after_silence, self._running_silences = 0, 0
        self._renewed, self._renewing = frozenset(), frozenset()
        self._pruned_at = clock.monotonic()
        self._stopping = False
        self._halt = threading.Event()
        self._beating: asyncio.Task | None = None
        self._ticking: threading.Thread | None = None

    # --- requests -----------------------------------------------------------------------------------------

    def arrive(self, judged: str | None, rate_key: tuple | None) -> Arrival:
        """Stamp a request. `judged` is the attempt whose deadline it has to meet, `rate_key` counts it."""
        with self._lock:
            wall, monotonic = self.clock.time(), self.clock.monotonic()
            self._last_arrival, self._quiet_since = monotonic, None
            if self._silent:
                # The phones reach the server again. What fell due in the meantime is put right first.
                self._silent = False
                self._wanted += 1
                self._after_silence += 1
            if rate_key is not None and not self._within_rate(rate_key, monotonic):
                return Arrival(wall, monotonic, None, refused=True)
            entry = None
            if judged is not None:
                entry = next(self._entry_numbers)
                self._entries[entry] = (judged, wall)
            return Arrival(wall, monotonic, entry, refused=False)

    def depart(self, entry: int | None) -> None:
        """The request ended: it protects its attempt no longer."""
        if entry is not None:
            with self._lock:
                self._entries.pop(entry, None)

    def within_rate(self, key: tuple) -> bool:
        """Count a request under `key`, or say False when a second already saw as many as it may."""
        with self._lock:
            return self._within_rate(key, self.clock.monotonic())

    def _within_rate(self, key: tuple, at: float) -> bool:
        times = self._requests.get(key)
        if times is None:
            if len(self._requests) >= RATE_KEYS:
                self._requests = {other: seen for other, seen in self._requests.items() if at - seen[-1] < 1.0}
            times = self._requests[key] = deque(maxlen=self.settings.per_second)
        if len(times) == times.maxlen and at - times[0] < 1.0:
            return False
        times.append(at)
        return True

    def body_seconds_left(self, scope: Scope) -> float | None:
        """How long the body of an ack or a decision may still take (BodyLimit), None for every other request.

        Such a request protects its attempt only for a short time, so a body that comes later decides nothing.
        """
        state = scope.get("state", {})
        if state.get("entry") is None:
            return None
        return self.settings.protect_max - (self.clock.monotonic() - state["arrival_monotonic"])

    # --- writes -------------------------------------------------------------------------------------------

    async def run_in_order(self, work: Callable[[Ticket], T]) -> T:
        """Run `work(ticket)` on a join thread, with the place in the line of writers that the request has now.

        The place is taken on the event loop, which sees the requests in the order they came. Threads that ask for
        it themselves swap places. The threads are handed out in the same order, so whoever holds one is never
        behind a request that still waits for one.
        """
        ticket = self.connect.lock.reserve()
        try:
            return await anyio.to_thread.run_sync(work, ticket, limiter=self._limiter())
        finally:
            self.connect.lock.give_back(ticket)

    def _limiter(self) -> anyio.CapacityLimiter:
        """The join threads of the running event loop. A limiter belongs to the loop that waits on it."""
        try:
            return self._join_threads.get()
        except LookupError:
            limiter = anyio.CapacityLimiter(JOIN_THREADS)
            self._join_threads.set(limiter)
            return limiter

    def moment(self, own: int | None = None) -> Moment:
        """What the server knows now. Called inside a write transaction, right before it judges.

        The time, the requests in flight and the heartbeats are read in one step, so no request can arrive between
        them unseen. `own` is the entry of the request that asks: its own arrival is judged, not protected. No time
        in here lies after now, so a wall clock that was set back makes nobody late and keeps nobody for ever.
        """
        with self._lock:
            now = self.clock.time()
            arrivals: dict[str, tuple[float, ...]] = {}
            for entry, (attempt_id, at) in self._entries.items():
                if entry != own:
                    arrivals[attempt_id] = (*arrivals.get(attempt_id, ()), min(at, now))
            seen = {attempt_id: min(at, now) for attempt_id, at in self._heartbeats.items()}
            # The server can also have paused after the connector looked, inside this very transaction. Then nobody
            # is closed for a missing message, and the next write recovers first.
            silent = self._silent or self._due(now)
        return Moment(now, self.settings, silent, arrivals, seen)

    def finish(self, db: Connection, pool_id: str, moment: Moment, changed: bool = True) -> Snapshot | None:
        """Settle the pool and publish it when anything changed in this transaction: the caller's own write
        (`changed`), this settle, or an earlier one that marked the pool. Returns the new snapshot, or None when
        nothing changed. Every write that touches a pool ends here, and nothing else moves its version."""
        changed = seats.settle(db, pool_id, moment) or changed or pool_id in db.changed_pools
        db.changed_pools.discard(pool_id)
        if not changed:
            return None
        db.execute("UPDATE seat_pools SET queue_version = queue_version + 1 WHERE id=?", (pool_id,))
        snapshot = seats.snapshot(db, pool_id, moment.now, self.settings.keep_closed)
        if snapshot is not None:
            db.after_commit.append(lambda: self.publish(snapshot))
        return snapshot

    def gone(self, db: Connection, pool_id: str) -> None:
        """This transaction deleted the pool. Its polls answer once it committed."""
        db.changed_pools.discard(pool_id)
        db.after_commit.append(lambda: self._forget_pool(pool_id))

    # --- the published pools ------------------------------------------------------------------------------

    def publish(self, snapshot: Snapshot) -> None:
        """Show the new state of a pool and wake its polls. Runs after the commit, under the writer lock."""
        with self._lock:
            before = self._snapshots.get(snapshot.pool_id)
            if snapshot.pool_id in self._gone or (before is not None and snapshot.version <= before.version):
                return
            self._install(snapshot)
            loops = self._loops_of(snapshot.pool_id)
        self._wake_on(loops, snapshot.pool_id)

    def offer_read(self, snapshot: Snapshot) -> None:
        """Keep what a poll read because no snapshot of the pool existed, after a restart for example. The read
        stands outside the order of the writers, so it never replaces a published state."""
        with self._lock:
            if snapshot.pool_id not in self._gone and snapshot.pool_id not in self._snapshots:
                self._install(snapshot)

    def known(self, pool_id: str) -> Snapshot | None:
        with self._lock:
            return self._snapshots.get(pool_id)

    def attempt(self, attempt_id: str) -> tuple[Snapshot, AttemptView] | None:
        """The attempt with the state of its pool, or None when the database has to say it."""
        with self._lock:
            snapshot = self._snapshots.get(self._pool_of_attempt.get(attempt_id, ""))
            return None if snapshot is None else (snapshot, snapshot.attempts[attempt_id])

    def pool_of_team(self, team_id: str) -> Snapshot | None:
        with self._lock:
            return self._snapshots.get(self._pool_of_team.get(team_id, ""))

    def prune(self, now: float) -> None:
        """Forget the attempts that closed long ago. A pool in which nothing happens publishes nothing, and without
        this it would show them longer than the database holds them."""
        oldest = now - self.settings.keep_closed
        with self._lock:
            for snapshot in list(self._snapshots.values()):
                kept = {attempt_id: attempt for attempt_id, attempt in snapshot.attempts.items()
                        if attempt.closed_at is None or attempt.closed_at > oldest}
                if len(kept) < len(snapshot.attempts):
                    self._install(dataclasses.replace(snapshot, attempts=kept))
        self.sessions.prune(now)

    def _install(self, snapshot: Snapshot) -> None:
        """Under the lock: replace the snapshot of the pool, and the ways that lead to it."""
        before = self._snapshots.get(snapshot.pool_id)
        if before is not None:
            for attempt_id in before.attempts.keys() - snapshot.attempts.keys():
                self._pool_of_attempt.pop(attempt_id, None)
        self._snapshots[snapshot.pool_id] = snapshot
        for attempt_id in snapshot.attempts:
            self._pool_of_attempt[attempt_id] = snapshot.pool_id
        if snapshot.team_id is not None:
            self._pool_of_team[snapshot.team_id] = snapshot.pool_id

    def _forget_pool(self, pool_id: str) -> None:
        with self._lock:
            self._gone.add(pool_id)
            snapshot = self._snapshots.pop(pool_id, None)
            if snapshot is not None:
                for attempt_id in snapshot.attempts:
                    self._pool_of_attempt.pop(attempt_id, None)
                # A team that is made again under the same id has another pool. The way to it stays free.
                if self._pool_of_team.get(snapshot.team_id) == pool_id:
                    del self._pool_of_team[snapshot.team_id]
            loops = self._loops_of(pool_id)
        self._wake_on(loops, pool_id)

    # --- the polls ----------------------------------------------------------------------------------------

    async def watch(self, pool_id: str, user_id: str, key: tuple, tag: Callable[[Snapshot], str | None],
                    known_tag: str | None, wait: float) -> tuple[Snapshot | None, bool]:
        """Wait until the caller's view of the pool differs from `known_tag`, for `wait` seconds at most.

        `tag` gives the caller's view of a snapshot in one line, or None when the caller has none in it. `key` is
        (attempt id or "live:" and the team id, session). Returns the snapshot to answer from, None for a pool that
        is gone or was never published, and True when a limit ended the wait. A poll over a limit still answers with
        the present state, so it still brings an offer.
        """
        snapshot = self.known(pool_id)
        if (snapshot is None or not known_tag or wait <= 0 or self._stopping
                or self._closed(snapshot, key[0]) or tag(snapshot) != known_tag):
            return snapshot, False
        # The time of the event loop and not of `clock`: this is a real wait, and nothing is judged by its length.
        loop = asyncio.get_running_loop()
        until = loop.time() + min(wait, self.settings.poll_wait)
        poll = _Poll(pool_id, user_id, key, loop)
        if not self._admit(poll, sum(snapshot.seats.values())):
            return snapshot, True
        try:
            while True:
                # Cleared before the look at the snapshot: a change after the look sets it again.
                poll.changed.clear()
                snapshot = self.known(pool_id)
                left = until - loop.time()
                if snapshot is None or poll.nudged or left <= 0 or tag(snapshot) != known_tag:
                    return snapshot, False
                with suppress(TimeoutError):
                    async with asyncio.timeout(left):
                        await poll.changed.wait()
        finally:
            with self._lock:
                if self._polls.get(key) is poll:
                    del self._polls[key]

    @staticmethod
    def _closed(snapshot: Snapshot, attempt_id: str) -> bool:
        attempt = snapshot.attempts.get(attempt_id)
        return attempt is not None and attempt.closed_at is not None

    def _admit(self, poll: _Poll, capacity: int) -> bool:
        """Let the poll wait, unless its account, its pool or the server has as many waiting polls as it may. An
        older poll of the same attempt and session answers first: its phone no longer listens to it."""
        with self._lock:
            older = self._polls.pop(poll.key, None)
            if older is not None:
                older.nudged = True
            waiting = self._polls.values()
            admitted = (len(waiting) < self.settings.polls_per_server
                        and sum(other.user_id == poll.user_id for other in waiting) < self.settings.polls_per_account
                        and (sum(other.pool_id == poll.pool_id for other in waiting)
                             < capacity + self.settings.polls_above_seats))
            if admitted:
                self._polls[poll.key] = poll
        if older is not None:
            self._call(older.loop, older.changed.set)
        return admitted

    def _answer_all(self) -> None:
        """Every waiting poll answers with what it has."""
        with self._lock:
            for poll in self._polls.values():
                poll.nudged = True
            loops = self._loops_of(None)
        self._wake_on(loops, None)

    def _loops_of(self, pool_id: str | None) -> set[asyncio.AbstractEventLoop]:
        """Under the lock: the event loops on which polls of the pool wait, or any poll for None."""
        return {poll.loop for poll in self._polls.values() if pool_id is None or poll.pool_id == pool_id}

    def _wake_on(self, loops: Iterable[asyncio.AbstractEventLoop], pool_id: str | None) -> None:
        for loop in loops:
            self._call(loop, self._wake, pool_id)

    @staticmethod
    def _call(loop: asyncio.AbstractEventLoop, function: Callable[..., Any], *arguments: Any) -> None:
        """Run a function on the loop from any thread. A closed loop has no poll left that could answer."""
        with suppress(RuntimeError):
            loop.call_soon_threadsafe(function, *arguments)

    def _wake(self, pool_id: str | None) -> None:
        """On an event loop: let its polls of the pool look at the new state. Each one compares its own view."""
        loop = asyncio.get_running_loop()
        with self._lock:
            polls = [poll for poll in self._polls.values()
                     if poll.loop is loop and (pool_id is None or poll.pool_id == pool_id)]
        for poll in polls:
            poll.changed.set()

    # --- heartbeats ---------------------------------------------------------------------------------------

    def heartbeat(self, attempt_id: str, arrival: float) -> None:
        """A sign of life of a waiting person. The clock writes it with the others; until then moment() shows it."""
        with self._lock:
            newest = max(arrival, self._heartbeats.get(attempt_id, arrival))
            # Not after now: with the wall clock set back an older heartbeat would hide the newer ones.
            self._heartbeats[attempt_id] = min(newest, self.clock.time())

    def _forget_heartbeats(self, written: dict[str, float]) -> None:
        """These are in the database. One that a newer heartbeat replaced in the meantime stays."""
        with self._lock:
            for attempt_id, at in written.items():
                if self._heartbeats.get(attempt_id) == at:
                    del self._heartbeats[attempt_id]

    # --- pauses and silence -------------------------------------------------------------------------------

    def beat(self) -> None:
        """One step of the beat on the event loop: notice that the process stood still, and that nobody calls.

        A stopped process, a computer that slept and a changed wall clock show in the distance from the last beat.
        Then the next write transaction recovers before it judges anybody (due, run, done).
        """
        with self._lock:
            wall, monotonic = self.clock.time(), self.clock.monotonic()
            if self._beat is not None:
                passed = monotonic - self._beat[1]
                jumped = (wall - self._beat[0]) - passed
                if max(passed, abs(jumped)) > self.settings.pause_gap:
                    self._wanted += 1
            self._beat = (wall, monotonic)
            quiet = self._listen(monotonic)
        if quiet:
            self._answer_all()

    def _listen(self, monotonic: float) -> bool:
        """Under the lock: whether a quiet round begins with this beat.

        When no request came for a while, every waiting poll is answered. A phone that is there polls again at once.
        When still nothing comes, the way to the server is cut, not one phone: a silence, which lasts until the next
        request. One person alone can just have gone, so it takes two with an open attempt.
        """
        if self._silent or not self._two_people_open():
            return False
        if self._quiet_since is None:
            if monotonic - self._last_arrival >= self.settings.silence:
                self._quiet_since = monotonic
                return True
        elif monotonic - self._quiet_since >= self.settings.silence:
            self._silent = True
        return False

    def _two_people_open(self) -> bool:
        people: set[str] = set()
        for snapshot in self._snapshots.values():
            people |= snapshot.open_people
            if len(people) >= 2:
                return True
        return False

    def due(self) -> bool:
        """Whether a recovery has to run before the next judgment. The connector asks inside every write."""
        with self._lock:
            return self._due(self.clock.time())

    def _due(self, now: float) -> bool:
        # The distance from the last beat counts as well: the first writer after a pause can be faster than the beat.
        return self._wanted != self._ran or (self._beat is not None and self._far_from_beat(now))

    def _far_from_beat(self, now: float) -> bool:
        return abs(now - self._beat[0]) > self.settings.pause_gap

    def run(self, db: Connection) -> None:
        """The recovery, in a transaction of its own: the open attempts get their time back, and their pools are
        settled and published. The heartbeats it found are answered by it, because it counts everybody as seen.

        A silence gives one offer new time only once. On a server without other requests one slow phone ends a
        silence every few seconds, and an offer to a phone that is gone would else keep its seat for ever. A pause of
        the server gives every offer its time again: nobody could answer it.
        """
        with self._lock:
            self._running, self._running_silences = self._wanted, self._after_silence
            self._run_began = (self.clock.time(), self.clock.monotonic())
            silence_only = (0 < self._after_silence == self._wanted - self._ran
                            and (self._beat is None or not self._far_from_beat(self._run_began[0])))
            offers = frozenset(attempt.id for snapshot in self._snapshots.values()
                               for attempt in snapshot.attempts.values() if attempt.state == "OFFERED")
            keep = self._renewed if silence_only else frozenset()
            self._renewing = offers if silence_only else self._renewed & offers
            seen = dict(self._heartbeats)
        moment = self.moment()
        for pool_id in seats.recover(db, moment, keep):
            self.finish(db, pool_id, moment)
        db.after_commit.append(lambda: self._forget_heartbeats(seen))

    def done(self) -> None:
        """The recovery committed. It put right what lay before its beginning, so the beat counts from there: a
        pause inside it shows and asks for another one. A beat that came later knows better and stays."""
        with self._lock:
            self._ran = self._running
            self._after_silence -= self._running_silences
            self._renewed = self._renewing
            if self._beat is not None and self._beat[1] <= self._run_began[1]:
                self._beat = self._run_began
            self._silent, self._quiet_since = False, None

    # --- the clock ----------------------------------------------------------------------------------------

    def tick(self) -> None:
        """One step of the clock, on its own thread: write the heartbeats and settle the pools whose time came.

        It remembers no deadline. What is due stands in the database, so a restart misses nothing.
        """
        if self.due():
            with self.connect(write=True):
                pass  # The connector runs the recovery before it hands the transaction over.
        self._write_heartbeats()
        with self.connect() as db:
            pools = seats.due_pools(db, self.clock.time())
        for pool_id in pools:
            try:
                with self.connect(write=True) as db:
                    self.finish(db, pool_id, self.moment(), changed=False)
            except Exception:
                log.exception("The clock could not settle pool %s", pool_id)
        if self.clock.monotonic() - self._pruned_at >= PRUNE_SECONDS:
            self._pruned_at = self.clock.monotonic()
            self.prune(self.clock.time())

    def _write_heartbeats(self) -> None:
        """All heartbeats in one transaction. Each one leaves the memory only after the commit, so at every moment
        it stands in the memory or in the file, and nobody whose poll arrived is dropped in between."""
        with self._lock:
            if not self._heartbeats:
                return
        with self.connect(write=True) as db:
            with self._lock:
                now = self.clock.time()
                written = dict(self._heartbeats)
            seats.flush_heartbeats(db, {attempt_id: min(at, now) for attempt_id, at in written.items()},
                                   self.settings.heartbeat)
            db.after_commit.append(lambda: self._forget_heartbeats(written))

    async def start(self) -> None:
        """Start the clock and the beat. The clock is a thread and not a task, so a crowded thread pool cannot hold
        it back. The beat is a task, so it also notices an event loop that stood still."""
        self._stopping = False
        self._halt = threading.Event()
        self._ticking = threading.Thread(target=self._run_clock, args=(self._halt,), name=THREAD_NAME, daemon=True)
        self._ticking.start()
        self._beating = asyncio.create_task(self._run_beat(), name="volleystat-beat")

    def answer_polls(self) -> None:
        """The server is about to stop: every waiting poll answers with what it has, and a later one does not wait. The
        clock runs on until stop(), because other requests may still be under way."""
        if not self._stopping:
            self._stopping = True
            self._answer_all()

    async def stop(self) -> None:
        """Stop both and answer every waiting poll, so that no phone holds the server up."""
        self._stopping = True
        self._halt.set()
        if self._beating is not None:
            self._beating.cancel()
            await asyncio.gather(self._beating, return_exceptions=True)
            self._beating = None
        with self._lock:
            self._beat = None
        self._answer_all()
        if self._ticking is not None:
            await anyio.to_thread.run_sync(self._ticking.join, STOP_JOIN_SECONDS)
            self._ticking = None

    def _run_clock(self, halt: threading.Event) -> None:
        while not halt.wait(self.settings.tick):
            try:
                self.tick()
            except Exception:
                log.exception("A step of the clock failed")

    async def _run_beat(self) -> None:
        while True:
            try:
                self.beat()
            except Exception:
                log.exception("A step of the beat failed")
            await asyncio.sleep(self.settings.beat)
