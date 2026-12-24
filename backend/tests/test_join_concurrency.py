"""A hundred people at one link, on a running server (docs/API_V1.md, section 10).

The message with the link goes to a group, and everybody taps it in the same second. These tests send that second to a
real server over a hundred sockets and look at what it stored: ten people decide, ninety wait in the order in which
they reached the server, and no poll costs anything while it waits. The other scenes need real time as well: a
countdown that runs out, a decision whose body is late, another program that holds the database.

The scenes that last as long as a countdown begin together and run while the other tests do (`countdowns`), so the
module waits for one countdown and not for five. The teams and the people are made up.
"""
import asyncio
import os
import statistics
import threading
import time
from collections import Counter
from dataclasses import dataclass

import pytest

from app.jointypes import JoinSettings
from app.seats import OPEN
from tests.join_server import (
    Answer, Club, Phone, Server, everybody_goes, fsync_median, joiners, link_end, lock_from_outside, message, seat_counts,
    second_phone, seed_match, seed_team, sleep_until, start, stored, window,
)

# How long the last of a hundred claims may take on a disk that stores a write for good in 3 ms. Every claim is one
# such write, and a slower disk makes all of them slower: measured with a disk that was slowed down on purpose.
LAST_CLAIM = 3.0
QUICK_DISK = 0.003
WRITES_OF_A_BURST = 700
# A quiet server answers in a few milliseconds.
HEALTHY = 0.1


class Stage:
    """An event loop on a thread of its own. The phones go on polling there while a test looks at what they got."""

    def __init__(self):
        self.loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self.loop.run_forever, name="phones", daemon=True)

    def begin(self, scene):
        return asyncio.run_coroutine_threadsafe(scene, self.loop)

    def run(self, scene, within=60.0):
        running = self.begin(scene)
        try:
            return running.result(within)
        except TimeoutError:
            running.cancel()
            raise

    def __enter__(self):
        self._thread.start()
        return self

    def __exit__(self, *_error):
        async def clear():
            others = asyncio.all_tasks() - {asyncio.current_task()}
            for task in others:
                task.cancel()
            await asyncio.gather(*others, return_exceptions=True)

        self.run(clear())
        self.loop.call_soon_threadsafe(self.loop.stop)
        self._thread.join()
        self.loop.close()


@pytest.fixture(scope="module")
def stage():
    with Stage() as stage:
        yield stage


# --- the burst ------------------------------------------------------------------------------------------------

@dataclass
class Burst:
    """A hundred claims in a pool at the same moment, and what came of them."""
    club: Club
    phones: list[Phone]
    answers: list[Answer]
    began: float
    # How long the test needed to hand all claims to the system.
    writing: float
    # The attempts as the server stored them, in the order of the queue, and who has or gets the seats.
    rows: list[dict]
    seats: dict
    poll_answers: int
    inside: dict

    @property
    def times(self) -> list[float]:
        return sorted(answer.at - self.began for answer in self.answers)

    @property
    def last(self) -> float:
        return self.times[-1]

    @property
    def arrived_before_an_answer(self) -> int:
        first = min(answer.at for answer in self.answers)
        return sum(row["arrived_at"] < first for row in self.rows)

    @property
    def at_once(self) -> bool:
        """Whether it was a burst at all. A test process that was held up sends its claims one by one."""
        return self.writing <= 0.05 and self.arrived_before_an_answer >= 0.9 * len(self.answers)

    def __str__(self) -> str:
        times = self.times
        return (f"{len(times)} claims, written in {self.writing * 1000:.1f} ms, {self.arrived_before_an_answer} arrived before"
                f" the first answer, half answered after {statistics.median(times) * 1000:.0f} ms, 95 of 100 after"
                f" {times[int(len(times) * 0.95) - 1] * 1000:.0f} ms, the last after {self.last * 1000:.0f} ms,"
                f" {self.poll_answers} poll answers, {self.inside['readsByPolls']} database reads by polls")


async def burst(server: Server, *clubs: Club) -> list[Burst]:
    """Everybody of the clubs claims at the same moment, the clubs in turns, and polls as soon as the claim is answered."""
    crowds = [[Phone(server.port, person.token) for person in club.people] for club in clubs]
    # Everything that takes time is done before the first byte leaves.
    letters = [(phone, phone.claim_bytes(club.link))
               for row in zip(*crowds, strict=True) for club, phone in zip(clubs, row, strict=True)]
    await asyncio.gather(*(phone.asks.open() for phone, _letter in letters))
    began = time.time()
    for phone, letter in letters:
        phone.asks.send(letter)
    writing = time.time() - began
    answers = await asyncio.gather(*(asyncio.gather(*(phone.claimed() for phone in phones)) for phones in crowds))
    # Every phone polls now and gets no answer, unless something woke it that does not concern it.
    inside = await window(server)
    async with asyncio.timeout(10):
        while any(inside["waitingPolls"].get(club.pool_id, 0) < len(club.people) for club in clubs):
            await asyncio.sleep(0.02)
            inside = await window(server)
    return [Burst(club, phones, claims, began, writing, stored(server.storage, club.pool_id),
                  seat_counts(server.storage, club.pool_id), sum(len(phone.answers) for phone in phones), inside)
            for club, phones, claims in zip(clubs, crowds, answers, strict=True)]


def last_claim_bound(disk: float) -> float:
    return LAST_CLAIM if disk <= QUICK_DISK else LAST_CLAIM + WRITES_OF_A_BURST * disk


def machine(disk: float) -> str:
    return f"{os.cpu_count()} CPUs, the disk stores a write in {disk * 1000:.2f} ms (median of 50)"


@dataclass
class Evening:
    server: Server
    # Every burst that ran. The last one counts for the time, and all of them for everything else.
    bursts: list[Burst]
    disk: float


@pytest.fixture(scope="module")
def evening(stage, countdowns, tmp_path_factory):
    """A team with five free starter seats and five substitute seats, and a hundred people who claim at once.

    A burst that was none, or that took too long, is sent once more in another team: both depend on what else this
    computer does. The order, the seats and the states are checked in both and get no second try. `countdowns` stands
    here so that its scenes begin before the burst and use the time.
    """
    storage = tmp_path_factory.mktemp("evening")
    clubs = [seed_team(storage, 100, starters=1, substitute_seats=5) for _ in range(2)]
    disk = fsync_median(storage)
    with start(storage, join=JoinSettings()) as server:
        bursts = stage.run(burst(server, clubs[0]))
        if not bursts[0].at_once or bursts[0].last > last_claim_bound(disk):
            stage.run(everybody_goes(bursts[0].phones))
            bursts += stage.run(burst(server, clubs[1]))
        yield Evening(server, bursts, disk)
        stage.run(everybody_goes(bursts[-1].phones))
        assert "Traceback" not in server.said() and "ERROR" not in server.said(), server.said()


def check_the_order(run: Burst, starters: int, substitutes: int) -> None:
    """The free seats went to the first people who reached the server, the starter seats first, and the others wait in
    the order of their arrival."""
    rows, holding = run.rows, starters + substitutes
    assert [row["queue_no"] for row in rows] == list(range(1, len(run.phones) + 1))
    arrivals = [row["arrived_at"] for row in rows]
    # Not one pair of a hundred people stands the wrong way round.
    assert arrivals == sorted(arrivals)
    assert [(row["state"], row["seat"]) for row in rows] == [
        *[("HOLDING", "STARTER")] * starters, *[("HOLDING", "SUBSTITUTE")] * substitutes,
        *[("WAITING", None)] * (len(rows) - holding)]
    # Each phone learned the same from the answer to its own claim, also how many wait before it.
    learned = {answer.body["id"]: (answer.status, answer.body["state"], answer.body["seat"],
                                   answer.body["queue"] and answer.body["queue"]["ahead"]) for answer in run.answers}
    assert learned == {row["id"]: (201, row["state"], row["seat"], None if place < holding else place - holding)
                       for place, row in enumerate(rows)}


def test_a_hundred_claims_at_once_fill_the_seats_and_the_queue_in_the_order_of_their_arrival(evening):
    for run in evening.bursts:
        check_the_order(run, starters=5, substitutes=5)


def test_no_seat_is_given_twice_in_a_burst(evening):
    for run in evening.bursts:
        assert run.seats == {"STARTER": {"seats": 6, "holders": 1, "deciding": 5},
                             "SUBSTITUTE": {"seats": 5, "holders": 0, "deciding": 5}}


def test_every_claim_of_a_burst_is_answered_in_time(evening, capsys):
    bound = last_claim_bound(evening.disk)
    with capsys.disabled():
        print(f"\n{machine(evening.disk)}; the last claim may take {bound:.1f} s")
        for run in evening.bursts:
            print(run)
    assert evening.bursts[-1].at_once, f"this computer sent no burst in two tries: {evening.bursts[-1]}"
    assert evening.bursts[-1].last <= bound


def test_the_polls_of_a_burst_wait_quietly(evening):
    for run in evening.bursts:
        # Whoever claims behind a person changes nothing on that person's screen, so hardly any poll has an answer yet.
        assert run.poll_answers < 400
        # The published pool answers them, and everybody who waits stands in it.
        assert run.inside["readsByPolls"] == 0
        assert run.inside["published"][run.club.pool_id] == [row["id"] for row in run.rows if row["state"] == "WAITING"]


def test_health_answers_at_once_while_ninety_people_wait(evening, stage, capsys):
    async def median() -> float:
        phone, times = Phone(evening.server.port, None), []
        for _ in range(20):
            answer = await phone.ask("GET", "/v1/health")
            assert answer.status == 200
            times.append(answer.at - answer.sent_at)
        await phone.close()
        return statistics.median(times)

    medians = [stage.run(median())]
    if medians[0] >= HEALTHY:
        medians.append(stage.run(median()))
    with capsys.disabled():
        print("\nhealth while 90 people wait: median", ", then ".join(f"{seconds * 1000:.1f} ms" for seconds in medians))
    assert medians[-1] < HEALTHY


def test_a_seat_that_somebody_gives_back_reaches_the_first_in_the_queue_at_once(evening, stage):
    run, storage = evening.bursts[-1], evening.server.storage
    phones = {phone.id: phone for phone in run.phones}
    holding, waiting = ([phones[row["id"]] for row in run.rows if row["state"] == state] for state in ("HOLDING", "WAITING"))

    async def scene():
        starter, *others = holding
        accepted = await asyncio.gather(*(phone.decide("ACCEPT") for phone in others))
        assert [answer.state for answer in accepted] == ["JOINED"] * 9
        given_back = await starter.decide("REJECT")
        assert given_back.state == "REJECTED"
        offered = await waiting[0].until("OFFERED", within=5)
        assert offered.at - given_back.at <= 0.5
        assert offered.body["seat"] == "STARTER"
        held = await waiting[0].acknowledge()
        assert held.state == "HOLDING" and held.body["decision"]["remainingMs"] > 9_900
        # One seat, one person.
        assert [row["state"] for row in stored(storage, run.club.pool_id)[11:]] == ["WAITING"] * 89

    stage.run(scene())
    assert seat_counts(storage, run.club.pool_id) == {
        "STARTER": {"seats": 6, "holders": 5, "deciding": 1}, "SUBSTITUTE": {"seats": 5, "holders": 5, "deciding": 0}}


def test_the_last_seat_ends_the_link_and_the_queue(evening, stage):
    run, storage = evening.bursts[-1], evening.server.storage

    async def scene():
        deciding = [phone for phone in run.phones if phone.shown["state"] == "HOLDING"]
        accepted = await asyncio.gather(*(phone.decide("ACCEPT") for phone in deciding))
        assert {answer.state for answer in accepted} == {"JOINED"}
        waiting = [phone for phone in run.phones if phone.shown["state"] not in ("JOINED", "REJECTED")]
        ended = await asyncio.gather(*(phone.until("CLOSED", within=5) for phone in waiting))
        assert len(ended) >= 89 and {answer.body["reason"] for answer in ended} == {"FULL"}
        late = Phone(evening.server.port, run.club.holders[0].token)
        refused = await late.claim(run.club.link)
        await late.close()
        assert (refused.status, refused.error, refused.details["reason"]) == (410, "LINK_CLOSED", "FULL")

    stage.run(scene())
    assert seat_counts(storage, run.club.pool_id) == {
        "STARTER": {"seats": 6, "holders": 6, "deciding": 0}, "SUBSTITUTE": {"seats": 5, "holders": 5, "deciding": 0}}
    assert link_end(storage, run.club.pool_id) == "FULL"
    assert not any(row["state"] == "WAITING" for row in stored(storage, run.club.pool_id))


# --- small crowds, on the servers of the countdowns -------------------------------------------------------------

def test_a_person_who_taps_twice_and_on_two_phones_has_one_attempt(countdowns, stage):
    server, club = countdowns.server, countdowns.taps

    async def scene():
        phones = [[Phone(server.port, token) for token in (person.token, person.token, second_phone(server.storage, person))]
                  for person in club.people]
        await asyncio.gather(*(phone.asks.open() for three in phones for phone in three))
        answers = await asyncio.gather(*(asyncio.gather(*(phone.claim(club.link) for phone in three)) for three in phones))
        for three in answers:
            assert sorted(answer.status for answer in three) == [200, 200, 201]
            assert len({answer.body["id"] for answer in three}) == 1
        await everybody_goes([phone for three in phones for phone in three])

    stage.run(scene())
    rows = stored(server.storage, club.pool_id)
    assert Counter(row["user_id"] for row in rows) == {person.id: 1 for person in club.people}
    assert [(row["state"], row["other_session"]) for row in rows] == [("HOLDING", 1)] * 10


def test_a_changed_number_of_seats_moves_the_queue(countdowns, stage):
    server, club = countdowns.server, countdowns.seats

    def rows():
        return stored(server.storage, club.pool_id)

    async def scene():
        holder, *waiting = await joiners(server, club, 4)
        before = rows()[0]
        assert (before["state"], before["seat"]) == ("HOLDING", "SUBSTITUTE")
        captain, starter = (Phone(server.port, person.token) for person in club.holders[:2])

        # A starter leaves. The first in the queue gets that seat, and the open decision about a substitute seat goes on.
        left = await starter.ask("DELETE", f"/v1/teams/{club.team_id}/members/{club.holders[1].id}")
        assert left.status == 204
        offered = await waiting[0].until("OFFERED", within=5)
        assert offered.at - left.at <= 0.5 and offered.body["seat"] == "STARTER"
        hold, first, *_others = rows()
        assert hold == before
        # The leave itself offered the seat, not the clock some time after it.
        assert first["offered_at"] <= left.at

        # Two more substitute seats: the next two people get them in one step.
        seats = f"/v1/teams/{club.team_id}/seats"
        raised = await captain.ask("PUT", seats, {"substituteSeats": 4})
        assert raised.status == 200
        both = await asyncio.gather(*(phone.until("OFFERED", within=5) for phone in waiting[1:]))
        assert [answer.body["seat"] for answer in both] == ["SUBSTITUTE"] * 2
        assert max(answer.at for answer in both) - raised.at <= 0.5
        assert rows()[2]["offered_at"] == rows()[3]["offered_at"] <= raised.at

        # Nobody loses a seat they decide on.
        present = rows()
        lowered = await captain.ask("PUT", seats, {"substituteSeats": 3})
        assert (lowered.status, lowered.error) == (409, "SEATS_IN_USE")
        assert lowered.details == {"seat": "SUBSTITUTE", "holders": 1, "deciding": 3, "seats": 3}
        assert rows() == present
        await everybody_goes([holder, *waiting, captain, starter])

    stage.run(scene())


# --- the scenes that take a whole countdown ---------------------------------------------------------------------

async def nobody_answers(server: Server, club: Club) -> list[dict]:
    """The person with the seat does nothing, and the phone reports nothing."""
    _holder, following = await joiners(server, club, 2)
    await following.until("OFFERED", within=20)
    return stored(server.storage, club.pool_id)


async def a_phone_reports_its_zero(server: Server, club: Club) -> tuple[Answer, list[dict]]:
    """The countdown of the phone ran a little fast: its report comes before the ten seconds of the server are over."""
    holder, following = await joiners(server, club, 2)
    await sleep_until(stored(server.storage, club.pool_id)[0]["expires_at"] - 0.3)
    told = await holder.decide("TIMEOUT")
    await following.until("OFFERED", within=5)
    return told, stored(server.storage, club.pool_id)


async def a_body_comes_late(server: Server, club: Club) -> tuple[Answer, list[dict]]:
    """The headers of an ACCEPT arrive just before the last moment, and the body half a second after it. In between the
    clock of the server looks at the attempt at least once: it does so four times a second."""
    holder, _following = await joiners(server, club, 2)
    grace_until = stored(server.storage, club.pool_id)[0]["grace_until"]
    headers, body = message("POST", f"{holder.url}/decision", holder.token, {"decision": "ACCEPT"})
    await sleep_until(grace_until - 0.4)
    await holder.asks.open()
    await sleep_until(grace_until - 0.2)
    holder.asks.send(headers)
    await sleep_until(grace_until + 0.5)
    holder.asks.send(body)
    return await holder.asks.answer(), stored(server.storage, club.pool_id)


async def an_ack_comes_late(server: Server, club: Club) -> tuple[Answer, Answer, list[dict]]:
    """The phone of the person who gets the seat says so a moment after the eight seconds it had."""
    holder, offered, following = await joiners(server, club, 3)
    assert (await holder.decide("REJECT")).state == "REJECTED"
    await offered.until("OFFERED", within=5)
    # Mostly before the clock of the server looks at the attempt, so the ack itself has to find that it is late.
    await sleep_until(stored(server.storage, club.pool_id)[1]["offer_deadline"] + 0.02)
    late = await offered.acknowledge()
    return late, await following.until("OFFERED", within=5), stored(server.storage, club.pool_id)


async def another_program_holds_the_database(server: Server, club: Club) -> tuple[Answer, list[dict]]:
    """An ACCEPT arrives a second after the zero, in time, and cannot be written before its last moment has passed."""
    holder, _following = await joiners(server, club, 2)
    expires_at = stored(server.storage, club.pool_id)[0]["expires_at"]
    await sleep_until(expires_at + 0.4)
    program = await lock_from_outside(server.storage, 2.5)
    await sleep_until(expires_at + 1.0)
    accepted = await holder.decide("ACCEPT")
    await program
    return accepted, stored(server.storage, club.pool_id)


@dataclass
class Countdowns:
    server: Server
    # A team with ten free seats, and one whose seats are all taken but one.
    taps: Club
    seats: Club
    scenes: dict

    def of(self, scene):
        """What came of a scene, once it is over."""
        return self.scenes[scene].result(40)


@pytest.fixture(scope="module")
def countdowns(stage, tmp_path_factory):
    storage, locked = tmp_path_factory.mktemp("countdowns"), tmp_path_factory.mktemp("locked")
    # One free seat in each team.
    teams = {scene: seed_team(storage, 3, starters=5)
             for scene in (nobody_answers, a_phone_reports_its_zero, a_body_comes_late, an_ack_comes_late)}
    taps = seed_team(storage, 10, starters=1, substitute_seats=5)
    seats = seed_team(storage, 4, starters=6, substitutes=1, substitute_seats=2)
    alone = seed_team(locked, 2, starters=5)
    # A database of its own for the program that locks it, so no other scene waits for that program.
    with start(storage) as server, start(locked) as other:
        scenes = {scene: stage.begin(scene(server, club)) for scene, club in teams.items()}
        scenes[another_program_holds_the_database] = stage.begin(another_program_holds_the_database(other, alone))
        yield Countdowns(server, taps, seats, scenes)
        for one in (server, other):
            assert "Traceback" not in one.said() and "ERROR" not in one.said(), one.said()


def test_a_seat_that_nobody_answers_goes_on_after_the_two_seconds_and_never_before(countdowns):
    holder, following = countdowns.of(nobody_answers)
    assert (holder["state"], holder["reason"]) == ("EXPIRED", "NO_DECISION")
    assert holder["grace_until"] == holder["expires_at"] + 2
    assert holder["grace_until"] <= following["offered_at"] <= holder["grace_until"] + 1


def test_a_reported_zero_frees_the_seat_at_the_zero_of_the_server(countdowns):
    told, (holder, following) = countdowns.of(a_phone_reports_its_zero)
    # The report came early, and the person still had the seat after it.
    assert told.state == "HOLDING" and told.at < holder["expires_at"]
    assert (holder["state"], holder["reason"]) == ("EXPIRED", "TIME_UP")
    assert holder["expires_at"] <= following["offered_at"] <= holder["expires_at"] + 0.5


def test_a_decision_counts_from_its_headers_when_its_body_is_late(countdowns):
    accepted, (holder, following) = countdowns.of(a_body_comes_late)
    assert accepted.state == "JOINED" and accepted.body["waitedMs"] >= 600
    assert holder["closed_at"] > holder["grace_until"] + 0.4
    # Nobody else ever saw the seat, and it was the last one.
    assert (following["offered_at"], following["state"], following["reason"]) == (None, "CLOSED", "FULL")


def test_an_ack_after_its_eight_seconds_finds_the_seat_with_the_next_person(countdowns):
    late, offered, rows = countdowns.of(an_ack_comes_late)
    assert (late.status, late.error) == (409, "ATTEMPT_CLOSED")
    assert late.details == {"state": "SKIPPED", "reason": None, "offerWindowS": 8}
    assert offered.body["seat"] == "STARTER"
    # The late ack made no new attempt: the person asks for a new place, or nobody does.
    assert [row["state"] for row in rows] == ["REJECTED", "SKIPPED", "OFFERED"]
    assert rows[1]["offer_deadline"] <= rows[2]["offered_at"] <= late.at


def test_a_decision_in_time_counts_when_another_program_holds_the_database(countdowns):
    accepted, (holder, following) = countdowns.of(another_program_holds_the_database)
    assert holder["expires_at"] + 1 <= accepted.sent_at < holder["grace_until"]
    # The server could write it only after the last moment for a decision.
    assert holder["closed_at"] > holder["grace_until"]
    assert accepted.state == "JOINED"
    assert (following["offered_at"], following["state"], following["reason"]) == (None, "CLOSED", "FULL")


# --- minutes of real time ----------------------------------------------------------------------------------------

@pytest.mark.slow
def test_the_countdown_is_right_after_a_poll_that_waited(stage, tmp_path):
    club = seed_team(tmp_path, 2, starters=5)

    async def scene(server):
        # The second phone asks every second, so the server never finds the evening suspiciously quiet and answers nobody
        # for that. A hold lives for twelve seconds, and the poll of the first one waits eight of them.
        holder, other = Phone(server.port, club.people[0].token), Phone(server.port, club.people[1].token, wait=1)
        await holder.claim(club.link)
        await other.claim(club.link)
        other.follow()
        answer = await holder.poll(wait=8)
        await everybody_goes([holder, other])
        return answer

    with start(tmp_path) as server:
        answer = stage.run(scene(server))
        expires_at = stored(tmp_path, club.pool_id)[0]["expires_at"]
    waited, left = answer.body["waitedMs"], answer.body["decision"]["remainingMs"]
    assert answer.state == "HOLDING" and 8_000 <= waited <= 8_500
    # The phone counts from the moment it sent the poll, and its zero is the zero of the server.
    assert abs(answer.sent_at + (waited + left) / 1000 - expires_at) <= 0.05


@pytest.mark.slow
def test_a_limit_on_the_polls_drops_and_skips_nobody(stage, tmp_path):
    """Forty seconds with places for ten waiting polls and thirty-one phones, and next to them a crowd that asks for
    attempts that are over. Whoever sends nothing for ten seconds leaves the queue here. That is longer than a poll
    waits and shorter than the time between two changes, so only the polls over the limit keep the others in."""
    club, crowd = seed_team(tmp_path, 31, starters=5), seed_team(tmp_path, 100, starters=1, substitute_seats=6)

    async def shows_an_offer(phone):
        await phone.until("OFFERED", within=60)
        assert (await phone.acknowledge()).state == "HOLDING"

    async def asks_again(phone):
        answer = await phone.poll()
        return answer.state, answer.at - answer.sent_at, "pollLimited" in answer.body

    async def scene(server):
        gone = [Phone(server.port, person.token) for person in crowd.people]
        await asyncio.gather(*(phone.claim(crowd.link) for phone in gone))
        for left in await asyncio.gather(*(phone.leave() for phone in gone)):
            assert left.status == 204
        # Each of them asks on four phones, with the last view they saw. Their attempts are over, so nothing can change.
        copies = [Phone(server.port, phone.token) for phone in gone for _ in range(4)]
        for number, copy in enumerate(copies):
            copy.id, copy.shown = gone[number // 4].id, gone[number // 4].shown

        phones = await joiners(server, club, 31, wait=5)
        offers = [asyncio.ensure_future(shows_an_offer(phone)) for phone in phones[1:]]
        until, waves = time.monotonic() + 40, []
        while time.monotonic() < until:
            waves += await asyncio.gather(*(asks_again(copy) for copy in copies))
            await asyncio.sleep(4)
        for offer in offers:
            if offer.done():
                offer.result()
            offer.cancel()
        rows = stored(server.storage, club.pool_id)
        await everybody_goes([*gone, *copies, *phones])
        return phones, waves, rows

    with start(tmp_path, join=JoinSettings(polls_per_server=10, heartbeat=10.0)) as server:
        phones, waves, rows = stage.run(scene(server), within=120)
        assert "Traceback" not in server.said(), server.said()
    limited = [answer for phone in phones for answer in phone.answers if "pollLimited" in answer.body]
    assert len(limited) > 100 and all(answer.headers["retry-after"] == "1" for answer in limited)
    # The seat went from hand to hand every twelve seconds, and each time the next person learned of it in time.
    states = Counter(row["state"] for row in rows)
    assert states["DROPPED"] == states["SKIPPED"] == 0 and states["EXPIRED"] == 3, states
    assert states["WAITING"] >= 26 and sum(states.values()) == 31, states
    # The crowd got its answers at once and took no place from anybody.
    assert len(waves) >= 400 * 5 and not any(state in OPEN or limited for state, _took, limited in waves)
    assert max(took for _state, took, _limited in waves) < 5


@pytest.mark.slow
def test_a_flood_of_reports_keeps_no_seat(stage, tmp_path, capsys):
    """For a minute everybody who gets the seat reports a zero every 20 ms, from two phones. The report of one phone does
    not end the decision of the other one, and however many come, the next person gets the seat after the two seconds."""
    club = seed_team(tmp_path, 8, starters=5)

    async def scene(server):
        until, statuses = time.monotonic() + 60, Counter()

        async def flood(phone):
            while time.monotonic() < until:
                statuses[(await phone.decide("TIMEOUT")).status] += 1
                await asyncio.sleep(0.02)

        async def holds_on(phone, person):
            if phone.shown["state"] == "WAITING":
                await phone.until("OFFERED", within=70)
                assert (await phone.acknowledge()).state == "HOLDING"
            other = Phone(server.port, second_phone(server.storage, person))
            assert (await other.claim(club.link)).status == 200
            # The reports go over wires of their own, because the first phone goes on polling.
            await asyncio.gather(flood(phone), flood(other))
            await other.close()

        phones = await joiners(server, club, 8)
        floods = [asyncio.ensure_future(holds_on(phone, person)) for phone, person in zip(phones, club.people)]
        await sleep_until(time.time() + 60)
        for one in floods:
            if one.done():
                one.result()
            one.cancel()
        rows = stored(server.storage, club.pool_id)
        await everybody_goes(phones)
        return rows, statuses

    with start(tmp_path) as server:
        rows, statuses = stage.run(scene(server), within=120)
        assert "Traceback" not in server.said(), server.said()
    ended = [row for row in rows if row["state"] == "EXPIRED"]
    with capsys.disabled():
        print("\nreports by status:", dict(statuses), "- offered after the two seconds, in ms:",
              [round((following["offered_at"] - row["grace_until"]) * 1000) for row, following in zip(ended, rows[1:])])
    assert set(statuses) == {200, 429} and statuses[429] > statuses[200]
    assert len(ended) >= 4 and {row["reason"] for row in ended} == {"NO_DECISION"}
    for row, following in zip(ended, rows[1:]):
        assert row["other_session"] == 1
        assert row["grace_until"] <= following["offered_at"] <= row["grace_until"] + 2.5


@pytest.mark.slow
def test_the_order_holds_in_burst_after_burst(stage, tmp_path, capsys):
    """Two neighbours who swap their places do so by chance and not in every burst, so one burst alone can miss it."""
    clubs = [seed_team(tmp_path, 100, starters=1, substitute_seats=5) for _ in range(8)]
    # A poll waits to its end when its phone is gone, so the polls of the bursts before still count.
    with start(tmp_path, join=JoinSettings(polls_per_server=1000)) as server:
        with capsys.disabled():
            print(f"\n{machine(fsync_median(tmp_path))}; {len(clubs)} bursts one after the other")
            for club in clubs:
                run, = stage.run(burst(server, club))
                stage.run(everybody_goes(run.phones))
                print(run)
                check_the_order(run, starters=5, substitutes=5)
                assert run.poll_answers < 400 and run.inside["readsByPolls"] == 0


@pytest.mark.slow
def test_a_team_and_an_open_match_fill_at_the_same_moment(stage, tmp_path, capsys):
    team = seed_team(tmp_path, 100, starters=1, substitute_seats=5)
    match = seed_match(tmp_path, 100, starters=12, substitutes=2)
    disk = fsync_median(tmp_path)
    with start(tmp_path, join=JoinSettings()) as server:
        runs = stage.run(burst(server, team, match))
        with capsys.disabled():
            print(f"\n{machine(disk)}; a team and an open match at once")
            for run in runs:
                print(run)
        check_the_order(runs[0], starters=5, substitutes=5)
        # The organiser plays, so eleven of the twelve starter seats are free.
        check_the_order(runs[1], starters=11, substitutes=2)
        for run in runs:
            assert run.inside["readsByPolls"] == 0 and run.poll_answers < 400
            assert run.inside["published"][run.club.pool_id] == [row["id"] for row in run.rows if row["state"] == "WAITING"]
            # Twice as many claims as in one burst stand in the same line.
            assert run.last <= 2 * last_claim_bound(disk)
        stage.run(everybody_goes([phone for run in runs for phone in run.phones]))
