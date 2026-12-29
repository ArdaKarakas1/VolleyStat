"""Copies of the database in a folder that the operator names (docs/ADR.md, ADR-0125).

The feature is off until the operator sets VOLLEYSTAT_BACKUP_DIR or runs `python -m app.admin backup --to FOLDER`.
It sends nothing over a network. A copy holds the database without the rows of STRIPPED. It never holds the videos
and never the link key, which lies outside the storage folder.

The app promises that the server deletes what a person deletes. A copy from before the deletion would break that, so
the copies follow every deletion:

1. A deletion commits its rows and a new random mark in one transaction (db.DELETIONS), and the route empties the
   write-ahead log and answers. Nobody waits for the copies.
2. Within PASS_SECONDS the thread below finds copies with another mark in its table. The name of a copy carries the
   mark that the database had when the copy was made, so a copy with another mark is from before a deletion.
3. It copies the database with sqlite3's backup into a file of its own in the folder. One read transaction gives one
   moment of the database, no write waits for it, and the writer lock stays free.
4. It checks that file, deletes the rows of STRIPPED in it, and lets SQLite write the rest into a second file.
   secure_delete overwrites a deleted row, but the parts of a page that a row left when SQLite moved it to another
   page can keep its text. The second file holds only live rows.
5. It checks the second file, flushes it to the disk, writes the copy down in its table, gives the file its name, and
   flushes the folder.
6. Only then it removes every copy with another mark: first the file, then its row.

What a crash leaves at each step: before 1 commits, nothing happened. After 1 the new mark is in the file, and the
next start goes on at 2. In 3 and 4 it leaves files without the name of a copy, which the next pass removes. In 5 it
leaves a row without a file or a whole file, and the next pass sets the table right by the names in the folder. In 6 it
leaves some old copies, and their rows still say so.

An unplugged disk is a folder that is not there. The table remembers its copies, so the server knows, also after a
restart, that copies from before a deletion exist. It says so once, looks for the folder at every pass, and goes on at
2 when the folder is back. The server never makes the folder: a missing folder on /Volumes/X or D:\\ means a missing
disk far more often than a new folder, and a folder made there by mistake would lie on the disk of the system. Some
systems leave an empty folder where the disk was. So a folder where the server made copies, and that shows none of
them, counts as another folder, and the server writes nothing there until the disk is back or the operator says
`backup --forget`.
"""
from __future__ import annotations

import logging
import os
import re
import secrets
import shutil
import sqlite3
import sys
import threading
import time
from contextlib import closing, contextmanager, suppress
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path, PurePath
from urllib.parse import quote

from . import db as database
from .deletion import MediaFiles
from .storagelock import BACKUP_LOCK_FILE, StorageInUse, StorageLock

log = logging.getLogger(__name__)

SETTING = "VOLLEYSTAT_BACKUP_DIR"
DATABASE = "volleystat.sqlite3"
NO_DELETION = "0" * 16

# What a copy never holds. Sessions, phones and one-time codes would let somebody in again who signed out or whose
# password changed since. Attempts to join and links belong to an hour or a week that is over when a copy is needed,
# and the key of the links' codes is in no copy anyway. The sweep deletes the rows of joining every day, and without
# them no copy has to follow that. The table of the copies speaks of the folders of one server.
STRIPPED = ("join_attempts", "share_links", "link_signups", "sessions", "login_devices", "operator_codes", "backup_copies")

# One copy for each of the last seven days that have one. A team plays every week, so a mistake that nobody notices
# before the next match still has a copy from before it.
KEEP_DAYS = 7
# The next daily copy comes when the newest one is this old. The age is time of day, because the server is off every
# night: 24 hours of its own running time would make one copy in several evenings. Less than a day, so that a server
# that starts a little earlier than yesterday still makes today's copy.
DUE_SECONDS = 20 * 3600.0
# How soon the copies follow a deletion. A pass reads two small tables.
PASS_SECONDS = 15.0
# A copy that failed is tried again after this long, not at every pass: each try may fill the disk of the folder.
RETRY_SECONDS = 600.0
STOP_JOIN_SECONDS = 5.0
# How long the command waits for a copy that the server is making.
LOCK_WAIT_SECONDS = 60.0
THREAD_NAME = "volleystat-backup"
# Pages for one step of a copy, and instructions of SQLite between two looks at the stop signal.
STEP_PAGES = 1024
STEP_INSTRUCTIONS = 100_000
# Room the folder needs beside twice the database.
SPARE_BYTES = 16 * 1024 * 1024

_NAME = re.compile(r"volleystat-(\d{8}T\d{6}Z)-([0-9a-f]{8})-([0-9a-f]{16})\.sqlite3")
_STAMP = "%Y%m%dT%H%M%SZ"
# Files on the way to a copy. No name of a copy starts like this.
_UNFINISHED = ".volleystat-unfinished-"
_SIDECARS = ("", "-journal", "-wal", "-shm")


class Refused(Exception):
    """What stops a copy or a restore. `code` names the reason, and the operator's commands have their own words for
    it (admin.py). str() is the line of the server's log."""

    LINES = {
        "NOT_FULL_PATH": "{setting} needs the full path of a folder, and {folder!r} is not one.",
        "INSIDE_STORAGE": "The backup folder {folder} must lie outside the storage folder {storage}: whatever takes"
                          " the storage would take the copies with it.",
        "FOLDER_MISSING": "The backup folder {folder} is not there. Plug its disk in, or make the folder if it is new.",
        "NOT_THE_FOLDER": "The server made copies in the backup folder {folder}, and it shows none of them now, so it"
                          " may be the empty place of an unplugged disk. The server writes nothing there. If the"
                          " copies are gone for good, run: python -m app.admin backup --forget \"{folder}\"",
        "OTHER_STORAGE": "The copies in the backup folder {folder} belong to the storage folder {storage}, which still"
                         " exists. The server leaves them alone. Name another backup folder, or remove that storage.",
        "NO_SPACE": "The backup folder {folder} has {free} bytes free and a copy needs {needed}.",
        "DAMAGED": "A copy of the database {file} failed its check ({reason}). The database or the disk of the backup"
                   " folder {folder} may be damaged. The server keeps the older copies.",
        "COPY_DAMAGED": "The new copy in {folder} failed its check. The server removed it and keeps the older ones.",
        "BUSY": "Another process makes a copy of the database at this moment.",
        "FAILED": "The backup folder {folder} can not be used: {reason}.",
        "NO_FILE": "The file {file} is not there.",
        "NOT_A_COPY": "The file {file} is no database of VolleyStat.",
        "UNUSABLE": "The file {file} can not be used ({reason}).",
        "NEWER": "Server {version} made the file {file}, and this server is {own}.",
        "HAS_DATABASE": "The storage folder {storage} already holds a database ({file}).",
        "IN_USE": "A server runs on the storage folder {storage}.",
        "NOT_KNOWN": "The server made no copy in {folder}.",
        "STILL_THERE": "The backup folder {folder} still shows copies of this server.",
    }

    def __init__(self, code: str, **values):
        super().__init__(code)
        self.code, self.values = code, values

    def __str__(self) -> str:
        return self.LINES[self.code].format(**self.values)


class Stopped(Exception):
    """The server stops while it makes a copy."""


@dataclass(frozen=True)
class Copy:
    """One finished copy, by its name and its size."""
    folder: Path
    name: str
    at: float
    storage_id: str
    mark: str
    size: int

    @property
    def path(self) -> Path:
        return self.folder / self.name


@dataclass(frozen=True)
class Kept:
    """What one look at a folder did: the copy it made, if any, and how many it removed because they were from before
    a deletion."""
    made: Copy | None
    outdated: int


# --- the folder ---------------------------------------------------------------------------------------------

def backup_folder(named: str | Path, storage: Path) -> Path:
    """The full path of a folder for copies. Raises Refused when it is the storage folder or lies in it."""
    # The path as the operator wrote it is what the server remembers. The real path of a disk that is unplugged can
    # differ from the real path of the same disk when it is there.
    folder = Path(os.path.abspath(named))
    inside = _real(storage)
    for candidate in (_real(folder), *_real(folder).parents):
        # samefile also knows a folder on a system that does not tell upper from lower case.
        if candidate == inside or (candidate.exists() and inside.exists() and os.path.samefile(candidate, inside)):
            raise Refused("INSIDE_STORAGE", folder=folder, storage=storage)
    return folder


def _real(path: Path) -> Path:
    return Path(os.path.realpath(path))


def configured_folder(storage: Path) -> Path | None:
    """The folder of VOLLEYSTAT_BACKUP_DIR, or None when the operator set none."""
    named = os.environ.get(SETTING, "").strip()
    if not named:
        return None
    # As with the link key: a relative path would mean another folder for every folder the server starts in.
    if not os.path.isabs(named):
        raise Refused("NOT_FULL_PATH", setting=SETTING, folder=named)
    return backup_folder(named, storage)


def same_disk(folder: Path, storage: Path) -> bool:
    """Whether both folders seem to lie on one disk. Two partitions of one disk look like two disks here."""
    return folder.stat().st_dev == storage.stat().st_dev


def _copies_in(folder: Path, storage_id: str | None = None) -> list[Copy]:
    """The finished copies in the folder, newest first: those of one storage, or all."""
    found = []
    for path in folder.iterdir():
        parts = _NAME.fullmatch(path.name)
        if parts is None or storage_id not in (None, parts[2]):
            continue
        with suppress(ValueError, FileNotFoundError):
            at = datetime.strptime(parts[1], _STAMP).replace(tzinfo=timezone.utc).timestamp()
            found.append(Copy(folder, path.name, at, parts[2], parts[3], path.stat().st_size))
    return sorted(found, key=lambda copy: copy.name, reverse=True)


def _private_file(path: Path) -> Path:
    """An empty file that only the user of the server may read, where the system knows such rights. SQLite writes
    into it and keeps them."""
    os.close(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
    return path


def _flush(path: Path) -> None:
    """Wait until the bytes of a finished file are on its disk."""
    # Windows flushes only a file that is open for writing.
    fd = os.open(path, os.O_RDWR | getattr(os, "O_BINARY", 0))
    try:
        if sys.platform == "darwin":
            # fsync of macOS stops at the cache of the drive, and a disk that is unplugged loses that cache.
            import fcntl
            with suppress(OSError):
                fcntl.fcntl(fd, fcntl.F_FULLFSYNC)
                return
        os.fsync(fd)
    finally:
        os.close(fd)


def _flush_folder(folder: Path) -> None:
    """Wait until a new name is on the disk. Windows opens no folder and needs no flush of one."""
    with suppress(OSError):
        fd = os.open(folder, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def _remove(path: Path) -> None:
    """Remove a file on the way to a copy, with what SQLite put beside it."""
    for suffix in _SIDECARS:
        with suppress(OSError):
            path.with_name(path.name + suffix).unlink(missing_ok=True)


# --- the database -------------------------------------------------------------------------------------------

def _uri(path: PurePath, mode: str) -> str:
    """The address SQLite opens a file by. Path.as_uri() writes a folder of a Windows network as a host, which SQLite
    refuses; it wants the two slashes of such a path after the three of the address."""
    text = path.as_posix()
    return "file://" + ("" if text.startswith("/") else "/") + quote(text, safe="/:") + f"?mode={mode}"


def _open(path: Path, mode: str) -> sqlite3.Connection:
    """A connection to a file that has to be there: sqlite3.connect() alone would make an empty one."""
    return sqlite3.connect(_uri(path.absolute(), mode), uri=True, timeout=database.BUSY_SECONDS, isolation_level=None)


def _state(db) -> tuple[str | None, str]:
    """The name of this storage in the names of its copies, and the mark of its last deletion."""
    row = db.execute("SELECT storage_id, deletion_mark FROM backup_state WHERE id = 1").fetchone()
    return (row[0], row[1]) if row is not None else (None, NO_DELETION)


def _schema(db) -> list[tuple]:
    return [tuple(row) for row in db.execute("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY type, name")]


def _damage(db) -> str | None:
    """What SQLite's own check finds first, or None."""
    try:
        found = db.execute("PRAGMA integrity_check(1)").fetchone()[0]
    except sqlite3.DatabaseError as error:
        if getattr(error, "sqlite_errorcode", None) == sqlite3.SQLITE_INTERRUPT:
            raise
        return str(error)
    return None if found == "ok" else " ".join(str(found).split())


def _strip(db) -> None:
    for table in STRIPPED:
        db.execute(f"DELETE FROM {table}")


class Backups:
    """Makes, counts and removes the copies of one storage. The server's thread and the command both use it."""

    def __init__(self, storage: Path, connect, version: str, clock=time, stopping: threading.Event | None = None):
        self.storage = storage
        self._file = storage / DATABASE
        self._connect = connect
        self._version = version
        self._clock = clock
        self._stopping = stopping or threading.Event()
        # When this process made its last copy in a folder, by the monotonic clock.
        self._made: dict[Path, float] = {}

    def known(self) -> tuple[str, list[Copy]]:
        """The mark of the last deletion, and every copy that the table remembers, newest first."""
        with self._connect() as db:
            storage_id, mark = _state(db)
            rows = db.execute("SELECT * FROM backup_copies ORDER BY name DESC").fetchall()
        return mark, [Copy(Path(row["folder"]), row["name"], row["copied_at"], storage_id, row["deletion_mark"],
                           row["size_bytes"]) for row in rows]

    def due(self, folder: Path, copies: list[Copy]) -> bool:
        """Whether the folder waits for its daily copy."""
        if not copies:
            return True
        age = self._clock.time() - max(copy.at for copy in copies)
        if age >= 0:
            return age >= DUE_SECONDS
        # The newest copy is from the future: the clock of the computer was wrong then or is wrong now. Its age would
        # say "not yet" for as long as the clock was wrong, so this process goes by its own copies.
        made = self._made.get(folder)
        return made is None or self._clock.monotonic() - made >= DUE_SECONDS

    def keep(self, folder: Path, daily: bool = False, at_once: bool = False, wait: float = 0.0) -> Kept:
        """Bring the folder in order: a fresh copy when one is owed, and none that is older than a deletion.

        A copy is owed after a deletion, when the daily one is due (`daily`), and when the caller says so (`at_once`).
        Raises Refused when the folder can not be used.
        """
        with self._alone(wait):
            try:
                if not folder.is_dir():
                    raise Refused("FOLDER_MISSING", folder=folder)
                return self._keep(folder, daily, at_once)
            except (OSError, sqlite3.Error) as error:
                if self._stopping.is_set():
                    raise Stopped from None
                # SQLite tells a damaged file (DatabaseError itself) from a disk that is full or gone.
                code = "DAMAGED" if type(error) is sqlite3.DatabaseError else "FAILED"
                raise Refused(code, folder=folder, file=self._file,
                              reason=getattr(error, "strerror", None) or error) from error

    def _keep(self, folder: Path, daily: bool, at_once: bool) -> Kept:
        storage_id = self._storage_id()
        copies = self._look(folder, storage_id)
        mark = self.known()[0]
        outdated = [copy for copy in copies if copy.mark != mark]
        current = [copy for copy in copies if copy.mark == mark]
        owed = at_once or bool(outdated and not current) or (daily and self.due(folder, copies))
        if owed or outdated:
            self._refuse_copies_of_another(folder, copies)
        made = None
        if owed:
            made = self._make(folder, storage_id)
            self._made[folder] = self._clock.monotonic()
            # A deletion during the copy is not in it. The mark of the copy says so, and the next pass goes on.
            outdated = [copy for copy in copies if copy.mark != made.mark]
            current = [made, *(copy for copy in copies if copy.mark == made.mark and copy.name != made.name)]
        self._drop(folder, outdated)
        self._drop(folder, self._thin(current, made))
        return Kept(made, len(outdated))

    def forget(self, folder: Path) -> int:
        """Forget the copies of a folder that is gone for good, and return how many of them were from before a
        deletion. Raises Refused while the folder still shows them, because then they can be removed."""
        with self._alone(LOCK_WAIT_SECONDS):
            mark, copies = self.known()
            copies = [copy for copy in copies if copy.folder == folder]
            if not copies:
                raise Refused("NOT_KNOWN", folder=folder)
            if any(copy.path.is_file() for copy in copies):
                raise Refused("STILL_THERE", folder=folder)
            with self._connect(write=True) as db:
                db.execute("DELETE FROM backup_copies WHERE folder=?", (str(folder),))
        return sum(copy.mark != mark for copy in copies)

    @contextmanager
    def _alone(self, wait: float):
        lock = StorageLock(self.storage, BACKUP_LOCK_FILE)
        deadline = time.monotonic() + wait
        while True:
            try:
                lock.acquire()
                break
            except StorageInUse:
                if time.monotonic() >= deadline:
                    raise Refused("BUSY") from None
                time.sleep(0.1)
        try:
            yield
        finally:
            lock.release()

    def _storage_id(self) -> str:
        with self._connect() as db:
            storage_id = _state(db)[0]
        if storage_id is None:
            with self._connect(write=True) as db:
                db.execute("INSERT INTO backup_state(id, storage_id) VALUES(1, ?)"
                           " ON CONFLICT(id) DO UPDATE SET storage_id = excluded.storage_id", (secrets.token_hex(4),))
                storage_id = _state(db)[0]
        return storage_id

    def _look(self, folder: Path, storage_id: str) -> list[Copy]:
        """The copies of this storage in the folder, with the table set right by them. The files on the way to a copy
        go: this process holds the lock, so whoever made them is gone."""
        found = {copy.name: copy for copy in _copies_in(folder, storage_id)}
        with self._connect() as db:
            rows = {row["name"]: bool(row["whole"]) for row in db.execute(
                "SELECT name, whole FROM backup_copies WHERE folder=?", (str(folder),))}
        whole = {name for name, done in rows.items() if done}
        if whole and not whole & found.keys():
            raise Refused("NOT_THE_FOLDER", folder=folder)
        for path in folder.glob(f"{_UNFINISHED}{storage_id}-*"):
            _remove(path)
        if whole != found.keys() or whole != rows.keys():
            with self._connect(write=True) as db:
                db.executemany("DELETE FROM backup_copies WHERE folder=? AND name=?",
                               [(str(folder), name) for name in rows.keys() - found.keys()])
                for name in found.keys() - whole:
                    self._write_down(db, found[name], whole=True)
        return list(found.values())

    @staticmethod
    def _write_down(db, copy: Copy, whole: bool) -> None:
        db.execute("INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole)"
                   " VALUES(?,?,?,?,?,?) ON CONFLICT(folder, name) DO UPDATE SET whole = excluded.whole,"
                   " size_bytes = excluded.size_bytes",
                   (str(copy.folder), copy.name, copy.mark, copy.at, copy.size, int(whole)))

    def _refuse_copies_of_another(self, folder: Path, copies: list[Copy]) -> None:
        """Stop before this storage replaces the copies of the storage it was restored from. A restore keeps the name
        of the storage, so that the copies in the folder stay under the rule. While the older storage still exists,
        for instance during a rehearsal, they are its copies."""
        if not copies:
            return
        with suppress(sqlite3.Error, OSError):
            with closing(_open(copies[0].path, "ro")) as db:
                row = db.execute("SELECT copied_from FROM backup_state WHERE id = 1").fetchone()
            origin = row[0] if row is not None else None
            other = Path(origin or self.storage) / DATABASE
            if not other.is_file() or os.path.samefile(other, self._file):
                return
            with closing(_open(other, "rw")) as db:
                theirs = _state(db)[0]
            if theirs == copies[0].storage_id:
                raise Refused("OTHER_STORAGE", folder=folder, storage=origin)

    def _drop(self, folder: Path, copies: list[Copy]) -> None:
        for copy in copies:
            copy.path.unlink(missing_ok=True)
            with self._connect(write=True) as db:
                db.execute("DELETE FROM backup_copies WHERE folder=? AND name=?", (str(folder), copy.name))

    @staticmethod
    def _thin(copies: list[Copy], made: Copy | None) -> list[Copy]:
        """The copies that go: all but the newest one of each of the last KEEP_DAYS days that have one. The copy that
        was just made stays, also when a wrong clock dates others after it."""
        kept: dict[str, Copy] = {}
        for copy in sorted(copies, key=lambda copy: copy.name, reverse=True):
            day = copy.name[:len("volleystat-20260101")]
            if day not in kept and len(kept) < KEEP_DAYS:
                kept[day] = copy
        return [copy for copy in copies if copy not in kept.values() and copy != made]

    # --- making one copy ---

    def _make(self, folder: Path, storage_id: str) -> Copy:
        size = sum(path.stat().st_size for path in (self._file, self._file.with_name(DATABASE + "-wal"))
                   if path.exists())
        needed, free = 2 * size + SPARE_BYTES, shutil.disk_usage(folder).free
        if free < needed:
            raise Refused("NO_SPACE", folder=folder, free=free, needed=needed)
        unfinished = folder / f"{_UNFINISHED}{storage_id}-{secrets.token_hex(4)}"
        raw, clean = unfinished.with_name(unfinished.name + ".raw"), unfinished.with_name(unfinished.name + ".new")
        try:
            at, mark = self._copy(_private_file(raw))
            self._rebuild(raw, clean, at, folder)
            _flush(clean)
            stamp = datetime.fromtimestamp(at, timezone.utc).strftime(_STAMP)
            copy = Copy(folder, f"volleystat-{stamp}-{storage_id}-{mark}.sqlite3", at, storage_id, mark,
                        clean.stat().st_size)
            # The table hears of the copy before the folder does: a server that dies in between knows of a copy that
            # does not exist, and never the other way round.
            with self._connect(write=True) as db:
                self._write_down(db, copy, whole=False)
            os.replace(clean, copy.path)
            _flush_folder(folder)
            with self._connect(write=True) as db:
                self._write_down(db, copy, whole=True)
            return copy
        finally:
            _remove(raw)
            _remove(clean)

    def _copy(self, raw: Path) -> tuple[int, str]:
        """Copy one moment of the database into `raw`. Returns the time and the mark of that moment."""
        def go_on(_status, _remaining, _total) -> None:
            if self._stopping.is_set():
                raise Stopped

        with closing(_open(self._file, "rw")) as source, closing(_open(raw, "rw")) as target:
            source.execute("PRAGMA query_only=ON")
            target.execute("PRAGMA locking_mode=EXCLUSIVE")
            # _flush() waits for the disk once, at the end.
            target.execute("PRAGMA synchronous=OFF")
            # A plain read transaction: the pages of one moment stay readable for it, and writers go on in the
            # write-ahead log. Without it every write of the server would start the copy again.
            source.execute("BEGIN")
            mark = _state(source)[1]
            at = int(self._clock.time())
            source.backup(target, pages=STEP_PAGES, progress=go_on)
            source.execute("COMMIT")
        # A deletion during the copy could not empty the log, because the copy was still reading it.
        database.empty_write_ahead_log(self._file)
        return at, mark

    def _rebuild(self, raw: Path, clean: Path, at: int, folder: Path) -> None:
        """Check the raw copy, strip it, and write what is left into `clean`, which is checked as well."""
        with closing(_open(raw, "rw")) as db:
            db.set_progress_handler(self._stopping.is_set, STEP_INSTRUCTIONS)
            db.execute("PRAGMA locking_mode=EXCLUSIVE")
            db.execute("PRAGMA synchronous=OFF")
            # The copy carries the journal mode of the server along, and with it the need for two more files.
            db.execute("PRAGMA journal_mode=DELETE")
            db.execute("PRAGMA journal_mode=MEMORY")
            damage = _damage(db)
            if damage is not None:
                raise Refused("DAMAGED", folder=folder, file=self._file, reason=damage)
            schema = _schema(db)
            _strip(db)
            db.execute("UPDATE backup_state SET copied_at=?, copied_from=?, server_version=? WHERE id = 1",
                       (_iso(at), str(self.storage), self._version))
            db.execute("VACUUM INTO ?", (str(_private_file(clean)),))
        with closing(_open(clean, "ro")) as db:
            db.set_progress_handler(self._stopping.is_set, STEP_INSTRUCTIONS)
            if _damage(db) is not None or _schema(db) != schema:
                raise Refused("COPY_DAMAGED", folder=folder)


def _iso(at: float) -> str:
    return datetime.fromtimestamp(at, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# --- the thread of the server -------------------------------------------------------------------------------

class Keeper:
    """Looks after the copies while the server runs: run_once() at the start and every PASS_SECONDS, on a daemon
    thread. It runs without a folder in VOLLEYSTAT_BACKUP_DIR too, because the command may have made copies."""

    def __init__(self, storage: Path, connect, configured: Path | None, version: str, clock=time):
        self.configured = configured
        self._stopping = threading.Event()
        self._backups = Backups(storage, connect, version, clock, self._stopping)
        self._clock = clock
        self._thread: threading.Thread | None = None
        # The folder of the setting was in order once since the start.
        self._seen = False
        # What the log said last about a folder, and when a folder that failed is tried again.
        self._said: dict[Path, str] = {}
        self._retry: dict[Path, float] = {}

    def start(self) -> None:
        self._stopping.clear()
        self._thread = threading.Thread(target=self._loop, name=THREAD_NAME, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        """Stop the thread. A copy on its way ends at its next step and leaves no name of a copy behind."""
        self._stopping.set()
        if self._thread is not None:
            self._thread.join(STOP_JOIN_SECONDS)
            self._thread = None

    def _loop(self) -> None:
        while not self._stopping.is_set():
            self.run_once()
            self._stopping.wait(PASS_SECONDS)

    def run_once(self) -> None:
        """One pass over the folder of the setting and every folder that holds a copy from before a deletion."""
        try:
            mark, copies = self._backups.known()
        except Exception:
            log.exception("The server could not read which copies of the database exist")
            return
        folders = dict.fromkeys(copy.folder for copy in copies)
        if self.configured is not None:
            folders = {self.configured: None, **folders}
        for folder in folders:
            there = [copy for copy in copies if copy.folder == folder]
            outdated = sum(copy.mark != mark for copy in there)
            daily = folder == self.configured
            # Without a reason the folder is left alone, so that its disk may sleep.
            if outdated or (daily and (not self._seen or self._backups.due(folder, there))):
                self._look_after(folder, daily, outdated)

    def _look_after(self, folder: Path, daily: bool, outdated: int) -> None:
        if self._clock.monotonic() < self._retry.get(folder, float("-inf")):
            return
        try:
            kept = self._backups.keep(folder, daily=daily)
        except Stopped:
            return
        except Refused as problem:
            if problem.code == "BUSY":
                return
            if problem.code not in ("FOLDER_MISSING", "NOT_THE_FOLDER"):
                self._retry[folder] = self._clock.monotonic() + RETRY_SECONDS
            self._say(folder, str(problem) + (
                f" Copies there from before a deletion: {outdated}. They still hold what was deleted, and the server"
                " replaces them once it can." if outdated else ""))
            return
        except Exception:
            self._retry[folder] = self._clock.monotonic() + RETRY_SECONDS
            log.exception("The copies in the backup folder %s could not be looked after", folder)
            return
        self._retry.pop(folder, None)
        if daily and not self._seen:
            self._seen = True
            log.warning("The server copies its database into the backup folder %s. The copies hold no videos and no"
                        " invites: if the disk of the server fails, the videos are lost, and the captains renew their"
                        " invites.", folder)
            if same_disk(folder, self._backups.storage):
                log.warning("The backup folder %s seems to be on the same disk as the storage folder. If that disk"
                            " fails, the copies are lost with it.", folder)
        if self._said.pop(folder, None) is not None:
            log.warning("The backup folder %s is in order again. Copies from before a deletion that the server"
                        " removed: %d.", folder, kept.outdated)

    def _say(self, folder: Path, text: str) -> None:
        # The same problem comes back at every pass. The log hears of it once, and again when it changes.
        if self._said.get(folder) != text:
            self._said[folder] = text
            log.warning("%s", text)


# --- restoring ----------------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Restored:
    """What a restore found: the time of the copy (None for a database that is no copy), and what is missing."""
    copied_at: str | None
    accounts: int
    matches: int
    videos: int
    missing_videos: int
    unknown_files: int
    newer: str | None


def _version(text: str) -> list[int]:
    return [int(part) for part in re.findall(r"\d+", text)]


def restore(source: Path, storage: Path, version: str) -> Restored:
    """Make the database of an empty storage folder from a copy. Raises Refused, and then no database is there.

    The folder may hold the videos: after a damaged database they are whole, and the copy still knows them.
    """
    if not source.is_file():
        raise Refused("NO_FILE", file=source)
    storage.mkdir(parents=True, exist_ok=True, mode=0o700)
    # The lock of the server, so none starts on the folder before its database is whole.
    lock = StorageLock(storage)
    try:
        lock.acquire()
    except StorageInUse:
        raise Refused("IN_USE", storage=storage) from None
    try:
        target = storage / DATABASE
        for suffix in _SIDECARS:
            # A log without its database belongs to a database that somebody moved away, and SQLite would read it.
            present = target.with_name(target.name + suffix)
            if present.exists():
                raise Refused("HAS_DATABASE", storage=storage, file=present.name)
        unfinished = storage / f"{_UNFINISHED}{secrets.token_hex(4)}.restore"
        try:
            _read_copy(source, _private_file(unfinished), version)
            found = _settle(unfinished, storage, source)
            _flush(unfinished)
            os.replace(unfinished, target)
            _flush_folder(storage)
        finally:
            _remove(unfinished)
    finally:
        lock.release()
    return found


def _read_copy(source: Path, unfinished: Path, version: str) -> None:
    """Copy the file into the storage folder and refuse what is damaged, foreign or newer than this server."""
    try:
        with closing(_open(source, "ro")) as copy, closing(_open(unfinished, "rw")) as db:
            damage = _damage(copy)
            if damage is not None:
                raise Refused("NOT_A_COPY" if "not a database" in damage else "UNUSABLE", file=source, reason=damage)
            tables = {row[0] for row in copy.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            if not {"matches", "uploads", "videos"} <= tables:
                raise Refused("NOT_A_COPY", file=source)
            if "backup_state" in tables:
                row = copy.execute("SELECT server_version FROM backup_state WHERE id = 1").fetchone()
                made_by = row[0] if row is not None else None
                if made_by is not None and _version(made_by) > _version(version):
                    raise Refused("NEWER", file=source, version=made_by, own=version)
            copy.backup(db)
    except (sqlite3.Error, OSError) as error:
        raise Refused("UNUSABLE", file=source, reason=error) from error


def _settle(unfinished: Path, storage: Path, source: Path) -> Restored:
    """Make the copy true for a server without the bytes and the sessions of the old one.

    An older copy gets its new tables and columns as an older storage does. A video whose bytes are gone keeps its
    row, its rallies and its report, and the server answers for it as for any lost file (VIDEO_FILE_MISSING). Its
    upload no longer counts against the quota, because it holds no byte. An unfinished upload ends: its bytes are gone
    or older than what the phone sent, and the app starts an upload that ended again from the first byte. A job that
    waited stays: the worker ends it with VIDEO_UNREADABLE when it finds no file.
    """
    database.migrate(unfinished)
    files = MediaFiles(storage)
    with closing(_open(unfinished, "rw")) as db:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA secure_delete=ON")
        db.execute("BEGIN")
        _strip(db)
        videos = db.execute("SELECT * FROM videos").fetchall()
        missing = [row for row in videos if not files.video(row).is_file()]
        db.executemany("UPDATE uploads SET status='DELETED' WHERE id=?", [(row["upload_id"],) for row in missing])
        db.execute("UPDATE uploads SET status='ABORTED', finalize_started_at=NULL, finalize_started_uptime=NULL,"
                   " finalize_token=NULL WHERE status IN ('UPLOADING', 'FINALIZING')")
        state = db.execute("SELECT * FROM backup_state WHERE id = 1").fetchone()
        db.execute("UPDATE backup_state SET copied_at=NULL, copied_from=NULL, server_version=NULL")
        counted = [db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] for table in ("users", "matches")]
        db.execute("COMMIT")
        # The file gets its name without a log beside it. The start of the server turns the log on again.
        db.execute("PRAGMA journal_mode=DELETE")
    media = storage / "media"
    unknown = {path for path in media.iterdir() if path.is_file()} if media.is_dir() else set()
    unknown -= {files.video(row) for row in videos}
    newer = None
    own = _NAME.fullmatch(source.name)
    if own is not None:
        newest = _copies_in(source.absolute().parent, own[2])[0].name
        newer = newest if newest > source.name else None
    return Restored(state["copied_at"] if state is not None else None, *counted, len(videos), len(missing),
                    len(unknown), newer)
