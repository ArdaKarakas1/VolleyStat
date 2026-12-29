"""VolleyStat local-only development API; no trained AI is connected."""
from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import time
from contextlib import asynccontextmanager
from datetime import date
from pathlib import Path
from typing import Any, Literal

from fastapi import Depends, FastAPI, Header, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from starlette.exceptions import HTTPException as StarletteHTTPException

from . import (
    access, accounts, backup, content, corrections, deletion, jobs, joins, links, media, quotas, report, review,
    storagelock, sweep, teams,
)
from .access import READ, REVIEW
from .analyzers import load_analyzer, require_known_kind
from .analyzers.base import MODEL, Analyzer
from .bodylimit import BodyLimit
from .db import connector, empty_write_ahead_log, find_video, is_canonical_id, migrate, new_id
from .errors import fail
from .joinlive import ArrivalStamp, JoinQueue
from .jointypes import JoinSettings

log = logging.getLogger(__name__)

CHUNK_SIZE = 4 * 1024 * 1024
CHUNK_ROUTE = re.compile(r"/v1/uploads/[^/]+/chunks")
MAX_VIDEO_BYTES = 4 * 1024 * 1024 * 1024
ALLOWED_MIMES = {"video/mp4", "video/quicktime", "video/webm", "video/x-matroska"}
# How many matches with no upload in progress and no video the list of an account names: the newest ones.
EMPTY_MATCHES_LISTED = 200
VERSION = "0.14.0"


class MatchRulesInput(BaseModel):
    """The rule the user chose: the app offers exactly these values, so the server accepts nothing else."""
    model_config = ConfigDict(extra="forbid")

    # The enum is for the OpenAPI document. The validators below are what refuses another value.
    setsToWin: int = Field(strict=True, json_schema_extra={"enum": list(report.SETS_TO_WIN)})
    setTarget: int = Field(strict=True, json_schema_extra={"enum": list(report.TARGETS)})
    decidingSetTarget: int = Field(strict=True, json_schema_extra={"enum": list(report.TARGETS)})

    @field_validator("setsToWin")
    @classmethod
    def offered_sets_to_win(cls, value):
        if value not in report.SETS_TO_WIN:
            raise ValueError(f"setsToWin must be one of {report.SETS_TO_WIN}")
        return value

    @field_validator("setTarget", "decidingSetTarget")
    @classmethod
    def offered_target(cls, value):
        if value not in report.TARGETS:
            raise ValueError(f"A set target must be one of {report.TARGETS}")
        return value

    def rules(self) -> report.MatchRules:
        return report.MatchRules(self.setsToWin, self.setTarget, self.decidingSetTarget)


class MatchRulesChange(MatchRulesInput):
    """A rule change. It also names the rule its sender last read. While the match has another rule,
    a request the phone gave up on is refused, so it does not undo a later change to another rule.
    The check compares rules: when later changes brought the match back to the rule the request
    names, the late request still lands (ADR-0115)."""

    expectedRules: MatchRulesInput


class MatchInput(BaseModel):
    # An unknown key is refused: a rule written beside "rules" or under another name would otherwise be
    # dropped in silence, and the idempotent PUT would then keep the FIVB rule for good.
    model_config = ConfigDict(str_strip_whitespace=True, extra="forbid")

    homeTeamName: str = Field(min_length=2, max_length=80)
    awayTeamName: str = Field(min_length=2, max_length=80)
    name: str | None = Field(default=None, max_length=80)
    playedOn: str | None = Field(default=None, pattern=r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    venue: str | None = Field(default=None, max_length=80)
    # A label chosen by the user. The server never claims that a match was official.
    kind: Literal["TRAINING", "OFFICIAL"] = "TRAINING"
    # Missing or null: the FIVB rule, which is how every match was counted before the user could choose.
    rules: MatchRulesInput | None = None

    @field_validator("name", "playedOn", "venue", mode="before")
    @classmethod
    def blank_is_missing(cls, value):
        return None if isinstance(value, str) and not value.strip() else value

    @field_validator("kind", mode="before")
    @classmethod
    def missing_kind_is_training(cls, value):
        return "TRAINING" if value is None else value

    @field_validator("playedOn")
    @classmethod
    def real_calendar_date(cls, value):
        if value is not None:
            date.fromisoformat(value)
        return value

    @model_validator(mode="after")
    def different_teams(self):
        if self.homeTeamName.casefold() == self.awayTeamName.casefold():
            raise ValueError("Home and away teams must be different names")
        return self


class UploadInput(BaseModel):
    fileName: str = Field(min_length=1, max_length=255)
    sizeBytes: int = Field(gt=0, le=MAX_VIDEO_BYTES)
    mimeType: str
    rightsAttested: bool
    allowTraining: bool = False
    clientSha256: str | None = Field(default=None, pattern=r"^[0-9a-f]{64}$")

    @model_validator(mode="after")
    def verify_rights(self):
        if not self.rightsAttested:
            raise ValueError("Rights attestation is required")
        if self.allowTraining:
            raise ValueError("Training consent and provenance workflow is not implemented")
        if self.mimeType not in ALLOWED_MIMES:
            raise ValueError("Unsupported declared MIME type")
        if self.fileName != Path(self.fileName).name or "\\" in self.fileName or not re.search(r"\.(mp4|mov|webm|mkv)$", self.fileName, re.I):
            raise ValueError("Invalid video file name")
        return self


def is_chunk_upload(scope) -> bool:
    """The one request whose body is not JSON. Its route streams the body and enforces CHUNK_SIZE itself."""
    return scope["method"] == "PUT" and CHUNK_ROUTE.fullmatch(scope["path"]) is not None


def match_payload(match) -> dict[str, Any]:
    return {
        "id": match["id"], "homeTeamName": match["home_team"], "awayTeamName": match["away_team"],
        "name": match["name"], "playedOn": match["played_on"], "venue": match["venue"], "kind": match["kind"],
        "rules": report.MatchRules.of(match).payload(),
        # PERSONAL for every match a caller can read in this version.
        "status": match["status"],
    }


def upload_payload(record) -> dict[str, Any]:
    return {"uploadId": record["id"], "nextOffset": record["next_offset"], "sizeBytes": record["expected_size"],
            "status": record["status"], "videoId": record["video_id"]}


def create_app(storage_root: str | Path | None = None, analyzer: Analyzer | str | None = None,
               start_worker: bool = True, clock=time, join: JoinSettings | None = None) -> FastAPI:
    """Build the API over one storage folder.

    `analyzer` is an analyzer object or a registry name ("none" for no analyzer); None reads
    VOLLEYSTAT_ANALYZER. `start_worker=False` keeps the background thread off so that a test can
    step the job queue itself through `app.state.worker.run_pending()`. The clock of the join queue
    stays off with it. `clock` has time() and monotonic(), and `join` holds the times and limits of joining.
    """
    # Resolved before storage is touched: an unknown analyzer name must stop the start-up.
    if analyzer is None or isinstance(analyzer, str):
        analyzer = load_analyzer(analyzer if analyzer is not None else os.environ.get("VOLLEYSTAT_ANALYZER"))
    if analyzer is not None:
        require_known_kind(analyzer)
    # An unknown gate setting or disk floor must stop the start-up too, before storage is touched.
    signup_mode = accounts.settings()
    floor = quotas.settings()
    storage = Path(storage_root or os.environ.get("VOLLEYSTAT_STORAGE") or (Path(__file__).parent.parent / "storage")).resolve()
    # A key inside the storage folder would be copied with it, so the folder is not even made then.
    link_key = links.LinkKey(links.key_path(), storage)
    # Copies inside the storage folder would be lost with it.
    backup_folder = backup.configured_folder(storage)
    storage.mkdir(parents=True, exist_ok=True, mode=0o700)
    (storage / "media").mkdir(exist_ok=True, mode=0o700)
    db_path = storage / "volleystat.sqlite3"

    migrate(db_path)
    join = join or JoinSettings()
    connect = connector(db_path, join.ticket_wait)
    # The live side of joining. Every write goes through `connect`, which lets it recover first when it has to.
    queue = JoinQueue(connect, join, clock)
    connect.recovery = queue
    files = deletion.MediaFiles(storage)
    upload_path, video_path = files.upload, files.video
    # Every route but health, register, login and resolve declares it (docs/API_V1.md, section 10).
    current_user = accounts.current_user_dependency(connect)

    def video_payload(record) -> dict[str, Any]:
        return {
            "id": record["id"], "videoId": record["id"], "matchId": record["match_id"],
            "status": record["status"], "sizeBytes": record["size_bytes"], "sha256": record["sha256"],
            "quality": quality_payload(record),
        }

    def quality_payload(record) -> dict[str, Any]:
        return {
            "videoId": record["id"], "status": record["status"],
            "rejectCode": record["reject_code"],
            "media": json.loads(record["media_json"]) if record["media_json"] else None,
            "warnings": json.loads(record["warnings_json"]) if record["warnings_json"] else [],
            "probeVersion": record["probe_version"],
            # Only the file format is checked. Nothing below has been measured.
            "sceneChecks": {
                name: {"value": None, "status": "NOT_MEASURED"}
                for name in ("courtVisible", "ballVisible", "cameraStable", "lighting")
            },
        }

    def find_upload(db, upload_id: str):
        record = db.execute("SELECT * FROM uploads WHERE id=?", (upload_id,)).fetchone()
        if not record:
            fail("UPLOAD_NOT_FOUND", "Upload does not exist", 404)
        return record

    worker = jobs.JobWorker(connect, analyzer, video_path)
    sweeper = sweep.Sweeper(connect, files, db_path=db_path, clock=clock)
    storage_lock = storagelock.StorageLock(storage)
    keeper = backup.Keeper(storage, connect, backup_folder, VERSION, clock)
    hash_pool = accounts.HashPool()
    # One limiter for the whole app: the login and password counts, the wrong codes, and the new teams and invites.
    limiter = accounts.Limiter()

    def uptime(db) -> float:
        """The server's uptime (sweep.py), read inside the caller's write transaction: what a touch and the mark
        of a verification carry, and what the 15-minute staleness of a verification compares."""
        return app.state.sweeper.uptime_now(db)

    def open_link_key() -> None:
        """Read the key of the invites' codes, or make it. A new key beside live links means that the old file is
        gone, and with it every code that a captain sent around."""
        link_key.load()
        if link_key.made:
            with connect() as db:
                live = db.execute("SELECT COUNT(*) FROM share_links WHERE closed_at IS NULL AND expires_at > ?",
                                  (clock.time(),)).fetchone()[0]
            if live:
                log.warning("The link key %s was missing and the server made a new one. The codes of %d live links no"
                            " longer work, until their captains renew the invites. The links themselves still work.",
                            link_key.path, live)

    def write_down_settings() -> None:
        """The operator's commands run in another terminal, where the settings of this server may be missing."""
        with connect(write=True) as db:
            db.execute("INSERT INTO server_run(id, backup_folder, disk_floor) VALUES(1, ?, ?) ON CONFLICT(id) DO UPDATE"
                       " SET backup_folder = excluded.backup_folder, disk_floor = excluded.disk_floor",
                       (str(backup_folder) if backup_folder is not None else None, floor))

    def recover() -> None:
        """Give the open attempts back the time that the server was off. The connector does it before it hands out the
        first write transaction, which can be an earlier one than this."""
        with connect(write=True):
            pass

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        try:
            if start_worker:
                # One server per storage folder (storagelock.py): a second one stops here, before its threads start.
                storage_lock.acquire()
                # The lock says that no restore is running, so what one left behind is nobody's.
                await run_in_threadpool(backup.clear_restores, storage)
            # In worker threads: these steps read or write the database, and the event loop never waits for the writer lock.
            await run_in_threadpool(open_link_key)
            if start_worker:
                await run_in_threadpool(worker.start)
                await run_in_threadpool(sweeper.start)
            await run_in_threadpool(recover)
            if start_worker:
                await run_in_threadpool(write_down_settings)
                await queue.start()
                # Last, because nothing waits for a copy.
                keeper.start()
            yield
        finally:
            if start_worker:
                # First, so that the clock settles nothing while the rest stops. Under `python -m app` the waiting polls
                # have their answers already (__main__.py), because uvicorn comes here only after the open requests.
                await queue.stop()
            hash_pool.close()
            if start_worker:
                # Joining the thread can wait for a running analyzer to notice the stop signal.
                await run_in_threadpool(worker.stop)
                await run_in_threadpool(sweeper.stop)
                await run_in_threadpool(keeper.stop)
                storage_lock.release()

    # No /docs, /redoc or /openapi.json: they would answer without a session, and /docs loads its
    # scripts from a CDN. app.openapi() still builds the committed document (docs/openapi-local-dev.json).
    app = FastAPI(title="VolleyStat Local Development API", version=VERSION, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None,
                  description="LOCAL TEST DATA ONLY. Every route except health, register, login and resolve needs a"
                              " session. No trained AI. Never expose to the internet.")
    app.state.worker = worker
    app.state.sweeper = sweeper
    app.state.storage_lock = storage_lock
    app.state.keeper = keeper
    app.state.hash_pool = hash_pool
    app.state.limiter = limiter
    app.state.queue = queue
    app.state.link_key = link_key
    # The last one stands outermost: a request is stamped before its body is read.
    app.add_middleware(BodyLimit, exempt=is_chunk_upload, seconds_left=queue.body_seconds_left)
    app.add_middleware(ArrivalStamp, queue=queue)

    @app.exception_handler(StarletteHTTPException)
    async def http_error(_request: Request, exc: StarletteHTTPException):
        if isinstance(exc.detail, dict):
            detail = exc.detail
        else:
            code = {404: "NOT_FOUND", 405: "METHOD_NOT_ALLOWED"}.get(exc.status_code, "HTTP_ERROR")
            detail = {"code": code, "message": str(exc.detail), "details": {}}
        return JSONResponse(status_code=exc.status_code, content={"error": detail}, headers=getattr(exc, "headers", None))

    @app.exception_handler(RequestValidationError)
    async def validation_error(_request: Request, exc: RequestValidationError):
        return JSONResponse(status_code=422, content={"error": {"code": "VALIDATION_ERROR", "message": "Invalid request", "details": {"fields": [{"location": ".".join(map(str, e["loc"])), "message": e["msg"]} for e in exc.errors()]}}})

    @app.get("/v1/health")
    def health():
        info = analyzer.info if analyzer is not None else None
        return {"status": "ok", "mode": "local-dev",
                # A mock or a baseline is not a trained model.
                "ai": "configured" if info is not None and info.kind == MODEL else "not-configured",
                "analyzer": {"id": info.id, "version": info.version, "kind": info.kind} if info is not None else None,
                "mediaProbe": "available" if media.probe_available() else "unavailable",
                "maxVideoBytes": MAX_VIDEO_BYTES, "chunkSizeBytes": CHUNK_SIZE,
                "accounts": {"signup": signup_mode},
                # No public address leads here yet: the app shows the code of an invite and builds no web link.
                "links": {"publicUrl": False, "codeLength": links.CODE_LENGTH}}

    def insert_match(db, match_id: str, payload: MatchInput, caller: accounts.Caller):
        """A personal match of the caller: only that account sees it."""
        rules = payload.rules.rules() if payload.rules is not None else report.FIVB
        db.execute(
            "INSERT INTO matches(id, home_team, away_team, name, played_on, venue, kind, sets_to_win, set_target,"
            " deciding_set_target, status, owner_user_id) VALUES(?,?,?,?,?,?,?,?,?,?,'PERSONAL',?)",
            (match_id, payload.homeTeamName, payload.awayTeamName, payload.name, payload.playedOn, payload.venue, payload.kind,
             rules.sets_to_win, rules.set_target, rules.deciding_set_target, caller.id),
        )
        return db.execute("SELECT * FROM matches WHERE id=?", (match_id,)).fetchone()

    @app.post("/v1/matches", status_code=201)
    def create_match(payload: MatchInput, caller: accounts.Caller = Depends(current_user)):
        with connect(write=True) as db:
            access.session_user(db, caller)
            return match_payload(insert_match(db, new_id(), payload, caller))

    @app.put("/v1/matches/{match_id}", responses={201: {"description": "The match was created under this id"}})
    def put_match(match_id: str, payload: MatchInput, response: Response,
                  caller: accounts.Caller = Depends(current_user)):
        """Create the match under an id the client chose, or return the match that already has it.

        A client that picks the id before its first request can address the match whatever happens
        to the answer: it repeats this call, or deletes the match, with the id it already holds.
        With POST the id exists only in the answer, and after a lost answer only the list of the
        account's matches still names the match. A repeat never changes what the first request stored,
        and only an account that may read the match gets it back; any other account gets 403 NOT_A_MEMBER.
        """
        if not is_canonical_id(match_id):
            fail("MATCH_ID_INVALID", "Match id must be a UUID in lowercase with dashes", 422)
        with connect(write=True) as db:
            access.session_user(db, caller)
            if db.execute("SELECT 1 FROM matches WHERE id=?", (match_id,)).fetchone() is None:
                response.status_code = 201
                return match_payload(insert_match(db, match_id, payload, caller))
            return match_payload(access.require(db, caller, "match", match_id, READ))

    @app.put("/v1/matches/{match_id}/rules")
    def put_match_rules(match_id: str, payload: MatchRulesChange, caller: accounts.Caller = Depends(current_user)):
        """Set the rule the server counts the sets of this match with.

        A rule that differs from the stored one moves the rally list of every analysis of the match
        that has rallies one version on, in the same transaction. The user confirmed those lists
        while looking at set scores of the old rule, so each confirmation lapses, and a confirmation
        or a correction still on its way with the old version is refused as stale. Answers, cards and
        corrections stay as they are.

        The rule the match already has changes nothing, so a repeated request lands once. Any other
        request must name the rule the match has now (expectedRules). A request that names another rule
        was sent before a later change, and it is refused as stale instead of undoing that change.
        Only the rules are compared: a late request lands when the match is back at the rule it names.
        """
        with connect(write=True) as db:
            access.session_user(db, caller)
            # Before the rule check: a stranger must not learn the current rule from MATCH_RULES_STALE.
            match = access.require(db, caller, "match", match_id, REVIEW)
            stored, wanted = report.MatchRules.of(match), payload.rules()
            if stored != wanted:
                if stored != payload.expectedRules.rules():
                    fail("MATCH_RULES_STALE", "The rule of the match changed since it was read", 409,
                         currentRules=stored.payload())
                db.execute("UPDATE matches SET sets_to_win=?, set_target=?, deciding_set_target=? WHERE id=?",
                           (wanted.sets_to_win, wanted.set_target, wanted.deciding_set_target, match_id))
                db.execute(
                    "UPDATE analysis_jobs SET rally_list_version=rally_list_version+1, revision=revision+1"
                    " WHERE match_id=? AND state IN (?,?)", (match_id, *jobs.LIST_STATES))
                match = db.execute("SELECT * FROM matches WHERE id=?", (match_id,)).fetchone()
            return match_payload(match)

    @app.get("/v1/matches")
    def list_matches(caller: accounts.Caller = Depends(current_user),
                     by_hand_known: bool = Depends(jobs.knows_lists_by_hand)):
        """The caller's own personal matches, the newest first, so that a phone that knows none of them shows them all.

        Every part of an entry is the answer of its single route: the upload in progress, the newest video,
        and the newest analysis of that video. Null says that there is none.

        A match that holds an upload in progress or a video is always here, whatever their number: these are
        the matches the quota counts, and a person frees it by deleting one. Of the others, which nothing
        limits, the newest 200 are here. The call without parameters keeps this meaning in every later version.
        """
        # The rule of access.py for a personal match, and the filter of the quota (quotas.py).
        own = "status='PERSONAL' AND owner_user_id=?"
        of_own = f"match_id IN (SELECT id FROM matches WHERE {own})"
        entries, empty = [], 0
        with connect() as db:
            # The last row of a match, or of a video, is its newest and stays in the dict.
            uploads = {row["match_id"]: row for row in db.execute(
                f"SELECT * FROM uploads WHERE {of_own} AND status IN (?,?) ORDER BY rowid", (caller.id, *quotas.UNFINISHED))}
            videos = {row["match_id"]: row for row in db.execute(
                f"SELECT * FROM videos WHERE {of_own} ORDER BY rowid", (caller.id,))}
            newest_jobs = {row["video_id"]: row for row in db.execute(
                f"SELECT * FROM analysis_jobs WHERE {of_own} ORDER BY rowid", (caller.id,))}
            # The time has a resolution of one second. The row id settles the order within one.
            for match in db.execute(f"SELECT * FROM matches WHERE {own} ORDER BY created_at DESC, rowid DESC", (caller.id,)):
                upload, video = uploads.get(match["id"]), videos.get(match["id"])
                if upload is None and video is None:
                    empty += 1
                    if empty > EMPTY_MATCHES_LISTED:
                        continue
                job = newest_jobs.get(video["id"]) if video is not None else None
                entries.append({
                    **match_payload(match),
                    # SQLite writes the time in UTC without saying so.
                    "createdAt": match["created_at"].replace(" ", "T") + "Z",
                    "upload": upload_payload(upload) if upload is not None else None,
                    "video": video_payload(video) if video is not None else None,
                    "analysis": jobs.answer(db, job, video_path, by_hand_known) if job is not None else None,
                })
        return {"matches": entries}

    @app.get("/v1/matches/{match_id}")
    def get_match(match_id: str, caller: accounts.Caller = Depends(current_user)):
        with connect() as db:
            match = access.require(db, caller, "match", match_id, READ)
        return match_payload(match)

    @app.post("/v1/matches/{match_id}/uploads", status_code=201, responses={
        200: {"description": "This account already had an unfinished upload of the same file for this match;"
                             " the answer names it and the offset to continue from"}})
    def initiate_upload(match_id: str, payload: UploadInput, response: Response,
                        caller: accounts.Caller = Depends(current_user)):
        """Start an upload of a video of the match. The quotas, the server-wide pool and the free-disk
        floor are checked in the transaction that inserts the row (docs/API_V1.md, section 10).

        A start the account repeats for the same file (same match, checksum, size, name and type) gets
        the unfinished upload it already has, before any limit is checked: a phone that lost the first
        answer never learned that upload's id, and a second row would hold the same bytes twice."""
        upload_id = new_id()
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "match", match_id, REVIEW)
            if payload.clientSha256 is not None:
                same = db.execute(
                    "SELECT id, next_offset FROM uploads WHERE match_id=? AND started_by=? AND status='UPLOADING'"
                    " AND client_sha256=? AND expected_size=? AND file_name=? AND mime_type=? ORDER BY rowid LIMIT 1",
                    (match_id, caller.id, payload.clientSha256, payload.sizeBytes, payload.fileName,
                     payload.mimeType)).fetchone()
                if same is not None:
                    # A start is activity: the sweep waits a day of server uptime from it, as from a new upload.
                    db.execute("UPDATE uploads SET touched_at=?, touched_uptime=? WHERE id=?",
                               (time.time(), uptime(db), same["id"]))
                    response.status_code = 200
                    return {"uploadId": same["id"], "nextOffset": same["next_offset"], "chunkSizeBytes": CHUNK_SIZE,
                            "status": "UPLOADING"}
            quotas.check_upload(db, caller, payload.sizeBytes, storage, floor)
            db.execute("INSERT INTO uploads(id,match_id,file_name,mime_type,expected_size,client_sha256,started_by,touched_at,"
                       "touched_uptime) VALUES(?,?,?,?,?,?,?,?,?)",
                       (upload_id, match_id, payload.fileName, payload.mimeType, payload.sizeBytes, payload.clientSha256,
                        caller.id, time.time(), uptime(db)))
            upload_path(upload_id).touch(exist_ok=False)
        return {"uploadId": upload_id, "nextOffset": 0, "chunkSizeBytes": CHUNK_SIZE, "status": "UPLOADING"}

    @app.get("/v1/uploads/{upload_id}")
    def get_upload(upload_id: str, caller: accounts.Caller = Depends(current_user)):
        with connect() as db:
            # Only an account that may review the match sends its video, so only that one reads how far the upload is.
            access.require(db, caller, "upload", upload_id, REVIEW)
            record = find_upload(db, upload_id)
        return upload_payload(record)

    def store_chunk(upload_id: str, offset: int, data: bytes, caller: accounts.Caller) -> dict[str, Any]:
        resume_from = None
        with connect(write=True) as db:
            access.session_user(db, caller)
            # Before the state and offset checks: a stranger must not learn the expected offset.
            access.require(db, caller, "upload", upload_id, REVIEW)
            record = find_upload(db, upload_id)
            if record["status"] != "UPLOADING":
                fail("UPLOAD_CLOSED", "Upload is not active", 409)
            part = upload_path(upload_id)
            stored = part.stat().st_size if part.exists() else 0
            if stored < record["next_offset"]:
                # Bytes the database counted are gone; continue from what is really on disk.
                part.touch()
                db.execute("UPDATE uploads SET next_offset=?, touched_at=?, touched_uptime=? WHERE id=?",
                           (stored, time.time(), uptime(db), upload_id))
                resume_from = stored
            elif offset != record["next_offset"]:
                fail("OFFSET_MISMATCH", "Expected a different offset", 409, expectedOffset=record["next_offset"])
            elif offset + len(data) > record["expected_size"]:
                fail("UPLOAD_OVERFLOW", "Chunk exceeds declared size", 413)
            else:
                # Nothing is written, and the offset stays, when the chunk would fill the disk.
                quotas.check_chunk(storage, len(data), floor)
                with part.open("r+b") as fh:
                    # Bytes past the committed offset come from a write that was never
                    # committed (interrupted request); the committed offset wins.
                    fh.truncate(offset)
                    fh.seek(offset)
                    fh.write(data)
                    fh.flush()
                    os.fsync(fh.fileno())
                new_offset = offset + len(data)
                # The touch moves with every stored chunk: the sweep closes an upload a day of uptime after the last one.
                db.execute("UPDATE uploads SET next_offset=?, touched_at=?, touched_uptime=? WHERE id=?",
                           (new_offset, time.time(), uptime(db), upload_id))
        if resume_from is not None:
            fail("OFFSET_MISMATCH", "Stored bytes were shorter than recorded; resume from the expected offset", 409, expectedOffset=resume_from)
        return {"uploadId": upload_id, "nextOffset": new_offset, "status": "UPLOADING"}

    @app.put("/v1/uploads/{upload_id}/chunks")
    async def upload_chunk(upload_id: str, request: Request, offset: int,
                           caller: accounts.Caller = Depends(current_user)):
        # The session was read before the body: a request without one sends its bytes to nobody.
        if offset < 0:
            fail("INVALID_OFFSET", "Offset must be non-negative", 400)
        data = bytearray()
        async for block in request.stream():
            data += block
            if len(data) > CHUNK_SIZE:
                break
        if not data or len(data) > CHUNK_SIZE:
            fail("CHUNK_SIZE_INVALID", "Chunk must contain 1..4 MiB", 413)
        # Disk and database work must not block the event loop.
        return await run_in_threadpool(store_chunk, upload_id, offset, bytes(data), caller)

    @app.post("/v1/uploads/{upload_id}/complete")
    def complete_upload(upload_id: str, caller: accounts.Caller = Depends(current_user)):
        part = upload_path(upload_id)
        # This request owns the verification while the row holds this token (still_ours below). The token carries
        # the mark of this run of the server, so the start of a later run frees it (sweep.Sweeper.resume).
        token = app.state.sweeper.token()
        resume_from = None
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "upload", upload_id, REVIEW)
            record = find_upload(db, upload_id)
            if record["status"] == "COMPLETED":
                return video_payload(find_video(db, record["video_id"]))
            now = uptime(db)
            if record["status"] == "FINALIZING":
                if deletion.still_verifying(record, now):
                    fail("UPLOAD_FINALIZING", "Upload is being verified", 409)
            elif record["status"] != "UPLOADING":
                fail("UPLOAD_CLOSED", "Upload is not active", 409)
            stored = part.stat().st_size if part.exists() else 0
            if stored < record["next_offset"]:
                part.touch()
                db.execute("UPDATE uploads SET next_offset=?, status='UPLOADING', finalize_started_at=NULL,"
                           " finalize_started_uptime=NULL, finalize_token=NULL, touched_at=?, touched_uptime=? WHERE id=?",
                           (stored, time.time(), now, upload_id))
                resume_from = stored
            elif record["next_offset"] != record["expected_size"]:
                fail("UPLOAD_INCOMPLETE", "Upload is incomplete", 409, expectedSize=record["expected_size"], nextOffset=record["next_offset"])
            else:
                if stored > record["expected_size"]:
                    with part.open("r+b") as fh:
                        fh.truncate(record["expected_size"])
                db.execute("UPDATE uploads SET status='FINALIZING', finalize_started_at=?, finalize_started_uptime=?,"
                           " finalize_token=? WHERE id=?", (time.time(), now, token, upload_id))
        if resume_from is not None:
            fail("UPLOAD_INCOMPLETE", "Stored bytes were shorter than recorded; resume the upload", 409, expectedSize=record["expected_size"], nextOffset=resume_from)

        def still_ours(db) -> bool:
            # Two things end the ownership: a takeover (a later complete that found this verification 15 minutes of
            # uptime old wrote its own token), and the start of the next server after a runner let the storage lock go
            # while this request ran (the start cleared the token; python -m app keeps the lock until its requests
            # end or its process ends). Every write below checks the token inside its own write transaction.
            row = db.execute("SELECT status, finalize_token FROM uploads WHERE id=?", (upload_id,)).fetchone()
            return bool(row) and row["status"] == "FINALIZING" and row["finalize_token"] == token

        # Hashing and probing can take long; keep them outside the write transaction. The two
        # transactions that only undo this route's own FINALIZING mark (the checksum reset and the
        # reopen below) do not read the session: a 401 there would replace the real answer and leave
        # the upload FINALIZING, where it holds its quota until a later call takes it over.
        try:
            sha = hashlib.sha256()
            with part.open("rb") as fh:
                for block in iter(lambda: fh.read(1024 * 1024), b""):
                    sha.update(block)
            digest = sha.hexdigest()
            if record["client_sha256"] and record["client_sha256"] != digest:
                with connect(write=True) as db:
                    if not still_ours(db):
                        # Another request took over and may check the same file now, or the next server freed the
                        # verification: the bytes and the row are no longer this request's.
                        fail("UPLOAD_FINALIZING", "Another request took over verification of this upload", 409)
                    # Reset the row and empty the file while this transaction holds the write lock, so no
                    # takeover comes between. A crash between the truncate and the commit leaves the row
                    # FINALIZING over fewer bytes than recorded: the next start frees it, and the complete that
                    # takes it over reopens the upload at the bytes the disk holds.
                    db.execute("UPDATE uploads SET status='UPLOADING', next_offset=0, finalize_started_at=NULL,"
                               " finalize_started_uptime=NULL, finalize_token=NULL, touched_at=?, touched_uptime=?"
                               " WHERE id=?", (time.time(), uptime(db), upload_id))
                    with part.open("r+b") as fh:
                        fh.truncate(0)
                fail("UPLOAD_CHECKSUM_MISMATCH", "Stored bytes differ from the declared SHA-256; send the file again", 422, expectedOffset=0)
            probe = media.probe_video(part, record["mime_type"])
            video_id = new_id()
            with connect(write=True) as db:
                # The session may have ended while the file was checked: then no video is stored.
                access.session_user(db, caller)
                access.require(db, caller, "upload", upload_id, REVIEW)
                if not still_ours(db):
                    fail("UPLOAD_FINALIZING", "Another request took over verification of this upload", 409)
                # The file is not moved, so this commit is the whole finalize.
                db.execute(
                    "INSERT INTO videos(id, match_id, upload_id, size_bytes, sha256, mime_type, status, reject_code, media_json, warnings_json, probe_version, storage_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    (video_id, record["match_id"], upload_id, record["expected_size"], digest, record["mime_type"],
                     probe.status, probe.reject_code, json.dumps(probe.media) if probe.media else None,
                     json.dumps(probe.warnings), media.PROBE_VERSION, f"media/{upload_id}.bin"),
                )
                db.execute("UPDATE uploads SET status='COMPLETED', video_id=?, finalize_started_at=NULL,"
                           " finalize_started_uptime=NULL, finalize_token=NULL WHERE id=?", (video_id, upload_id))
                return video_payload(find_video(db, video_id))
        except Exception:
            # Any failure, a refusal of the final transaction included, gives the upload back as it
            # was. still_ours keeps this from touching a row that another request took over or that
            # the checksum reset already reopened.
            with connect(write=True) as db:
                if still_ours(db):
                    db.execute("UPDATE uploads SET status='UPLOADING', finalize_started_at=NULL, finalize_started_uptime=NULL,"
                               " finalize_token=NULL, touched_at=?, touched_uptime=? WHERE id=?",
                               (time.time(), uptime(db), upload_id))
            raise

    @app.delete("/v1/uploads/{upload_id}", status_code=204)
    def abort_upload(upload_id: str, caller: accounts.Caller = Depends(current_user)):
        """Give up an unfinished upload and free its bytes."""
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "upload", upload_id, REVIEW)
            record = find_upload(db, upload_id)
            if record["status"] == "COMPLETED":
                fail("UPLOAD_COMPLETED", "Upload already became a video; delete the video instead", 409, videoId=record["video_id"])
            if record["status"] in ("ABORTED", "DELETED"):
                return
            if record["status"] == "FINALIZING" and deletion.still_verifying(record, uptime(db)):
                fail("UPLOAD_FINALIZING", "Upload is being verified", 409)
            upload_path(upload_id).unlink(missing_ok=True)
            db.execute("UPDATE uploads SET status='ABORTED', finalize_started_at=NULL, finalize_started_uptime=NULL,"
                       " finalize_token=NULL WHERE id=?", (upload_id,))

    @app.get("/v1/videos/{video_id}")
    def video_status(video_id: str, caller: accounts.Caller = Depends(current_user)):
        with connect() as db:
            access.require(db, caller, "video", video_id, READ)
            return video_payload(find_video(db, video_id))

    @app.get("/v1/videos/{video_id}/quality")
    def video_quality(video_id: str, caller: accounts.Caller = Depends(current_user)):
        with connect() as db:
            access.require(db, caller, "video", video_id, READ)
            return quality_payload(find_video(db, video_id))

    @app.post("/v1/videos/{video_id}/quality")
    def recheck_quality(video_id: str, caller: accounts.Caller = Depends(current_user)):
        """Run the file check again for a video that could not be validated earlier."""
        with connect() as db:
            # Before the early answer below, which shows the stored check.
            access.require(db, caller, "video", video_id, REVIEW)
            record = find_video(db, video_id)
        if record["status"] != media.STORED_UNVALIDATED:
            return quality_payload(record)
        path = video_path(record)
        if not path.is_file():
            fail("VIDEO_FILE_MISSING", "Stored bytes for this video are missing", 409)
        probe = media.probe_video(path, record["mime_type"])
        with connect(write=True) as db:
            # The probe ran outside a transaction: the session and the access are read again.
            access.session_user(db, caller)
            access.require(db, caller, "video", video_id, REVIEW)
            find_video(db, video_id)
            db.execute(
                "UPDATE videos SET status=?, reject_code=?, media_json=?, warnings_json=?, probe_version=? WHERE id=? AND status=?",
                (probe.status, probe.reject_code, json.dumps(probe.media) if probe.media else None,
                 json.dumps(probe.warnings), media.PROBE_VERSION, video_id, media.STORED_UNVALIDATED),
            )
            return quality_payload(find_video(db, video_id))

    @app.get("/v1/videos/{video_id}/content", response_class=StreamingResponse, responses={
        200: {"description": "The whole video", "content": {"video/*": {}}},
        206: {"description": "The requested byte range", "content": {"video/*": {}}},
    })
    def video_content(video_id: str, range_header: str | None = Header(default=None, alias="Range"),
                      if_range: str | None = Header(default=None, alias="If-Range"),
                      caller: accounts.Caller = Depends(current_user)):
        """Evidence playback: the client plays the clip of a review card from these bytes.

        The player sends the session in the Authorization header too; no address carries a token.
        """
        with connect() as db:
            # Before VIDEO_NOT_READY, which names the video's status, and before the file opens.
            access.require(db, caller, "video", video_id, READ)
            record = find_video(db, video_id)
        if record["status"] != media.READY:
            fail("VIDEO_NOT_READY", "Only a video that passed media validation can be played", 409, videoStatus=record["status"], rejectCode=record["reject_code"])
        try:
            handle = video_path(record).open("rb")
        except FileNotFoundError:
            fail("VIDEO_FILE_MISSING", "Stored bytes for this video are missing", 409)
        return content.stream_file(handle, os.fstat(handle.fileno()).st_size, json.loads(record["media_json"])["container"], range_header, if_range)

    @app.delete("/v1/videos/{video_id}", status_code=204)
    def delete_video(video_id: str, caller: accounts.Caller = Depends(current_user)):
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "video", video_id, REVIEW)
            record = find_video(db, video_id)
            pending = [row["id"] for row in db.execute(
                "SELECT id FROM analysis_jobs WHERE video_id=? AND state IN (?,?)", (video_id, *jobs.ACTIVE_STATES))]
            db.execute("UPDATE uploads SET video_id=NULL,status='DELETED' WHERE id=?", (record["upload_id"],))
            # The jobs of the video and their rallies, cards and decisions go with it (ON DELETE CASCADE).
            db.execute("DELETE FROM videos WHERE id=?", (video_id,))
            # Remove the bytes before the commit: a deletion must never leave the file behind.
            video_path(record).unlink(missing_ok=True)
        empty_write_ahead_log(db_path)
        # A run in progress has lost its job row and can write nothing; this only makes it stop sooner.
        for job_id in pending:
            worker.release(job_id)

    @app.delete("/v1/matches/{match_id}", status_code=204)
    def delete_match(match_id: str, caller: accounts.Caller = Depends(current_user)):
        """Remove a match and everything the server holds for it: its record, uploads, videos, analyses and bytes.

        Deleting a video leaves the match record and the upload rows behind. This is the call a
        client makes when the user removes the match itself, so that nothing of it stays. A match
        that belongs to no account (LEGACY) answers 403; the operator deletes it (`legacy --delete`).
        """
        with connect(write=True) as db:
            access.session_user(db, caller)
            access.require(db, caller, "match", match_id, REVIEW)
            # A verification in progress is about to turn its upload into a video of this match.
            # The route refuses before it removes a row or a file.
            if deletion.finalizing(db, match_id, uptime(db)):
                fail("UPLOAD_FINALIZING", "An upload of this match is being verified", 409)
            removed = deletion.delete_match_rows(db, files, match_id)
            # Remove the bytes before the commit: a deletion must never leave a file behind. If the
            # commit then fails, the rows return without their bytes and the same call clears them.
            removed.unlink()
        empty_write_ahead_log(db_path)
        # A run in progress has lost its job row and can write nothing; this only makes it stop sooner.
        for job_id in removed.pending_job_ids:
            worker.release(job_id)

    app.include_router(jobs.router(connect, analyzer, worker, current_user, video_path))
    app.include_router(review.router(connect, current_user))
    app.include_router(corrections.router(connect, current_user, video_path))
    app.include_router(accounts.router(connect, db_path, signup_mode, limiter, hash_pool,
                                       current_user, files, worker.release, uptime, queue=queue, link_key=link_key))
    app.include_router(teams.router(connect, db_path, current_user, limiter, queue, link_key))
    app.include_router(joins.router(connect, current_user, limiter, queue, link_key))
    return app
