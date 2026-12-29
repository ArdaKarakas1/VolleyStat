"""The writer lock and the write transactions of the connector (app/writerlock.py, app/db.py)."""
import ast
import asyncio
import logging
import re
import sqlite3
import subprocess
import sys
import threading
import time
from contextlib import closing
from pathlib import Path

import anyio
import anyio.to_thread
import pytest

from app import db as database
from app.db import connector, migrate, new_id
from app.writerlock import WriterLock
from tests.helpers import create_team, serve, wait_for
from tests.test_api import create_match, create_upload


@pytest.fixture
def path(tmp_path):
    """A database with one table that numbers its rows in the order they were written."""
    file = tmp_path / "queue.sqlite3"
    with closing(sqlite3.connect(file)) as db, db:
        db.execute("PRAGMA journal_mode=WAL")
        db.execute("CREATE TABLE written (place INTEGER PRIMARY KEY, who)")
    return file


def written(path):
    with closing(sqlite3.connect(path)) as db:
        return [who for (who,) in db.execute("SELECT who FROM written ORDER BY place")]


def write(connect, who, ticket=None):
    with connect(write=True, ticket=ticket) as db:
        db.execute("INSERT INTO written(who) VALUES(?)", (who,))


class Holder:
    """A thread that holds the lock until the test lets it go."""

    def __init__(self, lock):
        self.lock, self.taken, self.release = lock, threading.Event(), threading.Event()
        self.thread = threading.Thread(target=self._hold, daemon=True)

    def _hold(self):
        with self.lock.held():
            self.taken.set()
            self.release.wait(10)

    def __enter__(self):
        self.thread.start()
        assert self.taken.wait(5)
        return self

    def __exit__(self, *_error):
        self.release.set()
        self.thread.join(5)


# --- the line -----------------------------------------------------------------------------------------

def test_writers_run_in_ticket_order(path):
    """The threads ask for their turn in the reverse order of their tickets, and the tickets decide."""
    connect = connector(path)
    tickets = [connect.lock.reserve() for _ in range(20)]
    threads = []
    for place in reversed(range(20)):
        threads.append(threading.Thread(target=write, args=(connect, place, tickets[place])))
        threads[-1].start()
    for thread in threads:
        thread.join(10)
    assert written(path) == list(range(20))


def test_a_ticket_reserved_on_the_loop_keeps_its_place(path):
    """A burst of 100 requests takes its tickets on the event loop and writes on four threads, while two other
    writers keep the lock busy. The rows stand in the order of the tickets, and so do the publications."""
    connect = connector(path)
    published, stop = [], threading.Event()

    def others():
        while not stop.is_set():
            write(connect, None)

    async def request(limiter, place):
        ticket = connect.lock.reserve()

        def work():
            with connect(write=True, ticket=ticket) as db:
                db.execute("INSERT INTO written(who) VALUES(?)", (place,))
                db.after_commit.append(lambda: published.append(place))

        try:
            await anyio.to_thread.run_sync(work, limiter=limiter)
        finally:
            connect.lock.give_back(ticket)

    async def burst():
        limiter = anyio.CapacityLimiter(4)
        await asyncio.gather(*(request(limiter, place) for place in range(100)))

    busy = [threading.Thread(target=others) for _ in range(2)]
    for thread in busy:
        thread.start()
    try:
        asyncio.run(burst())
    finally:
        stop.set()
        for thread in busy:
            thread.join(10)
    assert [who for who in written(path) if who is not None] == list(range(100))
    assert published == list(range(100))


def test_a_nested_write_transaction_raises(path):
    """A thread that writes and asks again would wait for itself. It gets an error at once, its first
    transaction is rolled back, and the next writer runs."""
    connect = connector(path)
    with pytest.raises(RuntimeError, match="do not nest"):
        with connect(write=True) as db:
            db.execute("INSERT INTO written(who) VALUES('outer')")
            write(connect, "inner")
    # A read inside a write takes no ticket.
    with connect(write=True) as db:
        db.execute("INSERT INTO written(who) VALUES('next')")
        with connect() as reader:
            assert reader.execute("SELECT COUNT(*) FROM written").fetchone()[0] == 0
    assert written(path) == ["next"]


def test_the_event_loop_thread_never_takes_the_lock(path):
    """The loop may take a ticket and give it back. A write transaction on it raises, also with a ticket."""
    connect = connector(path)

    async def on_the_loop():
        with pytest.raises(RuntimeError, match="event loop"):
            write(connect, "loop")
        ticket = connect.lock.reserve()
        with pytest.raises(RuntimeError, match="event loop"):
            write(connect, "loop", ticket)
        connect.lock.give_back(ticket)
        await anyio.to_thread.run_sync(write, connect, "thread")

    asyncio.run(on_the_loop())
    assert written(path) == ["thread"]


def test_a_failed_begin_gives_the_lock_to_the_next_writer(path, monkeypatch):
    """Another program holds SQLite's own lock longer than the busy timeout. No transaction opens, so there is
    nothing to roll back, and the writer after it still gets its turn."""
    monkeypatch.setattr(database, "BUSY_SECONDS", 0.1)
    connect = connector(path, ticket_wait=2.0)
    other = subprocess.Popen(
        [sys.executable, "-c", "import sqlite3, sys\n"
         "db = sqlite3.connect(sys.argv[1], isolation_level=None)\n"
         "db.execute('BEGIN IMMEDIATE')\n"
         "print('held', flush=True)\n"
         "sys.stdin.readline()\n"
         "db.execute('COMMIT')\n"
         "print('free', flush=True)\n", str(path)],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    try:
        assert other.stdout.readline().strip() == "held"
        with pytest.raises(sqlite3.OperationalError, match="locked"):
            write(connect, "refused")
        other.stdin.write("\n")
        other.stdin.flush()
        assert other.stdout.readline().strip() == "free"
        write(connect, "next")
    finally:
        other.communicate(timeout=10)
    assert written(path) == ["next"]


def test_a_failed_connect_gives_the_lock_to_the_next_writer(tmp_path):
    """The database file can not be opened: its folder does not exist yet."""
    path = tmp_path / "later" / "volleystat.sqlite3"
    connect = connector(path, ticket_wait=2.0)
    with pytest.raises(sqlite3.OperationalError, match="open"):
        with connect(write=True):
            pytest.fail("the block ran without a database")
    path.parent.mkdir()
    with connect(write=True) as db:
        db.execute("CREATE TABLE written (place INTEGER PRIMARY KEY, who)")
    assert written(path) == []


def test_the_connection_opens_and_closes_while_the_lock_is_held(path, monkeypatch):
    """The next writer finds the file as this one leaves it, also after a refusal."""
    connect = connector(path)
    taken = []

    def note(step):
        ticket = connect.lock.reserve()
        taken.append((step, ticket.gate.locked()))
        connect.lock.give_back(ticket)

    class Watched(database.Connection):
        def __init__(self, *args, **kwargs):
            note("open")
            super().__init__(*args, **kwargs)

        def close(self):
            super().close()
            note("closed")

    monkeypatch.setattr(database, "Connection", Watched)
    write(connect, "stored")
    assert taken == [("open", True), ("closed", True)]
    with pytest.raises(ValueError):
        with connect(write=True):
            raise ValueError
    assert taken == [("open", True), ("closed", True)] * 2


def test_a_writer_waits_30_seconds_for_its_turn_and_for_another_program(path):
    """The two waits as the server runs with them. A test or a server that names another wait for its turn gets it."""
    connect = connector(path)
    assert connect.lock.wait == 30.0
    with connect(write=True) as db:
        assert db.execute("PRAGMA busy_timeout").fetchone()[0] == 30_000
    connect = connector(path, ticket_wait=0.05)
    with Holder(connect.lock):
        with pytest.raises(sqlite3.OperationalError, match="database is locked"):
            write(connect, "refused")
    assert written(path) == []


def test_an_abandoned_ticket_is_skipped():
    """The second writer gives up before its turn. The first one's release passes it over and reaches the third."""
    lock = WriterLock(wait=0.2, step=0.05)
    with Holder(lock) as first:
        with pytest.raises(sqlite3.OperationalError, match="database is locked"):
            with lock.held():
                pytest.fail("the second writer ran beside the first")
        third = lock.reserve()
        first.release.set()
        with lock.held(third):
            pass
    with lock.held():
        pass


@pytest.mark.parametrize("turn", ("came", "waits"))
def test_a_ticket_given_back_unused_lets_the_next_writer_run(turn):
    """A request that fails before it writes gives its ticket back, whether its turn had come or not. A writer
    that then comes with that ticket is refused at once: nobody would ever open its gate."""
    lock = WriterLock(wait=5.0, step=1.0)
    first = lock.reserve()
    second, third = lock.reserve(), lock.reserve()
    given_back = first if turn == "came" else second
    if turn == "came":
        lock.give_back(first)
        with lock.held(second):
            pass
    else:
        lock.give_back(second)
        with lock.held(first):
            pass
    began = time.monotonic()
    with pytest.raises(RuntimeError, match="given back"):
        with lock.held(given_back):
            pytest.fail("a ticket that was given back opened the lock")
    with lock.held(third):
        pass
    # Giving back a ticket that wrote, or giving one back twice, changes nothing.
    fourth, fifth = lock.reserve(), lock.reserve()
    for ticket in (first, second, third):
        lock.give_back(ticket)
    with pytest.raises(RuntimeError, match="used already"):
        with lock.held(third):
            pytest.fail("one ticket opened the lock twice")
    with lock.held(fourth):
        lock.give_back(fourth)
        assert not fifth.gate.acquire(blocking=False), "a ticket in use let the next writer in"
    with lock.held(fifth):
        pass
    assert time.monotonic() - began < 1.0


def test_a_stopped_process_costs_one_step_of_the_wait(monkeypatch):
    """The computer sleeps for 35 seconds while a writer waits. Its clock has then moved past the whole 30
    seconds, but only the step that was running is over, so the writer keeps its turn."""
    lock = WriterLock()
    real, slept, steps = time.monotonic, [0.0], []
    monkeypatch.setattr(time, "monotonic", lambda: real() + slept[0])

    class Gate:
        """The gate of the waiting ticket. The process stops during its first wait."""

        def __init__(self, gate):
            self.gate = gate

        def acquire(self, blocking=True, timeout=-1):
            if not blocking:
                return self.gate.acquire(blocking=False)
            steps.append(timeout)
            if len(steps) == 1:
                slept[0] += 35.0
                first.release.set()
                first.thread.join(5)
                return False
            return self.gate.acquire(timeout=timeout)

        def release(self):
            self.gate.release()

    with Holder(lock) as first:
        ticket = lock.reserve()
        ticket.gate = Gate(ticket.gate)
        with lock.held(ticket):
            pass
    assert steps == [1.0, 1.0]


def test_a_writer_waits_at_most_its_whole_wait_in_steps():
    lock = WriterLock(wait=2.5, step=1.0)
    steps = []

    class Closed:
        def acquire(self, blocking=True, timeout=-1):
            if blocking:
                steps.append(timeout)
            return False

        def release(self):
            pytest.fail("a ticket whose writer gave up got the turn")

    first, second = lock.reserve(), lock.reserve()
    second.gate = Closed()
    with pytest.raises(sqlite3.OperationalError, match="database is locked"):
        with lock.held(second):
            pytest.fail("the writer ran without its turn")
    assert steps == [1.0, 1.0, 0.5]
    with lock.held(first):
        pass
    with lock.held():
        pass


def test_a_turn_that_comes_as_the_wait_ends_is_taken():
    """The writer ahead lets go between the end of the last step and the last look at the gate. Nobody would open
    the next gate if this writer left now."""
    lock = WriterLock(wait=1.0, step=1.0)
    ahead = lock.held()
    ahead.__enter__()
    ticket = lock.reserve()

    class LateGate:
        def __init__(self, gate):
            self.gate = gate

        def acquire(self, blocking=True, timeout=-1):
            if blocking:
                ahead.__exit__(None, None, None)
                return False
            return self.gate.acquire(blocking=False)

        def release(self):
            self.gate.release()

    ticket.gate = LateGate(ticket.gate)
    # The writer stands in another thread, as every second writer of the server does.
    ran = []

    def writer():
        with lock.held(ticket):
            ran.append("late")

    thread = threading.Thread(target=writer)
    thread.start()
    thread.join(5)
    assert ran == ["late"]
    with lock.held():
        pass


def test_giving_back_a_ticket_in_use_changes_nothing():
    """A request that ends early gives its ticket back while its thread still waits or writes. The writer keeps
    its place, and nobody runs beside it."""
    lock = WriterLock(wait=5.0, step=0.1)
    with Holder(lock) as holder:
        ticket, ran = lock.reserve(), []

        def writer():
            with lock.held(ticket):
                lock.give_back(ticket)
                other = lock.reserve()
                ran.append(other.gate.acquire(blocking=False))
                lock.give_back(other)

        thread = threading.Thread(target=writer)
        thread.start()
        deadline = time.monotonic() + 5
        while not ticket.used and time.monotonic() < deadline:
            time.sleep(0.001)
        lock.give_back(ticket)
        holder.release.set()
        thread.join(5)
    assert ran == [False], "the writer lost its place, or a second one ran beside it"
    with lock.held():
        pass


def test_a_writer_that_begins_during_the_hand_over_still_can_not_nest():
    """The next writer runs before the one ahead has finished letting go. What that one still does must not wipe
    out who writes now, or a nested write would wait for itself."""
    lock = WriterLock(wait=2.0, step=1.0)
    ticket, inside, let_go, heard = None, threading.Event(), threading.Event(), []

    class Gate:
        """Opens for the next writer and holds the one ahead until that writer is inside its block."""

        def __init__(self, gate):
            self.gate = gate

        def acquire(self, blocking=True, timeout=-1):
            return self.gate.acquire(blocking, timeout)

        def release(self):
            self.gate.release()
            inside.wait(5)

    def writer():
        with lock.held(ticket):
            inside.set()
            let_go.wait(5)
            try:
                with lock.held():
                    heard.append("ran")
            except Exception as error:
                heard.append(type(error))

    with lock.held():
        ticket = lock.reserve()
        ticket.gate = Gate(ticket.gate)
        thread = threading.Thread(target=writer)
        thread.start()
        wait_for(lambda: ticket.used)
    let_go.set()
    thread.join(10)
    assert inside.is_set() and heard == [RuntimeError]


def test_an_interrupted_wait_lets_the_next_writer_run():
    """A signal ends the wait of a writer whose turn has just come. Nobody may stay behind its ticket."""
    lock = WriterLock(wait=1.0, step=1.0)

    class Interrupted:
        def __init__(self, gate):
            self.gate = gate

        def acquire(self, blocking=True, timeout=-1):
            if blocking:
                raise KeyboardInterrupt
            return self.gate.acquire(blocking=False)

        def release(self):
            self.gate.release()

    for turn_came in (True, False):
        ahead = None if turn_came else lock.reserve()
        ticket, after = lock.reserve(), lock.reserve()
        ticket.gate = Interrupted(ticket.gate)
        with pytest.raises(KeyboardInterrupt):
            with lock.held(ticket):
                pytest.fail("the interrupted writer ran")
        if ahead is not None:
            with lock.held(ahead):
                pass
        with lock.held(after):
            pass


# --- one write transaction ----------------------------------------------------------------------------

def test_after_commit_runs_in_commit_order_and_not_after_a_rollback(path):
    """What the server keeps in memory follows the file: the functions run once the rows can be read, before
    the next writer begins, and never for a transaction that was rolled back."""
    connect = connector(path)
    seen = []

    def writer(who):
        with connect(write=True) as db:
            place = db.execute("INSERT INTO written(who) VALUES(?)", (who,)).lastrowid

            def publish():
                with connect() as reader:
                    seen.append((place, reader.execute("SELECT MAX(place) FROM written").fetchone()[0]))

            db.after_commit.append(publish)
            db.after_commit.append(lambda: seen.append((place, "second")))

    threads = [threading.Thread(target=writer, args=(who,)) for who in range(12)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(10)
    assert seen == [entry for place in range(1, 13) for entry in ((place, place), (place, "second"))]

    with pytest.raises(ValueError):
        with connect(write=True) as db:
            db.after_commit.append(lambda: seen.append("rolled back"))
            raise ValueError
    write(connect, "next")
    assert "rolled back" not in seen


def test_a_commit_that_fails_publishes_nothing(path):
    """A reference that SQLite checks at the end refuses the COMMIT itself. The caller hears it, memory keeps
    showing what the file holds, and the next writer runs."""
    with closing(sqlite3.connect(path)) as db, db:
        db.execute("CREATE TABLE guests (host REFERENCES written(place) DEFERRABLE INITIALLY DEFERRED)")
    connect = connector(path)
    published = []
    with pytest.raises(sqlite3.IntegrityError, match="FOREIGN KEY"):
        with connect(write=True) as db:
            db.execute("INSERT INTO written(who) VALUES('refused')")
            db.execute("INSERT INTO guests(host) VALUES(99)")
            db.changed_pools.add("pool")
            db.after_commit.append(lambda: published.append("refused"))
    assert published == [] and db.after_commit == [] and db.changed_pools == set()
    with connect(write=True) as db:
        db.execute("INSERT INTO written(who) VALUES('next')")
        db.after_commit.append(lambda: published.append("next"))
    assert published == written(path) == ["next"]


def test_an_error_after_the_commit_does_not_reach_the_caller(path, caplog):
    """The row is stored, so the request has done its work. The failure is logged and the next function runs.
    A function that opens a write transaction fails in this way: its thread still holds the lock."""
    connect = connector(path)
    ran = []
    with caplog.at_level(logging.ERROR):
        with connect(write=True) as db:
            db.execute("INSERT INTO written(who) VALUES('stored')")
            db.after_commit.append(lambda: 1 / 0)
            db.after_commit.append(lambda: write(connect, "nested"))
            db.after_commit.append(lambda: ran.append("last"))
    assert ran == ["last"] and written(path) == ["stored"]
    assert [record.exc_info[0] for record in caplog.records] == [ZeroDivisionError, RuntimeError]


def test_a_rollback_forgets_the_changed_pools(path):
    connect = connector(path)
    with pytest.raises(ValueError):
        with connect(write=True) as db:
            db.changed_pools.add("pool")
            db.after_commit.append(lambda: pytest.fail("ran after a rollback"))
            raise ValueError
    assert db.changed_pools == set() and db.after_commit == []
    with connect(write=True) as db:
        assert db.changed_pools == set()


class Recovery:
    """Stands in for the live memory of the join queue: `wanted` times it is due, then no more."""

    def __init__(self, wanted=1):
        self.left, self.calls = wanted, []

    def due(self):
        return self.left > 0

    def run(self, db):
        self.calls.append("run")
        db.execute("INSERT INTO written(who) VALUES('recovery')")
        db.after_commit.append(lambda: self.calls.append("published"))

    def done(self):
        self.calls.append("done")
        self.left -= 1


def test_recovery_commits_on_its_own_before_the_caller(path):
    """The first writer after a pause runs the recovery under its own ticket. Its refusal rolls back its own
    rows only. A recovery that is due again runs again, and a read never runs one."""
    connect = connector(path)
    connect.recovery = recovery = Recovery(wanted=2)
    with connect() as db:
        db.execute("SELECT 1")
    assert recovery.calls == []
    with pytest.raises(ValueError):
        with connect(write=True) as db:
            assert db.after_commit == []
            db.execute("INSERT INTO written(who) VALUES('caller')")
            raise ValueError
    assert recovery.calls == ["run", "published", "done"] * 2
    write(connect, "next")
    assert written(path) == ["recovery", "recovery", "next"]


def test_a_pause_while_another_program_writes_is_recovered_before_the_caller(path, monkeypatch):
    """The server stops while its writer waits for SQLite's own lock. The recovery becomes due after the writer
    asked for that lock, and it still runs before the writer's own block."""
    connect = connector(path)
    connect.recovery = recovery = Recovery(wanted=0)
    asks = threading.Event()

    class Waiting(database.Connection):
        def execute(self, sql, *parameters):
            if sql == "BEGIN IMMEDIATE":
                asks.set()
            return super().execute(sql, *parameters)

    monkeypatch.setattr(database, "Connection", Waiting)
    with closing(sqlite3.connect(path, isolation_level=None)) as other:
        other.execute("BEGIN IMMEDIATE")
        thread = threading.Thread(target=write, args=(connect, "caller"))
        thread.start()
        assert asks.wait(5)
        recovery.left = 1
        other.execute("COMMIT")
    thread.join(10)
    assert recovery.calls == ["run", "published", "done"]
    assert written(path) == ["recovery", "caller"]


def test_a_recovery_that_fails_is_rolled_back_and_stays_due(path):
    """The caller gets the error instead of judging times that were not moved, and the next writer tries again."""
    connect = connector(path)
    connect.recovery = recovery = Recovery()
    run = recovery.run

    def fails(db):
        run(db)
        raise ValueError("recovery")

    recovery.run = fails
    with pytest.raises(ValueError, match="recovery"):
        write(connect, "caller")
    assert written(path) == [] and recovery.due()
    recovery.run = run
    write(connect, "next")
    assert written(path) == ["recovery", "next"]


# --- the whole app ------------------------------------------------------------------------------------

def test_no_write_of_the_whole_app_starts_on_the_loop(storage, monkeypatch, caplog):
    """The start of the server, a registration, a team, an upload and the stop. A write on the event loop would
    hold up every request while it waits, and the sweep's start would log the refusal and count no uptime."""
    held, on_a_loop = WriterLock.held, []

    def watched(self, ticket=None):
        try:
            asyncio.get_running_loop()
        except RuntimeError:
            on_a_loop.append(False)
        else:
            on_a_loop.append(True)
        return held(self, ticket)

    monkeypatch.setattr(WriterLock, "held", watched)
    with serve(storage, None, start_worker=True) as client:
        assert client.app.state.sweeper._counted is not None, "the sweep did not read its uptime at the start"
        started = len(on_a_loop)
        assert started > 0
        opened = client.post("/v1/auth/register", json={
            "username": "test.yeni", "displayName": "Test Yeni", "password": "kirmizi-Kapi-17"})
        assert opened.status_code == 201, opened.text
        create_team(client)
        upload_id = create_upload(client, create_match(client), size=3).json()["uploadId"]
        assert client.put(f"/v1/uploads/{upload_id}/chunks?offset=0", content=b"abc").status_code == 200
        assert len(on_a_loop) > started
    assert not any(on_a_loop)
    assert not [record for record in caplog.records if record.levelno >= logging.ERROR]


def test_the_migrated_storage_opens_through_the_connector(storage):
    """The connector's connections read rows by name and hold the foreign keys, as the routes expect."""
    path = storage / "volleystat.sqlite3"
    migrate(path)
    connect = connector(path)
    with pytest.raises(sqlite3.IntegrityError):
        with connect(write=True) as db:
            db.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,?,?,?,?)",
                       (new_id(), new_id(), "MEMBER", "STARTER", "2026-11-17T12:00:00Z"))
    with connect() as db:
        assert db.execute("SELECT COUNT(*) AS teams FROM teams").fetchone()["teams"] == 0


def test_no_statement_numbers_its_placeholders():
    """Python 3.12.3 takes "?1" for a named placeholder. With a tuple it warns on every use, and says that Python 3.14
    raises an error. A plain "?" or a name with a dictionary means the same to every Python."""
    numbered = [f"{file.name}:{node.lineno}" for file in sorted(Path(database.__file__).parent.rglob("*.py"))
                for node in ast.walk(ast.parse(file.read_text(encoding="utf-8")))
                if isinstance(node, ast.Constant) and isinstance(node.value, str) and re.search(r"\?\d", node.value)]
    assert numbered == []
