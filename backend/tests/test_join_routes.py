"""Joining through a link: resolve, the captain's invite and live view, and the requests of a person who joins
(docs/API_V1.md, section 10; ADR-0120).

The rules of the queue have tests of their own on the engine (test_join_state_machine.py). Here every request goes
through the app: who may ask what, what the answers say, and what is stored after a refusal. The clock is moved by hand
and the server runs without its threads, so nothing settles a pool but the request a test sends. The teams and the
people are made up.
"""
import asyncio
import base64
import json
import sqlite3
import threading
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, suppress
from datetime import timedelta

import pytest

from app import accounts, joins, links, seats
from app.db import new_id
from app.jointypes import JoinSettings
from tests.helpers import (
    NO_SESSION, OWNER, As, as_account, bearer, claim, create_team, drop_join_tables, execute, invite_of, join_rows, rows,
    seed_link, seed_member, seed_open_match, serve, session_for, user_id_of, wait_for,
)
from tests.test_access import refused_as, snapshot
from tests.test_match_delete import PASSWORD, cheap_hashing, delete_account  # noqa: F401 (cheap_hashing is a fixture)
from tests.webp_fixtures import LARGE, SMALL, b64

HOUR = 3600


class Club:
    """A team of the owner on a running app, with `free` free starter seats, no substitute seat and an invite."""

    def __init__(self, client, storage, clock, free=1):
        self.client, self.storage, self.clock = client, storage, clock
        self.captain = client
        self.id = create_team(client, substituteSeats=0)["id"]
        for number in range(5 - free):
            seed_member(storage, self.id, f"test.as{number}")
        self.pool_id = rows(storage, "SELECT id FROM seat_pools WHERE team_id=?", self.id)[0]["id"]
        self.invite = invite_of(client, self.id)
        self.token = self.invite["token"]

    @property
    def queue(self):
        return self.client.app.state.queue

    def person(self, username) -> As:
        return as_account(self.client, self.storage, username)

    def claims(self, *usernames) -> list["Joiner"]:
        """These people claim one after the other."""
        return [Joiner(self, username) for username in usernames]

    def version(self) -> int:
        return rows(self.storage, "SELECT queue_version FROM seat_pools WHERE id=?", self.pool_id)[0]["queue_version"]

    def live(self, **query):
        return self.captain.get(f"/v1/teams/{self.id}/live", params=query)


class Joiner:
    """A person who claimed a seat, and the last answer about the attempt."""

    def __init__(self, club, username):
        self.club, self.username, self.caller = club, username, club.person(username)
        response = claim(self.caller, club.token)
        assert response.status_code == 201, response.text
        self.shown = response.json()
        self.id = self.shown["id"]
        self.url = f"/v1/join-attempts/{self.id}"

    def poll(self, **query):
        response = self.caller.get(self.url, params=query)
        assert response.status_code == 200, response.text
        self.shown = response.json()
        return self.shown

    def ack(self):
        return self.caller.post(f"{self.url}/ack", json={})

    def decide(self, decision):
        return self.caller.post(f"{self.url}/decision", json={"decision": decision})

    def stored(self) -> dict:
        return next(row for row in join_rows(self.club.storage, self.club.pool_id) if row["id"] == self.id)


class SlowRequest:
    """A request whose headers are in the server while its body is still on the way, until finish() sends it."""

    # The sender goes away after so many seconds. A test that fails before finish(), or a server that waits for a body
    # without end, then ends as a failed test. Without this the client of the test would wait for the request for ever.
    PATIENCE = 8

    def __init__(self, client, path, body, headers, method="POST"):
        self.client, self.path, self.method = client, path, method
        self.body = b"" if body is None else json.dumps(body).encode()
        self.headers = {**headers, "Content-Type": "application/json", "Content-Length": str(len(self.body))}
        self.arrived, self.sent = threading.Event(), []
        self.answer = self.client.portal.start_task_soon(self._ask)
        assert self.arrived.wait(5)

    async def _ask(self):
        self.rest = asyncio.Event()

        async def receive():
            # Called for the body, so the request has its stamp.
            self.arrived.set()
            with suppress(TimeoutError):
                async with asyncio.timeout(self.PATIENCE):
                    await self.rest.wait()
                    return {"type": "http.request", "body": self.body, "more_body": False}
            return {"type": "http.disconnect"}

        async def send(message):
            self.sent.append(message)

        headers = [(name.lower().encode(), value.encode()) for name, value in self.headers.items()]
        await self.client.app({"type": "http", "method": self.method, "path": self.path, "raw_path": self.path.encode(),
                               "headers": headers, "query_string": b"", "http_version": "1.1", "scheme": "http"},
                              receive, send)

    def finish(self, send_body=True) -> tuple[int, dict | None]:
        """The answer: its status and its body, None for an empty one. Without `send_body` the rest never comes."""
        if send_body:
            self.client.portal.call(self.rest.set)
        self.answer.result(timeout=2 * self.PATIENCE)
        assert self.sent, "the server gave no answer before the sender went away"
        return self.sent[0]["status"], json.loads(self.sent[1]["body"] or b"null")


def slow_decision(joiner, decision) -> SlowRequest:
    return SlowRequest(joiner.club.client, f"{joiner.url}/decision", {"decision": decision}, joiner.caller.headers)


def another_phone(club, username, **lasts) -> As:
    """The same person on a second device: another session of the account, for 180 days unless `lasts` says less."""
    token, moment = new_id(), accounts.now()
    execute(club.storage, "INSERT INTO sessions(token_hash, user_id, created_at, last_used_at, expires_at) VALUES(?,?,?,?,?)",
            accounts.digest(token), user_id_of(club.storage, username), accounts.iso(moment), accounts.iso(moment),
            accounts.iso(moment + (timedelta(**lasts) if lasts else accounts.SESSION_MAX)))
    return As(club.client, bearer(token))


@pytest.fixture
def served(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        yield client


@pytest.fixture
def club(served, storage, fake_clock):
    return Club(served, storage, fake_clock)


@pytest.fixture
def waiting(served):
    """Sends a long poll from a thread of its own and returns its future once the poll waits in the server."""
    with ThreadPoolExecutor(8) as threads:
        def wait(call, *arguments, **query):
            before = len(served.app.state.queue._polls)
            future = threads.submit(call, *arguments, **query)
            wait_for(lambda: future.done() or len(served.app.state.queue._polls) > before)
            assert not future.done(), future.result()
            return future

        yield wait


def refusal(response) -> tuple[int, str, dict]:
    error = response.json()["error"]
    return response.status_code, error["code"], error["details"]


# --- the way in ---------------------------------------------------------------------------------------------

def test_a_newcomer_joins_a_team_by_code_from_registration_to_the_member_list(served, storage, fake_clock, cheap_hashing):
    team = create_team(served, name="Kuzey Spor")
    invite = invite_of(served, team["id"])
    # A person types the code the way it was read out.
    typed = {"code": f" {invite['code'][:4].lower()}-{invite['code'][4:]} "}
    anonymous = As(served, NO_SESSION)
    seen = anonymous.post("/v1/links/resolve", json=typed)
    assert seen.status_code == 200, seen.text
    assert seen.json() == {"kind": "TEAM_INVITE", "signup": True,
                           "team": {"name": "Kuzey Spor", "tag": team["tag"], "logo": None}}

    # The person has no account yet. The same code opens one, and the phone is signed in with it.
    registered = anonymous.post("/v1/auth/register", json={
        "username": "yeni.kisi", "displayName": "Yeni Kişi", "password": PASSWORD, "link": typed})
    assert registered.status_code == 201, registered.text
    newcomer = As(served, bearer(registered.json()["session"]["token"]))
    assert newcomer.get("/v1/me").json()["teams"] == []
    opened = newcomer.post("/v1/links/resolve", json=typed).json()
    assert (opened["availability"], opened["me"]) == ("OPEN", {"member": False, "blocked": False, "attempt": None})
    claimed = newcomer.post("/v1/join-attempts", json={"link": typed})
    assert claimed.status_code == 201, claimed.text
    attempt = claimed.json()
    assert (attempt["state"], attempt["seat"], attempt["decision"]) == ("HOLDING", "STARTER", {"remainingMs": 10_000})
    assert attempt["target"]["team"]["id"] == team["id"]

    fake_clock.advance(4)
    joined = newcomer.post(f"/v1/join-attempts/{attempt['id']}/decision", json={"decision": "ACCEPT"})
    assert joined.status_code == 200, joined.text
    assert (joined.json()["state"], joined.json()["seat"], joined.json()["outcome"]["decidedHere"]) == ("JOINED", "STARTER", True)
    # The phone polls once more and learns that nothing else comes.
    assert newcomer.get(f"/v1/join-attempts/{attempt['id']}").json()["view"] == "C.JOINED.-"

    # The captain and the newcomer read the same list of members.
    for caller in (served, newcomer):
        members = caller.get(f"/v1/teams/{team['id']}").json()["members"]
        assert [(member["userId"], member["displayName"], member["role"], member["seat"]) for member in members] == [
            (user_id_of(storage, OWNER), "Test test.sahip", "CAPTAIN", "STARTER"),
            (registered.json()["user"]["id"], "Yeni Kişi", "MEMBER", "STARTER")]
    assert [mine["id"] for mine in newcomer.get("/v1/me").json()["teams"]] == [team["id"]]
    live = served.get(f"/v1/teams/{team['id']}/live").json()
    assert (live["seats"]["starter"]["taken"], live["newJoins"], live["invite"]["state"]) == (2, 1, "LIVE")
    again = newcomer.post("/v1/links/resolve", json=typed).json()
    assert again["me"] == {"member": True, "blocked": False, "attempt": None}


def test_a_seat_that_is_given_back_goes_to_the_next_person(club, waiting):
    holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    assert (holder.shown["view"][:2], second.shown["view"], third.shown["view"]) == ("H.", "W.0.1-0.L", "W.1.1-0.L")
    polls = [waiting(person.poll, view=person.shown["view"], wait=15) for person in (second, third)]
    assert holder.decide("REJECT").json()["state"] == "REJECTED"
    assert (polls[0].result()["state"], polls[0].result()["offer"]) == ("OFFERED", {"remainingMs": 8000})
    assert polls[1].result()["queue"] == {"ahead": 0}

    held = second.ack().json()
    assert (held["state"], held["decision"]) == ("HOLDING", {"remainingMs": 10_000})
    poll, captains = waiting(third.poll, view=third.shown["view"], wait=15), waiting(club.live, view=club.live().json()["view"])
    assert second.decide("ACCEPT").json()["state"] == "JOINED"
    # The team is full. Nobody waits for a seat that cannot come, and the captain sees the end of the invite.
    assert (poll.result()["state"], poll.result()["reason"]) == ("CLOSED", "FULL")
    assert captains.result().json()["invite"]["closedReason"] == "FULL"
    assert captains.result().json()["seats"]["starter"] == {"seats": 6, "taken": 6, "left": 0, "deciding": 0}


def test_a_second_phone_gets_the_same_attempt_and_learns_who_decided(club, storage):
    [holder] = club.claims("test.bir")
    tablet = another_phone(club, "test.bir")
    again = claim(tablet, club.token)
    assert again.status_code == 200 and again.json()["id"] == holder.id, again.text
    assert holder.decide("ACCEPT").json()["outcome"]["decidedHere"] is True
    assert tablet.get(holder.url).json()["outcome"]["decidedHere"] is False
    assert len(join_rows(storage, club.pool_id)) == 1
    # Of the phone's session the attempt keeps the start of the digest and never all of it.
    short = accounts.digest(session_for(storage, "test.bir"))[:16]
    assert (holder.stored()["opened_session"], holder.stored()["decided_session"]) == (short, short)


@pytest.mark.parametrize("state", ["WAITING", "OFFERED", "HOLDING"])
def test_a_person_leaves_in_every_state_and_may_repeat_it(club, state):
    holder, second = club.claims("test.bir", "test.iki")
    person, left_as = {"WAITING": (second, "LEFT"), "OFFERED": (second, "LEFT"), "HOLDING": (holder, "REJECTED")}[state]
    if state == "OFFERED":
        holder.decide("REJECT")
    assert person.poll()["state"] == state
    for _ in range(2):
        gone = person.caller.delete(person.url)
        assert (gone.status_code, gone.content) == (204, b"")
    assert (person.poll()["state"], person.shown["outcome"]["decidedHere"]) == (left_as, True)
    if state == "HOLDING":
        assert second.poll()["state"] == "OFFERED"


@pytest.mark.parametrize("trigger", ["a repeated claim", "the same seats again"])
def test_a_change_that_the_first_settle_made_reaches_the_polls(club, waiting, trigger):
    """The clock did not run yet when the hold ended. The request that comes first settles the pool before it does its
    own work, and changes nothing itself. The person who gets the seat has to learn it all the same."""
    holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    poll = waiting(second.poll, view=second.shown["view"], wait=15)
    before = club.version()
    club.clock.advance(12.5)
    if trigger == "a repeated claim":
        repeated = claim(third.caller, club.token)
        assert (repeated.status_code, repeated.json()["state"]) == (200, "WAITING")
    else:
        repeated = club.captain.put(f"/v1/teams/{club.id}/seats", json={"substituteSeats": 0})
        assert repeated.status_code == 200, repeated.text
    woken = poll.result(timeout=5)
    assert woken["view"] == f"O.{round((club.clock.time() + 8) * 1000)}.S"
    assert club.version() == before + 1
    assert (holder.stored()["state"], holder.stored()["reason"]) == ("EXPIRED", "NO_DECISION")


@pytest.mark.parametrize("sign", ["a poll", "a repeated claim"])
def test_a_sign_of_life_keeps_the_place_of_its_person_only(club, sign):
    _holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    club.clock.advance(11)
    if sign == "a poll":
        second.poll(wait=0)
    else:
        assert claim(second.caller, club.token).json()["queue"] == {"ahead": 0}
    # Somebody else who knows the id of the attempt keeps nobody in the queue.
    assert club.person("test.yabanci").get(third.url).status_code == 403
    club.clock.advance(20)
    club.queue.tick()
    # 31 seconds after the claims: the hold ended long ago, the second person got the seat, and the third is gone.
    assert (second.stored()["state"], third.stored()["state"]) == ("OFFERED", "DROPPED")


def test_a_freeze_of_60_seconds_drops_and_skips_nobody(served, storage, fake_clock, monkeypatch):
    club = Club(served, storage, fake_clock, free=2)
    gives_back, holder, offered, *others = club.claims("test.bir", "test.iki", "test.uc", "test.dort", "test.bes", "test.alti")
    gives_back.decide("REJECT")
    assert [person.poll()["state"] for person in (holder, offered, *others)] == ["HOLDING", "OFFERED", *["WAITING"] * 3]
    club.queue.beat()

    # The computer slept for a minute, and the first request is faster than the beat. While it runs the computer sleeps
    # once more, after the connector looked and before anybody is judged.
    fake_clock.advance(60)
    read_session = accounts.session_in

    def sleeps_again(*arguments):
        fake_clock.advance(60)
        monkeypatch.setattr(accounts, "session_in", read_session)
        return read_session(*arguments)

    monkeypatch.setattr(accounts, "session_in", sleeps_again)
    assert claim(others[-1].caller, club.token).json()["state"] == "WAITING"
    club.queue.beat()
    club.queue.tick()
    assert [person.poll()["state"] for person in (holder, offered, *others)] == ["HOLDING", "OFFERED", *["WAITING"] * 3]
    assert offered.shown["offer"] == {"remainingMs": 10_000}
    # Both seats go to the people who had them.
    assert holder.decide("ACCEPT").json()["state"] == "JOINED"
    assert offered.ack().json()["state"] == "HOLDING"
    assert offered.decide("ACCEPT").json()["state"] == "JOINED"
    assert [person.poll()["reason"] for person in others] == ["FULL"] * 3


# --- resolve ------------------------------------------------------------------------------------------------

def test_resolve_tells_each_caller_what_they_may_know(served, storage, fake_clock):
    schedule = {"weekday": 3, "time": "20:30"}
    team = create_team(served, name="Kuzey Spor", schedule=schedule)
    assert served.put(f"/v1/teams/{team['id']}/logo", json={"large": b64(LARGE), "small": b64(SMALL)}).status_code == 200
    invite = invite_of(served, team["id"])
    token = {"token": invite["token"]}
    before = snapshot(storage)
    logo = {"version": 1, "small": base64.b64encode(SMALL).decode()}

    nobody = As(served, NO_SESSION).post("/v1/links/resolve", json=token)
    assert nobody.json() == {"kind": "TEAM_INVITE", "signup": True,
                             "team": {"name": "Kuzey Spor", "tag": team["tag"], "logo": logo}}
    pool_id = rows(storage, "SELECT id FROM seat_pools")[0]["id"]
    somebody = as_account(served, storage, "test.bir").post("/v1/links/resolve", json=token)
    assert somebody.json() == {
        "kind": "TEAM_INVITE", "expiresAt": "2026-11-24T12:00:00Z",
        "target": {"kind": "TEAM", "poolId": pool_id, "team": {"id": team["id"], "name": "Kuzey Spor", "tag": team["tag"],
                                                               "logo": logo, "schedule": schedule}},
        "seats": {"starter": {"seats": 6, "taken": 1, "left": 5, "deciding": 0},
                  "substitute": {"seats": 2, "taken": 0, "left": 2, "deciding": 0}},
        "availability": "OPEN", "me": {"member": False, "blocked": False, "attempt": None}}
    member = served.post("/v1/links/resolve", json=token).json()
    assert member["me"] == {"member": True, "blocked": False, "attempt": None}
    # The only new rows are the account and the session that the test made for the second caller.
    after = snapshot(storage)
    for table in before[0].keys() - {"users", "sessions"}:
        assert after[0][table] == before[0][table], table


def test_resolve_leaves_out_a_logo_that_the_phone_has(served, storage):
    team = create_team(served)
    token = {"token": invite_of(served, team["id"])["token"]}
    anonymous, caller = As(served, NO_SESSION), as_account(served, storage, "test.bir")
    assert caller.post("/v1/links/resolve", json={**token, "knownLogoVersion": 0}).json()["target"]["team"]["logo"] is None
    served.put(f"/v1/teams/{team['id']}/logo", json={"large": b64(LARGE), "small": b64(SMALL)})
    for version, small in ((1, None), (0, b64(SMALL)), (2, b64(SMALL))):
        body = {**token, "knownLogoVersion": version}
        assert anonymous.post("/v1/links/resolve", json=body).json()["team"]["logo"] == {"version": 1, "small": small}
        shown = caller.post("/v1/links/resolve", json=body).json()["target"]["team"]
        assert shown["logo"] == {"version": 1, "small": small}


def test_resolve_of_an_open_match(served, storage):
    match = seed_open_match(storage, "test.duzenleyen", starters=12, substitutes=2)
    link = seed_link(storage, match["pool_id"], created_by=match["organiser_id"])
    # The day, the place and the organiser stand in no answer to somebody without an account.
    assert As(served, NO_SESSION).post("/v1/links/resolve", json={"token": link["token"]}).json() == {
        "kind": "OPEN_MATCH", "signup": True}
    shown = as_account(served, storage, "test.bir").post("/v1/links/resolve", json={"code": link["code"]}).json()
    assert shown["target"]["openMatch"] == {
        "id": match["match_id"], "name": None, "organiserName": "Test test.duzenleyen", "playedOn": "2026-11-22",
        "startTime": None, "venue": "Moda Spor Salonu"}
    assert "team" not in shown["target"] and shown["availability"] == "OPEN"


def test_resolve_says_what_a_claim_would_meet(club):
    def resolved(username):
        return club.person(username).post("/v1/links/resolve", json={"token": club.token}).json()

    assert resolved("test.dort")["availability"] == "OPEN"
    club.claims("test.bir")
    # Nobody waits yet. A claim would wait all the same, for the decision about the only free seat.
    assert resolved("test.dort")["availability"] == "QUEUE"
    _second, third = club.claims("test.iki", "test.uc")
    shown = resolved("test.dort")
    assert (shown["availability"], shown["seats"]["starter"]["deciding"]) == ("QUEUE", 1)
    assert resolved("test.uc")["me"] == {"member": False, "blocked": False, "attempt": {"id": third.id, "state": "WAITING"}}
    execute(club.storage, "INSERT INTO pool_blocks(pool_id, user_id, created_at) VALUES(?,?,?)", club.pool_id,
            user_id_of(club.storage, "test.dort"), accounts.iso(accounts.now()))
    assert resolved("test.dort")["me"] == {"member": False, "blocked": True, "attempt": None}


def test_a_pool_whose_seats_are_all_taken_is_full(served, storage):
    # The invite of a full team closes with its last seat. Here the last seats were taken past the server.
    team = create_team(served, substituteSeats=0)
    link = team["invite"]
    for number in range(5):
        seed_member(storage, team["id"], f"test.as{number}")
    caller = as_account(served, storage, "test.bir")
    assert caller.post("/v1/links/resolve", json={"token": link["token"]}).json()["availability"] == "FULL"
    # The claim settles the pool, which closes the link.
    assert refusal(claim(caller, link["token"])) == (410, "LINK_CLOSED", {
        "reason": "FULL", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})


def test_a_session_that_ended_is_told_so_by_resolve(served, storage):
    token = {"token": invite_of(served, create_team(served)["id"])["token"]}
    caller = as_account(served, storage, "test.bir")
    assert caller.post("/v1/links/resolve", json=token).status_code == 200
    execute(storage, "DELETE FROM sessions WHERE user_id=?", user_id_of(storage, "test.bir"))
    refused_as(caller.post("/v1/links/resolve", json=token), 401, "AUTH_REQUIRED")
    refused_as(As(served, {"Authorization": "Basic abc"}).post("/v1/links/resolve", json=token), 401, "AUTH_REQUIRED")


@pytest.mark.parametrize("closed", ["RENEWED", "CLOSED", "EXPIRED"])
def test_a_closed_link_says_why_to_everybody(served, storage, fake_clock, closed):
    team = create_team(served, name="Kuzey Spor")
    invite = invite_of(served, team["id"])
    if closed == "RENEWED":
        invite_of(served, team["id"])
    elif closed == "CLOSED":
        assert served.delete(f"/v1/teams/{team['id']}/invite").status_code == 204
    else:
        # Nothing closed it yet. Its time is over all the same.
        fake_clock.advance(7 * 24 * HOUR)
    details = {"reason": closed, "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"}
    for caller in (As(served, NO_SESSION), as_account(served, storage, "test.bir")):
        for name in ("token", "code"):
            assert refusal(caller.post("/v1/links/resolve", json={name: invite[name]})) == (410, "LINK_CLOSED", details)
    assert refusal(claim(as_account(served, storage, "test.bir"), invite["token"])) == (410, "LINK_CLOSED", details)


# --- the captain's invite -----------------------------------------------------------------------------------

def test_the_captain_makes_renews_and_closes_the_invite(club, waiting):
    url = f"/v1/teams/{club.id}/invite"
    seats_now = {"starter": {"seats": 6, "taken": 5, "left": 1, "deciding": 0},
                 "substitute": {"seats": 0, "taken": 0, "left": 0, "deciding": 0}}
    short = {"kind": "TEAM_INVITE", "state": "LIVE", "closedReason": None, "expiresAt": "2026-11-24T12:00:00Z",
             "seats": seats_now, "signupLimitReached": None}
    assert club.invite == {**short, "token": club.token, "code": club.invite["code"], "url": None}
    assert len(club.invite["code"]) == links.CODE_LENGTH
    assert club.captain.get(url).json() == short

    [holder] = club.claims("test.bir")
    club.clock.advance(1)
    poll = waiting(holder.poll, view=holder.shown["view"], wait=15)
    renewed = club.captain.post(url)
    assert renewed.status_code == 201, renewed.text
    assert {renewed.json()["token"], renewed.json()["code"]}.isdisjoint({club.token, club.invite["code"]})
    assert renewed.json()["expiresAt"] == "2026-11-24T12:00:01Z"
    # Who came through the old invite and did not decide loses the place with it.
    assert (poll.result()["reason"], poll.result()["link"]) == ("LINK_RENEWED", {"live": False})

    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    for _ in range(2):
        closed = club.captain.delete(url)
        assert (closed.status_code, closed.content) == (204, b"")
    assert captains.result().json()["invite"] == {"state": "CLOSED", "closedReason": "CLOSED",
                                                  "expiresAt": "2026-11-24T12:00:01Z"}
    # The free seat shows although nobody can come any more, because the team has it.
    assert club.captain.get(url).json() == {**short, "state": "CLOSED", "closedReason": "CLOSED",
                                            "expiresAt": "2026-11-24T12:00:01Z"}


def test_a_team_of_an_earlier_server_gets_its_first_invite(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        team = create_team(client)
    with closing(sqlite3.connect(storage / "volleystat.sqlite3")) as db, db:
        drop_join_tables(db)
    with serve(storage, "none", clock=fake_clock) as client:
        url = f"/v1/teams/{team['id']}/invite"
        assert refusal(client.get(url)) == (404, "INVITE_NOT_FOUND", {})
        assert client.get(f"/v1/teams/{team['id']}/live").json()["invite"] is None
        assert client.delete(url).status_code == 204
        assert refusal(client.get(url)) == (404, "INVITE_NOT_FOUND", {})
        invite = invite_of(client, team["id"])
        assert claim(as_account(client, storage, "test.bir"), invite["token"]).status_code == 201


def test_a_full_team_gets_no_invite_and_loses_no_place_of_the_limit(served, storage):
    team = create_team(served, name="Kuzey Spor", substituteSeats=0)
    for number in range(5):
        seed_member(storage, team["id"], f"test.as{number}")
    url = f"/v1/teams/{team['id']}/invite"
    for _ in range(joins.NEW_INVITES[0] + 1):
        assert refusal(served.post(url)) == (409, "SEATS_FULL", {"kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    assert served.put(f"/v1/teams/{team['id']}/seats", json={"substituteSeats": 1}).status_code == 200
    invite_of(served, team["id"])


def test_an_accept_that_came_before_the_renewal_still_joins(club):
    """The two requests cross. The ACCEPT reaches the server first, and its body only after the captain renewed."""
    [holder] = club.claims("test.bir")
    decision = slow_decision(holder, "ACCEPT")
    club.clock.advance(1)
    invite_of(club.client, club.id)
    assert holder.poll()["state"] == "HOLDING"
    status, answer = decision.finish()
    assert (status, answer["state"]) == (200, "JOINED")


def slow_invite(club, method) -> SlowRequest:
    """The captain renews the invite (POST) or closes it (DELETE), and the rest of the request is still on its way."""
    return SlowRequest(club.client, f"/v1/teams/{club.id}/invite", None, bearer(session_for(club.storage)), method)


@pytest.mark.parametrize("method, done, reason", [("POST", 201, "LINK_RENEWED"), ("DELETE", 204, "LINK_CLOSED")])
def test_an_accept_that_came_after_the_end_of_the_invite_does_not_join(club, method, done, reason):
    """The captain's request counts from its arrival too, although the ACCEPT is in the server before it is done."""
    [holder] = club.claims("test.bir")
    ends = slow_invite(club, method)
    club.clock.advance(1)
    decision = slow_decision(holder, "ACCEPT")
    club.clock.advance(1)
    assert ends.finish()[0] == done
    status, answer = decision.finish()
    assert (status, answer["error"]["code"], answer["error"]["details"]) == (409, "ATTEMPT_CLOSED", {
        "state": "CLOSED", "reason": reason, "lateAccept": False, "acceptArrivedInTime": False})


def test_the_captain_reads_why_the_last_invite_closed_although_it_closed_at_an_earlier_time(club):
    """The captain closes the invite and renews it at almost the same moment. The renewal comes second and is done
    first, so the other request closes the new invite, at a time before the old one ended."""
    closes = slow_invite(club, "DELETE")
    club.clock.advance(0.05)
    new = invite_of(club.client, club.id)
    assert closes.finish() == (204, None)
    everybody = club.person("test.bir").post("/v1/links/resolve", json={"token": new["token"]})
    assert refusal(everybody)[2]["reason"] == "CLOSED"
    assert club.captain.get(f"/v1/teams/{club.id}/invite").json()["closedReason"] == "CLOSED"
    assert club.live().json()["invite"]["closedReason"] == "CLOSED"


def test_an_accept_that_came_in_time_joins_although_the_seats_change_before_it_is_done(club):
    [holder] = club.claims("test.bir")
    club.clock.advance(11.9)
    decision = slow_decision(holder, "ACCEPT")
    club.clock.advance(0.5)
    # The ten seconds and the two after them are over when this settles the pool.
    assert club.captain.put(f"/v1/teams/{club.id}/seats", json={"substituteSeats": 1}).status_code == 200
    status, answer = decision.finish()
    assert (status, answer.get("state")) == (200, "JOINED"), answer


def test_a_claim_is_stored_with_the_time_it_reached_the_server(club):
    came = club.clock.time()
    late = SlowRequest(club.client, "/v1/join-attempts", {"link": {"token": club.token}}, club.person("test.bir").headers)
    club.clock.advance(3)
    assert late.finish()[0] == 201
    [stored] = join_rows(club.storage, club.pool_id)
    assert (stored["arrived_at"], stored["hold_started_at"]) == (came, came + 3)


def test_a_claim_is_never_stored_with_a_time_that_did_not_come_yet(club):
    """The computer's clock is set back while a claim is on its way through the server."""
    late = SlowRequest(club.client, "/v1/join-attempts", {"link": {"token": club.token}}, club.person("test.bir").headers)
    club.clock.set_back(60)
    now = club.clock.time()
    assert late.finish()[0] == 201
    [stored] = join_rows(club.storage, club.pool_id)
    assert (stored["arrived_at"], stored["hold_started_at"]) == (now, now)


def test_an_invite_that_could_not_be_stored_takes_no_place_of_the_limit(club, monkeypatch):
    def broken(*_arguments, **_options):
        raise RuntimeError("the disk is full")

    with monkeypatch.context() as patch:
        patch.setattr(links, "create", broken)
        for _ in range(joins.NEW_INVITES[0]):
            with pytest.raises(RuntimeError):
                club.captain.post(f"/v1/teams/{club.id}/invite")
    # The old invite is still the live one, and the captain can make a new one.
    assert club.person("test.bir").post("/v1/links/resolve", json={"token": club.token}).status_code == 200
    invite_of(club.client, club.id)


def test_thirty_new_invites_an_hour_for_a_team(served, storage, fake_clock):
    first, second = create_team(served), create_team(served, name="Güney Spor")
    for _ in range(30):
        invite_of(served, first["id"])
        fake_clock.advance(1)
    refused = served.post(f"/v1/teams/{first['id']}/invite")
    assert refusal(refused) == (429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": HOUR - 30, "scope": "INVITES"})
    assert refused.headers["Retry-After"] == str(HOUR - 30)
    # The refused request left the live invite alone, and the other team counts for itself.
    assert served.get(f"/v1/teams/{first['id']}/invite").json()["state"] == "LIVE"
    invite_of(served, second["id"])
    fake_clock.advance(HOUR - 30)
    invite_of(served, first["id"])


# --- the live view ------------------------------------------------------------------------------------------

def test_only_the_captain_opens_the_live_view(club, waiting):
    assert (club.live().status_code, club.live(wait=0).status_code) == (200, 200)
    url = f"/v1/teams/{club.id}/live"
    assert refusal(club.person("test.as0").get(url)) == (403, "CAPTAIN_ONLY", {})
    assert refusal(club.person("test.yabanci").get(url)) == (403, "NOT_A_MEMBER", {})
    assert refusal(club.captain.get(f"/v1/teams/{new_id()}/live")) == (404, "TEAM_NOT_FOUND", {})
    # Without a session the query is not even looked at.
    refused_as(As(club.client, NO_SESSION).get(url, params={"wait": 99}), 401, "AUTH_REQUIRED")
    for query in ({"wait": 16}, {"wait": -1}, {"view": "x" * 201}):
        refused_as(club.live(**query), 422, "VALIDATION_ERROR")

    poll = waiting(club.live, view=club.live().json()["view"], wait=15)
    club.claims("test.bir")
    assert poll.result().json()["seats"]["starter"]["deciding"] == 1


def test_a_poll_without_news_answers_after_its_time(club):
    [holder] = club.claims("test.bir")
    same = holder.poll(view=holder.shown["view"], wait=1)
    assert same["state"] == "HOLDING" and "pollLimited" not in same
    # An unknown view, no view and no wait answer at once.
    for query in ({"view": "W.9"}, {}, {"view": holder.shown["view"], "wait": 0}):
        assert holder.poll(**query)["view"] == holder.shown["view"]


def test_a_poll_over_a_limit_answers_at_once_and_says_so(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock, join=JoinSettings(polls_per_server=0)) as client:
        club = Club(client, storage, fake_clock)
        [holder] = club.claims("test.bir")
        answers = (holder.caller.get(holder.url, params={"view": holder.shown["view"]}),
                   club.live(view=club.live().json()["view"]))
        for answer in answers:
            assert (answer.status_code, answer.headers["Retry-After"], answer.json()["pollLimited"]) == (200, "1", True)


def test_a_session_that_ended_during_the_wait_gets_no_answer(club, waiting):
    holder, second = club.claims("test.bir", "test.iki")
    polls = [waiting(second.caller.get, second.url, params={"view": second.shown["view"]}),
             waiting(club.live, view=club.live().json()["view"])]
    for username in ("test.iki", OWNER):
        execute(club.storage, "DELETE FROM sessions WHERE user_id=?", user_id_of(club.storage, username))
        club.queue.sessions.evict_user(user_id_of(club.storage, username))
    holder.decide("REJECT")
    for poll in polls:
        refused_as(poll.result(), 401, "AUTH_REQUIRED")


def test_two_phones_of_one_person_wait_side_by_side(club, waiting):
    """A new poll ends an older one of the same phone only. Two phones that woke each other would ask without a pause."""
    _holder, second = club.claims("test.bir", "test.iki")
    polls = [waiting(phone.get, second.url, params={"view": second.shown["view"], "wait": 15})
             for phone in (second.caller, another_phone(club, "test.iki"))]
    assert second.caller.delete(second.url).status_code == 204
    # Neither of them answered before there was something to tell.
    assert [poll.result(timeout=10).json()["state"] for poll in polls] == ["LEFT", "LEFT"]


def test_the_waiting_polls_of_an_account_count_together(served, storage, fake_clock, waiting):
    """One person with an open attempt in three teams, on two phones. The limit is four polls for the person and not
    for each attempt."""
    attempts = [Club(served, storage, fake_clock).claims("test.bir")[0] for _ in range(3)]
    phones = [attempts[0].caller, another_phone(attempts[0].club, "test.bir")]
    polls = [waiting(phone.get, attempt.url, params={"view": attempt.shown["view"], "wait": 15})
             for attempt in attempts[:2] for phone in phones]
    fifth = phones[0].get(attempts[2].url, params={"view": attempts[2].shown["view"], "wait": 1}).json()
    assert (fifth.get("pollLimited"), fifth["state"]) == (True, "HOLDING")
    for attempt in attempts[:2]:
        assert attempt.decide("REJECT").status_code == 200
    assert [poll.result(timeout=10).json()["state"] for poll in polls] == ["REJECTED"] * 4


def test_a_poll_whose_team_is_deleted_learns_that_it_is_gone(club, waiting):
    holder, second = club.claims("test.bir", "test.iki")
    polls = [*(waiting(person.caller.get, person.url, params={"view": person.shown["view"], "wait": 15})
               for person in (holder, second)), waiting(club.live, view=club.live().json()["view"], wait=15)]
    assert club.captain.delete(f"/v1/teams/{club.id}").status_code == 204
    assert [refusal(poll.result(timeout=10)) for poll in polls] == [
        (404, "ATTEMPT_NOT_FOUND", {}), (404, "ATTEMPT_NOT_FOUND", {}), (404, "TEAM_NOT_FOUND", {})]


def test_a_logout_ends_a_waiting_poll_with_401(club, waiting):
    """A logout wakes nobody. The phone that logged out learns it when its poll would have answered: with the next news,
    or when the time of the poll is over. The other phone of the same person goes on."""
    holder, second = club.claims("test.bir", "test.iki")
    phones = {name: another_phone(club, name) for name in ("test.bir", "test.iki")}

    def poll(caller, joiner, wait=15):
        return waiting(caller.get, joiner.url, params={"view": joiner.shown["view"], "wait": wait})

    no_news = poll(holder.caller, holder, wait=1)
    ended, goes_on = poll(second.caller, second), poll(phones["test.iki"], second)
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    for caller in (holder.caller, second.caller, club.captain):
        assert caller.post("/v1/auth/logout").status_code == 204
    refused_as(no_news.result(timeout=10), 401, "AUTH_REQUIRED")
    assert not any(poll.done() for poll in (ended, goes_on, captains))

    given_back = phones["test.bir"].post(f"{holder.url}/decision", json={"decision": "REJECT"})
    assert given_back.json()["state"] == "REJECTED"
    for poll in (ended, captains):
        refused_as(poll.result(timeout=10), 401, "AUTH_REQUIRED")
    assert goes_on.result(timeout=10).json()["state"] == "OFFERED"


def test_a_poll_trusts_no_session_beyond_its_end(club):
    """The server remembers the session of a poll for a minute. This one ends before that minute does."""
    [holder] = club.claims("test.bir")
    phone = another_phone(club, "test.bir", seconds=30)
    assert phone.get(holder.url).status_code == 200
    club.clock.advance(29)
    assert phone.get(holder.url).status_code == 200
    club.clock.advance(1)
    refused_as(phone.get(holder.url), 401, "AUTH_REQUIRED")


def test_a_session_that_ends_while_a_poll_reads_it_is_not_remembered(club, monkeypatch):
    [holder] = club.claims("test.bir")
    phone = another_phone(club, "test.bir")
    read = accounts.signed_in

    def ends_after_the_read(*arguments):
        user = read(*arguments)
        # The person logs out at this moment. The logout reads its session too, so it gets the function back.
        monkeypatch.setattr(accounts, "signed_in", read)
        assert phone.post("/v1/auth/logout").status_code == 204
        return user

    monkeypatch.setattr(accounts, "signed_in", ends_after_the_read)
    # The poll looks for the session once more before it answers. The first read left nothing behind that says yes.
    refused_as(phone.get(holder.url), 401, "AUTH_REQUIRED")


def test_a_transfer_ends_the_former_captains_waiting_live_view(club, waiting):
    """The captaincy moves while the view of the former captain waits. Nothing else happens, and the view ends at once."""
    holder, second = club.claims("test.bir", "test.iki")
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    joiners = waiting(second.poll, view=second.shown["view"], wait=15)
    heir, heir_id = club.person("test.as0"), user_id_of(club.storage, "test.as0")
    assert club.captain.post(f"/v1/teams/{club.id}/captain", json={"userId": heir_id}).status_code == 200
    assert refusal(captains.result(timeout=5)) == (403, "CAPTAIN_ONLY", {})
    assert refusal(club.live()) == (403, "CAPTAIN_ONLY", {})
    # The new captain sees the same people deciding and waiting. For them nothing changed, so nobody woke them.
    live = heir.get(f"/v1/teams/{club.id}/live").json()
    assert (live["seats"]["starter"]["deciding"], live["seats"]["waiting"], live["invite"]["state"]) == (1, 1, "LIVE")
    assert not joiners.done()
    holder.decide("REJECT")
    assert joiners.result(timeout=10)["state"] == "OFFERED"


def test_a_captain_who_handed_the_team_over_gets_no_live_view(club, waiting):
    # The server showed the pool to the old captain a moment ago and has it in memory.
    poll = waiting(club.live, view=club.live().json()["view"])
    for username, role in ((OWNER, "MEMBER"), ("test.as0", "CAPTAIN")):
        execute(club.storage, "UPDATE memberships SET role=? WHERE team_id=? AND user_id=?", role, club.id,
                user_id_of(club.storage, username))
    club.claims("test.bir")
    refused_as(poll.result(), 403, "CAPTAIN_ONLY")
    refused_as(club.live(), 403, "CAPTAIN_ONLY")
    assert club.person("test.as0").get(f"/v1/teams/{club.id}/live").status_code == 200


# --- every refusal with its details -------------------------------------------------------------------------

def test_a_claim_is_refused_with_what_the_phone_has_to_say(served, storage):
    club = Club(served, storage, None, free=2)
    member, blocked = club.person("test.as0"), club.person("test.engelli")
    execute(storage, "INSERT INTO pool_blocks(pool_id, user_id, created_at) VALUES(?,?,?)", club.pool_id,
            user_id_of(storage, "test.engelli"), accounts.iso(accounts.now()))
    match = seed_open_match(storage, "test.duzenleyen")
    match_link = seed_link(storage, match["pool_id"], created_by=match["organiser_id"])
    assert refusal(claim(member, club.token)) == (409, "ALREADY_MEMBER", {"kind": "TEAM_INVITE", "teamId": club.id})
    assert refusal(claim(club.person("test.duzenleyen"), match_link["token"])) == (
        409, "ALREADY_MEMBER", {"kind": "OPEN_MATCH", "matchId": match["match_id"]})
    assert refusal(claim(blocked, club.token)) == (403, "JOIN_BLOCKED", {})
    assert refusal(claim(member, "unknown")) == (404, "LINK_NOT_FOUND", {})


def test_a_link_that_nobody_joins_by_is_the_wrong_kind(served, storage):
    match = seed_open_match(storage, "test.duzenleyen")
    execute(storage, "INSERT INTO share_links(token_hash, kind, match_id, created_at, expires_at) VALUES(?,?,?,?,?)",
            accounts.digest("a-match-request"), "MATCH_REQUEST", match["match_id"], accounts.iso(accounts.now()),
            accounts.now().timestamp() - 1)
    # Whether it is closed does not matter: it leads to no seat.
    for caller in (served, As(served, NO_SESSION)):
        assert refusal(caller.post("/v1/links/resolve", json={"token": "a-match-request"})) == (422, "WRONG_LINK_KIND", {})
    assert refusal(claim(served, "a-match-request")) == (422, "WRONG_LINK_KIND", {})


def test_a_link_of_a_match_says_whether_its_day_is_over(served, storage):
    past, coming = (seed_open_match(storage, organiser, played_on=day)
                    for organiser, day in (("test.dun", "2026-11-16"), ("test.yarin", "2026-11-18")))
    for match, over in ((past, True), (coming, False)):
        link = seed_link(storage, match["pool_id"], created_by=match["organiser_id"], closed="CLOSED")
        assert refusal(claim(served, link["token"])) == (
            410, "LINK_CLOSED", {"reason": "CLOSED", "kind": "OPEN_MATCH", "matchDayPassed": over})


def test_nobody_waits_in_more_than_three_places(served, storage):
    caller = as_account(served, storage, "test.bir")
    tokens = []
    for number in range(4):
        match = seed_open_match(storage, f"test.duzenleyen{number}")
        tokens.append(seed_link(storage, match["pool_id"], created_by=match["organiser_id"])["token"])
    assert [claim(caller, token).status_code for token in tokens[:3]] == [201, 201, 201]
    assert refusal(claim(caller, tokens[3])) == (409, "ATTEMPT_LIMIT", {"limit": 3})


def fill_up(storage, username, kind):
    """Give the account as many seats as one may have in teams (or open matches)."""
    session_for(storage, username)
    user_id, moment = user_id_of(storage, username), accounts.iso(accounts.now())
    with closing(sqlite3.connect(storage / "volleystat.sqlite3")) as db, db:
        for number in range(kind.limit):
            of = f"{kind.kind}-{number}"
            if kind is seats.TEAM:
                db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,?,?,?)", (of, of, f"T{number}", moment))
                db.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,?,'MEMBER','STARTER',?)",
                           (of, user_id, moment))
            else:
                db.execute("INSERT INTO matches(id, home_team, away_team, played_on, status)"
                           " VALUES(?,'A Tarafı','B Tarafı','2026-12-01','OPEN_MATCH')", (of,))
                db.execute("INSERT INTO open_matches(match_id, created_at) VALUES(?,?)", (of, moment))
                db.execute("INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                           " VALUES(?,?,'STARTER','A',?)", (of, user_id, moment))


@pytest.mark.parametrize("kind, refused", [
    (seats.TEAM, (409, "TEAM_LIMIT_REACHED", {"scope": "MEMBER", "limit": 20})),
    (seats.OPEN_MATCH, (409, "OPEN_MATCH_LIMIT", {"scope": "JOINED", "limit": 10})),
], ids=["team", "open match"])
def test_the_limits_of_seats_meet_the_claim_and_the_accept(club, kind, refused):
    storage = club.storage
    if kind is seats.TEAM:
        token, pool_id = club.token, club.pool_id
    else:
        match = seed_open_match(storage, "test.duzenleyen")
        token, pool_id = seed_link(storage, match["pool_id"], created_by=match["organiser_id"])["token"], match["pool_id"]
    fill_up(storage, "test.dolu", kind)
    assert refusal(claim(club.person("test.dolu"), token)) == refused

    # The limit is reached while the person decides. The refusal gives the seat away, so it stays in the database.
    late = club.person("test.gec")
    attempt = claim(late, token).json()
    kind_limit, kind.limit = kind.limit, 0
    try:
        answer = late.post(f"/v1/join-attempts/{attempt['id']}/decision", json={"decision": "ACCEPT"})
    finally:
        kind.limit = kind_limit
    assert refusal(answer) == (refused[0], refused[1], {**refused[2], "limit": 0})
    [stored] = join_rows(storage, pool_id)
    assert (stored["state"], stored["reason"]) == ("CLOSED", "LIMIT")
    assert late.get(f"/v1/join-attempts/{attempt['id']}").json()["outcome"]["decidedHere"] is True


def test_a_queue_of_200_is_full(club):
    club.claims("test.bir", "test.iki")
    execute(club.storage, "WITH RECURSIVE person(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM person WHERE n < 199)"
                          " INSERT INTO users(id, username, display_name, password_hash, created_at, password_changed_at,"
                          " signup_via) SELECT 'p' || n, 'p' || n, 'p', 'x', '', '', 'INVITE' FROM person")
    execute(club.storage, "INSERT INTO join_attempts(id, pool_id, user_id, state, queue_no, link_hash, arrived_at, seen_at,"
                          " due_at, opened_session) SELECT 'a' || u.id, a.pool_id, u.id, 'WAITING', a.queue_no + u.rowid,"
                          " a.link_hash, a.arrived_at, a.seen_at, a.due_at, 'x' FROM users u, join_attempts a"
                          " WHERE u.username LIKE 'p%' AND a.state='WAITING'")
    assert refusal(claim(club.person("test.uc"), club.token)) == (409, "QUEUE_FULL", {"waiting": 200})


def test_an_attempt_belongs_to_its_person(club):
    [holder] = club.claims("test.bir")
    other = club.person("test.yabanci")
    before = join_rows(club.storage, club.pool_id)
    for attempt_id, refused in ((holder.id, (403, "NOT_YOUR_ATTEMPT", {})), (new_id(), (404, "ATTEMPT_NOT_FOUND", {}))):
        url = f"/v1/join-attempts/{attempt_id}"
        for answer in (other.get(url), other.post(f"{url}/ack"), other.delete(url),
                       other.post(f"{url}/decision", json={"decision": "REJECT"})):
            assert refusal(answer) == refused
    assert join_rows(club.storage, club.pool_id) == before


@pytest.mark.parametrize("state", ["WAITING", "HOLDING", "REJECTED", "JOINED"])
def test_a_deleted_account_leaves_no_attempt_to_ask_for(club, cheap_hashing, state):
    """Another account that has the id of an attempt is told that the attempt is somebody else's. After the deletion of
    the account nobody is told anything, also not from the memory of the server, where a closed attempt stays for a while."""
    session_for(club.storage, "test.giden", password=PASSWORD)
    people = club.claims(*(("test.bir", "test.giden") if state == "WAITING" else ("test.giden",)))
    going = people[-1]
    if state in ("REJECTED", "JOINED"):
        going.decide({"REJECTED": "REJECT", "JOINED": "ACCEPT"}[state])
    assert going.poll()["state"] == state and club.queue.attempt(going.id) is not None
    other = club.person("test.yabanci")
    assert refusal(other.get(going.url)) == (403, "NOT_YOUR_ATTEMPT", {})

    assert delete_account(going.caller).status_code == 204
    assert club.queue.attempt(going.id) is None
    club.clock.advance(1)  # Five requests a second are all that one attempt may see.
    for answer in (other.get(going.url), other.post(f"{going.url}/ack"), other.delete(going.url),
                   other.post(f"{going.url}/decision", json={"decision": "ACCEPT"})):
        assert refusal(answer) == (404, "ATTEMPT_NOT_FOUND", {})
    assert [row["user_id"] for row in join_rows(club.storage, club.pool_id)] == [
        user_id_of(club.storage, person.username) for person in people[:-1]]
    # The account is gone, so its phone is logged out. That comes before any word about the attempt.
    refused_as(going.caller.get(going.url), 401, "AUTH_REQUIRED")


def test_an_ack_and_a_decision_need_the_right_state(club):
    holder, second = club.claims("test.bir", "test.iki")
    assert refusal(second.ack()) == (409, "NOT_OFFERED", {"state": "WAITING"})
    assert refusal(second.decide("ACCEPT")) == (409, "NOT_DECIDING", {"state": "WAITING"})
    assert holder.ack().json()["state"] == "HOLDING"
    # The phone's countdown is ahead of the server's. The seat stays until the ten seconds are over here too.
    assert holder.decide("TIMEOUT").json()["state"] == "HOLDING"
    holder.decide("REJECT")
    assert refusal(second.decide("REJECT")) == (409, "NOT_DECIDING", {"state": "OFFERED"})
    assert refusal(holder.ack()) == (409, "ATTEMPT_CLOSED", {"state": "REJECTED", "reason": None})
    assert refusal(holder.decide("TIMEOUT")) == (409, "ATTEMPT_CLOSED", {"state": "REJECTED", "reason": None})
    club.clock.advance(1)  # Five requests a second are all that one attempt may see.
    assert holder.decide("REJECT").status_code == 200


def test_the_end_of_the_countdown_gives_the_seat_away_at_once(club):
    """The report left the phone in time and its body took longer than the ten seconds. It protects no decision: it says
    that none comes."""
    holder, second = club.claims("test.bir", "test.iki")
    club.clock.advance(9.5)
    report = slow_decision(holder, "TIMEOUT")
    club.clock.advance(0.6)
    status, answer = report.finish()
    assert (status, answer["state"], answer["reason"]) == (200, "EXPIRED", "TIME_UP")
    assert second.poll()["state"] == "OFFERED"


def test_refusals_that_write_keep_their_writes(club):
    """An ack or an ACCEPT that came too late ends the attempt before the clock does. The answer is a refusal, and the
    end of the attempt and the offer to the next person stay."""
    holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    club.clock.advance(12.5)
    assert refusal(holder.decide("ACCEPT")) == (409, "ATTEMPT_CLOSED", {
        "state": "EXPIRED", "reason": "NO_DECISION", "lateAccept": True, "acceptArrivedInTime": False})
    assert (holder.stored()["state"], holder.stored()["late_accept_at"]) == ("EXPIRED", club.clock.time())
    assert holder.poll()["outcome"] == {"decidedHere": None, "lateAccept": True, "acceptArrivedInTime": False}
    assert second.stored()["state"] == "OFFERED"

    club.clock.advance(8)
    assert refusal(second.ack()) == (409, "ATTEMPT_CLOSED", {"state": "SKIPPED", "reason": None, "offerWindowS": 8})
    assert (second.stored()["state"], third.stored()["state"]) == ("SKIPPED", "OFFERED")

    # An ACCEPT on an attempt that is over is remembered, the first one only.
    club.clock.advance(1)
    first = club.clock.time()
    for _ in range(2):
        assert refusal(second.decide("ACCEPT")) == (409, "ATTEMPT_CLOSED", {
            "state": "SKIPPED", "reason": None, "offerWindowS": 8, "lateAccept": False, "acceptArrivedInTime": False})
        club.clock.advance(1)
    assert second.stored()["late_accept_at"] == first


def test_the_bodies_are_checked_after_the_session(club):
    [holder] = club.claims("test.bir")
    strangers = [As(club.client, NO_SESSION), As(club.client, bearer("made-up"))]
    decision, ack = f"{holder.url}/decision", f"{holder.url}/ack"
    refused = [
        ("/v1/join-attempts", None, ["body"]), ("/v1/join-attempts", [], ["body"]),
        ("/v1/join-attempts", {}, ["body.link"]), ("/v1/join-attempts", {"link": {}}, ["body.link"]),
        ("/v1/join-attempts", {"link": {"token": "a", "code": "b"}}, ["body.link"]),
        ("/v1/join-attempts", {"link": {"token": "a" * 101}}, ["body.link.token"]),
        ("/v1/join-attempts", {"link": {"token": "a"}, "seat": "STARTER"}, ["body.seat"]),
        (decision, None, ["body"]), (decision, {}, ["body.decision"]), (decision, {"decision": "accept"}, ["body.decision"]),
        (decision, {"decision": "ACCEPT", "seat": "STARTER"}, ["body.seat"]), (ack, {"seat": "STARTER"}, ["body.seat"]),
    ]
    for url, body, fields in refused:
        for nobody in strangers:
            refused_as(nobody.post(url, json=body), 401, "AUTH_REQUIRED")
        error = refused_as(holder.caller.post(url, json=body), 422, "VALIDATION_ERROR")
        assert [field["location"] for field in error["details"]["fields"]] == fields, (url, body)
        club.clock.advance(0.5)
    for url in (f"/v1/teams/{club.id}/invite", "/v1/links/resolve"):
        refused_as(club.captain.post(url, json={"seat": "STARTER"}), 422, "VALIDATION_ERROR")
    assert holder.poll()["state"] == "HOLDING"


def test_five_requests_a_second(club):
    [holder] = club.claims("test.bir")
    too_fast = (429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": 1, "scope": "RATE"})
    assert [holder.ack().status_code for _ in range(6)] == [200] * 5 + [429]
    assert refusal(holder.decide("ACCEPT")) == too_fast
    assert refusal(holder.caller.delete(holder.url)) == too_fast
    # Claims count for the person and not for an attempt. The first one of this second made the attempt.
    answers = [claim(holder.caller, club.token) for _ in range(5)]
    assert [answer.status_code for answer in answers] == [200] * 4 + [429]
    assert refusal(answers[-1]) == too_fast and answers[-1].headers["Retry-After"] == "1"
    assert claim(club.person("test.iki"), club.token).status_code == 201
    club.clock.advance(1)
    assert holder.decide("ACCEPT").json()["state"] == "JOINED"


def test_the_claims_of_all_phones_of_a_person_count_together(club):
    """A second session of the account gets no five claims of its own."""
    first, second = club.person("test.bir"), another_phone(club, "test.bir")
    answers = [claim(phone, club.token) for phone in (first, second, first, second, second)]
    assert [answer.status_code for answer in answers] == [201] + [200] * 4
    for phone in (first, second):
        assert refusal(claim(phone, club.token)) == (
            429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": 1, "scope": "RATE"})
    club.clock.advance(1)
    assert claim(second, club.token).status_code == 200


def test_a_decision_whose_body_never_comes_is_let_go(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock, join=JoinSettings(protect_max=0.05)) as client:
        [holder] = Club(client, storage, fake_clock).claims("test.bir")
        status, answer = slow_decision(holder, "ACCEPT").finish(send_body=False)
        assert (status, answer["error"]["code"], answer["error"]["details"]) == (408, "BODY_TIMEOUT", {})


# --- codes that do not exist --------------------------------------------------------------------------------

def wrong_code(number) -> str:
    """A code of the right form that no link has."""
    return "".join("ABCDEFGHJK"[int(digit)] for digit in f"{number:08d}")


def test_ten_wrong_codes_lock_the_code_entry_of_that_account_only(club, fake_clock):
    caller, other = club.person("test.bir"), club.person("test.iki")
    for number in range(10):
        # Resolve and claim count together.
        if number % 2:
            answer = caller.post("/v1/links/resolve", json={"code": wrong_code(number)})
        else:
            answer = caller.post("/v1/join-attempts", json={"link": {"code": wrong_code(number)}})
        assert refusal(answer) == (404, "LINK_NOT_FOUND", {})
        fake_clock.advance(1)
    right = {"code": club.invite["code"]}
    locked = (429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": HOUR - 10, "scope": "ACCOUNT_CODE"})
    for answer in (caller.post("/v1/links/resolve", json=right), caller.post("/v1/join-attempts", json={"link": right})):
        assert refusal(answer) == locked and answer.headers["Retry-After"] == str(HOUR - 10)
    # The link itself works, and so does the code for everybody else.
    assert caller.post("/v1/links/resolve", json={"token": club.token}).status_code == 200
    assert other.post("/v1/links/resolve", json=right).status_code == 200
    fake_clock.advance(HOUR - 10)
    assert caller.post("/v1/links/resolve", json=right).status_code == 200


def test_thirty_wrong_codes_at_once_give_at_most_ten_answers(club):
    caller = club.person("test.bir")
    with ThreadPoolExecutor(30) as threads:
        answers = list(threads.map(lambda number: caller.post("/v1/links/resolve", json={"code": wrong_code(number)}),
                                   range(30)))
    codes = [answer.status_code for answer in answers]
    assert codes.count(404) <= 10 and codes.count(404) + codes.count(429) == 30, codes


def test_a_renewed_code_answers_410_eleven_times_and_the_new_code_still_works(club):
    new = invite_of(club.client, club.id)
    caller = club.person("test.bir")
    for _ in range(11):
        assert refusal(caller.post("/v1/links/resolve", json={"code": club.invite["code"]})) == (
            410, "LINK_CLOSED", {"reason": "RENEWED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    assert caller.post("/v1/links/resolve", json={"code": new["code"]}).status_code == 200


def test_the_anonymous_breaker_leaves_sessions_and_tokens_alone(club, fake_clock):
    limit, window, scope = joins.ANONYMOUS_CODES
    assert (limit, window) == (1000, 600)
    limiter, at = club.client.app.state.limiter, fake_clock.time()
    nobody, right = As(club.client, NO_SESSION), {"code": club.invite["code"]}
    # The guesses of others: all but one of them, and then the last one through the route.
    for _ in range(limit - 1):
        assert limiter.reserve("code:anon:global", limit, window, scope, at) is None
    assert nobody.post("/v1/links/resolve", json=right).status_code == 200
    assert refusal(nobody.post("/v1/links/resolve", json={"code": wrong_code(1)})) == (404, "LINK_NOT_FOUND", {})
    refused = (429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": 600, "scope": "CODE_GLOBAL"})
    assert refusal(nobody.post("/v1/links/resolve", json=right)) == refused
    assert nobody.post("/v1/links/resolve", json={"token": club.token}).status_code == 200
    assert club.person("test.bir").post("/v1/links/resolve", json=right).status_code == 200
    fake_clock.advance(600)
    assert nobody.post("/v1/links/resolve", json=right).status_code == 200


def test_a_made_up_session_takes_no_place_among_the_writers(club, monkeypatch):
    [holder] = club.claims("test.bir")
    writes = []
    held = club.queue.connect.lock.held
    monkeypatch.setattr(club.queue.connect.lock, "held", lambda *arguments: writes.append(arguments) or held(*arguments))
    made_up = As(club.client, bearer("made-up"))
    for answer in (claim(made_up, club.token), made_up.post(f"{holder.url}/ack"), made_up.delete(holder.url),
                   made_up.post(f"{holder.url}/decision", json={"decision": "ACCEPT"})):
        refused_as(answer, 401, "AUTH_REQUIRED")
    assert writes == []
    holder.poll()
    assert holder.ack().status_code == 200 and len(writes) == 1


# --- the threads of the server ------------------------------------------------------------------------------

def test_a_running_server_gives_the_seat_on_without_any_request(storage):
    """Every other test here takes the steps of the clock itself. This one starts the server as it runs: when a hold
    ends, nobody sends a request, and the person behind it gets the seat from the server's own clock."""
    with serve(storage, "none", start_worker=True) as client:
        holder, second = Club(client, storage, None).claims("test.bir", "test.iki")
        assert second.shown["state"] == "WAITING"
        # The time of the hold is over, without a wait of twelve seconds.
        execute(storage, "UPDATE join_attempts SET expires_at=1, grace_until=1, due_at=1 WHERE id=?", holder.id)
        assert second.poll(view=second.shown["view"], wait=15)["state"] == "OFFERED"
        assert (holder.stored()["state"], holder.stored()["reason"]) == ("EXPIRED", "NO_DECISION")
        # The beat runs beside the clock: a pause of this server would be noticed.
        assert client.app.state.queue._beat is not None


# --- a new start of the server ------------------------------------------------------------------------------

def test_an_accept_after_a_restart_answers_the_joined_attempt(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        club = Club(client, storage, fake_clock, free=2)
        holder, second = club.claims("test.bir", "test.iki")
        assert holder.decide("ACCEPT").json()["state"] == "JOINED"
    # The answer was lost on the way. The phone sends the same again, to a server that remembers nobody.
    with serve(storage, "none", clock=fake_clock) as client:
        club.client = client
        for person in (holder, second):
            person.caller.client = client
        assert client.app.state.queue.attempt(second.id) is not None, "the start publishes the pools with open attempts"
        again = holder.decide("ACCEPT")
        assert (again.status_code, again.json()["state"], again.json()["seat"]) == (200, "JOINED", "STARTER")
        # Much later the memory holds the attempt no longer, and the answer still comes.
        fake_clock.advance(700)
        client.app.state.queue.prune(fake_clock.time())
        assert client.app.state.queue.attempt(holder.id) is None
        assert holder.poll()["view"] == "C.JOINED.-"
        assert holder.decide("ACCEPT").json()["state"] == "JOINED"
        assert client.app.state.queue.attempt(holder.id) is None


def test_the_first_poll_after_a_restart_reads_the_pool_once(storage, fake_clock, monkeypatch):
    with serve(storage, "none", clock=fake_clock) as client:
        club = Club(client, storage, fake_clock)
        [holder] = club.claims("test.bir")
        holder.decide("REJECT")
    with serve(storage, "none", clock=fake_clock) as client:
        club.client = club.captain = holder.caller.client = client
        session = {"Authorization": f"Bearer {session_for(storage)}"}
        assert client.app.state.queue.known(club.pool_id) is None
        assert holder.poll()["state"] == "REJECTED"
        assert client.app.state.queue.known(club.pool_id) is not None
        assert client.get(f"/v1/teams/{club.id}/live", headers=session).status_code == 200
        # From here on neither poll opens a connection.
        opened = []
        real = sqlite3.connect
        monkeypatch.setattr(sqlite3, "connect", lambda *a, **k: opened.append(a) or real(*a, **k))
        assert holder.poll()["state"] == "REJECTED"
        assert client.get(f"/v1/teams/{club.id}/live", headers=session).status_code == 200
        assert opened == []
