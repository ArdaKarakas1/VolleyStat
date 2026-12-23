"""The live side of joining: arrivals, published pools, polls, heartbeats, pauses and the clock (app/joinlive.py).

The engine (app/seats.py) is a stand-in here. A test writes the attempts as it wants them, and it looks at the Moment
that the engine would judge by. test_join_together.py runs both. No test waits for a deadline: the clock is moved by
hand.
"""
import asyncio
import dataclasses
import inspect
import json
import selectors
import sqlite3
import threading
import time
from contextlib import closing, contextmanager

import anyio.to_thread
import pytest
from fastapi import HTTPException

from app import accounts, joinlive, seats
from app.db import connector, migrate, new_id
from app.joinlive import ArrivalStamp, JoinQueue
from app.jointypes import AttemptView, JoinSettings, Snapshot
from tests.helpers import wait_for

SETTINGS = JoinSettings()


def attempt(attempt_id, user_id=None, state="WAITING", queue_no=1, **fields):
    empty = {field.name: None for field in dataclasses.fields(AttemptView)}
    return AttemptView(**{**empty, "id": attempt_id, "user_id": user_id or f"user of {attempt_id}", "state": state,
                          "queue_no": queue_no, "link_hash": "link", **fields})


class FakeEngine:
    """Stands in for the functions of seats.py that the live side calls."""

    def __init__(self):
        self.attempts: dict[str, tuple[AttemptView, ...]] = {}
        # Pools that the next settle changes, and what the clock finds due.
        self.stale: set[str] = set()
        self.due: list[str] = []
        self.settled, self.recoveries, self.flushes, self.kept = [], [], [], []
        self.open_pools: list[str] = []
        # Called in the middle of a recovery, of a flush and of a settle.
        self.during_recovery = self.during_flush = self.after_flush = self.during_settle = lambda: None

    def settle(self, db, pool_id, moment):
        assert db.in_transaction
        self.settled.append((pool_id, moment))
        self.during_settle()
        if pool_id not in self.stale:
            return False
        self.stale.discard(pool_id)
        db.changed_pools.add(pool_id)
        return True

    def snapshot(self, db, pool_id, now, keep_closed=600.0, include=None):
        self.kept.append(keep_closed)
        pool = db.execute("SELECT p.*, (SELECT user_id FROM memberships m WHERE m.team_id = p.team_id AND"
                          " role='CAPTAIN') AS captain FROM seat_pools p WHERE id=?", (pool_id,)).fetchone()
        if pool is None:
            return None
        attempts = self.attempts.get(pool_id, ())
        return Snapshot(
            pool_id=pool_id, kind=pool["kind"], version=pool["queue_version"],
            seats={"STARTER": pool["starter_seats"], "SUBSTITUTE": pool["substitute_seats"]},
            holders={"STARTER": 1, "SUBSTITUTE": 0}, deciding={"STARTER": 0, "SUBSTITUTE": 0},
            waiting=tuple(a.id for a in sorted(attempts, key=lambda a: a.queue_no) if a.state == "WAITING"),
            attempts={a.id: dataclasses.replace(a, pool_id=pool_id) for a in attempts},
            open_people=frozenset(a.user_id for a in attempts if a.closed_at is None),
            link=None, target={}, team_id=pool["team_id"], captain_id=pool["captain"], new_joins=0)

    def recover(self, db, moment, renewed=()):
        self.recoveries.append(moment)
        self.during_recovery()
        return list(self.open_pools)

    def due_pools(self, db, now):
        return list(self.due)

    def flush_heartbeats(self, db, seen, heartbeat):
        self.flushes.append((dict(seen), heartbeat))
        self.during_flush()
        # Runs after the commit and before what the live side does then.
        db.after_commit.append(self.after_flush)


class World:
    """A database with teams, the live side over it, and the fake engine."""

    def __init__(self, path, clock, engine, settings=SETTINGS):
        self.path, self.clock, self.engine = path, clock, engine
        migrate(path)
        self.connect = connector(path)
        self.queue = JoinQueue(self.connect, settings, clock)
        self.connect.recovery = self.queue
        with self.connect(write=True):
            pass  # The start of a server recovers once.
        engine.recoveries.clear()

    def team(self, team_id=None):
        """Make a team and return the id of its pool."""
        team_id, pool_id = team_id or new_id(), new_id()
        with self.connect(write=True) as db:
            db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,'Kuzey Spor',?,'x')", (team_id, new_id()[:4]))
            db.execute("INSERT INTO seat_pools(id, kind, team_id, starter_seats, substitute_seats, created_at)"
                       " VALUES(?,'TEAM',?,6,6,'x')", (pool_id, team_id))
        return pool_id

    def team_of(self, pool_id):
        with self.connect() as db:
            return db.execute("SELECT team_id FROM seat_pools WHERE id=?", (pool_id,)).fetchone()[0]

    def pool(self, *attempts):
        pool_id = self.team()
        self.show(pool_id, *attempts)
        return pool_id

    def show(self, pool_id, *attempts):
        """The engine changed the pool to these attempts, and the write publishes it."""
        self.engine.attempts[pool_id] = attempts
        return self.finish(pool_id)

    def finish(self, pool_id, **options):
        with self.connect(write=True) as db:
            return self.queue.finish(db, pool_id, self.queue.moment(), **options)

    def delete(self, pool_id):
        with self.connect(write=True) as db:
            db.execute("DELETE FROM teams WHERE id=(SELECT team_id FROM seat_pools WHERE id=?)", (pool_id,))
            self.queue.gone(db, pool_id)

    def moment(self):
        with self.connect(write=True):
            return self.queue.moment()

    def beat_for(self, seconds):
        """The beat of a running server for so long, and nothing else."""
        for _ in range(round(seconds / SETTINGS.beat)):
            self.clock.advance(SETTINGS.beat)
            self.queue.beat()

    def watch(self, pool_id, attempt_id, known_tag=None, session="phone", user_id=None, wait=15.0, tag=None):
        """A poll of the attempt that knows the present view unless the test names another one."""
        tag = tag or view_of(attempt_id)
        if known_tag is None:
            known_tag = tag(self.queue.known(pool_id))
        user_id = user_id or self.queue.known(pool_id).attempts[attempt_id].user_id
        return self.queue.watch(pool_id, user_id, (attempt_id, session), tag, known_tag, wait)


def view_of(attempt_id):
    """What the person of an attempt sees: the place in the queue, or the state with its deadline."""
    def tag(snapshot):
        own = snapshot.attempts.get(attempt_id)
        if own is None:
            return None
        if own.state == "WAITING":
            return f"W.{snapshot.waiting.index(attempt_id)}"
        return f"{own.state}.{own.expires_at}"
    return tag


@pytest.fixture
def engine(monkeypatch):
    fake = FakeEngine()
    for name in ("settle", "snapshot", "recover", "due_pools", "flush_heartbeats"):
        stand_in = getattr(fake, name)
        # A stand-in with other arguments than the engine would hide a call that fails in the server.
        assert arguments(stand_in) == arguments(getattr(seats, name)), name
        monkeypatch.setattr(seats, name, stand_in)
    return fake


def arguments(function):
    return [(argument.name, argument.default) for argument in inspect.signature(function).parameters.values()]


@pytest.fixture
def make_world(tmp_path, fake_clock, engine):
    return lambda **scaled: World(tmp_path / "volleystat.sqlite3", fake_clock, engine, JoinSettings(**scaled))


@pytest.fixture
def world(make_world):
    return make_world()


async def turns(count=10):
    """Let everything run that can run now. Whoever still waits afterwards waits for something."""
    for _ in range(count):
        await asyncio.sleep(0)


async def asleep(world, *polls):
    """Start the polls and return their tasks once all of them wait."""
    tasks = [asyncio.ensure_future(poll) for poll in polls]
    await turns()
    assert not any(task.done() for task in tasks)
    return tasks


# --- arrivals -----------------------------------------------------------------------------------------------

def request(method, path, token="phone-1"):
    return {"type": "http", "method": method, "path": path,
            "headers": [] if token is None else [(b"authorization", f"Bearer {token}".encode())]}


async def empty_body():
    return {"type": "http.request", "body": b"", "more_body": False}


class Server:
    """The middleware in front of a route that answers nothing. send() returns the status and the answer."""

    def __init__(self, queue, route=None):
        self.queue, self.reached = queue, []
        self.stamp = ArrivalStamp(route or self.route, queue)

    async def route(self, scope, receive, send):
        self.reached.append(scope)

    async def call(self, scope, receive=empty_body):
        sent = []

        async def send(message):
            sent.append(message)

        await self.stamp(scope, receive, send)
        if not sent:
            return None
        return (sent[0]["status"], {name.decode(): value.decode() for name, value in sent[0]["headers"]},
                json.loads(sent[1]["body"]))

    def send(self, *arguments, **options):
        return asyncio.run(self.call(request(*arguments, **options)))


def test_the_stamp_stands_before_the_body_is_read(world):
    """The headers are here and the body comes 0.6 s later: the decision counts from its headers, and everybody who
    judges in between sees that it is on its way."""
    arrived = world.clock.time()
    seen = []

    async def slow_body():
        seen.append(world.queue.moment())
        world.clock.advance(0.6)
        return await empty_body()

    async def route(scope, receive, send):
        await receive()
        seen.append(world.queue.moment(own=scope["state"]["entry"]))
        assert scope["state"]["arrival"] == arrived
        assert world.queue.body_seconds_left(scope) == pytest.approx(SETTINGS.protect_max - 0.6)

    for action in ("ack", "decision"):
        seen.clear()
        arrived = world.clock.time()
        asyncio.run(Server(world.queue, route).call(request("POST", f"/v1/join-attempts/a1/{action}"), slow_body))
        assert seen[0].arrivals == {"a1": (arrived,)}
        # The request that asks is judged by its own arrival. It does not protect itself.
        assert seen[1].arrivals == {} and seen[1].now == arrived + 0.6


def test_only_an_ack_and_a_decision_stand_among_the_requests_in_flight(world):
    async def route(scope, receive, send):
        assert world.queue.moment().arrivals == {}
        assert scope["state"]["entry"] is None and scope["state"]["arrival"] == world.clock.time()
        assert world.queue.body_seconds_left(scope) is None

    server = Server(world.queue, route)
    for method, path in (("GET", "/v1/join-attempts/a1"), ("DELETE", "/v1/join-attempts/a1"),
                         ("POST", "/v1/join-attempts"), ("GET", "/v1/join-attempts/a1/decision"),
                         ("DELETE", "/v1/join-attempts/a1/ack"), ("POST", "/v1/join-attempts/a1/other"),
                         ("POST", "/v1/join-attempts/a1/ack/more"), ("POST", "/v2/v1/join-attempts/a1/ack")):
        server.send(method, path)


def test_an_entry_goes_when_its_request_ends_or_fails(world):
    """Two requests on one attempt have an entry each, so the end of one leaves the other in place."""
    async def scenes():
        first, second = asyncio.Event(), asyncio.Event()

        async def route(scope, receive, send):
            await {"one": first, "two": second}[scope["headers"][0][1].decode().removeprefix("Bearer ")].wait()
            if scope["path"].endswith("ack"):
                raise ValueError("the route failed")

        server = Server(world.queue, route)
        start = world.clock.time()
        one = asyncio.ensure_future(server.call(request("POST", "/v1/join-attempts/a1/ack", "one")))
        await turns()
        world.clock.advance(1)
        two = asyncio.ensure_future(server.call(request("POST", "/v1/join-attempts/a1/decision", "two")))
        await turns()
        assert world.queue.moment().arrivals == {"a1": (start, start + 1)}
        first.set()
        with pytest.raises(ValueError):
            await one
        assert world.queue.moment().arrivals == {"a1": (start + 1,)}
        two.cancel()
        await asyncio.gather(two, return_exceptions=True)
        assert world.queue.moment().arrivals == {}

    asyncio.run(scenes())


def test_five_requests_a_second_for_each_attempt_and_session(world):
    server = Server(world.queue)
    # Ack, decision and DELETE on one attempt count together.
    for method, path in (("POST", "/ack"), ("POST", "/decision"), ("DELETE", ""), ("POST", "/decision"), ("DELETE", "")):
        assert server.send(method, f"/v1/join-attempts/a1{path}") is None
        world.clock.advance(0.1)
    status, headers, body = server.send("POST", "/v1/join-attempts/a1/decision")
    assert (status, headers["retry-after"]) == (429, "1")
    assert body == {"error": {"code": "TOO_MANY_ATTEMPTS", "message": "Too many requests",
                              "details": {"retryAfterSeconds": 1, "scope": "RATE"}}}
    # The route never saw it, and it protects nothing.
    assert len(server.reached) == 5 and world.queue.moment().arrivals == {}
    # Another session, another attempt and a poll have places of their own.
    assert server.send("POST", "/v1/join-attempts/a1/decision", token="phone-2") is None
    assert server.send("POST", "/v1/join-attempts/a2/decision") is None
    assert all(server.send("GET", "/v1/join-attempts/a1") is None for _ in range(10))
    # A second after the first of the five there is room for one more, and for one only.
    world.clock.advance(0.5)
    assert server.send("DELETE", "/v1/join-attempts/a1") is None
    assert server.send("DELETE", "/v1/join-attempts/a1")[0] == 429


@pytest.mark.parametrize("scope, message", [
    ("RATE", "Too many requests"), ("INVITES", "Too many requests"),
    ("USER", "Too many failed attempts; wait before trying again"),
])
def test_a_limit_on_requests_does_not_speak_of_failed_attempts(scope, message):
    with pytest.raises(HTTPException) as refused:
        accounts.too_many((7, scope))
    assert refused.value.detail == {"code": "TOO_MANY_ATTEMPTS", "message": message,
                                    "details": {"retryAfterSeconds": 7, "scope": scope}}
    assert (refused.value.status_code, refused.value.headers) == (429, {"Retry-After": "7"})


def test_a_header_that_opens_nothing_makes_no_new_places(world):
    """The same token in another spelling, and headers without a usable token, count as the sessions they are."""
    server = Server(world.queue)

    def decide(header):
        scope = request("POST", "/v1/join-attempts/a1/decision", None)
        scope["headers"] = [(b"authorization", header)]
        return asyncio.run(server.call(scope))

    spellings = [b"Bearer abc", b"bearer abc", b"BEARER  abc", b"Bearer abc ", b"bEARER abc"]
    assert [decide(header) for header in spellings] == [None] * 5
    assert decide(b"Bearer   abc")[0] == 429
    assert [decide(f"Basic {number}".encode()) for number in range(5)] == [None] * 5
    assert decide(b"Nonsense")[0] == 429


def test_claims_count_under_their_account_and_old_counters_go(world, monkeypatch):
    queue = world.queue
    assert [queue.within_rate(("claim", "u1")) for _ in range(6)] == [True] * 5 + [False]
    assert queue.within_rate(("claim", "u2"))
    world.clock.advance(1)
    assert queue.within_rate(("claim", "u1"))
    # A flood of keys does not fill the memory: those older than a second make room for a new one.
    monkeypatch.setattr(joinlive, "RATE_KEYS", 100)
    for number in range(98):
        queue.within_rate(("claim", f"flood {number}"))
    assert len(queue._requests) == 100
    world.clock.advance(0.5)
    queue.within_rate(("claim", "u1"))
    world.clock.advance(0.6)
    queue.within_rate(("claim", "new"))
    assert set(queue._requests) == {("claim", "u1"), ("claim", "new")}


# --- the published pools ------------------------------------------------------------------------------------

def test_every_change_of_a_pool_moves_its_version_and_shows_after_the_commit(world):
    pool_id = world.team()
    assert world.queue.known(pool_id) is None
    world.engine.attempts[pool_id] = (attempt("a1"),)
    with world.connect(write=True) as db:
        snapshot = world.queue.finish(db, pool_id, world.queue.moment())
        assert snapshot.version == 1 and world.queue.known(pool_id) is None
    assert world.queue.known(pool_id) is snapshot
    assert world.queue.attempt("a1") == (snapshot, snapshot.attempts["a1"])
    assert world.queue.pool_of_team(world.team_of(pool_id)) is snapshot
    assert world.queue.attempt("a2") is None and world.queue.pool_of_team("nobody's") is None

    # Nothing changed: no version, no snapshot.
    assert world.finish(pool_id, changed=False) is None and world.queue.known(pool_id) is snapshot
    # The settle inside finish changed something, and so did an earlier one of the same transaction.
    world.engine.stale.add(pool_id)
    assert world.finish(pool_id, changed=False).version == 2
    with world.connect(write=True) as db:
        db.changed_pools.add(pool_id)
        assert world.queue.finish(db, pool_id, world.queue.moment(), changed=False).version == 3
        assert world.queue.finish(db, pool_id, world.queue.moment(), changed=False) is None
    # A write that was rolled back shows nothing.
    with pytest.raises(ValueError), world.connect(write=True) as db:
        world.queue.finish(db, pool_id, world.queue.moment())
        raise ValueError
    assert world.queue.known(pool_id).version == 3
    # A pool that the transaction deleted has nothing to show.
    with world.connect(write=True) as db:
        db.execute("DELETE FROM seat_pools WHERE id=?", (pool_id,))
        assert world.queue.finish(db, pool_id, world.queue.moment()) is None


def test_a_pool_shows_closed_attempts_as_long_as_the_settings_say(make_world):
    world = make_world(keep_closed=60.0)
    world.pool(attempt("a1", state="LEFT", closed_at=world.clock.time()))
    assert world.engine.kept == [60.0]
    world.clock.advance(60)
    world.queue.tick()
    assert world.queue.attempt("a1") is None


def test_a_snapshot_is_replaced_only_by_a_higher_version(world):
    pool_id = world.pool(attempt("a1"), attempt("a2", queue_no=2))
    second = world.show(pool_id, attempt("a1"))
    # The attempt that left the snapshot is found no more.
    assert world.queue.attempt("a2") is None and world.queue.attempt("a1")[0] is second
    world.queue.publish(dataclasses.replace(second, version=1, attempts={}))
    world.queue.publish(dataclasses.replace(second, attempts={}))
    assert world.queue.known(pool_id) is second
    # What a poll read stands in only while the server knows nothing of the pool.
    world.queue.offer_read(dataclasses.replace(second, version=9))
    assert world.queue.known(pool_id) is second
    other = dataclasses.replace(second, pool_id="after a restart", team_id="t2", attempts={"a9": attempt("a9")})
    world.queue.offer_read(other)
    assert world.queue.known("after a restart") is other and world.queue.attempt("a9")[0] is other
    assert world.queue.pool_of_team("t2") is other


def test_a_slow_read_never_brings_a_deleted_pool_back(world):
    pool_id = world.pool(attempt("a1"))
    read = world.queue.known(pool_id)
    world.delete(pool_id)
    world.queue.offer_read(read)
    world.queue.publish(dataclasses.replace(read, version=99))
    assert world.queue.known(pool_id) is None and world.queue.attempt("a1") is None
    # Only the mark that it is gone stays in the memory.
    assert world.queue._pool_of_attempt == {} and world.queue._pool_of_team == {}


def test_a_deletion_that_rolls_back_leaves_the_pool_as_it_was(world):
    """The mark that a pool is gone never goes away again, so it must not come from a write that did not happen."""
    pool_id = world.pool(attempt("a1"))
    present = world.queue.known(pool_id)
    with pytest.raises(ValueError), world.connect(write=True) as db:
        world.queue.gone(db, pool_id)
        assert world.queue.known(pool_id) is present
        raise ValueError
    assert world.queue.known(pool_id) is present and world.queue.attempt("a1") is not None
    assert world.finish(pool_id).version == present.version + 1 == world.queue.known(pool_id).version


def test_a_team_made_again_under_the_same_id_finds_its_new_pool(world):
    old_pool = world.pool(attempt("a1"))
    team_id = world.team_of(old_pool)
    world.delete(old_pool)
    assert world.queue.pool_of_team(team_id) is None
    new_pool = world.team(team_id)
    snapshot = world.show(new_pool, attempt("a2"))
    assert world.queue.pool_of_team(team_id) is snapshot
    # The end of the old pool never takes the way to the new one away, whichever of the two shows first.
    newest = dataclasses.replace(snapshot, pool_id="the third pool")
    world.queue.offer_read(newest)
    world.delete(new_pool)
    assert world.queue.pool_of_team(team_id) is newest


def test_an_idle_pool_forgets_closed_attempts_after_ten_minutes(world):
    closed = attempt("a1", state="LEFT", closed_at=world.clock.time())
    pool_id = world.pool(closed, attempt("a2", queue_no=2))
    version = world.queue.known(pool_id).version
    world.queue.sessions.put("a phone that polls no more", "u1", ends_at=world.clock.time() + 3600, now=world.clock.time())
    world.clock.advance(599)
    world.queue.tick()
    assert world.queue.attempt("a1") is not None
    # The clock looks once a minute.
    world.clock.advance(59)
    world.queue.tick()
    assert world.queue.attempt("a1") is not None
    world.clock.advance(1)
    world.queue.tick()
    assert world.queue.attempt("a1") is None and list(world.queue.known(pool_id).attempts) == ["a2"]
    assert world.queue.known(pool_id).version == version
    # The sessions that nobody asked for go with them.
    assert world.queue.sessions._entries == {}


# --- the polls ----------------------------------------------------------------------------------------------

def test_a_poll_wakes_when_its_tag_changes_and_sleeps_through_other_claims(world):
    a1, a2, a3 = (attempt(f"a{number}", queue_no=number) for number in (1, 2, 3))
    pool_id = world.pool(a1, a2)

    async def scene():
        looks = []

        def tag(snapshot):
            looks.append(snapshot.version)
            return view_of("a2")(snapshot)

        [task] = await asleep(world, world.watch(pool_id, "a2", tag=tag))
        # Somebody claims behind it. The poll looks, sees its own place unchanged and goes on waiting.
        await asyncio.to_thread(world.show, pool_id, a1, a2, a3)
        await turns()
        assert not task.done() and looks[-1] == 2
        # The person in front leaves.
        await asyncio.to_thread(world.show, pool_id, a2, a3)
        snapshot, limited = await task
        assert snapshot.version == 3 and snapshot.waiting == ("a2", "a3") and not limited
        assert world.queue._polls == {}

    asyncio.run(scene())


def test_a_holders_poll_sleeps_through_the_queue(world):
    holder = attempt("a1", state="HOLDING", expires_at=10.0)
    pool_id = world.pool(holder)

    async def scene():
        [task] = await asleep(world, world.watch(pool_id, "a1"))
        for people in (2, 3, 4):
            await asyncio.to_thread(world.show, pool_id, holder, *(attempt(f"a{n}", queue_no=n) for n in range(2, people + 1)))
            await turns()
        assert not task.done()
        await asyncio.to_thread(world.show, pool_id, attempt("a1", state="JOINED", closed_at=9.0))
        assert (await task)[0].attempts["a1"].state == "JOINED"

    asyncio.run(scene())


def test_a_poll_with_nothing_to_wait_for_answers_at_once(world):
    pool_id = world.pool(attempt("a1"), attempt("a2", state="LEFT", closed_at=1.0, queue_no=2))

    async def scene():
        present = world.queue.known(pool_id)
        for poll in (world.watch(pool_id, "a1", known_tag="W.7"), world.watch(pool_id, "a1", known_tag=""),
                     world.watch(pool_id, "a1", wait=0), world.watch(pool_id, "a2")):
            assert await poll == (present, False)
        assert await world.queue.watch("unknown", "u", ("a", "s"), view_of("a"), "W.1", 15) == (None, False)
        # A person whose attempt left the snapshot has no view any more, whatever the phone knows.
        for known in ("W.1", None):
            assert await world.queue.watch(pool_id, "u", ("gone", "s"), view_of("gone"), known, 15) == (present, False)

    asyncio.run(asyncio.wait_for(scene(), 5))


def test_a_wait_ends_after_its_seconds(world, make_world):
    def poll(world, wait):
        pool_id = world.pool(attempt("a1"))
        began = time.monotonic()
        answer = asyncio.run(asyncio.wait_for(world.watch(pool_id, "a1", wait=wait), 5))
        assert answer == (world.queue.known(pool_id), False) and world.queue._polls == {}
        assert time.monotonic() - began >= 0.05

    poll(world, wait=0.05)
    # Nobody waits longer than the longest wait of the server.
    poll(make_world(poll_wait=0.05), wait=3600)


def loop_that_skips_waits():
    """An event loop whose time jumps to the next timer, so a wait of 15 s has its exact length and takes no time."""
    selector = selectors.DefaultSelector()
    select, skipped = selector.select, [0.0]

    def jump(timeout=None):
        skipped[0] += timeout or 0.0
        return select(0)

    selector.select = jump
    loop = asyncio.SelectorEventLoop(selector)
    now = loop.time
    loop.time = lambda: now() + skipped[0]
    return loop


def test_a_waiting_poll_looks_when_something_happened_and_ends_in_time(world):
    """Hundreds of polls can wait at once. One that looked again and again would cost the server its processor."""
    pool_id = world.pool(attempt("a1"))
    looks = []

    def tag(snapshot):
        looks.append(snapshot.version)
        return view_of("a1")(snapshot)

    async def scene():
        known, loop = view_of("a1")(world.queue.known(pool_id)), asyncio.get_running_loop()
        for wait, lasts in ((15.0, 15.0), (2.0, 2.0), (3600.0, SETTINGS.poll_wait)):
            looks.clear()
            began = loop.time()
            assert await world.watch(pool_id, "a1", known_tag=known, wait=wait, tag=tag) == (world.queue.known(pool_id), False)
            assert loop.time() - began == pytest.approx(lasts, abs=0.1)
            # Once before the wait and once in it. A timer that comes a hair early may bring one more.
            assert len(looks) <= 3

    asyncio.run(scene(), loop_factory=loop_that_skips_waits)


def test_a_poll_answers_when_its_pool_goes_or_its_view_ends(world):
    first, second = world.pool(attempt("a1")), world.pool(attempt("a2"))

    def captains_view(snapshot):
        return "captain" if snapshot.captain_id is None else None

    async def scene():
        polls = await asleep(world, world.watch(first, "a1"), world.watch(second, "a2"),
                             world.watch(second, "live:team", tag=captains_view, user_id="c"))
        await asyncio.to_thread(world.delete, first)
        assert await polls[0] == (None, False)
        await turns()
        assert not polls[1].done() and not polls[2].done()
        # Another person becomes the captain: the view of the former one ends, and the queue sleeps on.
        published = world.queue.known(second)
        world.queue.publish(dataclasses.replace(published, version=published.version + 1, captain_id="another"))
        assert (await polls[2])[0].captain_id == "another"
        assert not polls[1].done()
        polls[1].cancel()
        await asyncio.gather(polls[1], return_exceptions=True)
        assert world.queue._polls == {}

    asyncio.run(asyncio.wait_for(scene(), 5))


def test_a_newer_poll_answers_the_older_one(world):
    pool_id = world.pool(attempt("a1"))

    async def scene():
        older, other_phone = await asleep(world, world.watch(pool_id, "a1"), world.watch(pool_id, "a1", session="tablet"))
        [newer] = await asleep(world, world.watch(pool_id, "a1"))
        assert await asyncio.wait_for(older, 5) == (world.queue.known(pool_id), False)
        await turns()
        # The newer one keeps its place when the older one leaves, and two phones never push each other out.
        assert not newer.done() and not other_phone.done() and len(world.queue._polls) == 2
        await asyncio.to_thread(world.show, pool_id)
        await asyncio.wait_for(asyncio.gather(newer, other_phone), 5)

    asyncio.run(scene())


@pytest.mark.parametrize("limits, same_account, same_pool", [
    ({"polls_per_account": 2}, True, False),
    ({"polls_above_seats": -10}, False, True),
    ({"polls_per_server": 2}, False, False),
], ids=["account", "pool", "server"])
def test_each_cap_answers_at_once_and_still_counts_the_heartbeat(make_world, limits, same_account, same_pool):
    """Two polls may wait. The third one answers at once with the present state and says that a limit ended it."""
    world = make_world(**limits)

    people = [attempt(f"a{n}", user_id="one" if same_account else None, queue_no=n) for n in (1, 2, 3)]
    pools = [world.pool(*people)] * 3 if same_pool else [world.pool(person) for person in people]

    async def scene():
        waiting = await asleep(world, *(world.watch(pools[n], f"a{n + 1}") for n in (0, 1)))
        world.queue.heartbeat("a3", world.clock.time())
        assert await asyncio.wait_for(world.watch(pools[2], "a3"), 5) == (world.queue.known(pools[2]), True)
        assert world.queue.moment().seen == {"a3": world.clock.time()}
        # A poll that does not want to wait needs no place, and no limit ended it.
        assert await asyncio.wait_for(world.watch(pools[2], "a3", wait=0), 5) == (world.queue.known(pools[2]), False)
        # A place that gets free is free for the next one, and a newer poll takes the place of its older one.
        [newer] = await asleep(world, world.watch(pools[0], "a1"))
        await asyncio.wait_for(waiting[0], 5)
        await asyncio.to_thread(world.show, pools[1])
        await asyncio.wait_for(waiting[1], 5)
        await asyncio.to_thread(world.show, pools[1], *people)
        [third] = await asleep(world, world.watch(pools[2], "a3", known_tag=view_of("a3")(world.queue.known(pools[2]))))
        for task in (newer, third):
            task.cancel()
        await asyncio.gather(newer, third, return_exceptions=True)

    asyncio.run(scene())


def test_the_polls_of_other_pools_take_no_place_of_a_pool(make_world):
    """Two teams fill their queues at the same time. The first person who waits for a third one still waits."""
    world = make_world(polls_above_seats=-10)  # Two polls for a pool of 12 seats.
    full = [world.pool(*(attempt(f"{team}{n}", queue_no=n) for n in (1, 2))) for team in ("a", "b")]
    third = world.pool(attempt("c1"))

    async def scene():
        waiting = await asleep(world, *(world.watch(pool_id, f"{team}{n}") for pool_id, team in zip(full, "ab") for n in (1, 2)))
        waiting += await asleep(world, world.watch(third, "c1"))
        world.queue._answer_all()
        assert [limited for _snapshot, limited in await asyncio.wait_for(asyncio.gather(*waiting), 5)] == [False] * 5

    asyncio.run(scene())


def test_a_change_wakes_every_poll_on_the_event_loop_it_sleeps_on(world):
    """An event of one loop must not be set from another one. A loop that is closed has nobody left to wake, and it
    keeps the change from nobody else."""
    pool_id = world.pool(attempt("a1"))
    woken = []

    class Changed:
        def set(self):
            woken.append(asyncio.get_running_loop())

    loops = [asyncio.new_event_loop() for _ in range(3)]
    try:
        for name, loop in enumerate(loops):
            poll = joinlive._Poll(pool_id, f"user {name}", ("a1", f"phone {name}"), loop)
            poll.changed = Changed()
            world.queue._polls[poll.key] = poll
        loops[0].close()
        published = world.queue.known(pool_id)
        world.queue.publish(dataclasses.replace(published, version=published.version + 1))
        for loop in loops[1:]:
            loop.run_until_complete(asyncio.sleep(0))
        assert woken == loops[1:]
    finally:
        for loop in loops:
            loop.close()


def test_no_change_is_lost_while_the_polls_come_and_go(world):
    """A thread publishes as fast as it can while the polls look, answer and come back. A change that fell between a
    look and the wait after it would leave its poll asleep for the whole wait."""
    pool_id = world.pool(attempt("a1"))
    changes = 150

    async def phone(name):
        version = 1
        while version <= changes:
            snapshot, limited = await world.queue.watch(pool_id, name, ("a1", name), lambda s: f"V.{s.version}",
                                                        f"V.{version}", 15)
            assert snapshot.version > version and not limited
            version = snapshot.version

    async def scene():
        writes = asyncio.to_thread(lambda: [world.finish(pool_id) for _ in range(changes)])
        await asyncio.wait_for(asyncio.gather(writes, *(phone(f"phone {n}") for n in range(4))), 10)

    asyncio.run(scene())


def test_a_waiting_poll_holds_no_thread_and_reads_no_database(world):
    people = [attempt(f"a{n}", queue_no=n) for n in range(90)]
    pool_id = world.pool(*people)
    transactions = []
    connect = world.queue.connect

    class Counting:
        lock = connect.lock

        def __call__(self, *arguments, **options):
            transactions.append(arguments)
            return connect(*arguments, **options)

    async def scene():
        world.queue.connect = Counting()
        threads = threading.active_count()
        tasks = await asleep(world, *(world.watch(pool_id, person.id) for person in people))
        assert len(world.queue._polls) == 90
        assert threading.active_count() == threads
        assert anyio.to_thread.current_default_thread_limiter().borrowed_tokens == 0
        world.queue.publish(dataclasses.replace(world.queue.known(pool_id), version=2, waiting=("a0",), attempts={}))
        await asyncio.wait_for(asyncio.gather(*tasks), 5)
        assert transactions == []

    asyncio.run(scene())


# --- writes in the order of the requests --------------------------------------------------------------------

def test_requests_write_in_the_order_they_came(world):
    """A burst writes in the order in which the event loop saw it, on four threads of its own. The shared threads
    stay free for every other route."""
    written, threads = [], set()

    async def burst():
        shared = anyio.to_thread.current_default_thread_limiter()

        async def one(place):
            def work(ticket):
                with world.connect(write=True, ticket=ticket) as db:
                    threads.add(threading.get_ident())
                    db.after_commit.append(lambda: written.append(place))
                    assert shared.borrowed_tokens == 0
                    return place * 2

            return await world.queue.run_in_order(work)

        return await asyncio.gather(*(one(place) for place in range(60)))

    # The limiter belongs to the event loop, so a second loop works like the first.
    for _ in range(2):
        written.clear()
        threads.clear()
        assert asyncio.run(burst()) == [place * 2 for place in range(60)]
        assert written == list(range(60))
        assert len(threads) <= 4


def test_work_that_fails_or_never_writes_lets_the_next_one_in(world):
    world.connect.lock.wait = 0.2

    def refuse(ticket):
        raise ValueError("refused before the write")

    def refuse_inside(ticket):
        with world.connect(write=True, ticket=ticket):
            raise ValueError("refused inside the write")

    def write(ticket):
        with world.connect(write=True, ticket=ticket):
            return "in"

    async def scene():
        for work in (refuse, refuse_inside):
            with pytest.raises(ValueError):
                await world.queue.run_in_order(work)
        # A request that is cancelled while it waits for a thread leaves the line as well.
        running = [asyncio.ensure_future(world.queue.run_in_order(lambda ticket: time.sleep(0.05))) for _ in range(4)]
        late = asyncio.ensure_future(world.queue.run_in_order(refuse))
        await turns()
        late.cancel()
        await asyncio.gather(*running)
        return await world.queue.run_in_order(write)

    assert asyncio.run(scene()) == "in"


# --- heartbeats ---------------------------------------------------------------------------------------------

def test_a_heartbeat_leaves_memory_only_after_the_commit(world):
    queue, clock, engine = world.queue, world.clock, world.engine
    first = clock.time()
    queue.heartbeat("a1", first)
    queue.heartbeat("a2", first)
    # The newest one counts, in whatever order two of them are noted.
    clock.advance(1)
    queue.heartbeat("a1", first + 1)
    queue.heartbeat("a1", first + 0.5)
    assert queue.moment().seen == {"a1": first + 1, "a2": first}

    # A failed write forgets nothing.
    def fail():
        raise sqlite3.OperationalError("disk I/O error")

    engine.during_flush = fail
    with pytest.raises(sqlite3.OperationalError):
        queue.tick()
    assert queue.moment().seen == {"a1": first + 1, "a2": first}

    # Everybody sees them until the write has committed, and a new one that comes in between stays.
    committed = []

    def another():
        assert queue.moment().seen == {"a1": first + 1, "a2": first}
        clock.advance(0.1)
        queue.heartbeat("a2", clock.time())

    engine.during_flush = another
    engine.after_flush = lambda: committed.append(queue.moment().seen)
    queue.tick()
    assert committed == [{"a1": first + 1, "a2": first + 1.1}]
    assert engine.flushes[-1] == ({"a1": first + 1, "a2": first}, SETTINGS.heartbeat)
    assert queue.moment().seen == {"a2": first + 1.1}

    engine.during_flush = lambda: None
    queue.tick()
    assert engine.flushes[-1][0] == {"a2": first + 1.1} and queue.moment().seen == {}
    # Without a heartbeat the clock writes nothing.
    written = len(engine.flushes)
    queue.tick()
    assert len(engine.flushes) == written


def test_a_heartbeat_that_comes_while_the_clock_waits_for_its_turn_is_written_with_the_others(world):
    """Another writer holds the lock for a while. What the clock writes afterwards is as new as its transaction."""
    connect, late = world.queue.connect, world.clock.time() + 5

    @contextmanager
    def after_a_while(write=False, ticket=None):
        if write:
            world.clock.advance(5)
            world.queue.heartbeat("a1", world.clock.time())
        with connect(write=write, ticket=ticket) as db:
            yield db

    world.queue.heartbeat("a1", world.clock.time())
    world.queue.connect = after_a_while
    world.queue.tick()
    assert world.engine.flushes == [({"a1": late}, SETTINGS.heartbeat)] and world.queue.moment().seen == {}


# --- the clock ----------------------------------------------------------------------------------------------

def test_the_clock_settles_the_due_pools_and_one_failure_stops_no_other(world, caplog):
    pools = [world.pool(attempt(f"a{n}")) for n in range(4)]
    versions = [world.queue.known(pool_id).version for pool_id in pools]
    world.engine.settled.clear()
    world.engine.due = pools
    world.engine.stale = {pools[0], pools[2]}

    def fail_in_the_second():
        if len(world.engine.settled) == 2:
            raise sqlite3.OperationalError("disk I/O error")

    world.engine.during_settle = fail_in_the_second
    world.queue.tick()
    assert [pool_id for pool_id, _moment in world.engine.settled] == pools
    # The first and the third one changed. The last one was looked at for nothing and keeps its version.
    assert [world.queue.known(pool_id).version for pool_id in pools] == [
        versions[0] + 1, versions[1], versions[2] + 1, versions[3]]
    assert f"The clock could not settle pool {pools[1]}" in caplog.text


def test_the_clock_and_the_beat_run_until_the_stop(make_world, monkeypatch):
    """The real thread and the real task, with short steps. An error in one step ends neither of them."""
    world = make_world(tick=0.002, beat=0.002)
    ticks = []

    def due(db, now):
        ticks.append(threading.current_thread().name)
        if len(ticks) == 1:
            raise sqlite3.OperationalError("disk I/O error")
        return []

    monkeypatch.setattr(seats, "due_pools", due, raising=False)

    async def scene():
        await world.queue.start()
        await asyncio.to_thread(wait_for, lambda: len(ticks) >= 3)
        assert world.queue._beat is not None
        await world.queue.stop()
        count = len(ticks)
        await asyncio.sleep(0.02)
        assert len(ticks) == count and world.queue._beat is None
        # A stop without a start, and a second start, are both fine: a test server does either.
        await world.queue.stop()
        await world.queue.start()
        await asyncio.to_thread(wait_for, lambda: len(ticks) >= count + 2)
        await world.queue.stop()

    asyncio.run(asyncio.wait_for(scene(), 20))
    assert set(ticks) == {joinlive.THREAD_NAME}
    assert joinlive.THREAD_NAME not in {thread.name for thread in threading.enumerate()}


def test_the_stop_waits_for_the_step_that_the_clock_is_in(make_world, monkeypatch):
    """Whoever stopped the server may take its storage away next. No step of the clock still writes there then."""
    world = make_world(tick=0.001)
    inside, go_on, steps = threading.Event(), threading.Event(), []

    def slow(db, now):
        inside.set()
        go_on.wait(10)
        steps.append("done")
        return []

    monkeypatch.setattr(seats, "due_pools", slow)

    async def scene():
        await world.queue.start()
        assert await asyncio.to_thread(inside.wait, 10)
        stopping = asyncio.ensure_future(world.queue.stop())
        try:
            await turns(50)
            assert not stopping.done()
        finally:
            go_on.set()
        await asyncio.wait_for(stopping, 10)
        assert steps == ["done"]

    asyncio.run(scene())


def test_a_step_of_the_beat_that_fails_does_not_end_it(make_world, monkeypatch, caplog):
    world = make_world(beat=0.001)
    beats = []
    beat = world.queue.beat

    def failing_once():
        beats.append(1)
        if len(beats) == 1:
            raise ValueError("one bad step")
        beat()

    monkeypatch.setattr(world.queue, "beat", failing_once)

    async def scene():
        await world.queue.start()
        await asyncio.to_thread(wait_for, lambda: len(beats) >= 3)
        await world.queue.stop()

    asyncio.run(asyncio.wait_for(scene(), 20))
    assert "A step of the beat failed" in caplog.text


def test_the_polls_can_go_before_the_stop_and_none_waits_after_them(make_world, monkeypatch):
    """uvicorn waits for the open requests before it lets the queue stop. The clock and the beat still run in between."""
    world = make_world(tick=0.001, beat=0.001)
    pool_id = world.pool(attempt("a1"))
    steps = []
    monkeypatch.setattr(world.queue, "tick", lambda: steps.append("tick"))
    monkeypatch.setattr(world.queue, "beat", lambda: steps.append("beat"))

    async def scene():
        await world.queue.start()
        try:
            [task] = await asleep(world, world.watch(pool_id, "a1"))
            world.queue.answer_polls()
            present = (world.queue.known(pool_id), False)
            assert await asyncio.wait_for(task, 5) == present
            # Its request was in the server already and came to the wait only now.
            assert await asyncio.wait_for(world.watch(pool_id, "a1"), 5) == present
            steps.clear()
            await asyncio.to_thread(wait_for, lambda: steps.count("tick") >= 3 and steps.count("beat") >= 3)
        finally:
            # Without this a failure here would leave a clock behind that runs through the tests after it.
            await world.queue.stop()

    asyncio.run(asyncio.wait_for(scene(), 30))


def test_stop_answers_every_waiting_poll(world):
    pools = [world.pool(attempt("a1")), world.pool(attempt("a2"))]

    async def scene():
        await world.queue.start()
        tasks = await asleep(world, world.watch(pools[0], "a1"), world.watch(pools[1], "a2"))
        await world.queue.stop()
        assert await asyncio.gather(*tasks) == [(world.queue.known(pool_id), False) for pool_id in pools]
        # A poll that comes while the server stops does not hold it up either.
        assert await asyncio.wait_for(world.watch(pools[0], "a1"), 5) == (world.queue.known(pools[0]), False)
        # The next start lets them wait again.
        await world.queue.start()
        [task] = await asleep(world, world.watch(pools[0], "a1"))
        await world.queue.stop()
        await task

    asyncio.run(asyncio.wait_for(scene(), 20))


# --- pauses -------------------------------------------------------------------------------------------------

def test_the_start_recovers_before_the_first_write(tmp_path, fake_clock, engine):
    """A restart is a pause: what the first writer finds was settled by a recovery that committed on its own."""
    path = tmp_path / "volleystat.sqlite3"
    first = World(path, fake_clock, engine)
    pool_id = first.pool(attempt("a1"))
    engine.open_pools = [pool_id]

    connect = connector(path)
    queue = JoinQueue(connect, SETTINGS, fake_clock)
    connect.recovery = queue
    assert queue.due() and queue.known(pool_id) is None
    with pytest.raises(ValueError), connect(write=True):
        raise ValueError("the caller refuses")
    assert len(engine.recoveries) == 1 and not queue.due()
    assert queue.known(pool_id).version == first.queue.known(pool_id).version + 1


def test_a_gap_of_the_beat_runs_recovery_before_the_next_write(world):
    pool_id = world.pool(attempt("a1"))
    world.engine.open_pools = [pool_id]
    queue = world.queue
    queue.beat()
    world.beat_for(30)
    # A beat that comes a little late is no pause.
    world.clock.advance(1.9)
    queue.beat()
    assert not queue.due()

    # The process stood still for a minute. The beat sees it ...
    asked = queue.arrive("a1", None)
    queue.heartbeat("a1", world.clock.time())
    world.clock.advance(60)
    queue.beat()
    assert queue.due()
    world.engine.settled.clear()
    with world.connect(write=True):
        # ... and the next writer finds everything recovered, settled and published.
        [recovery] = world.engine.recoveries
        assert [pool for pool, _moment in world.engine.settled] == [pool_id]
        assert queue.known(pool_id).version == 2
        # A decision that reached the server before the pause protects its hold in the recovery as well.
        assert recovery.arrivals == {"a1": (asked.wall,)} and recovery.now == world.clock.time()
        # The recovery counts everybody as seen now, so the heartbeats it found are answered.
        assert queue.moment().seen == {} and not queue.moment().silent
    queue.depart(asked.entry)

    # The clock recovers by itself when nobody writes, although no attempt is due.
    world.clock.advance(60)
    queue.beat()
    queue.tick()
    assert len(world.engine.recoveries) == 2 and not queue.due()

    # The same when a writer is faster than the beat. The beat then finds nothing new.
    world.clock.advance(60)
    assert queue.due()
    world.moment()
    queue.beat()
    assert len(world.engine.recoveries) == 3 and not queue.due()


@pytest.mark.parametrize("beats", [True, False], ids=["the beat sees it", "before the beat"])
def test_a_gap_during_recovery_runs_it_again(world, beats):
    """The process stops for a minute in the middle of a recovery. The times that recovery gave out are a minute
    old when it commits, so another one runs before anybody is judged."""
    world.queue.beat()
    world.clock.advance(60)

    def stop_once():
        world.engine.during_recovery = lambda: None
        world.clock.advance(60)
        if beats:
            world.queue.beat()

    world.engine.during_recovery = stop_once
    with world.connect(write=True):
        assert [moment.now for moment in world.engine.recoveries] == [world.clock.time() - 60, world.clock.time()]
        assert not world.queue.moment().silent
    assert not world.queue.due()


def test_a_long_recovery_of_a_running_server_ends(world):
    """A recovery on a slow disk takes longer than a pause, and the beat goes on next to it. It does not repeat."""
    world.queue.beat()
    world.clock.advance(60)
    world.engine.during_recovery = lambda: world.beat_for(5) if len(world.engine.recoveries) < 5 else None
    world.queue.beat()
    world.moment()
    assert len(world.engine.recoveries) == 1


def test_a_moment_is_silent_while_recovery_is_due(world):
    """The connector looked before the caller's block. What happens inside the block is seen by the moment."""
    queue = world.queue
    queue.beat()
    with world.connect(write=True):
        assert not queue.moment().silent
        world.clock.advance(60)
        assert queue.moment().silent
    # The next write recovers first.
    assert not world.moment().silent and len(world.engine.recoveries) == 1

    # The first request after a silence arrives inside a transaction of the clock.
    world.pool(attempt("a1"), attempt("a2", queue_no=2))
    world.beat_for(6.5)
    with world.connect(write=True):
        assert queue.moment().silent
        queue.arrive(None, None)
        assert queue.moment().silent
    assert not world.moment().silent and len(world.engine.recoveries) == 2


def test_a_queue_without_a_beat_never_sees_a_pause(world):
    """A server without the beat task, as most tests run it, would else recover at every write and never let a hold
    end. A recovery that runs there for another reason does not arm the check either."""
    queue = world.queue
    for _ in range(3):
        world.clock.advance(3600)
        assert not queue.due() and not world.moment().silent
    queue._wanted += 1
    world.moment()
    world.clock.advance(3600)
    assert not queue.due() and len(world.engine.recoveries) == 1


def test_a_clock_set_back_makes_recovery_due_and_no_arrival_late(world):
    queue, clock = world.queue, world.clock
    queue.beat()
    queue.heartbeat("a1", clock.time())
    queue.arrive("a1", None)
    clock.set_back(600)
    assert queue.due()
    with world.connect(write=True):
        pass
    assert len(world.engine.recoveries) == 1 and not queue.due()
    # The recovery itself saw no time after its own.
    [recovery] = world.engine.recoveries
    assert recovery.seen == {"a1": clock.time()} and recovery.arrivals == {"a1": (clock.time(),)}

    # The same when the beat finds the change, although only a moment passed.
    clock.set_back(600)
    clock.advance(0.25)
    queue.beat()
    assert queue.due()
    # A change of less than two seconds, as the time service of a computer makes it, is none.
    world.moment()
    clock.set_back(1.5)
    queue.beat()
    assert not queue.due()

    # The clock writes no heartbeat that lies ahead, and one of the old time hides no newer one.
    queue.heartbeat("a2", clock.time())
    clock.set_back(1)

    def another():
        clock.advance(0.1)
        queue.heartbeat("a2", clock.time())

    world.engine.during_flush = another
    queue.tick()
    assert world.engine.flushes[-1][0] == {"a2": clock.time() - 0.1}
    assert queue.moment().seen == {"a2": clock.time()}


# --- silence ------------------------------------------------------------------------------------------------

def test_three_quiet_seconds_answer_every_poll_and_three_more_start_a_silence(world):
    queue = world.queue
    first, second = world.pool(attempt("a1")), world.pool(attempt("a2"))

    async def scene():
        queue.beat()
        world.beat_for(2)
        queue.arrive(None, None)
        polls = await asleep(world, world.watch(first, "a1"), world.watch(second, "a2"))
        world.beat_for(2.75)
        await turns()
        assert not any(poll.done() for poll in polls)
        # Three seconds without any request: every phone gets an answer and would poll again at once.
        world.beat_for(0.25)
        assert await asyncio.wait_for(asyncio.gather(*polls), 5) == [(queue.known(first), False), (queue.known(second), False)]
        world.beat_for(2.75)
        assert not (await asyncio.to_thread(world.moment)).silent
        world.beat_for(0.25)
        assert (await asyncio.to_thread(world.moment)).silent
        # It lasts as long as nobody calls, and it asks for no recovery by itself.
        world.beat_for(60)
        assert (await asyncio.to_thread(world.moment)).silent and world.engine.recoveries == []
        # The first request ends it and makes the next write recover. The ones after it ask for nothing more.
        queue.arrive(None, None)
        assert queue.due()
        queue.arrive(None, None)
        world.engine.during_recovery = lambda: queue.arrive(None, None)
        assert not (await asyncio.to_thread(world.moment)).silent and len(world.engine.recoveries) == 1

    asyncio.run(scene())


def test_the_only_waiting_poll_is_answered_after_three_quiet_seconds_too(world):
    """Two people are open and one of them polls. That phone is the one that can show that the way to the server is
    not cut, so it gets the answer that lets it call again."""
    pool_id = world.pool(attempt("a1", state="OFFERED"), attempt("a2", queue_no=2))

    async def scene():
        world.queue.arrive(None, None)
        [poll] = await asleep(world, world.watch(pool_id, "a2"))
        world.beat_for(2.75)
        await turns()
        assert not poll.done()
        world.beat_for(0.25)
        assert await asyncio.wait_for(poll, 5) == (world.queue.known(pool_id), False)
        # The phone calls again, so nobody takes the quiet for a silence.
        world.queue.arrive(None, None)
        world.beat_for(5.75)
        assert not (await asyncio.to_thread(world.moment)).silent

    asyncio.run(scene())


def test_a_pause_ends_a_silence_as_well(world):
    """The process stood still during the silence. The recovery gives everybody the time back, and the beat then
    looks for a silence from the beginning: one more answer to every poll first."""
    world.pool(attempt("a1"), attempt("a2", queue_no=2))
    world.beat_for(6.5)
    assert world.moment().silent
    world.clock.advance(60)
    world.queue.beat()
    assert not world.moment().silent and len(world.engine.recoveries) == 1
    world.beat_for(3)
    assert not world.moment().silent
    world.beat_for(0.25)
    assert world.moment().silent


def test_a_request_ends_a_quiet_round(world):
    """The phones answer the quiet round, so there is no silence, however long the round before it was."""
    world.pool(attempt("a1"), attempt("a2", queue_no=2))
    for _ in range(3):
        world.beat_for(5.5)
        world.queue.arrive(None, None)
    assert not world.moment().silent and world.engine.recoveries == []
    # The end of the round counts, not only the time since the request: a new round needs new three seconds.
    world.beat_for(3)
    world.queue.arrive(None, None)
    world.beat_for(5.75)
    assert not world.moment().silent
    world.beat_for(0.25)
    assert world.moment().silent


def test_one_person_alone_starts_no_silence(world):
    """One phone that goes quiet can just be gone. The same person in two queues is still one person."""
    first = world.pool(attempt("a1", user_id="one"), attempt("a2", user_id="two", state="LEFT", closed_at=world.clock.time()))
    world.pool(attempt("a3", user_id="one"))
    world.beat_for(20)
    assert not world.moment().silent
    world.show(first, attempt("a1", user_id="one"), attempt("a4", user_id="two", queue_no=2))
    world.beat_for(6.25)
    assert world.moment().silent
