"""Share links: a team's invite and an open match's link (docs/API_V1.md, section 10; ADR-0120).

A link has a token, which stands in its address, and a short code that a person can type. Both open the same
link. The server gives them out once, in the answer that creates the link, and keeps only digests: SHA-256 of
the token, and HMAC-SHA256 of the code. A code is short enough to try all of them against a plain digest, so
its HMAC needs a key, and the key lies outside the storage folder: a copied folder hands out no code.

A closed link stays 30 days as a tombstone, so a token or a code can say why it no longer works. The functions
here run inside the caller's transaction, and the caller says what time it is.
"""
from __future__ import annotations

import hashlib
import hmac
import os
import re
import secrets
import sys
import threading
from contextlib import suppress
from datetime import date, datetime, time, timedelta, timezone
from pathlib import Path
from time import monotonic, sleep
from typing import Any

from . import accounts
from .errors import fail

TEAM_INVITE, OPEN_MATCH = "TEAM_INVITE", "OPEN_MATCH"

CODE_LENGTH = 8
TOKEN_BYTES = 16
INVITE_DAYS = 7
TOMBSTONE_DAYS = 30
# Accounts that one link opens, and accounts that all links of one creator open in SIGNUP_WINDOW_DAYS.
SIGNUPS_PER_LINK = 200
SIGNUPS_PER_CREATOR = 400
SIGNUP_WINDOW_DAYS = 7
DAY_SECONDS = 24 * 3600
# The day of a match is the calendar day in Türkiye, which has one offset all year.
MATCH_DAY = timezone(timedelta(hours=3))

KEY_VARIABLE = "VOLLEYSTAT_LINK_KEY_FILE"
KEY_BYTES = 32
# How long a key file that is too short is read again, because another server may be filling it.
SHORT_KEY_WAIT = 1.0


# --- the key of the codes -------------------------------------------------------------------------------

class LinkKeyRefused(ValueError):
    """The server can not start with this link key, or knows no place for one. The message names the file, or the
    variable that names one, and never a byte of the key."""


def _home() -> Path:
    try:
        return Path.home()
    except RuntimeError:
        # A container that runs the server under a bare user number.
        raise LinkKeyRefused("The user that runs the server has no home folder, so the link key has no place. Name a"
                             f" file outside the storage folder with {KEY_VARIABLE}.") from None


def key_path() -> Path:
    """Where the link key lies: VOLLEYSTAT_LINK_KEY_FILE, or the operator's configuration folder. Raises
    LinkKeyRefused when neither is known, and when the variable holds no full path."""
    named = os.environ.get(KEY_VARIABLE)
    if named:
        # A relative path would mean another file for every folder the server starts in, and the first of them is
        # the work tree of a public repository. A ~ that no shell expanded is a relative path too.
        if not os.path.isabs(named):
            raise LinkKeyRefused(f"{KEY_VARIABLE} needs the full path of the link key, and {named!r} is not one.")
        return Path(named)
    if sys.platform == "darwin":
        return _home() / "Library" / "Application Support" / "VolleyStat" / "link.key"
    configuration = os.environ.get("XDG_CONFIG_HOME", "")
    # The variable counts only with an absolute path, as its specification says.
    folder = Path(configuration) if os.path.isabs(configuration) else _home() / ".config"
    return folder / "volleystat" / "link.key"


class LinkKey:
    """The 32 bytes the codes are hashed with. The file is read once, at the first use or at load().

    A lost file costs the codes of the live links: the server makes a new key and no longer knows them. Their
    tokens keep working, and a renewed link has a code of the new key.
    """

    def __init__(self, path: Path, storage: Path):
        # Real paths, so a link of the file system can not hide that the key lies in the storage folder.
        self.path, folder = Path(os.path.realpath(path)), Path(os.path.realpath(storage))
        if self.path == folder or folder in self.path.parents:
            raise LinkKeyRefused(f"The link key {self.path} must lie outside the storage folder {folder}: a copy of"
                                 f" that folder would hold it. Name another file with {KEY_VARIABLE}.")
        # True once this process made the file, because there was none.
        self.made = False
        self._lock = threading.Lock()
        self._key: bytes | None = None

    def load(self) -> bytes:
        """The key, read from its file or made there. Raises LinkKeyRefused when neither works."""
        with self._lock:
            if self._key is None:
                try:
                    self._key = self._read_or_make()
                except OSError as error:
                    raise LinkKeyRefused(f"The link key {self.path} can not be used: {error.strerror or error}") from None
            return self._key

    def hmac(self, code: str) -> str:
        """The digest under which the database knows a code, however the person typed it."""
        return hmac.new(self.load(), normalize_code(code).encode(), hashlib.sha256).hexdigest()

    def _read_or_make(self) -> bytes:
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        try:
            key = self._read()
        except FileNotFoundError:
            key = self._make()
        if len(key) != KEY_BYTES:
            raise LinkKeyRefused(f"The link key {self.path} holds {len(key)} bytes instead of {KEY_BYTES}. Put the"
                                 " right file back. If you remove the file, the server makes a new key, and the"
                                 " codes of the live links stop working.")
        return key

    def _read(self) -> bytes:
        """The bytes of the file. A short one is read again for a moment: another server may be filling it (_name)."""
        deadline = monotonic() + SHORT_KEY_WAIT
        while len(key := self.path.read_bytes()) < KEY_BYTES and monotonic() < deadline:
            sleep(0.02)
        return key

    def _make(self) -> bytes:
        """Make the file and return its key, or the key of another server that was faster.

        The file is written under a name of its own and gets the name of the key once its bytes are on the disk.
        So nobody reads half a key, and a server that dies on the way leaves nothing that stops the next start.
        """
        key = secrets.token_bytes(KEY_BYTES)
        new = self.path.with_name(f"{self.path.name}.{secrets.token_hex(8)}.new")
        fd = os.open(new, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600)
        try:
            with os.fdopen(fd, "wb") as file:
                file.write(key)
                file.flush()
                os.fsync(file.fileno())
            self._name(new)
        except FileExistsError:
            return self._read()
        finally:
            new.unlink(missing_ok=True)
        self.made = True
        # The name is on the disk once its folder is. A system that syncs no folder loses at most a new key.
        with suppress(OSError):
            folder = os.open(self.path.parent, os.O_RDONLY)
            try:
                os.fsync(folder)
            finally:
                os.close(folder)
        return key

    def _name(self, new: Path) -> None:
        """Give the finished file the name of the key. Raises FileExistsError when a key has it already: a key that
        is there is never overwritten."""
        try:
            os.link(new, self.path)
        except FileExistsError:
            raise
        except OSError:
            # A file system without hard links. An empty file takes the name first, so one server alone gets it,
            # and _read() of the others waits for the bytes.
            os.close(os.open(self.path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
            try:
                os.replace(new, self.path)
            except OSError:
                self.path.unlink(missing_ok=True)
                raise


# --- token, code and time -------------------------------------------------------------------------------

def normalize_code(text: str) -> str:
    """The code as it was drawn, from what a person typed: uppercase, without spaces and hyphens."""
    return re.sub(r"[\s-]", "", text).upper()


def _random_code() -> str:
    return "".join(secrets.choice(accounts.CODE_ALPHABET) for _ in range(CODE_LENGTH))


def iso_time(seconds: float) -> str:
    """A time of this module as every answer carries it: ISO 8601 text in UTC."""
    return accounts.iso(datetime.fromtimestamp(seconds, timezone.utc))


def _end_of_match_day(played_on: str) -> float:
    return datetime.combine(date.fromisoformat(played_on), time(23, 59, 59), MATCH_DAY).timestamp()


def expiry_of_open_match(played_on: str | None, now: float) -> float:
    """When a new link of an open match ends: after the days of an invite, or with the day of the match."""
    longest = now + INVITE_DAYS * DAY_SECONDS
    return longest if played_on is None else min(longest, _end_of_match_day(played_on))


# --- making, closing and finding ------------------------------------------------------------------------

def create(db, key: LinkKey, *, kind: str, pool_id: str | None, team_id: str | None, match_id: str | None,
           created_by: str | None, now: float, expires_at: float) -> tuple[str, str]:
    """Store a new link and return its token and its code. Nobody can read either of them again."""
    token = secrets.token_urlsafe(TOKEN_BYTES)
    while True:
        code = _random_code()
        code_hmac = key.hmac(code)
        # A tombstone keeps its code too: an old message must not lead into another team.
        if db.execute("SELECT 1 FROM share_links WHERE code_hmac=? OR closed_code_hmac=?",
                      (code_hmac, code_hmac)).fetchone() is None:
            break
    db.execute("INSERT INTO share_links(token_hash, code_hmac, kind, pool_id, team_id, match_id, created_at,"
               " expires_at, created_by) VALUES(?,?,?,?,?,?,?,?,?)",
               (accounts.digest(token), code_hmac, kind, pool_id, team_id, match_id, iso_time(now), expires_at,
                created_by))
    return token, code


def close(db, link, reason: str, at: float) -> None:
    """Make a tombstone of a live link. `at` is the arrival of the request that closes it, or the time the clock
    closed it. A tombstone opens no account, so it does not keep its creator. A closed link stays as it is.

    A link whose time had passed at `at` closes as EXPIRED, whatever the reason given: end_of() has said so since
    that time, and a renewal that comes later must not change the answer about the moments before it.
    """
    db.execute("UPDATE share_links SET code_hmac=NULL, closed_code_hmac=code_hmac, created_by=NULL, closed_at=?,"
               " closed_reason=CASE WHEN expires_at <= ? THEN 'EXPIRED' ELSE ? END"
               " WHERE token_hash=? AND closed_at IS NULL", (at, at, reason, link["token_hash"]))


def live_of_pool(db, pool_id: str):
    """The pool's link that nobody closed yet, or None. Its time can have passed: end_of() says so."""
    return db.execute("SELECT * FROM share_links WHERE pool_id=? AND closed_at IS NULL", (pool_id,)).fetchone()


def newest_of_pool(db, pool_id: str):
    """The live link of the pool, else the tombstone of the link that was made last, else None.

    A pool has one live link at a time, so the link made last is also the one that closed last. closed_at can say
    otherwise: it is the arrival of the request that closed the link, which may have waited while a renewal went first,
    and the clock of the computer can be set back. The rowid grows with every new link.
    """
    return live_of_pool(db, pool_id) or db.execute(
        "SELECT * FROM share_links WHERE rowid=(SELECT MAX(rowid) FROM share_links WHERE pool_id=? AND closed_at IS NOT NULL)",
        (pool_id,)).fetchone()


def look_up(db, key: LinkKey, token: str | None, code: str | None):
    """The link behind a token or a code, live or closed, or None when no link of the last 30 days has it."""
    if token is not None:
        return db.execute("SELECT * FROM share_links WHERE token_hash=?", (accounts.digest(token),)).fetchone()
    code_hmac = key.hmac(code)
    return (db.execute("SELECT * FROM share_links WHERE code_hmac=?", (code_hmac,)).fetchone()
            or db.execute("SELECT * FROM share_links WHERE closed_code_hmac=? ORDER BY closed_at DESC, rowid DESC LIMIT 1",
                          (code_hmac,)).fetchone())


def end_of(link, now: float) -> tuple[str, float] | None:
    """Why the link ended and when, or None while it is live. Everything that asks whether a link is live asks here.

    The clock closes a link up to a moment after its time. The link ends at its time all the same, so a request
    in between gets the answer it would get a moment later.
    """
    if link["closed_at"] is not None and link["closed_reason"] != "EXPIRED":
        return link["closed_reason"], link["closed_at"]
    if link["closed_at"] is not None or link["expires_at"] <= now:
        return "EXPIRED", link["expires_at"]
    return None


def refuse_unless_live(db, link, now: float) -> None:
    """410 LINK_CLOSED for a link that ended, with the reason and with what the link led to."""
    end = end_of(link, now)
    if end is None:
        return
    details: dict[str, Any] = {"reason": end[0], "kind": link["kind"]}
    if link["kind"] == TEAM_INVITE:
        details["teamName"] = db.execute("SELECT name FROM teams WHERE id=?", (link["team_id"],)).fetchone()["name"]
    elif link["kind"] == OPEN_MATCH:
        played_on = db.execute("SELECT played_on FROM matches WHERE id=?", (link["match_id"],)).fetchone()["played_on"]
        details["matchDayPassed"] = played_on is not None and now >= _end_of_match_day(played_on)
    fail("LINK_CLOSED", "The link is closed", 410, **details)


# --- registrations through a link -----------------------------------------------------------------------

def signup_limit(db, link, now: float) -> tuple[str | None, float | None]:
    """(None, None) while the link opens accounts, else which limit is reached: ("CREATOR", when it opens again)
    or ("LINK", None). The creator's limit is named first, because a renewed link does not lift it."""
    if link["created_by"] is not None:
        # The oldest of the newest SIGNUPS_PER_CREATOR. When it leaves the window one place is free.
        oldest = db.execute("SELECT at FROM link_signups WHERE creator_id=? AND at > ? ORDER BY at DESC LIMIT 1 OFFSET ?",
                            (link["created_by"], now - SIGNUP_WINDOW_DAYS * DAY_SECONDS, SIGNUPS_PER_CREATOR - 1)).fetchone()
        if oldest is not None:
            return "CREATOR", oldest["at"] + SIGNUP_WINDOW_DAYS * DAY_SECONDS
    return ("LINK", None) if link["signups"] >= SIGNUPS_PER_LINK else (None, None)


def count_signup(db, link, user_id: str, now: float) -> None:
    """Count the account `user_id` that the link opened, in the transaction that stores the account.

    The creator's count has rows of its own: deleting a team deletes its links, and must not start the count again.
    """
    db.execute("UPDATE share_links SET signups = signups + 1 WHERE token_hash=?", (link["token_hash"],))
    if link["created_by"] is not None:
        db.execute("INSERT INTO link_signups(creator_id, user_id, at) VALUES(?,?,?)", (link["created_by"], user_id, now))


# --- what the captain sees ------------------------------------------------------------------------------

def invite_payload(db, pool_id: str, seats: dict[str, Any], now: float,
                   secrets: tuple[str, str] | None = None) -> dict[str, Any] | None:
    """The newest link of the pool as its captain or organiser sees it, or None when the pool never had one.

    `seats` is the seat part of the answer. `secrets` is what create() returned: only the answer to the request
    that made the link carries the token and the code.
    """
    link = newest_of_pool(db, pool_id)
    if link is None:
        return None
    end = end_of(link, now)
    reached, until = signup_limit(db, link, now) if end is None else (None, None)
    payload = {"kind": link["kind"], "state": "LIVE" if end is None else "CLOSED",
               "closedReason": None if end is None else end[0], "expiresAt": iso_time(link["expires_at"]),
               "seats": seats, "signupLimitReached": reached}
    if until is not None:
        payload["signupLimitUntil"] = iso_time(until)
    if secrets is not None:
        token, code = secrets
        # The server has no public address yet, so the link has none either.
        payload.update(token=token, code=code, url=None)
    return payload


def sweep(db, now: float) -> tuple[int, int]:
    """Delete the tombstones and the sign-up rows whose time is over. Returns how many of each went."""
    tombstones = db.execute("DELETE FROM share_links WHERE closed_at <= ?", (now - TOMBSTONE_DAYS * DAY_SECONDS,)).rowcount
    signups = db.execute("DELETE FROM link_signups WHERE at <= ?", (now - SIGNUP_WINDOW_DAYS * DAY_SECONDS,)).rowcount
    return tombstones, signups
