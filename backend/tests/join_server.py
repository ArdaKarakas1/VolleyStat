"""A real server in a process of its own, and phones that talk to it over plain sockets.

The other join tests run the app inside the test process and move its clock by hand. Some things only a running server
has: a hundred requests that arrive together and compete for its threads, a body that comes long after its headers,
another program that holds the database, a process that stands still or dies. test_join_concurrency.py and
test_join_restart.py look at these with the pieces of this module.

start() runs `python -m app`, as the README does. When a test gives other times (JoinSettings), it runs this file
instead, which starts the same command with these times in it, so the product itself needs no setting for them. That
server also shows the test what it holds in its memory (Window). The teams and the people are made up.
"""
from __future__ import annotations

import asyncio
import contextvars
import dataclasses
import json
import os
import re
import secrets
import signal
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import time
from contextlib import closing
from pathlib import Path
from urllib.parse import quote

from starlette.responses import JSONResponse

from app import __main__ as command
from app import accounts, links
from app.db import migrate, new_id
from app.jointypes import JoinSettings
from app.seats import OPEN
from tests.helpers import seed_link, seed_open_match

BACKEND = Path(__file__).parent.parent
DATABASE = "volleystat.sqlite3"
WINDOW_PATH = "/-/window"


# --- the server ---------------------------------------------------------------------------------------------

class Server:
    """A running server process. Leaving the `with` block kills it when it still runs."""

    def __init__(self, process: subprocess.Popen, port: int, storage: Path, folder: tempfile.TemporaryDirectory):
        self.process, self.port, self.storage, self._folder = process, port, storage, folder

    @property
    def key(self) -> Path:
        return Path(self._folder.name) / "link.key"

    def said(self) -> str:
        """Everything the server wrote to its output."""
        return (Path(self._folder.name) / "said.txt").read_text()

    def freeze(self) -> None:
        """The process stands still, as on a computer that sleeps. The system goes on taking connections for it."""
        self.process.send_signal(signal.SIGSTOP)

    def wake(self) -> None:
        self.process.send_signal(signal.SIGCONT)

    def kill(self) -> None:
        """The process dies in the middle of whatever it does."""
        self.process.kill()
        self.process.wait()

    def stop(self) -> None:
        """Ask the server to end, as Ctrl+C does. The caller waits for the process."""
        self.process.send_signal(signal.SIGINT)

    def __enter__(self) -> Server:
        return self

    def __exit__(self, *_error) -> None:
        if self.process.poll() is None:
            # Also ends a process that stands still.
            self.kill()
        self._folder.cleanup()


def start(storage: Path, *, join: JoinSettings | None = None, port: int = 0) -> Server:
    """Start a server on the storage folder and return it once it listens. Port 0 lets the system pick a free one.

    Its link key lies in a temporary folder of this server alone, never in the configuration of whoever runs the tests.
    """
    folder = tempfile.TemporaryDirectory(prefix="volleystat-server-")
    program = ["-m", "app"] if join is None else ["-m", "tests.join_server", json.dumps(dataclasses.asdict(join))]
    environment = {**os.environ, "VOLLEYSTAT_STORAGE": str(storage), "VOLLEYSTAT_DISK_FLOOR_GIB": "0",
                   links.KEY_VARIABLE: str(Path(folder.name) / "link.key")}
    with open(Path(folder.name) / "said.txt", "wb") as output:
        process = subprocess.Popen([sys.executable, *program, "--port", str(port), "--analyzer", "none"], cwd=BACKEND,
                                   env=environment, stdout=output, stderr=subprocess.STDOUT)
    server = Server(process, port, storage, folder)
    try:
        until = time.monotonic() + 30
        while (listening := re.search(r"running on http://127\.0\.0\.1:(\d+)", server.said())) is None:
            assert process.poll() is None and time.monotonic() < until, f"the server did not start: {server.said()}"
            time.sleep(0.01)
    except BaseException:
        server.__exit__()
        raise
    server.port = int(listening[1])
    return server


class Window:
    """Shows a test what the server holds in memory, and counts how often a poll of an attempt opened the database.

    It stands outside of everything else, so a look through it is no request to the queue.
    """

    polling = contextvars.ContextVar("polling", default=False)

    def __init__(self, app, queue):
        self.app, self.queue, self.reads_by_polls = app, queue, 0
        opened = sqlite3.connect

        def connect(*arguments, **options):
            self.reads_by_polls += self.polling.get()
            return opened(*arguments, **options)

        sqlite3.connect = connect

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["path"] == WINDOW_PATH:
            published = {pool_id: list(snapshot.waiting) for pool_id, snapshot in list(self.queue._snapshots.items())}
            await JSONResponse({"readsByPolls": self.reads_by_polls, "waitingPolls": len(self.queue._polls),
                                "published": published})(scope, receive, send)
            return
        poll = scope["type"] == "http" and scope["method"] == "GET" and scope["path"].startswith("/v1/join-attempts/")
        # The threads that work for the request see the mark too.
        mark = self.polling.set(poll)
        try:
            await self.app(scope, receive, send)
        finally:
            self.polling.reset(mark)


def main() -> None:
    """`python -m app` with the join settings of the first argument, and with the window."""
    settings, create_app = JoinSettings(**json.loads(sys.argv.pop(1))), command.create_app

    def create(**options):
        app = create_app(**{**options, "join": settings})
        app.add_middleware(Window, queue=app.state.queue)
        return app

    command.create_app = create
    command.main()


# --- what is on the disk --------------------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class Person:
    id: str
    username: str
    token: str


@dataclasses.dataclass(frozen=True)
class Club:
    """A pool with a live link, the people who have a seat in it (the captain or the organiser first), and people with
    an account and a session who may claim one."""
    pool_id: str
    team_id: str | None
    link: str
    holders: tuple[Person, ...]
    people: tuple[Person, ...]


def _seed_people(db, count: int) -> tuple[Person, ...]:
    """Accounts with a session each. One transaction for all of them, and nobody pays for the hash of a password."""
    now = accounts.now()
    people = []
    for _ in range(count):
        person = Person(new_id(), f"test.{secrets.token_hex(6)}", secrets.token_urlsafe(32))
        db.execute("INSERT INTO users(id, username, display_name, password_hash, created_at, password_changed_at, signup_via)"
                   " VALUES(?,?,'Test Oyuncu',?,?,?,'INVITE')",
                   (person.id, person.username, accounts.dummy_hash(), accounts.iso(now), accounts.iso(now)))
        _seed_session(db, person.id, person.token)
        people.append(person)
    return tuple(people)


def _seed_session(db, user_id: str, token: str) -> None:
    now = accounts.now()
    db.execute("INSERT INTO sessions(token_hash, user_id, created_at, last_used_at, expires_at) VALUES(?,?,?,?,?)",
               (accounts.digest(token), user_id, accounts.iso(now), accounts.iso(now), accounts.iso(now + accounts.SESSION_MAX)))


def second_phone(storage: Path, person: Person) -> str:
    """The token of another session of the same account."""
    token = secrets.token_urlsafe(32)
    with closing(sqlite3.connect(storage / DATABASE)) as db, db:
        _seed_session(db, person.id, token)
    return token


def seed_team(storage: Path, people: int, *, starters: int = 6, substitutes: int = 0, substitute_seats: int = 0) -> Club:
    """A team in which so many starters and substitutes have a seat already, the captain among the starters, and
    `people` accounts outside of it. A team always has six starter seats, so fewer `starters` leave some of them free."""
    storage.mkdir(exist_ok=True)
    migrate(storage / DATABASE)
    team_id, pool_id, moment = new_id(), new_id(), accounts.iso(accounts.now())
    with closing(sqlite3.connect(storage / DATABASE)) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        everybody = _seed_people(db, starters + substitutes + people)
        db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,'Kuzey Spor',?,?)", (team_id, team_id[:8], moment))
        db.execute("INSERT INTO seat_pools(id, kind, team_id, starter_seats, substitute_seats, created_at)"
                   " VALUES(?,'TEAM',?,6,?,?)", (pool_id, team_id, substitute_seats, moment))
        holders = everybody[:starters + substitutes]
        db.executemany("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,?,?,?,?)", [
            (team_id, person.id, "MEMBER" if number else "CAPTAIN", "STARTER" if number < starters else "SUBSTITUTE", moment)
            for number, person in enumerate(holders)])
    link = seed_link(storage, pool_id, created_by=holders[0].id)
    return Club(pool_id, team_id, link["token"], holders, everybody[len(holders):])


def seed_match(storage: Path, people: int, *, starters: int, substitutes: int) -> Club:
    """An open match of so many seats, whose organiser plays on a starter seat, and `people` accounts beside it."""
    storage.mkdir(exist_ok=True)
    match = seed_open_match(storage, f"test.{secrets.token_hex(6)}", starters, substitutes)
    with closing(sqlite3.connect(storage / DATABASE)) as db, db:
        everybody = _seed_people(db, people)
    return Club(match["pool_id"], None, seed_link(storage, match["pool_id"])["token"], (), everybody)


def stored(storage: Path, pool_id: str) -> list[dict]:
    """The attempts of the pool in the order of its queue, as another program reads them beside the server."""
    with closing(sqlite3.connect(storage / DATABASE, timeout=30)) as db:
        db.row_factory = sqlite3.Row
        return [dict(row) for row in db.execute("SELECT * FROM join_attempts WHERE pool_id=? ORDER BY queue_no", (pool_id,))]


def seat_counts(storage: Path, pool_id: str) -> dict[str, dict[str, int]]:
    """By seat type: the seats of the pool, who has one, and who decides on one or has the offer of one."""
    with closing(sqlite3.connect(storage / DATABASE, timeout=30)) as db:
        db.execute("BEGIN")
        starters, substitutes = db.execute("SELECT starter_seats, substitute_seats FROM seat_pools WHERE id=?",
                                           (pool_id,)).fetchone()
        holders = dict(db.execute("SELECT seat, COUNT(*) FROM pool_holders WHERE pool_id=? GROUP BY seat", (pool_id,)))
        deciding = dict(db.execute("SELECT seat, COUNT(*) FROM join_attempts WHERE pool_id=? AND state IN"
                                   " ('OFFERED', 'HOLDING') GROUP BY seat", (pool_id,)))
    return {seat: {"seats": seats, "holders": holders.get(seat, 0), "deciding": deciding.get(seat, 0)}
            for seat, seats in (("STARTER", starters), ("SUBSTITUTE", substitutes))}


def link_end(storage: Path, pool_id: str) -> str | None:
    """Why the newest link of the pool closed, None while it is live."""
    with closing(sqlite3.connect(storage / DATABASE, timeout=30)) as db:
        return db.execute("SELECT closed_reason FROM share_links WHERE pool_id=? ORDER BY rowid DESC LIMIT 1",
                          (pool_id,)).fetchone()[0]


# Another program with the write lock of the database: it says when it has the lock and keeps it for so many seconds.
FOREIGN_WRITER = """
import sqlite3, sys, time
db = sqlite3.connect(sys.argv[1], isolation_level=None, timeout=10)
db.execute("BEGIN IMMEDIATE")
print("locked", flush=True)
time.sleep(float(sys.argv[2]))
db.execute("ROLLBACK")
"""


async def lock_from_outside(storage: Path, seconds: float) -> asyncio.Future:
    """Another program holds the database for so many seconds, as an operator command does. Returns once it has the lock.
    The future is done when the program ended, and its result is the moment at which it had the lock."""
    program = await asyncio.create_subprocess_exec(sys.executable, "-c", FOREIGN_WRITER, str(storage / DATABASE),
                                                   str(seconds), stdout=asyncio.subprocess.PIPE)
    assert await program.stdout.readline() == b"locked\n"
    locked_at = time.time()

    async def ended() -> float:
        assert await program.wait() == 0
        return locked_at

    return asyncio.ensure_future(ended())


def fsync_median(folder: Path) -> float:
    """How long this disk takes to store a small write for good, in seconds: the median of 50 writes."""
    times = []
    with open(folder / "fsync-probe", "wb") as probe:
        for _ in range(50):
            probe.write(b"x" * 4096)
            probe.flush()
            began = time.perf_counter()
            os.fsync(probe.fileno())
            times.append(time.perf_counter() - began)
    return statistics.median(times)


# --- the phones -----------------------------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class Answer:
    status: int
    headers: dict[str, str]
    body: dict | None
    # When the request left and when the whole answer was here, on the wall clock. The server reads the same clock,
    # because it runs on the same computer.
    sent_at: float
    at: float

    @property
    def state(self) -> str:
        assert self.status in (200, 201), self
        return self.body["state"]

    @property
    def error(self) -> str:
        assert self.status >= 400, self
        return self.body["error"]["code"]

    @property
    def details(self) -> dict:
        assert self.status >= 400, self
        return self.body["error"]["details"]


class Wire:
    """One connection of a phone. It stays open between two requests."""

    # The server closes a connection on which nothing happened for five seconds. A request that crosses that end on the
    # way would be lost, so a phone does not use a connection that rested for nearly as long.
    RESTED = 4.0

    def __init__(self, port: int):
        self.port, self._reader, self._writer, self._used_at = port, None, None, 0.0
        self.sent_at = 0.0

    async def open(self) -> None:
        if (self._writer is None or self._writer.is_closing() or self._reader.at_eof()
                or time.monotonic() - self._used_at > self.RESTED):
            self.close()
            self._reader, self._writer = await asyncio.open_connection("127.0.0.1", self.port)
            self._used_at = time.monotonic()

    def send(self, data: bytes) -> None:
        """Hand the bytes to the system at once. The wire has to be open."""
        self.sent_at = time.time()
        self._writer.write(data)

    async def answer(self) -> Answer:
        head = (await self._reader.readuntil(b"\r\n\r\n")).decode().split("\r\n")
        headers = {name.lower(): value.strip() for name, _colon, value in (line.partition(":") for line in head[1:] if line)}
        body = await self._reader.readexactly(int(headers.get("content-length", 0)))
        at, self._used_at = time.time(), time.monotonic()
        if headers.get("connection") == "close":
            self.close()
        return Answer(int(head[0].split(" ")[1]), headers, json.loads(body) if body else None, self.sent_at, at)

    def close(self) -> None:
        if self._writer is not None:
            self._writer.close()
            self._writer = None


def message(method: str, path: str, token: str | None, body: dict | None = None) -> tuple[bytes, bytes]:
    """The headers and the body of a request, as they go over the wire."""
    content = b"" if body is None else json.dumps(body).encode()
    lines = [f"{method} {path} HTTP/1.1", "Host: 127.0.0.1", f"Content-Length: {len(content)}"]
    if token is not None:
        lines.append(f"Authorization: Bearer {token}")
    if body is not None:
        lines.append("Content-Type: application/json")
    return ("\r\n".join(lines) + "\r\n\r\n").encode(), content


class Phone:
    """One session of one person, on an event loop of the test.

    It has a wire for its polls and another one for everything else, as the app does, because a poll that waits keeps
    its connection busy. follow() polls the attempt until it is over, each time with the view it shows.
    """

    # What a poll may take beyond its own wait before the phone gives the connection up.
    PATIENCE = 3.0

    def __init__(self, port: int, token: str | None, wait: int = 15):
        self.token, self.wait = token, wait
        self.asks, self.polls = Wire(port), Wire(port)
        self.id = self.shown = None
        # Every answer of a poll, and how often a poll got none.
        self.answers: list[Answer] = []
        self.unanswered = 0
        self._following: asyncio.Task | None = None
        self._news = asyncio.Event()

    async def ask(self, method: str, path: str, body: dict | None = None) -> Answer:
        await self.asks.open()
        self.asks.send(b"".join(message(method, path, self.token, body)))
        return await self.asks.answer()

    # the attempt

    @property
    def url(self) -> str:
        return f"/v1/join-attempts/{self.id}"

    async def claim(self, link: str) -> Answer:
        return self._show(await self.ask("POST", "/v1/join-attempts", {"link": {"token": link}}))

    def claim_bytes(self, link: str) -> bytes:
        """The whole claim, for a test that sends many at the same moment over wires that are open."""
        return b"".join(message("POST", "/v1/join-attempts", self.token, {"link": {"token": link}}))

    async def claimed(self) -> Answer:
        """The answer to claim_bytes(). The phone polls from here on."""
        answer = self._show(await self.asks.answer())
        if answer.status == 201:
            self.follow()
        return answer

    async def acknowledge(self) -> Answer:
        return self._show(await self.ask("POST", f"{self.url}/ack", {}))

    async def decide(self, decision: str) -> Answer:
        return self._show(await self.ask("POST", f"{self.url}/decision", {"decision": decision}))

    async def leave(self) -> Answer:
        return await self.ask("DELETE", self.url)

    async def poll(self, wait: int | None = None) -> Answer:
        """One poll with the view that the phone shows."""
        await self.polls.open()
        path = f"{self.url}?view={quote(self.shown['view'])}&wait={self.wait if wait is None else wait}"
        self.polls.send(b"".join(message("GET", path, self.token)))
        answer = await self.polls.answer()
        self.answers.append(answer)
        return self._show(answer)

    def _show(self, answer: Answer) -> Answer:
        if answer.status in (200, 201):
            self.id, self.shown = answer.body["id"], answer.body
            self._news.set()
        return answer

    # polling

    def follow(self) -> None:
        self._following = asyncio.ensure_future(self._follow())
        # Whoever waits for a state also learns that no further answer comes.
        self._following.add_done_callback(lambda _task: self._news.set())

    async def _follow(self) -> None:
        pause = 0.5
        while self.shown["state"] in OPEN:
            try:
                async with asyncio.timeout(self.wait + self.PATIENCE):
                    answer = await self.poll()
            except (OSError, EOFError, TimeoutError):
                # The server or the way to it is gone. The phone tries again after half a second, then every second.
                self.unanswered += 1
                self.polls.close()
                await asyncio.sleep(pause)
                pause = 1.0
                continue
            pause = 0.5
            assert answer.status == 200, answer
            if "retry-after" in answer.headers:
                await asyncio.sleep(int(answer.headers["retry-after"]))

    async def until(self, *states: str, within: float = 15.0) -> Answer:
        """The first answer of a poll that shows one of these states."""
        async with asyncio.timeout(within):
            while True:
                self._news.clear()
                for answer in self.answers:
                    if answer.state in states:
                        return answer
                if self._following.done():
                    self._following.result()
                    raise AssertionError(f"the attempt ended as {self.shown['state']}, not as {states}")
                await self._news.wait()

    async def close(self) -> None:
        if self._following is not None:
            self._following.cancel()
            await asyncio.wait([self._following])
        self.asks.close()
        self.polls.close()


async def joiners(server: Server, club: Club, count: int, wait: int = 15) -> list[Phone]:
    """The first people of the club claim one after the other, and their phones poll from then on."""
    phones = [Phone(server.port, person.token, wait) for person in club.people[:count]]
    for phone in phones:
        assert (await phone.claim(club.link)).status == 201
        phone.follow()
    return phones


async def everybody_goes(phones: list[Phone]) -> None:
    await asyncio.gather(*(phone.close() for phone in phones))


async def sleep_until(moment: float) -> None:
    """Sleep until the wall clock shows `moment`, never less."""
    while (left := moment - time.time()) > 0:
        await asyncio.sleep(left)


async def window(server: Server) -> dict:
    """What a server with join settings of its own holds in memory."""
    wire = Wire(server.port)
    await wire.open()
    wire.send(b"".join(message("GET", WINDOW_PATH, None)))
    answer = await wire.answer()
    wire.close()
    assert answer.status == 200, answer
    return answer.body


if __name__ == "__main__":
    main()
