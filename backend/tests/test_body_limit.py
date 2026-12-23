"""The time a request body may take (app/bodylimit.py). The bound on its size is tested in test_api.py."""
import asyncio
import json
import socket
import threading
import time
from types import SimpleNamespace

import pytest
import uvicorn

from app.bodylimit import BodyLimit
from app.joinlive import ArrivalStamp, JoinQueue
from app.jointypes import JoinSettings
from tests.helpers import wait_for

DECISION = "/v1/join-attempts/a1/decision"


def a_queue(clock=time, protect_max=0.2):
    # The bound needs the arrival stamp and no database.
    return JoinQueue(SimpleNamespace(lock=None), JoinSettings(protect_max=protect_max), clock)


def route_into(reached):
    """A route that notes its path and its body."""
    async def route(scope, receive, send):
        message = await receive()
        reached.append((scope["path"], message["body"]))
        await send({"type": "http.response.start", "status": 200, "headers": [(b"content-length", b"2")]})
        await send({"type": "http.response.body", "body": b"ok"})
    return route


def app_with(queue, reached):
    """The two middlewares as the server stacks them."""
    return ArrivalStamp(BodyLimit(route_into(reached), seconds_left=queue.body_seconds_left), queue)


def call(app, path, *parts, method="POST"):
    """Send a request whose body comes in `parts`: bytes, or a function that runs before the next part."""
    waiting, sent = list(parts), []

    async def receive():
        while callable(waiting[0]):
            await waiting.pop(0)()
        body = waiting.pop(0)
        return {"type": "http.request", "body": body, "more_body": bool(waiting)}

    async def send(message):
        sent.append(message)

    scope = {"type": "http", "method": method, "path": path, "headers": []}
    asyncio.run(asyncio.wait_for(app(scope, receive, send), 10))
    return sent[0]["status"], dict(sent[0]["headers"]), sent[1]["body"]


async def never():
    await asyncio.Event().wait()


def test_a_decision_body_that_takes_too_long_answers_408_and_closes_the_connection():
    """On a real server and a real socket: the client sends a part of its body and then nothing more."""
    reached = []
    server = uvicorn.Server(uvicorn.Config(app_with(a_queue(), reached), port=0, lifespan="off", log_level="critical"))
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    try:
        wait_for(lambda: server.started)
        address = server.servers[0].sockets[0].getsockname()
        with socket.create_connection(address, timeout=10) as client:
            client.sendall(f"POST {DECISION} HTTP/1.1\r\nHost: test\r\nContent-Length: 22\r\n\r\n".encode() + b'{"decision"')
            answer = b""
            # recv() returns nothing once the server closed the connection. A connection that stays open fails here.
            while part := client.recv(4096):
                answer += part
        # The next request on a new connection is served as always.
        with socket.create_connection(address, timeout=10) as client:
            client.sendall(f"POST {DECISION} HTTP/1.1\r\nHost: test\r\nContent-Length: 2\r\n\r\n{{}}".encode())
            assert client.recv(4096).startswith(b"HTTP/1.1 200 ")
    finally:
        server.should_exit = True
        thread.join(10)
    head, _, body = answer.partition(b"\r\n\r\n")
    assert head.startswith(b"HTTP/1.1 408 ") and b"connection: close" in head.lower()
    assert json.loads(body) == {"error": {"code": "BODY_TIMEOUT", "message": "The request body took too long", "details": {}}}
    assert reached == [(DECISION, b"{}")]


def test_the_bound_counts_from_the_arrival_and_covers_the_whole_body(fake_clock):
    reached = []
    queue = a_queue(fake_clock, protect_max=5.0)
    app = app_with(queue, reached)
    # The bound began with the headers: 5.1 s later nothing is left of it, and a body that is not here yet is late.
    scope = {"type": "http", "path": DECISION, "state": {"entry": 1, "arrival_monotonic": fake_clock.monotonic()}}
    fake_clock.advance(4)
    assert queue.body_seconds_left(scope) == 1.0
    fake_clock.advance(1.1)
    limit = BodyLimit(lambda *_: None, seconds_left=lambda _scope: queue.body_seconds_left(scope))
    assert call(limit, DECISION, never, b"{}")[0] == 408
    # The last part hangs. The first ones came in time and buy it nothing.
    slow = app_with(a_queue(protect_max=0.05), reached)
    assert call(slow, "/v1/join-attempts/a1/ack", b"{", b" ", never, b"}")[0] == 408
    assert reached == []
    # A body that is complete reaches the route.
    assert call(app, DECISION, b"{", b"}")[0] == 200 and reached == [(DECISION, b"{}")]


def test_a_body_that_drips_gets_no_more_time_than_any_other():
    """Every part comes soon after the one before it. All of them together take longer than an answer may."""
    reached = []

    async def pause():
        await asyncio.sleep(0.1)

    parts = [part for byte in (b"{", b" ", b" ", b" ", b"}") for part in (pause, byte)]
    assert call(app_with(a_queue(protect_max=0.2), reached), DECISION, *parts)[0] == 408
    assert reached == []


@pytest.mark.parametrize("path", [DECISION, "/v1/teams"], ids=["a decision", "another route"])
def test_a_client_that_leaves_in_the_middle_of_its_body_never_reaches_the_route(path):
    """A half of a body is none. An empty one in its place would be judged as if the person had sent it."""
    reached, sent = [], []
    queue = a_queue()
    messages = [{"type": "http.request", "body": b'{"decision"', "more_body": True}, {"type": "http.disconnect"}]

    async def receive():
        return messages.pop(0)

    async def send(message):
        sent.append(message)

    scope = {"type": "http", "method": "POST", "path": path, "headers": []}
    asyncio.run(asyncio.wait_for(app_with(queue, reached)(scope, receive, send), 10))
    assert reached == [] and sent == [] and messages == []
    # The request is over, so it protects its attempt no longer.
    assert queue.moment().arrivals == {}


def test_a_slow_body_of_another_route_is_still_read():
    """A logo on a slow line may take longer than an answer to an offered seat."""
    reached = []
    app = app_with(a_queue(protect_max=0.01), reached)

    async def pause():
        await asyncio.sleep(0.05)

    for method, path in (("PUT", "/v1/teams/t1/logo"), ("POST", "/v1/join-attempts"), ("DELETE", "/v1/join-attempts/a1")):
        assert call(app, path, b"ab", pause, b"cd", method=method)[0] == 200
        assert reached.pop() == (path, b"abcd")

    # So is every body where nobody names a time.
    assert call(BodyLimit(route_into(reached)), DECISION, b"ab", pause, b"cd")[0] == 200
    assert reached == [(DECISION, b"abcd")]
