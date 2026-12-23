"""The shapes of the answers about joining: an attempt, the captain's live view, a resolved link and an invite.

Most of them are built from a pool that the test states, on a clock that stands still. Teams and people are made up.
"""
import base64
import dataclasses
import re
from collections import Counter

import pytest

from app import joins, links
from app.jointypes import AttemptView, LinkView, Snapshot
from app.seats import STARTER, SUBSTITUTE
from tests.helpers import (
    OWNER, as_account, claim, create_team, execute, invite_of, rows, seed_link, seed_member, seed_open_match, serve,
    user_id_of,
)

NOW, ARRIVED = 1_800_000_000.0, 5000.0
PHONE, TABLET = "a" * 16, "b" * 16
LINK = "1" * 64


class StandingClock:
    """The answer is built 0.25 s after the request arrived."""

    def time(self):
        return NOW

    def monotonic(self):
        return ARRIVED + 0.25


def attempt(state, name="own", **columns):
    given = {"id": name, "pool_id": "pool", "user_id": f"user-{name}", "state": state, "reason": None, "seat": None,
             "queue_no": 1, "link_hash": LINK, "offered_at": None, "offer_deadline": None, "expires_at": None,
             "grace_until": None, "decided_session": None, "late_accept_at": None, "closed_at": None, **columns}
    return AttemptView(**given)


OFFERED = attempt("OFFERED", seat=SUBSTITUTE, offered_at=NOW - 1.5, offer_deadline=NOW + 6.5)
HOLDING = attempt("HOLDING", seat=STARTER, expires_at=NOW + 7.25, grace_until=NOW + 9.25)
HOLDING_BESIDE = attempt("HOLDING", "beside", seat=SUBSTITUTE, expires_at=NOW + 3.0, grace_until=NOW + 5.0)
CLOSED = {"expires_at": NOW - 4.0, "grace_until": NOW - 2.0, "closed_at": NOW - 1.0}


def pool(*attempts, seats=(6, 2), holders=(6, 1), link=LinkView(LINK, "LIVE", None, NOW + 1000.0)):
    """A pool with these attempts, in the order of its queue."""
    deciding = Counter(each.seat for each in attempts if each.state in ("OFFERED", "HOLDING"))
    return Snapshot(
        pool_id="pool", kind="TEAM", version=7, seats=dict(zip((STARTER, SUBSTITUTE), seats)),
        holders=dict(zip((STARTER, SUBSTITUTE), holders)),
        deciding={seat: deciding[seat] for seat in (STARTER, SUBSTITUTE)},
        waiting=tuple(each.id for each in attempts if each.state == "WAITING"),
        attempts={each.id: each for each in attempts},
        open_people=frozenset(each.user_id for each in attempts if each.closed_at is None), link=link,
        target={"kind": "TEAM", "poolId": "pool", "team": {"id": "team", "name": "Kuzey Spor", "tag": "KZY1",
                                                           "logoVersion": None, "schedule": None}},
        team_id="team", captain_id="captain", new_joins=2)


def payload(snapshot, own, session=PHONE):
    return joins.attempt_payload(snapshot, own, session, ARRIVED, StandingClock())


# --- the attempt --------------------------------------------------------------------------------------------

def test_a_waiting_attempt_shows_its_place_and_no_seat():
    first, own = attempt("WAITING", "first"), attempt("WAITING", queue_no=2)
    snapshot = pool(HOLDING_BESIDE, first, own, attempt("WAITING", "last", queue_no=3))
    assert payload(snapshot, own) == {
        "id": "own", "state": "WAITING", "reason": None, "seat": None, "target": snapshot.target,
        "seats": {"starter": {"seats": 6, "taken": 6, "left": 0, "deciding": 0},
                  "substitute": {"seats": 2, "taken": 1, "left": 1, "deciding": 1}},
        "queue": {"ahead": 1}, "offer": None, "decision": None, "outcome": None, "link": {"live": True},
        "view": "W.1.0-1.L", "waitedMs": 250, "serverTime": 1_800_000_000_000}


def test_an_offer_and_a_hold_show_their_seat_and_the_time_that_is_left():
    offered = payload(pool(OFFERED), OFFERED)
    assert (offered["seat"], offered["offer"], offered["decision"], offered["queue"]) == (
        SUBSTITUTE, {"remainingMs": 6500}, None, None)
    holding = payload(pool(HOLDING), HOLDING)
    # The ten seconds of the person, not the two that the server waits longer.
    assert (holding["seat"], holding["offer"], holding["decision"], holding["queue"]) == (
        STARTER, None, {"remainingMs": 7250}, None)


def test_the_time_that_is_left_is_never_below_zero():
    # The clock closes an attempt up to a moment after its time, and a hold stays through its grace.
    late = dataclasses.replace(HOLDING, expires_at=NOW - 0.75)
    assert payload(pool(late), late)["decision"] == {"remainingMs": 0}
    late = dataclasses.replace(OFFERED, offer_deadline=NOW - 0.1)
    assert payload(pool(late), late)["offer"] == {"remainingMs": 0}


@pytest.mark.parametrize("link, live", [
    (LinkView(LINK, "LIVE", None, NOW + 1.0), True),
    (LinkView(LINK, "CLOSED", "FULL", NOW + 1.0), False),
    (LinkView("2" * 64, "LIVE", None, NOW + 1.0), False),
    (None, False),
])
def test_the_link_is_live_only_while_it_is_the_one_of_the_attempt(link, live):
    assert payload(pool(HOLDING, link=link), HOLDING)["link"] == {"live": live}


@pytest.mark.parametrize("columns, outcome", [
    ({"state": "JOINED", "seat": STARTER, "decided_session": PHONE}, (True, False, False)),
    ({"state": "JOINED", "seat": STARTER, "decided_session": TABLET}, (False, False, False)),
    ({"state": "REJECTED", "seat": STARTER, "decided_session": TABLET}, (False, False, False)),
    ({"state": "LEFT", "decided_session": PHONE}, (True, False, False)),
    ({"state": "DROPPED"}, (None, False, False)),
    # Nobody accepted, or the ACCEPT came after the deadline that closed the attempt, or before it.
    ({"state": "EXPIRED", "reason": "NO_DECISION"}, (None, False, False)),
    ({"state": "EXPIRED", "reason": "NO_DECISION", "late_accept_at": NOW - 2.0}, (None, True, False)),
    ({"state": "EXPIRED", "reason": "NO_DECISION", "late_accept_at": NOW - 2.1}, (None, False, True)),
    # An early countdown closed this one at the end of the ten seconds, so the grace no longer counts.
    ({"state": "EXPIRED", "reason": "TIME_UP", "late_accept_at": NOW - 3.0}, (None, True, False)),
    ({"state": "EXPIRED", "reason": "TIME_UP", "late_accept_at": NOW - 4.1}, (None, False, True)),
    # These did not end with a deadline.
    ({"state": "CLOSED", "reason": "LINK_RENEWED", "late_accept_at": NOW}, (None, False, False)),
    ({"state": "CLOSED", "reason": "FULL"}, (None, False, False)),
    ({"state": "CLOSED", "reason": "LIMIT", "seat": STARTER, "decided_session": PHONE}, (True, False, False)),
])
def test_the_outcome_of_each_end(columns, outcome):
    own = attempt(**{**CLOSED, **columns})
    shown = payload(pool(own), own)
    assert shown["outcome"] == dict(zip(("decidedHere", "lateAccept", "acceptArrivedInTime"), outcome))
    assert (shown["queue"], shown["offer"], shown["decision"]) == (None, None, None)
    assert (shown["state"], shown["reason"], shown["seat"]) == (own.state, own.reason, own.seat)


def test_a_skipped_offer_says_how_long_it_was_open():
    # A recovery gave the offer new time, so it was open for longer than an offer usually is.
    own = attempt("SKIPPED", seat=STARTER, offered_at=NOW - 13.0, offer_deadline=NOW - 1.0, closed_at=NOW - 0.9)
    assert payload(pool(own), own)["outcome"] == {"decidedHere": None, "lateAccept": False, "acceptArrivedInTime": False,
                                                  "offerWindowS": 12}


# --- the tags -----------------------------------------------------------------------------------------------

def test_the_tags_name_what_the_person_sees():
    waiting = attempt("WAITING")
    assert joins.view_tag(pool(waiting, holders=(4, 2)), waiting) == "W.0.2-0.L"
    assert joins.view_tag(pool(waiting, link=None), waiting) == "W.0.0-1.X"
    assert joins.view_tag(pool(OFFERED), OFFERED) == "O.1800000006500.B"
    assert joins.view_tag(pool(HOLDING), HOLDING) == "H.1800000007250.S"
    joined = attempt("JOINED", seat=STARTER, closed_at=NOW)
    assert joins.view_tag(pool(joined), joined) == "C.JOINED.-"
    ended = attempt("CLOSED", reason="LINK_RENEWED", closed_at=NOW)
    assert joins.view_tag(pool(ended), ended) == "C.CLOSED.LINK_RENEWED"


def test_a_change_that_the_person_does_not_see_keeps_the_tag():
    own = attempt("WAITING")
    before = pool(HOLDING_BESIDE, own)
    # A person who claims behind, a hold that became an offer, and the numbers of the captain.
    after = dataclasses.replace(pool(dataclasses.replace(HOLDING_BESIDE, expires_at=NOW + 9.0), own,
                                     attempt("WAITING", "behind", queue_no=2)), version=8, new_joins=5)
    assert joins.view_tag(before, own) == joins.view_tag(after, own)
    assert joins.view_tag(before, HOLDING_BESIDE) != joins.view_tag(after, after.attempts["beside"])


def test_the_live_view_counts_and_names_nobody():
    snapshot = pool(HOLDING_BESIDE, attempt("WAITING", "first"), attempt("WAITING", "second"))
    shown = joins.live_payload(snapshot, ARRIVED, StandingClock())
    assert shown == {
        "seats": {"starter": {"seats": 6, "taken": 6, "left": 0, "deciding": 0},
                  "substitute": {"seats": 2, "taken": 1, "left": 1, "deciding": 1}, "waiting": 2},
        "invite": {"state": "LIVE", "closedReason": None, "expiresAt": "2027-01-15T08:16:40Z"}, "newJoins": 2,
        "view": joins.live_tag(snapshot), "waitedMs": 250, "serverTime": 1_800_000_000_000}
    assert re.fullmatch("[0-9a-f]{16}", shown["view"])


def test_the_live_tag_follows_every_number_and_the_invite():
    own = attempt("WAITING")
    base = pool(HOLDING_BESIDE, own)
    others = [
        pool(HOLDING_BESIDE, own, attempt("WAITING", "behind")), pool(own), pool(HOLDING_BESIDE, own, holders=(5, 1)),
        pool(HOLDING_BESIDE, own, seats=(6, 3)), pool(HOLDING_BESIDE, own, link=None),
        pool(HOLDING_BESIDE, own, link=LinkView(LINK, "CLOSED", "CLOSED", NOW + 1000.0)),
        # A renewed invite looks the same but for its end.
        pool(HOLDING_BESIDE, own, link=LinkView("2" * 64, "LIVE", None, NOW + 2000.0)),
        dataclasses.replace(base, new_joins=3)]
    tags = {joins.live_tag(snapshot) for snapshot in (base, *others)}
    assert len(tags) == len(others) + 1
    # Which seat somebody decides on shows, and who decides does not.
    same = pool(dataclasses.replace(HOLDING_BESIDE, id="another", user_id="another", expires_at=NOW + 9.0), own)
    assert joins.live_tag(same) == joins.live_tag(base)


def test_a_team_without_an_invite_shows_none():
    assert joins.live_payload(pool(link=None), ARRIVED, StandingClock())["invite"] is None


# --- through the routes -------------------------------------------------------------------------------------

def pool_id_of(storage, team_id):
    return rows(storage, "SELECT id FROM seat_pools WHERE team_id=?", team_id)[0]["id"]


@pytest.fixture
def served(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        yield client


def test_no_join_answer_carries_a_logo_and_each_stays_below_two_kilobytes(served, storage):
    # The longest values a person can give, in letters of two bytes, and logos of the largest size.
    team = create_team(served, name="Ş" * 40, schedule={"weekday": 7, "time": "21:30"})
    for number in range(4):
        seed_member(storage, team["id"], f"as{number}")
    small, large = bytes(range(256)) * 32, b"\x01" * 36 * 1024
    execute(storage, "UPDATE teams SET logo=?, logo_small=?, logo_version=41 WHERE id=?", large, small, team["id"])
    invite = invite_of(served, team["id"])
    holder, waiting = as_account(served, storage, "test.bir"), as_account(served, storage, "test.iki")
    assert served.put(f"/v1/teams/{team['id']}/seats", json={"substituteSeats": 0}).status_code == 200
    first, second = claim(holder, invite["token"]), claim(waiting, invite["token"])
    assert [answer.json()["state"] for answer in (first, second)] == ["HOLDING", "WAITING"]
    own = f"/v1/join-attempts/{first.json()['id']}"
    answers = {
        "claim": first, "second claim": second, "live view": served.get(f"/v1/teams/{team['id']}/live"),
        "poll": waiting.get(f"/v1/join-attempts/{second.json()['id']}"), "ack": holder.post(f"{own}/ack"),
        "decision": holder.post(f"{own}/decision", json={"decision": "ACCEPT"}), "closed": holder.get(own),
        "invite": served.get(f"/v1/teams/{team['id']}/invite"),
    }
    encoded = base64.b64encode(small)
    for name, answer in answers.items():
        assert answer.status_code in (200, 201), (name, answer.text)
        assert len(answer.content) < 2048, (name, len(answer.content))
        assert encoded[:24] not in answer.content, name
    assert first.json()["target"]["team"]["logoVersion"] == 41


def test_times_of_a_link_are_text_and_times_of_a_person_are_milliseconds(served, storage, fake_clock):
    team = create_team(served)
    invite = invite_of(served, team["id"])
    assert invite["expiresAt"] == "2026-11-24T12:00:00Z" and "signupLimitUntil" not in invite
    own = as_account(served, storage, "test.bir")
    assert own.post("/v1/links/resolve", json={"token": invite["token"]}).json()["expiresAt"] == "2026-11-24T12:00:00Z"
    assert served.get(f"/v1/teams/{team['id']}/live").json()["invite"]["expiresAt"] == "2026-11-24T12:00:00Z"
    attempt_id = claim(own, invite["token"]).json()["id"]
    fake_clock.advance(2.5)
    shown = own.get(f"/v1/join-attempts/{attempt_id}").json()
    assert shown["decision"] == {"remainingMs": 7500} and shown["waitedMs"] == 0
    assert shown["serverTime"] == round(fake_clock.time() * 1000)


def test_the_invite_says_until_when_its_creator_opens_no_account(served, storage, fake_clock):
    team = create_team(served)
    captain = user_id_of(storage, OWNER)
    invite_of(served, team["id"])
    execute(storage, "WITH RECURSIVE signup(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM signup WHERE n + 1 < ?)"
                     " INSERT INTO link_signups(creator_id, user_id, at) SELECT ?, 'new' || n, ? + n FROM signup",
            links.SIGNUPS_PER_CREATOR, captain, fake_clock.time() - 3600.0)
    shown = served.get(f"/v1/teams/{team['id']}/invite").json()
    assert (shown["signupLimitReached"], shown["signupLimitUntil"]) == ("CREATOR", "2026-11-24T11:00:00Z")
    assert shown["state"] == "LIVE" and shown["expiresAt"] == "2026-11-24T12:00:00Z"


def test_no_answer_names_another_person_who_waits_or_decides(served, storage):
    team = create_team(served, substituteSeats=0)
    for number in range(4):
        seed_member(storage, team["id"], f"as{number}")
    invite = invite_of(served, team["id"])
    people = {name: as_account(served, storage, name) for name in ("test.bir", "test.iki", "test.uc", "test.dort")}
    ids = {name: user_id_of(storage, name) for name in people}
    attempts = {name: claim(person, invite["token"]).json()["id"] for name, person in people.items()
                if name != "test.dort"}
    answers = {("captain", "live"): served.get(f"/v1/teams/{team['id']}/live").text,
               ("captain", "team"): served.get(f"/v1/teams/{team['id']}").text,
               ("captain", "invite"): served.get(f"/v1/teams/{team['id']}/invite").text}
    for name, person in people.items():
        answers[name, "resolve"] = person.post("/v1/links/resolve", json={"token": invite["token"]}).text
        if name in attempts:
            answers[name, "claim"] = claim(person, invite["token"]).text
            answers[name, "poll"] = person.get(f"/v1/join-attempts/{attempts[name]}").text
    for (reader, kind), text in answers.items():
        for name in attempts:
            if name == reader:
                continue
            for secret in (name, ids[name], attempts[name]):
                assert secret not in text, (reader, kind, name)


def test_an_open_match_shows_itself_as_the_target(served, storage):
    match = seed_open_match(storage, "test.duzenleyen", starters=12, substitutes=0)
    link = seed_link(storage, match["pool_id"], created_by=match["organiser_id"])
    shown = claim(served, link["token"]).json()
    assert shown["target"] == {"kind": "OPEN_MATCH", "poolId": match["pool_id"], "openMatch": {
        "id": match["match_id"], "name": None, "organiserName": "Test test.duzenleyen", "playedOn": "2026-11-22",
        "startTime": None, "venue": "Moda Spor Salonu"}}
    assert shown["seats"]["starter"] == {"seats": 12, "taken": 1, "left": 11, "deciding": 1}
