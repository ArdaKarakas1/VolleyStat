"""Joining through a link: the routes, and the shape of every answer about it (docs/API_V1.md, section 10; ADR-0120).

A captain makes an invite, a person opens it (resolve), claims a seat and polls the attempt until it is over. seats.py
decides who gets a seat, joinlive.py knows when a request arrived and what every pool looks like now. This module reads
the request, runs both in one transaction and shows the result.

The four requests of a person who joins (claim, ack, decision, leave) write in the order in which they reached the
server. They take their place in the line of writers on the event loop, so nothing before that may hop to a thread:
the session and the fields of the body are read in the transaction that the place belongs to. The two polls stay on the
event loop, and they read the database only when the memory of the server does not know the answer.

No answer names another person who waits or decides. The token and the code of an invite leave the server only in the
answer that makes it.
"""
from __future__ import annotations

import base64
import hashlib
import json
from dataclasses import dataclass
from typing import Annotated, Any, Callable, Literal

from fastapi import APIRouter, Body, Depends, Query, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel, ConfigDict, Field, StrictInt, ValidationError, WithJsonSchema

from . import access, accounts, links, seats
from .errors import fail
from .joinlive import JoinQueue
from .jointypes import AttemptView, Moment, Snapshot
from .seats import STARTER, SUBSTITUTE, Outcome

HOUR = 3600
# How many places a limit has, in how many seconds, and the scope that its 429 names. A wrong code of an account, a
# wrong code of anybody without a session, and a new invite of one team.
ACCOUNT_CODES = (10, HOUR, "ACCOUNT_CODE")
ANONYMOUS_CODES = (1000, 600, "CODE_GLOBAL")
NEW_INVITES = (30, HOUR, "INVITES")

# An attempt remembers the sessions that touched it by the start of their digest: enough to tell two phones of one
# person apart, and of no use to anybody who reads the database.
SESSION_PREFIX = 16

View = Annotated[str, Query(max_length=200, description="The `view` of the last answer. The server answers once it differs")]
Wait = Annotated[int, Query(ge=0, le=15, description="The longest wait in seconds")]


# --- what the requests give ---------------------------------------------------------------------------------

class ResolveInput(accounts.LinkReference):
    """A share link, and the version of the team's logo that the phone has already."""
    knownLogoVersion: StrictInt | None = Field(default=None, ge=0)


class ClaimInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # The schema is written out here, because documented() puts it into the document without its definitions.
    link: Annotated[accounts.LinkReference, WithJsonSchema(accounts.LinkReference.model_json_schema())]


class DecisionInput(BaseModel):
    """What the person chose, or TIMEOUT when the countdown of the phone ended."""
    model_config = ConfigDict(extra="forbid")

    decision: Literal["ACCEPT", "REJECT", "TIMEOUT"]


class NoInput(BaseModel):
    """A request without a field: no body, or an empty object."""
    model_config = ConfigDict(extra="forbid")


def documented(model: type[BaseModel]) -> Any:
    """The type of a body that the document describes and that FastAPI does not check: the worker does (checked), after
    it read the session. A request without a session gets its 401 first, as on every other route."""
    return Annotated[Any, WithJsonSchema(model.model_json_schema()), Body()]


# FastAPI takes a body with a default for an optional one.
BODY_REQUIRED = {"requestBody": {"required": True}}


def checked(model: type[BaseModel], body: Any) -> Any:
    """The fields of a body, or the 422 that FastAPI gives on the other routes."""
    if body is None and model is not NoInput:
        raise RequestValidationError([{"type": "missing", "loc": ("body",), "msg": "Field required", "input": None}])
    try:
        return model.model_validate({} if body is None else body, from_attributes=True)
    except ValidationError as refused:
        raise RequestValidationError([{**error, "loc": ("body", *error["loc"])} for error in refused.errors()]) from None


# --- finding and making a link -------------------------------------------------------------------------------

def find_link(db, link_key: links.LinkKey, limiter: accounts.Limiter, reference: accounts.LinkReference,
              user_id: str | None):
    """The link behind a token or a code, live or closed, for an account or for somebody without one (None).

    404 LINK_NOT_FOUND when no link of the last 30 days has it, 422 WRONG_LINK_KIND for a link that nobody joins by.
    A code is short enough to guess, so a wrong one counts, and too many get 429. The place is taken before the
    database is read and given back when a link has the code: guesses that arrive together cannot all pass a check
    that counts only the finished ones. A token cannot be guessed and meets no limit.
    """
    if reference.code is None:
        link = links.look_up(db, link_key, reference.token, None)
    else:
        name, (limit, window, scope) = (("code:anon:global", ANONYMOUS_CODES) if user_id is None
                                        else (f"code:user:{user_id}", ACCOUNT_CODES))
        at = accounts.now().timestamp()
        wait = limiter.reserve(name, limit, window, scope, at)
        if wait is not None:
            accounts.too_many(wait)
        wrong = False
        try:
            link = links.look_up(db, link_key, None, reference.code)
            wrong = link is None
        finally:
            if not wrong:
                limiter.release(name, at)
    if link is None:
        fail("LINK_NOT_FOUND", "No live link has this token or code", 404)
    if link["pool_id"] is None:
        fail("WRONG_LINK_KIND", "This link leads to no team and no open match to join", 422)
    return link


def end_invite(db, pool_id: str, reason: str, arrival: float) -> bool:
    """Close the live link of the pool when it has one. `arrival` is when the captain's request reached the server: a
    person who accepted before that joins."""
    link = links.live_of_pool(db, pool_id)
    if link is not None:
        links.close(db, link, reason, arrival)
    return link is not None


def new_invite(db, link_key: links.LinkKey, pool, created_by: str, arrival: float, now: float) -> tuple[str, str]:
    """Make the team's new invite in place of the live one, and return its token and its code."""
    end_invite(db, pool["id"], "RENEWED", arrival)
    return links.create(db, link_key, kind=links.TEAM_INVITE, pool_id=pool["id"], team_id=pool["team_id"], match_id=None,
                        created_by=created_by, now=now, expires_at=now + links.INVITE_DAYS * links.DAY_SECONDS)


# --- the answers ---------------------------------------------------------------------------------------------

def _milliseconds(seconds: float) -> int:
    return max(0, round(seconds * 1000))


def _arrived(arrival_monotonic: float, clock, now: float) -> dict[str, int]:
    """How long the request has been in the server, and the server's time. The phone counts from the moment it sent
    the request, so neither its own clock nor the way to the server moves its countdown."""
    return {"waitedMs": _milliseconds(clock.monotonic() - arrival_monotonic), "serverTime": _milliseconds(now)}


def seats_payload(snapshot: Snapshot) -> dict[str, dict[str, int]]:
    """The seats of each type: how many there are, who has one, and on how many somebody decides right now."""
    return {name: {"seats": snapshot.seats[seat], "taken": snapshot.holders[seat],
                   "left": snapshot.seats[seat] - snapshot.holders[seat], "deciding": snapshot.deciding[seat]}
            for name, seat in (("starter", STARTER), ("substitute", SUBSTITUTE))}


def _link_is_live(snapshot: Snapshot, attempt: AttemptView) -> bool:
    """Whether the link that the attempt came through is still open. A renewed link is another one."""
    return snapshot.link is not None and snapshot.link.state == "LIVE" and snapshot.link.token_hash == attempt.link_hash


def view_tag(snapshot: Snapshot, attempt: AttemptView) -> str:
    """What the person of the attempt sees, in one line. A waiting poll answers when it changes, so nothing stands in
    it that the screen does not show: a claim further back in the queue wakes nobody."""
    if attempt.state == "WAITING":
        left = "-".join(str(snapshot.seats[seat] - snapshot.holders[seat]) for seat in seats.SEAT_TYPES)
        return f"W.{snapshot.waiting.index(attempt.id)}.{left}.{'L' if _link_is_live(snapshot, attempt) else 'X'}"
    seat = "S" if attempt.seat == STARTER else "B"
    if attempt.state == "OFFERED":
        return f"O.{_milliseconds(attempt.offer_deadline)}.{seat}"
    if attempt.state == "HOLDING":
        return f"H.{_milliseconds(attempt.expires_at)}.{seat}"
    return f"C.{attempt.state}.{attempt.reason or '-'}"


def _outcome(attempt: AttemptView, session: str) -> dict[str, Any]:
    """How a closed attempt ended, as the phone of `session` tells it."""
    # Only these two ends had a deadline that an ACCEPT could meet.
    deadline = {"TIME_UP": attempt.expires_at, "NO_DECISION": attempt.grace_until}.get(attempt.reason)
    accepted = attempt.late_accept_at if deadline is not None else None
    outcome = {"decidedHere": None if attempt.decided_session is None else attempt.decided_session == session,
               "lateAccept": accepted is not None and accepted >= deadline,
               "acceptArrivedInTime": accepted is not None and accepted < deadline}
    if attempt.state == "SKIPPED":
        outcome["offerWindowS"] = round(attempt.offer_deadline - attempt.offered_at)
    return outcome


def attempt_payload(snapshot: Snapshot, attempt: AttemptView, session: str, arrival_monotonic: float,
                    clock) -> dict[str, Any]:
    """An attempt as its person sees it: the answer of a claim, an ack, a decision and a poll. `session` is the start
    of the digest of the asking session."""
    now, state = clock.time(), attempt.state
    return {
        "id": attempt.id, "state": state, "reason": attempt.reason, "seat": attempt.seat, "target": snapshot.target,
        "seats": seats_payload(snapshot),
        "queue": {"ahead": snapshot.waiting.index(attempt.id)} if state == "WAITING" else None,
        "offer": {"remainingMs": _milliseconds(attempt.offer_deadline - now)} if state == "OFFERED" else None,
        "decision": {"remainingMs": _milliseconds(attempt.expires_at - now)} if state == "HOLDING" else None,
        "outcome": _outcome(attempt, session) if attempt.closed_at is not None else None,
        "link": {"live": _link_is_live(snapshot, attempt)},
        "view": view_tag(snapshot, attempt), **_arrived(arrival_monotonic, clock, now),
    }


def _live_counts(snapshot: Snapshot) -> dict[str, Any]:
    link = snapshot.link
    return {"seats": {**seats_payload(snapshot), "waiting": len(snapshot.waiting)},
            "invite": None if link is None else {"state": link.state, "closedReason": link.reason,
                                                 "expiresAt": links.iso_time(link.expires_at)},
            "newJoins": snapshot.new_joins}


def live_tag(snapshot: Snapshot) -> str:
    """The captain's view in one line: it changes with every number and with the invite."""
    return hashlib.sha256(json.dumps(_live_counts(snapshot), sort_keys=True).encode()).hexdigest()[:16]


def live_payload(snapshot: Snapshot, arrival_monotonic: float, clock) -> dict[str, Any]:
    """The team as its captain watches it fill: numbers and the state of the invite, and no person."""
    return {**_live_counts(snapshot), "view": live_tag(snapshot), **_arrived(arrival_monotonic, clock, clock.time())}


def _availability(snapshot: Snapshot) -> str:
    """What a claim would meet now: a free seat (OPEN), nothing (FULL), or the queue."""
    free = any(snapshot.seats[seat] > snapshot.holders[seat] + snapshot.deciding[seat] for seat in seats.SEAT_TYPES)
    if free and not snapshot.waiting:
        return "OPEN"
    return "FULL" if not free and not sum(snapshot.deciding.values()) else "QUEUE"


def resolve_payload(db, link, user_id: str | None, snapshot: Snapshot | None,
                    known_logo_version: int | None) -> dict[str, Any]:
    """What a live link leads to. Without an account (user_id None) it says only what the message with the link says
    anyway: the team's name, tag and small logo, and of an open match nothing but that it is one."""
    team = db.execute("SELECT id, name, tag, logo_small, logo_version FROM teams WHERE id=?", (link["team_id"],)).fetchone()
    shown = None
    if team is not None:
        version, small = team["logo_version"], team["logo_small"]
        shown = {"name": team["name"], "tag": team["tag"], "logo": None if small is None else {
            "version": version, "small": None if version == known_logo_version else base64.b64encode(small).decode()}}
    if user_id is None:
        return {"kind": link["kind"], "signup": True, **({} if shown is None else {"team": shown})}
    target = snapshot.target
    if shown is not None:
        target = {**target, "team": {"id": team["id"], **shown, "schedule": target["team"]["schedule"]}}
    mine = next((attempt for attempt in snapshot.attempts.values()
                 if attempt.user_id == user_id and attempt.closed_at is None), None)
    here = (link["pool_id"], user_id)
    return {
        "kind": link["kind"], "expiresAt": links.iso_time(link["expires_at"]), "target": target,
        "seats": seats_payload(snapshot), "availability": _availability(snapshot),
        "me": {"member": db.execute("SELECT 1 FROM pool_holders WHERE pool_id=? AND user_id=?", here).fetchone() is not None,
               "blocked": db.execute("SELECT 1 FROM pool_blocks WHERE pool_id=? AND user_id=?", here).fetchone() is not None,
               "attempt": None if mine is None else {"id": mine.id, "state": mine.state}},
    }


# --- the routes ----------------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Viewer:
    """The account behind a poll, and the digest of its session. The access checks ask a caller for its id only."""
    id: str
    token_hash: str


def own_attempt(db, attempt_id: str, user_id: str):
    """The row of the account's own attempt, or 404, or 403 for an attempt of another account."""
    attempt = seats.find_attempt(db, attempt_id)
    if attempt is None:
        fail("ATTEMPT_NOT_FOUND", "Attempt does not exist", 404)
    _refuse_others(attempt["user_id"], user_id)
    return attempt


def _refuse_others(owner_id: str, user_id: str) -> None:
    if owner_id != user_id:
        fail("NOT_YOUR_ATTEMPT", "This attempt belongs to another account", 403)


def router(connect, current_user: Callable[..., accounts.Caller], limiter: accounts.Limiter, queue: JoinQueue,
           link_key: links.LinkKey) -> APIRouter:
    """The routes of joining. `limiter` is the app's one limiter, `queue` the live side of every pool."""
    routes = APIRouter()
    clock, sessions = queue.clock, queue.sessions

    # --- who asks -----------------------------------------------------------------------------------------

    def remember(session: str, user, generation: int | None = None) -> None:
        """Let the next polls of the session do without the database."""
        ends_at = min(accounts.parse_time(user["expires_at"]),
                      accounts.parse_time(user["last_used_at"]) + accounts.SESSION_IDLE)
        sessions.put(session, user["id"], ends_at.timestamp(), clock.time(), generation)

    def read_session(session: str) -> str:
        generation = sessions.generation()
        user = accounts.signed_in(connect, session, accounts.now())
        remember(session, user, generation)
        return user["id"]

    async def account_of(session: str) -> str:
        """The account of a live session, or 401."""
        return sessions.get(session, clock.time()) or await run_in_threadpool(read_session, session)

    async def viewer(session: str = Depends(accounts.session_key)) -> Viewer:
        # A dependency, so that a poll without a live session gets 401 before its query is checked.
        return Viewer(await account_of(session), session)

    def visitor(request: Request) -> str | None:
        """The account behind a request that needs none. A session that ended gets 401: the phone has to learn it.

        The header is read by hand, because a security parameter would mark the route as one that needs a session.
        """
        if not request.headers.get("authorization"):
            return None
        token = accounts.bearer_token(request)
        if token is None:
            accounts.not_signed_in()
        return accounts.signed_in(connect, accounts.digest(token), accounts.now())["id"]

    # --- writing in the order of arrival --------------------------------------------------------------------

    async def in_order(request: Request, session: str, model: type[BaseModel] | None, body: Any,
                       work: Callable[..., tuple[Outcome, Snapshot]]) -> tuple[int, dict[str, Any]]:
        """Run work(db, user_id, fields, arrival) in one transaction at the request's place in the line. Returns the
        status, and the attempt as that transaction left it. A refusal that closed the attempt comes back from `work` as
        an outcome and is raised after the commit, so its writes stay."""
        state = request.scope["state"]

        def write(ticket) -> tuple[Outcome, Snapshot]:
            if sessions.get(session, clock.time()) is None:
                # A made-up token leaves the line here, before it holds up a writer.
                with connect() as db:
                    accounts.still_signed_in(db, session, accounts.now())
            with connect(write=True, ticket=ticket) as db:
                user = accounts.session_in(db, session, accounts.now())
                fields = None if model is None else checked(model, body)
                result = work(db, user["id"], fields, state["arrival"])
                db.after_commit.append(lambda: remember(session, user))
                return result

        outcome, snapshot = await queue.run_in_order(write)
        if outcome.code is not None:
            fail(outcome.code, outcome.message, outcome.status, **outcome.details)
        return outcome.status, attempt_payload(snapshot, snapshot.attempts[outcome.attempt_id], session[:SESSION_PREFIX],
                                               state["arrival_monotonic"], clock)

    def finished(db, pool_id: str, moment: Moment, outcome: Outcome) -> Snapshot:
        """End the write: settle the pool, publish it when it changed, and return the state the answer shows."""
        snapshot = queue.finish(db, pool_id, moment, outcome.changed) or queue.known(pool_id)
        if snapshot is None or outcome.attempt_id not in snapshot.attempts:
            # After a restart nobody published the pool yet, and an old attempt gives way to a newer one of the same
            # person. This state is for the one answer. It is not published.
            snapshot = seats.snapshot(db, pool_id, moment.now, queue.settings.keep_closed, outcome.attempt_id)
        return snapshot

    async def on_attempt(request: Request, attempt_id: str, session: str, model: type[BaseModel] | None, body: Any,
                         act: Callable[..., Outcome]) -> dict[str, Any]:
        """act(db, attempt, fields, arrival, moment) on an attempt of the caller."""
        def work(db, user_id, fields, arrived):
            attempt = own_attempt(db, attempt_id, user_id)
            moment = queue.moment(own=request.scope["state"]["entry"])
            outcome = act(db, attempt, fields, min(arrived, moment.now), moment)
            return outcome, finished(db, attempt["pool_id"], moment, outcome)

        _status, answer = await in_order(request, session, model, body, work)
        return answer

    # --- the link -------------------------------------------------------------------------------------------

    @routes.post("/v1/links/resolve")
    def resolve(payload: ResolveInput, user_id: str | None = Depends(visitor)):
        """What a link or a code leads to. Without a session the answer holds the name, the tag and the small logo of
        the team. It writes nothing: opening a link takes no place in the queue."""
        with connect() as db:
            link = find_link(db, link_key, limiter, payload, user_id)
            now = clock.time()
            links.refuse_unless_live(db, link, now)
            snapshot = None
            if user_id is not None:
                snapshot = queue.known(link["pool_id"]) or seats.snapshot(db, link["pool_id"], now)
            return resolve_payload(db, link, user_id, snapshot, payload.knownLogoVersion)

    def pool_of(db, team_id: str):
        return db.execute("SELECT * FROM seat_pools WHERE team_id=?", (team_id,)).fetchone()

    @routes.get("/v1/teams/{team_id}/invite")
    def get_invite(team_id: str, caller: accounts.Caller = Depends(current_user)):
        """The state of the team's newest invite, without its token and its code (captain)."""
        with connect() as db:
            access.require_captain(db, caller, team_id)
            pool, now = pool_of(db, team_id), clock.time()
            invite = links.invite_payload(db, pool["id"], seats_payload(seats.snapshot(db, pool["id"], now)), now)
        if invite is None:
            fail("INVITE_NOT_FOUND", "The team never had an invite", 404)
        return invite

    @routes.post("/v1/teams/{team_id}/invite", status_code=201)
    def post_invite(team_id: str, request: Request, payload: NoInput | None = None,
                    caller: accounts.Caller = Depends(current_user)):
        """Make a new invite and close the live one as RENEWED (captain). Only this answer holds its token and its code.

        Everybody who came through the old invite and has not joined yet loses the place with it. A person whose ACCEPT
        reached the server before this request still joins.
        """
        name = f"invite:team:{team_id}"
        taken_at = None
        try:
            with connect(write=True) as db:
                access.session_user(db, caller)
                team, _mine = access.require_captain(db, caller, team_id)
                pool = pool_of(db, team_id)
                if sum(seats.holders_by_type(db, pool["id"]).values()) >= pool["starter_seats"] + pool["substitute_seats"]:
                    fail("SEATS_FULL", "Every seat is taken", 409, kind=links.TEAM_INVITE, teamName=team["name"])
                # Every invite leaves a tombstone of 30 days, so a client in a loop must not make them without end. Last
                # of the checks: a refused request takes no place.
                at, (limit, window, scope) = accounts.now().timestamp(), NEW_INVITES
                wait = limiter.reserve(name, limit, window, scope, at)
                if wait is not None:
                    accounts.too_many(wait)
                taken_at = at
                moment = queue.moment()
                secrets = new_invite(db, link_key, pool, caller.id, min(request.scope["state"]["arrival"], moment.now),
                                     moment.now)
                snapshot = queue.finish(db, pool["id"], moment)
                return links.invite_payload(db, pool["id"], seats_payload(snapshot), moment.now, secrets)
        except BaseException:
            if taken_at is not None:
                limiter.release(name, taken_at)
            raise

    @routes.delete("/v1/teams/{team_id}/invite", status_code=204)
    def delete_invite(team_id: str, request: Request, caller: accounts.Caller = Depends(current_user)):
        """Close the live invite (captain). A team without one answers the same."""
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require_captain(db, caller, team_id)
            pool, moment = pool_of(db, team_id), queue.moment()
            ended = end_invite(db, pool["id"], "CLOSED", min(request.scope["state"]["arrival"], moment.now))
            queue.finish(db, pool["id"], moment, ended)

    # --- the attempt ---------------------------------------------------------------------------------------

    @routes.post("/v1/join-attempts", responses={201: {"description": "A new attempt was opened"}},
                 openapi_extra=BODY_REQUIRED)
    async def claim(request: Request, response: Response, session: str = Depends(accounts.session_key),
                    body: documented(ClaimInput) = None):
        """Take a free seat to decide on, or a place in the queue. A person with an open attempt here gets that one
        back with 200, on every phone."""
        def work(db, user_id, fields, arrived):
            if not queue.within_rate(("claim", user_id)):
                accounts.too_many((1, "RATE"))
            reference = fields.link
            pool_id = find_link(db, link_key, limiter, reference, user_id)["pool_id"]
            moment = queue.moment()
            seats.settle(db, pool_id, moment)
            # Read again: the settle can have closed the link.
            link = links.look_up(db, link_key, reference.token, reference.code)
            pool = db.execute("SELECT * FROM seat_pools WHERE id=?", (pool_id,)).fetchone()
            outcome = seats.claim(db, pool, link, user_id, session[:SESSION_PREFIX], min(arrived, moment.now), moment)
            snapshot = finished(db, pool_id, moment, outcome)
            if outcome.status == 200 and snapshot.attempts[outcome.attempt_id].state == "WAITING":
                # The person is there, so the place in the queue stays.
                db.after_commit.append(lambda: queue.heartbeat(outcome.attempt_id, arrived))
            return outcome, snapshot

        response.status_code, answer = await in_order(request, session, ClaimInput, body, work)
        return answer

    @routes.post("/v1/join-attempts/{attempt_id}/ack")
    async def acknowledge(attempt_id: str, request: Request, session: str = Depends(accounts.session_key),
                          body: documented(NoInput) = None):
        """The phone shows the offered seat: the ten seconds to decide begin."""
        return await on_attempt(request, attempt_id, session, NoInput, body,
                                lambda db, attempt, _fields, arrival, moment: seats.acknowledge(db, attempt, arrival, moment))

    @routes.post("/v1/join-attempts/{attempt_id}/decision", openapi_extra=BODY_REQUIRED)
    async def decide(attempt_id: str, request: Request, session: str = Depends(accounts.session_key),
                     body: documented(DecisionInput) = None):
        """Accept or reject the seat, or report that the countdown of the phone ended. The moment at which the request
        reached the server counts, however long it waits here."""
        return await on_attempt(request, attempt_id, session, DecisionInput, body,
                                lambda db, attempt, fields, arrival, moment: seats.decide(
                                    db, attempt, fields.decision, session[:SESSION_PREFIX], arrival, moment))

    @routes.delete("/v1/join-attempts/{attempt_id}", status_code=204)
    async def leave(attempt_id: str, request: Request, session: str = Depends(accounts.session_key)):
        """Leave the queue, or give the seat back. A closed attempt answers the same."""
        await on_attempt(request, attempt_id, session, None, None,
                         lambda db, attempt, _fields, arrival, moment: Outcome(
                             204, attempt["id"], seats.leave(db, attempt, session[:SESSION_PREFIX], arrival, moment)))

    # --- the polls -----------------------------------------------------------------------------------------

    def read_pool(db, pool_id: str) -> Snapshot | None:
        """The state of a pool from the database, for the first poll after a start of the server and for the others
        after it."""
        snapshot = seats.snapshot(db, pool_id, clock.time(), queue.settings.keep_closed)
        if snapshot is not None:
            queue.offer_read(snapshot)
        return snapshot

    def read_attempt(attempt_id: str, user_id: str) -> Snapshot:
        with connect() as db:
            pool_id = own_attempt(db, attempt_id, user_id)["pool_id"]
            snapshot = read_pool(db, pool_id)
            if attempt_id not in snapshot.attempts:
                snapshot = seats.snapshot(db, pool_id, clock.time(), queue.settings.keep_closed, attempt_id)
            return snapshot

    def read_live(team_id: str, captain: Viewer) -> Snapshot:
        with connect() as db:
            access.require_captain(db, captain, team_id)
            return read_pool(db, pool_of(db, team_id)["id"])

    def limited(answer: dict[str, Any], response: Response) -> dict[str, Any]:
        """The answer of a poll that had to go although nothing changed: the phone asks again a second later."""
        response.headers["Retry-After"] = "1"
        return {**answer, "pollLimited": True}

    @routes.get("/v1/join-attempts/{attempt_id}")
    async def get_attempt(attempt_id: str, request: Request, response: Response, asking: Viewer = Depends(viewer),
                          view: View = "", wait: Wait = 15):
        """The attempt, once it looks different from `view` or `wait` seconds passed. Every poll of a waiting person
        keeps the place in the queue, also one that the server answers at once."""
        state = request.scope["state"]
        known = queue.attempt(attempt_id)
        snapshot = known[0] if known is not None else await run_in_threadpool(read_attempt, attempt_id, asking.id)
        attempt, over_limit = snapshot.attempts[attempt_id], False
        _refuse_others(attempt.user_id, asking.id)
        if attempt.closed_at is None:
            if attempt.state == "WAITING":
                queue.heartbeat(attempt_id, state["arrival"])

            def seen(present: Snapshot) -> str | None:
                own = present.attempts.get(attempt_id)
                return None if own is None else view_tag(present, own)

            snapshot, over_limit = await queue.watch(snapshot.pool_id, asking.id, (attempt_id, asking.token_hash), seen,
                                                     view, wait)
            # The session can have ended during the wait.
            await account_of(asking.token_hash)
            if snapshot is None or attempt_id not in snapshot.attempts:
                snapshot = await run_in_threadpool(read_attempt, attempt_id, asking.id)
            attempt = snapshot.attempts[attempt_id]
        answer = attempt_payload(snapshot, attempt, asking.token_hash[:SESSION_PREFIX], state["arrival_monotonic"], clock)
        return limited(answer, response) if over_limit else answer

    @routes.get("/v1/teams/{team_id}/live")
    async def get_live(team_id: str, request: Request, response: Response, asking: Viewer = Depends(viewer),
                       view: View = "", wait: Wait = 15):
        """The team as it fills, once it looks different from `view` or `wait` seconds passed (captain)."""
        def seen(present: Snapshot) -> str | None:
            # A new captain ends the poll of the former one at once.
            return live_tag(present) if present.captain_id == asking.id else None

        snapshot = queue.pool_of_team(team_id)
        if snapshot is None or seen(snapshot) is None:
            snapshot = await run_in_threadpool(read_live, team_id, asking)
        snapshot, over_limit = await queue.watch(snapshot.pool_id, asking.id, (f"live:{team_id}", asking.token_hash), seen,
                                                 view, wait)
        await account_of(asking.token_hash)
        if snapshot is None or seen(snapshot) is None:
            snapshot = await run_in_threadpool(read_live, team_id, asking)
        answer = live_payload(snapshot, request.scope["state"]["arrival_monotonic"], clock)
        return limited(answer, response) if over_limit else answer

    return routes
