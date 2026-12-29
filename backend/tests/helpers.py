"""Shared pieces of the analysis, review and report tests.

The analyzers here are scripted stand-ins: they return what a test hands them. No video content
is analysed and no result of theirs describes a real match.
"""
import secrets
import sqlite3
import tempfile
import threading
import time
from contextlib import closing, contextmanager
from functools import cache
from pathlib import Path

from fastapi.testclient import TestClient

from app import accounts, links
from app.analyzers.base import BASELINE, AnalyzerInfo, RallyProposal
from app.db import migrate, new_id
from app.main import create_app
from tests.test_media import store

# The account every test client signs in with, and the account of the tests that look at it from outside.
OWNER, STRANGER = "test.sahip", "test.yabanci"
# A per-request header that replaces the client's own: bearer_token() reads an empty header as no session.
NO_SESSION = {"Authorization": ""}
_TOKENS: dict[tuple[Path, str], str] = {}


def session_for(storage, username=OWNER, signup_via="SIGNUP_CODE", display_name=None, password=None) -> str:
    """The token of one account and one session per storage folder and username.

    Written straight into SQLite, so no test pays for scrypt. A server restarted on the same storage
    gets the same token, because the session lives in the database. A cached token whose session row
    is gone (a test dropped the accounts tables, or deleted the account) is replaced by a new one.
    The account opens with an operator code unless the test names another way, so it has 8 GiB of
    personal video and no limit on unfinished uploads (backend/app/quotas.py).
    """
    storage = Path(storage).resolve()
    db_path = storage / "volleystat.sqlite3"
    migrate(db_path)
    key = (storage, username)
    with closing(sqlite3.connect(db_path)) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        token = _TOKENS.get(key)
        if token is not None and db.execute("SELECT 1 FROM sessions WHERE token_hash=?", (accounts.digest(token),)).fetchone():
            return token
        moment = accounts.iso(accounts.now())
        user = db.execute("SELECT id FROM users WHERE username=?", (username,)).fetchone()
        if user is None:
            user_id = new_id()
            # A digest no password matches, unless the test names the password.
            digest = accounts.hash_password(password) if password is not None else accounts.dummy_hash()
            db.execute("INSERT INTO users(id, username, display_name, password_hash, created_at, password_changed_at,"
                       " signup_via) VALUES(?,?,?,?,?,?,?)",
                       (user_id, username, display_name or f"Test {username}", digest, moment, moment, signup_via))
        else:
            user_id = user[0]
        token = secrets.token_urlsafe(32)
        db.execute("INSERT INTO sessions(token_hash, user_id, created_at, last_used_at, expires_at) VALUES(?,?,?,?,?)",
                   (accounts.digest(token), user_id, moment, moment,
                    accounts.iso(accounts.now() + accounts.SESSION_MAX)))
    _TOKENS[key] = token
    return token


def forget_sessions(storage) -> None:
    """Drop the cached tokens of a storage folder whose accounts tables a rebuild test dropped."""
    storage = Path(storage).resolve()
    for key in [key for key in _TOKENS if key[0] == storage]:
        del _TOKENS[key]


def user_id_of(storage, username=OWNER) -> str:
    with closing(sqlite3.connect(Path(storage) / "volleystat.sqlite3")) as db:
        return db.execute("SELECT id FROM users WHERE username=?", (username,)).fetchone()[0]


def bearer(token) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def sign_in(client, storage, username=OWNER):
    """Make every request of `client` carry the session of `username` on `storage`."""
    client.headers["Authorization"] = f"Bearer {session_for(storage, username)}"
    return client


class As:
    """Sends the requests of a client with other headers: another account's session, or none."""

    def __init__(self, client, headers):
        self.client = client
        self.headers = dict(headers)

    def request(self, method, url, **options):
        headers = {**self.headers, **(options.pop("headers", None) or {})}
        return self.client.request(method, url, headers=headers, **options)

    def get(self, url, **options):
        return self.request("GET", url, **options)

    def post(self, url, **options):
        return self.request("POST", url, **options)

    def put(self, url, **options):
        return self.request("PUT", url, **options)

    def delete(self, url, **options):
        return self.request("DELETE", url, **options)


def as_account(client, storage, username, signup_via="SIGNUP_CODE"):
    """The client acting as another account on the same storage."""
    return As(client, bearer(session_for(storage, username, signup_via)))


# --- teams (members are seeded straight into SQLite, without a join) ---

def create_team(client, name="Kuzey Spor", team_id=None, **body) -> dict:
    """Create a team through the route under a new client id and return the Team of the 201."""
    response = client.put(f"/v1/teams/{team_id or new_id()}", json={"name": name, **body})
    assert response.status_code == 201, response.text
    return response.json()


def seed_member(storage, team_id, username, seat="STARTER", role="MEMBER", jersey=None, joined_at=None) -> str:
    """Make `username` a member of the team without a join, and return the account's id.

    The account and a session of it are made by session_for, so as_account() acts as it afterwards.
    `joined_at` defaults to the moment of the call.
    """
    session_for(storage, username)
    user_id = user_id_of(storage, username)
    with closing(sqlite3.connect(Path(storage) / "volleystat.sqlite3")) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("INSERT INTO memberships(team_id, user_id, role, seat, jersey, joined_at) VALUES(?,?,?,?,?,?)",
                   (team_id, user_id, role, seat, jersey, joined_at or accounts.iso(accounts.now())))
    return user_id


def delete_team_rows(storage, team_id) -> None:
    """Delete a team straight from SQLite. Foreign keys are on, so its pool and memberships go by cascade
    (execute() below opens its connection without them and would leave the memberships behind)."""
    with closing(sqlite3.connect(Path(storage) / "volleystat.sqlite3")) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("DELETE FROM teams WHERE id=?", (team_id,))


# --- links, open matches and joining ---

def invite_of(client, team_id) -> dict:
    """Make a new invite of the team as its captain and return the Invite of the 201 with its token and code."""
    response = client.post(f"/v1/teams/{team_id}/invite", json={})
    assert response.status_code == 201, response.text
    return response.json()


def claim(client, token):
    """Claim a seat through the link with this token, and return the response."""
    return client.post("/v1/join-attempts", json={"link": {"token": token}})


def seed_open_match(storage, organiser, starters=12, substitutes=2, played_on="2026-11-22",
                    venue="Moda Spor Salonu") -> dict:
    """Make an open match of `starters` + `substitutes` seats without a route, organised by the account
    `organiser`, who plays on a starter seat of side A. Returns {match_id, pool_id, organiser_id}."""
    session_for(storage, organiser)
    organiser_id, match_id, pool_id = user_id_of(storage, organiser), new_id(), new_id()
    moment = accounts.iso(accounts.now())
    with closing(sqlite3.connect(Path(storage) / "volleystat.sqlite3")) as db, db:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("INSERT INTO matches(id, home_team, away_team, played_on, venue, status)"
                   " VALUES(?,'A Tarafı','B Tarafı',?,?,'OPEN_MATCH')", (match_id, played_on, venue))
        db.execute("INSERT INTO open_matches(match_id, organiser_user_id, created_at) VALUES(?,?,?)",
                   (match_id, organiser_id, moment))
        db.execute("INSERT INTO seat_pools(id, kind, match_id, starter_seats, substitute_seats, created_at)"
                   " VALUES(?,'OPEN_MATCH',?,?,?,?)", (pool_id, match_id, starters, substitutes, moment))
        db.execute("INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                   " VALUES(?,?,'STARTER','A',?)", (match_id, organiser_id, moment))
    return {"match_id": match_id, "pool_id": pool_id, "organiser_id": organiser_id}


def seed_link(storage, pool_id, created_by=None, now=None, expires_at=None, signups=0, closed=None, closed_at=None,
              key=None) -> dict:
    """Make a join link of the pool without a route and return {token, code, token_hash}.

    It opens at `now` for the days of an invite unless `expires_at` says otherwise. `closed` names a reason and
    makes it a tombstone of `closed_at` (`now` by default). `created_by` is an account's id. `key` is the link key
    of the server under test, for a server that runs with another key file than the tests do.
    """
    storage = Path(storage)
    now = accounts.now().timestamp() if now is None else now
    key = key or links.LinkKey(links.key_path(), storage)
    with closing(sqlite3.connect(storage / "volleystat.sqlite3")) as db, db:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        pool = db.execute("SELECT * FROM seat_pools WHERE id=?", (pool_id,)).fetchone()
        token, code = links.create(
            db, key, kind="TEAM_INVITE" if pool["kind"] == "TEAM" else "OPEN_MATCH", pool_id=pool_id,
            team_id=pool["team_id"], match_id=pool["match_id"], created_by=created_by, now=now,
            expires_at=now + links.INVITE_DAYS * 24 * 3600 if expires_at is None else expires_at)
        token_hash = accounts.digest(token)
        db.execute("UPDATE share_links SET signups=? WHERE token_hash=?", (signups, token_hash))
        if closed is not None:
            links.close(db, links.look_up(db, key, token, None), closed, now if closed_at is None else closed_at)
    return {"token": token, "code": code, "token_hash": token_hash}


def join_rows(storage, pool_id) -> list[dict]:
    """The attempts of the pool in the order of its queue."""
    return rows(Path(storage), "SELECT * FROM join_attempts WHERE pool_id=? ORDER BY queue_no", pool_id)


# What server 0.11 added, children first.
JOIN_TABLES = ("join_attempts", "link_signups", "share_links", "open_match_players", "open_matches")


def drop_join_tables(db) -> None:
    """Take away what server 0.11 added, to rebuild the storage of an earlier server. The view goes first: while
    it names a table that is gone, SQLite refuses to drop a column of any table."""
    db.execute("DROP VIEW pool_holders")
    for table in JOIN_TABLES:
        db.execute(f"DROP TABLE {table}")


# Four rally spans inside the one-second synthetic clip.
SPANS = ((100, 250), (300, 450), (500, 650), (700, 850))


def proposals(spans=SPANS):
    return [RallyProposal(start_ms=start, end_ms=end, uncertainty_reasons=("NO_WINNER_MODEL",)) for start, end in spans]


class ScriptedAnalyzer:
    def __init__(self, result=None, error=None, reports=(), info=AnalyzerInfo("scripted", "t1", BASELINE)):
        self.info = info
        self.result = proposals() if result is None else result
        self.error = error
        self.reports = reports
        self.calls = 0

    def analyze(self, video_path, media, report):
        self.calls += 1
        for call in self.reports:
            report(*call)
        if self.error is not None:
            raise self.error
        return self.result


class BlockingAnalyzer:
    """Holds its job in PROCESSING until the test lets go, so cancel, delete and shutdown can be tried mid-run."""

    info = AnalyzerInfo("scripted", "t1", BASELINE)

    def __init__(self, reports=(("DETECTING_RALLIES", None, None, None),), polls=True):
        self.reports = reports
        self.polls = polls
        self.started = threading.Event()
        self.release = threading.Event()
        self.interrupted = threading.Event()

    def analyze(self, video_path, media, report):
        try:
            for call in self.reports:
                report(*call)
            self.started.set()
            if self.polls:
                # A real analyzer reports once per frame; that call is where the worker can stop it.
                while not self.release.wait(0.005):
                    report(*self.reports[-1])
            else:
                assert self.release.wait(10), "the test never released the analyzer"
        except Exception:
            self.interrupted.set()
            raise
        return proposals()


@cache
def _first_start() -> bytes:
    """The database file that the server's own migration makes in an empty folder. Every first start makes the same
    one: it holds no row, no time and no random value."""
    with tempfile.TemporaryDirectory() as folder:
        made = Path(folder) / "volleystat.sqlite3"
        migrate(made)
        return made.read_bytes()


def ready(storage):
    """The same storage folder, with the database of a first start if the folder is there and has none yet.

    Hundreds of tests start an app of their own, and each made the same tables and indexes again. create_app()
    still runs its migration on the file, as on any later start. The first start itself has its own tests:
    test_migration_accounts.py, test_main_start.py and every test that starts the server as a process.
    """
    file = Path(storage) / "volleystat.sqlite3"
    if file.parent.is_dir() and not file.exists():
        file.write_bytes(_first_start())
    return storage


@contextmanager
def serve(storage, analyzer, start_worker=False, user=OWNER, clock=None, join=None, **options):
    """A client over `storage`, signed in as `user`. Without the worker thread, tests step the queue
    with run_pending(client). `clock` (fake_clock) and `join` (JoinSettings) go to the app when a test gives them."""
    given = {name: value for name, value in (("clock", clock), ("join", join)) if value is not None}
    with TestClient(create_app(ready(storage), analyzer=analyzer, start_worker=start_worker, **given),
                    **options) as client:
        sign_in(client, storage, user)
        yield client


def run_pending(client):
    return client.app.state.worker.run_pending()


def wait_for(condition, timeout=10.0, interval=0.005):
    """Poll until `condition()` is truthy and return its value; fail the test after `timeout` seconds."""
    deadline = time.monotonic() + timeout
    while True:
        value = condition()
        if value:
            return value
        if time.monotonic() >= deadline:
            raise AssertionError(f"condition was not met within {timeout} s")
        time.sleep(interval)


def wait_for_state(client, job_id, *states):
    return wait_for(lambda: (job := client.get(f"/v1/analyses/{job_id}").json())["state"] in states and job)


def tiny_clip(make_clip):
    """One second of test pattern at 320x180: enough for the routes, and cheap to encode."""
    return make_clip("tiny.mp4", size="320x180")


def ready_video(client, make_clip):
    video = store(client, tiny_clip(make_clip))
    assert video["status"] == "READY"
    return video


def request_job(client, video_id, **headers):
    response = client.post(f"/v1/videos/{video_id}/analyses", headers=headers)
    assert response.status_code == 202, response.text
    return response.json()


def reviewed_job(client, make_clip):
    """Upload the synthetic clip, run the configured analyzer and return (video, job) in NEEDS_REVIEW."""
    video = ready_video(client, make_clip)
    job_id = request_job(client, video["id"])["id"]
    assert run_pending(client) == 1
    job = client.get(f"/v1/analyses/{job_id}").json()
    assert job["state"] == "NEEDS_REVIEW", job
    return video, job


def cards(client, job_id, scope="ALL"):
    return client.get(f"/v1/analyses/{job_id}/review-cards", params={"scope": scope}).json()["cards"]


def card_of(client, job_id, sequence, question_type="RALLY_WINNER"):
    matches = [card for card in cards(client, job_id) if (card["rallySequence"], card["questionType"]) == (sequence, question_type)]
    return matches[0] if matches else None


def decide(client, card, selection, **extra):
    response = client.post(f"/v1/review-cards/{card['id']}/decisions",
                           json={"selection": selection, "expectedVersion": card["version"], **extra})
    assert response.status_code == 200, response.text
    return response.json()


def rows(storage, query, *parameters):
    with sqlite3.connect(storage / "volleystat.sqlite3") as db:
        db.row_factory = sqlite3.Row
        return [dict(row) for row in db.execute(query, parameters)]


def database_bytes(storage) -> bytes:
    """Every byte of the database, its write-ahead log included, also while the server works on it.

    The sweep and the worker open and close connections of their own, and SQLite removes the log and its
    index with the last one: a file could go away between its name and its bytes. The connection held here
    is open meanwhile, so theirs is never the last. The database file comes after its log, because closing
    it lets go of the locks this process holds on it.
    """
    with closing(sqlite3.connect(storage / "volleystat.sqlite3")) as held:
        held.execute("SELECT 1 FROM sqlite_master").fetchall()
        return b"".join(path.read_bytes() for path in sorted(storage.glob("volleystat.sqlite3*"), reverse=True))


def execute(storage, statement, *parameters):
    with sqlite3.connect(storage / "volleystat.sqlite3") as db:
        db.execute(statement, parameters)


def one_match(score):
    """The score of a video that holds one match at most, in the shape of the tests written before
    several matches could share a video: status, setsWon, sets and stoppedAtRally."""
    assert len(score["matches"]) <= 1, score["matches"]
    only = score["matches"][0] if score["matches"] else None
    nothing = {"home": None, "away": None} if score["status"] == "UNKNOWN" else {"home": 0, "away": 0}
    return {"status": score["status"], "setsWon": only["setsWon"] if only else nothing,
            "sets": only["sets"] if only else [], "stoppedAtRally": score["stoppedAtRally"]}


def only_sets(rally_list):
    """The sets of a rally list whose video holds one match at most."""
    assert len(rally_list["matches"]) <= 1, rally_list["matches"]
    return rally_list["matches"][0]["sets"] if rally_list["matches"] else []


def without_statistics(parts):
    """The parts of a report score as the rally list gives them: without the statistics of each part."""
    return [{key: value for key, value in part.items() if key not in ("teams", "players", "unattributed")} for part in parts]
