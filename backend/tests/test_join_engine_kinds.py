"""The two kinds of pool, a team and an open match, go through one join engine (app/seats.py).

test_join_state_machine.py shows the rules of the queue on a team. The tests here show that an open match gives the
same states, and what little differs. Every person, team and match is made up by the tests.
"""
from collections import Counter

import pytest

from app import accounts, links, seats, teams
from tests.helpers import (
    as_account, claim, create_team, execute, rows, seed_link, seed_open_match, serve, session_for, user_id_of,
)
from tests.test_join_state_machine import (  # noqa: F401  (bench is a fixture)
    JOINING, START, bench, last_seat, refused, walk_to_the_last_seat, walk_to_the_next_decider)
from tests.test_match_delete import PASSWORD, cheap_hashing, delete_account  # noqa: F401  (cheap_hashing is a fixture)


def players(bench):
    return bench.rows("SELECT * FROM open_match_players WHERE match_id=? ORDER BY rowid", bench.pool_row()["match_id"])


def sides(bench, seat):
    """The user ids of each side's players of this seat type, in the order they joined."""
    return {side: [row["user_id"] for row in players(bench) if (row["seat"], row["proposed_side"]) == (seat, side)]
            for side in "AB"}


def test_the_view_counts_the_holders_of_both_kinds(bench):
    team = bench.team(starters=3, substitutes=1)
    match = bench.open_match(starters=5, substitutes=2)
    bare = bench.team(starters=0, link=False)
    assert (bench.holders(team), bench.holders(match), bench.holders(bare)) == ((3, 1), (5, 2), (0, 1))
    assert bench.holders("kimse") == (0, 0)
    for pool, (starters, holders) in {team: (6, (3, 1)), match: (12, (5, 2))}.items():
        shot = bench.snapshot(pool)
        assert (shot.seats["STARTER"], tuple(shot.holders.values())) == (starters, holders)


def test_walk_two_gives_the_states_of_walk_one(bench):
    """An open match of 12 + 2: thirteen have a seat, one decides on the last one and the next people wait. The steps
    are those of the team's walk, with the same times and the same states."""
    people = [f"P{index}" for index in range(1, 18)]
    bench.open_match(people=people)
    walk_to_the_next_decider(bench, *walk_to_the_last_seat(bench, people[:16]))
    bench.t = 10.1
    assert bench.decide("P14", "ACCEPT").status == 200
    bench.show("8", "P14 taps Katıl at 10, and it arrives at 10.1")
    assert bench.states("P14", "P15", "P16") == ["JOINED SUBSTITUTE", "CLOSED/FULL", "CLOSED/FULL"]
    assert bench.holders() == (12, 2) and bench.link()["closed_reason"] == "FULL"
    with refused(410, "LINK_CLOSED", reason="FULL", kind="OPEN_MATCH", matchDayPassed=False):
        bench.claim("P17")
    # The server proposes a side to each player in the order they joined.
    organiser = players(bench)[0]["user_id"]
    assert sides(bench, "STARTER") == {"A": [organiser, "P2", "P4", "P6", "P8", "P10"],
                                       "B": ["P1", "P3", "P5", "P7", "P9", "P11"]}
    assert sides(bench, "SUBSTITUTE") == {"A": ["P12"], "B": ["P14"]}


@pytest.mark.parametrize("variant", ["raise", "leave"])
def test_walk_two_when_a_seat_comes_free_before_the_decision(bench, variant):
    people = [f"P{index}" for index in range(1, 17)]
    bench.open_match(people=people)
    walk_to_the_last_seat(bench, people)
    bench.t = 5.5
    if variant == "raise":
        assert bench.seats(3, upper=12) is True
        bench.show("6'", "the organiser raises the substitute seats to 3")
    else:
        bench.remove("P4")
        bench.show("6''", "P4, a starter, leaves the match")
    seat = "SUBSTITUTE" if variant == "raise" else "STARTER"
    assert bench.states("P13", "P14", "P15", "P16") == ["HOLDING SUBSTITUTE", f"OFFERED {seat}", "WAITING", "WAITING"]
    assert bench.at("P14", "offer_deadline") == 13.5 and bench.at("P13", "expires_at", "due_at") == (10.0, 12.0)


def test_the_two_kinds_differ_in_limit_starter_count_and_holder_table_only(bench):
    assert set(seats.KINDS) == {"TEAM", "OPEN_MATCH"}
    team, match = seats.KINDS["TEAM"], seats.KINDS["OPEN_MATCH"]
    assert (team.link_kind, team.substitutes_max, team.limit_code, team.limit_details()) == (
        "TEAM_INVITE", 6, "TEAM_LIMIT_REACHED", {"scope": "MEMBER", "limit": 20})
    assert (match.link_kind, match.substitutes_max, match.limit_code, match.limit_details()) == (
        "OPEN_MATCH", 12, "OPEN_MATCH_LIMIT", {"scope": "JOINED", "limit": 10})
    # The routes of a team use the same two numbers.
    assert (teams.MEMBER_LIMIT, teams.SUBSTITUTES_MAX) == (team.limit, team.substitutes_max)

    def script(prefix):
        """A bit of everything. Returns the attempts and the published state without the ids."""
        a, b, c, d, e = (f"{prefix} {name}" for name in ("Ada", "Efe", "Ela", "Can", "Su"))
        for bench.t, who in enumerate((a, b, c, d, e)):
            bench.claim(who)
        bench.claim(b, session="tablet")
        bench.seats(3)
        bench.t = 5.5
        bench.ack(b)
        bench.decide(a, "REJECT")
        bench.leave(d)
        bench.t = 13.5
        bench.tick()
        bench.t = 14.0
        bench.decide(b, "ACCEPT")
        bench.ack(e)
        bench.t = 24.5
        bench.decide(e, "TIMEOUT")
        shot = bench.snapshot()
        plain = [{**{name: value for name, value in row.items() if name not in ("id", "pool_id", "link_hash")},
                  "user_id": row["user_id"].removeprefix(prefix)}
                 for row in bench.rows("SELECT * FROM join_attempts WHERE pool_id=? ORDER BY queue_no", bench.pool)]
        return plain, (shot.version, shot.deciding, len(shot.waiting), len(shot.attempts), shot.link.state,
                       shot.holders["SUBSTITUTE"], shot.seats["SUBSTITUTE"])

    names = [f"{prefix} {name}" for prefix in ("Takım", "Maç") for name in ("Ada", "Efe", "Ela", "Can", "Su")]
    bench.team(starters=6, substitutes=1, people=names)
    first = script("Takım")
    bench.open_match(starters=12, substitutes=1)
    second = script("Maç")
    assert first == second
    assert Counter(row["state"] for row in first[0]) == {"REJECTED": 1, "JOINED": 1, "SKIPPED": 1, "LEFT": 1, "EXPIRED": 1}


def test_the_open_match_limit_counts_ten_matches_of_today_or_later(bench):
    """Nine days from today on, one cancelled match and one of yesterday: there is room for one more."""
    here = bench.open_match(people=("Ada",))
    for played_on in [f"2026-11-{day}" for day in range(17, 26)] + ["2026-11-16", "2026-11-30"]:
        bench.open_match(starters=2, link=False, played_on=played_on)
        bench.execute("INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                      " VALUES(?,'Ada','STARTER','A',?)", bench.pool_row()["match_id"], JOINING)
    bench.execute("UPDATE open_matches SET cancelled_at=? WHERE match_id=?", JOINING, bench.pool_row()["match_id"])
    bench.pool = here
    assert bench.claim("Ada").status == 201
    # The tenth comes while Ada decides: the seat goes on.
    bench.execute("UPDATE open_matches SET cancelled_at=NULL")
    outcome = bench.decide("Ada", "ACCEPT")
    assert (outcome.status, outcome.code, outcome.details) == (409, "OPEN_MATCH_LIMIT", {"scope": "JOINED", "limit": 10})
    assert bench.state("Ada") == "CLOSED/LIMIT STARTER"
    with refused(409, "OPEN_MATCH_LIMIT", scope="JOINED", limit=10):
        bench.claim("Ada")
    # The day ends at midnight in Türkiye, three hours before it does in UTC.
    bench.t = 9 * 3600.0 - 1
    with refused(409, "OPEN_MATCH_LIMIT", scope="JOINED", limit=10):
        bench.claim("Ada")
    bench.t = 9 * 3600.0
    assert bench.claim("Ada").status == 201


def test_a_person_without_a_team_joins_an_open_match(bench):
    bench.open_match(starters=3, people=("Ada",))
    match_id = bench.pool_row()["match_id"]
    bench.claim("Ada")
    bench.t = 4.0
    assert bench.decide("Ada", "ACCEPT").status == 200 and bench.state("Ada") == "JOINED STARTER"
    assert players(bench)[-1] == {"match_id": match_id, "user_id": "Ada", "seat": "STARTER", "jersey": None,
                                  "proposed_side": "B", "joined_at": links.iso_time(START + 4.0)}
    assert bench.rows("SELECT * FROM memberships") == [] and bench.holders() == (4, 0)
    with refused(409, "ALREADY_MEMBER", kind="OPEN_MATCH", matchId=match_id):
        bench.claim("Ada")


def test_the_refusals_of_an_open_match_name_no_team(bench):
    bench.open_match(starters=12, substitutes=2, people=("Ada",))
    with refused(409, "SEATS_FULL", kind="OPEN_MATCH"), bench.write() as db:
        seats.claim(db, bench.row(db, "seat_pools", bench.pool), bench.link(db=db), "Ada", "telefon", START, bench.moment())
    with refused(422, "NOT_A_PLAYER", userId="Ada"):
        bench.seats(2, ("Ada", "STARTER"), upper=12)
    with refused(422, "SEATS_INVALID", reason="SUBSTITUTES_RANGE"):
        bench.seats(13, upper=12)
    assert bench.seats(12, upper=12) is True


def test_the_target_of_an_open_match_names_what_its_players_see(bench):
    bench.open_match(starters=1)
    match_id, organiser = bench.pool_row()["match_id"], players(bench)[0]["user_id"]
    shot = bench.snapshot()
    expected = {"id": match_id, "name": None, "organiserName": organiser, "playedOn": "2026-11-22", "startTime": None,
                "venue": "Moda Spor Salonu"}
    assert shot.target == {"kind": "OPEN_MATCH", "poolId": bench.pool, "openMatch": expected}
    assert (shot.kind, shot.team_id, shot.captain_id, shot.new_joins) == ("OPEN_MATCH", None, None, None)
    bench.execute("UPDATE matches SET name='Pazar Maçı' WHERE id=?", match_id)
    bench.execute("DELETE FROM users WHERE id=?", organiser)
    assert bench.snapshot().target["openMatch"] == {**expected, "name": "Pazar Maçı", "organiserName": None}


def test_the_proposed_side_fills_the_smaller_side(bench):
    names = [f"P{index}" for index in range(1, 5)]
    bench.open_match(starters=11, substitutes=0, people=names)
    bench.claim("P1")
    bench.decide("P1", "ACCEPT")
    # The substitutes are counted by themselves: they start with A again.
    for who in ("P2", "P3"):
        bench.claim(who)
        bench.decide(who, "ACCEPT")
    side = lambda: {row["user_id"]: row["proposed_side"] for row in players(bench)}
    before = side()
    assert (before["P1"], before["P2"], before["P3"]) == ("B", "A", "B")
    # Two starters of A leave. Nobody else changes the side, and the next two people fill the gap.
    gone = sides(bench, "STARTER")["A"][1:3]
    for who in gone:
        bench.remove(who)
    assert side() == {who: where for who, where in before.items() if who not in gone}
    # P3, a substitute of B, becomes a starter: A has four of them and B has six.
    assert bench.seats(2, ("P3", "STARTER"), upper=12) is True
    assert side() == {**{who: where for who, where in before.items() if who not in gone}, "P3": "A"}
    # The same change again moves nobody.
    before = side()
    assert bench.seats(2, ("P3", "STARTER"), ("P2", "SUBSTITUTE"), upper=12) is False and side() == before


def test_a_swap_of_many_never_gives_a_side_more_than_six_of_a_type(bench):
    """12 + 12 players, six of each type on each side. Two starters of A and two substitutes of B change places."""
    bench.open_match(starters=12, substitutes=12, substitute_seats=12, link=False)
    down, up = sides(bench, "STARTER")["A"][1:3], sides(bench, "SUBSTITUTE")["B"][:2]
    before = {row["user_id"]: row["proposed_side"] for row in players(bench)}
    assert bench.seats(12, *((who, "SUBSTITUTE") for who in down), *((who, "STARTER") for who in up), upper=12)
    assert {seat: {side: len(who) for side, who in sides(bench, seat).items()} for seat in seats.SEAT_TYPES} == {
        "STARTER": {"A": 6, "B": 6}, "SUBSTITUTE": {"A": 6, "B": 6}}
    after = {row["user_id"]: row["proposed_side"] for row in players(bench)}
    assert {who for who in after if after[who] != before[who]} == {*down, *up}


@pytest.mark.parametrize("ended, reason", [("CANCELLED", "MATCH_CANCELLED"), ("PLAYED", "MATCH_PLAYED"),
                                           ("ORGANISER_GONE", "ORGANISER_GONE")])
def test_played_and_organiser_gone_close_attempts_like_cancelled(bench, ended, reason):
    people = ("Ada", "Efe", "Ela", "Can")
    bench.open_match(starters=11, substitutes=1, people=people)
    for who in people:
        bench.claim(who)
    bench.decide("Efe", "REJECT")
    assert bench.states("Ada", "Ela", "Can") == ["HOLDING STARTER", "OFFERED SUBSTITUTE", "WAITING"]
    bench.t = 3.0
    bench.close_link(ended, arrivals={"Ada": (2.9,)})
    assert bench.states("Ada", "Ela", "Can") == ["HOLDING STARTER", f"CLOSED/{reason} SUBSTITUTE", f"CLOSED/{reason}"]
    # Ada tapped before the end, so Ada still joins. Without that tap Ada's hold ends like the others.
    bench.t = 3.2
    outcome = bench.decide("Ada", "ACCEPT", arrival=3.1)
    assert (outcome.status, outcome.details["reason"]) == (409, reason) and bench.state("Ada") == f"CLOSED/{reason} STARTER"
    with refused(410, "LINK_CLOSED", reason=ended, kind="OPEN_MATCH", matchDayPassed=False):
        bench.claim("Can")


# --- through the routes ---------------------------------------------------------------------------------------

@pytest.mark.parametrize("seat", ["STARTER", "SUBSTITUTE"])
def test_a_player_who_deletes_the_account_frees_the_seat_for_the_queue(storage, fake_clock, cheap_hashing, seat):
    """No route lets a player leave an open match yet. The end of the account reaches the match all the same: the seat
    goes to the first person who waits, in the transaction of the deletion."""
    with serve(storage, "none", clock=fake_clock) as client:
        match = seed_open_match(storage, "test.duzenleyen", substitutes=2)
        token = seed_link(storage, match["pool_id"], created_by=match["organiser_id"])["token"]
        # Twelve starters with the organiser and one substitute, so one seat of a substitute is free.
        session_for(storage, "test.giden", password=PASSWORD)
        other = "SUBSTITUTE" if seat == "STARTER" else "STARTER"
        for number, taken in enumerate([seat, other] + ["STARTER"] * 10):
            username = f"test.oyuncu{number}" if number else "test.giden"
            session_for(storage, username)
            execute(storage, "INSERT INTO open_match_players(match_id, user_id, seat, proposed_side, joined_at)"
                             " VALUES(?,?,?,?,?)", match["match_id"], user_id_of(storage, username), taken,
                    "BA"[number % 2], accounts.iso(accounts.now()))
        people = [as_account(client, storage, username) for username in ("test.bir", "test.iki", "test.uc")]
        urls = [f"/v1/join-attempts/{claim(person, token).json()['id']}" for person in people]

        def shown():
            answers = [person.get(url).json() for person, url in zip(people, urls)]
            return [(answer["state"], answer["seat"], answer["queue"]) for answer in answers]

        deciding = ("HOLDING", "SUBSTITUTE", None)
        assert shown() == [deciding, ("WAITING", None, {"ahead": 0}), ("WAITING", None, {"ahead": 1})]
        gone = user_id_of(storage, "test.giden")
        assert delete_account(as_account(client, storage, "test.giden")).status_code == 204
        assert shown() == [deciding, ("OFFERED", seat, None), ("WAITING", None, {"ahead": 0})]
        assert people[1].post(f"{urls[1]}/ack").json()["state"] == "HOLDING"
        assert people[1].post(f"{urls[1]}/decision", json={"decision": "ACCEPT"}).json()["state"] == "JOINED"
        players_now = {row["user_id"]: row["seat"] for row in rows(storage, "SELECT user_id, seat FROM open_match_players")}
        assert len(players_now) == 13 and gone not in players_now
        assert players_now[user_id_of(storage, "test.iki")] == seat


class Organised:
    """An open match with a link, and a person who decides on a seat of it. The organiser may have a seat or not."""

    def __init__(self, client, storage, plays=True):
        self.client, self.storage = client, storage
        self.organiser = as_account(client, storage, "test.duzenleyen")
        execute(storage, "UPDATE users SET password_hash=?", accounts.hash_password(PASSWORD))
        self.match = seed_open_match(storage, "test.duzenleyen")
        if not plays:
            execute(storage, "DELETE FROM open_match_players")
        self.token = seed_link(storage, self.match["pool_id"], created_by=self.match["organiser_id"])["token"]
        self.player = as_account(client, storage, "test.bir")
        self.url = f"/v1/join-attempts/{claim(self.player, self.token).json()['id']}"

    def names(self) -> list[str | None]:
        """Whose match it is, for the person who decides and for somebody who opens the link."""
        answers = (self.player.get(self.url),
                   as_account(self.client, self.storage, "test.iki").post("/v1/links/resolve", json={"token": self.token}))
        return [answer.json()["target"]["openMatch"]["organiserName"] for answer in answers]

    def version(self) -> int:
        return rows(self.storage, "SELECT queue_version FROM seat_pools WHERE id=?", self.match["pool_id"])[0]["queue_version"]


@pytest.mark.parametrize("plays", [True, False])
def test_the_name_of_an_organiser_who_deletes_the_account_leaves_every_answer(storage, fake_clock, cheap_hashing, plays):
    """The answers come from memory, so the name has to go from there too, also when the organiser has no seat."""
    with serve(storage, "none", clock=fake_clock) as client:
        opened = Organised(client, storage, plays)
        assert opened.names() == ["Test test.duzenleyen"] * 2
        assert delete_account(opened.organiser).status_code == 204
        assert opened.names() == [None, None]


def test_a_new_name_of_an_organiser_shows_in_the_next_answer(storage, fake_clock, cheap_hashing):
    with serve(storage, "none", clock=fake_clock) as client:
        opened = Organised(client, storage)
        team = create_team(opened.organiser)
        assert opened.names() == ["Test test.duzenleyen"] * 2

        def rename(person, name):
            before = opened.version()
            assert person.put("/v1/me/display-name", json={"displayName": name}).status_code == 200
            return opened.version() - before

        assert rename(opened.organiser, "Yeni Ad") == 1
        assert opened.names() == ["Yeni Ad"] * 2
        # The same name again is no change, and the names of the players stand in no answer about a seat.
        assert rename(opened.organiser, "Yeni Ad") == rename(opened.player, "Başka Ad") == 0
        assert opened.names() == ["Yeni Ad"] * 2
        # A team shows its own name to the people who join, so its pool stays as it is.
        assert rows(storage, "SELECT queue_version FROM seat_pools WHERE id=?", team["poolId"]) == [{"queue_version": 0}]
