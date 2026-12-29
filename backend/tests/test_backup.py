"""Copies of the database in a folder of the operator (backup.py, ADR-0125): what a copy holds, how the copies follow a
deletion, and what a crash, an unplugged disk and a wrong clock leave. Every name is made up."""
import errno
import logging
import os
import random
import shutil
import sqlite3
import subprocess
import sys
import threading
import time
import types
from contextlib import closing
from dataclasses import replace
from pathlib import Path, PurePosixPath, PureWindowsPath

import pytest

from app import backup, links
from app.db import connector, migrate
from app.main import VERSION
from app.storagelock import BACKUP_LOCK_FILE, StorageInUse, StorageLock, in_use
from tests.helpers import (
    OWNER, as_account, create_team, database_bytes, execute, rows, seed_member, serve, session_for, user_id_of, wait_for,
)
from tests.test_api import create_match
from tests.webp_fixtures import LARGE, logo_body

BACKEND = Path(__file__).parent.parent
DAY = 24 * 3600


@pytest.fixture
def storage(tmp_path):
    """Not the whole of tmp_path: the folder of the copies lies beside it."""
    folder = tmp_path / "storage"
    folder.mkdir()
    return folder


@pytest.fixture
def folder(tmp_path):
    made = tmp_path / "kopyalar"
    made.mkdir()
    return made


@pytest.fixture(autouse=True)
def two_disks(monkeypatch):
    """The folders of a test lie on one disk, and the log says so once. Only its own test wants to read that."""
    monkeypatch.setattr(backup, "same_disk", lambda *_: False)


@pytest.fixture
def client(storage, fake_clock):
    with serve(storage, "none", clock=fake_clock) as signed_in:
        yield signed_in


@pytest.fixture
def copies(storage, fake_clock):
    """The copies of the storage without a server: what the command and the thread both use."""
    migrate(storage / backup.DATABASE)
    return backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, fake_clock)


def keeper(storage, folder, clock) -> backup.Keeper:
    """A server process that starts now, without its thread."""
    return backup.Keeper(storage, connector(storage / backup.DATABASE), folder, VERSION, clock)


def names(folder) -> list[str]:
    return sorted(path.name for path in folder.iterdir())


def read(copy, query, *parameters):
    with closing(sqlite3.connect(f"{Path(copy).as_uri()}?mode=ro", uri=True)) as db:
        db.row_factory = sqlite3.Row
        return [dict(row) for row in db.execute(query, parameters)]


def all_bytes(folder) -> bytes:
    return b"".join(path.read_bytes() for path in folder.iterdir())


def delete_user(storage, username) -> None:
    with connector(storage / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM users WHERE username=?", (username,))


def said(caplog) -> list[str]:
    return [record.getMessage() for record in caplog.records if record.name == "app.backup"]


# --- one copy -----------------------------------------------------------------------------------------------

def test_a_copy_holds_the_database_and_nothing_that_lets_somebody_in(client, storage, folder, copies):
    team = create_team(client, "Kuzey Spor")
    assert client.put(f"/v1/teams/{team['id']}/logo", json=logo_body()).status_code == 200
    match_id = create_match(client)
    assert client.post(f"/v1/matches/{match_id}/uploads", json={
        "fileName": "video.mp4", "sizeBytes": 3, "mimeType": "video/mp4", "rightsAttested": True}).status_code == 201
    execute(storage, "INSERT INTO operator_codes(code_hash, kind, created_at, expires_at) VALUES('aa','SIGNUP','x','y')")
    for table in ("sessions", "share_links", "operator_codes"):
        assert rows(storage, f"SELECT 1 FROM {table}"), table

    made = copies.keep(folder, at_once=True).made

    assert names(folder) == [made.name] and made.path.stat().st_size == made.size
    assert made.name == f"volleystat-20261117T120000Z-{made.storage_id}-{backup.NO_DELETION}.sqlite3"
    assert read(made.path, "PRAGMA integrity_check") == [{"integrity_check": "ok"}]
    assert [row["username"] for row in read(made.path, "SELECT username FROM users")] == [OWNER]
    assert read(made.path, "SELECT name, logo FROM teams") == [{"name": "Kuzey Spor", "logo": LARGE}]
    assert [row["id"] for row in read(made.path, "SELECT id FROM matches")] == [match_id]
    for table in backup.STRIPPED:
        assert read(made.path, f"SELECT * FROM {table}") == [], table
    state = read(made.path, "SELECT * FROM backup_state")[0]
    assert (state["copied_at"], state["copied_from"], state["server_version"]) == (
        "2026-11-17T12:00:00Z", str(storage), VERSION)
    # The live database stays as it was: its people are still signed in, and it is no copy.
    assert client.get("/v1/me").status_code == 200
    assert rows(storage, "SELECT copied_at, copied_from, server_version FROM backup_state") == [
        {"copied_at": None, "copied_from": None, "server_version": None}]
    # The key of the links' codes is in no file of the folder, and neither is a digest of an invite.
    key = Path(os.environ[links.KEY_VARIABLE]).read_bytes()
    kept = all_bytes(folder)
    invite = rows(storage, "SELECT token_hash, code_hmac FROM share_links")[0]
    assert key not in kept and invite["token_hash"].encode() not in kept and invite["code_hmac"].encode() not in kept


@pytest.mark.skipif(os.name != "posix", reason="Windows knows no such rights")
def test_only_the_user_of_the_server_reads_a_copy(folder, copies):
    old = os.umask(0)
    try:
        made = copies.keep(folder, at_once=True).made
    finally:
        os.umask(old)
    assert made.path.stat().st_mode & 0o777 == 0o600


def test_a_copy_holds_what_only_the_write_ahead_log_has(storage, folder, copies):
    with closing(sqlite3.connect(storage / backup.DATABASE, isolation_level=None)) as held:
        held.execute("PRAGMA wal_autocheckpoint=0")
        held.execute("INSERT INTO matches(id, home_team, away_team) VALUES('m1','Yalnız Günlükte','B')")
        assert "Yalnız Günlükte".encode() not in (storage / backup.DATABASE).read_bytes()
        made = copies.keep(folder, at_once=True).made
    assert read(made.path, "SELECT home_team FROM matches") == [{"home_team": "Yalnız Günlükte"}]


class During:
    """Stands for the stop signal, which a copy reads between its steps: runs `act` once, in the middle of a copy."""

    def __init__(self, act):
        self.act, self.ran = act, False

    def is_set(self) -> bool:
        if not self.ran:
            self.ran = True
            self.act()
        return False


def test_the_server_reads_and_writes_while_a_copy_is_made(client, storage, folder, fake_clock, monkeypatch):
    """The copy holds one moment of the database. A write in the middle of it waits for nobody and is not in it."""
    monkeypatch.setattr(backup, "STEP_PAGES", 1)
    before = create_match(client)
    written = []

    def act():
        started = time.monotonic()
        written.append(create_match(client))
        written.append(time.monotonic() - started)

    copies = backup.Backups(storage, client.app.state.keeper._backups._connect, VERSION, fake_clock, During(act))
    made = copies.keep(folder, at_once=True).made
    assert [row["id"] for row in read(made.path, "SELECT id FROM matches")] == [before]
    assert client.get(f"/v1/matches/{written[0]}").status_code == 200 and written[1] < 2


def test_a_deletion_during_a_copy_is_in_the_next_one(client, storage, folder, copies, fake_clock, monkeypatch):
    monkeypatch.setattr(backup, "STEP_PAGES", 1)
    match_id = create_match(client)
    during = During(lambda: client.delete(f"/v1/matches/{match_id}"))
    # A server has other connections open. Without one, SQLite empties the log when the last one closes.
    with closing(sqlite3.connect(storage / backup.DATABASE)) as other:
        other.execute("SELECT COUNT(*) FROM matches").fetchone()
        first = backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, fake_clock, during).keep(
            folder, at_once=True).made
        assert read(first.path, "SELECT id FROM matches") == [{"id": match_id}]
        # The deletion could not empty the log while the copy read it. The copy does it at its end.
        assert match_id.encode() not in database_bytes(storage)
    fake_clock.advance(1)
    second = copies.keep(folder)
    assert second.outdated == 1 and names(folder) == [second.made.name]
    assert match_id.encode() not in all_bytes(folder)


def test_a_file_on_its_way_after_a_deletion_is_no_old_one(storage, folder, copies, monkeypatch):
    """Somebody who asks for the state meanwhile reads how many files still hold what was deleted."""
    session_for(storage, "test.giden")
    delete_user(storage, "test.giden")
    seen, real = [], backup.Backups._rebuild
    monkeypatch.setattr(backup.Backups, "_rebuild", lambda *args: (seen.append(copies.known()), real(*args)))
    copies.keep(folder, at_once=True)
    ((mark, known),) = seen
    assert [(copy.mark, copy.whole) for copy in known] == [(mark, False)]


def test_a_deletion_while_the_server_looks_at_the_folder_counts(storage, folder, copies, monkeypatch):
    session_for(storage, "test.giden")
    copies.keep(folder, at_once=True)
    real = backup.Backups._look

    def look(*args):
        seen = real(*args)
        delete_user(storage, "test.giden")
        return seen

    monkeypatch.setattr(backup.Backups, "_look", look)
    assert copies.keep(folder).outdated == 1 and b"test.giden" not in all_bytes(folder)


def test_a_deletion_just_before_a_copy_takes_the_older_ones_at_once(storage, folder, copies, fake_clock, monkeypatch):
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES('m1','A','B')")
    copies.keep(folder, at_once=True)
    fake_clock.advance(1)
    # The deletion comes after the look at the older copies and before the first page is read.
    real = copies._make
    monkeypatch.setattr(copies, "_make", lambda *args: (execute(storage, "DELETE FROM matches"), real(*args))[1])
    kept = copies.keep(folder, at_once=True)
    assert kept.outdated == 1 and names(folder) == [kept.made.name]


def test_a_stop_ends_a_copy_and_leaves_no_file(folder, storage, fake_clock, copies):
    stopping = threading.Event()
    stopping.set()
    with pytest.raises(backup.Stopped):
        backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, fake_clock, stopping).keep(folder, at_once=True)
    assert names(folder) == [] and rows(storage, "SELECT * FROM backup_copies") == []


def test_text_that_a_deleted_row_left_in_the_database_file_is_in_no_copy(storage, folder, copies):
    """SQLite overwrites a deleted row, but the rest of a page that it filled or split keeps old bytes. A page by page
    copy takes them along."""
    draw = random.Random(3)
    live, gone = {}, set()
    with closing(sqlite3.connect(storage / backup.DATABASE, isolation_level=None)) as db:
        for pragma in ("synchronous=OFF", "secure_delete=ON", "foreign_keys=ON"):
            db.execute(f"PRAGMA {pragma}")
        for _ in range(5000):
            if live and draw.random() < 0.47:
                name = draw.choice(sorted(live))
                gone |= {name, live.pop(name)}
                db.execute("DELETE FROM users WHERE username=?", (name,))
            else:
                name, user_id = f"q{draw.getrandbits(64):016x}", f"q{draw.getrandbits(64):016x}"
                db.execute("INSERT INTO users(id, username, display_name, password_hash, created_at, password_changed_at,"
                           " signup_via) VALUES(?,?,?,'x','y','z','OPEN')", (user_id, name, name + "d" * draw.randrange(60)))
                live[name] = user_id
    made = copies.keep(folder, at_once=True).made
    kept = made.path.read_bytes()
    assert len(read(made.path, "SELECT id FROM users")) == len(live) and len(gone) > 4000
    assert [text for text in gone if text.encode() in kept] == []


# --- the copies follow a deletion ---------------------------------------------------------------------------

def test_nothing_of_a_deleted_account_stays_in_the_folder(client, storage, folder, fake_clock):
    """The app says that the server deletes everything it keeps for the account. With copies of several days."""
    leaving = "test.giden"
    session_for(storage, leaving, display_name="Ayrılan Kişi", password="uzun bir parola")
    other = as_account(client, storage, leaving)
    account = user_id_of(storage, leaving)
    team = create_team(other, "Dağılan Takım")
    assert other.put(f"/v1/teams/{team['id']}/logo", json=logo_body()).status_code == 200
    match = other.post("/v1/matches", json={"homeTeamName": "Ayrılan Ev", "awayTeamName": "Ayrılan Konuk"}).json()["id"]
    shared = create_team(client, "Kalan Takım")
    seed_member(storage, shared["id"], leaving, jersey=7)
    looking = keeper(storage, folder, fake_clock)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    texts = [text.encode() for text in (leaving, "Ayrılan Kişi", account, "Dağılan Takım", team["id"], "Ayrılan Ev", match)]
    assert len(names(folder)) == 3
    assert all(text in all_bytes(folder) for text in [*texts, LARGE])

    assert other.post("/v1/me/delete", json={"password": "uzun bir parola"}).status_code == 204
    looking.run_once()

    assert len(names(folder)) == 1
    kept = all_bytes(folder)
    assert [text for text in [*texts, LARGE] if text in kept] == []
    assert "Kalan Takım".encode() in kept
    assert [text for text in texts if text in database_bytes(storage)] == []


def test_old_copies_stay_until_the_fresh_one_is_whole(storage, folder, copies, fake_clock, monkeypatch, caplog):
    session_for(storage, "test.giden")
    first = copies.keep(folder, at_once=True).made
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    # The second file fails its check, as on a disk that writes wrong bytes.
    real, checks = backup._damage, []
    monkeypatch.setattr(backup, "_damage", lambda db: "wrong bytes" if len(checks.append(1) or checks) % 2 == 0 else real(db))
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    assert names(folder) == [first.name]
    assert len(said(caplog)) == 1 and "failed its check" in said(caplog)[0] and "before a deletion: 1." in said(caplog)[0]
    # A copy that failed is not made again at every pass.
    looking.run_once()
    assert len(checks) == 2
    monkeypatch.setattr(backup, "_damage", real)
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert len(names(folder)) == 1 and names(folder) != [first.name]
    assert "in order again" in said(caplog)[-1]


@pytest.mark.parametrize("damaged", ["matches", "matches_status"])
def test_a_damaged_database_makes_no_copy_and_costs_none(storage, folder, copies, fake_clock, damaged):
    """A table, and an index: SQLite writes a copy without a word when only an index is damaged."""
    first = copies.keep(folder, at_once=True).made
    size = (storage / backup.DATABASE).stat().st_size
    with closing(sqlite3.connect(storage / backup.DATABASE)) as db:
        page = db.execute("SELECT rootpage FROM sqlite_master WHERE name=?", (damaged,)).fetchone()[0]
        page_size = db.execute("PRAGMA page_size").fetchone()[0]
    with (storage / backup.DATABASE).open("r+b") as file:
        file.seek((page - 1) * page_size)
        file.write(b"\xff" * page_size)
    assert (storage / backup.DATABASE).stat().st_size == size
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "DAMAGED" and str(storage / backup.DATABASE) in str(refused.value)
    assert names(folder) == [first.name]


def damage(storage) -> None:
    """The page of a table is not what SQLite wrote there."""
    with closing(sqlite3.connect(storage / backup.DATABASE)) as db:
        page = db.execute("SELECT rootpage FROM sqlite_master WHERE name='matches'").fetchone()[0]
        size = db.execute("PRAGMA page_size").fetchone()[0]
    with (storage / backup.DATABASE).open("r+b") as file:
        file.seek((page - 1) * size)
        file.write(b"\xff" * size)


CRASHES = {
    # Where the process dies, and what the folder holds then: finished copies, unfinished files.
    "while it copies": ("real = backup.Backups._copy\n"
                        "def die(self, raw):\n    real(self, raw)\n    os._exit(9)\nbackup.Backups._copy = die", 1, 1),
    "after the check": ("backup._flush = lambda path: os._exit(9)", 1, 2),
    "before the name": ("os.replace = lambda *paths: os._exit(9)", 1, 2),
    "after the name": ("real = os.replace\ndef die(*paths):\n    real(*paths)\n    os._exit(9)\nos.replace = die", 2, 1),
    "before the old copy goes": ("backup.Backups._drop = lambda *_: os._exit(9)", 2, 0),
    "before the old copy's row goes": ("real = Path.unlink\ndef die(self, missing_ok=False):\n"
                                       "    real(self, missing_ok=missing_ok)\n"
                                       "    if self.name.startswith('volleystat-'): os._exit(9)\nPath.unlink = die", 1, 0),
}


@pytest.mark.parametrize("where", CRASHES)
def test_the_next_start_finishes_what_a_crash_left(storage, folder, copies, fake_clock, where):
    patch, finished, unfinished = CRASHES[where]
    session_for(storage, "test.giden")
    session_for(storage, "test.kalan")
    first = copies.keep(folder, at_once=True).made
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    program = (f"import os\nfrom pathlib import Path\nfrom app import backup\nfrom app.db import connector\n{patch}\n"
               "class Clock:\n    time = staticmethod(lambda: %r)\n    monotonic = staticmethod(lambda: 5.0)\n"
               "storage, folder = Path(%r), Path(%r)\n"
               "backup.Keeper(storage, connector(storage / backup.DATABASE), folder, %r, Clock).run_once()\n"
               % (fake_clock.time(), str(storage), str(folder), VERSION))
    died = subprocess.run([sys.executable, "-c", program], cwd=BACKEND, capture_output=True, text=True, timeout=60)
    assert died.returncode == 9, died
    found = names(folder)
    assert (len([name for name in found if name.startswith("volleystat-")]),
            len([name for name in found if name.endswith((".raw", ".new"))])) == (finished, unfinished), found
    # As long as the old copy is there, the table says so.
    known = {copy.name for copy in copies.known()[1]}
    assert {name for name in found if name.startswith("volleystat-")} <= known

    keeper(storage, folder, fake_clock).run_once()

    after = names(folder)
    assert len(after) == 1 and after != [first.name] and after == [copy.name for copy in copies.known()[1]]
    assert b"test.giden" not in all_bytes(folder) and b"test.kalan" in all_bytes(folder)


@pytest.mark.parametrize("deleted", [True, False])
@pytest.mark.parametrize("where", ["while it copies", "after the check", "before the name", "after the name"])
def test_the_first_copy_by_hand_that_died_leaves_nothing(storage, folder, copies, fake_clock, where, deleted):
    """The operator closes the terminal in the middle of `backup --to`. No setting names the folder and no copy was there
    before, and still the server finds the file with every row of the database, the sessions among them."""
    session_for(storage, "test.giden")
    token = rows(storage, "SELECT token_hash FROM sessions")[0]["token_hash"].encode()
    program = (f"import os\nfrom pathlib import Path\nfrom app import backup\nfrom app.db import connector\n{CRASHES[where][0]}\n"
               "storage, folder = Path(%r), Path(%r)\n"
               "backup.Backups(storage, connector(storage / backup.DATABASE), %r).keep(folder, at_once=True)\n"
               % (str(storage), str(folder), VERSION))
    died = subprocess.run([sys.executable, "-c", program], cwd=BACKEND, capture_output=True, text=True, timeout=60)
    assert died.returncode == 9, died
    # From the check on the sessions are deleted in the file, and some builds of SQLite overwrite them there at once.
    assert b"test.giden" in all_bytes(folder) and (token in all_bytes(folder) or where != "while it copies")
    assert {name for name in names(folder) if name.endswith((".raw", ".sqlite3"))} <= {copy.name for copy in copies.known()[1]}
    if deleted:
        delete_user(storage, "test.giden")

    keeper(storage, None, fake_clock).run_once()

    assert token not in all_bytes(folder) and [name for name in names(folder) if name.startswith(".")] == []
    assert names(folder) == [copy.name for copy in copies.known()[1]] and all(copy.whole for copy in copies.known()[1])
    assert not deleted or b"test.giden" not in all_bytes(folder)


@pytest.mark.parametrize("empty", [False, True])
def test_a_disk_that_is_pulled_out_during_a_copy_is_cleaned_when_it_is_back(storage, folder, fake_clock, caplog, empty):
    """The file on it holds the whole database, and nothing of it could be removed. Some systems leave an empty folder
    where the disk was."""
    migrate(storage / backup.DATABASE)
    session_for(storage, "test.giden")
    away = folder.with_name("cekmecede")
    connect = connector(storage / backup.DATABASE)
    copies = backup.Backups(storage, connect, VERSION, fake_clock,
                            During(lambda: (folder.rename(away), folder.mkdir() if empty else None)))
    with pytest.raises(backup.Refused):
        copies.keep(folder, at_once=True)
    left = names(away)
    assert left and [copy.name for copy in copies.known()[1]] == [name for name in left if name.endswith(".raw")]
    looking = keeper(storage, None, fake_clock)
    looking.run_once()
    assert ("shows none" if empty else "is not there") in said(caplog)[0]
    if empty:
        folder.rmdir()
    away.rename(folder)
    looking.run_once()
    assert names(folder) == [] and copies.known()[1] == []


@pytest.mark.parametrize("by", ["busy", "hand"])
def test_a_first_copy_that_failed_does_not_close_the_folder(storage, folder, copies, fake_clock, monkeypatch, caplog, by):
    """The unfinished file went and its row did not: the database was busy at that moment, or somebody tidied up. This
    is the folder of the setting, and nothing says that its disk is away. Another stick of the same make would look like
    this too, so the row stays until the operator says that the file is gone."""
    def busy(*_args):
        raise sqlite3.OperationalError("database is locked")

    with monkeypatch.context() as patch:
        patch.setattr(backup, "_flush", busy)
        if by == "busy":
            patch.setattr(backup.Backups, "_forget", busy)
        else:
            patch.setattr(backup.Backups, "_give_up", lambda *_: None)
        with pytest.raises(backup.Refused):
            copies.keep(folder, at_once=True)
    for name in names(folder):
        (folder / name).unlink()
    lost = [copy.name for copy in copies.known()[1]]
    assert lost and not [copy for copy in copies.known()[1] if copy.whole]
    assert copies.obstacle(folder).code == "OTHER_DISK"
    with monkeypatch.context() as patch:
        # The folder went while the server looked, so nobody knows where it lay.
        patch.setattr(backup, "_place", lambda _path: None)
        assert copies.obstacle(folder).code == "NOT_THE_FOLDER"
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    assert len(names(folder)) == 1 and sorted(copy.name for copy in copies.known()[1]) == sorted([*names(folder), *lost])
    assert len(said(caplog)) == 1 + 1 and "invites" in said(caplog)[0] and "another disk" in said(caplog)[1]
    copies.forget(folder)
    assert [copy.name for copy in copies.known()[1]] == names(folder) and copies.obstacle(folder) is None


@pytest.mark.parametrize("by_setting", [True, False])
def test_a_first_copy_that_died_on_one_of_two_like_sticks_is_remembered(storage, folder, copies, fake_clock, caplog,
                                                                        monkeypatch, by_setting):
    """Two new sticks from one factory: the folder lies at the same place on both. The first copy dies on one of them,
    and the other one stands at the path when the server looks."""
    real = backup._place
    monkeypatch.setattr(backup, "_place", lambda path: ("1:1:", real(path)[1]))
    session_for(storage, "test.giden")
    session_for(storage, "test.kalan")
    first, second = folder.with_name("birinci"), folder.with_name("ikinci")
    with monkeypatch.context() as patch:
        patch.setattr(backup.Backups, "_rebuild", lambda *_: (_ for _ in ()).throw(sqlite3.OperationalError("killed")))
        patch.setattr(backup.Backups, "_give_up", lambda *_: None)
        with pytest.raises(backup.Refused):
            copies.keep(folder, at_once=True)
    left = names(folder)
    assert len(left) == 1 and b"test.giden" in all_bytes(folder)
    folder.rename(first)
    folder.mkdir()
    looking = keeper(storage, folder if by_setting else None, fake_clock)
    looking.run_once()
    # The stick that is there gets its copy, and the server goes on asking for the other one.
    assert len(names(folder)) == by_setting and left[0] in [copy.name for copy in copies.known()[1]]
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    looking.run_once()
    assert len(names(folder)) == by_setting and b"test.giden" not in all_bytes(folder)
    assert "another disk" in said(caplog)[-1] and "before a deletion: 1." in said(caplog)[-1]
    folder.rename(second)
    first.rename(folder)
    fake_clock.advance(60)
    for _pass in range(2):
        looking.run_once()
        fake_clock.advance(backup.RETRY_SECONDS)
    assert b"test.giden" not in all_bytes(folder) and not [name for name in names(folder) if name.startswith(".")]
    assert left[0] not in [copy.name for copy in copies.known()[1]]


def test_the_server_answers_while_the_disk_of_a_failed_copy_does_not(storage, folder, copies, monkeypatch):
    """A disk that hangs keeps whoever asks it. Nobody asks it while the writer lock is held."""
    asked, real = [], os.stat

    def stat(path, *args, **kwargs):
        if str(path).startswith(str(folder)):
            with closing(sqlite3.connect(storage / backup.DATABASE, timeout=0, isolation_level=None)) as db:
                db.execute("BEGIN IMMEDIATE")
                db.execute("ROLLBACK")
            asked.append(path)
        return real(path, *args, **kwargs)

    def fail(*_args):
        for name in ("exists", "is_file"):
            monkeypatch.setattr(Path, name, lambda self: _is_there(stat, self))
        raise OSError(5, "Input/output error")

    monkeypatch.setattr(backup, "_flush", fail)
    with pytest.raises(backup.Refused):
        copies.keep(folder, at_once=True)
    assert asked and names(folder) == [] and copies.known()[1] == []


def _is_there(stat, path) -> bool:
    try:
        stat(path)
    except FileNotFoundError:
        return False
    return True


# --- the folder is not there ---------------------------------------------------------------------------------

def test_an_unplugged_disk_is_remembered_over_a_restart_and_caught_up(storage, folder, copies, fake_clock, caplog):
    session_for(storage, "test.giden")
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    unplugged = folder.with_name("cekmecede")
    folder.rename(unplugged)
    caplog.clear()
    # Without a reason nobody looks for the disk.
    looking.run_once()
    assert said(caplog) == []

    delete_user(storage, "test.giden")
    looking.run_once()
    looking.run_once()
    assert len(said(caplog)) == 1
    assert str(folder) in said(caplog)[0] and "before a deletion: 1." in said(caplog)[0]
    assert not folder.exists() and b"test.giden" in all_bytes(unplugged)

    # The night comes, and the server starts without the disk.
    caplog.clear()
    restarted = keeper(storage, folder, fake_clock)
    restarted.run_once()
    assert len(said(caplog)) == 1 and "before a deletion: 1." in said(caplog)[0]
    mark, known = copies.known()
    assert [copy.mark != mark for copy in known] == [True]

    unplugged.rename(folder)
    restarted.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)
    assert "in order again" in said(caplog)[-1]


def test_a_folder_of_the_command_follows_a_deletion_too(storage, folder, tmp_path, copies, fake_clock, monkeypatch):
    """The operator made a copy by hand on a stick. No setting names it."""
    session_for(storage, "test.giden")
    copies.keep(folder, at_once=True)
    looking = keeper(storage, None, fake_clock)
    looking.run_once()
    fake_clock.advance(3 * DAY)
    with monkeypatch.context() as patch:
        asked = []
        patch.setattr(backup, "_place", asked.append)
        looking.run_once()
    # It gets no daily copy, and nobody wakes its disk.
    assert asked == [] and len(names(folder)) == 1 and b"test.giden" in all_bytes(folder)
    delete_user(storage, "test.giden")
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)


def test_copies_of_one_name_in_two_folders_are_two(storage, folder, tmp_path, copies, fake_clock):
    """Two copies of one second. The one on the disk that is away is still known when the other one goes."""
    away = tmp_path / "ikinci"
    away.mkdir()
    session_for(storage, "test.giden")
    first, second = (copies.keep(place, at_once=True).made for place in (folder, away))
    assert first.name == second.name
    away.rename(tmp_path / "cekmecede")
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    looking = keeper(storage, None, fake_clock)
    looking.run_once()
    mark, known = copies.known()
    assert [(copy.folder, copy.name) for copy in known if copy.mark != mark] == [(away, second.name)]
    (tmp_path / "cekmecede").rename(away)
    looking.run_once()
    assert b"test.giden" not in all_bytes(folder) + all_bytes(away) and len(names(folder)) == len(names(away)) == 1


def test_the_empty_place_of_an_unplugged_disk_gets_no_copy(storage, folder, copies, fake_clock, caplog):
    session_for(storage, "test.giden")
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    disk = folder.with_name("disk")
    folder.rename(disk)
    folder.mkdir()
    delete_user(storage, "test.giden")
    caplog.clear()
    fake_clock.advance(2 * DAY)
    looking.run_once()
    assert names(folder) == [] and "shows none of them now" in said(caplog)[0]
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "NOT_THE_FOLDER"
    # The disk is gone for good, and the operator says so.
    assert copies.forget(folder) == 1
    looking.run_once()
    assert len(names(folder)) == 1


@pytest.mark.parametrize("same_place", [False, True])
def test_two_disks_take_turns_at_one_path(storage, folder, copies, fake_clock, caplog, monkeypatch, same_place):
    """Two sticks of one name, or two that both get the letter D. The server never sees both, and a deletion has to
    reach both. Two sticks from one factory can also lie at the same place for the system."""
    if same_place:
        real = backup._place
        monkeypatch.setattr(backup, "_place", lambda path: ("1:1:", real(path)[1]))
    session_for(storage, "test.giden")
    session_for(storage, "test.kalan")
    first, second = folder.with_name("birinci"), folder.with_name("ikinci")
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    folder.rename(first)
    folder.mkdir()
    # What the program itself tells the operator to do with an empty disk.
    assert copies.forget(folder) == 0
    fake_clock.advance(DAY)
    looking.run_once()
    old = names(folder)
    assert len(old) == 1

    # The first one comes back. Its copy joins the table, and the copy on the other one is not forgotten.
    folder.rename(second)
    first.rename(folder)
    fake_clock.advance(DAY)
    looking.run_once()
    assert {copy.name for copy in copies.known()[1]} == {*names(folder), *old}
    delete_user(storage, "test.giden")
    caplog.clear()
    looking.run_once()
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)
    mark, known = copies.known()
    assert [copy.name for copy in known if copy.mark != mark] == old
    assert len(said(caplog)) == 1 and "another disk" in said(caplog)[0] and "before a deletion: 1." in said(caplog)[0]

    folder.rename(first)
    second.rename(folder)
    # The old copy of the other disk waits ten minutes only while the folder stays as it is.
    fake_clock.advance(backup.PASS_SECONDS)
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)
    mark, known = copies.known()
    assert [copy for copy in known if copy.mark != mark] == []


def test_a_forgotten_disk_that_is_back_is_cleaned(storage, folder, copies, fake_clock, caplog):
    """The operator swapped two sticks of one name and forgot the first one, as the program itself says. Then somebody
    deleted an account, and the first one is back. No row speaks of its copy."""
    session_for(storage, "test.giden")
    session_for(storage, "test.kalan")
    first, second = folder.with_name("birinci"), folder.with_name("ikinci")
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    folder.rename(first)
    folder.mkdir()
    copies.forget(folder)
    fake_clock.advance(60)
    looking.run_once()
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)

    folder.rename(second)
    first.rename(folder)
    assert [copy.name for copy in copies.unknown(folder)] == names(folder)
    assert all(copy.mark != copies.known()[0] for copy in copies.unknown(folder))
    fake_clock.advance(backup.PASS_SECONDS)
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder) and copies.unknown(folder) == []
    assert not [line for line in said(caplog) if "shows none" in line]


def test_an_old_file_that_waits_does_not_make_the_next_deletion_wait(storage, folder, copies, fake_clock):
    """One old copy lies on a disk that is away. Every later deletion reaches the disk that is there at once."""
    session_for(storage, "test.giden")
    session_for(storage, "test.sonraki")
    execute(storage, "INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk)"
                     " VALUES(?,'volleystat-20260101T000000Z-0a1b2c3d-0000000000000001.sqlite3','0000000000000001',1,1,1,"
                     "'zzzzzzzz')", str(folder))
    (folder / f"volleystat-20260101T000000Z-{copies._storage_id()}-0000000000000001.sqlite3").write_bytes(b"")
    looking = keeper(storage, folder, fake_clock)
    for leaving in ("test.giden", "test.sonraki"):
        delete_user(storage, leaving)
        fake_clock.advance(backup.PASS_SECONDS)
        looking.run_once()
        assert len(names(folder)) == 1 and leaving.encode() not in all_bytes(folder)
        assert copies.obstacle(folder).code == "OTHER_DISK"


def test_an_unfinished_file_on_the_other_disk_is_said(storage, folder, copies, fake_clock):
    """It holds the whole database, whatever its mark says."""
    copies.keep(folder, at_once=True)
    execute(storage, "INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk)"
                     " VALUES(?,'.volleystat-unfinished-0a1b2c3d-0a1b2c3d.raw',?,1,0,0,'zzzzzzzz')", str(folder),
            backup.NO_DELETION)
    for problem in (copies.keep(folder).problem, copies.obstacle(folder)):
        assert problem.code == "OTHER_DISK" and problem.values["count"] == 1


def test_the_copies_of_two_disks_that_lie_together_are_on_one(storage, folder, copies, fake_clock):
    """Somebody moved the files of one stick to the other. A file that goes later is not looked for on the old one."""
    looking = keeper(storage, folder, fake_clock)
    for _day in range(2):
        looking.run_once()
        fake_clock.advance(DAY)
    moved = names(folder)[0]
    execute(storage, "UPDATE backup_copies SET disk='zzzzzzzz' WHERE name=?", moved)
    looking.run_once()
    assert len({copy.disk for copy in copies.known()[1]}) == 1
    (folder / moved).unlink()
    fake_clock.advance(DAY)
    looking.run_once()
    assert sorted(copy.name for copy in copies.known()[1]) == names(folder)


def test_a_copy_that_somebody_deleted_by_hand_is_not_looked_for(storage, folder, copies, fake_clock):
    """It lay beside others that are still there, so it lies on no other disk."""
    looking = keeper(storage, folder, fake_clock)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    (folder / names(folder)[1]).unlink()
    looking.run_once()
    assert sorted(copy.name for copy in copies.known()[1]) == names(folder)


@pytest.mark.parametrize("renamed", [False, True])
def test_a_folder_under_two_names_is_one_folder(storage, folder, tmp_path, copies, fake_clock, renamed, caplog):
    """A link here. On Windows and macOS a letter in another case does it."""
    link = tmp_path / "baglanti"
    link.symlink_to(folder, target_is_directory=True)
    session_for(storage, "test.giden")
    if renamed:
        # The setting named the link first, and the link goes away later.
        keeper(storage, link, fake_clock).run_once()
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    # `status` asks without a pass of the server before it.
    assert copies.obstacle(link) is None and copies.obstacle(folder) is None
    if renamed:
        link.unlink()
    else:
        fake_clock.advance(60)
        copies.keep(link, at_once=True)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    assert len(names(folder)) == 3
    delete_user(storage, "test.giden")
    looking.run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)
    assert [(copy.folder, copy.name) for copy in copies.known()[1]] == [(folder, names(folder)[0])]
    assert not [line for line in said(caplog) if "shows none" in line]


def test_a_disk_that_comes_back_under_another_path_is_the_same_disk(storage, folder, tmp_path, copies, fake_clock, caplog):
    """Windows gives the disk E: in place of D:, and the operator changes the setting. A renamed folder stands for that
    here. The server must not go on looking for the files it has removed itself."""
    session_for(storage, "test.giden")
    looking = keeper(storage, folder, fake_clock)
    for _day in range(2):
        looking.run_once()
        fake_clock.advance(DAY)
    elsewhere = tmp_path / "baska harf"
    folder.rename(elsewhere)
    looking = keeper(storage, elsewhere, fake_clock)
    looking.run_once()
    assert len(names(elsewhere)) == 3
    delete_user(storage, "test.giden")
    caplog.clear()
    looking.run_once()
    assert len(names(elsewhere)) == 1 and b"test.giden" not in all_bytes(elsewhere)
    assert [(copy.folder, copy.name) for copy in copies.known()[1]] == [(elsewhere, names(elsewhere)[0])]
    assert not [line for line in said(caplog) if str(folder) in line]


@pytest.mark.parametrize("sign", ["there", "another name", "another place"])
def test_a_folder_that_only_looks_like_the_missing_one_is_another(storage, folder, tmp_path, copies, sign):
    """The path is there, or no file of it shows here, or the files were copied to another disk. The old copies on the first
    disk stay in the table then."""
    made = copies.keep(folder, at_once=True).made
    second = tmp_path / "ikinci"
    if sign == "there":
        shutil.copytree(folder, second)
        execute(storage, "UPDATE backup_copies SET disk=?", backup._place(second)[0] + "0a1b2c3d")
    else:
        folder.rename(second)
        if sign == "another name":
            (second / made.name).unlink()
        else:
            execute(storage, "UPDATE backup_copies SET disk='1:1:0a1b2c3d'")
    copies._one_path(second)
    assert [copy.folder for copy in copies.known()[1]] == [folder]


def test_only_the_disk_that_moved_takes_its_rows_along(storage, folder, tmp_path, copies):
    """Two disks took turns at the old path. The other one is still away, and its old files are still looked for there. A
    folder that is not there is no disk that moved."""
    made = copies.keep(folder, at_once=True).made
    execute(storage, "INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk)"
                     " VALUES(?,'volleystat-20260101T000000Z-0a1b2c3d-0000000000000001.sqlite3','0000000000000001',1,1,1,"
                     "'zzzzzzzz')", str(folder))
    second = tmp_path / "ikinci"
    copies._one_path(second)
    assert {copy.folder for copy in copies.known()[1]} == {folder}
    folder.rename(second)
    copies._one_path(second)
    assert {(copy.folder, copy.name == made.name) for copy in copies.known()[1]} == {(second, True), (folder, False)}


def test_a_folder_is_forgotten_under_its_other_name_too(storage, folder, tmp_path, copies):
    link = tmp_path / "baglanti"
    link.symlink_to(folder, target_is_directory=True)
    copies.keep(folder, at_once=True).made.path.unlink()
    assert copies.obstacle(link).code == "NOT_THE_FOLDER"
    assert copies.forget(link) == 0 and copies.known()[1] == []


@pytest.mark.parametrize("platform, one, other, same", [
    ("win32", r"D:\Yedek", r"d:\yedek", True),
    ("win32", r"D:\Yedek", "D:/Yedek", True),
    ("darwin", "/Volumes/Yedek", "/volumes/yedek", True),
    ("darwin", "/Volumes/Yede\u015f", "/Volumes/Yedes\u0327", True),
    ("linux", "/media/Yedek", "/media/yedek", False),
    ("linux", "/media/Yede\u015f", "/media/Yedes\u0327", False),
])
def test_the_letters_that_name_one_folder(platform, one, other, same):
    assert (backup._spelling(one, platform) == backup._spelling(other, platform)) is same


def test_only_copies_that_are_gone_are_forgotten(storage, folder, tmp_path, copies):
    made = copies.keep(folder, at_once=True).made
    for asked, code in ((folder, "STILL_THERE"), (tmp_path / "hic", "NOT_KNOWN")):
        with pytest.raises(backup.Refused) as refused:
            copies.forget(asked)
        assert refused.value.code == code
    assert [copy.name for copy in copies.known()[1]] == [made.name]


def test_the_server_makes_no_folder(storage, folder, copies, fake_clock, caplog):
    missing = folder / "yeni"
    looking = keeper(storage, missing, fake_clock)
    looking.run_once()
    looking.run_once()
    assert not missing.exists() and len(said(caplog)) == 1 and str(missing) in said(caplog)[0]
    missing.mkdir()
    looking.run_once()
    assert len(names(missing)) == 1


# --- what can not be removed --------------------------------------------------------------------------------

@pytest.fixture
def locked(monkeypatch):
    """Names of files that another program holds open, as on Windows."""
    held, real = set(), Path.unlink

    def unlink(self, missing_ok=False):
        if self.name in held:
            raise PermissionError(13, "Permission denied")
        real(self, missing_ok=missing_ok)

    monkeypatch.setattr(Path, "unlink", unlink)
    return held


def test_a_copy_that_can_not_be_removed_protects_no_other(storage, folder, copies, fake_clock, caplog, locked):
    session_for(storage, "test.giden")
    looking = keeper(storage, folder, fake_clock)
    for _day in range(5):
        looking.run_once()
        fake_clock.advance(DAY)
    held = names(folder)[-1]
    locked.add(held)
    delete_user(storage, "test.giden")
    caplog.clear()
    looking.run_once()

    assert len(names(folder)) == 2 and held in names(folder)
    mark, known = copies.known()
    assert [copy.name for copy in known if copy.mark != mark] == [held]
    assert len(said(caplog)) == 1 and held in said(caplog)[0] and "before a deletion: 1." in said(caplog)[0]
    # The daily copies go on, and so does their number.
    for _day in range(backup.KEEP_DAYS + 3):
        fake_clock.advance(DAY)
        looking.run_once()
    assert len(names(folder)) == backup.KEEP_DAYS + 1 and len(said(caplog)) == 1

    locked.clear()
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert len(names(folder)) == backup.KEEP_DAYS and b"test.giden" not in all_bytes(folder)
    assert "in order again" in said(caplog)[-1] and "removed: 1." in said(caplog)[-1]


def test_a_copy_that_can_not_make_room_costs_no_try(storage, folder, copies, fake_clock, small_disk, locked):
    """The disk is full, and another program holds the copy that had to go. A copy that starts all the same would fill
    the disk to its last byte."""
    small_disk.size = 10 ** 9
    for _day in range(2):
        copies.keep(folder, at_once=True)
        fake_clock.advance(DAY)
    before = names(folder)
    locked.add(before[0])
    small_disk.size = copies._room(folder)[0] + (folder / before[1]).stat().st_size + 100_000
    assert copies.obstacle(folder) is None
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "NO_SPACE" and names(folder) == before


def test_a_copy_that_was_stopped_after_it_got_its_name_is_remembered(storage, folder, copies, fake_clock, monkeypatch):
    """The operator stops the command at the last step. The whole copy lies in a folder that no setting names, so its row
    has to stay."""
    session_for(storage, "test.giden")
    real, calls = backup._remove, []

    def remove(path):
        calls.append(path)
        if len(calls) == 1:
            raise KeyboardInterrupt
        return real(path)

    with monkeypatch.context() as patch:
        patch.setattr(backup, "_remove", remove)
        with pytest.raises(KeyboardInterrupt):
            copies.keep(folder, at_once=True)
    assert len(names(folder)) == 1 and [copy.name for copy in copies.known()[1]] == names(folder)
    delete_user(storage, "test.giden")
    keeper(storage, None, fake_clock).run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)


def test_a_look_that_breaks_waits_like_a_failed_copy(storage, folder, copies, fake_clock, monkeypatch, caplog):
    def breaks(*_args, **_kwargs):
        raise RuntimeError("a mistake in the program")

    monkeypatch.setattr(backup.Backups, "keep", breaks)
    looking = keeper(storage, folder, fake_clock)
    for wait, lines in ((0, 1), (backup.PASS_SECONDS, 1), (backup.RETRY_SECONDS, 2)):
        fake_clock.advance(wait)
        looking.run_once()
        assert len(said(caplog)) == lines


def test_an_unfinished_file_that_can_not_be_removed_is_remembered(storage, folder, copies, fake_clock, caplog, monkeypatch, locked):
    """It holds the sessions, and the folder is one that no setting names."""
    session_for(storage, "test.giden")
    real = backup._private_file
    monkeypatch.setattr(backup, "_private_file", lambda path: (locked.add(path.name), real(path))[1])
    kept = copies.keep(folder, at_once=True)
    raw = next(iter(name for name in names(folder) if name.endswith(".raw")))
    assert kept.made.path.is_file() and {copy.name: copy.whole for copy in copies.known()[1]} == {kept.made.name: True, raw: False}
    looking = keeper(storage, None, fake_clock)
    looking.run_once()
    assert raw in said(caplog)[0]
    locked.clear()
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert names(folder) == [kept.made.name] == [copy.name for copy in copies.known()[1]]


def test_the_row_of_an_old_copy_goes_after_its_removal_is_on_the_disk(storage, folder, copies, fake_clock, monkeypatch):
    """A power cut can bring the file back. Without its row nobody would look into a folder that no setting names."""
    first = copies.keep(folder, at_once=True).made
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES('m1','A','B')")
    execute(storage, "DELETE FROM matches")
    fake_clock.advance(60)
    seen, real = [], backup._flush_folder

    def flush(path):
        real(path)
        seen.append((first.path.exists(), first.name in {copy.name for copy in copies.known()[1]}))

    monkeypatch.setattr(backup, "_flush_folder", flush)
    copies.keep(folder)
    assert seen[-1] == (False, True) and first.name not in {copy.name for copy in copies.known()[1]}


def test_a_disk_that_goes_while_the_old_copies_go_keeps_its_rows(storage, folder, copies, fake_clock, monkeypatch):
    session_for(storage, "test.giden")
    copies.keep(folder, at_once=True)
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    away, real = folder.with_name("cekmecede"), copies._drop
    monkeypatch.setattr(copies, "_drop", lambda *args: (folder.exists() and folder.rename(away), real(*args))[1])
    copies.keep(folder)
    monkeypatch.setattr(copies, "_drop", real)
    mark, known = copies.known()
    assert len(names(away)) == 2 and [copy.mark != mark for copy in known] == [False, True]
    away.rename(folder)
    keeper(storage, None, fake_clock).run_once()
    assert len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder)


# --- a small disk -------------------------------------------------------------------------------------------

@pytest.fixture
def small_disk(monkeypatch, folder):
    """A disk that has room for so many bytes in the folder of the copies, and no other."""
    monkeypatch.setattr(backup, "SPARE_BYTES", 0)
    disk = types.SimpleNamespace(size=0)

    def usage(path):
        assert Path(path) == folder
        used = sum(file.stat().st_size for file in folder.iterdir())
        return shutil._ntuple_diskusage(disk.size, used, max(disk.size - used, 0))

    monkeypatch.setattr(backup.shutil, "disk_usage", usage)
    return disk


def test_a_copy_needs_room_for_two_files_of_the_database_and_its_log(storage, folder, copies, small_disk):
    """The first file and the second one stand side by side, and the log counts as well: the copy holds its pages."""
    with closing(sqlite3.connect(storage / backup.DATABASE, isolation_level=None)) as held:
        held.execute("PRAGMA wal_autocheckpoint=0")
        for number in range(200):
            held.execute("INSERT INTO matches(id, home_team, away_team) VALUES(?,'A','B')", (f"m{number}",))
        copies._storage_id()
        log = (storage / (backup.DATABASE + "-wal")).stat().st_size
        needed = 2 * ((storage / backup.DATABASE).stat().st_size + log)
        assert log > 100_000
        small_disk.size = needed - 1
        with pytest.raises(backup.Refused) as refused:
            copies.keep(folder, at_once=True)
        assert refused.value.code == "NO_SPACE" and refused.value.values["needed"] == needed and names(folder) == []
        assert copies.obstacle(folder).code == "NO_SPACE"
        small_disk.size = needed
        assert copies.obstacle(folder) is None and copies.keep(folder, at_once=True).made


def test_an_old_copy_beside_a_fresh_one_counts_as_room(storage, folder, copies, fake_clock, small_disk):
    """The server removes it before it makes another copy, so the disk is not too small."""
    small_disk.size = 10 ** 9
    first = copies.keep(folder, at_once=True).made
    old = first.path.read_bytes()
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES('m1','A','B')")
    execute(storage, "DELETE FROM matches")
    fake_clock.advance(60)
    copies.keep(folder)
    first.path.write_bytes(old)
    used, needed = sum(path.stat().st_size for path in folder.iterdir()), copies._room(folder)[0]
    small_disk.size = used + needed - len(old)
    assert copies.obstacle(folder) is None
    small_disk.size -= 1
    assert copies.obstacle(folder).code == "NO_SPACE"
    # The row that goes is a write, and the log it lands in counts as well.
    small_disk.size += 100_000
    assert copies.keep(folder, at_once=True).outdated == 1 and not first.path.exists()


def test_old_copies_make_room_for_the_fresh_one(storage, folder, copies, fake_clock, small_disk, monkeypatch, caplog):
    """A small stick is full of daily copies. All of them have to go after a deletion, and one stays until the fresh one
    is whole."""
    session_for(storage, "test.giden")
    monkeypatch.setattr(backup, "SPARE_BYTES", 2_000_000)
    small_disk.size = 10 ** 9
    looking = keeper(storage, folder, fake_clock)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    old = names(folder)
    size = (storage / backup.DATABASE).stat().st_size
    used = sum(path.stat().st_size for path in folder.iterdir())
    delete_user(storage, "test.giden")
    # Without the newest one there would be room, and that one has to stay.
    small_disk.size = used + 2 * size + backup.SPARE_BYTES - sum((folder / name).stat().st_size for name in old[:-1]) - 1
    caplog.clear()
    looking.run_once()
    assert names(folder) == old and "bytes free" in said(caplog)[0] and "before a deletion: 3." in said(caplog)[0]
    assert copies.obstacle(folder).code == "NO_SPACE"

    small_disk.size += 1
    assert copies.obstacle(folder) is None
    during, real = [], backup.Backups._copy
    monkeypatch.setattr(backup.Backups, "_copy", lambda self, raw: (during.append(names(folder)), real(self, raw))[1])
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert [name for name in during[0] if name.endswith(".sqlite3")] == old[-1:]
    assert len(names(folder)) == 1 and names(folder) != old[-1:] and b"test.giden" not in all_bytes(folder)
    assert "in order again" in said(caplog)[-1] and "removed: 3." in said(caplog)[-1]


def test_the_daily_copies_go_on_when_the_disk_is_full(storage, folder, copies, fake_clock, small_disk, caplog):
    """A small stick has room for a few days only. The oldest day goes, and the copy of today is always there."""
    session_for(storage, "test.kisi")
    small_disk.size = 10 ** 9
    copies.keep(folder, at_once=True)
    # Room for the two files of a copy beside three whole ones.
    small_disk.size = 5 * (storage / backup.DATABASE).stat().st_size + 100_000
    looking = keeper(storage, folder, fake_clock)
    for day in range(1, 12):
        fake_clock.advance(DAY)
        assert copies.obstacle(folder) is None
        looking.run_once()
        kept = names(folder)
        assert time.strftime("%Y%m%d", time.gmtime(fake_clock.time())) in kept[-1]
        assert len(kept) >= min(day + 1, 3) and kept == sorted(copy.name for copy in copies.known()[1])
    # None of them held anything deleted, and the command would say so of those it counts.
    fake_clock.advance(DAY)
    assert copies.keep(folder, at_once=True).outdated == 0
    kept = names(folder)
    # What stays are the newest days.
    assert kept[0][11:19] == f"202611{17 + 13 - len(kept)}" and len(kept) < backup.KEEP_DAYS
    assert not [line for line in said(caplog) if "bytes free" in line]


def test_no_copy_goes_for_room_when_the_database_is_damaged(storage, folder, copies, fake_clock, small_disk, monkeypatch, caplog):
    """The copies are what is left of the database then. The server checks it before the first one goes, and only then:
    a disk with room costs no second check."""
    session_for(storage, "test.kisi")
    small_disk.size = 10 ** 9
    looking = keeper(storage, folder, fake_clock)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    kept = names(folder)
    checked, real = [], backup._damage
    monkeypatch.setattr(backup, "_damage", lambda db: (checked.append(db.execute("PRAGMA database_list").fetchone()[2]), real(db))[1])
    small_disk.size = sum(path.stat().st_size for path in folder.iterdir()) + copies._room(folder)[0] - 1
    damage(storage)
    caplog.clear()
    looking.run_once()
    assert names(folder) == kept and Path(checked[0]) == storage / backup.DATABASE and len(checked) == 1
    assert said(caplog)[-1].startswith(f"The database {storage / backup.DATABASE} or its new copy failed the check (")
    assert "did not touch the newest copy" in said(caplog)[-1]
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "DAMAGED" and names(folder) == kept
    # With room for all of them the check of the new file is enough.
    small_disk.size += 10 ** 6
    del checked[:]
    with pytest.raises(backup.Refused):
        copies.keep(folder, at_once=True)
    assert names(folder) == kept and Path(checked[0]).parent == folder


def test_a_stop_ends_the_check_before_a_copy_goes(storage, folder, copies, small_disk, fake_clock, monkeypatch):
    small_disk.size = 10 ** 9
    for _day in range(2):
        copies.keep(folder, at_once=True)
        fake_clock.advance(DAY)
    kept = names(folder)
    small_disk.size = sum(path.stat().st_size for path in folder.iterdir()) + copies._room(folder)[0] - 1
    monkeypatch.setattr(backup, "STEP_INSTRUCTIONS", 1)
    copies._stopping.set()
    with pytest.raises(backup.Stopped):
        copies.keep(folder, at_once=True)
    assert names(folder) == kept


def test_an_old_copy_goes_before_a_current_one_whatever_its_date(storage, folder, copies, small_disk):
    """A copy from before a deletion that a wrong clock dated into the next year. It is no copy to keep for a full disk."""
    session_for(storage, "test.giden")
    delete_user(storage, "test.giden")
    small_disk.size = 10 ** 9
    current = copies.keep(folder, at_once=True).made
    old = folder / f"volleystat-20270101T000000Z-{current.storage_id}-0000000000000001.sqlite3"
    old.write_bytes(b"x" * 10_000_000)
    small_disk.size = copies._room(folder)[0] + current.size + 100_000
    assert copies.obstacle(folder) is None
    assert copies.keep(folder, at_once=True).outdated == 1 and not old.exists()


def test_the_copies_of_another_storage_make_no_room(storage, folder, copies, small_disk):
    """A server that never made a copy, and a folder that is full of the copies of another one."""
    other = f"volleystat-20260101T000000Z-0a1b2c3d-{backup.NO_DELETION}.sqlite3"
    for name in (other, other.replace("0101T", "0102T")):
        (folder / name).write_bytes(b"x" * 10_000_000)
    small_disk.size = 20_000_001
    assert copies.unknown(folder) == [] and copies.obstacle(folder).code == "NO_SPACE"


def test_the_newest_copy_makes_room_for_nobody(storage, folder, copies, fake_clock, small_disk, monkeypatch):
    """No copy goes when the disk stays too small without it."""
    looking = keeper(storage, folder, fake_clock)
    small_disk.size = 10 ** 9
    monkeypatch.setattr(backup, "SPARE_BYTES", 2_000_000)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    before = names(folder)
    needed = copies._room(folder)[0]
    small_disk.size = needed + (folder / before[-1]).stat().st_size - 1
    looking.run_once()
    assert names(folder) == before and copies.obstacle(folder).code == "NO_SPACE"
    small_disk.size += 1 + 100_000
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert len(names(folder)) == 2 and names(folder)[0] == before[-1]


# --- how many and how often ---------------------------------------------------------------------------------

def test_a_server_that_runs_in_the_evenings_makes_one_copy_each_evening(storage, folder, copies, fake_clock):
    for _evening in range(3):
        looking = keeper(storage, folder, fake_clock)
        for _pass in range(5):
            looking.run_once()
            fake_clock.advance(3600)
        # Off until a little earlier than the start of the evening before.
        fake_clock.advance(DAY - 5 * 3600 - 1200)
    assert len(names(folder)) == 3


def test_seven_days_keep_one_copy_each(storage, folder, copies, fake_clock):
    looking = keeper(storage, folder, fake_clock)
    for _day in range(10):
        looking.run_once()
        fake_clock.advance(DAY)
    kept = names(folder)
    assert [name[11:19] for name in kept] == [f"202611{day}" for day in range(20, 27)]
    assert kept == sorted(copy.name for copy in copies.known()[1])
    # Two more on one day, by hand: the newest one of the day stays.
    made = []
    for _ in range(2):
        fake_clock.advance(60)
        made.append(copies.keep(folder, at_once=True).made.name)
    assert made[0] < made[1] == names(folder)[-1] and made[0] not in names(folder)
    assert len({name[11:19] for name in names(folder)}) == backup.KEEP_DAYS


def test_the_copy_of_now_stays_beside_a_week_from_a_wrong_clock(storage, folder, copies, fake_clock):
    fake_clock.advance(1000 * DAY)
    for _day in range(backup.KEEP_DAYS):
        copies.keep(folder, at_once=True)
        fake_clock.advance(DAY)
    fake_clock.set_back(1100 * DAY)
    assert copies.keep(folder, at_once=True).made.name in names(folder)


def test_a_clock_that_was_wrong_does_not_stop_the_daily_copies(storage, folder, copies, fake_clock):
    """The computer once thought it was years later. Its copies look newer than every later one."""
    fake_clock.advance(1000 * DAY)
    keeper(storage, folder, fake_clock).run_once()
    fake_clock.set_back(1000 * DAY)
    looking = keeper(storage, folder, fake_clock)
    for _pass in range(3):
        looking.run_once()
        fake_clock.advance(60)
    assert len(names(folder)) == 2
    for _day in range(9):
        fake_clock.advance(DAY)
        looking.run_once()
        # The copy of today is among them, whatever the others are called.
        assert any(time.strftime("%Y%m%d", time.gmtime(fake_clock.time())) in name for name in names(folder))
    assert len(names(folder)) == backup.KEEP_DAYS


def test_an_old_copy_beside_a_fresh_one_makes_no_other_due(storage, folder, copies, fake_clock):
    looking = keeper(storage, folder, fake_clock)
    for _day in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    looking.run_once()
    fake_clock.advance(3600)
    assert not copies.due(folder, copies.known()[1])
    # Also at the next start, which looks into the folder itself.
    before = names(folder)
    keeper(storage, folder, fake_clock).run_once()
    assert names(folder) == before


def test_a_name_that_could_not_be_given_is_tried_again_soon(storage, folder, copies, fake_clock, monkeypatch, caplog):
    """On Windows a scanner can hold the new file for a moment."""
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    first = names(folder)
    fake_clock.advance(DAY)
    real = os.replace
    monkeypatch.setattr(os, "replace", lambda *_: (_ for _ in ()).throw(PermissionError(13, "Access is denied")))
    looking.run_once()
    assert names(folder) == first == [copy.name for copy in copies.known()[1]] and "Access is denied" in said(caplog)[-1]
    monkeypatch.setattr(os, "replace", real)
    fake_clock.advance(backup.RETRY_SECONDS)
    looking.run_once()
    assert len(names(folder)) == 2


def test_an_unfinished_copy_counts_for_no_day(storage, folder, copies, fake_clock):
    whole = copies.keep(folder, at_once=True).made
    fake_clock.advance(DAY)
    begun = replace(whole, name=whole.name.replace("1117", "1118"), at=fake_clock.time(), whole=False)
    assert copies.due(folder, [begun, whole]) and copies.due(folder, [begun])
    assert not copies.due(folder, [replace(begun, whole=True), whole])


def test_the_folder_is_left_alone_without_a_reason(storage, folder, copies, fake_clock, monkeypatch):
    looking = keeper(storage, folder, fake_clock)
    looking.run_once()
    monkeypatch.setattr(backup, "_copies_in", lambda *_: pytest.fail("the folder was read"))
    for _pass in range(3):
        fake_clock.advance(3600)
        looking.run_once()


# --- the folder itself --------------------------------------------------------------------------------------

@pytest.mark.parametrize("path, address", [
    (PurePosixPath("/Volumes/Yedek Disk/a#b%c"), "file:///Volumes/Yedek%20Disk/a%23b%25c?mode=ro"),
    (PureWindowsPath(r"D:\kopya\ı.sqlite3"), "file:///D:/kopya/%C4%B1.sqlite3?mode=ro"),
    (PureWindowsPath(r"\\nas\kopya\a.sqlite3"), "file:////nas/kopya/a.sqlite3?mode=ro"),
])
def test_the_address_sqlite_opens_a_copy_by(path, address):
    assert backup._uri(path, "ro") == address


def test_a_folder_may_have_any_name(storage, tmp_path, copies):
    odd = tmp_path / "Yedek Disk #1 %20 ? ğı"
    odd.mkdir()
    made = copies.keep(odd, at_once=True).made
    assert backup.restore(made.path, tmp_path / "yeni ?", VERSION).accounts == 0 and names(odd) == [made.name]


@pytest.mark.parametrize("inside", ["", "media", "media/kopya"])
def test_a_folder_inside_the_storage_is_refused(storage, tmp_path, inside):
    (storage / "media").mkdir()
    link = tmp_path / "baglanti"
    link.symlink_to(storage, target_is_directory=True)
    for named in (storage / inside, link / inside):
        with pytest.raises(backup.Refused) as refused:
            backup.backup_folder(named, storage)
        assert refused.value.code == "INSIDE_STORAGE"
    # Beside it, and around it, is fine.
    assert backup.backup_folder(tmp_path, storage) == tmp_path


def test_the_setting_needs_a_full_path(storage, tmp_path, monkeypatch):
    monkeypatch.setenv(backup.SETTING, "kopyalar")
    with pytest.raises(backup.Refused) as refused:
        backup.configured_folder(storage)
    assert refused.value.code == "NOT_FULL_PATH" and backup.SETTING in str(refused.value)
    monkeypatch.setenv(backup.SETTING, "  ")
    assert backup.configured_folder(storage) is None


def test_folders_of_one_disk_are_known(storage, folder, monkeypatch):
    monkeypatch.undo()
    assert backup.same_disk(folder, storage)
    # A disk that went since the last look is no reason to stop.
    assert not backup.same_disk(folder / "yok", storage)


def test_a_folder_in_the_program_is_known(tmp_path):
    assert backup.in_checkout(BACKEND) and backup.in_checkout(BACKEND.parent) and backup.in_checkout(BACKEND / "yok" / "a")
    assert not backup.in_checkout(BACKEND.parent.parent) and not backup.in_checkout(tmp_path)


@pytest.mark.parametrize("module, program", [
    (PurePosixPath("/srv/volleystat/backend/app/backup.py"), PurePosixPath("/srv/volleystat")),
    (PurePosixPath("/backend/app/backup.py"), PurePosixPath("/backend")),
    (PurePosixPath("/app/backup.py"), PurePosixPath("/app")),
    (PureWindowsPath(r"C:\volleystat\backend\app\backup.py"), PureWindowsPath(r"C:\volleystat")),
    (PureWindowsPath(r"D:\app\backup.py"), PureWindowsPath(r"D:\app")),
])
def test_the_folder_of_the_program_is_never_the_root(module, program):
    assert backup._program(module) == program


@pytest.mark.parametrize("inside", [True, False])
def test_the_log_says_that_the_copies_lie_in_the_program(storage, folder, copies, fake_clock, monkeypatch, caplog, inside):
    monkeypatch.setattr(backup, "in_checkout", lambda asked: inside and asked == folder)
    keeper(storage, folder, fake_clock).run_once()
    assert len([line for line in said(caplog) if "the folder of the program" in line]) == int(inside)


@pytest.mark.parametrize("folder, text", [
    (PurePosixPath("/Volumes/Yedek Disk"), '"/Volumes/Yedek Disk"'),
    (PureWindowsPath("D:\\yedek"), '"D:\\yedek"'),
    (PureWindowsPath("D:\\"), '"D:\\\\"'),
])
def test_a_folder_as_the_operator_can_paste_it(folder, text):
    """Windows takes a backslash before a quote for the letter of a quote, and the root of a disk ends in one."""
    assert backup.quoted(folder) == text


@pytest.mark.skipif(sys.platform == "win32", reason="Windows flushes no folder")
def test_the_copy_is_on_the_disk_before_its_name_and_the_name_before_the_old_copy_goes(storage, folder, copies, fake_clock,
                                                                                       monkeypatch):
    first = copies.keep(folder, at_once=True).made
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES('m1','A','B')")
    execute(storage, "DELETE FROM matches")
    fake_clock.advance(60)
    steps, sync, rename, unlink = [], os.fsync, os.replace, Path.unlink

    def fsync(fd):
        steps.append(("flush", os.fstat(fd).st_ino))
        sync(fd)

    def give_name(old, new):
        steps.append(("name", os.stat(old).st_ino))
        rename(old, new)

    monkeypatch.setattr(os, "fsync", fsync)
    monkeypatch.setattr(os, "replace", give_name)
    monkeypatch.setattr(Path, "unlink", lambda self, missing_ok=False: (steps.append(("remove", self.name)),
                                                                        unlink(self, missing_ok=missing_ok))[1])
    made = copies.keep(folder).made
    file, place, named = made.path.stat().st_ino, folder.stat().st_ino, ("name", made.path.stat().st_ino)
    assert ("flush", file) in steps[:steps.index(named)]
    after = steps[steps.index(named):]
    assert ("flush", place) in after[:after.index(("remove", first.name))]


@pytest.mark.skipif(sys.platform == "win32", reason="Windows flushes no folder")
@pytest.mark.parametrize("number, gone", [(errno.EIO, True), (errno.ENXIO, True), (errno.EINVAL, False), (errno.ENOTSUP, False)])
def test_a_disk_that_went_is_no_flushed_folder(folder, monkeypatch, number, gone):
    """The rows of the old copies go after this flush. Some network folders know no such flush, and that is no loss."""
    def fsync(_fd):
        raise OSError(number, os.strerror(number))

    monkeypatch.setattr(os, "fsync", fsync)
    if gone:
        with pytest.raises(OSError):
            backup._flush_folder(folder)
    else:
        backup._flush_folder(folder)


def test_a_second_file_with_another_schema_gets_no_name(storage, folder, copies, monkeypatch):
    real, asked = backup._schema, []
    monkeypatch.setattr(backup, "_schema", lambda db: real(db)[len(asked.append(1) or asked) - 1:])
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "COPY_DAMAGED" and len(asked) == 2 and names(folder) == []
    assert str(refused.value) == (f"The new copy in {folder} failed its check, and the server removed it. It did not touch the"
                                  " newest copy that was there before.")


@pytest.mark.parametrize("same", [True, False])
def test_the_log_says_once_that_both_lie_on_one_disk(storage, folder, copies, fake_clock, monkeypatch, caplog, same):
    monkeypatch.setattr(backup, "same_disk", lambda *_: same)
    looking = keeper(storage, folder, fake_clock)
    for _pass in range(3):
        looking.run_once()
        fake_clock.advance(DAY)
    assert len([line for line in said(caplog) if "same disk" in line]) == int(same)
    # And once at each start what no copy brings back.
    assert len([line for line in said(caplog) if "the videos are lost, and the captains renew their invites" in line]) == 1


def test_a_full_disk_is_said_before_a_byte_is_written(storage, folder, copies, fake_clock, monkeypatch):
    monkeypatch.setattr(backup.shutil, "disk_usage", lambda _path: shutil._ntuple_diskusage(10, 9, 1))
    with pytest.raises(backup.Refused) as refused:
        copies.keep(folder, at_once=True)
    assert refused.value.code == "NO_SPACE" and names(folder) == []


def test_two_storages_share_a_folder(storage, folder, tmp_path, copies, fake_clock):
    other = tmp_path / "ikinci"
    other.mkdir()
    migrate(other / backup.DATABASE)
    theirs = backup.Backups(other, connector(other / backup.DATABASE), VERSION, fake_clock).keep(folder, at_once=True).made
    session_for(storage, "test.giden")
    copies.keep(folder, at_once=True)
    delete_user(storage, "test.giden")
    fake_clock.advance(60)
    # The other server is in the middle of a copy.
    begun = folder / f"{backup._UNFINISHED}{theirs.storage_id}-0a1b2c3d.raw"
    begun.write_bytes(b"")
    copies.keep(folder)
    assert len(names(folder)) == 3 and {theirs.name, begun.name} < set(names(folder))


def test_two_processes_do_not_work_on_the_copies_at_once(storage, folder, copies, fake_clock, caplog):
    other = StorageLock(storage, BACKUP_LOCK_FILE)
    other.acquire()
    try:
        with pytest.raises(backup.Refused) as refused:
            copies.keep(folder, at_once=True)
        assert refused.value.code == "BUSY"
        # The thread of the server waits for its next pass and says nothing.
        looking = keeper(storage, folder, fake_clock)
        looking.run_once()
        assert names(folder) == [] and said(caplog) == []
        # The server itself runs on another lock.
        StorageLock(storage).acquire()
    except StorageInUse:
        pytest.fail("the lock of the copies is the lock of the server")
    finally:
        other.release()
    looking.run_once()
    assert len(names(folder)) == 1


# --- the thread ---------------------------------------------------------------------------------------------

def test_the_running_server_makes_the_copy_and_follows_a_deletion(storage, folder, monkeypatch):
    monkeypatch.setenv(backup.SETTING, str(folder))
    monkeypatch.setattr(backup, "PASS_SECONDS", 0.05)
    with serve(storage, "none", start_worker=True) as client:
        match_id = create_match(client)
        first = wait_for(lambda: names(folder) and [name for name in names(folder) if name.startswith("volleystat-")])
        assert client.delete(f"/v1/matches/{match_id}").status_code == 204
        wait_for(lambda: (now := names(folder)) and len(now) == 1 and now != first)
        thread = client.app.state.keeper._thread
        assert thread.daemon and thread.name == backup.THREAD_NAME
    assert not thread.is_alive()
    assert match_id.encode() not in all_bytes(folder)


def test_without_a_folder_the_server_makes_no_copy(storage, tmp_path):
    with serve(storage, "none", start_worker=True) as client:
        create_match(client)
        client.app.state.keeper.run_once()
    assert [path.name for path in tmp_path.iterdir()] == ["storage"]
    assert rows(storage, "SELECT * FROM backup_copies") == []


def test_a_pass_that_fails_does_not_end_the_thread(storage, folder, copies, fake_clock, monkeypatch, caplog):
    looking = keeper(storage, folder, fake_clock)
    monkeypatch.setattr(backup.Backups, "_look", lambda *_: 1 / 0)
    with caplog.at_level(logging.ERROR):
        looking.run_once()
    assert "could not be looked after" in said(caplog)[0]


@pytest.mark.parametrize("broken", ["run_once", "_introduce"])
def test_nothing_ends_the_thread_but_the_stop(storage, folder, copies, fake_clock, monkeypatch, caplog, broken):
    """Without the thread no copy follows a deletion until the next start."""
    session_for(storage, "test.giden")
    monkeypatch.setattr(backup, "PASS_SECONDS", 0.01)
    looking = keeper(storage, folder, fake_clock)
    real, failed = getattr(looking, broken), []

    def once(*args):
        if not failed:
            failed.append(True)
            raise OSError(5, "Input/output error")
        return real(*args)

    monkeypatch.setattr(looking, broken, once)
    looking.start()
    try:
        wait_for(lambda: failed)
        fake_clock.advance(backup.RETRY_SECONDS)
        wait_for(lambda: [name for name in names(folder) if name.startswith("volleystat-")])
        delete_user(storage, "test.giden")
        wait_for(lambda: len(names(folder)) == 1 and b"test.giden" not in all_bytes(folder))
    finally:
        looking.stop()
    assert [record for record in caplog.records if record.levelno == logging.ERROR]


def test_the_storage_stays_locked_until_the_last_copy_ended(storage, monkeypatch):
    """The next server would work on the copies beside this one."""
    held, real = [], backup.Keeper.stop
    monkeypatch.setattr(backup.Keeper, "stop", lambda self: (held.append(in_use(self._backups.storage)), real(self))[1])
    with serve(storage, "none", start_worker=True):
        pass
    assert held == [True] and not in_use(storage)


