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
    assert found.copied_at == rows_of(copy, "SELECT copied_at FROM backup_state")[0][0] and found.stays is None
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
    left = [path for path in after.iterdir() if path.name.startswith(".") and b"test.giden" in path.read_bytes()]
    assert left
    # What SQLite puts beside its file holds rows of the database as well.
    for suffix in ("-journal", "-wal", "-shm"):
        left[0].with_name(left[0].name + suffix).write_bytes(b"test.giden")
    if by == "restore":
        backup.restore(copy, after, VERSION)
    else:
        with serve(after, "none", start_worker=True):
            pass
    assert [path.name for path in after.iterdir() if path.name.startswith(".")] == []


def test_a_leftover_that_can_not_be_removed_stops_no_server(storage, monkeypatch, caplog):
    left = storage / f"{backup._UNFINISHED}0a1b2c3d.restore"
    left.write_bytes(b"test.giden")
    real = Path.unlink

    def unlink(self, missing_ok=False):
        if self == left:
            raise PermissionError(13, "Permission denied")
        real(self, missing_ok=missing_ok)

    monkeypatch.setattr(Path, "unlink", unlink)
    with serve(storage, "none", start_worker=True) as client:
        assert client.get("/v1/health").status_code == 200
    assert [text for text in caplog.messages if str(left) in text and "could not remove it" in text]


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
        db.execute("DROP TABLE deletion_marks")
        db.execute("DROP TABLE backup_state")
        db.execute("DROP TABLE backup_copies")
        db.execute("DROP TABLE server_run")
    old = folder / "eski.sqlite3"
    shutil.copy(storage / backup.DATABASE, old)
    assert backup.restore(old, after, VERSION).matches == 1
    with serve(after, "none"):
        assert rows(after, "SELECT id, status FROM matches") == [{"id": match_id, "status": "LEGACY"}]
        # Its deletions tell the copies from now on.
        assert rows(after, "SELECT * FROM backup_state") == rows(after, "SELECT * FROM deletion_marks") == []
        execute(after, "DELETE FROM matches")
        assert len(rows(after, "SELECT mark FROM deletion_marks")) == 1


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
    assert backup.restore(first.path, after, VERSION).stays == second.path


# --- copies that are newer than the restored one ------------------------------------------------------------

DAY = 24 * 3600


class Line:
    """One storage with a database, its clock and the folder of its copies."""

    def __init__(self, storage, folder, clock):
        self.storage, self.folder, self.clock = storage, folder, clock
        migrate(storage / backup.DATABASE)
        self.copies = backup.Backups(storage, connector(storage / backup.DATABASE), VERSION, clock)
        self.server = backup.Keeper(storage, connector(storage / backup.DATABASE), folder, VERSION, clock)

    def run(self, days: int) -> list[Path]:
        """A server that looks after the folder once a day. Returns what it added."""
        before = files(self.folder)
        for _day in range(days):
            self.clock.advance(DAY)
            self.server.run_once()
        return [path for path in files(self.folder) if path not in before]

    def match(self, name: str) -> None:
        execute(self.storage, "INSERT INTO matches(id, home_team, away_team) VALUES(?,?,'B')", name, name)

    def delete(self, name: str) -> None:
        with connector(self.storage / backup.DATABASE)(write=True) as db:
            db.execute("DELETE FROM matches WHERE id=?", (name,))

    def lose(self) -> None:
        for path in self.storage.glob(backup.DATABASE + "*"):
            path.unlink()

    def restore(self, copy) -> backup.Restored:
        """The database is lost, and a copy takes its place. The server starts again."""
        self.lose()
        found = backup.restore(copy, self.storage, VERSION)
        self.__init__(self.storage, self.folder, self.clock)
        return found


def files(folder) -> list[Path]:
    return sorted(folder.glob("volleystat-*"))


def holding(folder, text: str) -> list[Path]:
    return [path for path in files(folder) if text.encode() in path.read_bytes()]


@pytest.fixture
def line(storage, folder, fake_clock, monkeypatch):
    monkeypatch.setattr(backup, "same_disk", lambda *_: False)
    # The clock of the test is years off, and a restore names no copy from the future.
    monkeypatch.setattr(backup.time, "time", fake_clock.time)
    made = Line(storage, folder, fake_clock)
    # A deletion before every copy, as in any database that is in use.
    made.match("ilk")
    made.delete("ilk")
    return made


@pytest.fixture
def drawer(tmp_path):
    made = tmp_path / "cekmece"
    made.mkdir()
    return made


@pytest.mark.parametrize("before, since", [(True, True), (False, True), (True, False)])
def test_newer_copies_stay_until_somebody_deletes_something(line, folder, drawer, monkeypatch, caplog, before, since):
    """The operator took the wrong stick. The good copies lie in the folder of the setting, and the server that starts
    on the old state leaves them there, also when their mark is the one of the old state."""
    if not before:
        execute(line.storage, "DELETE FROM deletion_marks")
    line.match("eski")
    line.match("giden")
    first = line.run(1)[0]
    wrong = shutil.copy(first, drawer)
    if since:
        line.delete("giden")
    line.match("yeni")
    newer = line.run(5)
    first.unlink(missing_ok=True)
    assert len(newer) == 5 == len(holding(folder, "yeni"))
    monkeypatch.setenv(backup.SETTING, str(folder))

    found = line.restore(Path(wrong))

    assert (found.stays, found.goes) == (newer[-1], None)
    caplog.clear()
    line.clock.advance(60)
    line.server.run_once()
    # The restored database gets a copy of its own at once, and the log names the newest of the others.
    own = [path for path in files(folder) if path not in newer]
    assert len(own) == 1 and [text for text in caplog.messages if str(newer[-1]) in text and "newer than this database: 5." in text]
    line.run(backup.KEEP_DAYS + 5)
    assert [path for path in newer if path.exists()] == newer
    assert len(files(folder)) == len(newer) + backup.KEEP_DAYS and own[0] not in files(folder)
    # A start in between changes nothing of that.
    line.__init__(line.storage, folder, line.clock)
    line.run(1)
    assert [path for path in newer if path.exists()] == newer

    line.delete("eski")
    line.clock.advance(60)
    line.server.run_once()
    assert len(files(folder)) == 1 and holding(folder, "eski") == holding(folder, "yeni") == []


def test_a_newer_copy_can_still_be_restored_after_the_wrong_one(line, folder, drawer):
    """The second restore. What the wrong state added since is from before a deletion of the right one."""
    line.match("giden")
    wrong = Path(shutil.copy(line.run(1)[0], drawer))
    line.delete("giden")
    line.match("yeni")
    newer = line.run(3)
    line.restore(wrong)
    line.match("yanlis")
    since = line.run(2)
    assert len(since) == 2 == len(holding(folder, "giden"))

    found = line.restore(newer[0])

    # The newest file by date is one of the wrong state. The newest one of the right state is named beside it.
    assert (found.stays, found.goes) == (newer[-1], since[-1])
    line.clock.advance(60)
    line.server.run_once()
    assert holding(folder, "giden") == [] and [path for path in newer if path.exists()] == newer
    # The clock of the wrong state went on, so no date says which of the two is newer. The marks do.
    line.run(backup.KEEP_DAYS + 1)
    assert [path for path in newer[1:] if path.exists()] == newer[1:] and not newer[0].exists()


@pytest.mark.parametrize("since", [True, False])
def test_the_newer_copies_stay_when_the_wrong_state_is_restored_again(line, folder, drawer, since):
    """The database of the wrong state is damaged a week later, and its newest copy brings it back. Still nobody
    deleted anything."""
    line.match("giden")
    first = line.run(1)[0]
    wrong = Path(shutil.copy(first, drawer))
    if since:
        line.delete("giden")
    newer = line.run(2)
    first.unlink(missing_ok=True)
    line.restore(wrong)
    own = line.run(2)
    found = line.restore(own[-1])
    assert (found.stays, found.goes) == (None, None)
    line.run(backup.KEEP_DAYS + 5)
    assert [path for path in newer if path.exists()] == newer
    line.delete("giden")
    line.run(1)
    assert len(files(folder)) == 1


@pytest.mark.parametrize("second", [False, True])
def test_older_copies_beside_a_restored_one_are_thinned_as_before(line, folder, second):
    """The usual restore: the newest copy after a dead disk. Nothing in the folder is newer, so nothing waits there. An
    earlier restore is over once somebody deleted something."""
    line.match("eski")
    if second:
        line.match("giden")
        line.restore(line.run(1)[0])
        line.delete("giden")
    old = line.run(backup.KEEP_DAYS)
    found = line.restore(old[-1])
    assert (found.stays, found.goes) == (None, None)
    # Its own copy is not a day old, so the first pass makes none.
    line.server.run_once()
    assert files(folder) == old
    line.run(backup.KEEP_DAYS)
    assert len(files(folder)) == backup.KEEP_DAYS and not set(old) & set(files(folder))


@pytest.mark.parametrize("known", [True, False])
def test_a_file_of_the_database_itself_knows_its_time_by_its_copies(line, folder, drawer, monkeypatch, known):
    """A file from another backup program says nowhere when it was made. It knows the copies that were made before it."""
    line.match("eski")
    before = line.run(2)
    if not known:
        with connector(line.storage / backup.DATABASE)(write=True) as db:
            db.execute("DELETE FROM backup_copies")
    database.empty_write_ahead_log(line.storage / backup.DATABASE)
    raw = Path(shutil.copy(line.storage / backup.DATABASE, drawer / "volleystat.sqlite3"))
    newer = line.run(3)
    monkeypatch.setenv(backup.SETTING, str(folder))
    found = line.restore(raw)
    assert (found.copied_at, found.stays, found.goes) == (None, newer[-1] if known else None, None)
    line.run(backup.KEEP_DAYS + 1)
    kept = newer if known else [*before, *newer]
    assert [path for path in (*before, *newer) if path.exists()] == kept


def test_a_database_that_somebody_put_back_by_hand_leaves_newer_copies_alone(line, folder, drawer):
    """Without the command the file has its old table. A copy that knows more deletions is newer, whatever its date."""
    line.match("giden")
    line.run(1)
    database.empty_write_ahead_log(line.storage / backup.DATABASE)
    shutil.copy(line.storage / backup.DATABASE, drawer / "eski")
    line.delete("giden")
    newer = line.run(2)
    line.lose()
    shutil.copy(drawer / "eski", line.storage / backup.DATABASE)
    line.__init__(line.storage, folder, line.clock)
    line.run(backup.KEEP_DAYS + 3)
    assert [path for path in newer if path.exists()] == newer


def test_newer_copies_give_no_room_and_count_for_no_day(line, folder, drawer, monkeypatch):
    """A full stick: the copies of the old state make room for each other, never the newer ones."""
    line.match("eski")
    wrong = Path(shutil.copy(line.run(1)[0], drawer))
    newer = line.run(2)
    line.restore(wrong)
    line.run(3)
    own = [path for path in files(folder) if path not in newer]
    needed, used = line.copies._room(folder)[0], sum(path.stat().st_size for path in files(folder))
    # One byte too few, when only the newest of the own copies and the newer ones stay.
    size = needed + sum(path.stat().st_size for path in (*newer, own[-1])) - 1
    monkeypatch.setattr(backup.shutil, "disk_usage", lambda path: shutil._ntuple_diskusage(
        size, 0, size - sum(path.stat().st_size for path in files(folder))))
    assert size > used and line.copies.obstacle(folder).code == "NO_SPACE"
    line.run(1)
    assert files(folder) == sorted([*newer, *own])
    size += 1 + 100_000
    line.clock.advance(backup.RETRY_SECONDS)
    line.server.run_once()
    assert [path for path in newer if path.exists()] == newer and [path.exists() for path in own] == [False] * 3 + [True]
    # After a deletion they are old copies like the others, and make room like them.
    size = needed + newer[0].stat().st_size + 100_000
    line.delete("eski")
    line.run(1)
    assert len(files(folder)) == 1 and not newer[0].exists() and not newer[1].exists()


def test_a_newer_copy_that_nobody_can_read_is_an_old_one(line, folder, drawer):
    """A damaged file proves nothing, and nobody could restore it."""
    line.match("eski")
    line.run(1)
    line.delete("eski")
    line.match("yeni")
    good = Path(shutil.copy(line.run(1)[0], drawer))
    damaged, empty = (folder / good.name.replace("-2026", f"-{year}") for year in ("2027", "2028"))
    line.delete("yeni")
    line.run(1)
    damaged.write_bytes(b"x" * 5000)
    empty.write_bytes(b"")
    line.run(1)
    assert not damaged.exists() and not empty.exists() and len(files(folder)) == 2


def test_a_copy_that_can_not_be_read_now_is_no_old_one(line, folder, drawer, monkeypatch):
    """The disk of the copies has a bad moment. Nothing goes, and the next try reads the copy."""
    line.match("giden")
    wrong = Path(shutil.copy(line.run(1)[0], drawer))
    line.delete("giden")
    newer = line.run(1)
    line.restore(wrong)
    real = backup._open

    def bad(path, mode):
        if path in newer:
            error = sqlite3.OperationalError("disk I/O error")
            error.sqlite_errorcode = sqlite3.SQLITE_IOERR
            raise error
        return real(path, mode)

    with monkeypatch.context() as patch:
        patch.setattr(backup, "_open", bad)
        patch.setenv(backup.SETTING, str(folder))
        line.run(1)
        assert line.copies.obstacle(folder).code == "FAILED" and line.copies.unknown(folder) == []
        # And a restore beside it says the worse of the two.
        found = backup.restore(wrong, folder.with_name("ikinci"), VERSION)
        assert (found.stays, found.goes) == (None, newer[0])
    assert files(folder) == newer
    line.run(1)
    assert newer[0].exists() and len(files(folder)) == 2


def test_a_restore_looks_into_the_folders_of_the_servers(line, folder, drawer, tmp_path, after, monkeypatch):
    """The setting of this terminal names one, and the copy knows the one of the server it was made by."""
    line.match("eski")
    with connector(line.storage / backup.DATABASE)(write=True) as db:
        db.execute("INSERT INTO server_run(id, backup_folder, disk_floor) VALUES(1, ?, 1)", (str(folder),))
    wrong = Path(shutil.copy(line.run(1)[0], drawer))
    newer = line.run(1)[0]
    found = backup.restore(wrong, after, VERSION)
    assert (found.stays, found.unseen) == (newer, ())
    # The restored storage never had a server.
    assert rows(after, "SELECT * FROM server_run") == []

    other = tmp_path / "ayar"
    other.mkdir()
    line.clock.advance(DAY)
    newest = line.copies.keep(other, at_once=True).made.path
    monkeypatch.setenv(backup.SETTING, str(other))
    assert backup.restore(wrong, tmp_path / "ikinci", VERSION).stays == newest
    # The newest one wins, wherever it lies.
    newest = line.run(1)[0]
    assert backup.restore(wrong, tmp_path / "besinci", VERSION).stays == newest
    # Copies of a server that has nothing to do with this one.
    foreign = f"volleystat-20261224T000000Z-0a1b2c3d-{backup.NO_DELETION}.sqlite3"
    (folder / foreign).write_bytes(b"")
    found = backup.restore(wrong, tmp_path / "altinci", VERSION)
    assert (found.stays, found.goes, found.another) == (newest, None, None)
    (drawer / foreign).write_bytes(b"")
    assert backup.restore(wrong, tmp_path / "yedinci", VERSION).another == foreign
    # Both disks are away: the copies there may be newer, and nobody can look.
    for place in (folder, other):
        place.rename(place.with_name(place.name + "-yok"))
    found = backup.restore(wrong, tmp_path / "ucuncu", VERSION)
    assert found.stays is None and found.unseen == (other, folder)
    monkeypatch.setenv(backup.SETTING, str(folder))
    assert backup.restore(wrong, tmp_path / "sekizinci", VERSION).unseen == (folder,)
    # A setting that is wrong does not stop a restore. The start of the server says it.
    monkeypatch.setenv(backup.SETTING, "kopyalar")
    assert backup.restore(wrong, tmp_path / "dorduncu", VERSION).unseen == (folder,)


# --- the folders that no setting names ----------------------------------------------------------------------

@pytest.fixture
def second(line, tmp_path):
    """The other disk that the README recommends. The operator made a copy there with `backup --to` and put it away. The
    match on it goes after the restore."""
    made = tmp_path / "ikinci"
    made.mkdir()
    line.match("giden")
    line.copies.keep(made, at_once=True)
    made.rename(tmp_path / "ikinci-cekmecede")
    return made


def plug(place):
    place.with_name(place.name + "-cekmecede").rename(place)


@pytest.mark.parametrize("there", [False, True])
def test_a_restored_server_goes_on_with_the_folders_of_the_command(line, folder, second, monkeypatch, caplog, there):
    """The copy knows the folder and not the copies in it. The server looks there once the disk is back, and from then on
    a deletion reaches it like before the restore."""
    monkeypatch.setenv(backup.SETTING, str(folder))
    newest = line.run(1)[0]
    found = line.restore(newest)
    assert (found.elsewhere, found.unseen) == ((second,), (second,))
    # A restore of the copy that the restored server made still knows it, after a start in between.
    assert set(line.copies.unseen()) == {folder, second}
    found = line.restore(line.run(1)[0])
    assert found.elsewhere == (second,)
    caplog.clear()
    line.run(1)
    assert line.copies.unseen() == (second,)
    away = [text for text in caplog.messages if str(second) in text]
    assert len(away) == 1 and "is not there" in away[0] and "not looked into it since the restore" in away[0]

    if there:
        plug(second)
        line.run(1)
        assert line.copies.unseen() == () and [copy.name for copy in line.copies.known()[1] if copy.folder == second] == [
            path.name for path in files(second)]
        assert holding(second, "giden") == files(second) != []
        line.delete("giden")
    else:
        line.delete("giden")
        line.run(1)
        plug(second)
    line.clock.advance(backup.PASS_SECONDS)
    line.server.run_once()
    assert len(files(second)) == 1 and holding(second, "giden") == holding(folder, "giden") == []
    assert line.copies.unseen() == ()


def test_a_server_without_the_setting_leaves_the_folders_of_a_restore_alone(line, folder, second):
    """The README tells the operator to try a restore on a server without the setting. The folders that the copy knows are
    those of the real server, and on another computer nothing else would tell the two apart."""
    line.restore(line.run(1)[0])
    line.delete("giden")
    plug(second)
    held, begun = files(second), second / f"{backup._UNFINISHED}{line.copies._storage_id()}-0a1b2c3d.raw"
    begun.write_bytes(b"")
    rehearsal = backup.Keeper(line.storage, connector(line.storage / backup.DATABASE), None, VERSION, line.clock)
    for _day in range(2):
        rehearsal.run_once()
        line.clock.advance(DAY)
    assert files(second) == held and begun.exists() and second in line.copies.unseen()
    # The command goes there, because the operator names the folder.
    assert line.copies.keep(second, at_once=True).outdated == 1
    assert len(files(second)) == 1 and holding(second, "giden") == [] and line.copies.unseen() == (folder,)


def test_the_empty_place_of_a_disk_is_no_folder_that_the_server_looked_into(line, folder, second):
    line.restore(line.run(1)[0])
    second.mkdir()
    line.run(1)
    assert line.copies.unseen() == (second,) and list(second.iterdir()) == []
    assert line.copies.obstacle(second).code == "NOT_THE_FOLDER"
    # The operator says that the disk is gone for good. With its copies there, that would not be true.
    second.rmdir()
    plug(second)
    with pytest.raises(backup.Refused) as refused:
        line.copies.forget(second)
    assert refused.value.code == "STILL_THERE" and line.copies.unseen() == (second,)
    second.rename(second.with_name("kayip"))
    assert line.copies.forget(second) == 0 and line.copies.unseen() == ()
    with pytest.raises(backup.Refused) as refused:
        line.copies.forget(second)
    assert refused.value.code == "NOT_KNOWN"


def test_a_folder_that_shows_an_unfinished_file_alone_was_looked_into(line, folder, second):
    """The first copy there died, and its file holds every row that the database had."""
    line.restore(line.run(1)[0])
    plug(second)
    for path in files(second):
        path.unlink()
    (second / f"{backup._UNFINISHED}{line.copies._storage_id()}-0a1b2c3d.raw").write_bytes(b"giden")
    line.run(1)
    assert list(second.iterdir()) == [] and line.copies.unseen() == ()


def test_the_folders_of_a_restore_do_not_close_a_new_one(line, folder, second, tmp_path, caplog):
    line.restore(line.run(1)[0])
    new, missing = tmp_path / "yeni", tmp_path / "yok"
    new.mkdir()
    assert line.copies.keep(new, at_once=True).problem is None and len(files(new)) == 1
    assert set(line.copies.unseen()) == {folder, second}
    # The log says it of the folders that the copy knew, and of no other.
    caplog.clear()
    backup.Keeper(line.storage, connector(line.storage / backup.DATABASE), missing, VERSION, line.clock).run_once()
    said = [[place for place in (missing, second) if str(place) in text] for text in caplog.messages
            if "is not there" in text and "not looked into it since the restore" not in text]
    assert said == [[missing]]


def test_a_folder_under_its_other_name_was_looked_into(line, folder, second, tmp_path):
    line.restore(line.run(1)[0])
    plug(second)
    link = tmp_path / "bag"
    link.symlink_to(second)
    line.copies.keep(link, at_once=True)
    assert line.copies.unseen() == (folder,)
    second.rename(tmp_path / "ikinci-cekmecede")
    assert line.copies.forget(link) == 0


def test_a_file_of_the_database_itself_knows_the_folders_too(line, folder, second, drawer):
    line.run(1)
    database.empty_write_ahead_log(line.storage / backup.DATABASE)
    raw = Path(shutil.copy(line.storage / backup.DATABASE, drawer / "volleystat.sqlite3"))
    assert line.restore(raw).elsewhere == (second, folder)
    assert rows(line.storage, "SELECT * FROM backup_copies") == []


@pytest.mark.parametrize("right", [0, 2])
@pytest.mark.parametrize("knows_more", [False, True])
def test_a_copy_from_the_future_is_never_offered_as_the_newer_one(line, folder, drawer, monkeypatch, caplog, right, knows_more):
    """A wrong clock dated it. It can hold much less than the others, whatever its date says, so nobody is sent to it.
    It stays until the first deletion like the others."""
    line.match("eski")
    line.match("giden")
    first = line.run(1)[0]
    wrong = Path(shutil.copy(first, drawer))
    if knows_more:
        line.delete("giden")
    line.clock.advance(4 * 365 * DAY)
    ahead = line.copies.keep(folder, at_once=True).made.path
    line.clock.set_back(4 * 365 * DAY)
    newer = line.run(right)
    first.unlink(missing_ok=True)
    monkeypatch.setenv(backup.SETTING, str(folder))
    found = line.restore(wrong)
    assert (found.stays, found.goes) == (newer[-1] if newer else None, None)
    caplog.clear()
    line.run(1)
    offered = [text for text in caplog.messages if "newer than this database" in text]
    assert offered == [
        "Copies that can be newer than this database: 2. The server leaves them alone until somebody deletes something. A"
        " player who leaves a team deletes something too. Then they go like every older copy. The newest is"
        f" {path}. The README says how to restore it (Yedek ve geri yükleme)." for path in newer[-1:]]
    assert str(ahead) not in caplog.text and ahead.exists()
    line.delete("eski")
    line.run(1)
    assert len(files(folder)) == 1 and not ahead.exists()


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


@pytest.mark.parametrize("made_by, newer", [("0.14.1", True), ("0.100.0", True), ("1.0.0", True), (VERSION, False), ("0.9.9", False)])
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
