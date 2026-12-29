"""Making a server from a copy (backup.restore, ADR-0125): what comes back, what does not, and what is refused."""
import os
import shutil
import sqlite3
import subprocess
import sys
from contextlib import closing
from pathlib import Path

import pytest

from app import backup
from app import db as database
from app.db import connector, migrate
from app.deletion import MediaFiles
from app.main import VERSION
from app.storagelock import LOCK_FILE, StorageLock, in_use
from app.sweep import IDLE_UPLOAD_SECONDS, Sweeper
from tests.helpers import (
    NO_SESSION, OWNER, ScriptedAnalyzer, as_account, bearer, create_team, execute, request_job, reviewed_job, rows, run_pending,
    seed_member, serve, session_for, tiny_clip, user_id_of,
)
from tests.test_api import create_match, create_upload
from tests.test_media import store
from tests.test_migration_accounts import back_to_before_accounts
from tests.webp_fixtures import LARGE, logo_body

BACKEND = Path(__file__).resolve().parents[1]
PASSWORD = "uzun bir parola"


@pytest.fixture
def storage(tmp_path):
    folder = tmp_path / "storage"
    folder.mkdir()
    return folder


@pytest.fixture
def folder(tmp_path):
    made = tmp_path / "kopyalar"
    made.mkdir()
    return made


@pytest.fixture
def after(tmp_path):
    """The storage folder of the new server. Nobody made it yet."""
    return tmp_path / "yeni"


def copy_of(storage, folder):
    migrate(storage / backup.DATABASE)
    return backup.Backups(storage, connector(storage / backup.DATABASE), VERSION).keep(folder, at_once=True).made.path


def refused(source, after) -> backup.Refused:
    with pytest.raises(backup.Refused) as stopped:
        backup.restore(source, after, VERSION)
    assert not (after / backup.DATABASE).exists() or stopped.value.code == "HAS_DATABASE"
    assert not after.exists() or [path.name for path in after.iterdir() if path.name.startswith(".")] == []
    return stopped.value


def test_a_new_server_goes_on_from_the_copy(storage, folder, after, make_clip):
    """The disk with the storage is lost. The copy brings back the accounts, the team, the match and its report, and the
    phone hears of every video that the bytes are gone."""
    session_for(storage, "test.kisi", password=PASSWORD)
    old_token = session_for(storage, "test.kisi")
    with serve(storage, ScriptedAnalyzer(), user="test.kisi") as client:
        team = create_team(client, "Kuzey Spor")
        assert client.put(f"/v1/teams/{team['id']}/logo", json=logo_body()).status_code == 200
        video, job = reviewed_job(client, make_clip)
        report = client.get(f"/v1/matches/{video['matchId']}/report")
        assert report.status_code == 200 and report.json()["jobId"] == job["id"], report.text
        waiting = store(client, tiny_clip(make_clip))
        job_that_waited = request_job(client, waiting["id"])["id"]
        half = create_upload(client, create_match(client), size=10).json()["uploadId"]
        assert client.put(f"/v1/uploads/{half}/chunks?offset=0", content=b"12345").status_code == 200
    copy = copy_of(storage, folder)
    shutil.rmtree(storage)

    found = backup.restore(copy, after, VERSION)

    assert (found.accounts, found.matches, found.videos, found.missing_videos, found.unknown_files) == (1, 3, 2, 2, 0)
    assert found.copied_at == rows_of(copy, "SELECT copied_at FROM backup_state")[0][0] and found.newer is None
    # The restored database is no copy any more: its file, kept by hand later, must not carry the time of this one.
    assert rows(after, "SELECT copied_at, copied_from, server_version FROM backup_state") == [
        {"copied_at": None, "copied_from": None, "server_version": None}]
    with serve(after, ScriptedAnalyzer(), user="test.kisi") as client:
        # Nobody is signed in by an old session, and the password still opens the account.
        assert client.get("/v1/me", headers=bearer(old_token)).status_code == 401
        signed_in = client.post("/v1/auth/login", json={"username": "test.kisi", "password": PASSWORD}, headers=NO_SESSION)
        assert signed_in.status_code == 200, signed_in.text
        client.headers["Authorization"] = f"Bearer {signed_in.json()['session']['token']}"
        # The team is there with its logo and without an invite.
        shown = client.get(f"/v1/teams/{team['id']}").json()
        assert shown["name"] == "Kuzey Spor" and shown["invite"] is None
        assert client.get(f"/v1/teams/{team['id']}/logo?size=large").content == LARGE
        assert client.post(f"/v1/teams/{team['id']}/invite").status_code in (200, 201)
        # The report stays, and the video says what is true.
        kept = client.get(f"/v1/matches/{video['matchId']}/report")
        assert (kept.status_code, kept.json()) == (200, report.json())
        gone = client.get(f"/v1/videos/{video['id']}/content")
        assert (gone.status_code, gone.json()["error"]["code"]) == (409, "VIDEO_FILE_MISSING")
        # The job that waited ends with the code of a lost file.
        run_pending(client)
        ended = client.get(f"/v1/analyses/{job_that_waited}").json()
        assert (ended["state"], ended["failure"]["code"]) == ("FAILED", "VIDEO_UNREADABLE")
        # The half upload ended, so the app starts it again. No lost byte counts against the account.
        assert client.get(f"/v1/uploads/{half}").json()["status"] == "ABORTED"
        assert rows(after, "SELECT status FROM uploads WHERE status IN ('UPLOADING', 'FINALIZING', 'COMPLETED')") == []
        again = store(client, tiny_clip(make_clip), match_id=video["matchId"])
        assert again["status"] == "READY" and client.get(f"/v1/videos/{again['id']}/content").status_code == 200
        assert client.delete(f"/v1/matches/{video['matchId']}").status_code == 204


def rows_of(path, query):
    with closing(sqlite3.connect(path)) as db:
        return db.execute(query).fetchall()


def test_videos_that_survived_a_damaged_database_play_again(storage, folder, make_clip):
    with serve(storage, "none") as client:
        kept, lost = store(client, tiny_clip(make_clip)), store(client, tiny_clip(make_clip))
        copy = copy_of(storage, folder)
        later = store(client, tiny_clip(make_clip))
        lost_file = storage / rows(storage, "SELECT storage_key FROM videos WHERE id=?", lost["id"])[0]["storage_key"]
    for path in storage.glob(backup.DATABASE + "*"):
        path.unlink()
    lost_file.unlink()

    found = backup.restore(copy, storage, VERSION)

    # The video that came after the copy still lies there, and no row knows it.
    assert (found.videos, found.missing_videos, found.unknown_files) == (2, 1, 1)
    with serve(storage, "none") as client:
        assert client.get(f"/v1/videos/{kept['id']}/content").status_code == 200
        assert client.get(f"/v1/videos/{lost['id']}/content").json()["error"]["code"] == "VIDEO_FILE_MISSING"
        assert client.get(f"/v1/videos/{later['id']}").status_code == 404
    assert [row["status"] for row in rows(storage, "SELECT status FROM uploads ORDER BY rowid")] == ["COMPLETED", "DELETED"]


def test_an_upload_goes_on_when_its_bytes_are_there(storage, folder, make_clip, fake_clock):
    """The database was damaged and the folder was not. The phone sends the rest, and nothing is counted as a stray."""
    data = tiny_clip(make_clip)
    with serve(storage, "none") as client:
        going, lost = (create_upload(client, create_match(client), size=len(data)).json()["uploadId"] for _ in range(2))
        for upload in (going, lost):
            assert client.put(f"/v1/uploads/{upload}/chunks?offset=0", content=data[:100]).status_code == 200
        copy = copy_of(storage, folder)
        # The file on the disk is ahead of the copy.
        assert client.put(f"/v1/uploads/{going}/chunks?offset=100", content=data[100:200]).status_code == 200
    for path in storage.glob(backup.DATABASE + "*"):
        path.unlink()
    files = MediaFiles(storage)
    files.upload(lost).unlink()

    assert backup.restore(copy, storage, VERSION).unknown_files == 0

    with serve(storage, "none", clock=fake_clock) as client:
        assert client.get(f"/v1/uploads/{lost}").json()["status"] == "ABORTED"
        shown = client.get(f"/v1/uploads/{going}").json()
        assert (shown["status"], shown["nextOffset"]) == ("UPLOADING", 100)
        assert client.put(f"/v1/uploads/{going}/chunks?offset=100", content=data[100:]).status_code == 200
        done = client.post(f"/v1/uploads/{going}/complete")
        assert done.status_code == 200, done.text
        assert client.get(f"/v1/videos/{done.json()['id']}/content").content == data


def test_the_bytes_of_an_upload_nobody_goes_on_with_are_deleted(storage, folder):
    """The person ended the upload after the copy. The restored row is what the sweep finds the bytes by."""
    with serve(storage, "none") as client:
        upload = create_upload(client, create_match(client), size=10).json()["uploadId"]
        assert client.put(f"/v1/uploads/{upload}/chunks?offset=0", content=b"12345").status_code == 200
        copy = copy_of(storage, folder)
    for path in storage.glob(backup.DATABASE + "*"):
        path.unlink()
    backup.restore(copy, storage, VERSION)
    # A sweeper that did not start reads the uptime of the server from the database.
    sweeper = Sweeper(connector(storage / backup.DATABASE), MediaFiles(storage))
    assert sweeper.abort_idle_uploads() == 0 and MediaFiles(storage).upload(upload).is_file()
    execute(storage, "INSERT INTO server_clock(id, uptime) VALUES(1, 0) ON CONFLICT(id) DO NOTHING")
    execute(storage, "UPDATE server_clock SET uptime = uptime + ?", IDLE_UPLOAD_SECONDS + 1)
    assert sweeper.abort_idle_uploads() == 1 and not MediaFiles(storage).upload(upload).exists()


def test_an_upload_that_was_ending_ends_when_its_bytes_are_gone(storage, folder, after):
    with serve(storage, "none") as client:
        upload = create_upload(client, create_match(client), size=10).json()["uploadId"]
    execute(storage, "UPDATE uploads SET status='FINALIZING', finalize_token='jeton', finalize_started_uptime=5")
    backup.restore(copy_of(storage, folder), after, VERSION)
    assert rows(after, "SELECT id, status, finalize_token, finalize_started_uptime, finalize_started_at FROM uploads") == [
        {"id": upload, "status": "ABORTED", "finalize_token": None, "finalize_started_uptime": None,
         "finalize_started_at": None}]


@pytest.mark.parametrize("by", ["restore", "server"])
def test_a_restore_that_died_leaves_no_database_behind(storage, folder, after, by):
    """Its file holds what the copy held, and no deletion would ever reach it."""
    session_for(storage, "test.giden")
    copy = copy_of(storage, folder)
    after.mkdir()
    program = ("import os\nfrom pathlib import Path\nfrom app import backup\nbackup._settle = lambda *_: os._exit(9)\n"
               "backup.restore(Path(%r), Path(%r), %r)\n" % (str(copy), str(after), VERSION))
    died = subprocess.run([sys.executable, "-c", program], cwd=BACKEND, capture_output=True, text=True, timeout=60)
    assert died.returncode == 9, died
    assert [path for path in after.iterdir() if path.name.startswith(".") and b"test.giden" in path.read_bytes()]
    if by == "restore":
        backup.restore(copy, after, VERSION)
    else:
        with serve(after, "none", start_worker=True):
            pass
    assert [path.name for path in after.iterdir() if path.name.startswith(".")] == []


def test_a_restored_file_holds_nothing_that_the_restore_took_out(storage, folder, after):
    """A raw file of the database carries the sessions. Their bytes go from the file as well, not only their rows."""
    session_for(storage, "test.kisi")
    token = rows(storage, "SELECT token_hash FROM sessions")[0]["token_hash"].encode()
    database.empty_write_ahead_log(storage / backup.DATABASE)
    assert token in (storage / backup.DATABASE).read_bytes()
    backup.restore(storage / backup.DATABASE, after, VERSION)
    assert token not in (after / backup.DATABASE).read_bytes()


def test_a_restore_flushes_before_the_name_and_holds_the_folder(storage, folder, after, monkeypatch):
    """A power cut after the name must not leave a half database, and no server may start before the name."""
    copy = copy_of(storage, folder)
    steps, flush, rename = [], backup._flush, os.replace
    monkeypatch.setattr(backup, "_flush", lambda path: (steps.append("flush"), flush(path)))
    monkeypatch.setattr(os, "replace", lambda old, new: (steps.append(("name", in_use(after))), rename(old, new)))
    backup.restore(copy, after, VERSION)
    assert steps == ["flush", ("name", True)] and not in_use(after)


def test_a_raw_database_file_loses_its_sessions_too(storage, after):
    """The operator kept a file of the database itself, not a copy of the server."""
    with serve(storage, "none") as client:
        team = create_team(client)
        seed_member(storage, team["id"], "test.uye")
    # The team opened with an invite.
    assert rows(storage, "SELECT 1 FROM share_links") and rows(storage, "SELECT 1 FROM sessions")
    found = backup.restore(storage / backup.DATABASE, after, VERSION)
    assert (found.copied_at, found.accounts) == (None, 2)
    for table in backup.STRIPPED:
        assert rows(after, f"SELECT * FROM {table}") == [], table
    assert user_id_of(after, "test.uye") == user_id_of(storage, "test.uye")


def test_a_copy_of_an_older_server_gets_its_new_tables(storage, folder, after):
    with serve(storage, "none") as client:
        match_id = create_match(client)
    back_to_before_accounts(storage)
    # The older server made no copies. The operator has the file of its database.
    with closing(sqlite3.connect(storage / backup.DATABASE)) as db, db:
        for name, in db.execute("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'backup_%'").fetchall():
            db.execute(f"DROP TRIGGER {name}")
        db.execute("DROP TABLE backup_state")
        db.execute("DROP TABLE backup_copies")
        db.execute("DROP TABLE server_run")
    old = folder / "eski.sqlite3"
    shutil.copy(storage / backup.DATABASE, old)
    assert backup.restore(old, after, VERSION).matches == 1
    with serve(after, "none"):
        assert rows(after, "SELECT id, status FROM matches") == [{"id": match_id, "status": "LEGACY"}]
        # Its deletions tell the copies from now on.
        assert rows(after, "SELECT * FROM backup_state") == []
        execute(after, "DELETE FROM matches")
        assert rows(after, "SELECT deletion_mark FROM backup_state")[0]["deletion_mark"] != backup.NO_DELETION


def test_a_restored_server_goes_on_with_the_copies_in_the_folder(storage, folder, after, fake_clock):
    """The restored storage keeps the name of the lost one, so a later deletion clears the old copies as well."""
    session_for(storage, "test.giden")
    old = copy_of(storage, folder)
    shutil.rmtree(storage)
    backup.restore(old, after, VERSION)
    looking = backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION, fake_clock)
    looking.run_once()
    with connector(after / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM users WHERE username='test.giden'")
    fake_clock.advance(60)
    looking.run_once()
    kept = list(folder.iterdir())
    assert len(kept) == 1 and kept[0] != old and b"test.giden" not in kept[0].read_bytes()


def test_a_rehearsal_leaves_the_copies_of_the_running_server_alone(storage, folder, after, fake_clock, caplog):
    """The operator tries a restore while the server works, and starts the second one with the same setting."""
    session_for(storage, "test.kalan")
    copy = copy_of(storage, folder)
    backup.restore(copy, after, VERSION)
    with connector(after / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM users")
    backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION, fake_clock).run_once()
    assert [path.name for path in folder.iterdir()] == [copy.name]
    assert "belong to the storage folder" in caplog.text and str(storage) in caplog.text


def test_another_storage_at_the_place_of_the_old_one_owns_no_copy(storage, folder, after, fake_clock):
    """The old storage is gone, and a new server with a database of its own stands in its folder."""
    session_for(storage, "test.kalan")
    old = copy_of(storage, folder)
    backup.restore(old, after, VERSION)
    shutil.rmtree(storage)
    storage.mkdir()
    other = folder.with_name("baska")
    other.mkdir()
    copy_of(storage, other)
    with connector(after / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM users")
    backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION, fake_clock).run_once()
    assert len(list(folder.iterdir())) == 1 and not old.exists()


def test_the_old_copies_of_the_running_server_stay_beside_a_current_one(storage, folder, after, fake_clock, caplog):
    """The rehearsal deletes something. No copy of its own is owed yet, and still nothing of the other server goes."""
    session_for(storage, "test.kalan")
    copies = backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, fake_clock)
    first = copies.keep(folder, at_once=True).made
    fake_clock.advance(3600)
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES('m1','A','B')")
    with connector(storage / backup.DATABASE)(write=True) as db:
        db.execute("DELETE FROM matches")
    shutil.copy(first.path, folder.with_name("ilk"))
    second = copies.keep(folder, at_once=True).made
    shutil.copy(folder.with_name("ilk"), first.path)
    backup.restore(second.path, after, VERSION)
    looking = backup.Keeper(after, connector(after / backup.DATABASE), folder, VERSION, fake_clock)
    looking.run_once()
    assert {path.name for path in folder.iterdir()} == {first.name, second.name} and "still" in caplog.text


def test_the_restore_names_a_newer_copy_beside_the_chosen_one(storage, folder, after, fake_clock):
    migrate(storage / backup.DATABASE)
    copies = backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, fake_clock)
    first = copies.keep(folder, at_once=True).made
    fake_clock.advance(24 * 3600)
    second = copies.keep(folder, at_once=True).made
    assert backup.restore(first.path, after, VERSION).newer == second.name


# --- what is refused ----------------------------------------------------------------------------------------

def test_a_folder_with_a_database_is_never_overwritten(storage, folder, after):
    session_for(storage, OWNER)
    copy = copy_of(storage, folder)
    before = (storage / backup.DATABASE).read_bytes()
    problem = refused(copy, storage)
    assert problem.code == "HAS_DATABASE" and (storage / backup.DATABASE).read_bytes() == before
    # A log that stayed behind belongs to another database.
    after.mkdir()
    (after / (backup.DATABASE + "-wal")).write_bytes(b"")
    assert refused(copy, after).code == "HAS_DATABASE"


def test_a_folder_with_a_running_server_is_refused(storage, folder, after):
    copy = copy_of(storage, folder)
    after.mkdir()
    server = StorageLock(after)
    server.acquire()
    try:
        assert refused(copy, after).code == "IN_USE"
    finally:
        server.release()
    # And no server starts on a folder while its database is made.
    backup.restore(copy, after, VERSION)
    assert {path.name for path in after.iterdir()} == {backup.DATABASE, LOCK_FILE}


@pytest.mark.parametrize("made_by, newer", [("0.13.1", True), ("0.100.0", True), ("1.0.0", True), (VERSION, False), ("0.9.9", False)])
def test_a_copy_of_a_newer_server_is_refused(storage, folder, after, made_by, newer):
    copy = copy_of(storage, folder)
    with closing(sqlite3.connect(copy)) as db, db:
        db.execute("UPDATE backup_state SET server_version=?", (made_by,))
    if newer:
        problem = refused(copy, after)
        assert problem.code == "NEWER" and made_by in str(problem) and VERSION in str(problem)
    else:
        assert backup.restore(copy, after, VERSION).accounts == 0


def test_a_file_that_is_no_whole_copy_is_refused(storage, folder, after, tmp_path):
    for number in range(400):
        execute_match(storage, number)
    copy = copy_of(storage, folder)
    whole = copy.read_bytes()
    half = tmp_path / "yarim.sqlite3"
    half.write_bytes(whole[:len(whole) // 2])
    assert refused(half, after).code == "UNUSABLE"
    changed = tmp_path / "bozuk.sqlite3"
    with closing(sqlite3.connect(copy)) as db:
        page = db.execute("SELECT rootpage FROM sqlite_master WHERE name='matches'").fetchone()[0]
        size = db.execute("PRAGMA page_size").fetchone()[0]
    changed.write_bytes(whole[:(page - 1) * size] + b"\xff" * size + whole[page * size:])
    assert refused(changed, after).code == "UNUSABLE"
    text = tmp_path / "not.txt"
    text.write_text("Bu bir veritabanı değil. " * 100, encoding="utf-8")
    assert refused(text, after).code == "NOT_A_COPY"
    other = tmp_path / "baska.sqlite3"
    with closing(sqlite3.connect(other)) as db, db:
        db.execute("CREATE TABLE notes(text)")
    assert refused(other, after).code == "NOT_A_COPY"
    assert refused(tmp_path / "yok.sqlite3", after).code == "NO_FILE"
    assert refused(folder, after).code == "NO_FILE"


def execute_match(storage, number):
    migrate(storage / backup.DATABASE) if number == 0 else None
    execute(storage, "INSERT INTO matches(id, home_team, away_team) VALUES(?,?,?)", f"m{number}", "A" * 40, "B" * 40)


def test_a_stranger_sees_nothing_more_after_a_restore(storage, folder, after):
    with serve(storage, "none") as client:
        match_id = create_match(client)
    backup.restore(copy_of(storage, folder), after, VERSION)
    with serve(after, "none") as client:
        assert client.get(f"/v1/matches/{match_id}").status_code == 200
        assert as_account(client, after, "test.yabanci").get(f"/v1/matches/{match_id}").status_code == 403
