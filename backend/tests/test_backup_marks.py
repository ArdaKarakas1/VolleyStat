"""The mark that tells a copy of the database from before a deletion apart (db.DELETIONS, backup.py)."""
import re
import sqlite3
from contextlib import closing

import pytest

from app import admin, backup
from app.db import DELETIONS, migrate, new_id
from tests.helpers import (
    OWNER, as_account, create_team, execute, ready_video, rows, seed_member, seed_open_match, serve, session_for, user_id_of,
)
from tests.test_api import create_match
from tests.webp_fixtures import SOLID_16, logo_body

NO_DELETION = "0" * 16
# Why a table needs no mark of its own. A new table stays out of both lists until somebody decides, and the test
# below fails until then.
EXEMPT = {
    "uploads": "its rows go only with their match",
    "analysis_jobs": "goes with its video",
    "analysis_request_keys": "goes with its job",
    "rally_proposals": "goes with its job",
    "rallies": "goes with its job; a merge keeps the removed rally in rally_corrections",
    "review_cards": "goes with its job; review_decisions keeps every answer",
    "review_decisions": "goes with its job",
    "rally_corrections": "goes with its job",
    "server_clock": "one number that nobody deletes",
    "seat_pools": "goes with its team or its match",
    "open_matches": "goes with its match",
    "backup_state": "holds no word about a person",
    "deletion_marks": "holds the marks",
    "server_run": "says with which settings the server ran, and a restore deletes it",
}


def mark_of(storage) -> str:
    found = rows(storage, "SELECT mark FROM deletion_marks ORDER BY id DESC")
    return found[0]["mark"] if found else NO_DELETION


@pytest.fixture
def client(storage):
    with serve(storage, "none") as signed_in:
        yield signed_in


def test_every_table_is_marked_or_never_copied_or_exempt(storage):
    migrate(storage / "volleystat.sqlite3")
    tables = {row["name"] for row in rows(storage, "SELECT name FROM sqlite_master WHERE type='table'")}
    marked = {name for name, event in DELETIONS if event.startswith("AFTER DELETE")}
    assert not marked & set(backup.STRIPPED) and not marked & EXEMPT.keys() and not EXEMPT.keys() & set(backup.STRIPPED)
    assert tables == marked | set(backup.STRIPPED) | EXEMPT.keys()


def test_a_new_storage_has_no_mark_and_two_starts_make_the_same_file(tmp_path):
    made = []
    for name in ("one", "two"):
        path = tmp_path / name
        migrate(path)
        with closing(sqlite3.connect(path)) as db:
            made.append(list(db.iterdump()))
    assert made[0] == made[1]
    with closing(sqlite3.connect(tmp_path / "one")) as db:
        assert db.execute("SELECT (SELECT COUNT(*) FROM backup_state), (SELECT COUNT(*) FROM deletion_marks)").fetchone() == (0, 0)


def deleted_match(client, storage, _clip):
    match_id = create_match(client)
    return lambda: client.delete(f"/v1/matches/{match_id}")


def deleted_video(client, storage, make_clip):
    video = ready_video(client, make_clip)
    return lambda: client.delete(f"/v1/videos/{video['id']}")


def deleted_account(client, storage, _clip):
    session_for(storage, "test.giden", password="uzun bir parola")
    leaving = as_account(client, storage, "test.giden")
    return lambda: leaving.post("/v1/me/delete", json={"password": "uzun bir parola"})


def deleted_team(client, storage, _clip):
    team = create_team(client)
    return lambda: client.delete(f"/v1/teams/{team['id']}")


def left_team(client, storage, _clip):
    team = create_team(client)
    member = seed_member(storage, team["id"], "test.uye")
    return lambda: as_account(client, storage, "test.uye").delete(f"/v1/teams/{team['id']}/members/{member}")


def lifted_block(client, storage, _clip):
    team = create_team(client)
    member = seed_member(storage, team["id"], "test.uye")
    assert client.delete(f"/v1/teams/{team['id']}/members/{member}").status_code == 204
    return lambda: client.delete(f"/v1/teams/{team['id']}/blocks/{member}")


def with_logo(client) -> str:
    team = create_team(client)["id"]
    assert client.put(f"/v1/teams/{team}/logo", json=logo_body()).status_code == 200
    return team


def replaced_logo(client, storage, _clip):
    team = with_logo(client)
    return lambda: client.put(f"/v1/teams/{team}/logo", json=logo_body(SOLID_16, SOLID_16))


def removed_logo(client, storage, _clip):
    team = with_logo(client)
    return lambda: client.delete(f"/v1/teams/{team}/logo")


def cleared_jersey(client, storage, _clip):
    team = create_team(client)["id"]
    path = f"/v1/teams/{team}/members/{user_id_of(storage)}/jersey"
    assert client.put(path, json={"jersey": 7}).status_code == 200
    return lambda: client.put(path, json={"jersey": None})


def deleted_legacy_match(client, storage, _clip):
    execute(storage, "INSERT INTO matches(id, home_team, away_team, status) VALUES(?,'Eski','Takım','LEGACY')", new_id())
    return lambda: admin.main(["--storage", str(storage), "legacy", "--delete"])


@pytest.mark.parametrize("prepare", [
    deleted_match, deleted_video, deleted_account, deleted_team, left_team, lifted_block, replaced_logo, removed_logo,
    cleared_jersey, deleted_legacy_match], ids=lambda prepare: prepare.__name__)
def test_every_deletion_draws_a_new_mark(client, storage, make_clip, prepare):
    act = prepare(client, storage, make_clip if prepare is deleted_video else None)
    before = mark_of(storage)
    answer = act()
    assert answer == 0 if isinstance(answer, int) else answer.status_code in (200, 204), answer
    after = mark_of(storage)
    assert after != before and re.fullmatch("[0-9a-f]{16}", after)


def test_a_player_who_leaves_an_open_match_draws_a_new_mark(client, storage):
    match_id = seed_open_match(storage, OWNER)["match_id"]
    session_for(storage, "test.oyuncu")
    execute(storage, "INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                     " VALUES(?,?,'STARTER','A','2026-11-17T12:00:00Z')", match_id, user_id_of(storage, "test.oyuncu"))
    before = mark_of(storage)
    execute(storage, "DELETE FROM open_match_players WHERE user_id=?", user_id_of(storage, "test.oyuncu"))
    assert mark_of(storage) != before


@pytest.mark.parametrize("column", ["logo", "logo_small"])
def test_either_picture_of_a_logo_draws_a_new_mark(client, storage, column):
    """The old bytes of one picture are gone from the row, whatever the other one does."""
    team = with_logo(client)
    before = mark_of(storage)
    execute(storage, f"UPDATE teams SET {column}=? WHERE id=?", b"baska", team)
    assert mark_of(storage) != before


def test_a_deletion_that_did_not_commit_leaves_the_mark(storage):
    migrate(storage / "volleystat.sqlite3")
    session_for(storage)
    with closing(sqlite3.connect(storage / "volleystat.sqlite3", isolation_level=None)) as db:
        db.execute("BEGIN")
        db.execute("DELETE FROM users")
        assert db.execute("SELECT mark FROM deletion_marks").fetchone() is not None
        db.execute("ROLLBACK")
    assert mark_of(storage) == NO_DELETION


def test_ordinary_writes_leave_the_mark(client, storage):
    """What no deletion is: a first logo, the same logo again, a number that changes, a sign-out."""
    team = with_logo(client)
    assert client.put(f"/v1/teams/{team}/logo", json=logo_body()).status_code == 200
    for jersey in (7, 8):
        assert client.put(f"/v1/teams/{team}/members/{user_id_of(storage)}/jersey", json={"jersey": jersey}).status_code == 200
    assert client.post("/v1/auth/logout").status_code == 204
    assert mark_of(storage) == NO_DELETION
