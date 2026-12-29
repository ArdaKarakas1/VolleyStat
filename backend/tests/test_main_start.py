"""How the server starts and stops: the limit on open files, the key of the invites' codes, the phones that wait for
news at a stop, and what health says of links."""
import logging
import os
import re
import sqlite3
import subprocess
import sys
import types
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import httpx
import pytest
from fastapi.testclient import TestClient

from app import __main__ as command
from app import backup, links, media
from app.jointypes import JoinSettings
from app.main import create_app
from tests.helpers import OWNER, create_team, rows, serve, session_for, sign_in, wait_for
from tests.test_join_routes import Club

BACKEND = Path(__file__).parent.parent


# --- open files ---------------------------------------------------------------------------------------------

UNLIMITED = -1


class Limits:
    """Stands for the module `resource`: the limits of this process, and what the system does with a change."""

    RLIMIT_NOFILE, RLIM_INFINITY = 7, UNLIMITED

    def __init__(self, soft, hard, refusal=None):
        self.now, self.refusal = (soft, hard), refusal

    def getrlimit(self, which):
        assert which == self.RLIMIT_NOFILE
        return self.now

    def setrlimit(self, which, limits):
        assert which == self.RLIMIT_NOFILE
        if self.refusal is not None:
            raise self.refusal
        self.now = limits


@pytest.mark.parametrize("soft, hard, becomes", [
    (1024, 524_288, 4096),
    (256, UNLIMITED, 4096),          # macOS starts a program with 256 of any number.
    (1024, 2048, 2048),
    (8192, 524_288, 8192),           # More than the server needs stays: the operator chose it.
    (UNLIMITED, UNLIMITED, UNLIMITED),
])
def test_the_start_raises_the_limit_on_open_files(monkeypatch, soft, hard, becomes):
    limits = Limits(soft, hard)
    monkeypatch.setitem(sys.modules, "resource", limits)
    assert command.raise_open_file_limit() == (None if becomes == UNLIMITED else becomes)
    assert limits.now == (becomes, hard)


@pytest.mark.parametrize("refusal", [ValueError("not allowed to raise maximum limit"), OSError("invalid argument")])
def test_a_system_that_refuses_the_new_limit_keeps_the_old_one(monkeypatch, refusal):
    limits = Limits(300, 524_288, refusal)
    monkeypatch.setitem(sys.modules, "resource", limits)
    assert command.raise_open_file_limit() == 300
    assert limits.now == (300, 524_288)


def test_a_platform_without_such_limits_changes_nothing(monkeypatch):
    monkeypatch.setitem(sys.modules, "resource", None)
    assert command.raise_open_file_limit() is None


@pytest.fixture
def started(monkeypatch, tmp_path):
    """Runs `python -m app` in this process on an empty storage folder, up to the moment the server would listen. The
    server has all it needs: ffprobe and a folder for the copies of its database."""
    storage = tmp_path / "storage"
    monkeypatch.setenv("VOLLEYSTAT_STORAGE", str(storage))
    monkeypatch.setenv(backup.SETTING, str(tmp_path / "kopyalar"))
    monkeypatch.setattr(media, "probe_available", lambda: True)
    monkeypatch.setattr(sys, "argv", ["app", "--port", "8155", "--analyzer", "none"])
    run = types.SimpleNamespace(storage=storage, app=None, options=None)

    def listen(app, **options):
        run.app, run.options = app, options

    monkeypatch.setattr(command.uvicorn, "run", listen)

    def start():
        try:
            command.main()
        finally:
            if run.app is not None:
                run.app.state.storage_lock.release()
        return run

    run.start = start
    return run


def test_few_open_files_leave_a_quarter_of_them_to_the_polls(monkeypatch, started, caplog):
    monkeypatch.setitem(sys.modules, "resource", Limits(256, 800))
    with caplog.at_level(logging.INFO):
        run = started.start()
    assert run.app.state.queue.settings == JoinSettings(polls_per_server=200)
    said = [record.getMessage() for record in caplog.records]
    assert len(said) == 1 and "800" in said[0] and "200" in said[0], said


def test_enough_open_files_leave_the_polls_as_they_are(monkeypatch, started, caplog):
    monkeypatch.setitem(sys.modules, "resource", Limits(256, 524_288))
    run = started.start()
    assert run.app.state.queue.settings == JoinSettings()
    assert caplog.records == []
    # Loopback only, no line for a request, and a stop that does not wait for the end of every poll.
    assert run.options == {"host": "127.0.0.1", "port": 8155, "http": command.Connection, "access_log": False,
                           "forwarded_allow_ips": "", "timeout_graceful_shutdown": 2}


# --- what the server goes without ---------------------------------------------------------------------------

@pytest.mark.parametrize("folder", [None, "", "  "])
def test_a_start_without_ffprobe_or_a_backup_folder_says_so_once(monkeypatch, started, caplog, folder):
    monkeypatch.setattr(media, "probe_available", lambda: False)
    monkeypatch.setenv(backup.SETTING, folder or "")
    if folder is None:
        monkeypatch.delenv(backup.SETTING)
    run = started.start()
    assert run.app is not None
    said = [record.getMessage() for record in caplog.records]
    assert len(said) == 2 and "ffprobe" in said[0] and backup.SETTING in said[1] and "no daily copies" in said[1], said
    assert all("\n" not in line for line in said)


# --- the stop -----------------------------------------------------------------------------------------------

def test_a_stop_answers_the_phone_that_waits_for_news(tmp_path):
    """A real server that is told to stop while a poll waits in it. The poll gets the present state as its answer. A stop
    that waited for the poll would cancel it, and the phone would get an error that no client can read."""
    storage, said = tmp_path / "storage", tmp_path / "said.txt"
    storage.mkdir()
    for username in (OWNER, "test.bir", "test.iki"):
        session_for(storage, username)
    with open(said, "wb") as output:
        # Port 0: the system picks a free one, and the server names it.
        server = subprocess.Popen([sys.executable, "-m", "app", "--port", "0", "--analyzer", "none"], cwd=BACKEND,
                                  env={**os.environ, "VOLLEYSTAT_STORAGE": str(storage)}, stdout=output,
                                  stderr=subprocess.STDOUT)
    try:
        address = wait_for(lambda: re.search(r"http://127\.0\.0\.1:\d+", said.read_text()), timeout=30)[0]
        with httpx.Client(base_url=address, timeout=30, trust_env=False) as client, ThreadPoolExecutor(1) as threads:
            _holder, second = Club(sign_in(client, storage), storage, None).claims("test.bir", "test.iki")
            claimed_at = second.stored()["seen_at"]
            poll = threads.submit(second.caller.get, second.url, params={"view": second.shown["view"], "wait": 15})
            # The server writes the sign of life of every poll that reached it, so this one waits there now.
            wait_for(lambda: second.stored()["seen_at"] > claimed_at)
            server.terminate()
            answer = poll.result(timeout=30)
            server.wait(timeout=30)
    finally:
        if server.poll() is None:
            server.kill()
            server.wait()
    assert (answer.status_code, answer.headers["content-type"]) == (200, "application/json"), answer.text
    assert answer.json()["view"] == second.shown["view"]
    assert "Traceback" not in said.read_text() and "ERROR" not in said.read_text(), said.read_text()


# --- the link key -------------------------------------------------------------------------------------------

def refused_start(started, capsys) -> str:
    """The one line of a start that the link key ends with exit code 1."""
    with pytest.raises(SystemExit) as stopped:
        started.start()
    assert stopped.value.code == 1
    assert started.app is None
    said = capsys.readouterr()
    assert said.out == "" and said.err.endswith("\n") and said.err.count("\n") == 1, said
    return said.err


def test_a_link_key_inside_the_storage_folder_ends_the_start(monkeypatch, started, capsys):
    key = started.storage / "link.key"
    monkeypatch.setenv(links.KEY_VARIABLE, str(key))
    assert str(key) in refused_start(started, capsys)
    # The refusal came before the folder was made.
    assert not started.storage.exists()


def test_a_link_key_without_a_folder_ends_the_start(monkeypatch, started, capsys, tmp_path):
    # The parent is a file. A folder without the right to write would stop nobody here: the tests may run as root.
    (tmp_path / "file").write_text("no folder")
    key = tmp_path / "file" / "link.key"
    monkeypatch.setenv(links.KEY_VARIABLE, str(key))
    assert str(key) in refused_start(started, capsys)


@pytest.mark.parametrize("named", ["link.key", "~/keys/link.key"])
def test_a_link_key_without_a_full_path_ends_the_start(monkeypatch, started, capsys, tmp_path, named):
    # The folder in which the server starts, and the home folder of the operator.
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("HOME", str(tmp_path / "home"))
    monkeypatch.setenv(links.KEY_VARIABLE, named)
    said = refused_start(started, capsys)
    assert links.KEY_VARIABLE in said and named in said
    # No key was made anywhere, and no storage folder either.
    assert list(tmp_path.iterdir()) == []


def test_a_link_key_of_the_wrong_length_ends_the_command_with_one_line(tmp_path):
    key = tmp_path / "link.key"
    key.write_bytes(b"k" * 31)
    environment = {**os.environ, links.KEY_VARIABLE: str(key), "VOLLEYSTAT_STORAGE": str(tmp_path / "storage")}
    ended = subprocess.run([sys.executable, "-m", "app", "--port", "8156", "--analyzer", "none"], cwd=BACKEND,
                           env=environment, capture_output=True, text=True, timeout=30)
    assert ended.returncode == 1, ended
    assert ended.stdout == "" and ended.stderr.count("\n") == 1, ended.stderr
    assert str(key) in ended.stderr and "31 bytes" in ended.stderr and "kkk" not in ended.stderr
    assert key.read_bytes() == b"k" * 31


@pytest.mark.parametrize("named", ["kopyalar", "~/kopyalar", "storage", "storage/kopyalar"])
def test_a_backup_folder_that_can_not_be_right_ends_the_start(monkeypatch, started, capsys, tmp_path, named):
    """No full path, or a folder in the storage folder. A folder that is not there ends nothing: its disk may come."""
    named = str(tmp_path / named) if named.startswith("storage") else named
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv(backup.SETTING, named)
    assert named in refused_start(started, capsys)
    assert list(tmp_path.iterdir()) == []


def test_a_damaged_database_ends_the_start_with_one_line(started, capsys):
    started.storage.mkdir()
    (started.storage / "volleystat.sqlite3").write_bytes(b"x" * 5000)
    said = refused_start(started, capsys)
    assert said.count("\n") == 1 and "file is not a database" in said and "README" in said


def test_another_error_of_the_database_keeps_its_traceback(monkeypatch, started):
    """A wrong statement is a bug of the program and no damage, and its line has to say where it stands."""
    def broken(*_args, **_kwargs):
        raise sqlite3.OperationalError("no such column: x")

    monkeypatch.setattr(command, "create_app", broken)
    with pytest.raises(sqlite3.OperationalError):
        started.start()


@pytest.mark.parametrize("named", [True, False])
def test_the_start_writes_down_what_the_commands_can_not_see(monkeypatch, tmp_path, named):
    storage, folder = tmp_path / "storage", tmp_path / "kopyalar"
    monkeypatch.setenv(backup.SETTING, str(folder) if named else "")
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "3")
    with serve(storage, "none", start_worker=True):
        assert rows(storage, "SELECT backup_folder, disk_floor FROM server_run") == [
            {"backup_folder": str(folder) if named else None, "disk_floor": 3 * 1024 ** 3}]
    # The next start may go without the folder.
    monkeypatch.delenv(backup.SETTING)
    with serve(storage, "none", start_worker=True):
        assert rows(storage, "SELECT backup_folder FROM server_run") == [{"backup_folder": None}]


def key_warnings(caplog, key) -> list[str]:
    return [record.getMessage() for record in caplog.records if str(key) in record.getMessage()]


def test_a_key_made_beside_live_links_is_a_warning(monkeypatch, tmp_path, caplog):
    storage, key = tmp_path / "storage", tmp_path / "keys" / "link.key"
    storage.mkdir()
    monkeypatch.setenv(links.KEY_VARIABLE, str(key))
    with serve(storage, "none") as client:
        # The first start of a new server made the key too. No link is live, so nobody lost a code.
        assert key.is_file() and key_warnings(caplog, key) == []
        team = create_team(client)
        invite = team["invite"]
    with TestClient(create_app(storage, analyzer="none", start_worker=False)):
        assert key_warnings(caplog, key) == []
    key.unlink()
    with TestClient(create_app(storage, analyzer="none", start_worker=False)):
        said = key_warnings(caplog, key)
    assert len(said) == 1 and "codes" in said[0], said
    assert invite["code"] not in said[0] and invite["token"] not in said[0]
    # Nobody has to renew an invite that is closed.
    with serve(storage, "none") as client:
        assert client.delete(f"/v1/teams/{team['id']}/invite").status_code == 204
    key.unlink()
    with TestClient(create_app(storage, analyzer="none", start_worker=False)):
        assert key.is_file() and key_warnings(caplog, key) == said


# --- health -------------------------------------------------------------------------------------------------

def test_health_says_how_links_look_here(client):
    body = client.get("/v1/health").json()
    # No address of the server stands in a link yet, so the app shows the code.
    assert body["links"] == {"publicUrl": False, "codeLength": links.CODE_LENGTH} == {"publicUrl": False, "codeLength": 8}
