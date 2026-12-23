"""One writer at a time, in the order the writers asked: a ticket lock in front of SQLite's own lock.

SQLite's busy handler sleeps and tries again, and whichever writer wakes first goes next, so writers that wait
together swap places. People who join a team are served in the order their requests reached the server, so every
write transaction of this process takes a ticket here before it opens its connection (db.connector). SQLite's
busy timeout stays as the guard against other processes, such as the operator commands.

A ticket opens its own gate, so one hand-over wakes exactly one thread.
"""
from __future__ import annotations

import asyncio
import sqlite3
import threading
from collections import deque
from contextlib import contextmanager


class Ticket:
    """A place in the line. The lock opens the gate when the turn of the ticket comes."""

    __slots__ = ("gate", "alive", "used")

    def __init__(self) -> None:
        self.gate = threading.Lock()
        self.gate.acquire()
        # False once its writer gave up or gave it back: the line skips it.
        self.alive = True
        # True once a held() took it: one ticket is one write transaction.
        self.used = False


class WriterLock:
    """`wait` is how long a writer waits for its turn, `step` the longest single wait inside it."""

    def __init__(self, wait: float = 30.0, step: float = 1.0) -> None:
        self.wait, self.step = wait, step
        # Guards the fields below for a few instructions at a time, so the event loop may take it as well.
        self._mutex = threading.Lock()
        self._line: deque[Ticket] = deque()
        self._busy = False
        # The thread that writes now.
        self._owner: int | None = None

    def reserve(self) -> Ticket:
        """Take the next place in the line without waiting for it. The event loop may call this: it keeps the
        order of the requests, which a pool of threads does not.

        Whoever calls it hands the ticket to one held() and calls give_back() in a `finally`.
        """
        ticket = Ticket()
        with self._mutex:
            if self._busy:
                self._line.append(ticket)
            else:
                self._busy = True
                ticket.gate.release()
        return ticket

    def give_back(self, ticket: Ticket) -> None:
        """Leave the line without writing. No effect on a ticket that a held() took."""
        with self._mutex:
            if ticket.used or not ticket.alive:
                return
            self._withdraw(ticket)

    @contextmanager
    def held(self, ticket: Ticket | None = None):
        """Wait for the turn of `ticket`, or of a new one, and hold the lock for the `with` block.

        Raises RuntimeError at once where waiting would never end or would stop the server: in a thread that
        writes already, on the event loop, and for a ticket that was given back or used. A writer whose turn
        does not come in time gets the error that SQLite's own busy timeout raises.
        """
        if self._owner == threading.get_ident():
            raise RuntimeError("This thread already holds the writer lock: write transactions do not nest")
        try:
            asyncio.get_running_loop()
        except RuntimeError:
            pass
        else:
            raise RuntimeError("The event loop must not wait for the writer lock: write in a worker thread")
        if ticket is None:
            ticket = self.reserve()
        with self._mutex:
            if ticket.used or not ticket.alive:
                raise RuntimeError("This ticket was given back or used already")
            ticket.used = True
        self._wait_for_turn(ticket)
        self._owner = threading.get_ident()
        try:
            yield
        finally:
            self._owner = None
            with self._mutex:
                self._hand_over()

    def _wait_for_turn(self, ticket: Ticket) -> None:
        left = self.wait
        try:
            while left > 0:
                # The step that was asked for counts, not the time that passed: when the whole process was
                # stopped (a computer that slept), a writer loses one step of its wait and not its turn.
                step = min(self.step, left)
                if ticket.gate.acquire(timeout=step):
                    return
                left -= step
        except BaseException:
            # An interrupt while it waits: nobody may be left waiting behind a ticket without a writer.
            with self._mutex:
                self._withdraw(ticket)
            raise
        with self._mutex:
            # The gate can have opened after the last step ended.
            if ticket.gate.acquire(blocking=False):
                return
            ticket.alive = False
        raise sqlite3.OperationalError("database is locked")

    def _withdraw(self, ticket: Ticket) -> None:
        """Under the mutex: take the ticket out of the line, and hand its turn on when it had come."""
        ticket.alive = False
        if ticket.gate.acquire(blocking=False):
            self._hand_over()

    def _hand_over(self) -> None:
        """Under the mutex: open the gate of the next writer that still waits."""
        while self._line:
            ticket = self._line.popleft()
            if ticket.alive:
                ticket.gate.release()
                return
        self._busy = False
