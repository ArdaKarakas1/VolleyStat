import os
import shutil
import subprocess
from datetime import datetime, timedelta, timezone

import pytest
from fastapi.testclient import TestClient

from app import accounts
from app.main import create_app
from tests.helpers import NO_SESSION, STRANGER, As, as_account, ready, sign_in


def part_of(text):
    """`2/3` as (2, 3): the second of three parts."""
    number, _, parts = text.partition("/")
    if not (number.isdecimal() and parts.isdecimal() and 1 <= int(number) <= int(parts)):
        raise pytest.UsageError(f"--part takes a number and how many parts there are, such as 1/2, and not {text!r}")
    return int(number), int(parts)


def pytest_addoption(parser):
    parser.addoption("--part", metavar="K/N", help="run part K of N; every test is in exactly one part")


def pytest_collection_modifyitems(config, items):
    # CI runs the parts side by side. The tests are dealt out in turn, because one file takes a quarter of the time,
    # and by name, so that jobs which collect them in another order still leave none out.
    text = config.getoption("--part")
    if text is None:
        return
    number, parts = part_of(text)
    names = sorted(item.nodeid for item in items)
    assert len(set(names)) == len(names), "two tests have one name"
    mine = set(names[number - 1::parts])
    config.hook.pytest_deselected(items=[item for item in items if item.nodeid not in mine])
    items[:] = [item for item in items if item.nodeid in mine]


@pytest.fixture(autouse=True)
def no_analyzer_from_the_shell(monkeypatch):
    # A developer shell may export VOLLEYSTAT_ANALYZER. Each test names its analyzer itself.
    monkeypatch.delenv("VOLLEYSTAT_ANALYZER", raising=False)


@pytest.fixture(autouse=True)
def no_disk_floor(monkeypatch):
    # The server keeps 20 GiB of the disk free by default, and a test runner may have less. The
    # tests of the floor set their own floor and patch the free space (tests/test_quotas.py).
    monkeypatch.setenv("VOLLEYSTAT_DISK_FLOOR_GIB", "0")


@pytest.fixture(scope="session", autouse=True)
def link_key_outside_the_storage(tmp_path_factory):
    # Without a path of its own a test run would make a link key in the developer's configuration folder. The
    # file never lies under a test's tmp_path: that is its storage folder, and the server refuses a key there.
    # Session scope, because a server of a whole module starts before the fixtures of its first test.
    with pytest.MonkeyPatch.context() as patch:
        patch.setenv("VOLLEYSTAT_LINK_KEY_FILE", str(tmp_path_factory.mktemp("link-key") / "link.key"))
        yield


@pytest.fixture(scope="session", autouse=True)
def no_backup_folder_from_the_shell():
    # A developer shell may export VOLLEYSTAT_BACKUP_DIR, and a test server would copy its database there. Session
    # scope for the same reason as above.
    with pytest.MonkeyPatch.context() as patch:
        patch.delenv("VOLLEYSTAT_BACKUP_DIR", raising=False)
        yield


@pytest.fixture
def clock(monkeypatch):
    """A clock the test moves by hand. It starts at a fixed moment."""
    state = {"now": datetime(2026, 11, 17, 12, 0, 0, tzinfo=timezone.utc)}
    monkeypatch.setattr(accounts, "now", lambda: state["now"])

    class Clock:
        def advance(self, **delta):
            state["now"] += timedelta(**delta)

        @property
        def now(self):
            return state["now"]

    return Clock()


class FakeClock:
    """Both clocks of the server, moved by hand: hand it to serve(clock=) and to whatever takes a `clock`.

    advance() moves the time and does nothing else. A test calls the beat, the clock's tick or a write itself,
    so it says which of them comes first.
    """

    def __init__(self):
        self._wall = datetime(2026, 11, 17, 12, 0, 0, tzinfo=timezone.utc).timestamp()
        self._monotonic = 1000.0

    def time(self) -> float:
        return self._wall

    def monotonic(self) -> float:
        return self._monotonic

    def advance(self, seconds: float) -> None:
        self._wall += seconds
        self._monotonic += seconds

    def set_back(self, seconds: float) -> None:
        """The wall clock of the computer is set back. The monotonic clock never goes back."""
        self._wall -= seconds


@pytest.fixture
def fake_clock(monkeypatch):
    """A FakeClock that starts at 2026-11-17 12:00 UTC. The sessions read the same time through accounts.now."""
    fake = FakeClock()
    monkeypatch.setattr(accounts, "now", lambda: datetime.fromtimestamp(fake.time(), timezone.utc))
    return fake


@pytest.fixture
def storage(tmp_path):
    return tmp_path


@pytest.fixture
def client(storage):
    """A client signed in as the owner account of this storage folder (tests.helpers.OWNER)."""
    with TestClient(create_app(ready(storage))) as c:
        yield sign_in(c, storage)


@pytest.fixture
def anonymous(client):
    """The same app, every request without a session. Not a second TestClient: its lifespan exit
    would close the app's shared hash pool."""
    return As(client, NO_SESSION)


@pytest.fixture
def stranger(client, storage):
    """Another signed-in account on the same storage."""
    return as_account(client, storage, STRANGER)


@pytest.fixture
def link_account(client, storage):
    """Make an account that opened through a link (INVITE by default), seeded straight into SQLite."""
    def make(username="test.davetli", signup_via="INVITE"):
        return as_account(client, storage, username, signup_via)
    return make


@pytest.fixture(scope="session")
def make_clip(tmp_path_factory):
    """Encode a small SYNTHETIC test pattern. No real match footage is used anywhere."""
    if not (shutil.which("ffmpeg") and shutil.which("ffprobe")):
        if os.environ.get("VOLLEYSTAT_REQUIRE_FFMPEG"):
            pytest.fail("ffmpeg/ffprobe are required but not installed")
        pytest.skip("ffmpeg/ffprobe not installed")
    folder = tmp_path_factory.mktemp("clips")
    cache = {}

    def build(name, size="1280x720", rate="30", codec=("-c:v", "libx264", "-pix_fmt", "yuv420p"),
              seconds=1, audio_seconds=None, output=()):
        if name not in cache:
            target = folder / name
            command = ["ffmpeg", "-v", "error", "-f", "lavfi", "-t", str(seconds), "-i", f"testsrc2=size={size}:rate={rate}"]
            if audio_seconds:
                command += ["-f", "lavfi", "-t", str(audio_seconds), "-i", "sine=frequency=440", "-c:a", "aac"]
            subprocess.run([*command, *codec, *output, str(target)], check=True)
            cache[name] = target.read_bytes()
        return cache[name]

    return build
