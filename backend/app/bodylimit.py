"""A bound on the request bodies the server holds in memory (docs/API_V1.md, section 8).

FastAPI reads a JSON body completely before it validates it, so without a bound one request can
take as much memory as its sender likes. This middleware reads the body first and gives up at the
limit, which covers every route, also one that is added later.

A few requests also have a bound on the time their body may take: the answer to an offered seat keeps
that seat only for a short time, so a body that comes later has nothing left to decide.
"""
from __future__ import annotations

import asyncio
from typing import Any, Awaitable, Callable, MutableMapping

from fastapi.responses import JSONResponse

MAX_JSON_BODY_BYTES = 64 * 1024

Scope = MutableMapping[str, Any]
Message = MutableMapping[str, Any]
Receive = Callable[[], Awaitable[Message]]
Send = Callable[[Message], Awaitable[None]]
App = Callable[[Scope, Receive, Send], Awaitable[None]]


def _declared_length(scope: Scope) -> int | None:
    """The Content-Length of the request when it is a plain number. Only a shortcut for the
    refusal: the count while reading is what enforces the limit."""
    for name, value in scope["headers"]:
        if name == b"content-length" and value.isdigit() and len(value) <= 18:
            return int(value)
    return None


class _TooLarge(Exception):
    """The body passed the limit while it was read."""


class BodyLimit:
    """ASGI middleware that answers 413 PAYLOAD_TOO_LARGE for a body above `max_bytes`.

    `exempt(scope)` names the requests that stream their body and bound it themselves.
    `seconds_left(scope)` is the time in which the whole body has to be here, or None for a request that may take
    as long as it likes, such as a logo on a slow line. A later body gets 408 BODY_TIMEOUT.
    """

    def __init__(self, app: App, max_bytes: int = MAX_JSON_BODY_BYTES,
                 exempt: Callable[[Scope], bool] = lambda scope: False,
                 seconds_left: Callable[[Scope], float | None] = lambda scope: None):
        self.app = app
        self.max_bytes = max_bytes
        self.exempt = exempt
        self.seconds_left = seconds_left

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or self.exempt(scope):
            await self.app(scope, receive, send)
            return
        declared = _declared_length(scope)
        if declared is not None and declared > self.max_bytes:
            await self._refuse(scope, receive, send)
            return
        try:
            # One bound for the whole body: a sender who drips it byte by byte gets no more time than any other.
            async with asyncio.timeout(self.seconds_left(scope)):
                body = await self._read(receive)
        except TimeoutError:
            # The rest of the body may still come, and nobody reads it: the connection ends with this answer.
            await self._answer(scope, receive, send, 408, "BODY_TIMEOUT", "The request body took too long", {},
                               {"Connection": "close"})
            return
        except _TooLarge:
            await self._refuse(scope, receive, send)
            return
        if body is None:
            # The client went away in the middle of its body. Nobody is left to answer.
            return

        delivered = False

        async def replay() -> Message:
            nonlocal delivered
            if delivered:
                # Past the body the route waits for the disconnect of the client, as without this middleware.
                return await receive()
            delivered = True
            return {"type": "http.request", "body": body, "more_body": False}

        await self.app(scope, replay, send)

    async def _read(self, receive: Receive) -> bytes | None:
        """The whole body, or None when the client left before it was complete."""
        body = bytearray()
        more = True
        while more:
            message = await receive()
            if message["type"] != "http.request":
                return None
            body += message.get("body", b"")
            if len(body) > self.max_bytes:
                raise _TooLarge
            more = message.get("more_body", False)
        return bytes(body)

    async def _refuse(self, scope: Scope, receive: Receive, send: Send) -> None:
        await self._answer(scope, receive, send, 413, "PAYLOAD_TOO_LARGE",
                           f"The request body is larger than {self.max_bytes} bytes", {"maxBytes": self.max_bytes})

    @staticmethod
    async def _answer(scope: Scope, receive: Receive, send: Send, status: int, code: str, message: str,
                      details: dict[str, Any], headers: dict[str, str] | None = None) -> None:
        response = JSONResponse(status_code=status, headers=headers,
                                content={"error": {"code": code, "message": message, "details": details}})
        await response(scope, receive, send)
