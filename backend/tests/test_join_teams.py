"""What the routes of a team do to the people who join it (docs/API_V1.md, section 10; ADR-0120): the invite that comes
with a new team, the seat that a leave, a removal or the end of an account frees, the invite that a removal renews, whom
that keeps out, and the end of a team.

Every request goes through the app. The clock is moved by hand and the server runs without its threads, so nothing
settles a pool but the request a test sends. The teams and the people are made up.
"""
import json
import logging
import re
from dataclasses import dataclass

import pytest

from app import access, accounts, deletion, joins, links, seats
from app.db import new_id
from tests.helpers import (
    NO_SESSION, OWNER, As, as_account, bearer, claim, create_team, execute, invite_of, rows, seed_member, user_id_of,
)
from tests.test_access import refused_as, snapshot
from tests.test_join_routes import (  # noqa: F401 (served, club and waiting are fixtures)
    Club, club, refusal, served, slow_decision, waiting,
)
from tests.test_match_delete import (  # noqa: F401 (cheap_hashing is a fixture)
    PASSWORD, cheap_hashing, delete_account, deleting_account,
)
from tests.webp_fixtures import LARGE, SMALL, b64

DAY = 24 * 3600
# What a Team answer says about the invite, and what only the answer that makes an invite adds to the whole of it.
STATE = {"state", "closedReason", "expiresAt"}
ONCE = {"token", "code", "url"}


def url_of(club, *parts):
    return "/".join([f"/v1/teams/{club.id}", *parts])


def remove(caller, club, username, **query):
    """The caller ends the membership of `username`: a removal, or a leave of the caller's own."""
    return caller.delete(url_of(club, "members", user_id_of(club.storage, username)), params=query)


def links_of(club):
    return rows(club.storage, "SELECT * FROM share_links WHERE pool_id=? ORDER BY rowid", club.pool_id)


def resolved(caller, **reference):
    return caller.post("/v1/links/resolve", json=reference)


def end_account(club, username):
    """The person deletes the account, as the route asks for it: with the password."""
    execute(club.storage, "UPDATE users SET password_hash=? WHERE username=?", accounts.hash_password(PASSWORD), username)
    return delete_account(club.person(username))


@dataclass(frozen=True)
class Answer:
    """One answer of the server, and what was asked."""
    method: str
    path: str
    status: int
    headers: bytes
    body: bytes


@pytest.fixture
def answers(served, monkeypatch) -> list[Answer]:
    """Every answer that the server gives in the test, in order."""
    given, send = [], served.request

    def request(method, url, **options):
        response = send(method, url, **options)
        given.append(Answer(method, response.url.path, response.status_code, repr(response.headers.raw).encode(),
                            response.content))
        return response

    # Every caller of a test, also one of another account, goes through this method of the client.
    monkeypatch.setattr(served, "request", request)
    return given


# --- the invite that comes with a team --------------------------------------------------------------------------

def test_a_new_team_comes_with_an_invite_that_works(served, storage):
    team = create_team(served, name="Kuzey Spor", substituteSeats=1)
    invite = team["invite"]
    assert {key: value for key, value in invite.items() if key not in ("token", "code")} == {
        "kind": "TEAM_INVITE", "state": "LIVE", "closedReason": None, "expiresAt": "2026-11-24T12:00:00Z",
        "seats": {"starter": {"seats": 6, "taken": 1, "left": 5, "deciding": 0},
                  "substitute": {"seats": 1, "taken": 0, "left": 1, "deciding": 0}},
        "signupLimitReached": None, "url": None}
    [stored] = rows(storage, "SELECT * FROM share_links")
    assert (stored["pool_id"], stored["team_id"], stored["created_by"]) == (
        team["poolId"], team["id"], team["members"][0]["userId"])
    # Both ways into the team lead to a seat, and the captain sees the invite as its own route shows it.
    assert claim(as_account(served, storage, "test.bir"), invite["token"]).status_code == 201
    by_code = as_account(served, storage, "test.iki").post("/v1/join-attempts", json={"link": {"code": invite["code"]}})
    assert by_code.json()["state"] == "HOLDING"
    assert set(served.get(f"/v1/teams/{team['id']}/invite").json()) == invite.keys() - ONCE


def test_a_team_whose_invite_can_not_be_made_does_not_exist(served, storage, monkeypatch):
    def broken(*_arguments, **_options):
        raise RuntimeError("the disk is full")

    before = snapshot(storage)
    with monkeypatch.context() as patch:
        patch.setattr(links, "create", broken)
        for _ in range(3):
            with pytest.raises(RuntimeError):
                served.put(f"/v1/teams/{new_id()}", json={"name": "Yarım Kalan"})
    assert snapshot(storage) == before
    # None of them took a place of the three teams a day.
    for number in range(3):
        create_team(served, name=f"Takım {number + 1}")


def test_a_repeated_creation_shows_the_invite_of_now_to_the_captain_only(club):
    club.clock.advance(1)
    repeated = club.captain.put(url_of(club), json={"name": "Başka Ad"})
    assert repeated.status_code == 200
    assert repeated.json()["invite"] == {"state": "LIVE", "closedReason": None, "expiresAt": "2026-11-24T12:00:00Z"}
    member = club.person("test.as0").put(url_of(club), json={"name": "Başka Ad"})
    assert (member.status_code, member.json()["invite"]) == (200, None)
    # The two invites are the one of the creation and the one that the test made after it.
    assert [link["closed_reason"] for link in links_of(club)] == ["RENEWED", None]


# --- what a Team answer shows -----------------------------------------------------------------------------------

def team_answers(club, caller):
    """The team in every answer that a read gives the caller."""
    return [caller.get(url_of(club)).json(), *caller.get("/v1/teams").json()["teams"], *caller.get("/v1/me").json()["teams"]]


def test_a_team_answer_counts_the_people_who_decide_and_wait(club):
    club.captain.put(url_of(club, "seats"), json={"substituteSeats": 1})
    club.claims("test.bir", "test.iki", "test.uc", "test.dort")
    captains, members = team_answers(club, club.captain), team_answers(club, club.person("test.as0"))
    assert len(captains) == len(members) == 3
    for team in (*captains, *members):
        assert team["seats"]["starter"] == {"seats": 6, "taken": 5, "left": 1, "deciding": 1}
        assert team["seats"]["substitute"] == {"seats": 1, "taken": 0, "left": 1, "deciding": 1}
    assert [team["seats"]["waiting"] for team in captains] == [2] * 3
    # How many people wait is for the captain, like the invite.
    assert [(team["seats"]["waiting"], team["invite"]) for team in members] == [(None, None)] * 3


@pytest.mark.parametrize("end", ["CLOSED", "EXPIRED", "FULL"])
def test_a_team_answer_says_why_the_invite_ended(club, end):
    if end == "CLOSED":
        assert club.captain.delete(url_of(club, "invite")).status_code == 204
    elif end == "EXPIRED":
        # Nothing closed the invite yet. Its time is over all the same.
        club.clock.advance(7 * DAY)
    else:
        [joiner] = club.claims("test.bir")
        assert joiner.decide("ACCEPT").json()["state"] == "JOINED"
    ended = {"state": "CLOSED", "closedReason": end, "expiresAt": "2026-11-24T12:00:00Z"}
    assert [team["invite"] for team in team_answers(club, club.captain)] == [ended] * 3
    # The next write settles the pool, and the live view says the same.
    assert see_joins(club).status_code == 204
    assert club.live().json()["invite"] == ended


def test_a_team_of_an_earlier_server_shows_no_invite(club):
    execute(club.storage, "DELETE FROM share_links")
    assert [team["invite"] for team in team_answers(club, club.captain)] == [None] * 3


# --- a freed seat -----------------------------------------------------------------------------------------------

@pytest.mark.parametrize("seat", ["STARTER", "SUBSTITUTE"])
@pytest.mark.parametrize("how", ["leave", "remove"])
def test_a_freed_seat_goes_to_the_head_of_the_queue_with_its_type(served, storage, fake_clock, waiting, how, seat):
    club = Club(served, storage, fake_clock)
    assert club.captain.put(url_of(club, "seats"), json={"substituteSeats": 1}).status_code == 200
    seed_member(storage, club.id, "test.yedek", seat="SUBSTITUTE")
    _holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    polls = [waiting(person.poll, view=person.shown["view"], wait=15) for person in (second, third)]
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    gone = "test.as0" if seat == "STARTER" else "test.yedek"

    answer = remove(club.person(gone) if how == "leave" else club.captain, club, gone)
    assert (answer.status_code, answer.content) == (204, b"")
    offered, behind = (poll.result(timeout=10) for poll in polls)
    assert (offered["state"], offered["seat"], offered["offer"]) == ("OFFERED", seat, {"remainingMs": 8000})
    assert (behind["state"], behind["queue"]) == ("WAITING", {"ahead": 0})
    kind = seat.lower()
    assert captains.result(timeout=10).json()["seats"][kind]["taken"] == (4 if seat == "STARTER" else 0)
    # The invite is the same one as before.
    assert club.captain.get(url_of(club)).json()["invite"]["state"] == "LIVE"
    assert resolved(club.person("test.dort"), token=club.token).status_code == 200
    # Who left may come back, and who was removed may not. The seat went to somebody else in both cases.
    back = claim(club.person(gone), club.token)
    if how == "leave":
        assert (back.status_code, back.json()["queue"]) == (201, {"ahead": 1})
    else:
        assert refusal(back) == (403, "JOIN_BLOCKED", {})


@pytest.mark.parametrize("who, seat", [("member", "STARTER"), ("member", "SUBSTITUTE"), ("captain", "STARTER")])
def test_a_seat_that_an_account_deletion_frees_goes_to_the_head_of_the_queue_with_its_type(
        served, storage, fake_clock, waiting, cheap_hashing, who, seat):
    club = Club(served, storage, fake_clock)
    assert club.captain.put(url_of(club, "seats"), json={"substituteSeats": 1}).status_code == 200
    seed_member(storage, club.id, "test.yedek", seat="SUBSTITUTE")
    holder, second, third = club.claims("test.bir", "test.iki", "test.uc")
    polls = [waiting(person.poll, view=person.shown["view"], wait=15) for person in (second, third)]
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)

    gone = OWNER if who == "captain" else {"STARTER": "test.as1", "SUBSTITUTE": "test.yedek"}[seat]
    assert end_account(club, gone).status_code == 204
    offered, behind = (poll.result(timeout=10) for poll in polls)
    assert (offered["state"], offered["seat"], offered["offer"]) == ("OFFERED", seat, {"remainingMs": 8000})
    assert (behind["state"], behind["queue"]) == ("WAITING", {"ahead": 0})
    assert holder.poll()["state"] == "HOLDING"
    if who == "captain":
        # The phone is logged out. The member who joined first is the captain now, of the same people and the same invite.
        refused_as(captains.result(timeout=10), 401, "AUTH_REQUIRED")
        live = club.person("test.as0").get(url_of(club, "live")).json()
    else:
        live = captains.result(timeout=10).json()
    counts = [tuple(live["seats"][kind][name] for name in ("taken", "left", "deciding")) for kind in ("starter", "substitute")]
    assert counts == ([(4, 2, 2), (1, 0, 0)] if seat == "STARTER" else [(5, 1, 1), (0, 1, 1)])
    assert (live["seats"]["waiting"], live["invite"]["state"]) == (1, "LIVE")


def test_the_place_of_a_deleted_account_goes_to_the_people_behind_it(club, waiting, cheap_hashing):
    """Nobody in this scene has a seat of the team. They wait, are offered the seat or decide on it."""
    holder, second, third, fourth = club.claims("test.bir", "test.iki", "test.uc", "test.dort")

    def after_the_end_of(person, *behind):
        polls = [waiting(each.poll, view=each.shown["view"], wait=15) for each in behind]
        state = person.poll()["state"]
        assert end_account(club, person.username).status_code == 204
        return state, [poll.result(timeout=10)["view"].split(".")[:2] for poll in polls]

    until = str(round((club.clock.time() + 8) * 1000))
    assert after_the_end_of(second, third, fourth) == ("WAITING", [["W", "0"], ["W", "1"]])
    assert after_the_end_of(holder, third, fourth) == ("HOLDING", [["O", until], ["W", "0"]])
    assert after_the_end_of(third, fourth) == ("OFFERED", [["O", until]])
    assert fourth.ack().json()["state"] == "HOLDING"
    assert fourth.decide("ACCEPT").json()["state"] == "JOINED"


def test_a_seat_that_nobody_waits_for_stays_free_and_opens_no_closed_invite_again(club):
    [joiner] = club.claims("test.bir")
    assert joiner.decide("ACCEPT").json()["state"] == "JOINED"
    assert remove(club.captain, club, "test.as0").status_code == 204
    assert club.live().json()["seats"]["starter"] == {"seats": 6, "taken": 5, "left": 1, "deciding": 0}
    assert remove(club.person("test.as1"), club, "test.as1").status_code == 204
    assert club.live().json()["seats"]["starter"]["taken"] == 4
    assert club.captain.get(url_of(club)).json()["invite"]["closedReason"] == "FULL"
    assert refusal(claim(club.person("test.iki"), club.token))[1:] == (
        "LINK_CLOSED", {"reason": "FULL", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})


# --- a removal that renews the invite ---------------------------------------------------------------------------

def test_a_removal_can_renew_the_invite(club, waiting):
    holder, second = club.claims("test.bir", "test.iki")
    polls = [waiting(person.poll, view=person.shown["view"], wait=15) for person in (holder, second)]
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    club.clock.advance(1)

    removed = remove(club.captain, club, "test.as0", renewInvite="true")
    assert removed.status_code == 200, removed.text
    assert removed.json().keys() == {"invite"}
    invite = removed.json()["invite"]
    assert invite.keys() == club.invite.keys()
    assert (invite["state"], invite["expiresAt"], invite["url"]) == ("LIVE", "2026-11-24T12:00:01Z", None)
    assert invite["seats"]["starter"] == {"seats": 6, "taken": 4, "left": 2, "deciding": 0}
    # Everybody who came through the old invite loses the place with it, and comes back through the new one.
    assert [poll.result(timeout=10)["reason"] for poll in polls] == ["LINK_RENEWED"] * 2
    assert captains.result(timeout=10).json()["invite"]["expiresAt"] == invite["expiresAt"]
    nobody = As(club.client, NO_SESSION)
    for old in ({"token": club.token}, {"code": club.invite["code"]}):
        assert refusal(resolved(nobody, **old)) == (410, "LINK_CLOSED", {
            "reason": "RENEWED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    assert resolved(nobody, code=invite["code"]).status_code == 200
    assert claim(holder.caller, invite["token"]).json()["state"] == "HOLDING"
    # The account that the captain removed stays outside with either of them.
    assert refusal(claim(club.person("test.as0"), club.token))[1] == "LINK_CLOSED"
    assert refusal(claim(club.person("test.as0"), invite["token"])) == (403, "JOIN_BLOCKED", {})


def test_a_removal_makes_an_invite_where_none_is_live(club):
    [joiner] = club.claims("test.bir")
    assert joiner.decide("ACCEPT").json()["state"] == "JOINED"
    # The team was full, so its invite closed. The removed member's seat is free now.
    invite = remove(club.captain, club, "test.as0", renewInvite="true").json()["invite"]
    assert claim(club.person("test.iki"), invite["token"]).json()["state"] == "HOLDING"
    # The first invite came with the team and was renewed by the second one.
    assert [link["closed_reason"] for link in links_of(club)] == ["RENEWED", "FULL", None]


@pytest.mark.parametrize("paused", [False, True])
def test_a_removal_renews_an_invite_whose_time_is_over(club, paused):
    """Nobody closed the old invite yet. After a pause of the server the recovery does it, on the same way into the
    database, so the route finds no live invite there."""
    club.claims("test.bir")
    if paused:
        club.queue.beat()
    club.clock.advance(8 * DAY)
    invite = remove(club.captain, club, "test.as0", renewInvite="true").json()["invite"]
    assert (invite["state"], invite["expiresAt"]) == ("LIVE", "2026-12-02T12:00:00Z")
    assert [link["closed_reason"] for link in links_of(club)] == ["RENEWED", "EXPIRED", None]
    assert club.live().json()["invite"] == {key: invite[key] for key in STATE}


def test_a_renewal_counts_from_the_arrival_of_the_removal(club, monkeypatch):
    """The removal waited three seconds in the server. Whoever accepted before it came still joins."""
    [holder] = club.claims("test.bir")
    decision = slow_decision(holder, "ACCEPT")
    club.clock.advance(1)
    came, check = club.clock.time(), access.require_member

    def slow(*arguments):
        club.clock.advance(3)
        return check(*arguments)

    # The first thing that the route does with the team. It reads the time after it.
    monkeypatch.setattr(access, "require_member", slow)
    assert remove(club.captain, club, "test.as0", renewInvite="true").status_code == 200
    assert links_of(club)[1]["closed_at"] == came
    assert holder.poll()["state"] == "HOLDING"
    status, answer = decision.finish()
    assert (status, answer["state"]) == (200, "JOINED")


@pytest.mark.parametrize("how", ["a removal", "a new invite", "a closed invite"])
def test_an_invite_never_ends_later_than_now(club, monkeypatch, how):
    """The clock of the computer is set back while the request is in the server, so the request arrived later than now.
    The end of the invite must not lie ahead: whoever decides before that moment would still join."""
    check = access.require_member

    def set_back(*arguments):
        club.clock.set_back(5)
        return check(*arguments)

    monkeypatch.setattr(access, "require_member", set_back)
    if how == "a removal":
        ended = remove(club.captain, club, "test.as0", renewInvite="true")
    elif how == "a new invite":
        ended = club.captain.post(url_of(club, "invite"), json={})
    else:
        ended = club.captain.delete(url_of(club, "invite"))
    assert ended.status_code in (200, 201, 204), ended.text
    assert links_of(club)[1]["closed_at"] == club.clock.time()


def test_a_renewal_with_a_removal_takes_no_place_of_the_limit(served, storage, fake_clock):
    club = Club(served, storage, fake_clock, free=4)
    for _ in range(joins.NEW_INVITES[0] - 1):
        invite_of(served, club.id)
    refused_as(served.post(url_of(club, "invite")), 429, "TOO_MANY_ATTEMPTS")
    assert remove(served, club, "test.as0", renewInvite="true").status_code == 200


def test_a_leave_renews_nothing(club):
    member, before = club.person("test.as0"), links_of(club)
    left = remove(member, club, "test.as0", renewInvite="true")
    assert (left.status_code, left.content) == (204, b"")
    assert links_of(club) == before
    assert claim(member, club.token).status_code == 201


def test_a_refused_removal_leaves_the_invite_alone(club):
    before = snapshot(club.storage)
    member = club.person("test.as0")
    for caller, username, refused in ((member, "test.as1", (403, "CAPTAIN_ONLY", {})),
                                      (club.captain, "test.disarida", (404, "MEMBER_NOT_FOUND", {}))):
        club.person(username)
        assert refusal(remove(caller, club, username, renewInvite="true")) == refused
    refused_as(remove(club.captain, club, "test.as0", renewInvite="belki"), 422, "VALIDATION_ERROR")
    after = snapshot(club.storage)
    for table in before[0].keys() - {"users", "sessions"}:
        assert after[0][table] == before[0][table], table


# --- whom a new invite keeps out --------------------------------------------------------------------------------

def register(club, username, display_name, link=None):
    """Somebody without a session opens an account, through this link or without one."""
    body = {"username": username, "displayName": display_name, "password": PASSWORD, **({} if link is None else {"link": link})}
    return As(club.client, NO_SESSION).post("/v1/auth/register", json=body)


class Account:
    """An account that a person opened through the server, signed in, and what an answer can name it by."""

    def __init__(self, club, username, display_name, link=None):
        opened = register(club, username, display_name, link)
        assert opened.status_code == 201, opened.text
        self.club, self.username = club, username
        self.id = opened.json()["user"]["id"]
        self.names = [name.encode() for name in (self.id, username, display_name)]
        self.caller = As(club.client, bearer(opened.json()["session"]["token"]))

    def joins(self, token) -> str:
        """Claim a seat and take it. Returns the state after the two."""
        attempt = claim(self.caller, token)
        assert attempt.json()["state"] == "HOLDING", attempt.text
        return self.caller.post(f"/v1/join-attempts/{attempt.json()['id']}/decision", json={"decision": "ACCEPT"}).json()["state"]

    def named_in(self, answer) -> bool:
        return any(name in answer.body for name in self.names)


def nobody_is_told(answers, first, second) -> None:
    """No answer names both accounts, so none says that they belong to one person. Each of them stands in some."""
    assert any(map(first.named_in, answers)) and any(map(second.named_in, answers))
    both = [(answer.method, answer.path) for answer in answers if first.named_in(answer) and second.named_in(answer)]
    assert both == []


def test_a_removed_person_comes_back_with_a_new_account_while_the_old_link_lives(
        served, storage, fake_clock, cheap_hashing, answers):
    """A block holds one account and not the person. The person still has the message with the invite, and the invite
    opens a second account. For the server that is somebody else."""
    club = Club(served, storage, fake_clock, free=2)
    old = {"token": club.token}
    first = Account(club, "ilk.hesap", "İlk Ad", old)
    assert first.joins(club.token) == "JOINED"
    removed = remove(club.captain, club, first.username)
    assert (removed.status_code, removed.content) == (204, b"")
    assert refusal(claim(first.caller, club.token)) == (403, "JOIN_BLOCKED", {})

    fake_clock.advance(DAY)
    second = Account(club, "ikinci.hesap", "İkinci Ad", old)
    assert resolved(second.caller, **old).json()["me"] == {"member": False, "blocked": False, "attempt": None}
    assert second.joins(club.token) == "JOINED"
    for caller in (club.captain, second.caller):
        members = caller.get(url_of(club)).json()["members"]
        assert (second.id in [member["userId"] for member in members], len(members)) == (True, 5)
    blocked = club.captain.get(url_of(club, "blocks")).json()["blocked"]
    assert [entry["userId"] for entry in blocked] == [first.id]
    assert club.live().json()["newJoins"] == 1
    nobody_is_told(answers, first, second)


def test_a_renewed_link_keeps_the_new_account_of_a_removed_person_out(
        served, storage, fake_clock, cheap_hashing, answers):
    """The captain removes the same person and renews the invite with it. Now the message that the person has leads
    nowhere: not to a new account, and not into the team with an account that was opened in another way."""
    club = Club(served, storage, fake_clock, free=2)
    first = Account(club, "ilk.hesap", "İlk Ad", {"token": club.token})
    assert first.joins(club.token) == "JOINED"
    # The person was faster than the captain: another account came through the invite and waits for a seat already.
    others = club.claims("test.bir", "test.iki")
    early = Account(club, "erken.hesap", "Erken Ad", {"code": club.invite["code"]})
    waits = claim(early.caller, club.token).json()
    assert waits["state"] == "WAITING"

    removed = remove(club.captain, club, first.username, renewInvite="true")
    assert removed.status_code == 200, removed.text
    new = removed.json()["invite"]["token"]
    # Everybody who came through the old invite and has no seat yet loses the place, this account too.
    ended = [person.poll() for person in others] + [early.caller.get(f"/v1/join-attempts/{waits['id']}").json()]
    assert [(attempt["state"], attempt["reason"]) for attempt in ended] == [("CLOSED", "LINK_RENEWED")] * 3

    closed = (410, "LINK_CLOSED", {"reason": "RENEWED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    for old in ({"token": club.token}, {"code": club.invite["code"]}):
        assert refusal(register(club, "ikinci.hesap", "İkinci Ad", old)) == closed
    # Everybody may open an account without a link. It does not lead into the team either.
    second = Account(club, "ikinci.hesap", "İkinci Ad")
    for old in ({"token": club.token}, {"code": club.invite["code"]}):
        for account in (second, early):
            assert refusal(account.caller.post("/v1/join-attempts", json={"link": old})) == closed
            assert refusal(resolved(account.caller, **old)) == closed
    # The first account stays outside, whatever link it has.
    assert refusal(claim(first.caller, club.token)) == closed
    assert refusal(claim(first.caller, new)) == (403, "JOIN_BLOCKED", {})
    assert {first.id, second.id, early.id}.isdisjoint(
        member["userId"] for member in club.captain.get(url_of(club)).json()["members"])
    # The others come back through the new invite.
    assert claim(others[0].caller, new).json()["state"] == "HOLDING"
    blocked = club.captain.get(url_of(club, "blocks")).json()["blocked"]
    assert [entry["userId"] for entry in blocked] == [first.id]
    assert club.live().json()["seats"]["waiting"] == 0
    nobody_is_told(answers, first, second)
    nobody_is_told(answers, first, early)


# --- the token and the code of an invite ------------------------------------------------------------------------

def test_token_and_code_leave_the_server_only_when_an_invite_is_made(
        served, storage, fake_clock, waiting, cheap_hashing, answers, caplog, monkeypatch):
    """Whoever has them can join and can open accounts, so the server says them once: when a team is made, when the
    captain asks for a new invite, and when a removal renews it. The test sends every request about a team, a link and
    an attempt, right ones and wrong ones, and looks for both of them and for their digests in all other answers and in
    the log."""
    caplog.set_level(logging.DEBUG)
    club = Club(served, storage, fake_clock, free=2)
    captain, nobody = club.captain, As(served, NO_SESSION)
    member, somebody, removed = (club.person(username) for username in ("test.as0", "test.bakan", "test.as1"))
    # The team came with the first one, and the captain asked for the second one.
    invites = [json.loads(answers[0].body)["invite"], club.invite]

    def everybody_asks(invite):
        """What each caller may read of the team, and what this token and this code say to everybody."""
        for caller in (captain, member, somebody):
            for url in ("/v1/me", "/v1/teams", url_of(club), *(url_of(club, part) for part in ("invite", "live", "blocks"))):
                caller.get(url)
            caller.put(url_of(club), json={"name": "Kuzey Spor"})
        token, code = {"token": invite["token"]}, {"code": invite["code"]}
        for link in (token, code, {**token, **code}, {"token": invite["code"]}, {"token": invite["token"] + "x"}):
            for caller in (nobody, member, somebody):
                resolved(caller, **link)
            for caller in (member, removed):
                assert caller.post("/v1/join-attempts", json={"link": link}).status_code >= 400
            assert register(club, OWNER, "Ad", link).status_code >= 400
        nobody.post("/v1/auth/register", json={"username": "x", "displayName": "Ad", "password": PASSWORD, "link": token,
                                               "operatorCode": invite["code"]})
        fake_clock.advance(1)

    # Two people decide, two wait, one of them leaves, and the polls of their phones wake.
    holder, second, third, fourth = club.claims("test.bir", "test.iki", "test.uc", "test.dort")
    polls = [waiting(club.live, view=club.live().json()["view"], wait=15),
             waiting(third.poll, view=third.shown["view"], wait=15)]
    assert (holder.decide("REJECT").status_code, fourth.ack().status_code) == (200, 409)
    assert (polls[0].result(timeout=10).status_code, polls[1].result(timeout=10)["state"]) == (200, "OFFERED")
    assert fourth.caller.delete(fourth.url).status_code == 204
    assert third.ack().json()["state"] == "HOLDING" and claim(third.caller, club.token).status_code == 200
    assert second.decide("ACCEPT").json()["state"] == "JOINED"
    # A step of the clock that fails is what the server writes into its log about a pool.
    fake_clock.advance(13)
    with monkeypatch.context() as patch:
        patch.setattr(seats, "settle", lambda *_arguments: 1 / 0)
        club.queue.tick()
    assert f"could not settle pool {club.pool_id}" in caplog.text and "ZeroDivisionError" in caplog.text

    invites.append(remove(captain, club, "test.as1", renewInvite="true").json()["invite"])
    for invite in invites:
        everybody_asks(invite)
    invites.append(invite_of(served, club.id))
    everybody_asks(invites[-1])
    assert claim(somebody, invites[-1]["token"]).json()["state"] == "HOLDING"

    # The other routes of the captain. The last one hands the team over.
    owner_id, member_id, removed_id = (user_id_of(storage, username) for username in (OWNER, "test.as0", "test.as1"))
    for method, parts, body in (
            ("PUT", ["settings"], {"name": "Güney Spor", "schedule": None}), ("PUT", ["seats"], {"substituteSeats": 1}),
            ("PUT", ["members", owner_id, "jersey"], {"jersey": 7}), ("PUT", ["logo"], {"large": b64(LARGE), "small": b64(SMALL)}),
            ("GET", ["logo?size=small"], None), ("DELETE", ["logo"], None), ("DELETE", ["blocks", removed_id], None),
            ("POST", ["joins-seen"], {"upTo": "2026-11-17T12:00:00Z"}), ("DELETE", ["invite"], None),
            ("POST", ["captain"], {"userId": member_id})):
        answer = captain.request(method, url_of(club, *parts), json=body)
        assert answer.status_code < 300, (method, parts, answer.text)
    everybody_asks(invites[-1])
    digests = [digest for link in links_of(club) for digest in (link["token_hash"], link["code_hmac"] or link["closed_code_hmac"])]
    assert len(set(digests)) == 2 * len(invites)
    assert member.delete(url_of(club)).status_code == 204
    everybody_asks(invites[-1])

    # Every route about a team, a link or an attempt gave at least one answer that is no refusal.
    routes = {(method.upper(), path) for path, methods in served.app.openapi()["paths"].items() for method in methods
              if path.startswith(("/v1/teams", "/v1/links", "/v1/join-attempts"))} | {("GET", "/v1/me")}
    assert {(method, path) for method, path in routes for answer in answers if answer.status < 300
            and answer.method == method and re.fullmatch(re.sub(r"{\w+}", "[^/]+", path), answer.path)} == routes

    secrets = [secret for invite in invites
               for secret in (invite["token"], invite["code"], f"{invite['code'][:4]}-{invite['code'][4:]}")]
    told = [(answer.method, answer.path, answer.status) for answer in answers
            if any(secret.encode() in answer.headers + answer.body for secret in secrets)]
    assert told == [("PUT", url_of(club), 201), ("POST", url_of(club, "invite"), 201),
                    ("DELETE", url_of(club, "members", removed_id), 200), ("POST", url_of(club, "invite"), 201)]
    # The digests are for the server alone. Not even an answer that makes an invite holds them.
    for digest in digests:
        assert not any(digest.encode() in answer.headers + answer.body for answer in answers)
    for word in (*secrets, *digests):
        assert word not in caplog.text


# --- what the polls of a team learn -----------------------------------------------------------------------------

def set_logo(club):
    return club.captain.put(url_of(club, "logo"), json={"large": b64(LARGE), "small": b64(SMALL)})


def see_joins(club):
    return club.captain.post(url_of(club, "joins-seen"), json={"upTo": accounts.iso(accounts.now())})


def test_a_change_of_the_team_shows_in_the_next_poll(club):
    """The polls are answered from memory, so whatever they show has to get there with the change."""
    [holder] = club.claims("test.bir")

    def shown():
        return holder.poll()["target"]["team"]

    before = shown()
    changed = club.captain.put(url_of(club, "settings"), json={"name": "Güney Spor", "schedule": {"weekday": 2, "time": "20:00"}})
    assert changed.status_code == 200, changed.text
    assert shown() == {**before, "name": "Güney Spor", "schedule": {"weekday": 2, "time": "20:00"}}
    assert set_logo(club).json() == {"logo": {"version": 1}}
    assert shown()["logoVersion"] == 1
    assert club.captain.delete(url_of(club, "logo")).status_code == 204
    assert shown()["logoVersion"] is None


def test_each_setting_alone_shows_in_the_next_poll(club):
    [holder] = club.claims("test.bir")
    for name, schedule in (("Güney Spor", None), ("Güney Spor", {"weekday": 2, "time": "20:00"}),
                           ("Güney Spor", {"weekday": 2, "time": "20:30"}), ("Güney Spor", {"weekday": 3, "time": "20:30"}),
                           ("Batı Spor", {"weekday": 3, "time": "20:30"}), ("Batı Spor", None)):
        changed = club.captain.put(url_of(club, "settings"), json={"name": name, "schedule": schedule})
        assert changed.status_code == 200, changed.text
        team = holder.poll()["target"]["team"]
        assert (team["name"], team["schedule"]) == (name, schedule)


def test_a_request_that_changes_nothing_still_ends_what_is_over(club):
    """The clock of the server did not run yet. Every write of a team leaves its pool as it must be at that moment."""
    captain_id = club.captain.get("/v1/me").json()["user"]["id"]
    for number, (method, part, body) in enumerate((
            ("PUT", "settings", {"name": "Kuzey Spor", "schedule": None}), ("DELETE", "logo", None),
            ("POST", "joins-seen", {"upTo": "2026-11-17T12:00:00Z"}), ("POST", "captain", {"userId": captain_id}))):
        [holder] = club.claims(f"test.aday{number}")
        club.clock.advance(12.5)
        version = club.version()
        answer = club.captain.request(method, url_of(club, part), json=body)
        assert answer.status_code in (200, 204), answer.text
        assert (holder.poll()["state"], holder.shown["reason"], club.version()) == ("EXPIRED", "NO_DECISION", version + 1), part


def test_the_live_view_follows_the_new_members_and_the_captain(club, waiting):
    # The four seeded members joined in the second in which the team was made, so they are not new.
    [joiner] = club.claims("test.bir")
    club.clock.advance(5)
    assert joiner.decide("ACCEPT").json()["state"] == "JOINED"
    before = club.live().json()
    assert before["newJoins"] == 1
    poll = waiting(club.live, view=before["view"], wait=15)
    assert see_joins(club).status_code == 204
    assert poll.result(timeout=10).json()["newJoins"] == 0

    poll = waiting(club.live, view=club.live().json()["view"], wait=15)
    heir = club.person("test.as0")
    moved = club.captain.post(url_of(club, "captain"), json={"userId": user_id_of(club.storage, "test.as0")})
    # The answer is for the former captain, who is a member now.
    assert (moved.status_code, moved.json()["invite"], moved.json()["seats"]["waiting"]) == (200, None, None)
    assert refusal(poll.result(timeout=10)) == (403, "CAPTAIN_ONLY", {})
    assert heir.get(url_of(club, "live")).status_code == 200


def test_what_changes_nothing_moves_no_version(club):
    settings = {"name": "Güney Spor", "schedule": {"weekday": 2, "time": "20:00"}}
    captain_id = club.captain.get("/v1/me").json()["user"]["id"]
    requests = {
        "settings": lambda: club.captain.put(url_of(club, "settings"), json=settings),
        "logo": lambda: set_logo(club),
        "no logo": lambda: club.captain.delete(url_of(club, "logo")),
        "joins seen": lambda: see_joins(club),
    }
    club.clock.advance(1)
    for name, request in requests.items():
        version = club.version()
        assert request().status_code in (200, 204), name
        assert club.version() == version + 1, name
        assert request().status_code in (200, 204), name
        assert club.version() == version + 1, name
    # The captaincy goes to the captain who has it, a jersey is on no poll, and neither is a lifted block.
    version = club.version()
    for answer in (club.captain.post(url_of(club, "captain"), json={"userId": captain_id}),
                   club.captain.put(url_of(club, "members", captain_id, "jersey"), json={"jersey": 7}),
                   club.captain.delete(url_of(club, "blocks", captain_id))):
        assert answer.status_code in (200, 204), answer.text
    assert club.version() == version


# --- the end of a team ------------------------------------------------------------------------------------------

@pytest.mark.parametrize("how", ["delete", "leave"])
def test_the_polls_of_a_deleted_team_learn_that_it_is_gone(served, storage, fake_clock, waiting, how):
    club = Club(served, storage, fake_clock, free=5)
    [holder] = club.claims("test.bir")
    polls = [waiting(holder.caller.get, holder.url, params={"view": holder.shown["view"], "wait": 15}),
             waiting(club.live, view=club.live().json()["view"], wait=15)]
    if how == "delete":
        gone = club.captain.delete(url_of(club))
    else:
        # The captain alone deletes the team by leaving. The switch for the invite has no team left to work on.
        gone = remove(club.captain, club, OWNER, renewInvite="true")
    assert (gone.status_code, gone.content) == (204, b"")
    assert [refusal(poll.result(timeout=10)) for poll in polls] == [
        (404, "ATTEMPT_NOT_FOUND", {}), (404, "TEAM_NOT_FOUND", {})]
    assert refusal(holder.caller.get(holder.url)) == (404, "ATTEMPT_NOT_FOUND", {})
    # No message leads to the team any more, not even as a closed one.
    assert refusal(resolved(holder.caller, token=club.token)) == (404, "LINK_NOT_FOUND", {})
    assert rows(storage, "SELECT * FROM share_links") == rows(storage, "SELECT * FROM join_attempts") == []

    # A team that is made again under the same id is another one, and the live view shows that one.
    again = create_team(served, team_id=club.id, substituteSeats=3)
    assert club.live().json()["seats"]["substitute"]["seats"] == 3
    assert claim(holder.caller, again["invite"]["token"]).status_code == 201
    assert club.live().json()["seats"]["starter"]["deciding"] == 1


def test_a_captain_alone_who_deletes_the_account_ends_the_queue_of_the_team(
        served, storage, fake_clock, waiting, cheap_hashing):
    """Nobody else is in the team, so it goes with the account. The people who came through its invite learn it, and the
    server keeps nothing of the team in its memory."""
    club = Club(served, storage, fake_clock, free=5)
    people = club.claims("test.bir", "test.iki", "test.uc", "test.dort", "test.bes", "test.alti")
    assert [person.shown["state"] for person in people] == ["HOLDING"] * 5 + ["WAITING"]
    polls = [waiting(person.caller.get, person.url, params={"view": person.shown["view"], "wait": 15})
             for person in (people[0], people[-1])]
    captains = waiting(club.live, view=club.live().json()["view"], wait=15)
    assert end_account(club, OWNER).status_code == 204
    assert [refusal(poll.result(timeout=10)) for poll in polls] == [(404, "ATTEMPT_NOT_FOUND", {})] * 2
    refused_as(captains.result(timeout=10), 401, "AUTH_REQUIRED")
    assert club.queue.known(club.pool_id) is None and club.queue.pool_of_team(club.id) is None
    assert refusal(people[1].caller.get(people[1].url)) == (404, "ATTEMPT_NOT_FOUND", {})
    assert refusal(claim(people[1].caller, club.token)) == (404, "LINK_NOT_FOUND", {})
    # The clock has nothing left to settle, and nobody holds a place that would count against the limit of three.
    club.queue.tick()
    assert rows(storage, "SELECT * FROM join_attempts") == rows(storage, "SELECT * FROM seat_pools") == []


def test_a_captain_who_deletes_the_account_leaves_the_invite_open(storage, cheap_hashing):
    with deleting_account(storage) as (client, user_id):
        team = create_team(client)
        seed_member(storage, team["id"], "test.varis")
        [link] = rows(storage, "SELECT * FROM share_links")
        assert link["created_by"] == user_id
        assert delete_account(client).status_code == 204
        # The link names its creator no longer. Everything else of it stays, and the new captain sees it.
        assert rows(storage, "SELECT * FROM share_links") == [{**link, "created_by": None}]
        heir = as_account(client, storage, "test.varis")
        assert heir.get(f"/v1/teams/{team['id']}").json()["invite"]["state"] == "LIVE"
        assert claim(as_account(client, storage, "test.bir"), team["invite"]["token"]).status_code == 201


def test_an_account_deletion_names_the_pools_that_went_with_it(client, storage):
    """Only the captain who is alone in a team takes the team along. The other pools live on."""
    alone, second = create_team(client, name="Yalnız"), create_team(client, name="Yalnız İki")
    handed = create_team(client, name="Devredilen")
    seed_member(storage, handed["id"], "test.varis")
    with client.app.state.queue.connect(write=True) as db:
        gone = deletion.hand_over_or_delete_teams(db, user_id_of(storage), accounts.iso(accounts.now()))
    assert gone == [alone["poolId"], second["poolId"]]
    assert [row["id"] for row in rows(storage, "SELECT id FROM seat_pools")] == [handed["poolId"]]
