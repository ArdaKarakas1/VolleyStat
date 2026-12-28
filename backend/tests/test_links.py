"""Share links without a server: the key, tokens and codes, closing, finding, sign-up counts (app/links.py)."""
import errno
import logging
import os
import re
import sqlite3
import stat
import struct
import subprocess
import sys
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from types import SimpleNamespace

import pytest
from fastapi import HTTPException

from app import accounts, links, sweep
from app.db import connector, migrate, new_id
from app.deletion import MediaFiles
from tests.helpers import execute, rows, seed_link, seed_open_match, serve, session_for, user_id_of
from tests.test_match_delete import database_bytes

DAY = 24 * 3600
NOW = datetime(2026, 11, 17, 12, 0, tzinfo=timezone.utc).timestamp()
CAPTAIN = "test.kaptan"
KEY = bytes(range(32))


@pytest.fixture
def connect(storage):
    migrate(storage / "volleystat.sqlite3")
    return connector(storage / "volleystat.sqlite3")


@pytest.fixture
def key(storage, tmp_path_factory):
    return links.LinkKey(tmp_path_factory.mktemp("key") / "link.key", storage)


@pytest.fixture
def captain(storage, connect):
    session_for(storage, CAPTAIN)
    return user_id_of(storage, CAPTAIN)


def make_team(connect, name="Kuzey Spor", tag="K7QF") -> tuple[str, str]:
    """A team and its pool without a member: (team id, pool id)."""
    team_id, pool_id = new_id(), new_id()
    with connect(write=True) as db:
        db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,?,?,?)", (team_id, name, tag, "2026-11-17T12:00:00Z"))
        db.execute("INSERT INTO seat_pools(id, kind, team_id, starter_seats, substitute_seats, created_at)"
                   " VALUES(?,'TEAM',?,6,2,?)", (pool_id, team_id, "2026-11-17T12:00:00Z"))
    return team_id, pool_id


def make_invite(connect, key, team, created_by=None, now=NOW) -> tuple[str, str]:
    team_id, pool_id = team
    with connect(write=True) as db:
        return links.create(db, key, kind="TEAM_INVITE", pool_id=pool_id, team_id=team_id, match_id=None,
                            created_by=created_by, now=now, expires_at=now + links.INVITE_DAYS * DAY)


def find(connect, key, token=None, code=None):
    with connect() as db:
        return links.look_up(db, key, token, code)


def close(connect, key, token, reason, at):
    with connect(write=True) as db:
        links.close(db, links.look_up(db, key, token, None), reason, at)


def refusal(connect, link, now=NOW):
    """The error of a link that is not live, or None."""
    with connect() as db:
        try:
            links.refuse_unless_live(db, link, now)
        except HTTPException as refused:
            return refused.status_code, refused.detail["code"], refused.detail["details"]
    return None


# --- token and code -----------------------------------------------------------------------------------

def test_the_database_holds_neither_token_nor_code(connect, key, storage, captain, caplog):
    """The two secrets of a live and of a closed link stand in no file of the storage folder and in no log line.
    An open second connection keeps the write-ahead log, which holds the rows as first written."""
    team = make_team(connect)
    bystander = sqlite3.connect(storage / "volleystat.sqlite3")
    try:
        assert bystander.execute("SELECT COUNT(*) FROM share_links").fetchone() == (0,)
        with caplog.at_level(logging.DEBUG):
            token, code = make_invite(connect, key, team, captain)
            close(connect, key, token, "RENEWED", NOW + 60)
            second_token, second_code = make_invite(connect, key, team, captain, now=NOW + 60)
        found = database_bytes(storage)
        for secret in (token, code, f"{code[:4]}-{code[4:]}", second_token, second_code):
            assert secret.encode() not in found and secret not in caplog.text
        # The digests are there, so the search looked at the right files.
        for digest in (accounts.digest(token), key.hmac(code), accounts.digest(second_token), key.hmac(second_code)):
            assert digest.encode() in found
        assert key.load() not in found and key.load().hex().encode() not in found
    finally:
        bystander.close()


def test_a_code_is_eight_characters_of_the_alphabet_and_ignores_case_spaces_and_hyphens(connect, key):
    token, code = make_invite(connect, key, make_team(connect))
    assert re.fullmatch(r"[A-Za-z0-9_-]{22}", token)
    assert len(code) == links.CODE_LENGTH == 8 and set(code) <= set(accounts.CODE_ALPHABET)
    for typed in (code, code.lower(), f"{code[:4]}-{code[4:]}", f" {code[:2]} {code[2:5].lower()}\t{code[5:]}\n"):
        assert links.normalize_code(typed) == code
        assert find(connect, key, code=typed)["token_hash"] == accounts.digest(token)
    # What can be no code finds nothing.
    for wrong in ("", "-", code[:7], code + "2", "ŞĞİ", token):
        assert find(connect, key, code=wrong) is None
    for wrong in ("", code, token.swapcase(), "ŞĞİ"):
        assert find(connect, key, token=wrong) is None


def test_a_new_code_never_reuses_the_hmac_of_a_tombstone(connect, key, monkeypatch):
    """Nor that of a live link: a code leads to one link only."""
    draws = iter(["AAAA2222", "BBBB3333", "AAAA2222", "BBBB3333", "CCCC4444"])
    monkeypatch.setattr(links, "_random_code", lambda: next(draws))
    first, second = make_team(connect), make_team(connect, tag="M2XP")
    token, code = make_invite(connect, key, first)
    close(connect, key, token, "CLOSED", NOW + 1)
    other_token, other_code = make_invite(connect, key, second)
    assert (code, other_code) == ("AAAA2222", "BBBB3333")
    assert make_invite(connect, key, first)[1] == "CCCC4444"
    assert next(draws, None) is None


def test_token_and_code_come_from_the_generator_for_secrets(connect, key, monkeypatch):
    """The module `random` repeats itself for whoever has seen enough of its output."""
    drawn, sizes = iter("K7QF2M9X"), []
    monkeypatch.setattr(links.secrets, "choice", lambda letters: next(drawn) if letters == accounts.CODE_ALPHABET else None)
    monkeypatch.setattr(links.secrets, "token_urlsafe", lambda size: sizes.append(size) or "T" * 22)
    assert make_invite(connect, key, make_team(connect)) == ("T" * 22, "K7QF2M9X")
    assert sizes == [16]


# --- closing and finding ------------------------------------------------------------------------------

@pytest.mark.parametrize("reason", ["EXPIRED", "RENEWED", "CLOSED", "FULL"])
def test_each_close_reason_answers_410_with_its_reason_kind_and_team(connect, key, reason):
    token, code = make_invite(connect, key, make_team(connect))
    link = find(connect, key, token=token)
    assert refusal(connect, link) is None
    close(connect, key, token, reason, NOW + 60)
    for closed in (find(connect, key, token=token), find(connect, key, code=code)):
        assert refusal(connect, closed, NOW + 60) == (
            410, "LINK_CLOSED", {"reason": reason, "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})


@pytest.mark.parametrize("reason", ["CANCELLED", "PLAYED", "ORGANISER_GONE", "FULL"])
def test_a_closed_open_match_link_says_whether_the_match_day_passed(connect, storage, key, reason):
    pool = seed_open_match(storage, "test.duzenleyen", played_on="2026-11-22")
    seeded = seed_link(storage, pool["pool_id"], now=NOW, closed=reason, key=key)
    link = find(connect, key, code=seeded["code"])
    last_second = datetime(2026, 11, 22, 20, 59, 58, tzinfo=timezone.utc).timestamp()
    for now, passed in ((NOW, False), (last_second, False), (last_second + 1, True), (last_second + DAY, True)):
        assert refusal(connect, link, now) == (
            410, "LINK_CLOSED", {"reason": reason, "kind": "OPEN_MATCH", "matchDayPassed": passed})
    undated = seed_open_match(storage, "test.duzenleyen", played_on=None)
    closed = seed_link(storage, undated["pool_id"], now=NOW, closed=reason, key=key)
    assert refusal(connect, find(connect, key, token=closed["token"]), NOW + 90 * DAY)[2]["matchDayPassed"] is False


def test_the_live_link_wins_over_a_tombstone_and_the_newest_tombstone_over_an_older_one(connect, key, storage):
    team_id, pool_id = make_team(connect)
    made = [make_invite(connect, key, (team_id, pool_id), now=NOW)]
    with connect() as db:
        assert links.newest_of_pool(db, new_id()) is None and links.live_of_pool(db, new_id()) is None
    for later, reason in ((10, "RENEWED"), (20, "CLOSED")):
        close(connect, key, made[-1][0], reason, NOW + later)
        made.append(make_invite(connect, key, (team_id, pool_id), now=NOW + later))
    hashes = [accounts.digest(token) for token, _code in made]
    with connect() as db:
        assert links.live_of_pool(db, pool_id)["token_hash"] == hashes[2]
        assert links.newest_of_pool(db, pool_id)["token_hash"] == hashes[2]
    close(connect, key, made[2][0], "FULL", NOW + 30)
    with connect() as db:
        assert links.live_of_pool(db, pool_id) is None
        assert links.newest_of_pool(db, pool_id)["token_hash"] == hashes[2]
        assert links.look_up(db, key, None, made[0][1])["closed_reason"] == "RENEWED"
    # Closing a closed link changes neither its reason nor its time.
    close(connect, key, made[2][0], "CLOSED", NOW + 40)
    assert find(connect, key, token=made[2][0])["closed_reason"] == "FULL"
    # A code that two tombstones hold says why the newer one closed, and a live link with that code comes first.
    # The server never draws such a code; a storage folder put together by hand can hold one.
    shared = key.hmac(made[0][1])
    with connect(write=True) as db:
        db.execute("UPDATE share_links SET closed_code_hmac=? WHERE token_hash=?", (shared, hashes[1]))
    assert find(connect, key, code=made[0][1])["token_hash"] == hashes[1]
    token, _code = make_invite(connect, key, (team_id, pool_id), now=NOW + 50)
    with connect(write=True) as db:
        db.execute("UPDATE share_links SET code_hmac=? WHERE token_hash=?", (shared, accounts.digest(token)))
    assert find(connect, key, code=made[0][1])["token_hash"] == accounts.digest(token)


def test_of_two_links_closed_at_the_same_moment_the_later_one_is_the_newest(connect, key):
    """Two renewals can carry one arrival: the clock of the computer was set back, or it is coarse."""
    team = make_team(connect)
    older, older_code = make_invite(connect, key, team)
    close(connect, key, older, "RENEWED", NOW + 10)
    newer, _code = make_invite(connect, key, team)
    close(connect, key, newer, "CLOSED", NOW + 10)
    with connect(write=True) as db:
        assert links.newest_of_pool(db, team[1])["token_hash"] == accounts.digest(newer)
        db.execute("UPDATE share_links SET closed_code_hmac=?", (key.hmac(older_code),))
    assert find(connect, key, code=older_code)["token_hash"] == accounts.digest(newer)


def test_the_link_that_was_made_last_is_the_newest_although_it_closed_at_an_earlier_time(connect, key):
    """A pool has one live link at a time, so the last one made is the last one closed. The time of its end can still lie
    before the end of the one before it: the request that closed it came first and waited, or the clock was set back."""
    team = make_team(connect)
    renewed, _code = make_invite(connect, key, team)
    close(connect, key, renewed, "RENEWED", NOW + 10)
    last, _code = make_invite(connect, key, team, now=NOW + 10)
    close(connect, key, last, "CLOSED", NOW + 9)
    with connect() as db:
        assert links.newest_of_pool(db, team[1])["token_hash"] == accounts.digest(last)


def test_the_link_of_an_open_match_is_found_by_its_pool(connect, key, storage):
    opened = seed_open_match(storage, "test.duzenleyen")
    first = seed_link(storage, opened["pool_id"], now=NOW, closed="CLOSED", key=key)
    with connect() as db:
        assert links.live_of_pool(db, opened["pool_id"]) is None
        assert links.newest_of_pool(db, opened["pool_id"])["token_hash"] == first["token_hash"]
    second = seed_link(storage, opened["pool_id"], now=NOW, key=key)
    with connect() as db:
        for found in (links.live_of_pool(db, opened["pool_id"]), links.newest_of_pool(db, opened["pool_id"])):
            assert (found["token_hash"], found["kind"]) == (second["token_hash"], "OPEN_MATCH")


def test_one_pool_has_one_live_link(connect, key):
    team = make_team(connect)
    make_invite(connect, key, team)
    with pytest.raises(sqlite3.IntegrityError):
        make_invite(connect, key, team)


def test_a_live_row_past_its_time_reads_as_expired_before_the_clock_ran(connect, key):
    team_id, pool_id = make_team(connect)
    token, code = make_invite(connect, key, (team_id, pool_id))
    end = NOW + 7 * DAY
    link = find(connect, key, token=token)
    assert link["expires_at"] == end and link["closed_at"] is None
    assert refusal(connect, link, end - 0.01) is None
    assert refusal(connect, link, end) == (
        410, "LINK_CLOSED", {"reason": "EXPIRED", "kind": "TEAM_INVITE", "teamName": "Kuzey Spor"})
    with connect() as db:
        live = links.invite_payload(db, pool_id, {}, end - 0.01)
        ended = links.invite_payload(db, pool_id, {}, end)
        # The engine still finds the row, to close it.
        assert links.live_of_pool(db, pool_id)["token_hash"] == accounts.digest(token)
    assert (live["state"], live["closedReason"]) == ("LIVE", None)
    assert (ended["state"], ended["closedReason"]) == ("CLOSED", "EXPIRED")


def test_end_of_gives_the_reason_and_the_closing_arrival(connect, key):
    """A renewed or closed link ended when the request that closed it arrived. An expired one ended at its time,
    however late the clock came to close it."""
    renewed, _code = make_invite(connect, key, make_team(connect))
    expired, _code = make_invite(connect, key, make_team(connect, tag="M2XP"))
    end = NOW + 7 * DAY
    live = find(connect, key, token=renewed)
    assert links.end_of(live, end - 0.01) is None
    assert links.end_of(live, end) == links.end_of(live, end + 5) == ("EXPIRED", end)
    close(connect, key, renewed, "RENEWED", NOW + 12.5)
    close(connect, key, expired, "EXPIRED", end + 0.2)
    assert links.end_of(find(connect, key, token=renewed), end + 5) == ("RENEWED", NOW + 12.5)
    assert find(connect, key, token=expired)["closed_at"] == end + 0.2
    assert links.end_of(find(connect, key, token=expired), end + 5) == ("EXPIRED", end)


@pytest.mark.parametrize("reason", ["RENEWED", "CLOSED", "FULL", "CANCELLED"])
def test_a_link_past_its_time_stays_expired_whatever_closes_it(connect, key, reason):
    """The captain renews an invite after its time and before the clock closed it. A decision that arrived in
    between came through a link that had ended, and it hears that before the renewal and after it."""
    team = make_team(connect)
    late, _code = make_invite(connect, key, team)
    end = NOW + 7 * DAY
    before = find(connect, key, token=late)
    close(connect, key, late, reason, end + 0.1)
    after = find(connect, key, token=late)
    assert links.end_of(before, end + 0.1) == links.end_of(after, end + 0.1) == ("EXPIRED", end)
    assert refusal(connect, before, end + 0.1) == refusal(connect, after, end + 0.1)
    # The row keeps the time it was closed at, and its tombstone counts from there.
    assert (after["closed_reason"], after["closed_at"]) == ("EXPIRED", end + 0.1)
    # At its time a link has ended. A request that arrived a moment earlier closes a live link.
    on_time, _code = make_invite(connect, key, team)
    close(connect, key, on_time, reason, end)
    assert find(connect, key, token=on_time)["closed_reason"] == "EXPIRED"
    early, _code = make_invite(connect, key, team)
    close(connect, key, early, reason, end - 0.01)
    assert links.end_of(find(connect, key, token=early), end + 0.1) == (reason, end - 0.01)


@pytest.mark.parametrize("played_on, ends", [
    # 23:59:59 in UTC+3 is 20:59:59 UTC.
    ("2026-11-22", datetime(2026, 11, 22, 20, 59, 59, tzinfo=timezone.utc).timestamp()),
    ("2026-11-17", datetime(2026, 11, 17, 20, 59, 59, tzinfo=timezone.utc).timestamp()),
    ("2026-11-24", NOW + 7 * DAY),
    ("2027-01-10", NOW + 7 * DAY),
    (None, NOW + 7 * DAY),
])
def test_an_open_match_link_ends_with_the_match_day_in_utc_plus_3(played_on, ends):
    assert links.expiry_of_open_match(played_on, NOW) == ends


def test_the_times_do_not_follow_the_zone_of_the_computer(monkeypatch):
    """The answers name UTC and the day of a match ends in Türkiye, also on a computer that runs in another zone."""
    try:
        with monkeypatch.context() as patch:
            patch.setenv("TZ", "EST5")
            time.tzset()
            assert time.localtime(NOW).tm_hour == 7, "the zone of this process did not change"
            assert links.iso_time(NOW) == "2026-11-17T12:00:00Z"
            assert links.iso_time(links.expiry_of_open_match("2026-11-22", NOW)) == "2026-11-22T20:59:59Z"
    finally:
        time.tzset()


def test_a_tombstone_goes_after_30_days_and_then_answers_404(connect, key):
    """The routes answer 404 for a link that look_up does not find. A live link stays, however old it is."""
    old, live = make_team(connect), make_team(connect, tag="M2XP")
    token, code = make_invite(connect, key, old)
    kept, _code = make_invite(connect, key, live)
    close(connect, key, token, "CLOSED", NOW)
    with connect(write=True) as db:
        assert links.sweep(db, NOW + 30 * DAY - 1) == (0, 0)
    assert find(connect, key, token=token) is not None and find(connect, key, code=code) is not None
    with connect(write=True) as db:
        assert links.sweep(db, NOW + 30 * DAY) == (1, 0)
    assert find(connect, key, token=token) is None and find(connect, key, code=code) is None
    assert find(connect, key, token=kept) is not None


def make_sweeper(connect, storage, clock) -> sweep.Sweeper:
    """The minute sweep over the test's database. It counts no uptime here: only its time of day moves."""
    sweeper = sweep.Sweeper(connect, MediaFiles(storage), monotonic=lambda: 0.0,
                            db_path=storage / "volleystat.sqlite3", clock=clock)
    sweeper.resume()
    return sweeper


def seed_ended(storage, pool_id, person, at) -> dict[str, bytes]:
    """An attempt that ended, a link that ended and a sign-up, all at `at`, and what each of them wrote to the disk.
    The account stays, so a sign-up is known by its time alone. It gets a time that no other row has."""
    attempt, session = new_id(), os.urandom(8).hex()
    link = seed_link(storage, pool_id, created_by=person, now=at, closed="RENEWED")
    execute(storage, "INSERT INTO join_attempts(id, pool_id, user_id, link_hash, state, queue_no, arrived_at, seen_at,"
                     " closed_at, opened_session) VALUES(?,?,?,?,'LEFT',1,?,?,?,?)",
            attempt, pool_id, person, link["token_hash"], at, at, at, session)
    signed_up = at + 0.001
    execute(storage, "INSERT INTO link_signups(creator_id, user_id, at) VALUES(?,?,?)", person, person, signed_up)
    code_hmac, = rows(storage, "SELECT closed_code_hmac AS digest FROM share_links WHERE token_hash=?", link["token_hash"])
    return {"attempt": attempt.encode(), "session": session.encode(), "token": link["token_hash"].encode(),
            "code": code_hmac["digest"].encode(), "signup": struct.pack(">d", signed_up)}


def test_the_sweep_leaves_no_byte_of_an_attempt_a_tombstone_or_a_sign_up_row(connect, storage, captain):
    """An open second connection keeps the write-ahead log, which holds the rows as first written."""
    _team, pool_id = make_team(connect)
    clock = SimpleNamespace(time=lambda: at[0])
    at = [NOW]
    sweeper = make_sweeper(connect, storage, clock)
    bystander = sqlite3.connect(storage / "volleystat.sqlite3")
    try:
        assert bystander.execute("SELECT COUNT(*) FROM join_attempts").fetchone() == (0,)
        old = seed_ended(storage, pool_id, captain, NOW + 0.123)
        kept = seed_ended(storage, pool_id, captain, NOW + 0.123 + 60)
        for mark in (*old.values(), *kept.values()):
            assert mark in database_bytes(storage), "the test can not see what it looks for"
        # Each of the three goes at an age of its own. The one that ended a minute later stays each time.
        nothing = {"uploads": 0, "attempts": 0, "links": 0, "signups": 0}
        for days, name, gone in ((1, "attempts", ("attempt", "session")), (7, "signups", ("signup",)),
                                 (30, "links", ("token", "code"))):
            at[0] = NOW + days * DAY
            assert sweeper.run_once() == nothing
            assert all(old[mark] in database_bytes(storage) for mark in gone)
            at[0] += 1
            assert sweeper.run_once() == {**nothing, name: 1}
            after = database_bytes(storage)
            assert not [mark for mark in gone if old[mark] in after]
            assert all(kept[mark] in after for mark in gone)
            at[0] += 60
            assert sweeper.run_once() == {**nothing, name: 1}
            assert not [mark for mark in gone if kept[mark] in database_bytes(storage)]
        assert rows(storage, "SELECT username FROM users") == [{"username": CAPTAIN}]
    finally:
        bystander.close()


def test_a_sweep_empties_the_log_once_and_only_after_it_deleted_something(connect, storage, captain, monkeypatch, caplog):
    _team, pool_id = make_team(connect)
    clock = SimpleNamespace(time=lambda: NOW + 30 * DAY)
    sweeper, emptied = make_sweeper(connect, storage, clock), []
    monkeypatch.setattr(sweep, "empty_write_ahead_log", emptied.append)
    sweeper.run_once()
    assert emptied == []
    seed_ended(storage, pool_id, captain, NOW)
    assert sweeper.run_once() == {"uploads": 0, "attempts": 1, "links": 1, "signups": 1}
    assert emptied == [storage / "volleystat.sqlite3"]

    # Neither a log that cannot be emptied nor a step that fails ends the pass, or the thread that runs it.
    def broken(*_arguments):
        raise sqlite3.OperationalError("unable to open database file")

    seed_ended(storage, pool_id, captain, NOW)
    monkeypatch.setattr(sweep, "empty_write_ahead_log", broken)
    monkeypatch.setattr(links, "sweep", broken)
    with caplog.at_level(logging.ERROR, logger="app.sweep"):
        assert sweeper.run_once() == {"uploads": 0, "attempts": 1}
    assert [record.getMessage() for record in caplog.records] == [
        "The sweep step links and signups failed", "The sweep could not empty the write-ahead log"]


def test_the_sweep_of_the_server_goes_by_its_clock_and_leaves_no_byte(connect, storage, captain, fake_clock):
    """The tests above make a sweep of their own. This one is the sweep that the server makes and runs."""
    with serve(storage, "none", clock=fake_clock) as client:
        old = seed_ended(storage, make_team(connect)[1], captain, fake_clock.time())
        sweeper = client.app.state.sweeper
        sweeper.resume()
        bystander = sqlite3.connect(storage / "volleystat.sqlite3")
        try:
            assert bystander.execute("SELECT COUNT(*) FROM join_attempts").fetchone() == (1,)
            fake_clock.advance(DAY - 1)
            assert sweeper.run_once()["attempts"] == 0
            assert old["attempt"] in database_bytes(storage) and old["session"] in database_bytes(storage)
            fake_clock.advance(1)
            assert sweeper.run_once()["attempts"] == 1
            assert old["attempt"] not in database_bytes(storage) and old["session"] not in database_bytes(storage)
        finally:
            bystander.close()


def test_a_closed_link_names_no_creator(connect, key, storage, captain):
    token, code = make_invite(connect, key, make_team(connect), captain)
    link, = rows(storage, "SELECT * FROM share_links")
    assert (link["created_by"], link["code_hmac"], link["closed_code_hmac"]) == (captain, key.hmac(code), None)
    assert link["created_at"] == "2026-11-17T12:00:00Z"
    close(connect, key, token, "CLOSED", NOW + 5)
    link, = rows(storage, "SELECT * FROM share_links")
    assert (link["created_by"], link["code_hmac"], link["closed_code_hmac"]) == (None, None, key.hmac(code))
    assert (link["closed_at"], link["closed_reason"]) == (NOW + 5, "CLOSED")


# --- the key ------------------------------------------------------------------------------------------

def test_the_key_file_is_made_with_mode_0600_and_read_again(tmp_path_factory, storage):
    path = tmp_path_factory.mktemp("home") / "volleystat" / "link.key"
    first = links.LinkKey(path, storage)
    assert not path.parent.exists(), "naming the key already made its folder"
    made = first.load()
    assert first.made and path.read_bytes() == made and len(made) == 32
    assert stat.S_IMODE(path.stat().st_mode) == 0o600 and stat.S_IMODE(path.parent.stat().st_mode) == 0o700
    path.write_bytes(KEY)
    assert first.load() == made, "a running server read its key a second time"
    again = links.LinkKey(path, storage)
    assert again.load() == KEY and not again.made
    assert again.hmac("K7QF-2M9X") == links.LinkKey(path, storage).hmac("k7qf 2m9x")


def test_a_lost_key_leaves_tokens_working_and_codes_unknown(connect, key, storage):
    team = make_team(connect)
    token, code = make_invite(connect, key, team)
    key.path.unlink()
    new_key = links.LinkKey(key.path, storage)
    assert find(connect, new_key, code=code) is None and new_key.made
    assert find(connect, new_key, token=token)["token_hash"] == accounts.digest(token)
    close(connect, new_key, token, "RENEWED", NOW + 1)
    _token, new_code = make_invite(connect, new_key, team)
    assert find(connect, new_key, code=new_code) is not None


def in_another_process(code, *arguments):
    """Run `code` in a process of its own that has the app and talks through its standard input and output."""
    return subprocess.Popen([sys.executable, "-c", code, *map(str, arguments)], cwd=Path(__file__).parents[1],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)


@pytest.mark.parametrize("fate", ["goes on", "is killed"])
def test_a_server_that_stops_while_it_makes_the_key_holds_up_no_other_start(tmp_path_factory, storage, fate):
    """The first server stands between opening its new file and writing the key. A second server with another
    storage folder starts at that moment and makes the key. The first one reads that key if it goes on, and
    leaves nothing in the way of a later start if it is killed."""
    path = tmp_path_factory.mktemp("home") / "volleystat" / "link.key"
    first = in_another_process("""
import sys
from pathlib import Path
from app import links
open_file = links.os.fdopen
def held_up(*arguments):
    print("opened", flush=True)
    sys.stdin.readline()
    return open_file(*arguments)
links.os.fdopen = held_up
key = links.LinkKey(Path(sys.argv[1]), Path(sys.argv[2]))
print(key.load().hex(), key.made)
""", path, storage / "first")
    try:
        assert first.stdout.readline().strip() == "opened"
        second = links.LinkKey(path, storage / "second")
        made = second.load()
        assert second.made and len(made) == 32 and path.read_bytes() == made
        if fate == "goes on":
            assert first.communicate("\n", timeout=10)[0].split() == [made.hex(), "False"]
            assert list(path.parent.iterdir()) == [path]
    finally:
        first.kill()
        first.communicate()
    later = links.LinkKey(path, storage / "first")
    assert later.load() == made and not later.made


def test_a_new_key_reaches_the_disk_before_its_name(tmp_path_factory, storage, monkeypatch):
    """A power cut leaves no file, or a whole key: the bytes are on the disk before the file has its name, and then
    the folder that holds the name is."""
    path = tmp_path_factory.mktemp("disk") / "link.key"
    synced, fsync = [], os.fsync

    def watched(fd):
        fsync(fd)
        synced.append(("folder" if stat.S_ISDIR(os.fstat(fd).st_mode) else os.fstat(fd).st_size, path.exists()))

    monkeypatch.setattr(links.os, "fsync", watched)
    links.LinkKey(path, storage).load()
    assert synced == [(32, False), ("folder", True)]


def without_hard_links(*_names):
    raise PermissionError(errno.EPERM, "Operation not permitted")


@pytest.mark.parametrize("hard_links", [True, False], ids=["hard links", "no hard links"])
def test_the_key_of_a_server_that_was_faster_counts(tmp_path_factory, storage, monkeypatch, hard_links):
    """Another server gives its file the name while this one still writes its own bytes."""
    path = tmp_path_factory.mktemp("race") / "link.key"
    link = os.link if hard_links else without_hard_links

    def too_late(*names):
        path.write_bytes(KEY)
        return link(*names)

    monkeypatch.setattr(links.os, "link", too_late)
    key = links.LinkKey(path, storage)
    assert key.load() == KEY and not key.made
    assert path.read_bytes() == KEY and list(path.parent.iterdir()) == [path]


def test_a_file_system_without_hard_links_gets_a_key_too(tmp_path_factory, storage, monkeypatch):
    """A memory card or a network folder. An error in the last step leaves no empty file there."""
    path = tmp_path_factory.mktemp("card") / "link.key"
    monkeypatch.setattr(links.os, "link", without_hard_links)
    with monkeypatch.context() as patch:
        patch.setattr(links.os, "replace", without_hard_links)
        with pytest.raises(links.LinkKeyRefused, match="not permitted"):
            links.LinkKey(path, storage).load()
    assert list(path.parent.iterdir()) == []
    key = links.LinkKey(path, storage)
    made = key.load()
    assert key.made and len(made) == 32 and path.read_bytes() == made
    assert stat.S_IMODE(path.stat().st_mode) == 0o600 and list(path.parent.iterdir()) == [path]


def test_a_file_that_another_server_still_fills_is_read_once_it_is_whole(tmp_path_factory, storage):
    """Without hard links the new file has its name for a moment before it has its bytes."""
    folder = tmp_path_factory.mktemp("filling")
    path, whole = folder / "link.key", folder / "whole"
    path.touch()
    whole.write_bytes(KEY)
    other = threading.Timer(0.1, os.replace, (whole, path))
    other.start()
    key = links.LinkKey(path, storage)
    assert key.load() == KEY and not key.made
    other.join()


def test_threads_that_need_the_key_at_once_make_it_once(tmp_path_factory, storage, monkeypatch):
    key = links.LinkKey(tmp_path_factory.mktemp("threads") / "link.key", storage)
    drawn, together, loaded = [], threading.Barrier(2), []

    def draw(size, token_bytes=links.secrets.token_bytes):
        if size != links.KEY_BYTES:
            return token_bytes(size)
        try:
            # A second thread that got this far would meet the first one here.
            together.wait(0.2)
        except threading.BrokenBarrierError:
            pass
        drawn.append(token_bytes(size))
        return drawn[-1]

    monkeypatch.setattr(links.secrets, "token_bytes", draw)
    threads = [threading.Thread(target=lambda: loaded.append(key.load())) for _ in range(4)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(5)
    assert len(drawn) == 1 and loaded == drawn * 4


@pytest.mark.parametrize("where", ["in it", "deeper", "the folder", "through a link", "by a relative path",
                                   "in a storage that is a link"])
def test_the_server_refuses_a_key_inside_the_storage_folder(tmp_path, where):
    """A copy of the storage folder would hold the HMACs and the key together. Nothing is made before the refusal."""
    storage, outside = tmp_path / "storage", tmp_path / "outside"
    outside.mkdir()
    path = {"in it": storage / "link.key", "deeper": storage / "config" / "link.key", "the folder": storage,
            "through a link": outside / "shortcut" / "link.key",
            "by a relative path": outside / ".." / "storage" / "link.key",
            "in a storage that is a link": tmp_path / "disk" / "link.key"}[where]
    if where == "through a link":
        (outside / "shortcut").symlink_to(storage, target_is_directory=True)
    if where == "in a storage that is a link":
        storage.symlink_to(tmp_path / "disk", target_is_directory=True)
    with pytest.raises(links.LinkKeyRefused, match="storage folder"):
        links.LinkKey(path, storage)
    assert not storage.exists()
    # A folder whose name only begins like the storage folder's lies beside it.
    links.LinkKey(tmp_path / "storage-key" / "link.key", storage)


def test_a_key_file_of_another_length_or_an_unwritable_folder_is_refused_without_a_byte_of_the_key(
        tmp_path_factory, storage, monkeypatch):
    """Each key is asked twice: no code is ever hashed with what a refused load() left behind."""
    # Nobody fills these files, so the test does not wait for it.
    monkeypatch.setattr(links, "SHORT_KEY_WAIT", 0.0)
    folder = tmp_path_factory.mktemp("keys")
    for name, content in (("short.key", b"GIZLIANAHTAR" * 2), ("long.key", b"GIZLIANAHTAR" * 3), ("empty.key", b"")):
        (folder / name).write_bytes(content)
        key = links.LinkKey(folder / name, storage)
        for _ in range(2):
            with pytest.raises(links.LinkKeyRefused) as refused:
                key.load()
            message = str(refused.value)
            assert str(folder / name) in message and f"{len(content)} bytes" in message
            assert "GIZLI" not in message and b"GIZLI".hex() not in message
        assert (folder / name).read_bytes() == content, "the refused file was changed"
    # The parent of the key is a file. The tests may run as root, who writes into every folder.
    blocked = folder / "short.key" / "link.key"
    key = links.LinkKey(blocked, storage)
    for ask in (key.load, lambda: key.hmac("K7QF2M9X")):
        with pytest.raises(links.LinkKeyRefused) as refused:
            ask()
        assert str(blocked) in str(refused.value) and "\n" not in str(refused.value)
    assert not key.made
    with pytest.raises(links.LinkKeyRefused):
        links.LinkKey(folder, storage).load()


def test_a_key_that_can_not_be_written_leaves_no_half_file(tmp_path_factory, storage, monkeypatch):
    """The disk is full. The next start makes a key instead of refusing an empty file."""
    path = tmp_path_factory.mktemp("full") / "link.key"

    def full(_fd):
        raise OSError(28, "No space left on device")

    key = links.LinkKey(path, storage)
    with monkeypatch.context() as patch:
        patch.setattr(links.os, "fsync", full)
        for _ in range(2):
            with pytest.raises(links.LinkKeyRefused, match="No space left"):
                key.load()
    assert list(path.parent.iterdir()) == []
    assert not key.made, "a key that is in no file counts as made"
    assert len(links.LinkKey(path, storage).load()) == 32


@pytest.mark.parametrize("platform, variables, expected", [
    ("darwin", {}, "Library/Application Support/VolleyStat/link.key"),
    ("linux", {}, ".config/volleystat/link.key"),
    ("linux", {"XDG_CONFIG_HOME": "/etc/operator"}, "/etc/operator/volleystat/link.key"),
    # The rule of XDG_CONFIG_HOME: a relative path does not count.
    ("linux", {"XDG_CONFIG_HOME": "config"}, ".config/volleystat/link.key"),
    ("linux", {"VOLLEYSTAT_LINK_KEY_FILE": "/keys/volley.key", "XDG_CONFIG_HOME": "/etc/operator"}, "/keys/volley.key"),
    ("darwin", {"VOLLEYSTAT_LINK_KEY_FILE": "/keys/volley.key"}, "/keys/volley.key"),
])
def test_the_key_stands_in_the_operators_configuration_folder(monkeypatch, tmp_path, platform, variables, expected):
    for name in ("VOLLEYSTAT_LINK_KEY_FILE", "XDG_CONFIG_HOME"):
        monkeypatch.delenv(name, raising=False)
    for name, value in variables.items():
        monkeypatch.setenv(name, value)
    monkeypatch.setattr(links.sys, "platform", platform)
    monkeypatch.setattr(links.Path, "home", classmethod(lambda cls: tmp_path))
    assert links.key_path() == tmp_path / expected


@pytest.mark.parametrize("named", ["link.key", "keys/link.key", "../link.key", "~/keys/link.key"])
def test_the_variable_takes_a_full_path_only(monkeypatch, named):
    """A relative path would lie in the folder the server happened to start in, which is a work tree of this public
    repository when the README is followed. No shell expands the ~ of a line in an env file."""
    monkeypatch.setenv(links.KEY_VARIABLE, named)
    with pytest.raises(links.LinkKeyRefused, match="VOLLEYSTAT_LINK_KEY_FILE.*full path") as refused:
        links.key_path()
    assert f"{named!r}" in str(refused.value) and "\n" not in str(refused.value)


@pytest.mark.parametrize("platform", ["darwin", "linux"])
def test_a_process_without_a_home_folder_is_told_to_name_the_key_file(monkeypatch, platform):
    """A container runs the server under a bare user number: no HOME, and no entry in the list of users."""
    import pwd

    def unknown(number):
        raise KeyError(number)

    for name in ("VOLLEYSTAT_LINK_KEY_FILE", "XDG_CONFIG_HOME", "HOME"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(pwd, "getpwuid", unknown)
    monkeypatch.setattr(links.sys, "platform", platform)
    with pytest.raises(links.LinkKeyRefused, match="home folder.*VOLLEYSTAT_LINK_KEY_FILE") as refused:
        links.key_path()
    assert "\n" not in str(refused.value)
    monkeypatch.setenv("VOLLEYSTAT_LINK_KEY_FILE", "/keys/volley.key")
    assert links.key_path() == Path("/keys/volley.key")


# --- sign-up counts and the invite --------------------------------------------------------------------

def seed_signups(connect, creator, *times):
    with connect(write=True) as db:
        db.executemany("INSERT INTO link_signups(creator_id, user_id, at) VALUES(?,NULL,?)", [(creator, at) for at in times])


def limit_of(connect, key, token, now=NOW):
    with connect() as db:
        return links.signup_limit(db, links.look_up(db, key, token, None), now)


def test_a_sign_up_counts_for_the_link_and_for_its_creator(connect, key, storage, captain):
    token, _code = make_invite(connect, key, make_team(connect), captain)
    session_for(storage, "test.yeni")
    new_user = user_id_of(storage, "test.yeni")
    with connect(write=True) as db:
        links.count_signup(db, links.look_up(db, key, token, None), new_user, NOW + 3)
    assert rows(storage, "SELECT signups FROM share_links") == [{"signups": 1}]
    assert rows(storage, "SELECT * FROM link_signups") == [{"creator_id": captain, "user_id": new_user, "at": NOW + 3}]
    # A link whose creator deleted the account goes on counting its own sign-ups.
    with connect(write=True) as db:
        db.execute("DELETE FROM users WHERE id=?", (captain,))
        link = links.look_up(db, key, token, None)
        assert link["created_by"] is None
        links.count_signup(db, link, new_user, NOW + 4)
    assert rows(storage, "SELECT signups FROM share_links") == [{"signups": 2}]
    assert rows(storage, "SELECT * FROM link_signups") == []


def test_a_link_opens_200_accounts(connect, key, storage):
    _team_id, pool_id = make_team(connect)
    last = seed_link(storage, pool_id, now=NOW, signups=199, key=key)
    assert limit_of(connect, key, last["token"]) == (None, None)
    with connect(write=True) as db:
        links.count_signup(db, links.look_up(db, key, last["token"], None), None, NOW)
    assert limit_of(connect, key, last["token"]) == ("LINK", None)


def test_a_creator_opens_400_accounts_in_seven_days_with_all_links(connect, key, storage, captain):
    """The creator's limit is named before the link's. It opens again when the oldest of the newest 400 is seven
    days old, and it does not hold a link whose creator is gone."""
    _team_id, pool_id = make_team(connect)
    link = seed_link(storage, pool_id, created_by=captain, now=NOW, signups=200, key=key)
    seed_signups(connect, captain, *(NOW - 7 * DAY + 100 + n for n in range(399)))
    # One more that just left the window counts no longer.
    seed_signups(connect, captain, NOW - 7 * DAY)
    assert limit_of(connect, key, link["token"]) == ("LINK", None)
    seed_signups(connect, captain, NOW - 1)
    assert limit_of(connect, key, link["token"]) == ("CREATOR", NOW + 100)
    assert limit_of(connect, key, link["token"], NOW + 99.9) == ("CREATOR", NOW + 100)
    assert limit_of(connect, key, link["token"], NOW + 100) == ("LINK", None)
    with connect(write=True) as db:
        db.execute("UPDATE share_links SET created_by=NULL")
    assert limit_of(connect, key, link["token"]) == ("LINK", None)


def test_deleting_a_team_leaves_the_count_of_its_creator_and_the_sweep_ends_it(connect, key, storage, captain):
    team_id, pool_id = make_team(connect)
    link = seed_link(storage, pool_id, created_by=captain, now=NOW, key=key)
    with connect(write=True) as db:
        links.count_signup(db, links.look_up(db, key, link["token"], None), None, NOW)
        links.count_signup(db, links.look_up(db, key, link["token"], None), None, NOW + 1)
        db.execute("DELETE FROM teams WHERE id=?", (team_id,))
    assert rows(storage, "SELECT * FROM share_links") == []
    assert len(rows(storage, "SELECT * FROM link_signups")) == 2
    with connect(write=True) as db:
        assert links.sweep(db, NOW + 7 * DAY) == (0, 1)
    assert rows(storage, "SELECT at FROM link_signups") == [{"at": NOW + 1}]


def test_the_invite_shows_its_secrets_once_and_its_limits_with_iso_times(connect, key, storage, captain):
    _team_id, pool_id = make_team(connect)
    seats = {"starter": {"seats": 6, "taken": 1}}
    with connect() as db:
        assert links.invite_payload(db, pool_id, seats, NOW) is None
    token, code = make_invite(connect, key, (_team_id, pool_id), captain)
    plain = {"kind": "TEAM_INVITE", "state": "LIVE", "closedReason": None, "expiresAt": "2026-11-24T12:00:00Z",
             "seats": seats, "signupLimitReached": None}
    with connect() as db:
        assert links.invite_payload(db, pool_id, seats, NOW) == plain
        assert links.invite_payload(db, pool_id, seats, NOW, (token, code)) == {
            **plain, "token": token, "code": code, "url": None}
    seed_signups(connect, captain, *([NOW - DAY] * 400))
    with connect() as db:
        assert links.invite_payload(db, pool_id, seats, NOW) == {
            **plain, "signupLimitReached": "CREATOR", "signupLimitUntil": "2026-11-23T12:00:00Z"}
    with connect(write=True) as db:
        db.execute("DELETE FROM link_signups")
        db.execute("UPDATE share_links SET signups=200")
        assert links.invite_payload(db, pool_id, seats, NOW) == {**plain, "signupLimitReached": "LINK"}
    # A closed link opens no account at all, so it names no limit.
    close(connect, key, token, "FULL", NOW + 1)
    with connect() as db:
        assert links.invite_payload(db, pool_id, seats, NOW + 1) == {**plain, "state": "CLOSED", "closedReason": "FULL"}


def test_no_look_up_of_a_link_walks_the_whole_table(connect, key):
    """Tombstones stay 30 days, so the table grows with every renewal. Each statement goes through an index."""
    team = make_team(connect)
    asked = []
    with connect(write=True) as db:
        db.set_trace_callback(asked.append)
        token, code = links.create(db, key, kind="TEAM_INVITE", pool_id=team[1], team_id=team[0], match_id=None,
                                   created_by=None, now=NOW, expires_at=NOW + DAY)
        links.look_up(db, key, None, code)
        link = links.look_up(db, key, token, None)
        links.close(db, link, "CLOSED", NOW)
        links.look_up(db, key, None, code)
        links.newest_of_pool(db, team[1])
        db.set_trace_callback(None)
        statements = [text for text in asked if text.startswith(("SELECT", "UPDATE"))]
        assert len(statements) >= 6
        for text in statements:
            plan = " ".join(row["detail"] for row in db.execute("EXPLAIN QUERY PLAN " + text))
            assert "SEARCH share_links" in plan and "SCAN" not in plan, (text, plan)
