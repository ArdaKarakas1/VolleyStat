"""Registration through a link: an invite or the link of an open match opens an account (docs/API_V1.md, section 10;
ADR-0120).

The counts of a link and of its creator are written straight into the database, so no test hashes hundreds of
passwords. Every name and password is made up.
"""
import sqlite3
import threading
from contextlib import closing

import pytest

from app import accounts, joins, quotas
from app.quotas import GIB
from tests.helpers import (
    NO_SESSION, OWNER, As, as_account, bearer, create_team, execute, invite_of, join_rows, rows, seed_link, seed_member,
    seed_open_match, serve, session_for, user_id_of,
)
from tests.test_api import create_match, create_upload
from tests.test_auth import PASSWORD, concurrently, error, hold_hash

DAY = 24 * 3600
BREAKER = "code:anon:global"


@pytest.fixture(autouse=True)
def cheap_hashing(monkeypatch):
    # The production cost of a password hash takes about 170 ms. No test here is about it.
    monkeypatch.setattr(accounts, "SCRYPT_N", 2 ** 10)


class Invited:
    """The team of the owner with its invite, and people without an account who hold it."""

    def __init__(self, client, storage, clock):
        self.client, self.storage, self.clock = client, storage, clock
        self.team = create_team(client, name="Kuzey Spor")
        self.pool_id = self.team["poolId"]
        self.creator = user_id_of(storage, OWNER)
        self.renew()

    def renew(self) -> dict:
        self.invite = invite_of(self.client, self.team["id"])
        return self.invite

    def register(self, username="yeni.kisi", link=None, password=PASSWORD, **extra):
        """Somebody without a session registers through the token of the invite, or through another `link`."""
        return As(self.client, NO_SESSION).post("/v1/auth/register", json={
            "username": username, "displayName": "Yeni Kişi", "password": password,
            "link": link or {"token": self.invite["token"]}, **extra})

    def signups(self) -> int:
        """What the live invite has counted."""
        return rows(self.storage, "SELECT signups FROM share_links WHERE pool_id=? AND closed_at IS NULL",
                    self.pool_id)[0]["signups"]

    def count(self, signups=None, of_the_creator=0, at=None) -> None:
        """As if the invite had opened `signups` accounts, and `of_the_creator` more through all links of its creator."""
        if signups is not None:
            execute(self.storage, "UPDATE share_links SET signups=? WHERE closed_at IS NULL", signups)
        with closing(sqlite3.connect(self.storage / "volleystat.sqlite3")) as db, db:
            db.executemany("INSERT INTO link_signups(creator_id, user_id, at) VALUES(?,NULL,?)",
                           [(self.creator, self.clock.time() if at is None else at)] * of_the_creator)

    def usernames(self) -> set[str]:
        return {row["username"] for row in rows(self.storage, "SELECT username FROM users")}


@pytest.fixture
def served(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as client:
        yield client


@pytest.fixture
def invited(served, storage, fake_clock):
    return Invited(served, storage, fake_clock)


def refusal(response) -> tuple[int, str, dict]:
    return response.status_code, error(response)["code"], error(response)["details"]


# --- the account ----------------------------------------------------------------------------------------------

@pytest.mark.parametrize("by", ["token", "code"])
def test_an_invite_opens_an_account_with_the_quota_of_a_link_account(invited, storage, monkeypatch, by):
    monkeypatch.setattr(quotas, "free_bytes", lambda path: 1024 ** 5)
    code = invited.invite["code"]
    # A person types the code the way it was read out.
    link = {"token": invited.invite["token"]} if by == "token" else {"code": f" {code[:4].lower()}-{code[4:]} "}
    opened = invited.register(link=link)
    assert opened.status_code == 201, opened.text
    body = opened.json()
    assert set(body) == {"user", "session", "deviceToken"} and body["user"]["username"] == "yeni.kisi"
    account = body["user"]["id"]
    assert rows(storage, "SELECT signup_via FROM users WHERE id=?", account) == [{"signup_via": "INVITE"}]
    assert invited.signups() == 1
    assert rows(storage, "SELECT * FROM link_signups") == [
        {"creator_id": invited.creator, "user_id": account, "at": invited.clock.time()}]

    # The account is open and in no team: the seat is a question of its own.
    person = As(invited.client, bearer(body["session"]["token"]))
    assert person.get("/v1/me").json()["teams"] == [] and join_rows(storage, invited.pool_id) == []
    assert create_upload(person, create_match(person), size=4 * GIB).status_code == 201
    assert refusal(create_upload(person, create_match(person), size=1)) == (409, "QUOTA_EXCEEDED", {
        "scope": "PERSONAL", "reason": "UNFINISHED_UPLOAD", "usedBytes": 4 * GIB, "limitBytes": 4 * GIB})


def test_the_link_of_an_open_match_opens_an_account(invited, storage):
    opened = seed_open_match(storage, "test.duzenleyen")
    link = seed_link(storage, opened["pool_id"], created_by=opened["organiser_id"])
    account = invited.register(link={"token": link["token"]}).json()["user"]["id"]
    assert rows(storage, "SELECT signup_via FROM users WHERE id=?", account) == [{"signup_via": "OPEN_MATCH"}]
    assert rows(storage, "SELECT creator_id, user_id FROM link_signups") == [
        {"creator_id": opened["organiser_id"], "user_id": account}]


def test_an_invite_opens_an_account_while_the_operator_keeps_sign_up_closed(storage, fake_clock, monkeypatch):
    monkeypatch.setenv("VOLLEYSTAT_SIGNUP", "link")
    with serve(storage, "none", clock=fake_clock) as client:
        invited = Invited(client, storage, fake_clock)
        without = As(client, NO_SESSION).post("/v1/auth/register", json={
            "username": "baska.kisi", "displayName": "Başka Kişi", "password": PASSWORD})
        assert refusal(without) == (403, "SIGNUP_CLOSED", {"reason": "NO_LINK"})
        assert invited.register().status_code == 201
        assert invited.usernames() == {OWNER, "yeni.kisi"}


# --- the gate -------------------------------------------------------------------------------------------------

def test_a_link_that_leads_nowhere_opens_no_account(invited, storage):
    """The gate answers before anything about the person is read, so its answer says nothing about a username. Open
    sign-up does not step in for a wrong link: the person meant to join somebody."""
    match_id = seed_open_match(storage, "test.duzenleyen")["match_id"]
    execute(storage, "INSERT INTO share_links(token_hash, kind, match_id, created_at, expires_at)"
                     " VALUES(?,'MATCH_REQUEST',?,'2026-11-17T12:00:00Z',?)",
            accounts.digest("istek"), match_id, invited.clock.time() + DAY)
    closed = {"reason": "RENEWED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"}
    old = invited.invite
    invited.renew()
    before = invited.usernames()
    for link, expected in (({"token": "x" * 22}, (404, "LINK_NOT_FOUND", {})), ({"code": "K7QF-2M9X"}, (404, "LINK_NOT_FOUND", {})),
                           ({"token": "istek"}, (422, "WRONG_LINK_KIND", {})),
                           ({"token": old["token"]}, (410, "LINK_CLOSED", closed)), ({"code": old["code"]}, (410, "LINK_CLOSED", closed))):
        answers = [invited.register(link=link), invited.register(OWNER, link), invited.register("X", link, password="kisa")]
        assert [refusal(answer) for answer in answers] == [expected] * 3, link
        assert len({answer.content for answer in answers}) == 1
    assert invited.usernames() == before and rows(storage, "SELECT * FROM link_signups") == []


def test_an_invite_ends_at_its_time_also_before_the_clock_closed_it(invited, storage):
    invited.clock.advance(7 * DAY - 1)
    assert invited.register().status_code == 201
    invited.clock.advance(1)
    assert refusal(invited.register("gec.kalan")) == (
        410, "LINK_CLOSED", {"reason": "EXPIRED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    assert rows(storage, "SELECT closed_at FROM share_links WHERE token_hash=?",
                accounts.digest(invited.invite["token"])) == [{"closed_at": None}]


def test_a_link_and_an_operator_code_do_not_come_together(invited, storage):
    code = accounts.issue_operator_code(storage / "volleystat.sqlite3", "SIGNUP")
    refused = invited.register(operatorCode=code)
    assert refused.status_code == 422 and error(refused)["code"] == "VALIDATION_ERROR"
    for secret in (PASSWORD, code, invited.invite["token"]):
        assert secret not in refused.text
    # Neither of them was used.
    assert invited.signups() == 0 and len(rows(storage, "SELECT 1 FROM operator_codes")) == 1


def test_a_wrong_code_counts_for_everybody_without_a_session(invited, fake_clock):
    limit, window, scope = joins.ANONYMOUS_CODES
    limiter, at = invited.client.app.state.limiter, fake_clock.time()
    right, wrong = {"code": invited.invite["code"]}, {"code": "K7QF-2M9X"}
    # The guesses of others took all places but one.
    for _ in range(limit - 1):
        assert limiter.reserve(BREAKER, limit, window, scope, at) is None
    # A code that a link has keeps no place, whatever becomes of the registration.
    assert error(invited.register(link=right, password="kisa"))["code"] == "PASSWORD_REJECTED"
    assert invited.register(link=right).status_code == 201
    old = invited.invite
    invited.renew()
    assert invited.register(link={"code": old["code"]}).status_code == 410
    assert invited.register(link=wrong).status_code == 404
    right = {"code": invited.invite["code"]}
    for link in (right, wrong):
        assert refusal(invited.register("ikinci.kisi", link)) == (
            429, "TOO_MANY_ATTEMPTS", {"retryAfterSeconds": 600, "scope": "CODE_GLOBAL"})
    # Nobody guesses a token, so a person with the whole link gets in.
    assert invited.register("ikinci.kisi").status_code == 201
    fake_clock.advance(600)
    assert invited.register("ucuncu.kisi", right).status_code == 201


# --- the limits -----------------------------------------------------------------------------------------------

def test_a_link_opens_200_accounts(invited):
    invited.count(signups=199)
    assert invited.register().status_code == 201
    assert refusal(invited.register("gec.kalan")) == (403, "SIGNUP_LINK_LIMIT", {"scope": "LINK"})
    assert invited.signups() == 200 and "gec.kalan" not in invited.usernames()
    # The captain makes a new link, and it counts from the beginning.
    invited.renew()
    assert invited.register("gec.kalan").status_code == 201


def test_the_links_of_one_creator_open_400_accounts_in_seven_days(invited, storage, fake_clock):
    """A renewed link and the invite of another team do not start the count again, and the end of the first team does not
    either. The answer names the limit of the creator first, because a new link does not help, and says when it ends."""
    invited.count(signups=199, of_the_creator=1)
    fake_clock.advance(60)
    invited.count(of_the_creator=398)
    assert invited.register().status_code == 201
    full = (403, "SIGNUP_LINK_LIMIT", {"scope": "CREATOR", "untilAt": "2026-11-24T12:00:00Z"})
    assert refusal(invited.register("gec.kalan")) == full
    invited.renew()
    assert refusal(invited.register("gec.kalan")) == full
    assert invited.client.delete(f"/v1/teams/{invited.team['id']}").status_code == 204
    invited.team = create_team(invited.client, name="Güney Spor")
    invited.pool_id = invited.team["poolId"]
    invited.renew()
    assert refusal(invited.register("gec.kalan")) == full
    # Another captain has a count of their own.
    other = as_account(invited.client, storage, "test.kaptan")
    theirs = invite_of(other, create_team(other)["id"])
    assert invited.register("baska.kisi", {"token": theirs["token"]}).status_code == 201

    fake_clock.advance(7 * DAY - 61)
    invited.renew()
    assert refusal(invited.register("gec.kalan")) == full
    fake_clock.advance(1)
    assert invited.register("gec.kalan").status_code == 201


def test_an_invite_that_a_removal_renewed_counts_for_its_captain(invited, storage):
    member = seed_member(storage, invited.team["id"], "test.giden")
    invited.count(of_the_creator=399)
    removed = invited.client.delete(f"/v1/teams/{invited.team['id']}/members/{member}", params={"renewInvite": "true"})
    link = {"token": removed.json()["invite"]["token"]}
    assert invited.register(link=link).status_code == 201
    assert refusal(invited.register("gec.kalan", link)) == (
        403, "SIGNUP_LINK_LIMIT", {"scope": "CREATOR", "untilAt": "2026-11-24T12:00:00Z"})


def test_an_account_that_was_deleted_still_counts(invited, storage):
    invited.count(of_the_creator=399)
    person = As(invited.client, bearer(invited.register().json()["session"]["token"]))
    assert person.post("/v1/me/delete", json={"password": PASSWORD}).status_code == 204
    assert "yeni.kisi" not in invited.usernames()
    assert rows(storage, "SELECT COUNT(*) AS n FROM link_signups WHERE creator_id=? AND user_id IS NULL",
                invited.creator) == [{"n": 400}]
    assert refusal(invited.register())[2]["scope"] == "CREATOR"


def test_the_link_of_a_deleted_creator_counts_only_its_own_accounts(invited, storage):
    session_for(storage, "test.kaptan", password=PASSWORD)
    captain = as_account(invited.client, storage, "test.kaptan")
    team = create_team(captain, name="Batı Spor")
    seed_member(storage, team["id"], "test.uye")
    invite = invite_of(captain, team["id"])
    invited.creator = user_id_of(storage, "test.kaptan")
    invited.count(of_the_creator=400)
    link = {"token": invite["token"]}
    assert refusal(invited.register(link=link))[2]["scope"] == "CREATOR"
    assert captain.post("/v1/me/delete", json={"password": PASSWORD}).status_code == 204
    # The team lives on with its next captain, and its invite too.
    assert invited.register(link=link).status_code == 201
    assert rows(storage, "SELECT signups, created_by FROM share_links WHERE token_hash=?",
                accounts.digest(invite["token"])) == [{"signups": 1, "created_by": None}]
    assert rows(storage, "SELECT * FROM link_signups") == []


# --- what happens while the password is hashed ------------------------------------------------------------------

@pytest.mark.parametrize("last", ["LINK", "CREATOR"])
def test_two_registrations_at_once_share_the_last_place(invited, monkeypatch, last):
    if last == "LINK":
        invited.count(signups=199)
    else:
        invited.count(of_the_creator=399)
    # Both pass the gate before either of them is stored.
    barrier, original = threading.Barrier(2), accounts.hash_password
    monkeypatch.setattr(accounts, "hash_password", lambda password: barrier.wait(5) is None or original(password))
    answers = concurrently(lambda: invited.register("bir.kisi"), lambda: invited.register("iki.kisi"))
    assert sorted(answer.status_code for answer in answers) == [201, 403]
    assert refusal(next(answer for answer in answers if answer.status_code == 403))[1:] == (
        "SIGNUP_LINK_LIMIT", {"scope": last, **({} if last == "LINK" else {"untilAt": "2026-11-24T12:00:00Z"})})
    assert len(invited.usernames() & {"bir.kisi", "iki.kisi"}) == 1


def test_a_link_that_ends_while_the_password_is_hashed_opens_no_account(invited, storage, monkeypatch):
    named = {"kind": "TEAM_INVITE", "teamName": "Kuzey Spor"}
    team_url = f"/v1/teams/{invited.team['id']}"
    for by in ("token", "code"):
        for ends, expected in (
                (lambda: invited.renew(), (410, "LINK_CLOSED", {"reason": "RENEWED", **named})),
                (lambda: invited.client.delete(f"{team_url}/invite"), (410, "LINK_CLOSED", {"reason": "CLOSED", **named})),
                (lambda: invited.clock.advance(7 * DAY), (410, "LINK_CLOSED", {"reason": "EXPIRED", **named}))):
            invited.renew()
            link = {by: invited.invite[by]}
            with monkeypatch.context() as patch:
                hold_hash(patch, "hash_password", ends)
                assert refusal(invited.register(link=link)) == expected
    invited.renew()
    link = {"code": invited.invite["code"]}
    with monkeypatch.context() as patch:
        hold_hash(patch, "hash_password", lambda: invited.client.delete(team_url))
        assert refusal(invited.register(link=link)) == (404, "LINK_NOT_FOUND", {})
    assert invited.usernames() == {OWNER} and rows(storage, "SELECT * FROM link_signups") == []
    # The codes were right when they came, so none of them counts as a guess.
    assert invited.client.app.state.limiter._entries[BREAKER]["reserved"] == []


def test_a_sign_up_counts_from_the_moment_in_which_the_account_is_stored(invited, storage, monkeypatch):
    came = invited.clock.time()
    hold_hash(monkeypatch, "hash_password", lambda: invited.clock.advance(20))
    assert invited.register().status_code == 201
    assert rows(storage, "SELECT at FROM link_signups") == [{"at": came + 20}]


def test_guesses_of_others_do_not_stop_a_registration_that_passed_the_gate(invited, monkeypatch):
    limit, window, scope = joins.ANONYMOUS_CODES
    limiter, at = invited.client.app.state.limiter, invited.clock.time()

    def flood():
        while limiter.reserve(BREAKER, limit, window, scope, at) is None:
            pass

    hold_hash(monkeypatch, "hash_password", flood)
    assert invited.register(link={"code": invited.invite["code"]}).status_code == 201


def test_a_taken_username_moves_no_count(invited, storage, monkeypatch):
    assert invited.register(OWNER).status_code == 409
    # Somebody else takes the name while the password is hashed.
    hold_hash(monkeypatch, "hash_password", lambda: session_for(storage, "yeni.kisi"))
    assert refusal(invited.register())[:2] == (409, "USERNAME_TAKEN")
    assert invited.signups() == 0 and rows(storage, "SELECT * FROM link_signups") == []
