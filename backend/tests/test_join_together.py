"""The join engine under the live memory of the server: app/seats.py and app/joinlive.py on one database.

Each of them has tests of its own against a stand-in of the other (test_join_state_machine.py, test_join_live.py).
Here a request passes the arrival stamp, takes its place in the line of writers and is judged by the real engine on a
join thread, and the polls answer from what that write published. The clock is moved by hand, and a test takes the
steps of the clock and of the beat itself. The team and the people are made up.
"""
import asyncio
import dataclasses
import sqlite3
from contextlib import closing

import pytest

from app import accounts, links, seats
from app.db import connector, new_id
from app.joinlive import ArrivalStamp, JoinQueue
from app.jointypes import AttemptView, JoinSettings
from tests.helpers import join_rows, seed_link, seed_member, session_for, user_id_of
from tests.test_join_live import asleep, empty_body, request, turns


class Club:
    """A team whose six starter seats are taken and whose two substitute seats are free, and a server without routes.

    claim() and answer() do in one write transaction what the route of the request does. People are named by their
    username, which is also the token of their only phone.
    """

    def __init__(self, storage, clock):
        self.storage, self.clock, self.start = storage, clock, clock.time()
        session_for(storage, "kaptan")
        self.team_id, self.pool_id = new_id(), new_id()
        path = storage / "volleystat.sqlite3"
        with closing(sqlite3.connect(path)) as db, db:
            db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,'Kuzey Spor','KZY',?)",
                       (self.team_id, accounts.iso(accounts.now())))
            db.execute("INSERT INTO seat_pools(id, kind, team_id, starter_seats, substitute_seats, created_at)"
                       " VALUES(?,'TEAM',?,6,2,?)", (self.pool_id, self.team_id, accounts.iso(accounts.now())))
        seed_member(storage, self.team_id, "kaptan", role="CAPTAIN")
        for number in range(1, 6):
            seed_member(storage, self.team_id, f"as{number}")
        seed_link(storage, self.pool_id)
        self.connect = connector(path)
        self.queue = JoinQueue(self.connect, JoinSettings(), clock)
        self.connect.recovery = self.queue
        with self.connect(write=True):
            pass  # The start of a server recovers once.
        self.attempts: dict[str, str] = {}

    # what the routes do

    async def claim(self, who):
        session_for(self.storage, who)
        user_id, arrival = user_id_of(self.storage, who), self.queue.arrive(None, None)

        def work(ticket):
            with self.connect(write=True, ticket=ticket) as db:
                moment = self.queue.moment()
                seats.settle(db, self.pool_id, moment)
                pool = db.execute("SELECT * FROM seat_pools WHERE id=?", (self.pool_id,)).fetchone()
                outcome = seats.claim(db, pool, links.newest_of_pool(db, self.pool_id), user_id, self.session(who),
                                      min(arrival.wall, moment.now), moment)
                self.queue.finish(db, self.pool_id, moment, outcome.changed)
            return outcome

        outcome = await self.queue.run_in_order(work)
        self.attempts[who] = outcome.attempt_id
        return outcome.status

    async def answer(self, who, decision=None, body=empty_body):
        """The ack of an offer, or a decision. It is stamped when its headers are here and judged after its body."""
        outcomes = []

        async def route(scope, receive, send):
            await receive()
            state = scope["state"]

            def work(ticket):
                with self.connect(write=True, ticket=ticket) as db:
                    moment = self.queue.moment(own=state["entry"])
                    attempt, arrival = seats.find_attempt(db, self.attempts[who]), min(state["arrival"], moment.now)
                    if decision is None:
                        outcome = seats.acknowledge(db, attempt, arrival, moment)
                    else:
                        outcome = seats.decide(db, attempt, decision, self.session(who), arrival, moment)
                    self.queue.finish(db, attempt["pool_id"], moment, outcome.changed)
                return outcome

            outcomes.append(await self.queue.run_in_order(work))

        path = f"/v1/join-attempts/{self.attempts[who]}/{'ack' if decision is None else 'decision'}"
        await ArrivalStamp(route, self.queue)(request("POST", path, token=who), body, None)
        return outcomes[0].status

    async def poll(self, who):
        """The next poll of a phone that shows the present view. Returns the view it wakes up with."""
        attempt_id, view = self.attempts[who], self.view_of(who)
        snapshot, attempt = self.queue.attempt(attempt_id)
        if attempt.state == "WAITING":
            self.queue.heartbeat(attempt_id, self.clock.time())
        snapshot, limited = await self.queue.watch(self.pool_id, attempt.user_id, (attempt_id, self.session(who)), view,
                                                   view(snapshot), 15.0)
        assert not limited
        return view(snapshot)

    async def captains_poll(self):
        def view(snapshot):
            return snapshot.holders["SUBSTITUTE"], snapshot.new_joins, snapshot.link.reason

        known = self.queue.pool_of_team(self.team_id)
        assert known.captain_id == user_id_of(self.storage, "kaptan")
        snapshot, _limited = await self.queue.watch(known.pool_id, known.captain_id, (f"live:{self.team_id}", "kaptan"),
                                                    view, view(known), 15.0)
        return view(snapshot)

    async def tick(self):
        """A step of the clock on a thread of its own, as in a running server."""
        await asyncio.to_thread(self.queue.tick)
        await turns()

    # what a test looks at

    @staticmethod
    def session(who):
        return accounts.digest(who)[:16]

    def view_of(self, who):
        """The place in the queue, or the state with its reason, its seat and its deadline in seconds of the test."""
        def view(snapshot):
            own = snapshot.attempts[self.attempts[who]]
            if own.state == "WAITING":
                return f"WAITING behind {snapshot.waiting.index(own.id)}"
            deadline = {"OFFERED": own.offer_deadline, "HOLDING": own.expires_at}.get(own.state)
            return " ".join(filter(None, (own.state, own.reason, own.seat,
                                          None if deadline is None else f"until {deadline - self.start:g}")))
        return view

    def views(self):
        """What every person sees. The published pool must be the one in the database."""
        snapshot = self.queue.known(self.pool_id)
        stored = {row["id"]: AttemptView(**{field.name: row[field.name] for field in dataclasses.fields(AttemptView)})
                  for row in join_rows(self.storage, self.pool_id)}
        assert snapshot.attempts == stored
        with self.connect() as db:
            assert snapshot == seats.snapshot(db, self.pool_id, self.clock.time())
        return {who: self.view_of(who)(snapshot) for who in self.attempts}

    @property
    def version(self):
        return self.queue.known(self.pool_id).version


@pytest.fixture
def club(storage, fake_clock):
    return Club(storage, fake_clock)


def test_a_queue_moves_from_the_first_claim_to_the_last_seat(club):
    """Two seats and four people. One accepts in the last moment, one never answers, and the head of the queue gets
    that seat. The last seat ends the queue."""
    async def scene():
        assert [await club.claim(who) for who in ("ada", "berk", "can", "deniz")] == [201] * 4
        assert club.views() == {"ada": "HOLDING SUBSTITUTE until 10", "berk": "HOLDING SUBSTITUTE until 10",
                                "can": "WAITING behind 0", "deniz": "WAITING behind 1"}
        assert club.version == 4 and club.queue.pool_of_team(club.team_id) is club.queue.known(club.pool_id)

        club.clock.advance(5)
        can, deniz, captain = await asleep(club, club.poll("can"), club.poll("deniz"), club.captains_poll())
        # The headers of Ada's ACCEPT come 0.1 s before the end of the grace. The body comes later than that.
        club.clock.advance(6.9)
        body = asyncio.Event()

        async def slow_body():
            await body.wait()
            return await empty_body()

        [accept] = await asleep(club, club.answer("ada", "ACCEPT", slow_body))
        club.clock.advance(0.6)
        await club.tick()
        # The clock closes the hold that nobody answered and not the one whose answer is on its way.
        assert await can == "OFFERED SUBSTITUTE until 20.5" and await deniz == "WAITING behind 0"
        assert club.views() == {"ada": "HOLDING SUBSTITUTE until 10", "berk": "EXPIRED NO_DECISION SUBSTITUTE",
                                "can": "OFFERED SUBSTITUTE until 20.5", "deniz": "WAITING behind 0"}
        assert club.version == 5 and not captain.done()
        # The same step wrote the heartbeats of the two polls.
        assert club.queue.moment().seen == {}
        assert join_rows(club.storage, club.pool_id)[3]["seen_at"] == club.start + 5

        can, deniz = await asleep(club, club.poll("can"), club.poll("deniz"))
        body.set()
        assert await accept == 200
        # The captain sees the new member. For the two who wait nothing changed.
        assert await captain == (1, 6, None)
        await turns()
        assert club.views()["ada"] == "JOINED SUBSTITUTE" and not can.done() and not deniz.done()

        club.clock.advance(1)
        assert await club.answer("can") == 200
        assert await can == "HOLDING SUBSTITUTE until 23.5"
        assert not deniz.done()
        [captain] = await asleep(club, club.captains_poll())
        assert await club.answer("can", "ACCEPT") == 200
        # The team is full: the link closes, and the last person learns it.
        assert await deniz == "CLOSED FULL" and await captain == (2, 7, "FULL")
        assert club.views() == {"ada": "JOINED SUBSTITUTE", "berk": "EXPIRED NO_DECISION SUBSTITUTE",
                                "can": "JOINED SUBSTITUTE", "deniz": "CLOSED FULL"}
        version = club.version
        club.clock.advance(60)
        await club.tick()
        # Nothing is left for the clock to do, and nobody polls any more.
        assert club.version == version == 8 and club.queue._polls == {}

    asyncio.run(asyncio.wait_for(scene(), 20))


def test_a_stop_of_the_server_costs_nobody_the_place(club):
    """The process stands still for a minute with a hold, an offer and a waiting person in the queue. The first request
    after it finds the recovery done, and the times of everybody run again."""
    async def scene():
        for who in ("ada", "berk", "can", "deniz"):
            await club.claim(who)
        club.queue.beat()
        club.clock.advance(1)
        assert await club.answer("berk", "REJECT") == 200
        club.queue.beat()
        assert club.views()["can"] == "OFFERED SUBSTITUTE until 9"
        can, deniz = await asleep(club, club.poll("can"), club.poll("deniz"))
        version = club.version

        club.clock.advance(60)
        assert await club.claim("ece") == 201
        assert await can == "OFFERED SUBSTITUTE until 71"
        # The countdown on Ada's phone went on, so the hold gets the two seconds of the grace and no new ten.
        assert club.views() == {"ada": "HOLDING SUBSTITUTE until 10", "berk": "REJECTED SUBSTITUTE",
                                "can": "OFFERED SUBSTITUTE until 71", "deniz": "WAITING behind 0",
                                "ece": "WAITING behind 1"}
        # The recovery published once and the claim once.
        assert club.version == version + 2 and not deniz.done()
        club.queue.beat()
        club.clock.advance(1.9)
        assert await club.answer("ada", "ACCEPT") == 200

        # The other phones still call, but no ack comes: the offer ends, and the seat goes on to the next person.
        for _ in range(9):
            club.queue.beat()
            club.clock.advance(1)
            club.queue.arrive(None, None)
        await club.tick()
        assert await deniz == "OFFERED SUBSTITUTE until 79.9"
        assert club.views() == {"ada": "JOINED SUBSTITUTE", "berk": "REJECTED SUBSTITUTE", "can": "SKIPPED SUBSTITUTE",
                                "deniz": "OFFERED SUBSTITUTE until 79.9", "ece": "WAITING behind 0"}

    asyncio.run(asyncio.wait_for(scene(), 20))


def test_a_tap_in_time_wins_over_a_later_request_of_the_same_phone(club):
    """Ada taps in the last moment, and the body of that request is slow. The phone's report that the countdown ended
    overtakes it. That report must not take the seat away from the tap and hand it to the next person."""
    async def scene():
        for who in ("ada", "berk", "can"):
            await club.claim(who)
        club.clock.advance(9.9)
        body = asyncio.Event()

        async def slow_body():
            await body.wait()
            return await empty_body()

        [accept] = await asleep(club, club.answer("ada", "ACCEPT", slow_body))
        club.clock.advance(0.2)
        assert await club.answer("ada", "TIMEOUT") == 200
        await club.tick()
        assert club.views() == {"ada": "HOLDING SUBSTITUTE until 10", "berk": "HOLDING SUBSTITUTE until 10",
                                "can": "WAITING behind 0"}
        body.set()
        assert await accept == 200 and club.views()["ada"] == "JOINED SUBSTITUTE"

    asyncio.run(asyncio.wait_for(scene(), 20))


def test_a_person_alone_is_no_silence_when_somebody_else_just_left(club):
    """The pool still shows how the other one's attempt ended. That person's phone has nothing to call for any more, so
    its quiet says nothing about the way to the server."""
    def silent_after(seconds):
        for _ in range(round(seconds / 0.25)):
            club.clock.advance(0.25)
            club.queue.beat()
        with club.connect(write=True):
            return club.queue.moment().silent

    async def scene():
        await club.claim("ada")
        await club.claim("berk")
        assert await club.answer("berk", "REJECT") == 200
        assert club.views() == {"ada": "HOLDING SUBSTITUTE until 10", "berk": "REJECTED SUBSTITUTE"}
        assert not await asyncio.to_thread(silent_after, 9)
        # With two open people the same quiet is a silence.
        assert await club.claim("berk") == 201
        assert await asyncio.to_thread(silent_after, 6.25)

    asyncio.run(asyncio.wait_for(scene(), 20))


def an_offer_to_can(club):
    """Two seats and four people. Ada joined and Berk said no, so Can has the offer and Deniz waits behind it."""
    async def scene():
        for who in ("ada", "berk", "can", "deniz"):
            await club.claim(who)
        assert await club.answer("ada", "ACCEPT") == 200 and await club.answer("berk", "REJECT") == 200

    asyncio.run(asyncio.wait_for(scene(), 20))
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 8"


def a_silence(club):
    """Nobody calls for 6.25 seconds. Then Deniz's phone does."""
    for _ in range(25):
        club.clock.advance(0.25)
        club.queue.beat()
    assert club.queue.moment().silent
    club.queue.arrive(None, None)


def test_an_offer_to_a_phone_that_is_gone_ends_although_only_one_slow_phone_calls(club):
    """Can has the offer and a dead phone. Deniz waits behind it on a slow line: each request comes five seconds after
    the answer of a quiet round, which is after the silence began. A silence gives the offer new time once, and Deniz
    gets the seat."""
    an_offer_to_can(club)
    for step in range(1, 20 * 4 + 1):
        club.clock.advance(0.25)
        if step % 32 == 0:
            club.queue.arrive(None, None)
            club.queue.heartbeat(club.attempts["deniz"], club.clock.time())
        club.queue.beat()
        club.queue.tick()
        if step == 34:
            # The first silence gave the offer its ten seconds.
            assert club.views()["can"] == "OFFERED SUBSTITUTE until 18"
    assert club.views()["can"] == "SKIPPED SUBSTITUTE" and club.views()["deniz"].startswith("OFFERED SUBSTITUTE")


def test_a_pause_gives_an_offer_its_time_again_after_a_silence_did_and_a_second_silence_does_not(club):
    an_offer_to_can(club)
    a_silence(club)
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 16.25"
    club.clock.advance(60)
    club.queue.beat()
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 76.25"
    # The pause was the server's. The way to Can's phone was cut a second time, and that gives nothing more.
    a_silence(club)
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 76.25"


def test_a_pause_that_a_request_notices_before_the_beat_is_a_pause_and_no_second_silence(club):
    """The process stands still in the middle of a silence. The request that ends both is faster than the beat, so the
    server learns of the pause only from the distance to its last beat."""
    an_offer_to_can(club)
    a_silence(club)
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 16.25"
    for _ in range(25):
        club.clock.advance(0.25)
        club.queue.beat()
    assert club.queue.moment().silent
    club.clock.advance(60)
    club.queue.arrive(None, None)
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 82.5"


def test_the_next_person_gets_new_time_from_a_silence_although_the_one_before_had_it(club):
    """The rule counts for each offer: Deniz's offer is another one than Can's."""
    an_offer_to_can(club)
    a_silence(club)
    club.queue.tick()
    for _ in range(11):
        club.clock.advance(1)
        club.queue.beat()
        club.queue.arrive(None, None)
        club.queue.tick()
    assert club.views()["can"] == "SKIPPED SUBSTITUTE" and club.views()["deniz"] == "OFFERED SUBSTITUTE until 24.25"
    asyncio.run(club.claim("ece"))
    a_silence(club)
    club.queue.tick()
    assert club.views()["deniz"] == "OFFERED SUBSTITUTE until 33.5"


@pytest.mark.parametrize("silences", [1, 2])
def test_a_recovery_that_failed_is_done_again_as_what_it_was(club, monkeypatch, silences):
    """The database refuses the first recovery after a silence. The first silence still gives the offer its ten seconds,
    and the second one still gives nothing more."""
    an_offer_to_can(club)
    a_silence(club)
    if silences == 2:
        club.queue.tick()
        a_silence(club)
    original = seats.recover

    def refused(*_arguments):
        monkeypatch.setattr(seats, "recover", original)
        raise sqlite3.OperationalError("disk I/O error")

    monkeypatch.setattr(seats, "recover", refused)
    with pytest.raises(sqlite3.OperationalError):
        club.queue.tick()
    club.queue.tick()
    assert club.views()["can"] == "OFFERED SUBSTITUTE until 16.25" and not club.queue.due()
