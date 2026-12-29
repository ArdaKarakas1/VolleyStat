"""Copies of the database in a folder that the operator names (docs/ADR.md, ADR-0125).

The feature is off until the operator sets VOLLEYSTAT_BACKUP_DIR or runs `python -m app.admin backup --to FOLDER`.
It sends nothing over a network. A copy holds the database without the rows of STRIPPED. It never holds the videos
and never the link key, which lies outside the storage folder.

The app promises that the server deletes what a person deletes. A copy from before the deletion would break that, so
the copies follow every deletion:

1. A deletion commits its rows and a new random mark in one transaction (db.DELETIONS), and the route empties the
   write-ahead log and answers. It does not wait for the new copy. One that reads the database at that moment holds the
   answer up for about three seconds at most, because the log can not be emptied before it is done.
2. Within PASS_SECONDS the thread below finds copies with another mark in its table. A copy with another mark is from
   before a deletion.
3. It makes an empty file of its own in the folder, writes it down in its table, and copies the database into it with
   sqlite3's backup. One read transaction gives one moment of the database, no write waits for it, and the writer lock
   stays free.
4. It checks that file, deletes the rows of STRIPPED in it, and lets SQLite write the rest into a second file.
   secure_delete overwrites a deleted row, but the parts of a page that a row left when SQLite moved it to another
   page can keep its text. The second file holds only live rows.
5. It checks the second file, flushes it to the disk, writes the copy down in its table, gives the file its name,
   removes the first file, and flushes the folder. The row of the first file goes last.
6. Only then it removes every copy with another mark: first the files, then their rows. When the disk has no room for a
   fresh copy beside several others, the oldest go before 3, and the newest one never does.

What a crash leaves at each step: before 1 commits, nothing happened. After 1 the new mark is in the file, and the
next start goes on at 2. In 3 and 4 it leaves files without the name of a copy, and in 5 perhaps a whole copy beside
them. The table names the folder since before the first byte, so the next pass visits it, also when no setting names
it, removes the unfinished files, and sets the table right by the names it finds. In 6 it leaves some old copies, and
their rows still say so.

An unplugged disk is a folder that is not there. The table remembers its copies, so the server knows, also after a
restart, that copies from before a deletion exist. It says so once, looks for the folder at every pass, and goes on at
2 when the folder is back. The server never makes the folder: a missing folder on /Volumes/X or D:\\ means a missing
disk far more often than a new folder, and a folder made there by mistake would lie on the disk of the system. Some
systems leave an empty folder where the disk was. So a folder where the server made copies, and that shows none at all,
counts as another folder, and the server writes nothing there until the disk is back or the operator says
`backup --forget`.

Two disks can take turns at one path. Each row carries a random name for the disk that stood in the folder. A row whose
file is gone from the disk that is there goes with it. A row of the other disk stays until that disk is back. The server
also looks into the folder of the setting whenever that folder changed, because it can show copies without a row.

A copy carries the paths of the folders along and not the rows, which are no longer true when somebody restores it. A
server that is made from it looks into each of them once, writes down what it finds, and goes on as before. Until then
nobody knows what those copies hold, and `status` says so. A server without VOLLEYSTAT_BACKUP_DIR leaves them alone: a
rehearsal runs like that, and they are the folders of the real server.

A copy without a row says by itself where it belongs. Its name carries the mark that the database had, and the copy holds
every mark that was drawn before. It is from before a deletion exactly when the newest mark of this database is not among
them. No date decides that, so it also holds after a restore from an old copy, when the folder has copies of a later
state. Those keep the promise of every deletion that the restored database knows. The server marks them as `later` and
leaves them alone, so an operator who took the wrong copy can still take the right one. The next deletion is one that they
do not know, and from then on they are old copies like all others.
"""
from __future__ import annotations

import errno
import json
import logging
import ntpath
import os
import re
import secrets
import shutil
import sqlite3
import sys
import threading
import time
import unicodedata
from contextlib import closing, contextmanager, suppress
from dataclasses import dataclass, replace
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
# them no copy has to follow that. The last two speak of one server and its files. Only the paths of the folders stay.
STRIPPED = ("join_attempts", "share_links", "link_signups", "sessions", "login_devices", "operator_codes", "backup_copies",
            "server_run")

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
# A copy dated later than this from now was made with a wrong clock. Two computers rarely agree to the second.
CLOCK_SLACK_SECONDS = 300.0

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
        "NOT_THE_FOLDER": "The server wrote files into the backup folder {folder}, and it shows none of them now, so it"
                          " may be the empty place of an unplugged disk. The server writes nothing there. If the"
                          " files are gone for good, run: python -m app.admin backup --forget {quoted}",
        "OTHER_DISK": "The server wrote files into the backup folder {folder} that are not there now: {count}. They may lie"
                      " on another disk that stood there before, and the server removes them when that disk is back. If it"
                      " is gone for good, run: python -m app.admin backup --forget {quoted}",
        "OTHER_STORAGE": "The copies in the backup folder {folder} belong to the storage folder {storage}, which still"
                         " exists. The server leaves them alone. Name another backup folder for this storage. If"
                         " {storage} is no longer in use, rename that folder.",
        "STAYS": "The server could not remove the old file {file} from the backup folder ({reason}). It tries again.",
        "NO_SPACE": "The backup folder {folder} has {free} bytes free and a copy needs {needed}. Make room there, or name"
                    " another folder.",
        "DAMAGED": "The database {file} or its new copy failed the check ({reason}). The database or the disk of the backup"
                   " folder {folder} may be damaged. The server did not touch the newest copy there.",
        "COPY_DAMAGED": "The new copy in {folder} failed its check, and the server removed it. It did not touch the newest"
                        " copy that was there before.",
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

    @classmethod
    def forgettable(cls, code: str, folder: Path, **values) -> Refused:
        """A reason whose line names the command that forgets the copies in the folder."""
        return cls(code, folder=folder, quoted=quoted(folder), **values)


def quoted(folder: Path) -> str:
    """The folder as an argument of a command line. The backslash at the end of D:\\ would make a letter of the quote
    after it, so Windows wants it twice."""
    text = str(folder)
    return f'"{text}{chr(92) if text.endswith(chr(92)) else ""}"'


class Stopped(Exception):
    """The server stops while it makes a copy."""


@dataclass(frozen=True)
class State:
    """What the copies of a database go by: the name of its storage in their names, None before the first one, the mark
    of its last deletion, the time of the copy it was restored from, None when somebody deleted something since, and the
    folders that the copy knew and no server looked into since."""
    storage_id: str | None
    mark: str
    restored_at: str | None
    unseen: tuple[Path, ...]


@dataclass(frozen=True)
class Copy:
    """One copy, by its name and its size. Without `whole` it is a file on the way to a copy, or was one when a process
    died. `mark` is the newest mark of this database that it holds, and `later` says that it can be newer than this
    database."""
    folder: Path
    name: str
    at: float
    storage_id: str
    mark: str
    size: int
    whole: bool = True
    disk: str = ""
    later: bool = False

    @property
    def path(self) -> Path:
        return self.folder / self.name


@dataclass(frozen=True)
class Kept:
    """What one look at a folder did: the copy it made, if any, how many it removed because they were from before a
    deletion, and what it could not remove."""
    made: Copy | None
    outdated: int
    problem: Refused | None = None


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
    try:
        return folder.stat().st_dev == storage.stat().st_dev
    except OSError:
        # The disk went a moment ago, so it is another one.
        return False


def in_checkout(folder: Path) -> bool:
    """Whether the folder lies in the folder of the program. Whoever deletes the project takes the copies along, and
    the storage folder lies there as well when no setting names one."""
    return _program(_real(Path(__file__))) in (_real(folder), *_real(folder).parents)


def _program(module: PurePath) -> PurePath:
    """The folder of the project, two above the package. An installation at the root of a disk has fewer folders, and
    the root itself is none: every folder lies in it."""
    return [parent for parent in module.parents[:3] if parent != parent.parent][-1]


def same_folder(one: Path, other: Path) -> bool:
    """Whether two paths name one folder: through a link, or in letters that the system takes for the same ones."""
    try:
        return os.path.samefile(one, other)
    except OSError:
        # One of them is not there, so only their letters can tell.
        return _spelling(str(one)) == _spelling(str(other))


def beside(folder: Path, others: tuple[Path, ...]) -> tuple[Path, ...]:
    """The others without this folder."""
    return tuple(other for other in others if not same_folder(other, folder))


def _spelling(path: str, platform: str = sys.platform) -> str:
    """What two spellings of one path have in common. Windows and macOS take D:\\Yedek and d:\\yedek for one folder, and
    macOS also takes an ş in one letter and an s with a cedilla after it for the same."""
    if platform == "win32":
        return ntpath.normcase(path)
    return unicodedata.normalize("NFC", path).casefold() if platform == "darwin" else path


def _place(folder: Path) -> tuple[str, int] | None:
    """Where the folder lies and when a name in it changed last, or None when it is not there."""
    try:
        found = folder.stat()
    except OSError:
        return None
    return f"{found.st_dev}:{found.st_ino}:", found.st_mtime_ns


def from_the_future(copy: Copy, now: float) -> bool:
    return copy.at > now + CLOCK_SLACK_SECONDS


def newer(copies: list[Copy], now: float) -> list[Copy]:
    """The copies to name to an operator who restored an older one. A wrong clock can date any copy into the future, so
    nobody is sent to such a copy."""
    return [copy for copy in copies if copy.later and not from_the_future(copy, now)]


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
    """Wait until new and removed names are on the disk. Raises OSError when the disk is gone. Windows opens no folder
    and needs no flush of one."""
    if sys.platform == "win32":
        return
    fd = os.open(folder, os.O_RDONLY)
    try:
        os.fsync(fd)
    except OSError as error:
        # Some network folders know no such flush.
        if error.errno in (errno.EIO, errno.ENXIO, errno.ENODEV):
            raise
    finally:
        os.close(fd)


def _remove(path: Path) -> bool:
    """Remove a file on the way to a copy, with what SQLite put beside it. Returns whether nothing of it stays."""
    clear = True
    for suffix in _SIDECARS:
        try:
            path.with_name(path.name + suffix).unlink(missing_ok=True)
        except OSError:
            clear = False
    return clear


# --- the database -------------------------------------------------------------------------------------------

def _uri(path: PurePath, mode: str) -> str:
    """The address SQLite opens a file by. Path.as_uri() writes a folder of a Windows network as a host, which SQLite
    refuses; it wants the two slashes of such a path after the three of the address."""
    text = path.as_posix()
    return "file://" + ("" if text.startswith("/") else "/") + quote(text, safe="/:") + f"?mode={mode}"


def _open(path: Path, mode: str) -> sqlite3.Connection:
    """A connection to a file that has to be there: sqlite3.connect() alone would make an empty one."""
    return sqlite3.connect(_uri(path.absolute(), mode), uri=True, timeout=database.BUSY_SECONDS, isolation_level=None)


def _state(db) -> State:
    row = db.execute("SELECT storage_id, restored_at, unseen_folders FROM backup_state WHERE id = 1").fetchone()
    storage_id, restored_at, unseen = row or (None, None, None)
    mark = db.execute("SELECT mark FROM deletion_marks ORDER BY id DESC LIMIT 1").fetchone() or (NO_DELETION,)
    return State(storage_id, mark[0], restored_at, tuple(Path(folder) for folder in json.loads(unseen or "[]")))


def _remember(db, unseen) -> None:
    db.execute("UPDATE backup_state SET unseen_folders=?", (json.dumps([str(folder) for folder in unseen]),))


def _placed(copy: Copy, state: State) -> Copy:
    """A copy that the table does not know, with what it is to a database in this state. Its mark is the one of its name,
    which is the newest one that it holds."""
    if copy.mark != state.mark and state.mark != NO_DELETION and not _holds(copy.path, state.mark):
        return copy
    # A copy that knows more deletions is newer, whatever the clock said. With the same ones only its date can tell.
    later = copy.mark != state.mark or (state.restored_at is not None and _iso(copy.at) > state.restored_at)
    return replace(copy, mark=state.mark, later=later)


def _holds(copy: Path, mark: str) -> bool:
    """Whether the copy was made after the deletion that drew the mark."""
    try:
        with closing(_open(copy, "ro")) as db:
            return db.execute("SELECT 1 FROM deletion_marks WHERE mark = ?", (mark,)).fetchone() is not None
    except sqlite3.DatabaseError as error:
        # A damaged file, and one without the table, prove nothing, and nobody could restore them. Any other error speaks
        # of the disk.
        if type(error) is sqlite3.DatabaseError or getattr(error, "sqlite_errorcode", None) == sqlite3.SQLITE_ERROR:
            return False
        raise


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
    """Delete what no copy holds. The paths of the folders outlive their rows."""
    folders = [Path(row[0]) for row in db.execute("SELECT DISTINCT folder FROM backup_copies ORDER BY folder")]
    _remember(db, [*folders, *_state(db).unseen])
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
        """The mark of the last deletion, and every file that the table remembers, the newest copy first."""
        with self._connect() as db:
            state = _state(db)
            rows = db.execute("SELECT * FROM backup_copies ORDER BY name DESC").fetchall()
        return state.mark, [Copy(Path(row["folder"]), row["name"], row["copied_at"], state.storage_id, row["deletion_mark"],
                                 row["size_bytes"], bool(row["whole"]), row["disk"],
                                 bool(row["later"]) and row["deletion_mark"] == state.mark) for row in rows]

    def unseen(self) -> tuple[Path, ...]:
        """The folders with copies from before a restore that no server looked into since."""
        with self._connect() as db:
            return _state(db).unseen

    def unknown(self, folder: Path) -> list[Copy]:
        """What the folder shows of this storage and the table does not know: after a restore, or when a disk is back that
        the operator forgot. The next look of the server writes it down."""
        with suppress(Refused, OSError, sqlite3.Error):
            rows, found, unfinished, _seen = self._files(folder)
            return [copy for name, copy in {**unfinished, **found}.items() if name not in rows]
        return []

    def due(self, folder: Path, copies: list[Copy]) -> bool:
        """Whether the folder waits for its daily copy."""
        copies = [copy for copy in copies if copy.whole and not copy.later]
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
                self._one_path(folder)
                return self._keep(folder, daily, at_once)
            except (OSError, sqlite3.Error) as error:
                if self._stopping.is_set():
                    raise Stopped from None
                # SQLite tells a damaged file (DatabaseError itself) from a disk that is full or gone.
                code = "DAMAGED" if type(error) is sqlite3.DatabaseError else "FAILED"
                raise Refused(code, folder=folder, file=self._file, reason=_reason(error)) from error

    def _keep(self, folder: Path, daily: bool, at_once: bool) -> Kept:
        storage_id = self._storage_id()
        problems: list[Refused] = []
        copies, disk = self._look(folder, problems)
        mark = self.known()[0]
        outdated = [copy for copy in copies if copy.mark != mark]
        current = [copy for copy in copies if copy.mark == mark]
        owed = at_once or bool(outdated and not current) or (daily and self.due(folder, copies))
        if owed or outdated:
            self._refuse_copies_of_another(folder, copies)
        made, removed = None, 0
        if current:
            # A whole copy from after the last deletion is there, so the older ones wait for no other.
            removed = self._drop(folder, outdated, problems)
            copies, outdated = current, []
        if owed:
            going = self._in_the_way(folder, copies, mark)
            if going:
                # They are what is left when the database is damaged, so none of them goes before its check.
                with closing(_open(self._file, "rw")) as db:
                    self._check(db, folder)
                gone = self._drop(folder, going, problems)
                removed += gone if outdated else 0
            made = self._make(folder, storage_id, disk)
            self._made[folder] = self._clock.monotonic()
            # A deletion during the copy is not in it. The mark of the copy says so, and the next pass goes on.
            outdated = [copy for copy in copies if copy.mark != made.mark]
            current = [made, *(copy for copy in copies if copy.mark == made.mark and copy.name != made.name)]
        removed += self._drop(folder, outdated, problems)
        self._drop(folder, self._thin(current, made), problems)
        mark, known = self.known()
        away = self._on_another_disk(folder, [copy for copy in known if copy.folder == folder and copy.disk != disk], mark)
        return Kept(made, removed, problems[0] if problems else away)

    def obstacle(self, folder: Path) -> Refused | None:
        """What would keep the server from a copy in the folder now, or None. It only looks."""
        try:
            if not folder.is_dir():
                return Refused("FOLDER_MISSING", folder=folder)
            mark = self.known()[0]
            rows, found, _unfinished, seen = self._files(folder)
            self._in_the_way(folder, list(found.values()), mark)
            return self._on_another_disk(folder, [copy for copy in rows.values() if copy.disk not in seen], mark)
        except Refused as problem:
            return problem
        except (OSError, sqlite3.Error) as error:
            return Refused("FAILED", folder=folder, reason=_reason(error))

    @staticmethod
    def _on_another_disk(folder: Path, rows: list[Copy], mark: str) -> Refused | None:
        """The reason for files that have to go and lie on a disk which stood in this folder before."""
        count = sum(copy.mark != mark or not copy.whole for copy in rows)
        return Refused.forgettable("OTHER_DISK", folder, count=count) if count else None

    def forget(self, folder: Path) -> int:
        """Forget the copies that the folder no longer shows, because they are gone for good, and return how many of
        them were from before a deletion. Raises Refused while it shows them all, because then they can be removed."""
        with self._alone(LOCK_WAIT_SECONDS):
            self._one_path(folder)
            mark, copies = self.known()
            copies = [copy for copy in copies if copy.folder == folder]
            unseen = self.unseen()
            left = beside(folder, unseen)
            if not copies and left == unseen:
                raise Refused("NOT_KNOWN", folder=folder)
            gone = [copy for copy in copies if not copy.path.is_file()]
            if not gone and (copies or self.unknown(folder)):
                raise Refused("STILL_THERE", folder=folder)
            with self._connect(write=True) as db:
                self._forget(db, folder, [copy.name for copy in gone])
                _remember(db, left)
        return sum(copy.mark != mark for copy in gone)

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
            storage_id = _state(db).storage_id
        if storage_id is None:
            storage_id = secrets.token_hex(4)
            with self._connect(write=True) as db:
                db.execute("INSERT INTO backup_state(id, storage_id) VALUES(1, ?)", (storage_id,))
        return storage_id

    def _one_path(self, folder: Path) -> None:
        """Write every row of this folder under the path that names it now. One folder under two paths would look like
        two: a copy made through one of them would be missing in the other. The path changes too when a disk comes back
        under another one, for instance as E: in place of D:. The server knows the disk by the place of the folder and by
        a file of the table that shows here while the old path is gone."""
        place = _place(folder)
        with self._connect() as db:
            rows = db.execute("SELECT folder, name, disk FROM backup_copies WHERE folder<>?", (str(folder),)).fetchall()
        moved = {(row["folder"], row["disk"]) for row in rows if same_folder(Path(row["folder"]), folder) or (
            place is not None and row["disk"].startswith(place[0]) and _place(Path(row["folder"])) is None
            and os.path.exists(folder / row["name"]))}
        if moved:
            with self._connect(write=True) as db:
                db.executemany("UPDATE OR REPLACE backup_copies SET folder=? WHERE folder=? AND disk=?",
                               [(str(folder), *other) for other in sorted(moved)])

    def _files(self, folder: Path) -> tuple[dict[str, Copy], dict[str, Copy], dict[str, Copy], set[str]]:
        """What the table knows of the folder and what the folder shows, by name: the rows, the copies of this storage,
        the newest first, its unfinished files, and the disks of the rows whose files are there. Raises Refused when there
        should be files and the folder shows nothing of this storage."""
        with self._connect() as db:
            state = _state(db)
        if state.storage_id is None:
            return {}, {}, {}, set()
        known = self.known()[1]
        paths = {path for path in dict.fromkeys(copy.folder for copy in known) if same_folder(path, folder)}
        rows = {copy.name: copy for copy in known if copy.folder in paths}
        found = {copy.name: replace(copy, mark=rows[copy.name].mark, later=rows[copy.name].later) if copy.name in rows
                 else _placed(copy, state) for copy in _copies_in(folder, state.storage_id)}
        unfinished = {path.name: Copy(folder, path.name, 0.0, state.storage_id, state.mark, 0, False)
                      for path in folder.glob(f"{_UNFINISHED}{state.storage_id}-*")}
        if (rows or beside(folder, state.unseen) != state.unseen) and not found and not unfinished:
            # Unfinished files without a copy are from the first try. When the folder lies where it lay then, somebody
            # tidied up, or another disk of the same make stands there. The server goes on, and their rows stay as those
            # of another disk.
            place = _place(folder)
            if not rows or place is None or any(row.whole or not row.disk.startswith(place[0]) for row in rows.values()):
                raise Refused.forgettable("NOT_THE_FOLDER", folder)
        return rows, found, unfinished, {row.disk for name, row in rows.items() if name in found or name in unfinished}

    def _look(self, folder: Path, problems: list[Refused]) -> tuple[list[Copy], str]:
        """The copies of this storage in the folder, newest first, with the table set right by them, and the name of
        the disk they lie on. The files on the way to a copy go: this process holds the lock, so whoever made them is
        gone."""
        rows, found, unfinished, seen = self._files(folder)
        # Copies that the table does not know, beside none that it knows, came with another disk or from before a
        # restore.
        disk = min(seen, default="") or (_place(folder) or ("",))[0] + secrets.token_hex(4)
        gone = {name for name, row in rows.items() if row.disk in seen and name not in found and name not in unfinished}
        gone |= self._unlink(folder, [copy.path for copy in unfinished.values()], problems)
        new = [replace(copy, disk=disk) for name, copy in found.items()
               if name not in rows or not rows[name].whole or rows[name].disk != disk]
        unseen = self.unseen()
        left = beside(folder, unseen)
        if new or gone & rows.keys() or left != unseen:
            with self._connect(write=True) as db:
                self._forget(db, folder, gone)
                for copy in new:
                    self._write_down(db, copy)
                _remember(db, left)
        return list(found.values()), disk

    @staticmethod
    def _write_down(db, copy: Copy) -> None:
        db.execute("INSERT INTO backup_copies(folder, name, deletion_mark, copied_at, size_bytes, whole, disk, later)"
                   " VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(folder, name) DO UPDATE SET whole = excluded.whole,"
                   " size_bytes = excluded.size_bytes, disk = excluded.disk",
                   (str(copy.folder), copy.name, copy.mark, copy.at, copy.size, int(copy.whole), copy.disk, int(copy.later)))

    @staticmethod
    def _forget(db, folder: Path, names) -> None:
        db.executemany("DELETE FROM backup_copies WHERE folder=? AND name=?", [(str(folder), name) for name in names])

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
                theirs = _state(db).storage_id
            if theirs == copies[0].storage_id:
                raise Refused("OTHER_STORAGE", folder=folder, storage=origin)

    @staticmethod
    def _unlink(folder: Path, paths, problems: list[Refused]) -> set[str]:
        """Remove the files and return the names of those that are gone for good. One that can not be removed holds
        no other up."""
        gone = set()
        for path in paths:
            try:
                path.unlink()
                gone.add(path.name)
            except FileNotFoundError:
                # It was there a moment ago, so perhaps its disk went. Its row stays, and the next look decides.
                continue
            except OSError as error:
                problems.append(Refused("STAYS", file=path, reason=_reason(error)))
        if gone:
            # A power cut can bring back a file whose removal is not on the disk yet. Its row goes after that, because
            # without it nobody would look into a folder that no setting names.
            _flush_folder(folder)
        return gone

    def _drop(self, folder: Path, copies: list[Copy], problems: list[Refused]) -> int:
        """Remove the copies, then their rows. Returns how many went."""
        gone = self._unlink(folder, [copy.path for copy in copies], problems)
        if gone:
            with self._connect(write=True) as db:
                self._forget(db, folder, gone)
        return len(gone)

    @staticmethod
    def _thin(copies: list[Copy], made: Copy | None) -> list[Copy]:
        """The copies that go: all but the newest one of each of the last KEEP_DAYS days that have one. The copy that
        was just made stays, also when a wrong clock dates others after it. Later copies are none of these days."""
        copies = [copy for copy in copies if not copy.later]
        kept: dict[str, Copy] = {}
        for copy in sorted(copies, key=lambda copy: copy.name, reverse=True):
            day = copy.name[:len("volleystat-20260101")]
            if day not in kept and len(kept) < KEEP_DAYS:
                kept[day] = copy
        return [copy for copy in copies if copy not in kept.values() and copy != made]

    # --- making one copy ---

    def _room(self, folder: Path) -> tuple[int, int]:
        """The bytes a copy needs in the folder, and the bytes its disk has free."""
        size = sum(path.stat().st_size for path in (self._file, self._file.with_name(DATABASE + "-wal"))
                   if path.exists())
        return 2 * size + SPARE_BYTES, shutil.disk_usage(folder).free

    def _in_the_way(self, folder: Path, copies: list[Copy], mark: str) -> list[Copy]:
        """The copies that have to go before a new one has room: first those from before a deletion, then the oldest. The
        newest one stays, so that a whole copy is there at any moment, and so do the later ones. Raises Refused when the
        disk is too small without the others too, and then none goes."""
        needed, free = self._room(folder)
        spare = sorted((copy for copy in copies if not copy.later), key=lambda copy: (copy.mark == mark, copy.name))[:-1]
        going: list[Copy] = []
        while free + _size(going) < needed:
            if len(going) == len(spare):
                raise Refused("NO_SPACE", folder=folder, free=free, needed=needed)
            going.append(spare[len(going)])
        return going

    def _make(self, folder: Path, storage_id: str, disk: str) -> Copy:
        # Another program can hold a file that had to go for this copy.
        self._in_the_way(folder, [], "")
        raw = _private_file(folder / f"{_UNFINISHED}{storage_id}-{secrets.token_hex(4)}.raw")
        clean, begun = raw.with_suffix(".new"), [raw.name]
        try:
            _flush_folder(folder)
            # The table hears of the folder before the first byte goes there. The file holds everything the database
            # holds, and when this process dies nobody else would know of it.
            with self._connect(write=True) as db:
                self._write_down(db, Copy(folder, raw.name, self._clock.time(), storage_id, _state(db).mark, 0, False, disk))
            at, mark = self._copy(raw)
            self._rebuild(raw, clean, at, folder)
            _flush(clean)
            stamp = datetime.fromtimestamp(at, timezone.utc).strftime(_STAMP)
            copy = Copy(folder, f"volleystat-{stamp}-{storage_id}-{mark}.sqlite3", at, storage_id, mark,
                        clean.stat().st_size, False, disk)
            begun.append(copy.name)
            with self._connect(write=True) as db:
                self._write_down(db, copy)
            os.replace(clean, copy.path)
            cleared = raw.is_file() and _remove(raw)
            _flush_folder(folder)
            copy = replace(copy, whole=True)
            with self._connect(write=True) as db:
                self._write_down(db, copy)
                self._forget(db, folder, [raw.name] if cleared else [])
            return copy
        except BaseException:
            self._give_up(folder, raw, clean, begun)
            raise

    def _give_up(self, folder: Path, raw: Path, clean: Path, begun: list[str]) -> None:
        """Remove what a copy left that did not come to its end. Its rows go only when its files were there to be
        removed: a disk that was pulled out still has them."""
        there = raw.is_file()
        clear = _remove(clean)
        if not (_remove(raw) and clear and there):
            return
        # The caller raises the reason why the copy failed. Rows that stay make the next pass look again.
        with suppress(Exception):
            _flush_folder(folder)
            # Asked before the lock of the writers: a disk that stops answering would hold up every write of the server.
            gone = [name for name in begun if not (folder / name).exists()]
            with self._connect(write=True) as db:
                self._forget(db, folder, gone)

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
            mark = _state(source).mark
            at = int(self._clock.time())
            source.backup(target, pages=STEP_PAGES, progress=go_on)
            source.execute("COMMIT")
        # A deletion during the copy could not empty the log, because the copy was still reading it.
        database.empty_write_ahead_log(self._file)
        return at, mark

    def _check(self, db, folder: Path) -> None:
        """Refuse the database, or its raw copy, when SQLite finds damage in it."""
        db.set_progress_handler(self._stopping.is_set, STEP_INSTRUCTIONS)
        damage = _damage(db)
        if damage is not None:
            raise Refused("DAMAGED", folder=folder, file=self._file, reason=damage)

    def _rebuild(self, raw: Path, clean: Path, at: int, folder: Path) -> None:
        """Check the raw copy, strip it, and write what is left into `clean`, which is checked as well."""
        with closing(_open(raw, "rw")) as db:
            db.execute("PRAGMA locking_mode=EXCLUSIVE")
            db.execute("PRAGMA synchronous=OFF")
            # The copy carries the journal mode of the server along, and with it the need for two more files.
            db.execute("PRAGMA journal_mode=DELETE")
            db.execute("PRAGMA journal_mode=MEMORY")
            self._check(db, folder)
            schema = _schema(db)
            _strip(db)
            db.execute("UPDATE backup_state SET copied_at=?, copied_from=?, server_version=? WHERE id = 1",
                       (_iso(at), str(self.storage), self._version))
            db.execute("VACUUM INTO ?", (str(_private_file(clean)),))
        with closing(_open(clean, "ro")) as db:
            db.set_progress_handler(self._stopping.is_set, STEP_INSTRUCTIONS)
            if _damage(db) is not None or _schema(db) != schema:
                raise Refused("COPY_DAMAGED", folder=folder)


def _reason(error: Exception) -> object:
    return getattr(error, "strerror", None) or error


def _size(copies: list[Copy]) -> int:
    return sum(copy.size for copy in copies)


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
        # Where the folder of the setting lay after the last look at it, or None when no look came to its end yet.
        self._place: tuple[str, int] | None = None
        # What the log said last about a folder, and until when a folder waits for its next try. One that only an old
        # file keeps from being in order waits as long as no deletion comes and the folder stays as it is.
        self._said: dict[Path, str] = {}
        self._wait: dict[Path, tuple[float, tuple | None]] = {}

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
            try:
                self.run_once()
            except Exception:
                # Without this thread no copy would follow a deletion until the next start.
                log.exception("A look at the copies of the database failed")
            self._stopping.wait(PASS_SECONDS)

    def run_once(self) -> None:
        """One pass over the folder of the setting, and every folder that holds a copy from before a deletion or what
        a copy left that did not come to its end, or that no server looked into since a restore."""
        try:
            folders = dict.fromkeys([*(copy.folder for copy in self._backups.known()[1]), *self._unseen()])
        except Exception:
            log.exception("The server could not read which copies of the database exist")
            return
        if self.configured is not None:
            folders = {self.configured: None, **folders}
        for folder in folders:
            # Read again for each folder: the look at one gives its rows a new path when another path names it too.
            mark, copies = self._backups.known()
            there = [copy for copy in copies if copy.folder == folder]
            daily = folder == self.configured
            owed = folder in self._unseen() or any(copy.mark != mark or not copy.whole for copy in there)
            # Without a reason nobody reads a folder, so that its disk may sleep. Where the folder of the setting lies and
            # when it changed is one question, which the system mostly answers from its memory.
            place = _place(folder) if daily or owed else None
            if owed or daily and (
                    self._place is None or place not in (None, self._place) or self._backups.due(folder, there)):
                until, seen = self._wait.get(folder, (float("-inf"), None))
                if self._clock.monotonic() >= until or seen not in (None, (mark, place)):
                    self._look_after(folder, daily, mark)

    def _unseen(self) -> tuple[Path, ...]:
        """The folders of a restore that this server has to look into. A rehearsal runs without the setting, and for it
        they are the folders of another server."""
        return self._backups.unseen() if self.configured is not None else ()

    def _look_after(self, folder: Path, daily: bool, mark: str) -> None:
        waits = None
        try:
            kept = self._backups.keep(folder, daily=daily)
            waits = mark, _place(folder)
            if daily:
                first, self._place = self._place is None, waits[1]
                if first:
                    self._introduce(folder)
            problem = kept.problem
        except Stopped:
            return
        except Refused as refused:
            problem = refused
        except Exception:
            self._wait[folder] = self._clock.monotonic() + RETRY_SECONDS, None
            log.exception("The copies in the backup folder %s could not be looked after", folder)
            return
        if problem is None:
            if self._said.pop(folder, None) is not None:
                log.warning("The backup folder %s is in order again. Copies from before a deletion that the server"
                            " removed: %d.", folder, kept.outdated)
        elif problem.code != "BUSY":
            if problem.code not in ("FOLDER_MISSING", "NOT_THE_FOLDER"):
                self._wait[folder] = self._clock.monotonic() + RETRY_SECONDS, waits
            mark, copies = self._backups.known()
            outdated = sum(copy.folder == folder and copy.mark != mark for copy in copies)
            self._say(folder, str(problem) + (
                f" Copies there from before a deletion: {outdated}. They still hold what was deleted, and the server"
                " replaces them once it can." if outdated else
                " The server has not looked into it since the restore, and copies there may hold what somebody deleted."
                if folder in self._unseen() else ""))

    def _introduce(self, folder: Path) -> None:
        """Say once at each start what the copies are not."""
        log.warning("The server copies its database into the backup folder %s. The copies hold no videos and no"
                    " invites: if the disk of the server fails, the videos are lost, and the captains renew their"
                    " invites.", folder)
        if same_disk(folder, self._backups.storage):
            log.warning("The backup folder %s seems to be on the same disk as the storage folder. If that disk"
                        " fails, the copies are lost with it.", folder)
        if in_checkout(folder):
            log.warning("The backup folder %s lies in the folder of the program. Whoever deletes that folder deletes"
                        " the copies with it.", folder)
        later = newer(self._backups.known()[1], self._clock.time())
        if later:
            log.warning("Copies that can be newer than this database: %d. The server leaves them alone until somebody deletes"
                        " something. A player who leaves a team deletes something too. Then they go like every older copy."
                        " The newest is %s. The README says how to restore it (Yedek ve geri yükleme).", len(later),
                        later[0].path)

    def _say(self, folder: Path, text: str) -> None:
        # The same problem comes back at every pass. The log hears of it once, and again when it changes.
        if self._said.get(folder) != text:
            self._said[folder] = text
            log.warning("%s", text)


# --- restoring ----------------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Restored:
    """What a restore found: the time of the copy (None for a database that is no copy), and what is missing. `stays` and
    `goes` are the newest of the copies that are dated later: of those that the server leaves alone until a deletion, and
    of those that it replaces once it runs. `another` names a copy of another storage beside the chosen file, `unseen`
    holds the backup folders that are not there, and `elsewhere` those that the copy knows and the setting does not
    name."""
    copied_at: str | None
    accounts: int
    matches: int
    videos: int
    missing_videos: int
    unknown_files: int
    stays: Path | None
    goes: Path | None
    another: str | None
    unseen: tuple[Path, ...]
    elsewhere: tuple[Path, ...]


def newest_copy(folder: Path) -> Path | None:
    """The newest copy in the folder, of whatever storage. One that a wrong clock dated into the future does not
    count."""
    now = time.time()
    return next((copy.path for copy in _copies_in(folder) if not from_the_future(copy, now)), None)


def clear_restores(storage: Path) -> None:
    """Remove what a restore left that died on its way: a whole database, which no deletion would ever reach. The
    caller holds the lock of the storage, so no restore is running."""
    for path in storage.glob(f"{_UNFINISHED}*.restore*"):
        try:
            path.unlink(missing_ok=True)
        except OSError as error:
            log.warning("The file %s holds a copy of a database, and the server could not remove it: %s", path, error)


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
        clear_restores(storage)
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


def _other_copies(folders: list[Path]) -> tuple[list[Copy], list[Path]]:
    """Every copy in the folders, and those of them that are not there."""
    copies, unseen = [], []
    for number, folder in enumerate(folders):
        if not any(same_folder(folder, other) for other in folders[:number]):
            try:
                copies += _copies_in(folder)
            except OSError:
                unseen.append(folder)
    return copies, unseen


def _newest_of(copies: list[Copy]) -> Path | None:
    return max(copies, key=lambda copy: copy.name).path if copies else None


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
    upload no longer counts against the quota, because it holds no byte. An unfinished upload without its bytes ends,
    and the app starts it again from the first byte. One whose bytes are there stays open, as after any stop of the
    server: the phone goes on, or the sweep deletes the bytes after its day. They are not deleted here, because they can
    be a whole video that a newer copy knows. A job that waited stays: the worker ends it with VIDEO_UNREADABLE when it
    finds no file.
    """
    database.migrate(unfinished)
    files = MediaFiles(storage)
    with closing(_open(unfinished, "rw")) as db:
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA secure_delete=ON")
        db.execute("BEGIN")
        state = db.execute("SELECT * FROM backup_state WHERE id = 1").fetchone()
        copied_at = state["copied_at"] if state is not None else None
        # A file of the database itself does not say when it was made, and knows the copies that were made before it.
        since = copied_at or db.execute(
            "SELECT strftime('%Y-%m-%dT%H:%M:%SZ', MAX(copied_at), 'unixepoch') FROM backup_copies").fetchone()[0] or ""
        _strip(db)
        videos = db.execute("SELECT * FROM videos").fetchall()
        missing = [row for row in videos if not files.video(row).is_file()]
        db.executemany("UPDATE uploads SET status='DELETED' WHERE id=?", [(row["upload_id"],) for row in missing])
        begun = [row["id"] for row in db.execute("SELECT id FROM uploads WHERE status IN ('UPLOADING', 'FINALIZING')")]
        db.executemany("UPDATE uploads SET status='ABORTED', finalize_started_at=NULL, finalize_started_uptime=NULL,"
                       " finalize_token=NULL WHERE id=?",
                       [(upload,) for upload in begun
                        if not files.upload(upload).is_file() and not files.old_part(upload).is_file()])
        known = {files.upload(row["id"]) for row in db.execute("SELECT id FROM uploads")}
        # Nobody deleted anything since an earlier restore when that one's time is still there, and then the copies after
        # it are still to be left alone.
        db.execute("UPDATE backup_state SET restored_at=COALESCE(restored_at, ?), copied_at=NULL, copied_from=NULL,"
                   " server_version=NULL", (since,))
        now = _state(db)
        counted = [db.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0] for table in ("users", "matches")]
        db.execute("COMMIT")
        # The file gets its name without a log beside it. The start of the server turns the log on again.
        db.execute("PRAGMA journal_mode=DELETE")
    media = storage / "media"
    unknown = {path for path in media.iterdir() if path.is_file()} if media.is_dir() else set()
    unknown -= known | {files.video(row) for row in videos}
    named = None
    with suppress(Refused):
        named = configured_folder(storage)
    others, unseen = _other_copies([source.absolute().parent, *([named] if named else []), *now.unseen])
    stays, goes = [], []
    # A file of the database itself that knows no copy gives no date to compare with, and a date in the future none that
    # anybody can trust.
    for copy in [copy for copy in others if since and copy.storage_id == now.storage_id and _iso(copy.at) > since
                 and not from_the_future(copy, time.time())]:
        try:
            (stays if _placed(copy, now).mark == now.mark else goes).append(copy)
        except sqlite3.Error:
            goes.append(copy)
    another = [copy for copy in others if copy.folder == source.absolute().parent and copy.storage_id != now.storage_id]
    return Restored(copied_at, *counted, len(videos), len(missing), len(unknown), _newest_of(stays), _newest_of(goes),
                    another[0].name if another else None, tuple(unseen),
                    now.unseen if named is None else beside(named, now.unseen))
