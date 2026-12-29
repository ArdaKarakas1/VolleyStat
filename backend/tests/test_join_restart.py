"""What people lose when the server stands still, dies or stops: nothing (docs/API_V1.md, section 10).

The server runs on somebody's computer. That computer sleeps, the program crashes, and its owner ends it. Nobody who
waits for a seat can do anything about that, so nobody may lose a place for a message that could not arrive. Here a
real process stands still, dies and stops while phones poll it. The teams and the people are made up.
"""
import asyncio
import signal
import time

import pytest

from app.jointypes import JoinSettings
from tests.helpers import serve
from tests.join_server import (
    Answer, Phone, Server, everybody_goes, joiners, lock_from_outside, seed_team, sleep_until, start, stored,
)
from tests.test_join_routes import Club as TeamInTheApp


async def offered_to(phone: Phone, giver: Phone) -> None:
    """The one with the seat gives it back, and the phone of the next person shows the offer."""
    assert (await giver.decide("REJECT")).state == "REJECTED"
    await phone.until("OFFERED", within=5)


async def accept_again(phone: Phone) -> Answer:
    """An ACCEPT over a connection that may be gone, sent once more when it is, as the HTTP client of a phone does.

    uvicorn closes a connection that rested for five seconds. After a stop it does so before it reads, so a request
    that came over such a connection during the stop is lost with it, and the phone sees a reset.
    """
    try:
        return await phone.decide("ACCEPT")
    except (OSError, EOFError):
        return await phone.decide("ACCEPT")


# --- a new start ------------------------------------------------------------------------------------------------

def test_a_new_start_gives_everybody_their_time_back(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        club = TeamInTheApp(client, storage, fake_clock, free=3)
        people = club.claims(*(f"test.{number}" for number in range(6)))
        giver, decides, gone, offered, *waiting = people
        giver.decide("REJECT")
        assert offered.poll()["state"] == "OFFERED"
        zero = decides.stored()["expires_at"]
    # The computer was off for an hour. Every deadline passed long ago.
    fake_clock.advance(3600)
    with serve(storage, "none", clock=fake_clock) as client:
        for person in people:
            person.caller.client = client
        started = fake_clock.time()
        assert [person.stored()["state"] for person in people] == [
            "REJECTED", "HOLDING", "HOLDING", "OFFERED", "WAITING", "WAITING"]
        # The countdown on the phone went on, so it does not begin again. A decision made in the meantime has two seconds
        # to arrive.
        assert (decides.stored()["expires_at"], decides.stored()["grace_until"]) == (zero, started + 2)
        assert offered.stored()["offer_deadline"] == started + 10
        assert [person.stored()["due_at"] for person in waiting] == [started + 30] * 2

        fake_clock.advance(1.9)
        assert decides.decide("ACCEPT").json()["state"] == "JOINED"
        fake_clock.advance(0.2)
        client.app.state.queue.tick()
        # The person who never came back has no more than that, and the next one gets the seat.
        assert (gone.stored()["state"], gone.stored()["reason"]) == ("EXPIRED", "NO_DECISION")
        assert [person.poll()["state"] for person in waiting] == ["OFFERED", "WAITING"]
        fake_clock.advance(7.8)
        assert offered.ack().json()["state"] == "HOLDING"


def test_a_killed_server_takes_nobodys_place(tmp_path):
    # Two free seats.
    club = seed_team(tmp_path, 6, starters=4)

    async def scene():
        with await asyncio.to_thread(start, tmp_path) as server:
            port = server.port
            phones = await joiners(server, club, 6)
            giver, holder, offered, *waiting = phones
            await offered_to(offered, giver)
            before = stored(tmp_path, club.pool_id)
            server.kill()
        started = time.time()
        with await asyncio.to_thread(start, tmp_path, port=port) as server:
            after = stored(tmp_path, club.pool_id)
            assert [row["state"] for row in after] == ["REJECTED", "HOLDING", "OFFERED", *["WAITING"] * 3]
            # The countdown that a phone shows goes on, and the open offer begins again.
            assert after[1]["expires_at"] == before[1]["expires_at"]
            assert after[2]["offer_deadline"] >= started + 10 > before[2]["offer_deadline"]
            # The phones found the way back by themselves and go on where they were.
            assert (await offered.acknowledge()).state == "HOLDING"
            assert [(await phone.decide("ACCEPT")).state for phone in (holder, offered)] == ["JOINED"] * 2
            ended = await asyncio.gather(*(phone.until("CLOSED", within=5) for phone in waiting))
            assert [answer.body["reason"] for answer in ended] == ["FULL"] * 3
            assert all(phone.unanswered for phone in waiting)
            await everybody_goes(phones)
            assert "Traceback" not in server.said(), server.said()

    asyncio.run(scene())


# --- a stop -----------------------------------------------------------------------------------------------------

def test_a_stop_with_open_polls_ends_within_four_seconds(tmp_path):
    club = seed_team(tmp_path, 40, starters=5)

    async def scene(server: Server) -> tuple[float, list[Answer], list[str]]:
        captain = Phone(server.port, club.holders[0].token)
        phones = [Phone(server.port, person.token) for person in club.people]
        for phone in phones:
            assert (await phone.claim(club.link)).status == 201
        live = f"/v1/teams/{club.team_id}/live"
        shown = (await captain.ask("GET", f"{live}?wait=0")).body
        polls = [asyncio.ensure_future(captain.ask("GET", f"{live}?wait=15&view={shown['view']}"))]
        claimed = [row["seen_at"] for row in stored(tmp_path, club.pool_id)]
        # The first person decides and does not wait in the queue, so only the others leave a sign of life.
        polls += [asyncio.ensure_future(phone.poll()) for phone in phones[1:]]
        async with asyncio.timeout(10):
            while any(row["seen_at"] <= at for row, at in list(zip(stored(tmp_path, club.pool_id), claimed))[1:]):
                await asyncio.sleep(0.05)
        assert not any(poll.done() for poll in polls)
        views = [shown["view"], *(phone.shown["view"] for phone in phones[1:])]
        server.stop()
        asked = time.monotonic()
        answers = await asyncio.gather(*polls)
        await asyncio.to_thread(server.process.wait, 30)
        took = time.monotonic() - asked
        await everybody_goes([captain, *phones])
        return took, answers, views

    with start(tmp_path) as server:
        took, answers, views = asyncio.run(scene(server))
        said = server.said()
        # The server made its link key in the folder that start() gave it, and not where a person keeps theirs.
        assert server.key.is_file()
    assert took <= 4
    # Every phone got its present state and not an error.
    assert {answer.status for answer in answers} == {200} and [answer.body["view"] for answer in answers] == views
    assert "Traceback" not in said and "ERROR" not in said, said


# --- a process that stands still --------------------------------------------------------------------------------

# With times that are short enough for every run of the tests: whoever sends nothing for three seconds would leave the
# queue, an offer lives for two seconds, and a writer waits three seconds for its turn. The stop is longer than each.
SHORT = JoinSettings(hold=3.0, offer_ack=2.0, heartbeat=3.0, ticket_wait=3.0)


@pytest.mark.skipif(not hasattr(signal, "SIGSTOP"), reason="this system cannot stop a process and let it go on")
@pytest.mark.parametrize("stop, join, wait", [
    pytest.param(5.0, SHORT, 1, id="five seconds with short times"),
    pytest.param(35.0, None, 15, id="35 seconds with the times of the product", marks=pytest.mark.slow),
])
def test_a_server_that_stood_still_takes_nobodys_place(tmp_path, capsys, stop, join, wait):
    """Five teams with one free seat each, and one stop of the whole process that meets each of them differently: an offer
    is open, claims stand in the line of writers, a claim comes during the stop, and an ACCEPT comes during the stop, over
    a new connection and over one that rested."""
    teams = {name: seed_team(tmp_path, 7, starters=5) for name in ("offer", "line", "claim", "rested", "decision")}

    def rows(name):
        return stored(tmp_path, teams[name].pool_id)

    def newcomers(server, name, count):
        return [Phone(server.port, person.token) for person in teams[name].people[4:4 + count]]

    async def scene(server: Server):
        phones = {name: await joiners(server, club, 4, wait) for name, club in teams.items()}
        zero = rows("decision")[0]["expires_at"]
        await sleep_until(zero - 2.2)
        # The next person has the offer, and the phone does not get to say so before the stop.
        await offered_to(phones["offer"][1], phones["offer"][0])
        # Another program writes. The first claim waits for that, and the others wait for the first.
        program = await lock_from_outside(tmp_path, 0.6)
        in_line, late = newcomers(server, "line", 3), newcomers(server, "claim", 1)
        lined_up = [asyncio.ensure_future(phone.claim(teams["line"].link)) for phone in in_line]
        await asyncio.sleep(0.15)
        server.freeze()
        stopped = time.time()
        assert stopped < zero - 1 and not any(claim.done() for claim in lined_up)
        await program
        during = asyncio.ensure_future(late[0].claim(teams["claim"].link))
        await sleep_until(zero - 1)
        phones["decision"][0].asks.close()
        accepted = asyncio.ensure_future(phones["decision"][0].decide("ACCEPT"))
        rested = asyncio.ensure_future(accept_again(phones["rested"][0]))
        await sleep_until(stopped + stop)
        assert not any(request.done() for request in (*lined_up, during, accepted, rested))
        server.wake()
        woke = time.time()
        async with asyncio.timeout(15):
            answers = await asyncio.gather(*lined_up, during, accepted, rested)
        # Long enough for the clock of the server to look at everybody a few times.
        await sleep_until(woke + 1)
        present = {name: rows(name) for name in teams}
        held = await phones["offer"][1].acknowledge()
        await everybody_goes([*in_line, *late, *(phone for crowd in phones.values() for phone in crowd)])
        return woke, answers, present, held

    with start(tmp_path, join=join) as server:
        woke, answers, present, held = asyncio.run(scene(server))
        assert "Traceback" not in server.said() and "ERROR" not in server.said(), server.said()
    with capsys.disabled():
        print(f"\na stop of {stop:.0f} s: every request of it was answered"
              f" {max(answer.at for answer in answers) - woke:.3f} s after the end")

    *lined_up, during, accepted, rested = answers
    states = {name: [row["state"] for row in attempts] for name, attempts in present.items()}
    assert states["offer"] == ["REJECTED", "OFFERED", "WAITING", "WAITING"], states
    # Nobody could answer the offer, so it begins again.
    assert present["offer"][1]["offer_deadline"] >= woke + 10 and held.state == "HOLDING"
    # The claims took the places they had in the line, behind the people who waited before them.
    assert states["line"] == ["HOLDING", *["WAITING"] * 6], states
    assert [answer.status for answer in lined_up] == [201] * 3
    assert sorted(answer.body["queue"]["ahead"] for answer in lined_up) == [3, 4, 5]
    assert states["claim"] == ["HOLDING", *["WAITING"] * 4], states
    assert (during.status, during.body["queue"]["ahead"]) == (201, 3)
    # The tap of the last second counts, although the server saw it long after the countdown.
    for name, answer in (("decision", accepted), ("rested", rested)):
        assert answer.state == "JOINED" and states[name] == ["JOINED", *["CLOSED"] * 3], states
        assert {row["reason"] for row in present[name][1:]} == {"FULL"}
