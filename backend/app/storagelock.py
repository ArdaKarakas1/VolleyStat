"""One server per storage folder.

Two servers on one storage folder would both count uptime into server_clock (sweep.py), both sweep, and both
write media files. A server holds an exclusive lock on the file `server.lock` in its storage folder while its
threads run, and a second server on the same folder refuses to start. The operating system lets the lock go
when the process ends, however it ends, so a crash leaves no stale lock behind. The operator commands
(admin.py) do not hold it: they may run beside the server. Only `restore` does, because it makes the database.
`backup.lock` is a second lock of the same kind. Whoever makes or removes copies of the database holds it for that
moment, so the server and the command never remove each other's work (backup.py).

The lock needs nothing beyond the standard library: flock on macOS and Linux, a byte-range lock on Windows.
"""
from __future__ import annotations

import os
import sys
from pathlib import Path

LOCK_FILE = "server.lock"
BACKUP_LOCK_FILE = "backup.lock"


class StorageInUse(RuntimeError):
    """Another process holds the lock."""


class StorageLock:
    def __init__(self, folder: Path, name: str = LOCK_FILE):
        self.folder = Path(folder)
        self.name = name
        self._fd: int | None = None

    def acquire(self) -> None:
        """Hold the folder until release() or the end of the process. Holding it twice is one hold."""
        if self._fd is not None:
            return
        fd = os.open(self.folder / self.name, os.O_RDWR | os.O_CREAT | getattr(os, "O_BINARY", 0), 0o600)
        try:
            _lock(fd)
        except OSError:
            os.close(fd)
            raise StorageInUse(
                f"Another VolleyStat server already uses the storage folder {self.folder}. Stop that server first,"
                " or start this one on another folder (VOLLEYSTAT_STORAGE).") from None
        self._fd = fd

    def release(self) -> None:
        if self._fd is None:
            return
        fd, self._fd = self._fd, None
        try:
            _unlock(fd)
        finally:
            os.close(fd)


def in_use(folder: Path) -> bool:
    """Whether a server runs on the folder. Asking means taking the lock for a moment: a file that nobody locks
    looks like one that somebody does. A folder without the lock file never had a server, and none is made there."""
    lock = StorageLock(folder)
    if not (lock.folder / lock.name).is_file():
        return False
    try:
        lock.acquire()
    except StorageInUse:
        return True
    lock.release()
    return False


if sys.platform == "win32":
    import msvcrt

    def _lock(fd: int) -> None:
        # One byte at offset 0. Windows lets a process lock bytes beyond the end of the file.
        os.lseek(fd, 0, os.SEEK_SET)
        msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)

    def _unlock(fd: int) -> None:
        os.lseek(fd, 0, os.SEEK_SET)
        msvcrt.locking(fd, msvcrt.LK_UNLCK, 1)
else:
    import fcntl

    def _lock(fd: int) -> None:
        # flock belongs to the open file, not to the process: a second open in the same process is refused
        # too, which is what lets a test start two servers in one process.
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def _unlock(fd: int) -> None:
        fcntl.flock(fd, fcntl.LOCK_UN)
