"""Run the local development API: python -m app [--port 8000] [--analyzer demo].

The server binds to the loopback interface only. It has no TLS, so neither a session token nor a
video may travel to it over a network, and it must not be reachable from another machine. It writes no access log, so no
address or path of a request reaches the disk, and it ignores X-Forwarded-For.

One server uses a storage folder at a time (storagelock.py): a second one on the same folder stops with an
error before it binds a port.
"""
import argparse
import logging
import sys

import uvicorn

from .analyzers import REGISTRY, AnalyzerNotAvailable
from .jointypes import JoinSettings
from .links import LinkKeyRefused
from .main import create_app
from .storagelock import StorageInUse

log = logging.getLogger(__name__)

# Every waiting poll holds a connection, which is an open file, and systems start a program with as few as 256.
OPEN_FILES = 4096
# Below this many the default number of waiting polls would leave too few for uploads and the database.
OPEN_FILES_FOR_ALL_POLLS = 1024


def raise_open_file_limit() -> int | None:
    """Ask the system for enough open files and return how many this process may have now, or None when nothing
    limits them. It never lowers a limit."""
    try:
        import resource
    except ImportError:
        # Windows counts them another way and allows many.
        return None
    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    if soft == resource.RLIM_INFINITY:
        return None
    wanted = OPEN_FILES if hard == resource.RLIM_INFINITY else min(hard, OPEN_FILES)
    if soft < wanted:
        try:
            resource.setrlimit(resource.RLIMIT_NOFILE, (wanted, hard))
        except (OSError, ValueError):
            return soft
        soft = wanted
    return soft


def join_settings() -> JoinSettings:
    """The defaults, with fewer waiting polls on a system that allows few open files."""
    files = raise_open_file_limit()
    if files is None or files >= OPEN_FILES_FOR_ALL_POLLS:
        return JoinSettings()
    polls = files // 4
    log.warning("This process may open only %d files, so at most %d phones wait for news at once. The others ask again"
                " every second.", files, polls)
    return JoinSettings(polls_per_server=polls)


def refuse(error: Exception) -> None:
    """End the start with one line instead of a traceback."""
    print(error, file=sys.stderr)
    sys.exit(1)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument(
        "--analyzer", choices=("none", *sorted(REGISTRY)), default=None,
        help="Analyzer that proposes rallies. Default: the VOLLEYSTAT_ANALYZER variable, or none. "
             "'demo' invents intervals for interface work and flags every job as mock.",
    )
    args = parser.parse_args()
    try:
        app = create_app(analyzer=args.analyzer, join=join_settings())
    except AnalyzerNotAvailable as error:
        parser.error(str(error))
    except LinkKeyRefused as error:
        refuse(error)
    # The lifespan takes the folder and the key as well; taken here first, a refusal is one line and not a traceback.
    try:
        app.state.storage_lock.acquire()
        app.state.link_key.load()
    except (StorageInUse, LinkKeyRefused) as error:
        refuse(error)
    # A stop waits this many seconds for the requests that still run. A poll alone may wait 15 seconds for news.
    uvicorn.run(app, host="127.0.0.1", port=args.port, access_log=False, forwarded_allow_ips="",
                timeout_graceful_shutdown=2)


if __name__ == "__main__":
    main()
