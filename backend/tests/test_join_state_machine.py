"""The join engine of app/seats.py, transition by transition, without a server.

A test states the time, the requests in flight and the heartbeats as values and calls the engine on a database that
migrate() made. The table at the top of app/seats.py names the transitions T1 to T17. All times below are seconds
after START. Every person, team and account is made up by the tests.
"""
import heapq
import random
import sqlite3
from collections import Counter
from contextlib import closing, contextmanager
from datetime import datetime, timezone
from types import SimpleNamespace

import pytest
from fastapi import HTTPException

from app import links, seats
from app.db import connector, migrate, new_id
from app.jointypes import JoinSettings, Moment

START = datetime(2026, 11, 17, 12, 0, 0, tzinfo=timezone.utc).timestamp()
SETTINGS = JoinSettings()
DAY = 24 * 3600
JOINING = "2026-11-17T12:00:00Z"


# --- the bench ------------------------------------------------------------------------------------------

@contextmanager
def refused(status, code, **details):
    """The block is refused with exactly this status, code and details."""
    with pytest.raises(HTTPException) as caught:
        yield
    detail = caught.value.detail
    assert (caught.value.status_code, detail["code"], detail["details"]) == (status, code, details)


class Bench:
    """The engine on a database of its own. Every request is one write transaction at `self.t`.

    A request does what its route does: the claim settles the pool first, every request ends with finish(). People
    are named by their user id, and `pool` is the pool the test made last unless it names another one. `arrivals`
    and `seen` of a request are keyed by person and stand for what the server holds in memory at that moment.
    """

    # The bytes of a database that migrate() just made. Making it once saves a tenth of a second in every test.
    empty = None

    def __init__(self, folder):
        self.path = folder / "volleystat.sqlite3"
        if Bench.empty is None:
            migrate(self.path)
            Bench.empty = self.path.read_bytes()
        else:
            self.path.write_bytes(Bench.empty)
        self.connect = connector(self.path)
        # One reader stays open, so SQLite does not fold the write-ahead log into the file after every request.
        self.reader = sqlite3.connect(self.path, isolation_level=None)
        self.reader.row_factory = sqlite3.Row
        self.key = links.LinkKey(links.key_path(), folder)
        self.t = 0.0
        self.pool = None

    def close(self):
        self.reader.close()

    # what a test sets up

    @contextmanager
    def write(self):
        with self.connect(write=True) as db:
            yield db

    def execute(self, statement, *values):
        with self.write() as db:
            db.execute(statement, values)

    def people(self, *names):
        with self.write() as db:
            db.executemany("INSERT OR IGNORE INTO users(id, username, display_name, password_hash, created_at,"
                           " password_changed_at, signup_via)"
                           " VALUES(:name, :name, :name, 'x', :at, :at, 'OPEN')",
                           [{"name": name, "at": JOINING} for name in names])

    def team(self, starters=1, substitutes=0, substitute_seats=2, link=True, name="Kuzey Spor", people=()):
        """A team whose captain and next `starters` - 1 members hold starter seats, with `substitutes` more on
        substitute seats, and its live link. Returns the pool id."""
        team_id, pool_id = new_id(), new_id()
        captain = f"Kaptan {pool_id[:4]}"
        members = [*(f"As {index} {pool_id[:4]}" for index in range(1, starters)),
                   *(f"Yedek {index} {pool_id[:4]}" for index in range(1, substitutes + 1))]
        self.people(captain, *members, *people)
        with self.write() as db:
            db.execute("INSERT INTO teams(id, name, tag, created_at) VALUES(?,?,?,?)", (team_id, name, pool_id[:8], JOINING))
            db.execute("INSERT INTO seat_pools(id, kind, team_id, starter_seats, substitute_seats, created_at)"
                       " VALUES(?,'TEAM',?,6,?,?)", (pool_id, team_id, substitute_seats, JOINING))
            held = [(captain, "CAPTAIN", "STARTER")] if starters else [(captain, "CAPTAIN", "SUBSTITUTE")]
            held += [(member, "MEMBER", "STARTER" if member.startswith("As") else "SUBSTITUTE") for member in members]
            db.executemany("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,?,?,?,?)",
                           [(team_id, *row, JOINING) for row in held])
        self.pool = pool_id
        if link:
            self.new_link()
        return pool_id

    def open_match(self, starters=1, substitutes=0, substitute_seats=2, link=True, played_on="2026-11-22", people=()):
        """An open match of 12 + `substitute_seats` with `starters` starters, the organiser first, and `substitutes`
        substitutes, whose sides alternate from A. Returns the pool id."""
        match_id, pool_id = new_id(), new_id()
        organiser = f"Deniz {pool_id[:4]}"
        held = [(organiser, "STARTER"), *((f"As {index} {pool_id[:4]}", "STARTER") for index in range(1, starters))][:starters]
        held += [(f"Yedek {index} {pool_id[:4]}", "SUBSTITUTE") for index in range(1, substitutes + 1)]
        self.people(organiser, *(who for who, _seat in held), *people)
        with self.write() as db:
            db.execute("INSERT INTO matches(id, home_team, away_team, played_on, venue, status)"
                       " VALUES(?,'A Tarafı','B Tarafı',?,'Moda Spor Salonu','OPEN_MATCH')", (match_id, played_on))
            db.execute("INSERT INTO open_matches(match_id, organiser_user_id, created_at) VALUES(?,?,?)",
                       (match_id, organiser, JOINING))
            db.execute("INSERT INTO seat_pools(id, kind, match_id, starter_seats, substitute_seats, created_at)"
                       " VALUES(?,'OPEN_MATCH',?,12,?,?)", (pool_id, match_id, substitute_seats, JOINING))
            db.executemany("INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                           " VALUES(?,?,?,?,?)", [(match_id, who, seat, "AB"[place % 2], JOINING)
                                                  for place, (who, seat) in enumerate(held)])
        self.pool = pool_id
        if link:
            self.new_link()
        return pool_id

    def new_link(self, pool=None, days=7, seconds=None):
        """Make the pool's live link, which ends after `days`, or after `seconds` of the test's time."""
        with self.write() as db:
            row = self.row(db, "seat_pools", pool or self.pool)
            links.create(db, self.key, kind=seats.KINDS[row["kind"]].link_kind, pool_id=row["id"],
                         team_id=row["team_id"], match_id=row["match_id"], created_by=None, now=START + self.t,
                         expires_at=START + (self.t + days * DAY if seconds is None else seconds))

    def moment(self, arrivals=None, seen=None, silent=False, pool=None):
        """What the server knows now. `arrivals` and `seen` name a person and mean that person's newest attempt."""
        return Moment(START + self.t, SETTINGS, silent,
                      {self.of(who, pool)["id"]: tuple(START + at for at in times) for who, times in (arrivals or {}).items()},
                      {self.of(who, pool)["id"]: START + at for who, at in (seen or {}).items()})

    # what the live memory and the routes do

    @staticmethod
    def finish(db, pool_id, moment, changed):
        """The end of every write: settle the pool, and move its version when anything changed for anybody."""
        changed = seats.settle(db, pool_id, moment) or changed or pool_id in db.changed_pools
        db.changed_pools.discard(pool_id)
        if changed:
            db.execute("UPDATE seat_pools SET queue_version = queue_version + 1 WHERE id=?", (pool_id,))
        return changed

    def claim(self, who, session="telefon", arrival=None, pool=None, link=None, **around):
        pool_id = pool or self.pool
        moment = self.moment(pool=pool, **around)
        with self.write() as db:
            seats.settle(db, pool_id, moment)
            found = links.newest_of_pool(db, pool_id) if link is None else self.link(link, db)
            outcome = seats.claim(db, self.row(db, "seat_pools", pool_id), found, who, session,
                                  START + (self.t if arrival is None else arrival), moment)
            self.finish(db, pool_id, moment, outcome.changed)
        return outcome

    def request(self, who, judge, pool=None, **around):
        attempt_id, moment = self.of(who, pool)["id"], self.moment(pool=pool, **around)
        with self.write() as db:
            attempt = seats.find_attempt(db, attempt_id)
            outcome = judge(db, attempt, moment)
            self.finish(db, attempt["pool_id"], moment, outcome if isinstance(outcome, bool) else outcome.changed)
        return outcome

    def ack(self, who, arrival=None, **around):
        at = START + (self.t if arrival is None else arrival)
        return self.request(who, lambda db, attempt, moment: seats.acknowledge(db, attempt, at, moment), **around)

    def decide(self, who, decision, session="telefon", arrival=None, **around):
        at = START + (self.t if arrival is None else arrival)
        return self.request(who, lambda db, attempt, moment: seats.decide(db, attempt, decision, session, at, moment),
                            **around)

    def leave(self, who, session="telefon", **around):
        return self.request(who, lambda db, attempt, moment: seats.leave(db, attempt, session, START + self.t, moment),
                            **around)

    def tick(self, pool=None, **around):
        """What the clock does with a pool whose time came. Returns whether anything changed."""
        moment = self.moment(pool=pool, **around)
        with self.write() as db:
            return self.finish(db, pool or self.pool, moment, False)

    def close_link(self, reason, arrival=None, pool=None, **around):
        """The live link ends with `reason` through a request that arrived at `arrival`."""
        moment = self.moment(pool=pool, **around)
        with self.write() as db:
            links.close(db, links.live_of_pool(db, pool or self.pool), reason,
                        START + (self.t if arrival is None else arrival))
            self.finish(db, pool or self.pool, moment, True)

    def seats(self, count, *moves, upper=6, pool=None, **around):
        """The captain sets the substitute count and moves (user id, seat type) pairs."""
        moment = self.moment(pool=pool, **around)
        with self.write() as db:
            changed = seats.change_seats(db, self.row(db, "seat_pools", pool or self.pool), count,
                                         [SimpleNamespace(userId=who, seat=seat) for who, seat in moves], upper, moment)
            self.finish(db, pool or self.pool, moment, changed)
        return changed

    def remove(self, who, pool=None, **around):
        """A holder leaves the team or the open match."""
        moment = self.moment(pool=pool, **around)
        with self.write() as db:
            row = self.row(db, "seat_pools", pool or self.pool)
            gone = (db.execute("DELETE FROM memberships WHERE team_id=? AND user_id=?", (row["team_id"], who)).rowcount
                    + db.execute("DELETE FROM open_match_players WHERE match_id=? AND user_id=?", (row["match_id"], who)).rowcount)
            assert gone == 1, who
            self.finish(db, row["id"], moment, True)

    # what a test looks at

    @staticmethod
    def row(db, table, key):
        return db.execute(f"SELECT * FROM {table} WHERE id=?", (key,)).fetchone()

    def rows(self, query, *values):
        return [dict(row) for row in self.reader.execute(query, values)]

    def link(self, token_hash=None, db=None):
        db = db or self.reader
        if token_hash is None:
            return links.newest_of_pool(db, self.pool)
        return db.execute("SELECT * FROM share_links WHERE token_hash=?", (token_hash,)).fetchone()

    def of(self, who, pool=None):
        """The newest attempt of a person in the pool. Its times are seconds after START in at()."""
        return self.rows("SELECT * FROM join_attempts WHERE pool_id=? AND user_id=? ORDER BY queue_no DESC LIMIT 1",
                         pool or self.pool, who)[0]

    def at(self, who, *columns, pool=None):
        """Times of a person's newest attempt in seconds after START, None where there is none."""
        attempt = self.of(who, pool)
        times = tuple(None if attempt[column] is None else round(attempt[column] - START, 3) for column in columns)
        return times[0] if len(times) == 1 else times

    def state(self, who, pool=None):
        """STATE, or STATE/reason, with the seat type behind it: "HOLDING SUBSTITUTE", "EXPIRED/TIME_UP STARTER"."""
        attempt = self.of(who, pool)
        return attempt["state"] + (f"/{attempt['reason']}" if attempt["reason"] else "") + (
            f" {attempt['seat']}" if attempt["seat"] else "")

    def states(self, *people, pool=None):
        return [self.state(who, pool) for who in people]

    def holders(self, pool=None):
        return tuple(seats.holders_by_type(self.reader, pool or self.pool).values())

    def pool_row(self, pool=None):
        return self.rows("SELECT * FROM seat_pools WHERE id=?", pool or self.pool)[0]

    def version(self, pool=None):
        return self.pool_row(pool)["queue_version"]

    def due(self):
        return seats.due_pools(self.reader, START + self.t)

    def snapshot(self, pool=None, **options):
        return seats.snapshot(self.reader, pool or self.pool, START + self.t, **options)

    def show(self, step, event):
        """Print the state after a step of a walk. A failing test then shows the way to it, and `pytest -s` all."""
        shot = self.snapshot()
        holds = {state: Counter(a.seat for a in shot.attempts.values() if a.state == state) for state in ("HOLDING", "OFFERED")}
        two = lambda counts: f"{counts.get('STARTER', 0)}+{counts.get('SUBSTITUTE', 0)}"
        free = {seat: shot.seats[seat] - shot.holders[seat] - shot.deciding[seat] for seat in seats.SEAT_TYPES}
        print(f"{step:4} t={self.t:<6g} {event}")
        print(f"       seats {two(shot.seats)}  M {two(shot.holders)}  H {two(holds['HOLDING'])}  O {two(holds['OFFERED'])}"
              f"  W {len(shot.waiting)}  free {two(free)}  link {shot.link.state}{'/' + shot.link.reason if shot.link.reason else ''}")
        for attempt in sorted(shot.attempts.values(), key=lambda attempt: attempt.queue_no):
            after = lambda column: f"{column} {round(getattr(attempt, column) - START, 3):g}"
            more = {"WAITING": lambda: f"ahead {shot.waiting.index(attempt.id)}", "OFFERED": lambda: after("offer_deadline"),
                    "HOLDING": lambda: f"{after('expires_at')}  {after('grace_until')}"}.get(
                        attempt.state, lambda: after("closed_at"))()
            if attempt.state != "JOINED":
                label = attempt.state + (f"/{attempt.reason}" if attempt.reason else "") + (f" {attempt.seat}" if attempt.seat else "")
                print(f"       {attempt.user_id:4} no {attempt.queue_no:<3} {label:28} {more}")


@pytest.fixture
def bench(tmp_path):
    with closing(Bench(tmp_path)) as made:
        yield made


def last_seat(bench, *waiting, people=("P7", "P8", "P9", "P10", "P11")):
    """A team of 6 + 2 with one free substitute seat. P7 claims it at 0 and the others wait behind P7."""
    bench.team(starters=6, substitutes=1, people=people)
    bench.t = 0.0
    assert bench.claim("P7").status == 201 and bench.state("P7") == "HOLDING SUBSTITUTE"
    for who in waiting:
        assert bench.claim(who).status == 201 and bench.state(who) == "WAITING"


def offered(bench, *waiting):
    """As last_seat(), and P7 gave the seat back at 0, so the first of `waiting` has the offer until 8."""
    last_seat(bench, *waiting)
    bench.decide("P7", "REJECT")
    assert bench.state(waiting[0]) == "OFFERED SUBSTITUTE" and bench.at(waiting[0], "offer_deadline") == 8.0


# --- claims ---------------------------------------------------------------------------------------------

def test_t1_takes_a_free_seat_and_t2_queues_in_order(bench):
    bench.team(starters=6, substitutes=1, people=("P7", "P8", "P9"))
    before = bench.version()
    outcome = bench.claim("P7", session="0123456789abcdef", arrival=-0.2)
    assert (outcome.status, outcome.changed, outcome.code) == (201, True, None)
    first = bench.of("P7")
    assert outcome.attempt_id == first["id"] and first["link_hash"] == bench.link()["token_hash"]
    assert (first["state"], first["seat"], first["reason"], first["queue_no"]) == ("HOLDING", "SUBSTITUTE", None, 1)
    assert bench.at("P7", "arrived_at", "seen_at", "hold_started_at", "expires_at", "grace_until", "due_at") == (
        -0.2, 0.0, 0.0, 10.0, 12.0, 12.0)
    assert (first["opened_session"], first["other_session"], first["timeout_reported"]) == ("0123456789abcdef", 0, 0)
    assert bench.at("P7", "offered_at", "offer_deadline", "closed_at", "late_accept_at") == (None, None, None, None)

    bench.t = 3.0
    assert bench.claim("P8", arrival=2.9).status == 201
    second = bench.of("P8")
    assert (second["state"], second["seat"], second["queue_no"]) == ("WAITING", None, 2)
    assert bench.at("P8", "arrived_at", "seen_at", "due_at") == (2.9, 3.0, 33.0)
    assert bench.at("P8", "hold_started_at", "expires_at", "grace_until", "offer_deadline") == (None, None, None, None)
    bench.t = 4.0
    bench.claim("P9")
    assert bench.of("P9")["queue_no"] == 3 and bench.pool_row()["queue_seq"] == 3
    assert bench.snapshot().waiting == (second["id"], bench.of("P9")["id"])
    # Each claim changed something for somebody, and the hold in front of the queue kept its times.
    assert bench.version() == before + 3 and bench.at("P7", "expires_at", "due_at") == (10.0, 12.0)


def test_claim_guards_answer_in_their_order(bench):
    """One person meets every refusal at once. The test takes away one reason after the other."""
    elsewhere = [bench.team(name=f"Takım {index}", people=("Ada",)) for index in range(3)]
    for pool in elsewhere:
        assert bench.claim("Ada", pool=pool).status == 201
    here = bench.team(starters=3)
    team_id = bench.pool_row()["team_id"]
    many = [bench.team(name=f"Lig {index}", link=False) for index in range(20)]
    bench.pool = here
    with bench.write() as db:
        db.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) VALUES(?,'Ada','MEMBER','STARTER',?)",
                   (team_id, JOINING))
        for pool in many:
            db.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at)"
                       " SELECT team_id, 'Ada', 'MEMBER', 'STARTER', ? FROM seat_pools WHERE id=?", (JOINING, pool))
        db.execute("INSERT INTO pool_blocks VALUES(?, 'Ada', ?)", (here, JOINING))
    old = bench.link()["token_hash"]
    bench.close_link("RENEWED")
    bench.new_link()
    before = bench.pool_row(), bench.rows("SELECT * FROM join_attempts")

    with refused(410, "LINK_CLOSED", reason="RENEWED", kind="TEAM_INVITE", teamName="Kuzey Spor"):
        bench.claim("Ada", link=old)
    with refused(409, "ALREADY_MEMBER", kind="TEAM_INVITE", teamId=team_id):
        bench.claim("Ada")
    bench.execute("DELETE FROM memberships WHERE team_id=? AND user_id='Ada'", team_id)
    with refused(403, "JOIN_BLOCKED"):
        bench.claim("Ada")
    bench.execute("DELETE FROM pool_blocks")
    with refused(409, "ATTEMPT_LIMIT", limit=3):
        bench.claim("Ada")
    # No refusal wrote anything: no row, no queue number and no version.
    assert (bench.pool_row(), bench.rows("SELECT * FROM join_attempts")) == before

    # An open attempt in this pool comes back before the two limits are asked.
    bench.leave("Ada", pool=elsewhere[0])
    bench.execute("DELETE FROM memberships WHERE user_id='Ada'")
    first = bench.claim("Ada")
    bench.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at) SELECT team_id, 'Ada', 'MEMBER',"
                  " 'STARTER', ? FROM seat_pools WHERE id IN ({})".format(",".join(f"'{pool}'" for pool in many)), JOINING)
    again = bench.claim("Ada")
    assert (first.status, again.status, again.attempt_id) == (201, 200, first.attempt_id)
    # The block comes before the attempt, and with two attempts left the limit of teams answers.
    bench.execute("INSERT INTO pool_blocks VALUES(?, 'Ada', ?)", here, JOINING)
    with refused(403, "JOIN_BLOCKED"):
        bench.claim("Ada")
    bench.execute("DELETE FROM pool_blocks")
    bench.leave("Ada")
    with refused(409, "TEAM_LIMIT_REACHED", scope="MEMBER", limit=20):
        bench.claim("Ada")


def test_t3_and_queue_full_write_no_row(bench):
    # A full pool closes its link in the same transaction, so only a call without that settle() reaches this.
    bench.team(starters=6, substitutes=2, people=("P9",))
    with refused(409, "SEATS_FULL", kind="TEAM_INVITE", teamName="Kuzey Spor"), bench.write() as db:
        seats.claim(db, bench.row(db, "seat_pools", bench.pool), bench.link(db=db), "P9", "telefon", START, bench.moment())
    assert bench.rows("SELECT * FROM join_attempts") == [] and bench.pool_row()["queue_seq"] == 0

    crowd = [f"Bekleyen {index}" for index in range(200)]
    last_seat(bench, people=("P7", "P8", *crowd))
    with bench.write() as db:
        db.executemany("INSERT INTO join_attempts(id, pool_id, user_id, link_hash, state, queue_no, arrived_at, seen_at,"
                       " due_at, opened_session) VALUES(?,?,?,?,'WAITING',?,?,?,?,'x')",
                       [(new_id(), bench.pool, who, bench.of("P7")["link_hash"], number, START, START, START + 30)
                        for number, who in enumerate(crowd, start=2)])
        db.execute("UPDATE seat_pools SET queue_seq=201 WHERE id=?", (bench.pool,))
    with refused(409, "QUEUE_FULL", waiting=200):
        bench.claim("P8")
    assert bench.pool_row()["queue_seq"] == 201 and len(bench.rows("SELECT id FROM join_attempts")) == 201
    # One place in the queue is enough.
    bench.leave(crowd[57])
    assert bench.claim("P8").status == 201 and bench.of("P8")["queue_no"] == 202


def test_a_claim_never_passes_the_queue(bench):
    """A seat came free and nobody offered it yet. The caller settles before a claim, and the claim checks it too."""
    last_seat(bench, "P8")
    with bench.write() as db:
        db.execute("UPDATE seat_pools SET substitute_seats=3 WHERE id=?", (bench.pool,))
        seats.claim(db, bench.row(db, "seat_pools", bench.pool), bench.link(db=db), "P9", "telefon", START, bench.moment())
    assert bench.states("P7", "P8", "P9") == ["HOLDING SUBSTITUTE", "WAITING", "WAITING"]


def test_a_second_claim_returns_the_attempt_and_marks_another_session(bench):
    last_seat(bench, "P8")
    before = bench.version()
    for who, state in (("P7", "HOLDING SUBSTITUTE"), ("P8", "WAITING")):
        attempt = bench.of(who)
        same = bench.claim(who)
        assert (same.status, same.attempt_id, same.changed) == (200, attempt["id"], False)
        assert bench.of(who) == attempt, "the same phone changes nothing"
        other = bench.claim(who, session="tablet")
        assert (other.status, other.attempt_id, other.changed) == (200, attempt["id"], True)
        assert bench.of(who) == {**attempt, "other_session": 1} and bench.state(who) == state
        assert not bench.claim(who, session="tablet").changed
    assert bench.version() == before + 2 and bench.pool_row()["queue_seq"] == 2


def test_a_claim_never_acknowledges_an_offer(bench):
    offered(bench, "P8", "P9")
    bench.t = 2.0
    for session in ("telefon", "tablet"):
        assert bench.claim("P8", session=session).status == 200
        assert bench.state("P8") == "OFFERED SUBSTITUTE"
        assert bench.at("P8", "offered_at", "offer_deadline", "due_at", "expires_at") == (0.0, 8.0, 8.0, None)


# --- offers ---------------------------------------------------------------------------------------------

def test_t5_offers_by_queue_number(bench):
    """Two seats come free at once: they go to the two lowest numbers, whatever the claims' arrival stamps say."""
    bench.team(starters=5, substitutes=2, people=("P6", "P7", "P8", "P9"))
    bench.claim("P6")
    for who, arrival in (("P7", 0.0), ("P8", -0.1), ("P9", -0.2)):
        bench.claim(who, arrival=arrival)
    bench.t = 5.0
    with bench.write() as db:
        db.execute("DELETE FROM memberships WHERE user_id LIKE 'Yedek 1%'")
        moment = bench.moment()
        seats.decide(db, seats.find_attempt(db, bench.of("P6")["id"]), "REJECT", "telefon", moment.now, moment)
        bench.finish(db, bench.pool, moment, True)
    assert bench.states("P6", "P7", "P8", "P9") == ["REJECTED STARTER", "OFFERED STARTER", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.at("P7", "offered_at", "offer_deadline", "due_at") == (5.0, 13.0, 13.0)
    assert bench.snapshot().waiting == (bench.of("P9")["id"],)


@pytest.mark.parametrize("late", [0.0, 0.05, 0.1])
def test_an_ack_before_the_deadline_holds_and_after_it_skips(bench, late):
    offered(bench, "P8", "P9")
    # The request arrived in time and its transaction ran later: the arrival counts, and the hold starts now.
    bench.t = 9.5
    outcome = bench.ack("P8", arrival=7.99)
    assert (outcome.status, outcome.changed) == (200, True) and bench.state("P8") == "HOLDING SUBSTITUTE"
    assert bench.at("P8", "hold_started_at", "expires_at", "grace_until", "due_at") == (9.5, 19.5, 21.5, 21.5)
    assert bench.state("P9") == "WAITING"

    bench.decide("P8", "REJECT")
    assert bench.at("P9", "offer_deadline") == 17.5
    bench.claim("P10")
    count = len(bench.rows("SELECT id FROM join_attempts"))
    bench.t = 17.5 + late
    outcome = bench.ack("P9")
    assert (outcome.status, outcome.code, outcome.changed) == (409, "ATTEMPT_CLOSED", True)
    assert outcome.details == {"state": "SKIPPED", "reason": None, "offerWindowS": 8}
    assert bench.state("P9") == "SKIPPED SUBSTITUTE" and bench.at("P9", "closed_at", "due_at") == (17.5 + late, None)
    # The seat went on in the same transaction, and the late person got no new attempt.
    assert bench.state("P10") == "OFFERED SUBSTITUTE" and bench.at("P10", "offered_at") == 17.5 + late
    assert len(bench.rows("SELECT id FROM join_attempts")) == count


def test_t7_waits_for_an_ack_in_flight_and_not_longer_than_five_seconds(bench):
    offered(bench, "P8", "P9")
    bench.t = 7.99
    assert not bench.tick() and bench.state("P8") == "OFFERED SUBSTITUTE"
    for bench.t in (8.0, 8.1, 12.99):
        assert not bench.tick(arrivals={"P8": (7.9,)}) and bench.state("P8") == "OFFERED SUBSTITUTE"
        # The clock keeps looking, because the attempt stays due.
        assert bench.due() == [bench.pool]
    # An ack of somebody else, or one that arrived with the deadline, protects nothing.
    bench.t = 13.0
    assert bench.tick(arrivals={"P8": (7.9,)})
    assert bench.states("P8", "P9") == ["SKIPPED SUBSTITUTE", "OFFERED SUBSTITUTE"]
    bench.t = 21.0
    assert bench.tick(arrivals={"P9": (21.0,), "P8": (13.1,)}) and bench.state("P9") == "SKIPPED SUBSTITUTE"


# --- decisions ------------------------------------------------------------------------------------------

@pytest.mark.parametrize("arrival, runs_at, joins", [
    (11.99, 11.99, True), (12.0, 12.0, False), (12.01, 12.01, False),
    # One second into the grace, and another program's lock lets the transaction run 2.5 s later.
    (11.0, 13.5, True),
])
def test_an_accept_counts_by_its_arrival(bench, arrival, runs_at, joins):
    last_seat(bench, "P8")
    bench.t = runs_at
    outcome = bench.decide("P7", "ACCEPT", session="0123456789abcdef", arrival=arrival)
    if not joins:
        assert (outcome.status, outcome.code) == (409, "ATTEMPT_CLOSED") and bench.state("P7") == "EXPIRED/NO_DECISION SUBSTITUTE"
        assert bench.holders() == (6, 1)
        return
    assert (outcome.status, outcome.changed, outcome.code) == (200, True, None)
    assert bench.state("P7") == "JOINED SUBSTITUTE" and bench.at("P7", "closed_at", "due_at") == (runs_at, None)
    assert bench.of("P7")["decided_session"] == "0123456789abcdef" and bench.holders() == (6, 2)
    [member] = bench.rows("SELECT * FROM memberships WHERE user_id='P7'")
    assert (member["role"], member["seat"], member["jersey"], member["joins_seen_at"]) == ("MEMBER", "SUBSTITUTE", None, None)
    assert member["joined_at"] == links.iso_time(START + runs_at)


def test_t8b_at_the_member_limit(bench):
    last_seat(bench, "P8")
    here = bench.pool
    for index in range(20):
        bench.team(name=f"Lig {index}", link=False)
        bench.execute("INSERT INTO memberships(team_id, user_id, role, seat, joined_at)"
                      " SELECT team_id, 'P7', 'MEMBER', 'STARTER', ? FROM seat_pools WHERE id=?", JOINING, bench.pool)
    bench.pool, bench.t = here, 4.0
    outcome = bench.decide("P7", "ACCEPT")
    assert (outcome.status, outcome.code, outcome.changed) == (409, "TEAM_LIMIT_REACHED", True)
    assert outcome.details == {"scope": "MEMBER", "limit": 20}
    assert bench.states("P7", "P8") == ["CLOSED/LIMIT SUBSTITUTE", "OFFERED SUBSTITUTE"]
    assert bench.of("P7")["decided_session"] == "telefon" and bench.holders() == (6, 1)
    # A second tap learns how the first one ended.
    assert bench.decide("P7", "ACCEPT").details == {"state": "CLOSED", "reason": "LIMIT", "lateAccept": False,
                                                    "acceptArrivedInTime": False}


def test_t8c_offers_the_seat_in_the_same_transaction(bench):
    last_seat(bench, "P8")
    bench.t = 12.05
    outcome = bench.decide("P7", "ACCEPT")
    assert (outcome.status, outcome.code, outcome.changed) == (409, "ATTEMPT_CLOSED", True)
    assert outcome.details == {"state": "EXPIRED", "reason": "NO_DECISION", "lateAccept": True, "acceptArrivedInTime": False}
    assert bench.at("P7", "closed_at", "late_accept_at") == (12.05, 12.05) and bench.of("P7")["decided_session"] is None
    assert bench.state("P8") == "OFFERED SUBSTITUTE" and bench.at("P8", "offered_at") == 12.05


@pytest.mark.parametrize("sessions", [1, 2])
def test_a_timeout_never_ends_a_hold_early(bench, sessions):
    """The phone reports its zero a little before the server's. One phone alone ends the hold at the full ten
    seconds. With a second phone the other one may still tap, so the grace stays."""
    last_seat(bench, "P8")
    if sessions == 2:
        bench.claim("P7", session="tablet")
    bench.t = 9.7
    outcome = bench.decide("P7", "TIMEOUT")
    assert (outcome.status, outcome.changed) == (200, True)
    assert bench.state("P7") == "HOLDING SUBSTITUTE" and bench.of("P7")["timeout_reported"] == 1
    assert bench.at("P7", "due_at") == (10.0 if sessions == 1 else 12.0)
    assert not bench.decide("P7", "TIMEOUT").changed, "a second report writes nothing"
    bench.t = 9.99
    assert not bench.tick() and bench.state("P7") == "HOLDING SUBSTITUTE"
    bench.t = 10.0
    assert bench.tick() == (sessions == 1)
    if sessions == 1:
        assert bench.states("P7", "P8") == ["EXPIRED/TIME_UP SUBSTITUTE", "OFFERED SUBSTITUTE"]
        return
    # A report between the two deadlines of a person with two phones ends nothing either.
    bench.t = 11.9
    bench.decide("P7", "TIMEOUT", session="tablet")
    assert bench.state("P7") == "HOLDING SUBSTITUTE"
    bench.t = 12.1
    assert bench.decide("P7", "TIMEOUT").status == 200
    assert bench.states("P7", "P8") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]


@pytest.mark.parametrize("runs_at", [10.0, 10.4, 12.3])
def test_a_timeout_after_the_ten_seconds_ends_the_hold_at_once(bench, runs_at):
    last_seat(bench, "P8")
    bench.t = runs_at
    assert bench.decide("P7", "TIMEOUT").status == 200
    assert bench.states("P7", "P8") == ["EXPIRED/TIME_UP SUBSTITUTE", "OFFERED SUBSTITUTE"]


def test_a_timeout_waits_for_an_accept_that_arrived_before_zero(bench):
    last_seat(bench, "P8")
    bench.t = 10.2
    bench.decide("P7", "TIMEOUT", arrivals={"P7": (9.9,)})
    assert bench.state("P7") == "HOLDING SUBSTITUTE"
    assert bench.decide("P7", "ACCEPT", arrival=9.9).status == 200 and bench.state("P7") == "JOINED SUBSTITUTE"


@pytest.mark.parametrize("way", ["REJECT", "DELETE"])
def test_t9_reject_and_delete(bench, way):
    last_seat(bench, "P8", "P9")
    bench.t = 6.0
    if way == "REJECT":
        outcome = bench.decide("P7", "REJECT", session="0123456789abcdef")
        assert (outcome.status, outcome.changed) == (200, True)
    else:
        assert bench.leave("P7", session="0123456789abcdef") is True
    assert bench.states("P7", "P8", "P9") == ["REJECTED SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.of("P7")["decided_session"] == "0123456789abcdef" and bench.at("P7", "closed_at") == 6.0
    assert bench.holders() == (6, 1)


def test_t17_tells_a_late_accept_from_one_in_time(bench):
    def accept(who, arrival):
        outcome = bench.decide(who, "ACCEPT", arrival=arrival)
        assert (outcome.status, outcome.code) == (409, "ATTEMPT_CLOSED")
        return outcome.changed, outcome.details["lateAccept"], outcome.details["acceptArrivedInTime"]

    last_seat(bench, "P8", "P9")
    bench.t = 17.5
    bench.tick()                                     # five seconds after the grace: P7's decision was still on its way
    assert bench.state("P7") == "EXPIRED/NO_DECISION SUBSTITUTE"
    assert accept("P7", 11.99) == (True, False, True)
    assert accept("P7", 12.0) == (False, True, False), "the deadline itself is too late"
    assert bench.at("P7", "late_accept_at") == 11.99, "the first one stays"
    bench.ack("P8")
    bench.t = 27.5
    bench.decide("P8", "TIMEOUT")
    assert bench.state("P8") == "EXPIRED/TIME_UP SUBSTITUTE"
    # Here the ten seconds were the deadline that closed the hold.
    assert accept("P8", 27.49) == (True, False, True) and accept("P8", 27.5) == (False, True, False)
    # The other ends have no deadline that an ACCEPT could have missed.
    assert bench.state("P9") == "OFFERED SUBSTITUTE"
    bench.leave("P9")
    assert accept("P9", 27.5) == (True, False, False) and bench.at("P9", "late_accept_at") == 27.5
    before = bench.version()
    assert accept("P9", 28.0) == (False, False, False) and bench.version() == before


def test_repeats_answer_the_reached_state(bench):
    """A repeat of what already happened answers 200 and writes nothing. Everything else tells the state."""
    last_seat(bench, "P8", "P9")

    def answers(who, **expected):
        attempt, version = bench.of(who), bench.version()
        for request, answer in expected.items():
            outcome = bench.ack(who) if request == "ack" else bench.decide(who, request)
            assert (outcome.status, outcome.code, dict(outcome.details), outcome.changed) == (*answer, False), (who, request)
        assert (bench.of(who), bench.version()) == (attempt, version)

    reached = (200, None, {})
    waiting = {"state": "WAITING"}
    answers("P7", ack=reached)
    answers("P8", ack=(409, "NOT_OFFERED", waiting), ACCEPT=(409, "NOT_DECIDING", waiting),
            REJECT=(409, "NOT_DECIDING", waiting), TIMEOUT=(409, "NOT_DECIDING", waiting))
    bench.decide("P7", "REJECT")
    closed = lambda state, reason=None, **more: (409, "ATTEMPT_CLOSED", {"state": state, "reason": reason, **more})
    answers("P7", REJECT=reached, ack=closed("REJECTED"), TIMEOUT=closed("REJECTED"))
    deciding = {"state": "OFFERED"}
    answers("P8", ACCEPT=(409, "NOT_DECIDING", deciding), REJECT=(409, "NOT_DECIDING", deciding),
            TIMEOUT=(409, "NOT_DECIDING", deciding))
    bench.t = 8.0
    bench.tick()
    answers("P8", ack=closed("SKIPPED", offerWindowS=8), REJECT=closed("SKIPPED", offerWindowS=8),
            TIMEOUT=closed("SKIPPED", offerWindowS=8))
    bench.ack("P9")
    bench.t = 18.0
    bench.decide("P9", "TIMEOUT")
    answers("P9", TIMEOUT=reached, REJECT=closed("EXPIRED", "TIME_UP"), ack=closed("EXPIRED", "TIME_UP"))
    bench.claim("P10")
    bench.decide("P10", "ACCEPT")
    answers("P10", ACCEPT=reached, REJECT=closed("JOINED"), TIMEOUT=closed("JOINED"), ack=closed("JOINED"))
    # DELETE on a closed attempt writes nothing and says so.
    for who in ("P7", "P8", "P9", "P10"):
        attempt = bench.of(who)
        assert bench.leave(who) is False and bench.of(who) == attempt


# --- requests in flight ---------------------------------------------------------------------------------

def test_a_second_request_in_flight_keeps_the_hold_when_the_first_ends(bench):
    last_seat(bench, "P8")
    bench.claim("P7", session="tablet")
    bench.t = 12.4
    # The tablet's report came late and is judged. The phone's tap arrived in time, and its body is still on the way.
    assert bench.decide("P7", "TIMEOUT", session="tablet", arrival=12.2, arrivals={"P7": (11.9,)}).status == 200
    assert not bench.tick(arrivals={"P7": (11.9,)})
    assert bench.states("P7", "P8") == ["HOLDING SUBSTITUTE", "WAITING"]
    bench.t = 12.6
    assert bench.decide("P7", "ACCEPT", arrival=11.9).status == 200
    assert bench.states("P7", "P8") == ["JOINED SUBSTITUTE", "CLOSED/FULL"]


def test_an_entry_after_the_deadline_protects_nothing(bench):
    last_seat(bench, "P8")
    bench.t = 12.0
    assert bench.tick(arrivals={"P7": (12.0,), "P8": (5.0,)})
    assert bench.states("P7", "P8") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]


def test_a_late_accept_or_ack_changes_nothing_while_one_in_time_is_in_flight(bench):
    """A second tap that comes too late must not take away what the first one is about to get."""
    offered(bench, "P8", "P9")
    bench.t = 8.2
    outcome = bench.ack("P8", arrivals={"P8": (7.9,)})
    assert (outcome.status, outcome.changed, bench.state("P8")) == (200, False, "OFFERED SUBSTITUTE")
    assert bench.ack("P8", arrival=7.9).status == 200 and bench.state("P8") == "HOLDING SUBSTITUTE"
    assert bench.at("P8", "expires_at", "grace_until") == (18.2, 20.2)

    bench.t = 20.4
    held = bench.of("P8")
    outcome = bench.decide("P8", "ACCEPT", arrivals={"P8": (20.1,)})
    assert (outcome.status, outcome.changed, outcome.code) == (200, False, None) and bench.of("P8") == held
    # The first request never completes its body: the seat goes on five seconds after the deadline.
    bench.t = 25.1
    assert not bench.tick(arrivals={"P8": (20.1,)})
    bench.t = 25.2
    assert bench.tick(arrivals={"P8": (20.1,)})
    assert bench.states("P8", "P9") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]
    # The decision in time comes after all, and the person learns that it was not too late.
    assert bench.decide("P8", "ACCEPT", arrival=20.1).details["acceptArrivedInTime"] is True
    # While it is in flight, a late tap does not hide the end of the hold: with the 5 s over it closes like any other.
    bench.ack("P9")
    bench.t = 25.2 + 17.0
    assert bench.decide("P9", "ACCEPT", arrivals={"P9": (30.0,)}).details["lateAccept"] is True
    assert bench.state("P9") == "EXPIRED/NO_DECISION SUBSTITUTE"


def test_an_accept_after_the_end_of_the_link_never_joins_through_another_request(bench):
    last_seat(bench, "P8")
    bench.t = 5.0
    bench.close_link("RENEWED", arrivals={"P7": (4.9,)})
    assert bench.states("P7", "P8") == ["HOLDING SUBSTITUTE", "CLOSED/LINK_RENEWED"]
    bench.t = 5.2
    outcome = bench.decide("P7", "ACCEPT", arrival=5.1, arrivals={"P7": (4.9,)})
    assert (outcome.status, outcome.changed) == (200, False)
    assert bench.state("P7") == "HOLDING SUBSTITUTE" and bench.holders() == (6, 1)
    # The person's own word that the seat may go counts whenever it comes.
    assert bench.decide("P7", "REJECT", arrival=5.1, arrivals={"P7": (4.9,)}).status == 200
    assert bench.state("P7") == "REJECTED SUBSTITUTE"


ENDS = [("RENEWED", "LINK_RENEWED"), ("CLOSED", "LINK_CLOSED"), ("CANCELLED", "MATCH_CANCELLED"), ("EXPIRED", "LINK_EXPIRED")]


@pytest.mark.parametrize("state", ["HOLDING", "OFFERED", "WAITING"])
@pytest.mark.parametrize("request_", ["ACCEPT", "REJECT", "TIMEOUT", "ack"])
def test_an_ended_link_answers_the_same_before_and_after_the_tick(tmp_path, state, request_):
    """The clock closes a link up to a moment after its time. Nobody gets another answer in between."""
    answers = []
    for ticked in (False, True):
        folder = tmp_path / str(ticked)
        folder.mkdir()
        with closing(Bench(folder)) as bench:
            bench.team(starters=6, substitutes=1, link=False, people=("P7", "P8", "P9"))
            bench.new_link(seconds=5.0)
            bench.claim("P7")
            bench.claim("P8")
            if state == "OFFERED":
                bench.decide("P7", "REJECT")
                bench.claim("P9")
            who = "P7" if state == "HOLDING" else "P8"
            assert bench.of(who)["state"] == state
            bench.t = 5.1
            if ticked:
                assert bench.tick() and bench.of(who)["state"] == "CLOSED"
            outcome = bench.ack(who) if request_ == "ack" else bench.decide(who, request_)
            answers.append((outcome.status, outcome.code, dict(outcome.details), bench.state(who),
                            bench.at(who, "closed_at", "late_accept_at"), bench.link()["closed_reason"]))
    assert answers[0] == answers[1]
    assert answers[0][:2] == (409, "ATTEMPT_CLOSED") and answers[0][2]["reason"] == "LINK_EXPIRED"


@pytest.mark.parametrize("ended, reason", ENDS)
def test_a_renewed_link_spares_a_decision_that_arrived_before_it(bench, ended, reason):
    bench.team(starters=5, substitutes=1, link=False, people=("P6", "P7", "P8", "P9", "P10"))
    bench.new_link(seconds=5.0 if ended == "EXPIRED" else 1000.0)
    for who in ("P6", "P7", "P8"):
        bench.claim(who)
    bench.decide("P7", "REJECT")
    bench.claim("P9")
    assert bench.states("P6", "P8", "P9") == ["HOLDING STARTER", "OFFERED SUBSTITUTE", "WAITING"]
    # P6 tapped before the end and P8's phone reported the offer before it. Only a decision on a held seat counts.
    around = {"arrivals": {"P6": (4.95,), "P8": (4.95,)}}
    bench.t = 5.05
    if ended == "EXPIRED":
        assert bench.tick(**around)
    else:
        bench.close_link(ended, arrival=5.0, **around)
    assert bench.states("P6", "P8", "P9") == ["HOLDING STARTER", f"CLOSED/{reason} SUBSTITUTE", f"CLOSED/{reason}"]
    assert bench.link()["closed_reason"] == ended and bench.at("P6", "due_at") == 10.0
    bench.t = 5.3
    before = bench.version()
    assert not bench.tick(arrivals={"P6": (4.95,)}) and bench.version() == before
    assert bench.decide("P6", "ACCEPT", arrival=4.95).status == 200
    assert bench.state("P6") == "JOINED STARTER" and bench.holders() == (6, 1)


def test_the_spared_hold_closes_when_no_decision_came(bench):
    last_seat(bench)
    bench.t = 5.0
    bench.close_link("RENEWED", arrivals={"P7": (4.9,)})
    assert bench.state("P7") == "HOLDING SUBSTITUTE" and bench.at("P7", "due_at", "grace_until") == (10.0, 12.0)
    # A recovery sets the clock's next look anew. Setting it back is nothing that anybody could see.
    bench.execute("UPDATE join_attempts SET due_at=grace_until")
    before = bench.version()
    assert not bench.tick(arrivals={"P7": (4.9,)}) and bench.version() == before and bench.at("P7", "due_at") == 10.0
    bench.t = 9.99
    assert bench.due() == [] and not bench.tick(arrivals={"P7": (4.9,)})
    bench.t = 10.0
    assert bench.due() == [bench.pool] and bench.tick(arrivals={"P7": (4.9,)})
    assert bench.state("P7") == "CLOSED/LINK_RENEWED SUBSTITUTE"


def test_an_attempt_whose_own_time_ended_says_so_and_not_that_its_link_ended(bench):
    """Both ends can lie before the same step of the clock. Whoever was too late reads that, and only a person who still
    had time reads that the link ended."""
    bench.team(starters=5, substitutes=1, link=False, people=("P6", "P7", "P8", "P9", "P10"))
    bench.new_link(seconds=5.0)
    for who in ("P6", "P7", "P8", "P9", "P10"):
        bench.claim(who)
    bench.decide("P7", "REJECT")
    people = ("P6", "P8", "P9", "P10")
    assert bench.states(*people) == ["HOLDING STARTER", "OFFERED SUBSTITUTE", "WAITING", "WAITING"]
    bench.t = 40.0
    assert bench.tick(seen={"P10": 39.0})
    assert bench.states(*people) == ["EXPIRED/NO_DECISION STARTER", "SKIPPED SUBSTITUTE", "DROPPED", "CLOSED/LINK_EXPIRED"]


def test_a_link_that_closed_as_full_takes_nobody_out(bench):
    """The end of the queue does that. Whoever holds a seat at that moment keeps it."""
    last_seat(bench, "P8")
    with bench.write() as db:
        links.close(db, bench.link(db=db), "FULL", START)
    bench.t = 1.0
    assert not bench.tick() and bench.states("P7", "P8") == ["HOLDING SUBSTITUTE", "WAITING"]
    assert bench.decide("P7", "ACCEPT").status == 200 and bench.states("P7", "P8") == ["JOINED SUBSTITUTE", "CLOSED/FULL"]


def test_an_attempt_without_its_link_row_ends_as_closed(bench):
    last_seat(bench, "P8")
    bench.execute("DELETE FROM share_links")
    bench.t = 1.0
    assert bench.tick() and bench.states("P7", "P8") == ["CLOSED/LINK_CLOSED SUBSTITUTE", "CLOSED/LINK_CLOSED"]


# --- the ends of a queue --------------------------------------------------------------------------------

def test_t11_leave(bench):
    offered(bench, "P8", "P9", "P10")
    before = bench.version()
    bench.t = 3.0
    assert bench.leave("P9", session="0123456789abcdef") is True
    assert bench.state("P9") == "LEFT" and bench.of("P9")["decided_session"] == "0123456789abcdef"
    # The person's word counts also while a request of theirs is on its way.
    assert bench.leave("P8", arrivals={"P8": (2.9,)}) is True
    assert bench.states("P8", "P10") == ["LEFT SUBSTITUTE", "OFFERED SUBSTITUTE"]
    assert bench.leave("P9") is False and bench.version() == before + 2


def test_t12_drops_after_30_seconds_without_a_poll(bench):
    # A person who never decides would end the hold, so the seat in front changes hands while the others wait.
    last_seat(bench, "P8", "P9")
    bench.execute("UPDATE join_attempts SET expires_at=?, grace_until=?, due_at=? WHERE user_id='P7'",
                  START + 100, START + 102, START + 102)
    bench.t = 20.0
    with bench.write() as db:
        seats.flush_heartbeats(db, {bench.of("P9")["id"]: START + 19.0}, SETTINGS.heartbeat)
    assert bench.at("P9", "seen_at", "due_at") == (19.0, 49.0)
    bench.t = 29.99
    assert bench.due() == [] and not bench.tick()
    bench.t = 30.0
    assert bench.due() == [bench.pool] and bench.tick()
    assert bench.states("P7", "P8", "P9") == ["HOLDING SUBSTITUTE", "DROPPED", "WAITING"]
    assert bench.snapshot().waiting == (bench.of("P9")["id"],)


def test_a_heartbeat_in_memory_counts_before_it_is_written(bench):
    last_seat(bench, "P8", "P9")
    bench.t = 11.0
    bench.execute("UPDATE join_attempts SET seen_at=?, due_at=? WHERE state='WAITING'", START - 20.0, START + 10.0)
    # Somebody else's request looks at the queue 31 s after the stored heartbeats. P8's newest poll waits in memory.
    bench.claim("P10", seen={"P8": 10.9})
    assert bench.states("P8", "P9", "P10") == ["WAITING", "DROPPED", "WAITING"]


def test_the_heartbeats_are_written_together_and_never_move_back(bench):
    last_seat(bench, "P8", "P9")
    ids = {who: bench.of(who)["id"] for who in ("P7", "P8", "P9")}
    with bench.write() as db:
        seats.flush_heartbeats(db, {ids["P7"]: START + 5, ids["P8"]: START + 5, ids["P9"]: START - 5, "kimse": START}, 30.0)
    assert bench.at("P8", "seen_at", "due_at") == (5.0, 35.0) and bench.at("P9", "seen_at", "due_at") == (0.0, 30.0)
    # A hold has its own deadline: the poll of a person who decides moves nothing.
    assert bench.at("P7", "seen_at", "due_at") == (0.0, 12.0)


def test_the_last_seat_closes_the_link_and_the_queue_as_full(bench):
    last_seat(bench, "P8", "P9")
    bench.t = 4.0
    bench.decide("P7", "ACCEPT")
    assert bench.states("P7", "P8", "P9") == ["JOINED SUBSTITUTE", "CLOSED/FULL", "CLOSED/FULL"]
    link = bench.link()
    assert (link["closed_reason"], link["closed_at"], link["code_hmac"]) == ("FULL", START + 4.0, None)
    assert bench.snapshot().link.state == "CLOSED" and bench.holders() == (6, 2)
    with refused(410, "LINK_CLOSED", reason="FULL", kind="TEAM_INVITE", teamName="Kuzey Spor"):
        bench.claim("P10")


def test_a_later_free_seat_does_not_reopen_a_full_link(bench):
    last_seat(bench, "P8")
    bench.decide("P7", "ACCEPT")
    bench.remove("P7")
    assert bench.holders() == (6, 1) and bench.link()["closed_reason"] == "FULL"
    with refused(410, "LINK_CLOSED", reason="FULL", kind="TEAM_INVITE", teamName="Kuzey Spor"):
        bench.claim("P8")
    assert bench.state("P8") == "CLOSED/FULL"
    bench.new_link()
    assert bench.claim("P8").status == 201 and bench.state("P8") == "HOLDING SUBSTITUTE"


# --- typed seats ----------------------------------------------------------------------------------------

def test_starters_fill_first_then_substitutes(bench):
    people = [f"P{index}" for index in range(1, 9)]
    bench.team(starters=4, people=people)
    for who in people:
        bench.claim(who)
    assert bench.states(*people) == ["HOLDING STARTER"] * 2 + ["HOLDING SUBSTITUTE"] * 2 + ["WAITING"] * 4
    # Three of them give their seat back at once. The queue takes the starter seat first, by its order.
    with bench.write() as db:
        moment = bench.moment()
        for who in ("P4", "P3", "P2"):
            seats.leave(db, seats.find_attempt(db, bench.of(who)["id"]), "telefon", moment.now, moment)
        bench.finish(db, bench.pool, moment, True)
    assert bench.states("P1", *people[4:]) == ["HOLDING STARTER", "OFFERED STARTER", "OFFERED SUBSTITUTE",
                                               "OFFERED SUBSTITUTE", "WAITING"]


def test_a_freed_starter_seat_goes_to_the_head_while_a_substitute_hold_stays(bench):
    last_seat(bench, "P8", "P9")
    bench.t = 2.0
    bench.remove(next(row["user_id"] for row in bench.rows("SELECT user_id FROM memberships WHERE user_id LIKE 'As 1 %'")))
    assert bench.states("P7", "P8", "P9") == ["HOLDING SUBSTITUTE", "OFFERED STARTER", "WAITING"]
    assert bench.at("P7", "expires_at", "due_at") == (10.0, 12.0)
    bench.ack("P8")
    assert bench.state("P8") == "HOLDING STARTER"
    bench.decide("P8", "ACCEPT")
    bench.decide("P7", "ACCEPT")
    assert bench.states("P7", "P8", "P9") == ["JOINED SUBSTITUTE", "JOINED STARTER", "CLOSED/FULL"]
    assert bench.holders() == (6, 2)


def test_a_raised_count_offers_at_once_with_its_type(bench):
    last_seat(bench, "P8", "P9", "P10")
    bench.t = 2.0
    before = bench.version()
    assert bench.seats(4) is True
    assert bench.states("P7", "P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "OFFERED SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.pool_row()["substitute_seats"] == 4 and bench.version() == before + 1
    # The same body again changes nothing and wakes nobody.
    assert bench.seats(4) is False and bench.version() == before + 1


def test_a_lowered_count_answers_seats_in_use_and_changes_nothing(bench):
    last_seat(bench, "P8")
    before = bench.pool_row(), bench.rows("SELECT * FROM join_attempts"), bench.rows("SELECT * FROM memberships")
    with refused(409, "SEATS_IN_USE", seat="SUBSTITUTE", holders=1, deciding=1, seats=1):
        bench.seats(1)
    # Fewer seats than people who hold one is the other refusal, and it is named first.
    with refused(409, "SEATS_BELOW_HOLDERS", seat="SUBSTITUTE", holders=1, seats=0):
        bench.seats(0)
    # Seven starters would not fit, whoever decides on which seat.
    substitute = next(row["user_id"] for row in before[2] if row["seat"] == "SUBSTITUTE")
    with refused(409, "SEATS_BELOW_HOLDERS", seat="STARTER", holders=7, seats=6):
        bench.seats(2, (substitute, "STARTER"))
    with refused(422, "SEATS_INVALID", reason="SUBSTITUTES_RANGE"):
        bench.seats(7)
    with refused(422, "NOT_A_TEAM_MEMBER", userId="P8"):
        bench.seats(2, ("P8", "STARTER"))
    assert (bench.pool_row(), bench.rows("SELECT * FROM join_attempts"), bench.rows("SELECT * FROM memberships")) == before


def test_a_move_onto_a_seat_somebody_decides_on_answers_seats_in_use(bench):
    # Five starters and one decider on the sixth starter seat: no substitute fits there now.
    bench.team(starters=5, substitutes=1, people=("P6",))
    bench.claim("P6")
    assert bench.state("P6") == "HOLDING STARTER"
    substitute = bench.rows("SELECT user_id FROM memberships WHERE seat='SUBSTITUTE'")[0]["user_id"]
    with refused(409, "SEATS_IN_USE", seat="STARTER", holders=6, deciding=1, seats=6):
        bench.seats(2, (substitute, "STARTER"))


def test_a_hold_whose_time_passed_no_longer_stands_in_the_way_of_the_captain(bench):
    """The captain's request comes before the clock looked: the change settles the pool first."""
    last_seat(bench)
    bench.t = 12.01
    before = bench.version()
    assert bench.seats(1) is True
    assert bench.state("P7") == "EXPIRED/NO_DECISION SUBSTITUTE" and bench.pool_row()["substitute_seats"] == 1
    # The hold's end and the count are one change for everybody who watches. The team is full now.
    assert bench.version() == before + 1 and bench.link()["closed_reason"] == "FULL"


# --- time -----------------------------------------------------------------------------------------------

def test_the_clock_reads_only_the_due_index(bench):
    last_seat(bench, "P8")
    statements = []
    with bench.connect() as db:
        db.set_trace_callback(statements.append)
        seats.due_pools(db, START)
        db.set_trace_callback(None)
        plans = [[row["detail"] for row in db.execute("EXPLAIN QUERY PLAN " + statement)] for statement in statements]
    # Two statements, because one that joins them or removes duplicates reads every attempt of the last day.
    assert len(plans) == 2 and all(len(plan) == 1 for plan in plans), plans
    assert "join_attempts_due" in plans[0][0] and "share_links_live_expiry" in plans[1][0], plans


def test_due_pools_names_each_pool_once(bench):
    first = bench.team(starters=6, substitutes=1, people=("P7", "P8", "P9"))
    for who in ("P7", "P8", "P9"):
        bench.claim(who)
    bench.team(link=False)
    bench.new_link(seconds=40.0)
    assert bench.due() == []
    bench.t = 11.99
    assert bench.due() == []
    bench.t = 12.0
    assert bench.due() == [first]
    bench.t = 40.0
    assert bench.due() == [first, bench.pool]


def test_an_expired_link_becomes_a_tombstone_with_nobody_waiting(bench):
    bench.team(link=False)
    bench.new_link(seconds=50.0)
    bench.t = 49.99
    assert bench.due() == [] and not bench.tick()
    bench.t = 50.1
    before = bench.version()
    assert bench.due() == [bench.pool] and bench.tick()
    link = bench.link()
    assert (link["closed_reason"], link["closed_at"], link["code_hmac"]) == ("EXPIRED", START + 50.1, None)
    assert bench.due() == [] and bench.version() == before + 1 and not bench.tick()


def test_a_silence_closes_nobody_for_a_missing_message(bench):
    offered(bench, "P8", "P9")
    bench.t = 60.0
    assert not bench.tick(silent=True) and bench.states("P8", "P9") == ["OFFERED SUBSTITUTE", "WAITING"]
    # Nobody's answer could arrive, but what did arrive still counts.
    bench.ack("P8", silent=True, arrival=7.0)
    assert bench.state("P8") == "HOLDING SUBSTITUTE"
    bench.t = 73.0
    assert not bench.tick(silent=True) and bench.states("P8", "P9") == ["HOLDING SUBSTITUTE", "WAITING"]
    bench.decide("P8", "TIMEOUT", silent=True)
    assert bench.states("P8", "P9") == ["EXPIRED/TIME_UP SUBSTITUTE", "OFFERED SUBSTITUTE"]
    bench.close_link("CLOSED", silent=True)
    assert bench.state("P9") == "CLOSED/LINK_CLOSED SUBSTITUTE"


def test_recover_moves_the_times_by_the_rule(bench):
    """After a pause nobody loses a place for a message that could not arrive. No countdown gets longer."""
    def recover(at):
        bench.t = at
        with bench.write() as db:
            return seats.recover(db, bench.moment())

    bench.team(starters=4, substitutes=1, people=("P5", "P6", "P7", "P8", "P9"))
    quiet = bench.team(people=("Ada",))
    bench.claim("Ada")
    bench.leave("Ada")
    first = bench.rows("SELECT id FROM seat_pools ORDER BY rowid")[0]["id"]
    bench.pool = first
    for who in ("P5", "P6", "P7", "P8"):
        bench.claim(who)
    bench.t = 1.0
    bench.decide("P7", "REJECT")
    bench.t = 5.0
    bench.claim("P9")
    bench.decide("P6", "TIMEOUT")
    assert bench.states("P5", "P6", "P8", "P9") == ["HOLDING STARTER"] * 2 + ["OFFERED SUBSTITUTE", "WAITING"]
    closed = bench.of("P7")

    # The server was away from 5 to 65.
    assert recover(65.0) == [first] and quiet not in recover(65.0)
    assert bench.at("P9", "seen_at", "due_at") == (65.0, 95.0)
    assert bench.at("P8", "offered_at", "offer_deadline", "due_at") == (65.0, 75.0, 75.0)
    assert bench.at("P5", "expires_at", "grace_until", "due_at") == (10.0, 67.0, 67.0)
    # P6's only phone said that its countdown ended, and nothing more can come from it.
    assert bench.at("P6", "expires_at", "grace_until", "due_at") == (10.0, 67.0, 10.0)
    assert bench.of("P7") == closed

    # The computer's clock was set back by 600 s. Without a bound the holds would last those 600 s.
    recover(-535.0)
    assert bench.at("P5", "expires_at", "grace_until", "due_at") == (-525.0, -523.0, -523.0)
    assert bench.at("P6", "expires_at", "grace_until", "due_at") == (-525.0, -523.0, -525.0)
    assert bench.at("P8", "offered_at", "offer_deadline", "due_at") == (-535.0, -525.0, -525.0)
    assert bench.at("P9", "seen_at", "due_at") == (-535.0, -505.0)
    # A short pause in the middle of a countdown shortens nothing.
    recover(-530.0)
    assert bench.at("P5", "expires_at", "grace_until") == (-525.0, -523.0)


def test_settle_marks_the_pool_it_changed(bench):
    """A request can settle a pool twice. The mark tells its end what the first time did."""
    last_seat(bench, "P8")
    other = bench.team(people=("Ada",))
    bench.t = 12.0
    first = bench.rows("SELECT pool_id FROM join_attempts")[0]["pool_id"]
    with bench.write() as db:
        assert seats.settle(db, other, bench.moment()) is False and db.changed_pools == set()
        assert seats.settle(db, first, bench.moment()) is True and db.changed_pools == {first}
        assert seats.settle(db, first, bench.moment()) is False and db.changed_pools == {first}
        assert seats.settle(db, "kimse", bench.moment()) is False


def test_a_settle_touches_no_other_pool(bench):
    for team in ("Kuzey Spor", "Güney Spor"):
        bench.team(name=team, starters=6, substitutes=1, people=(f"{team} 1", f"{team} 2"))
        for number in (1, 2):
            bench.claim(f"{team} {number}")
    bench.t = 12.0
    south = bench.pool
    north = next(row["id"] for row in bench.rows("SELECT id FROM seat_pools") if row["id"] != south)
    before = bench.rows("SELECT * FROM join_attempts WHERE pool_id=?", south), bench.pool_row(south)
    assert bench.tick(pool=north) and bench.state("Kuzey Spor 2", pool=north) == "OFFERED SUBSTITUTE"
    assert (bench.rows("SELECT * FROM join_attempts WHERE pool_id=?", south), bench.pool_row(south)) == before


def test_a_repeated_claim_passes_on_what_its_first_settle_did(bench):
    last_seat(bench, "P8", "P9")
    before = bench.version()
    bench.t = 12.0
    assert not bench.claim("P9").changed
    assert bench.states("P7", "P8") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"] and bench.version() == before + 1


def test_the_sweep_deletes_attempts_a_day_after_they_closed(bench):
    last_seat(bench, "P8")
    bench.t = 1.0
    bench.leave("P8")
    with bench.write() as db:
        assert seats.sweep(db, START + 1.0 + DAY - 0.5) == 0
        # An open attempt has no closing time, however old it is.
        assert seats.sweep(db, START + 1.0 + DAY) == 1 and seats.sweep(db, START + 9 * DAY) == 0
    assert [row["user_id"] for row in bench.rows("SELECT user_id FROM join_attempts")] == ["P7"]


def test_more_people_than_seats_is_logged_and_offers_nothing(bench, caplog):
    """No request leads here. If the rows ever say it, nobody's request may fail for it and nobody gets a seat."""
    last_seat(bench, "P8")
    bench.execute("UPDATE seat_pools SET substitute_seats=0 WHERE id=?", bench.pool)
    bench.t = 1.0
    assert not bench.tick() and bench.states("P7", "P8") == ["HOLDING SUBSTITUTE", "WAITING"]
    [record] = caplog.records
    assert record.levelname == "ERROR" and bench.pool in record.getMessage()


# --- the published state --------------------------------------------------------------------------------

def test_a_snapshot_shows_the_pool_and_one_closed_attempt_of_each_person(bench):
    last_seat(bench, "P8", "P9")
    bench.t = 1.0
    bench.leave("P8")
    old = bench.of("P8")
    bench.t = 2.0
    bench.claim("P8")
    bench.leave("P8")
    newest = bench.of("P8")
    bench.t = 3.0
    bench.claim("P8")
    shot = bench.snapshot()
    assert (shot.pool_id, shot.kind, shot.version) == (bench.pool, "TEAM", bench.version())
    assert (shot.seats, shot.holders) == ({"STARTER": 6, "SUBSTITUTE": 2}, {"STARTER": 6, "SUBSTITUTE": 1})
    assert shot.deciding == {"STARTER": 0, "SUBSTITUTE": 1}
    assert shot.waiting == (bench.of("P9")["id"], bench.of("P8")["id"]) and shot.open_people == {"P7", "P8", "P9"}
    # Of the two that P8 closed only the newest is there, beside the open one.
    assert set(shot.attempts) == {bench.of(who)["id"] for who in ("P7", "P8", "P9")} | {newest["id"]}
    view, row = shot.attempts[newest["id"]], newest
    assert all(getattr(view, name) == row[name] for name in view.__dataclass_fields__)
    assert (shot.link.token_hash, shot.link.state, shot.link.reason) == (bench.link()["token_hash"], "LIVE", None)
    assert shot.link.expires_at == START + 7 * DAY
    # An older one is there for the person who asks for it, and for no longer than the row lives.
    assert old["id"] in bench.snapshot(include=old["id"]).attempts and "kimse" not in bench.snapshot(include="kimse").attempts
    bench.t = 601.9
    assert newest["id"] in bench.snapshot().attempts
    bench.t = 602.0
    assert newest["id"] not in bench.snapshot().attempts and newest["id"] in bench.snapshot(keep_closed=900.0).attempts
    assert bench.snapshot("kimse") is None


def test_an_attempt_of_another_pool_never_enters_a_snapshot(bench):
    first = bench.team(people=("Ada",))
    bench.claim("Ada")
    attempt = bench.of("Ada")["id"]
    bench.team()
    assert bench.snapshot(include=attempt).attempts == {} and attempt in bench.snapshot(first).attempts


def test_the_snapshot_of_a_team_carries_what_its_captain_and_the_joiners_see(bench):
    bench.team(starters=2, people=("P3",))
    pool = bench.pool_row()
    captain = bench.rows("SELECT user_id FROM memberships WHERE role='CAPTAIN'")[0]["user_id"]
    team = bench.rows("SELECT * FROM teams")[0]
    shot = bench.snapshot()
    assert (shot.team_id, shot.captain_id) == (pool["team_id"], captain)
    # Nobody has looked yet, so everybody but the captain is new.
    assert shot.new_joins == 1
    assert shot.target == {"kind": "TEAM", "poolId": bench.pool, "team": {
        "id": team["id"], "name": "Kuzey Spor", "tag": team["tag"], "logoVersion": None, "schedule": None}}
    bench.execute("UPDATE memberships SET joins_seen_at=? WHERE role='CAPTAIN'", JOINING)
    bench.execute("UPDATE teams SET match_weekday=2, match_time='20:00', logo=x'00', logo_small=x'00', logo_version=3")
    assert bench.snapshot().new_joins == 0
    assert bench.snapshot().target["team"]["schedule"] == {"weekday": 2, "time": "20:00"}
    assert bench.snapshot().target["team"]["logoVersion"] == 3
    bench.t = 1.0
    bench.claim("P3")
    bench.decide("P3", "ACCEPT")
    assert bench.snapshot().new_joins == 1
    # Without a link the snapshot has none, and a link past its time reads as closed before the clock ran.
    bench.execute("DELETE FROM share_links")
    assert bench.snapshot().link is None
    bench.new_link(seconds=5.0)
    bench.t = 5.0
    assert (bench.snapshot().link.state, bench.snapshot().link.reason) == ("CLOSED", "EXPIRED")


# --- the owner's example --------------------------------------------------------------------------------

def walk_to_the_last_seat(bench, people):
    """Steps 0 to 5: everybody but the last joins, the next one decides on the last seat and three wait."""
    bench.t = -60.0
    starters = bench.pool_row()["starter_seats"]
    bench.show("0", "the link goes out")
    joining, (decider, *waiting) = people[:starters], people[starters:]
    for number, who in enumerate(joining, start=1):
        bench.t += 1.0
        assert bench.claim(who).status == 201
        seat = "STARTER" if number < starters else "SUBSTITUTE"
        assert bench.state(who) == f"HOLDING {seat}" and bench.of(who)["queue_no"] == number
        assert bench.decide(who, "ACCEPT").status == 200 and bench.state(who) == f"JOINED {seat}"
        if number >= starters - 1:
            bench.show("1" if number < starters else "2", f"{who} joined, the last of this step")
    assert bench.holders() == (starters, 1)

    bench.t = 0.0
    bench.claim(decider)
    bench.show("3", f"{decider} claims the last seat")
    assert bench.state(decider) == "HOLDING SUBSTITUTE" and bench.of(decider)["queue_no"] == starters + 1
    assert bench.at(decider, "expires_at", "grace_until", "due_at") == (10.0, 12.0, 12.0)
    for ahead, (bench.t, who) in enumerate(zip((3.0, 4.0, 5.0), waiting)):
        bench.claim(who)
        bench.show("4" if ahead == 0 else "5", f"{who} claims")
        assert bench.state(who) == "WAITING" and bench.snapshot().waiting.index(bench.of(who)["id"]) == ahead
    assert bench.at(decider, "expires_at", "grace_until", "due_at") == (10.0, 12.0, 12.0)
    return decider, waiting


def walk_to_the_next_decider(bench, decider, waiting):
    """Steps 6 and 7: the decider gives the seat back and the first in the queue holds it."""
    head, second, third = waiting
    bench.t = 6.0
    bench.decide(decider, "REJECT")
    bench.show("6", f"{decider} taps Reddet")
    assert bench.states(decider, head, second, third) == ["REJECTED SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING", "WAITING"]
    assert bench.at(head, "offer_deadline") == 14.0
    assert bench.snapshot().waiting == (bench.of(second)["id"], bench.of(third)["id"])
    bench.t = 6.3
    assert bench.ack(head).status == 200
    bench.show("7", f"{head}'s ack arrives")
    assert bench.state(head) == "HOLDING SUBSTITUTE"
    assert bench.at(head, "expires_at", "grace_until", "due_at") == (16.3, 18.3, 18.3)


def poll(bench, *people):
    """The clock wrote the polls of these people that arrived just now."""
    with bench.write() as db:
        seats.flush_heartbeats(db, {bench.of(who)["id"]: START + bench.t for who in people}, SETTINGS.heartbeat)


def step_8a(bench):
    bench.t = 10.1
    assert bench.decide("P8", "ACCEPT").status == 200
    bench.show("8a", "P8 taps Katıl at 10, and it arrives at 10.1")
    assert bench.states("P8", "P9", "P10") == ["JOINED SUBSTITUTE", "CLOSED/FULL", "CLOSED/FULL"]
    assert bench.holders() == (6, 2) and bench.link()["closed_reason"] == "FULL"
    bench.t = 11.0
    with refused(410, "LINK_CLOSED", reason="FULL", kind="TEAM_INVITE", teamName="Kuzey Spor"):
        bench.claim("P11")
    print("8a'   t=11     P11 claims with the old link: 410 LINK_CLOSED, reason FULL")


def step_8b(bench):
    bench.t = 16.15
    assert bench.decide("P8", "TIMEOUT").status == 200
    bench.show("8b", "P8's phone reports its zero before the server's")
    assert bench.state("P8") == "HOLDING SUBSTITUTE" and bench.at("P8", "due_at") == 16.3
    bench.t = 16.5
    assert bench.due() == [bench.pool] and bench.tick()
    bench.show("8b", "the first tick after 16.3")
    assert bench.states("P8", "P9", "P10") == ["EXPIRED/TIME_UP SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.at("P9", "offer_deadline") == 24.5


def step_8b_after_zero(bench):
    bench.t = 16.4
    bench.decide("P8", "TIMEOUT")
    bench.show("8b", "the report arrives after 16.3 instead")
    assert bench.states("P8", "P9") == ["EXPIRED/TIME_UP SUBSTITUTE", "OFFERED SUBSTITUTE"]


def step_8b_without_a_report(bench):
    bench.t = 18.2
    assert not bench.tick()
    bench.t = 18.3
    assert bench.tick()
    bench.show("8b", "no report arrives at all")
    assert bench.states("P8", "P9") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]


def step_8d(bench):
    for bench.t in (18.3, 18.5):
        assert not bench.tick(arrivals={"P8": (17.8,)}) and bench.state("P8") == "HOLDING SUBSTITUTE"
    bench.show("8d", "P8's tap arrived at 17.8, and a long write holds the lock")
    bench.t = 18.7
    assert bench.decide("P8", "ACCEPT", arrival=17.8).status == 200
    bench.show("8d", "the lock is free")
    assert bench.states("P8", "P9", "P10") == ["JOINED SUBSTITUTE", "CLOSED/FULL", "CLOSED/FULL"]


def step_8e(bench):
    bench.t = 18.5
    assert bench.tick()
    bench.show("8e", "the tick after the grace runs first")
    assert bench.states("P8", "P9") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]
    bench.t = 18.8
    assert bench.decide("P8", "ACCEPT").details == {"state": "EXPIRED", "reason": "NO_DECISION", "lateAccept": True,
                                                    "acceptArrivedInTime": False}
    bench.show("8e", "P8's tap arrives at 18.8: 409, lateAccept")
    assert bench.at("P8", "late_accept_at") == 18.8


def step_8e_before_the_tick(bench):
    bench.t = 18.8
    assert bench.decide("P8", "ACCEPT").details["lateAccept"] is True
    bench.show("8e", "P8's tap at 18.8 runs before any tick: 409, lateAccept")
    assert bench.states("P8", "P9") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE"]
    assert bench.at("P8", "late_accept_at", "closed_at") == (18.8, 18.8) and bench.at("P9", "offered_at") == 18.8


def step_8i(bench):
    bench.t = 8.0
    bench.remove("P3")
    bench.show("8i", "P3, a starter, leaves the team")
    assert bench.states("P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "OFFERED STARTER", "WAITING"]
    assert bench.at("P9", "offer_deadline") == 16.0 and bench.at("P8", "expires_at", "due_at") == (16.3, 18.3)
    assert bench.holders() == (5, 1) and bench.snapshot().deciding == {"STARTER": 1, "SUBSTITUTE": 1}
    bench.t = 8.2
    bench.ack("P9")
    bench.t = 9.0
    bench.decide("P8", "ACCEPT")
    bench.decide("P9", "ACCEPT")
    bench.show("8i", "P8 and P9 both accept")
    assert bench.holders() == (6, 2) and bench.state("P10") == "CLOSED/FULL" and bench.link()["closed_reason"] == "FULL"


def step_8j(bench):
    bench.t = 8.0
    assert bench.seats(3) is True
    bench.show("8j", "the captain raises the substitute seats to 3")
    assert bench.states("P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.at("P9", "offer_deadline") == 16.0


def step_8k(bench):
    bench.t = 8.0
    before = bench.version()
    with refused(409, "SEATS_IN_USE", seat="SUBSTITUTE", holders=1, deciding=1, seats=1):
        bench.seats(1)
    bench.show("8k", "the captain lowers them to 1: 409 SEATS_IN_USE, holders 1, deciding 1")
    assert bench.states("P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "WAITING", "WAITING"] and bench.version() == before


def step_8l(bench):
    bench.t = 8.0
    assert bench.seats(2, ("P6", "STARTER"), ("P2", "SUBSTITUTE")) is True
    bench.show("8l", "the captain makes P6 a starter and P2 a substitute")
    held = {row["user_id"]: row["seat"] for row in bench.rows("SELECT user_id, seat FROM memberships")}
    assert (held["P6"], held["P2"], bench.holders()) == ("STARTER", "SUBSTITUTE", (6, 1))
    assert bench.states("P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "WAITING", "WAITING"]
    with refused(409, "SEATS_BELOW_HOLDERS", seat="STARTER", holders=7, seats=6):
        bench.seats(2, ("P2", "STARTER"))
    print("8l    t=8      one move alone: 409 SEATS_BELOW_HOLDERS, STARTER, holders 7, seats 6")


def step_8m(bench):
    step_8a(bench)
    bench.t = 12.0
    bench.seats(3)
    bench.show("8m", "the captain raises the substitute seats to 3 after 8a")
    assert bench.link()["closed_reason"] == "FULL" and bench.states("P9", "P10") == ["CLOSED/FULL", "CLOSED/FULL"]
    bench.new_link()
    bench.t = 13.0
    assert bench.claim("P9").status == 201
    bench.show("8m", "a new link, and P9 claims through it")
    assert bench.state("P9") == "HOLDING SUBSTITUTE"


@pytest.mark.parametrize("ending", [step_8a, step_8b, step_8b_after_zero, step_8b_without_a_report, step_8d, step_8e,
                                    step_8e_before_the_tick, step_8i, step_8j, step_8k, step_8l, step_8m])
def test_walk_one_step_by_step(bench, ending):
    """Nine have accepted, one decides on the last seat and the next people wait: a team of 6 + 2, walked to the
    moment P8 holds the last seat, and from there to every way it can go on."""
    people = [f"P{index}" for index in range(1, 12)]
    bench.team(people=people)
    walk_to_the_next_decider(bench, *walk_to_the_last_seat(bench, people[:10]))
    ending(bench)


def test_walk_one_when_the_first_in_the_queue_has_left_the_app(bench):
    people = [f"P{index}" for index in range(1, 11)]
    bench.team(people=people)
    decider, waiting = walk_to_the_last_seat(bench, people)
    bench.t = 6.0
    bench.decide(decider, "REJECT")
    bench.show("8c", "P7 taps Reddet, and P8 has pressed Home")
    bench.t = 14.25
    assert bench.due() == [bench.pool] and bench.tick()
    bench.show("8c", "no ack came: the first tick after 14")
    assert bench.states("P8", "P9", "P10") == ["SKIPPED SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING"]
    assert bench.at("P9", "offer_deadline") == 22.25


def test_walk_one_when_the_phone_was_offline_for_a_while(bench):
    people = [f"P{index}" for index in range(1, 11)]
    bench.team(people=people)
    decider, waiting = walk_to_the_last_seat(bench, people)
    bench.t = 6.0
    bench.decide(decider, "REJECT")
    bench.t = 9.65
    assert bench.ack("P8").status == 200
    bench.show("8f", "P8 was offline from 5.5 to 9.2, and the ack arrives at 9.65")
    assert bench.state("P8") == "HOLDING SUBSTITUTE" and bench.at("P8", "expires_at") == 19.65


@pytest.mark.parametrize("step, back, grace", [("8g", 65.0, 67.0), ("8h", 50.0, 52.0)])
def test_walk_one_when_the_server_was_away(bench, step, back, grace):
    """The computer slept from 5 to 65, or the tunnel was down from 5 to 50. Recovery runs before anybody is judged."""
    people = [f"P{index}" for index in range(1, 11)]
    bench.team(people=people)
    decider, waiting = walk_to_the_last_seat(bench, people)
    if step == "8h":
        bench.t = 12.5
        assert not bench.tick(silent=True)
        bench.show("8h", "nothing has arrived since 5: a silence, and P7's grace passed in it")
    bench.t = back
    with bench.write() as db:
        assert seats.recover(db, bench.moment()) == [bench.pool]
        bench.finish(db, bench.pool, bench.moment(), True)
    bench.show(step, "the server is back, and recovery runs")
    assert bench.states("P7", "P8", "P9", "P10") == ["HOLDING SUBSTITUTE", "WAITING", "WAITING", "WAITING"]
    assert bench.at("P7", "expires_at", "grace_until", "due_at") == (10.0, grace, grace) and bench.at("P8", "seen_at") == back
    poll(bench, "P8", "P9", "P10")
    bench.t = grace
    assert bench.due() == [bench.pool] and bench.tick()
    bench.show(step, "the first tick after P7's grace")
    assert bench.states("P7", "P8", "P9", "P10") == ["EXPIRED/NO_DECISION SUBSTITUTE", "OFFERED SUBSTITUTE", "WAITING", "WAITING"]
    assert bench.at("P8", "offer_deadline") == grace + 8.0


# --- random schedules -----------------------------------------------------------------------------------

class Crowd(Bench):
    """A pool under a random crowd, and an observer that knows the promises of the queue and none of its code.

    People claim, poll, tap once or twice, use a second phone, put the phone away or leave. The captain moves seats and
    renews the link. Transactions run late. The server stops, the network goes silent, and somebody sets the clock of
    the computer back. `real` is a time that only moves forward, and the engine sees `t`, the clock of the computer.
    After every transaction observe() compares the rows with those before it.
    """

    def __init__(self, folder, seed):
        super().__init__(folder)
        self.random, self.seen_events = random.Random(seed), Counter()
        self.real, self.offset, self.events, self.order = 0.0, 0.0, [], 0
        self.heartbeats, self.flying, self.own = {}, [], None
        self.wanted, self.silent_from, self.locked_until = False, None, 0.0
        self.recovered = self.set_back = 0.0
        self.contact, self.since = {}, {}
        names = [f"P{index}" for index in range(1, 13)]
        make = self.team if seed % 2 else self.open_match
        make(starters=self.random.randint(1, 6) if seed % 2 else self.random.randint(7, 12),
             substitutes=self.random.randint(0, 1), substitute_seats=self.random.randint(2, 3), people=names)
        self.before = self.look()
        for who in names:
            self.at_time(self.random.uniform(0, 8), lambda who=who: self.phone(who))
        self.at_time(3, self.captain)
        self.at_time(self.random.uniform(5, 40), self.trouble)

    # the time

    def at_time(self, seconds, event):
        """Run `event` that many seconds from now."""
        self.order += 1
        heapq.heappush(self.events, (self.real + seconds, self.order, event))

    def advance(self, real):
        self.real = max(self.real, real)
        self.t = self.real + self.offset

    def run(self, seconds):
        """Let the crowd go on for that long, then let everybody put the phone away and wait for the end of the queue."""
        self.acting, last = True, self.real + seconds
        self.at_time(0, self.clock)
        while self.acting or self.real < last:
            at, _order, event = heapq.heappop(self.events)
            self.advance(at)
            event()
            if self.acting and self.real >= last:
                # The longest silence, the half minute that a recovery gives after it, and a turn for each offer.
                self.acting, last = False, self.real + 150
        left = [row for row in self.look()["attempts"].values() if row["state"] in seats.OPEN]
        assert not left, f"open for ever: {left}"
        return self.seen_events

    # what happens

    def clock(self):
        self.at_time(0.25, self.clock)
        if self.real < self.locked_until:
            return
        if self.heartbeats:
            def flush():
                with self.write() as db:
                    seats.flush_heartbeats(db, {key: min(at, START + self.t) for key, at in self.heartbeats.items()}, 30.0)
            self.transact(None, flush)
            self.heartbeats.clear()
        if self.due():
            self.transact(None, self.tick)

    def phone(self, who):
        """One look of a person at the phone. What they do follows from the state the phone shows."""
        chance, pick = self.random.random(), self.random.uniform
        if not self.acting:
            return
        if self.silent_from is not None:
            self.at_time(pick(0.5, 3), lambda: self.phone(who))
            return
        mine = [row for row in self.before["attempts"].values() if row["user_id"] == who]
        newest = max(mine, key=lambda row: row["queue_no"], default=None)
        state, wait = newest and newest["state"], pick(0.3, 4)
        if who in self.before["holders"]:
            if chance < 0.04:
                self.transact(None, lambda: self.remove(who))
        elif state not in seats.OPEN:
            if chance < 0.5:
                self.send(who, None, "claim")
        elif chance < 0.04:
            self.send(who, newest, "leave")
        elif chance < 0.10:
            self.send(who, newest, "claim", session="tablet")
        elif state == "WAITING":
            self.arrived(who, newest)
            if chance > 0.9:
                wait = pick(20, 60)
        elif state == "OFFERED":
            if chance < 0.85:
                self.send(who, newest, "ack")
            else:
                wait = pick(4, 11)
            if chance < 0.2:
                self.send(who, newest, "ack")
        else:
            left = newest["expires_at"] - START - self.t
            decision = "TIMEOUT" if left < 0.3 else "ACCEPT" if chance < 0.45 else "REJECT" if chance < 0.55 else None
            if decision:
                self.send(who, newest, decision)
                if self.random.random() < 0.3:
                    self.at_time(pick(0, 1.5), lambda: self.send(who, newest, "ACCEPT", session="tablet"))
            elif chance < 0.75:
                wait = pick(max(left - 1, 0), max(left, 0) + 2.5)
        self.at_time(wait, lambda: self.phone(who))

    def arrived(self, who, attempt):
        """A request of the person reached the server: a person who waits is still there."""
        self.contact[who] = self.real
        if attempt is not None:
            self.heartbeats[attempt["id"]] = START + self.t

    def send(self, who, attempt, what, session="telefon"):
        """A request arrives now, and its transaction runs now or later. A few never complete their body."""
        chance, pick = self.random.random(), self.random.uniform
        delay = 0.0 if chance < 0.7 else pick(0, 0.6) if chance < 0.9 else pick(0.5, 8)
        request = SimpleNamespace(who=who, attempt=attempt and attempt["id"], what=what, session=session, arrival=self.t)
        self.arrived(who, attempt if what == "claim" else None)
        if what in ("ack", "ACCEPT", "REJECT", "TIMEOUT"):
            self.flying.append(request)
            if self.random.random() < 0.03:
                self.at_time(10, lambda: self.flying.remove(request))
                return
        self.at_time(delay, lambda: self.judge(request))

    def judge(self, request):
        if self.real < self.locked_until:
            self.at_time(self.locked_until - self.real, lambda: self.judge(request))
            return
        # Its person can have a newer attempt by now. The request still names the one the phone showed.
        self.transact(request, lambda: self.claim(request.who, request.session, min(request.arrival, self.t))
                      if request.what == "claim" else self.answer(request))
        if request in self.flying:
            self.flying.remove(request)

    def answer(self, request):
        moment, arrival = self.moment(), START + min(request.arrival, self.t)
        with self.write() as db:
            attempt = seats.find_attempt(db, request.attempt)
            if request.what == "leave":
                changed = outcome = seats.leave(db, attempt, request.session, arrival, moment)
            else:
                outcome = (seats.acknowledge(db, attempt, arrival, moment) if request.what == "ack" else
                           seats.decide(db, attempt, request.what, request.session, arrival, moment))
                changed = outcome.changed
            self.finish(db, attempt["pool_id"], moment, changed)
        return outcome

    def captain(self):
        if not self.acting:
            return
        self.at_time(self.random.uniform(2, 15), self.captain)
        if self.real < self.locked_until:
            return
        chance, live = self.random.random(), self.before["link"]["closed_at"] is None
        held = [who for who in self.before["holders"] if who.startswith("P")]
        pool = self.before["pool"]
        if not live:
            if len(self.before["holders"]) == pool["starter_seats"] + pool["substitute_seats"]:
                return    # A full pool gets no link.
            life = self.random.choice([600.0, 600.0, self.random.uniform(3, 60)])
            self.transact(None, lambda: self.new_link(seconds=self.t + life))
        elif chance < 0.15:
            self.transact(None, lambda: self.close_link(self.random.choice(["RENEWED", "CLOSED"])))
        elif chance < 0.45:
            moves = [(who, self.random.choice(seats.SEAT_TYPES)) for who in held if self.random.random() < 0.3]
            count = pool["substitute_seats"] + self.random.choice([-1, 0, 1])
            self.transact(None, lambda: self.seats(count, *moves, upper=4))
        elif held and chance < 0.75:
            self.transact(None, lambda: self.remove(self.random.choice(held)))

    def trouble(self):
        """The server stops, the network goes away, another program locks the file, or the clock is set back."""
        if not self.acting:
            return
        self.at_time(self.random.uniform(10, 60), self.trouble)
        what, pick = self.random.choice(["stop", "silence", "lock", "back"]), self.random.uniform
        self.seen_events[what] += 1
        if what == "stop":
            self.advance(self.real + pick(2.1, 70))
            self.wanted = True
        elif what == "silence" and self.silent_from is None:
            self.silent_from = self.real + 6
            self.at_time(pick(1, 40), self.end_of_silence)
        elif what == "lock":
            self.locked_until = self.real + pick(1, 9)
        elif what == "back":
            self.offset -= pick(2.1, 600)
            self.advance(self.real)
            self.wanted, self.set_back = True, None

    def end_of_silence(self):
        self.wanted = self.wanted or self.real >= self.silent_from
        self.silent_from = None

    # the server around the engine

    def moment(self, **_around):
        now, flying = START + self.t, {}
        for request in self.flying:
            if request is not self.own:
                flying.setdefault(request.attempt, []).append(min(START + request.arrival, now))
        silent = self.wanted or (self.silent_from is not None and self.real >= self.silent_from)
        return Moment(now, SETTINGS, silent, {key: tuple(times) for key, times in flying.items()},
                      {key: min(at, now) for key, at in self.heartbeats.items()})

    def finish(self, db, pool_id, moment, changed):
        changed = super().finish(db, pool_id, moment, changed)
        assert not seats.settle(db, pool_id, moment), "a pool that was settled settles again"
        db.changed_pools.clear()
        return changed

    def transact(self, request, action):
        """One write transaction with a due recovery before it. Sometimes the server stops in the middle of it."""
        if self.wanted:
            self.wanted, self.recovered = False, self.real
            if self.set_back is None:
                self.set_back = self.real

            def recover():
                moment = self.moment()
                with self.write() as db:
                    for pool in seats.recover(db, moment):
                        self.finish(db, pool, moment, True)
            recover()
            self.observe(None, None)
        if self.random.random() < 0.01:
            self.advance(self.real + self.random.uniform(2.1, 40))
            self.wanted = True
        self.own = request
        try:
            outcome = action()
        except HTTPException as refusal:
            outcome = refusal.detail["code"]
        self.observe(request, outcome)
        self.own = None

    # the observer

    def look(self):
        return {"attempts": {row["id"]: row for row in self.rows("SELECT * FROM join_attempts")},
                "holders": {row["user_id"]: row["seat"] for row in self.rows("SELECT * FROM pool_holders")},
                "pool": self.pool_row(), "link": dict(self.link()),
                "ends": {row["token_hash"]: row for row in self.rows("SELECT * FROM share_links")}}

    def observe(self, request, outcome):
        old, new, now = self.before, self.look(), START + self.t
        self.before = new
        self.seen_events["transactions"] += 1
        where = (self.real, vars(request) if request else None, outcome)
        rows, pool = new["attempts"], new["pool"]
        opened = [row for row in rows.values() if row["state"] in seats.OPEN]
        waiting = sorted(row["queue_no"] for row in opened if row["state"] == "WAITING")
        count = {"STARTER": pool["starter_seats"], "SUBSTITUTE": pool["substitute_seats"]}
        taken = Counter(new["holders"].values()) + Counter(row["seat"] for row in opened if row["seat"])
        # No seat has two people, no free seat stands beside a queue, and a queue waits for somebody.
        assert all(taken[seat] <= count[seat] for seat in count), where
        assert not waiting or taken.total() == sum(count.values()), where
        assert not waiting or len(waiting) < len(opened), where
        assert len({row["user_id"] for row in opened}) == len(opened), where
        assert not any(row["user_id"] in new["holders"] for row in opened), where
        assert new["link"]["closed_at"] is not None or len(new["holders"]) < sum(count.values()), where

        moved = []
        for key, row in rows.items():
            was = old["attempts"].get(key)
            if row["state"] in seats.OPEN:
                assert row["due_at"] is not None and row["closed_at"] is None and row["reason"] is None, where
                assert (row["seat"] is None) == (row["state"] == "WAITING"), where
            else:
                assert row["due_at"] is None and row["closed_at"] is not None, where
            if was is not None and was["state"] not in seats.OPEN:
                assert {**row, "late_accept_at": None} == {**was, "late_accept_at": None}, where
                assert was["late_accept_at"] in (None, row["late_accept_at"]), where
            if was is not None and was["seat"] is not None:
                assert row["seat"] == was["seat"], where
            if was is None or was["state"] != row["state"]:
                self.seen_events[row["state"] + (f"/{row['reason']}" if row["reason"] else "")] += 1
                moved.append((was, row))
        for was, row in moved:
            self.moved(request, was, row, waiting, new, now, where)
            # A substitute seat is for when no starter seat is left.
            assert row["seat"] != "SUBSTITUTE" or row["state"] not in seats.OPEN or was is not None and was["seat"] \
                or taken["STARTER"] == count["STARTER"], where
            self.since[row["id"]] = self.real
        for row in opened:
            if row["state"] == "HOLDING":
                # Only the recovery after a clock that was set back gives a countdown more time. Every recovery gives
                # the grace some.
                begun, real = self.since[row["id"]], lambda column: row[column] - START - self.offset
                assert real("expires_at") <= max(begun, self.set_back) + 10 + EPSILON, where
                assert real("grace_until") <= max(begun, self.recovered) + 12 + EPSILON, where

        # The version moves by one when anybody could see a difference, and never for nothing.
        quiet = lambda state: ({key: {**row, "seen_at": 0, "due_at": 0} for key, row in state["attempts"].items()},
                               state["holders"], state["link"], {**state["pool"], "queue_version": 0})
        steps = pool["queue_version"] - old["pool"]["queue_version"]
        if request is not None or outcome is not None:
            assert steps == (quiet(old) != quiet(new)) or outcome is None or isinstance(outcome, str), where
        assert not isinstance(outcome, str) or (quiet(old) == quiet(new) and steps == 0), where

        if request is not None and request.what in ("ack", "ACCEPT") and not isinstance(outcome, str):
            self.judged(request, outcome, old, new, where)

    def moved(self, request, was, row, waiting, new, now, where):
        """One attempt changed its state."""
        state, reason, who = row["state"], row["reason"], row["user_id"]
        mine = request is not None and request.attempt == row["id"]
        silent = self.moment().silent
        if state in ("HOLDING", "OFFERED"):
            # Nobody gets a seat before a person with a lower number.
            assert was is not None and was["state"] == "OFFERED" or not waiting or row["queue_no"] < waiting[0], where
        if state == "JOINED":
            assert new["holders"][who] == row["seat"] and mine and request.what == "ACCEPT", where
        if state == "DROPPED":
            assert not silent and self.real - max(self.contact[who], self.recovered) >= 30 - EPSILON, where
        if state == "SKIPPED":
            assert mine or not silent, where
            assert self.real - max(self.since[row["id"]], self.recovered) >= 8 - EPSILON, where
            self.spared(row, row["offer_deadline"], ("ack",), now, where)
        if state == "EXPIRED":
            assert reason == "NO_DECISION" or row["timeout_reported"] and not row["other_session"], where
            assert mine or reason == "TIME_UP" or not silent, where
            assert self.real - self.since[row["id"]] >= (10 if reason == "TIME_UP" else 12) - EPSILON, where
            self.spared(row, row["expires_at" if reason == "TIME_UP" else "grace_until"], ("ACCEPT",), now, where)
        if state == "CLOSED" and reason.startswith("LINK") and was["state"] == "HOLDING":
            end = new["ends"][row["link_hash"]]
            self.spared(row, end["expires_at"] if end["closed_reason"] == "EXPIRED" else end["closed_at"], ("ACCEPT",), now, where)

    def spared(self, row, deadline, kinds, now, where):
        """No attempt ends while an answer that reached the server in time is on its way, for five seconds."""
        for request in self.flying:
            if request.attempt == row["id"] and request.what in kinds and request is not self.own:
                assert min(START + request.arrival, now) >= deadline or now >= deadline + 5, (where, vars(request))

    def judged(self, request, outcome, old, new, where):
        """An answer that arrived in time counts, however late its transaction ran, and one that did not never does."""
        was, row, arrival = old["attempts"][request.attempt], new["attempts"][request.attempt], START + min(request.arrival, self.t)
        link = new["ends"][was["link_hash"]]
        # When the link ended, for the request that is judged now.
        end = (float("inf") if link["closed_reason"] in (None, "FULL") and link["expires_at"] > START + self.t
               or link["closed_reason"] == "FULL" and old["ends"][was["link_hash"]]["closed_at"] is None
               else link["closed_at"] if link["closed_reason"] not in (None, "EXPIRED") else link["expires_at"])
        if request.what == "ACCEPT" and was["state"] == "HOLDING":
            in_time = arrival < min(was["grace_until"], end)
            assert (row["state"] == "JOINED") == in_time, where
            self.seen_events["accepts in time" if in_time else "late accepts"] += 1
            if row["state"] == "HOLDING":
                self.seen_events["late accepts beside one in time"] += 1
        if request.what == "ack" and was["state"] == "OFFERED" and end == float("inf"):
            in_time = arrival < was["offer_deadline"]
            assert (row["state"] == "HOLDING") == in_time, where
            self.seen_events["acks in time" if in_time else "late acks"] += 1


EPSILON = 1e-5


def test_a_random_crowd_never_breaks_a_promise(tmp_path):
    """Twelve people, one captain and every trouble at once, on a team and on an open match in turn."""
    seen = Counter()
    for seed in (5, 15, 20, 44):
        folder = tmp_path / str(seed)
        folder.mkdir()
        with closing(Crowd(folder, seed)) as crowd:
            seen += crowd.run(100)
    # The schedules reach the interesting places. Without this an idle crowd would pass too.
    assert {"JOINED", "REJECTED", "LEFT", "DROPPED", "SKIPPED", "EXPIRED/TIME_UP", "EXPIRED/NO_DECISION", "CLOSED/FULL",
            "CLOSED/LINK_RENEWED", "CLOSED/LINK_CLOSED", "stop", "silence", "lock", "back"} <= set(seen), seen
