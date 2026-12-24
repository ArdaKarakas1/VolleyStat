"""The sessions of the join routes: the cache that the polls read (app/joinlive.py), and the session that a writing
route reads inside its own transaction (app/accounts.py)."""
import asyncio
from datetime import timedelta
from types import SimpleNamespace

import pytest
from fastapi import HTTPException, Request

from app import accounts
from app.db import connector
from app.joinlive import JoinQueue, SessionCache
from app.jointypes import JoinSettings
from tests.helpers import (
    NO_SESSION, As, as_account, bearer, claim, create_team, execute, invite_of, rows, serve, session_for, user_id_of,
)

DAY = 24 * 3600
PASSWORD, NEW_PASSWORD = "uzun-ve-tuhaf-bir-sifre", "yepyeni-bir-sifre-7"


def test_an_entry_answers_for_a_minute_and_never_past_the_end_of_its_session():
    cache = SessionCache()
    cache.put("long", "u1", ends_at=1000 + DAY, now=1000)
    cache.put("short", "u2", ends_at=1010, now=1000)
    assert cache.get("long", 1000) == "u1" and cache.get("short", 1009.9) == "u2" and cache.get("other", 1000) is None
    # The end of a session ends its polls at once.
    assert cache.get("short", 1010) is None
    # An operator who deletes a session from another process stops its polls within a minute.
    assert cache.get("long", 1059.9) == "u1" and cache.get("long", 1060) is None
    # The entry is gone, not only hidden from this moment.
    assert cache.get("long", 1000) is None


def test_a_clock_set_back_does_not_lengthen_the_trust():
    cache = SessionCache()
    cache.put("token", "u1", ends_at=1000 + DAY, now=1000)
    assert cache.get("token", 400) is None


def test_a_small_step_back_of_the_clock_does_not_lengthen_the_trust(fake_clock):
    """The clock goes back by less than the minute, so it shows most of that minute a second time. The entry still
    lives for one real minute."""
    cache = JoinQueue(SimpleNamespace(lock=None), JoinSettings(), fake_clock).sessions
    cache.put("token", "u1", ends_at=fake_clock.time() + DAY, now=fake_clock.time())
    fake_clock.set_back(55)
    fake_clock.advance(59.9)
    assert cache.get("token", fake_clock.time()) == "u1"
    fake_clock.advance(0.1)
    assert cache.get("token", fake_clock.time()) is None


def test_an_eviction_counts_at_once_and_leaves_the_others():
    cache = SessionCache()
    for token, user in (("a", "u1"), ("b", "u1"), ("c", "u1"), ("d", "u2")):
        cache.put(token, user, ends_at=DAY, now=0)

    def live():
        return [token for token in "abcd" if cache.get(token, 1)]

    cache.evict("a")
    assert live() == ["b", "c", "d"]
    # A password change keeps the session that made it, the end of an account keeps none.
    cache.evict_user("u1", keep="c")
    assert live() == ["c", "d"]
    cache.evict_user("u1")
    assert live() == ["d"]


@pytest.mark.parametrize("evict", [lambda cache: cache.evict("token"), lambda cache: cache.evict_user("u1")],
                         ids=["logout", "every session of the account"])
def test_a_read_that_began_before_a_logout_is_not_stored(evict):
    """The entry does not exist yet when the logout comes, so the eviction finds nothing. The read still loses."""
    cache = SessionCache()
    before = cache.generation()
    evict(cache)
    cache.put("token", "u1", ends_at=DAY, now=0, generation=before)
    assert cache.get("token", 1) is None
    cache.put("token", "u1", ends_at=DAY, now=0, generation=cache.generation())
    assert cache.get("token", 1) == "u1"


def test_old_entries_leave_the_memory():
    cache = SessionCache()
    cache.put("old", "u1", ends_at=DAY, now=0)
    cache.put("ended", "u2", ends_at=90, now=50)
    cache.put("new", "u3", ends_at=DAY, now=50)
    cache.prune(100)
    assert list(cache._entries) == ["new"]


# --- the ends of a session, as the polls see them ----------------------------------------------------------------

@pytest.fixture
def served(storage, fake_clock, monkeypatch):
    # The production cost of a password hash takes about 170 ms. No test here is about it.
    monkeypatch.setattr(accounts, "SCRYPT_N", 2 ** 10)
    with serve(storage, "none", clock=fake_clock) as client:
        yield client


class Joining:
    """Two people who decide on a seat of one team: one with two phones, and another one. Every phone polled once, so
    the server has the three sessions in its memory."""

    def __init__(self, client, storage):
        self.client, self.sessions = client, client.app.state.queue.sessions
        token = invite_of(client, create_team(client)["id"])["token"]
        session_for(storage, "test.bir", password=PASSWORD)
        self.phones = [self.login(PASSWORD) for _ in range(2)]
        self.other = as_account(client, storage, "test.iki")
        self.urls = {}
        for person in (self.phones[0], self.other):
            claimed = claim(person, token)
            assert claimed.status_code == 201, claimed.text
            self.urls[person] = f"/v1/join-attempts/{claimed.json()['id']}"
        self.urls[self.phones[1]] = self.urls[self.phones[0]]
        assert self.polls() == [200, 200, 200] and len(self.sessions._entries) == 3

    def login(self, password) -> As:
        opened = As(self.client, NO_SESSION).post("/v1/auth/login", json={"username": "test.bir", "password": password})
        assert opened.status_code == 200, opened.text
        return As(self.client, bearer(opened.json()["session"]["token"]))

    def polls(self) -> list[int]:
        """What the first phone, the second phone and the other person get now."""
        return [phone.get(self.urls[phone]).status_code for phone in (*self.phones, self.other)]


@pytest.fixture
def joining(served, storage):
    return Joining(served, storage)


def test_a_logout_ends_the_polls_of_that_phone_at_once(joining):
    assert joining.phones[0].post("/v1/auth/logout").status_code == 204
    assert joining.polls() == [401, 200, 200]


def test_a_password_change_ends_the_polls_of_the_other_phones_at_once(joining):
    refused = joining.phones[1].put("/v1/me/password", json={"currentPassword": "x" * 12, "newPassword": NEW_PASSWORD})
    assert refused.status_code == 403 and joining.polls() == [200, 200, 200]
    changed = joining.phones[1].put("/v1/me/password", json={"currentPassword": PASSWORD, "newPassword": NEW_PASSWORD})
    assert changed.status_code == 200, changed.text
    # The phone that changed the password goes on from the memory. Its next poll has no session to read again.
    hashes = [accounts.digest(phone.headers["Authorization"][7:]) for phone in joining.phones]
    assert [token_hash in joining.sessions._entries for token_hash in hashes] == [False, True]
    assert joining.polls() == [401, 200, 200]


def test_the_deletion_of_an_account_ends_its_polls_at_once(joining):
    """The phones learn that they are logged out. That the attempt is gone too would be the wrong news."""
    # The memory forgets the sessions before it shows the pool without the attempt: a waiting poll that wakes for the
    # new state looks for its session first.
    queue, remembered = joining.client.app.state.queue, []
    publish, hashes = queue.publish, [accounts.digest(phone.headers["Authorization"][7:]) for phone in joining.phones]
    queue.publish = lambda snapshot: remembered.append(set(hashes) & set(queue.sessions._entries)) or publish(snapshot)
    assert joining.phones[0].post("/v1/me/delete", json={"password": PASSWORD}).status_code == 204
    assert remembered == [set()]
    assert joining.polls() == [401, 401, 200]


@pytest.mark.parametrize("method, url, body, after", [
    ("POST", "/v1/auth/logout", None, [401, 200, 200]),
    ("PUT", "/v1/me/password", {"currentPassword": PASSWORD, "newPassword": NEW_PASSWORD}, [200, 401, 200]),
    ("POST", "/v1/me/delete", {"password": PASSWORD}, [401, 401, 200])], ids=["logout", "password", "deletion"])
def test_a_poll_in_the_moment_of_the_eviction_brings_no_ended_session_back(joining, monkeypatch, method, url, body, after):
    """The memory forgets a session once its end is stored. Before that a poll would still find the session in the
    database, and the memory would trust it for another minute."""
    ends = joining.phones[after.index(401)]
    answers = []
    for name in ("evict", "evict_user"):
        def and_a_poll(*arguments, evict=getattr(joining.sessions, name), **options):
            evict(*arguments, **options)
            answers.append(ends.get(joining.urls[ends]).status_code)

        monkeypatch.setattr(joining.sessions, name, and_a_poll)
    assert joining.phones[0].request(method, url, json=body).status_code in (200, 204)
    assert answers == [401]
    assert joining.polls() == after


def test_a_session_that_an_operator_ends_stops_its_polls_within_a_minute(joining, storage, fake_clock):
    """The commands of the operator run in a process of their own, which cannot reach the memory of the server."""
    fake_clock.advance(20)
    accounts.reset_password(storage / "volleystat.sqlite3", "test.bir")
    fake_clock.advance(39.9)
    assert joining.polls() == [200, 200, 200]
    fake_clock.advance(0.1)
    assert joining.polls() == [401, 401, 200]


def test_only_the_polls_use_the_remembered_sessions(joining, storage):
    execute(storage, "DELETE FROM sessions WHERE user_id=?", user_id_of(storage, "test.bir"))
    assert [phone.get("/v1/me").status_code for phone in joining.phones] == [401, 401]
    assert joining.polls() == [200, 200, 200]
    # They do not add to them either: a session that never polled is not in the memory.
    assert joining.client.get("/v1/me").status_code == 200
    assert len(joining.sessions._entries) == 3


# --- the session of a route that writes in the order of its arrival -------------------------------------------

def refusal(function, *arguments):
    with pytest.raises(HTTPException) as refused:
        function(*arguments)
    return refused.value.status_code, refused.value.detail["code"]


def test_the_key_of_a_session_comes_from_the_header_alone():
    def key(*headers):
        scope = {"type": "http", "headers": [(b"authorization", header) for header in headers]}
        return asyncio.run(accounts.session_key(Request(scope)))

    assert key(b"Bearer abc") == accounts.digest("abc") == key(b"bearer  abc ")
    for wrong in ((), (b"",), (b"Bearer",), (b"Bearer ",), (b"Basic abc",), (b"Bearer " + b"a" * 101,)):
        assert refusal(key, *wrong) == (401, "AUTH_REQUIRED")


def test_a_session_is_read_inside_the_transaction_that_writes(storage, clock):
    token = accounts.digest(session_for(storage))
    connect = connector(storage / "volleystat.sqlite3")

    def used():
        [row] = rows(storage, "SELECT last_used_at FROM sessions")
        return row["last_used_at"]

    def read():
        # One transaction: the session is no second write transaction behind the first, which would raise.
        with connect(write=True) as db:
            return accounts.session_in(db, token, accounts.now())["id"]

    opened = used()
    assert read() == user_id_of(storage)
    clock.advance(minutes=59)
    read()
    assert used() == opened
    clock.advance(minutes=1)
    read()
    assert used() == accounts.iso(clock.now)
    # The time of the last use belongs to the caller's transaction and goes with it.
    clock.advance(hours=2)
    with pytest.raises(ValueError), connect(write=True) as db:
        accounts.session_in(db, token, accounts.now())
        raise ValueError("the route refuses")
    assert used() == accounts.iso(clock.now - timedelta(hours=2))

    clock.advance(days=30)
    assert refusal(read) == (401, "AUTH_REQUIRED")
    execute(storage, "DELETE FROM sessions")
    assert refusal(read) == (401, "AUTH_REQUIRED")
